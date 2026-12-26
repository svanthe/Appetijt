# Appetijt — Project Plan (Revised 2026-12-26)

## Current State Summary

### ✅ COMPLETED & MERGED TO MASTER
- **Phase 1: Database Export/Import** — Export via SAF `CreateDocument` with VACUUM INTO / checkpoint+copy fallback
- **Room Migration v2→v1** — `MIGRATION_2_1` drops `grocery_items`/`purchase_log`, registered in `AppetijtDatabase`
- **Move Recipe Bug** — Fixed `selectDay(toDate)` + `loadWeekState()`, added `recipeExistsOnDate` check
- **Maestro/QA Fixes** (PR #3) — All CodeRabbit findings addressed
- **Phase 2: Grocery Foundation** — Merged via PR #31 (`feature/phase2-grocery-xtra-auth`)
  - Unit/UI tests (`domain`, `data`, `ui`, `app`), `assembleDebug`, and AndroidTest compilation passing.
  - Local fresh CodeRabbit review: 0 findings.
  - Live device smoke test passed 2026-12-24: WebView login with 2FA, encrypted session persistence across relaunch, initial catalog sync (231 products), and repeat sync (231 unchanged).
- **Phase 2.5: Category Normalizer** — Merged via PR #32 (`feature/phase2.5-category-normalizer`)
- **Phase 2.6: Recipe→Grocery Matcher** — Merged via PR #34 (`feature/phase2.6-recipe-grocery-matcher`); end-to-end testing deferred until UI wiring exists

### ✅ Phase 1.2: Import/Restore — **COMPLETED**
**Implemented** — `DatabaseExporter.importFromUri(uri)`:
- Validates database integrity (PRAGMA integrity_check)
- Validates Appetijt schema (recipes, meal_plan tables)
- Validates Room compatibility (current schema v3, plus legacy v1/v2 backups via `V1_IDENTITY_HASH`/`V2_IDENTITY_HASH` + migrations)
- Validates complete column structure (recipes, meal_plan tables)
- All validation happens BEFORE closing original database
- Atomic file replacement with proper recovery on failure
- Temp file cleanup in finally block

- UI Integration:
  - Hamburger menu with Export/Import options
  - Import uses GetContent with */* MIME type
  - Export uses CreateDocument with application/x-sqlite3

- ViewModel Integration:
  - suspend importDatabase(uri) with proper async handling
  - onImportSuccess callback surviving activity recreation
  - updateDependencies() recreates all use cases after import
  - Library job tracking with proper cancellation

- Error Handling & Recovery:
  - Validation happens BEFORE closing original database
  - Atomic file replacement with renameTo()
  - Recovery on rename failure (reopens original DB)
  - Temp file cleanup in finally block
  - Comprehensive logging for debugging

---

## ✅ Phase 2: Minimal Grocery Storage (Frequency Tracking) — **COMPLETED & LIVE-VERIFIED (2026-12-24)**

### 2.1 Data Model — COMPLETED
| Entity | Fields |
|--------|--------|
| `GroceryItemEntity` | skuId (PK), technicalArticleNumber (UNIQUE), nameShort, mainCategory, unitOfMeasure, standardUnitSize, providerProductId |
| `PurchaseLogEntity` | transactionId (PK), groceryIdFk (FK CASCADE), quantityPurchased, effectivePricePerUom |

- Room database schema at v3: `MIGRATION_1_2` creates both tables + indices, `MIGRATION_2_3` adds `grocery_items.rawCategoryPath` (Phase 2.5), and `MIGRATION_2_1` downgrade is retained.
- `DatabaseExporter` accepts current v3 backups and legacy v1/v2 backups (validated with `V1_IDENTITY_HASH`/`V2_IDENTITY_HASH`); Room migrates legacy backups on open.

### 2.2 DAOs + Repository — COMPLETED
- `GroceryItemDao` / `PurchaseLogDao` — CRUD + frequency aggregates (`totalPurchases`, `totalQuantity`, `avgPricePerUom`, `lastPricePerUom`)
- `GrocerySyncRepository` — conflict-aware upsert on `technicalArticleNumber` preserving `skuId`, returns `SyncResult(inserted, updated, unchanged, conflicts, skipped)`

### 2.4a Manual JSON Import (File Picker) — COMPLETED
- `GroceryJsonParser` — parses nested `products` array and `productsFound`; skips malformed product entries individually while preserving the raw remote page count; handles `content` values like `600g`, `±1,5 L`, `6x1L`
- `GrocerySyncRepositoryImpl` — JSON string / URI import with 10 MB input cap and cancellable bounded URI reads
- Settings UI: Gear → SettingsDialog → "Import Grocery Data" (OpenDocument + `application/json` / `text/plain`)
- Snackbar feedback with inserted/updated/unchanged/conflict/skipped counts

### 2.4b Grocery Catalog Ingestion Service — COMPLETED
- `GroceryIngestionService` + impl — pagination `size=50`, `skip` advancing by raw returned products until `productsFound`; incomplete traversal fails instead of silently stopping
- Provider headers (`accept`, `accept-language`, `origin`, `referer`, `user-agent`, `x-cg-apikey`, `cookie`)
- `NetworkModule` — OkHttpClient (30s connect/read/write, 60s call timeout, redirects disabled to avoid leaking headers, BASIC logging so headers/cookies are never logged)
- API key configured via `local.properties` (`groceryApiKey=...`) or `GROCERY_API_KEY` env var; empty by default; `local.properties` is ignored and untracked
- `Set-Cookie` rotation/expiry is merged into the stored cookie string; retries 5xx/network errors with exponential backoff; 401/403/3xx clears stored cookies (when API key is configured) and returns `SyncError.AuthError`; cancellation cancels the in-flight HTTP call

### 2.4c WebView Login Flow — COMPLETED
- `GroceryAuthManager` / `GroceryAuthManagerImpl` — EncryptedSharedPreferences (`catalog_auth` / `catalog_session_cookies`), sanitizes cookie string, validates `clpbff_session`, clears on logout/401. Encryption failure fails closed (no plaintext fallback).
- `GroceryLoginActivity` — WebView login on the provider site, captures `clpbff_session` from `CookieManager.getCookie()` for the catalog API URL (with path-scoped catalog fallbacks), clears jar before login and after capture, handles back/rotation/errors, returns `RESULT_OK`.
- Settings UI — connection status ("Connected"/"Not connected"), "Connect account"/"Reconnect", "Sync catalog", last sync summary, import grocery JSON, export/import DB.
- `MainActivity` — wires login ActivityResult launcher, JSON file picker and grocery repositories; reinitializes grocery dependencies after DB import.
- 401 during sync → cookies cleared, status refreshed, snackbar prompts user to reconnect in Settings.
- Database import cancels and joins any active grocery import/sync before replacing Room, and stale grocery dependencies are cleared on update.

### 2.4d Backup & Security Hardening — COMPLETED
- `DatabaseExporter` strictly validates v2 grocery tables (columns, indexes/uniqueness, foreign keys, `PRAGMA foreign_key_check`) while legacy v1 backups still restore through Room `MIGRATION_1_2`.
- Android backup rules exclude `catalog_auth.xml` and `app_webview`, keeping encrypted session cookies and WebView state out of device backups.
- `local.properties` (including `groceryApiKey`) is ignored and untracked; a missing key builds with an empty default and produces a clear configuration error at sync time.

---

## 🔎 Open-Source Grocery Catalog Prior Art (Researched 2026-12-22)

No Android/Kotlin library directly implements this grocery catalog sync, but several open-source projects document the same provider BFF API patterns:

- Session cookie `clpbff_session` (lifetime ~2 months, no refresh token) plus a static `x-cg-apikey` header; product search supports `searchTerm`, `placeId`, `size`, `skip`; full catalogue endpoint returns `{productsFound, productsReturned, productsAvailable, products[]}`.
- Product fields commonly include `technicalArticleNumber`, `name`, `LongName`, `brand`, `content`, `price.basicPrice`, `inPromo`, `fullImage`, `thumbNail`, `isAvailable`.
- Login redirects to an identity provider with SMS 2FA (not automatable); expired sessions may return HTTP 500 instead of 401, and some endpoints sit behind Imperva `reese84` / HTTP 456 bot protection.
- Static `x-cg-apikey` values and default place IDs differ between clients.

Implications for Appetijt: the WebView flow is the right approach for SMS 2FA; keep the `clpbff_session` cookie encrypted and never store credentials; treat HTTP 500/456/anti-bot pages as transient/session errors in future hardening; expose `placeId` in settings if store-specific availability becomes important.

---

## ✅ Phase 2.5: Category Normalizer — COMPLETED & MERGED TO MASTER (PR #32)

- `CategoryNormalizer` maps provider `topCategoryName` paths to curated provider labels with an in-code mapping table; `Bereidingen/Charcuterie/Vis/Veggie` → `Charcuterie`, noisy `Veggie` tails are ignored, and unknown/blank paths fall back to the last meaningful segment or `Overig`.
- `GroceryItem`/`GroceryItemEntity` retain `rawCategoryPath` for future remapping; Room bumped to v3 with `MIGRATION_2_3`.
- `DatabaseExporter` accepts current v3 backups plus legacy v1/v2 backups (v2 validated against its schema and `V2_IDENTITY_HASH`, then migrated by Room on import).
- Parser, sync repository, migration, and backup tests updated/added; `./gradlew test assembleDebug` passing.

---

## ✅ Phase 2.6: Recipe→Grocery Matcher — COMPLETED & MERGED TO MASTER (PR #34)

- Ingredient normalization (`500g volkoren bloem` → qty=500, unit=g, item=bloem), curated category mapping, and matcher strategy (exact TAN → category-filtered fuzzy → manual fallback).
- Room-backed `RecipeGroceryMatcherRepositoryImpl` with domain and Robolectric tests; `./gradlew test assembleDebug` passing.
- End-to-end/manual testing deferred until UI wiring is implemented.
- CodeRabbit remarks from PR #34 logged as follow-up issues #35–#41.

---

## 📋 FUTURE PHASES (Not Started)

| Phase | Task | Status |
|-------|------|--------|
| 2.6 | Recipe→Grocery Matcher | ✅ Done (PR #34; UI testing deferred) |
| 3 | Recipe→Grocery Matcher (UI wiring + full pipeline) | Not Started |
| 4 | Grocery List Bridge (Playwright) | Not Started |

---

## 📁 KEY FILES

| File | Purpose |
|------|---------|
| `data/ingestion/GroceryIngestionService.kt` | API pagination + parser + cookie/401/backoff handling |
| `data/di/NetworkModule.kt` | OkHttpClient config |
| `data/auth/GroceryAuthManager.kt` | EncryptedSharedPreferences cookie store |
| `app/.../GroceryLoginActivity.kt` | WebView login + cookie capture |
| `domain/sync/GroceryJsonParser.kt` | Domain parser (`products` / `productsFound` / content units) |
| `domain/sync/CategoryNormalizer.kt` | Curated provider category mapping + noisy-tail handling |
| `domain/model/GroceryItem.kt` | GroceryItem, SyncResult, SyncError |
| `data/repository/GrocerySyncRepositoryImpl.kt` | Upsert logic |
| `ui/weekmenu/WeekMenuScreen.kt` | SettingsDialog with grocery account + import UI |
| `ui/weekmenu/MainViewModel.kt` | importGroceryData(), syncCatalog(), connection state |
| `data/src/test/.../GroceryIngestionServiceTest.kt` | MockWebServer tests for pagination/auth/backoff |
| `domain/src/test/.../GroceryJsonParserTest.kt` | Parser unit tests |
| `domain/src/test/.../CategoryNormalizerTest.kt` | Category mapping unit tests |

---

## 🚀 NEXT SESSION START

```bash
cd "/Volumes/Data 1/app-designs/mealplanner"

# Ensure grocery API key is in ignored local.properties:
# groceryApiKey=<x-cg-apikey>
# (or export GROCERY_API_KEY=<x-cg-apikey>)

./gradlew test assembleDebug
```

Phase 2.6 is merged to master (PR #34); end-to-end testing is deferred until UI wiring exists. Follow-up issues #35–#41 track the CodeRabbit remarks; next up is wiring the matcher into the recipe/UI flow.