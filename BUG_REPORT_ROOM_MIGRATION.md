# Bug Report: Room Database Migration Missing (v2 → v1)

## Summary
App crashes on launch with `IllegalStateException: A migration from 2 to 1 was required but not found` when running on a clean install with an existing database at version 2.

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

## Root Cause
The Room database schema version is **2** on the device (from a previous install of the `feature/phase1-database-export` branch), but the `master` branch code defines the database at **version 1**. Room requires an explicit migration path for downgrades (v2 → v1), which is not provided.

## Files Involved
- `data/src/main/kotlin/com/svantheemsche/appetijt/data/local/AppetijtDatabase.kt` — defines database version

## Reproduction Steps
1. Install app from `feature/database-export` branch (database version 2 — includes grocery entities)
2. Run app, create some data
3. Switch to `master` branch (database version 1)
4. Build and install debug APK
5. Launch app → crash on `MainActivity.onCreate()`

## Impact
- **Severity**: Critical (app crashes on launch)
- **Affects**: Any user downgrading from a version with higher DB schema version
- **Blocker**: Prevents testing on `master` branch after using feature branches

## Suggested Fixes

### Option 1: Add Migration (Recommended)
Add a migration from v2 → v1 in `AppetijtDatabase.kt`:
```kotlin
val MIGRATION_2_1 = object : Migration(2, 1) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // Handle schema changes from v2 to v1 (likely dropping columns/tables added in v2)
    }
}
```

### Option 2: Fallback to Destructive Migration (Development Only)
Add `.fallbackToDestructiveMigration()` to RoomDatabase.Builder for debug builds:
```kotlin
Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
    .fallbackToDestructiveMigration() // Only for debug!
    .addMigrations(MIGRATION_2_1)
    .build()
```

### Option 3: Align Versions
Ensure all branches use the same database version number, or always increment versions forward.

## Status
- **Discovered**: 2026-12-08 during Maestro test setup
- **Branch**: `master` (commit 72eee9b)
- **Workaround**: Clear app data (`adb shell pm clear com.svantheemsche.appetijt`) before testing on `master`

## Related
- Room documentation: https://developer.android.com/training/data-storage/room/migrating-db-versions
- Feature branch `feature/phase1-database-export` likely has DB version 2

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