# Appetijt — Implementation Plan (Revised 2026-12-08)

## Overview
Four core features + grocery intelligence bridge:
1. **Database Export/Import** → Google Drive (SAF) — **PHASE 1 DONE** (PR #3, PR #4 merged)
2. **Minimal Grocery Storage** → Frequency tracking — **PHASE 2.1-2.4b DONE** (on `feature/database-export`)
3. **Recipe → Grocery Matching** → Fuzzy + category-aware — **PLANNED** (Phase 2.5-2.6)
4. **Xtra Shopping List Bridge** → Browser automation (Playwright) — **PLANNED** (Phase 4)

---

## Phase 1: Database Export/Import (Google Drive) — ✅ DONE

### Export (SAF `CreateDocument`)
- `DatabaseExporter.exportToUri()` — VACUUM INTO (API 30+) / checkpoint+copy fallback (API 24-29)
- WAL checkpoint validation (fails export if incomplete)
- EXCLUSIVE lock during copy, proper lock release after
- SAF `CreateDocument("application/x-sqlite3")`

### Import/Restore (SAF `OpenDocument`)
- `DatabaseExporter.importFromUri(uri)` — **NOT YET IMPLEMENTED**
- Close DB, delete WAL/SHM, copy via `ContentResolver.openInputStream`, clean WAL/SHM after

### Migration (v2 → v1 downgrade)
- `MIGRATION_2_1` drops `grocery_items` and `purchase_log` tables
- Registered via `.addMigrations(MIGRATION_2_1)` in `AppetijtDatabase`

### Maestro/QA Fixes (PR #3)
- `export_database.yaml`: dismiss system picker
- `crud_after_seed.yaml`: wait for empty source day, then verify target
- `.maestro/config.yaml`: executionOrder to enforce flow sequence
- `run_fixed_date_tests.sh` / `setup_and_test.sh`: date verification, exit codes, fixture setup
- `TEST_PLAN.md`: table names `recipes`, `meal_plan`
- `BUG_REPORT_ROOM_MIGRATION.md`: updated v2 source reference + `.addMigrations()` snippet

---

## Phase 2: Minimal Grocery Storage (Frequency Tracking) — ✅ DONE (on `feature/database-export`)

### 2.1 Data Model
- `GroceryItemEntity` — skuId, technicalArticleNumber (UNIQUE), nameShort, mainCategory, unitOfMeasure, standardUnitSize, xtraProductId
- `PurchaseLogEntity` — transactionId, groceryIdFk (FK CASCADE), quantityPurchased, effectivePricePerUom
- Room migration v1→v2 with indexes (technicalArticleNumber UNIQUE, mainCategory, groceryId)

### 2.2 DAOs + Repository
- `GroceryItemDao` / `PurchaseLogDao` — CRUD + frequency aggregates (`totalPurchases`, `totalQuantity`, `avgPricePerUom`, `lastPricePerUom`)
- `GrocerySyncRepository` — upsert on `technicalArticleNumber`, returns `SyncResult(inserted, updated, unchanged, conflicts)`

### 2.4a Manual JSON Import
- `ColruytJsonParser` — parses nested `products` array from Colruyt API
- `GrocerySyncRepository` — upsert on `technicalArticleNumber`
- Settings UI: Gear → SettingsDialog → "Import Grocery Data" (OpenDocument + application/json)
- Snackbar feedback with counts (inserted/updated/unchanged)

### 2.4b Colruyt API Ingestion Service
- `ColruytIngestionService` + impl — pagination `size=50`, `skip=0..productsFound`
- Headers matching Colruyt API (accept, x-cg-apikey, user-agent, etc.)
- `NetworkModule` — OkHttpClient (timeouts, logging)
- Parser maps `ColruytProduct` → `GroceryItem` (inlined, no cross-module deps)
- All unit tests pass, APK builds/installs

---

## 🔄 IN PROGRESS: Phase 2.4c — WebView Login Flow (User-Friendly Cookie Management)

### Problem
- Colruyt API requires authenticated session (Cookie header with `clpbff_session`)
- Session lasts ~2 months
- Manual cookie copy/paste is not user-friendly

### Solution: WebView-Based Login

```
Settings → "Connect Colruyt" → WebView (https://www.colruyt.be)
                                    ↓
                              User logs in (2FA, etc.)
                                    ↓
                        WebViewClient.onPageFinished → CookieManager.getCookie()
                                    ↓
                    EncryptedSharedPreferences.store("colruyt_cookies", cookies)
                                    ↓
                    ColruytIngestionService reads cookies for API calls
                                    ↓
                    On 401/expired → prompt re-login
```

### Components to Build

| Component | Location | Description |
|-----------|----------|-------------|
| `ColruytAuthManager` | `data/auth/ColruytAuthManager.kt` | Save/load/clear cookies from EncryptedSharedPreferences |
| `ColruytLoginActivity` | `app/.../ColruytLoginActivity.kt` | WebView with login flow, cookie extraction |
| Settings UI update | `ui/weekmenu/WeekMenuScreen.kt` | "Connect Colruyt" button + connection status |
| `ColruytIngestionService` update | `data/ingestion/ColruytIngestionService.kt` | Inject cookies from `ColruytAuthManager` |

### Cookie Storage
```kotlin
// EncryptedSharedPreferences (already used in MainActivity for theme)
val prefs = EncryptedSharedPreferences.create(...)
prefs.edit().putString("colruyt_session_cookies", cookieString).apply()
val cookies = prefs.getString("colruyt_session_cookies", "")
```

### WebView Login Detection
```kotlin
webView.webViewClient = object : WebViewClient() {
    override fun onPageFinished(view: WebView, url: String) {
        val cookies = CookieManager.getInstance().getCookie("https://www.colruyt.be")
        if (cookies != null && cookies.contains("clpbff_session")) {
            authManager.saveCookies(cookies)
            finish() // Close WebView, return to app
        }
    }
}
```

### Sync Integration
```kotlin
// In ColruytIngestionServiceImpl.ingestPage()
private fun buildHeaders(): Headers {
    val headers = Headers.Builder()
        // ... existing headers
        .add("cookie", authManager.getCookies() ?: "") // Add stored cookies
        .build()
    return headers
}
```

### Error Handling
- 401 Unauthorized → clear cookies, prompt re-login
- Network errors → exponential backoff retry

---

## 📋 FUTURE PHASES

### Phase 2.5: Category Normalizer
- Map Colruyt categories (`Bereidingen/Charcuterie/Vis/Veggie` → `Charcuterie`)
- Configurable mapping table

### Phase 2.6: Recipe Ingredient → Grocery Matcher
- Normalize ingredient text (`500g volkoren bloem` → qty=500, unit=g, item=bloem)
- Match strategy: exact TAN → category-filtered fuzzy → manual

### Phase 3: Xtra App Bridge
- Playwright automation for shopping list sync
- Human-paced requests (1.5-4s jitter, 30-60s breaks)
- Cache `productId` from search

---

## 🧪 TESTING STATUS

| Test Suite | Status |
|------------|--------|
| `:data:testDebugUnitTest` | ✅ Passing |
| `:app:testDebugUnitTest` | ✅ Passing |
| Instrumented tests | ⏳ Need WebView test device |

---

## 📁 KEY FILES

| File | Purpose |
|------|---------|
| `data/ingestion/ColruytIngestionService.kt` | API pagination + parser |
| `data/di/NetworkModule.kt` | OkHttpClient config |
| `data/sync/ColruytJsonParser.kt` | Domain parser (reference) |
| `domain/model/GroceryItem.kt` | SyncResult, SyncError |
| `data/repository/GrocerySyncRepositoryImpl.kt` | Upsert logic |
| `ui/weekmenu/WeekMenuScreen.kt` | SettingsDialog with import button |
| `ui/weekmenu/MainViewModel.kt` | importGroceryData() |
| `data/src/androidTest/assets/colruyt_test_data.json` | Test fixture |

---

## 🚀 NEXT SESSION START

```bash
# Start emulator (if not running)
~/Library/Android/sdk/emulator/emulator -avd Pixel_9_Pro -gpu host &

cd "/Volumes/Data 1/app-designs/mealplanner"
./gradlew assembleDebug
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
```

Then implement:
1. `ColruytAuthManager` (save/load cookies)
2. `ColruytLoginActivity` (WebView login)
3. Wire into Settings UI
4. Test with real Colruyt credentials