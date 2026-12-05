# UI/UX Review: Appetijt (Database Import/Export Update)

Overall, the color palette and typography look clean, cohesive, and calm. However, from a UX and visual hierarchy standpoint, there are a few notable areas for improvement in this build:

## 1. Ambiguous Floating Action Buttons (FABs)

* **Issue:** Placing three floating buttons side-by-side in the bottom right (download, upload, add) takes up too much screen real estate for actions that aren't used daily.

* **UX Impact:** Without text labels, it is a guessing game what the arrows do (e.g., does the downward arrow mean *import into the app* or *export to device storage*?).

* **Recommendation:** Database import and export are system/management actions, not primary daily actions like adding a meal (`+`). Move the import/export options into a settings screen or a top-right overflow menu (`⋮`) with clear text labels.

## 2. Color Contrast & Button Hierarchy

* **Issue:** The middle button (upload) uses a cool, purplish-gray background (`#585463`-ish).

* **UX Impact:** This clashes with the warm, sandy/amber palette of the rest of the interface and creates an unintended visual focal point.

* **Recommendation:** Keep the primary `+` FAB in the warm accent color, and use cohesive surface tones (or move the secondary actions to a menu as noted above).

## 3. Missing Indicator on Selected Date

* **Issue:** Because Sunday the 22nd is currently selected with a solid highlight block, the small dot indicator underneath (which is visible on the 23rd, 24th, and 26th) disappears.

* **Recommendation:** Invert the dot color (e.g., use the dark background color for the dot) when a date with scheduled meals is active/selected so the indicator remains visible.

## 4. Text Truncation & Noise in Recipe Titles

* **Issue:** The recipe card title *"Vlaamse stoverij van varkenswangen met pommes pont neuf - Recepten - njam!"* displays a redundant source suffix (`- Recepten - njam!`), while `Njam` is already shown as the subtitle right below it.

* **Recommendation:** Strip common website title suffixes (like ` - Recepten - njam!`) when parsing URL metadata upon saving. This keeps the recipe cards cleaner, shorter, and easier to scan.

## 5. Header Alignment & Spacing

* **Issue:** `november 2026` is squeezed onto two lines on the far right, next to `'t Archief`.

* **Recommendation:** Slightly reduce the font size of the month/year label or place it as a subheader underneath the main `Appetijt` title to give the top bar more breathing room.

---

# Technical Code Review: `DatabaseExporter.kt`

The approach of exporting and importing the binary SQLite database directly via a WAL checkpoint is fast and straightforward, but the current implementation in `com.svantheemsche.appetijt.data.export.DatabaseExporter` contains critical pitfalls that can cause crashes or permanent data loss:

## 1. Fatal Exception in `importFromUri` (`forceWalCheckpoint()` after `closeDatabase()`)

* **Issue:** `importFromUri` calls `closeDatabase()` (`database.close()`) and immediately invokes `forceWalCheckpoint()`, which accesses `database.openHelper.writableDatabase` on an already closed Room instance. This triggers an `IllegalStateException` (connection pool closed), and running a WAL checkpoint on a freshly copied standalone `.db` file without `-wal`/`-shm` files is redundant.

* **Actionable Fix:** Remove `forceWalCheckpoint()` from `importFromUri`.

## 2. Stale Room Instance & Broken `InvalidationTracker` After Import

* **Issue:** Calling `database.close()` and swapping the underlying SQLite file leaves existing `Flow` streams, `LiveData` observers, and Room's internal `InvalidationTracker` detached or inconsistent. The UI will continue displaying stale in-memory data or crash on subsequent queries.

* **Actionable Fix:** After a successful database file replacement in `importFromUri`, trigger a clean application process restart (e.g., via `Intent.makeRestartActivityTask(componentName)` followed by `Runtime.getRuntime().exit(0)`) so Room cleanly initializes against the newly imported file.

## 3. Destructive Overwrite Without File Validation or Rollback

* **Issue:** `copyUriToDatabase` immediately deletes existing `-wal`/`-shm` files and overwrites `appetijt_database`. If the user selects an invalid file (e.g., an image, an empty file, a corrupted dump, or a database with an incompatible Room `user_version` schema), the active database is permanently destroyed.

* **Actionable Fix:**
  1. Copy the incoming `InputStream` to a staging file (`appetijt_database.tmp`) first.
  2. Verify the first 16 bytes match the SQLite header magic string (`"SQLite format 3\u0000"`).
  3. Open the `.tmp` file read-only via `SQLiteDatabase.openDatabase(..., OPEN_READONLY)` and verify `PRAGMA integrity_check` returns `"ok"` and `PRAGMA user_version` matches the current Room schema version.
  4. Back up the current database (`appetijt_database.bak`) before atomically replacing it with the validated `.tmp` file (and restore `.bak` if the swap fails).

## 4. Concurrency / Dirty Reads During Export

* **Issue:** `PRAGMA wal_checkpoint(FULL)` flushes pages but does not prevent concurrent writes while the backup copies the file, potentially resulting in an inconsistent backup if a coroutine writes mid-copy.

* **Actionable Fix:** Use SQLite's `VACUUM INTO` (API 28+) or `PRAGMA journal_mode=DELETE` + file copy (older API) to create a consistent snapshot. The export now uses `VACUUM INTO` which creates a point-in-time snapshot without blocking writers. A `Mutex` serializes export/import operations, but does not block other DAO writes; the snapshot mechanism ensures consistency.

## 5. Silent Failures on `null` ContentResolver Streams

* **Issue:** Both `copyDatabaseToUri` and `copyUriToDatabase` use safe calls (`openOutputStream(uri)?.use` and `openInputStream(uri)?.use`). If a Storage Access Framework provider (such as Google Drive) returns `null` due to network drop or revoked permissions, the method silently skips copying and still returns `true`.

* **Actionable Fix:** Explicitly throw an `IOException` if either stream is `null` (e.g., `contentResolver.openInputStream(uri) ?: throw IOException("Failed to open input stream for $uri")`).