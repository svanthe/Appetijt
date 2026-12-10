# Appetijt — Project Plan (Revised 2026-12-10)

## Current State Summary

### ✅ COMPLETED & MERGED TO MASTER
- **Phase 1: Database Export/Import** — Export via SAF `CreateDocument` with VACUUM INTO / checkpoint+copy fallback
- **Room Migration v2→v1** — `MIGRATION_2_1` drops `grocery_items`/`purchase_log`, registered in `AppetijtDatabase`
- **Move Recipe Bug** — Fixed `selectDay(toDate)` + `loadWeekState()`, added `recipeExistsOnDate` check
- **Maestro/QA Fixes** (PR #3) — All CodeRabbit findings addressed

### ✅ Phase 1.2: Import/Restore — **COMPLETED**
**Implemented** — `DatabaseExporter.importFromUri(uri)`:
- Validates database integrity (PRAGMA integrity_check)
- Validates Appetijt schema (recipes, meal_plan tables)
- Validates Room compatibility (user_version = 1, identity_hash from room_master_table)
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

## ❌ Phase 2: Minimal Grocery Storage (Frequency Tracking) — **NOT STARTED**

### 2.1 Data Model — NOT STARTED
| Entity | Fields |
|--------|--------|
| `GroceryItemEntity` | skuId (PK), technicalArticleNumber (UNIQUE), nameShort, mainCategory, unitOfMeasure, standardUnitSize, xtraProductId |
| `PurchaseLogEntity` | transactionId (PK), groceryIdFk (FK CASCADE), quantityPurchased, effectivePricePerUom |

### 2.2 DAOs + Repository — NOT STARTED
- `GroceryItemDao` / `PurchaseLogDao` — CRUD + frequency aggregates (`totalPurchases`, `totalQuantity`, `avgPricePerUom`, `lastPricePerUom`)
- `GrocerySyncRepository` — upsert on `technicalArticleNumber`, returns `SyncResult(inserted, updated, unchanged, conflicts)`

### 2.4a Manual JSON Import (File Picker) — NOT STARTED
- `ColruytJsonParser` — parses nested `products` array from Colruyt API
- `GrocerySyncRepository` — upsert on `technicalArticleNumber`
- Settings UI: Gear → SettingsDialog → "Import Grocery Data" (OpenDocument + application/json)
- Snackbar feedback with counts (inserted/updated/unchanged)

### 2.4b Colruyt API Ingestion Service — NOT STARTED
- `ColruytIngestionService` + impl — pagination `size=50`, `skip=0..productsFound`
- Headers matching Colruyt API (accept, x-cg-apikey, user-agent, etc.)
- `NetworkModule` — OkHttpClient (timeouts, logging)
- Parser maps `ColruytProduct` → `GroceryItem` (inlined, no cross-module deps)

---

## 🔄 NEXT: Phase 2.4c — WebView Login Flow (User-Friendly Cookie Management)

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

## 📋 FUTURE PHASES (Not Started)

| Phase | Task | Status |
|-------|------|--------|
| 2.5 | Category Normalizer | Not Started |
| 2.6 | Recipe→Grocery Matcher | Not Started |
| 3 | Recipe→Grocery Matcher (full pipeline) | Not Started |
| 4 | Xtra Bridge (Playwright) | Not Started |

---

## 📁 KEY FILES (Current & Planned)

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
4. Wire into Settings UI
5. Test with real Colruyt credentials