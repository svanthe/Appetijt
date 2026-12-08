# Bug Report: Room Database Migration Missing (v2 → v1)

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:c7d4afc9fe369e8fd5ef8333d46212eb3004f537c2d309c1a823b6082c8a352b -->

## Summary

The affected build crashes on launch with `IllegalStateException: A migration from 2 to 1 was required but not found` when an existing version 2 database is retained.

<!-- /coderabbit-ai-generated:v1 -->

## Environment
- **App**: com.svantheemsche.appetijt (Appetijt)
- **Device**: Pixel 9 Pro Emulator (API 34, arm64)
- **Build**: Debug APK from `master` branch (commit 72eee9b)
- **Database**: Room with version 2 → needs migration to version 1

## Stack Trace
```
E AndroidRuntime: FATAL EXCEPTION: main
E AndroidRuntime: java.lang.IllegalStateException: A migration from 2 to 1 was required but not found. Please provide the necessary Migration path via RoomDatabase.Builder.addMigration(Migration ...) or allow for destructive migrations via one of the RoomDatabase.Builder.fallbackToDestructiveMigration* methods.
E AndroidRuntime:     at androidx.room.RoomOpenHelper.onUpgrade(RoomOpenHelper.kt:109)
E AndroidRuntime:     at androidx.room.RoomOpenHelper.onDowngrade(RoomOpenHelper.kt:122)
E AndroidRuntime:     at android.database.sqlite.SQLiteOpenHelper.getDatabaseLocked(SQLiteOpenHelper.java:431)
E AndroidRuntime:     at android.database.sqlite.SQLiteOpenHelper.getWritableDatabase(SQLiteOpenHelper.java:332)
E AndroidRuntime:     at androidx.sqlite.db.framework.FrameworkSQLiteOpenHelper$OpenHelper.getWritableOrReadableDatabase(FrameworkSQLiteOpenHelper.kt:232)
E AndroidRuntime:     at androidx.sqlite.db.framework.FrameworkSQLiteOpenHelper$OpenHelper.innerGetDatabase(FrameworkSQLiteOpenHelper.kt:190)
E AndroidRuntime:     at androidx.sqlite.db.framework.FrameworkSQLiteOpenHelper$OpenHelper.getSupportDatabase(FrameworkSQLiteOpenHelper.kt:151)
E AndroidRuntime:     at androidx.sqlite.db.framework.FrameworkSQLiteOpenHelper.getWritableDatabase(FrameworkSQLiteOpenHelper.kt:104)
E AndroidRuntime:     at androidx.room.RoomDatabase.inTransaction(RoomDatabase.kt:632)
E AndroidRuntime:     at androidx.room.RoomDatabase.assertNotSuspendingTransaction(RoomDatabase.kt:451)
E AndroidRuntime:     at androidx.room.RoomDatabase.query(RoomDatabase.kt:480)
E AndroidRuntime:     at androidx.room.CoroutinesRoom$Companion$createFlow$1$1$1.invokeSuspend(CoroutinesRoom.kt:129)
```

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:9b22f6b541134faa075e4c9aa0c05feec7fdfc7b330fc04c24f2428e4d4f2638 -->

## Root Cause

The device already held a Room database with schema version **2**. Debug build `72eee9b` opens that database as **version 1** and does not register a downgrade migration.

## Files Involved

- `data/src/main/kotlin/com/svantheemsche/appetijt/data/local/AppetijtDatabase.kt` defines the schema version and registers migrations.

## Reproduction Steps

1. Use a test device with an existing `appetijt_database` whose SQLite `PRAGMA user_version` is `2`. The APK that produced the original database was not recorded. No checked-in revision of `AppetijtDatabase.kt` in the available branch history declares version 2.
2. Install the debug APK built from `72eee9b` over the existing app with the same package ID and signing key. Keep its app data.
3. Launch Appetijt and open the database. Room reports that a migration from version 2 to 1 is required.

A clean install of `72eee9b` creates a version 1 database and does not reproduce this crash.

<!-- /coderabbit-ai-generated:v1 -->

## Impact
- **Severity**: Critical (app crashes on launch)
- **Affects**: Any user downgrading from a version with higher DB schema version
- **Blocker**: Prevents testing on `master` branch after using feature branches

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:2be5fcaa973923df708bdd4c693d1f855a04a751802efb40d81a2c8cf9322ae2 -->

## Status

- **Fixed in**: `3197ce8` registers `MIGRATION_2_1` in the Room builder and drops the two tables attributed to the v2 schema, `purchase_log` and `grocery_items`.
- **Affected build**: `master` debug APK at `72eee9b` with an existing version 2 database.

<!-- /coderabbit-ai-generated:v1 -->

---

# Bug Report: Move Recipe Not Persisting (UI Refresh Bug)

## Summary
When moving a recipe to another day via the move dialog, the recipe appears to move but doesn't persist after the UI refreshes. The move dialog works correctly and shows the correct target dates, but after confirming the move, the recipe only appears on the target day after manually tapping another day and back (UI refresh workaround).

## Environment
- **App**: com.svantheemsche.appetijt (Appetijt)
- **Device**: Pixel 9 Pro Emulator (API 34, arm64)
- **Date**: Fixed to Dec 8, 2026 (Tue) via `-rtc base=2026-12-08,clock=vm`

## Reproduction Steps
1. Add recipe to Monday (Dec 7) via share intent
2. Long-press recipe → "Move Recipe" dialog opens
2. Select "Wed 09" (Dec 9) as target day
3. Dialog closes, recipe appears on Wednesday initially
4. Tap another day (e.g., Tue) and back to Wednesday
4. Recipe disappears from Wednesday, reappears on Monday (source day)

## Expected Behavior
- Recipe should be moved to target day (Wednesday) and removed from source day (Monday)
- No manual UI refresh should be required

## Actual Behavior
- Recipe visually moves to target day initially
- After navigating to another day and back, recipe reverts to source day
- Workaround: Tap another day and back to force UI refresh (but move still doesn't persist)

## Move Dialog Works Correctly
- Long-press opens "Move Recipe" dialog
- Dialog shows correct dates for current week: "Tue 08", "Wed 09", "Thu 10", etc.
- Tap on target date closes dialog and visually moves recipe

## Impact
- **Severity**: High (core CRUD functionality broken)
- **Affects**: Move recipe feature - core meal planning workflow
- **Workaround**: None - move doesn't persist at all

## Suggested Fixes
1. **Fix moveRecipe in MainViewModel** - Ensure `updateRecipeDate` correctly updates the meal entry date in the database
2. **Fix UI state in WeekMenuScreen** - Ensure `selectDay` triggers fresh data load after move
3. **Check MealEntryDao.updateRecipeDate** - Verify the DAO method correctly updates the date field

## Maestro Test Coverage
- `crud_after_seed.yaml` tests move dialog opens with correct dates (Tue 08, Wed 09, Thu 10)
- Move operation tested but fails due to app bug
- Test documents expected behavior vs actual behavior

## Related
- `WeekMenuScreen.kt` - Move dialog handling
- `MainViewModel.kt` - `moveRecipe()` method
- `MealPlanRepositoryImpl.kt` - `updateRecipeDate()` method
- `MealEntryDao.kt` - `updateRecipeDate()` DAO method