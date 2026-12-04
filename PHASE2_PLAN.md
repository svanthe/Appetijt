# Appetijt - Phase 2.4+ Implementation Plan & Current State

## ✅ COMPLETED (as of 2026-11-22)

### Phase 1: Database Backup/Restore
- Export to Google Drive (`CreateDocument` + `application/octet-stream`)
- Import from Google Drive (`OpenDocument` + `*/*`)
- WAL checkpoint on both operations
- Bottom FAB row: Export (⤓), Import (⤒), Add Recipe (+)
- Snackbar feedback for success/failure
- All unit tests passing

### Phase 2.1-2.3: Grocery Data Model + Migration
- `GroceryItemEntity` (skuId, technicalArticleNumber, nameShort, mainCategory, unitOfMeasure, standardUnitSize, xtraProductId)
- `PurchaseLogEntity` (FK to GroceryItem, CASCADE DELETE)
- DAOs with CRUD + frequency aggregates (`totalPurchases`, `totalQuantity`, `avgPricePerUom`, `lastPricePerUom`)
- Room migration v1→v2 with proper indexes
- All tests passing

### Phase 2.4a: Manual JSON Import (File Picker)
- `ColruytJsonParser` - parses Colruyt API format (nested `products` array)
- `GrocerySyncRepository` + impl - upserts on `technicalArticleNumber`
- Settings UI: Gear icon → SettingsDialog → "Import Grocery Data" button
- File picker (`OpenDocument` + `application/json`)
- Snackbar feedback with counts (inserted/updated/unchanged)
- Test asset: `data/src/androidTest/assets/colruyt_test_data.json` (1 product wrapper)

### Phase 2.4b: Colruyt API Ingestion Service
- `ColruytIngestionService` + `ColruytIngestionServiceImpl`
- Pagination: `size=50`, `skip=0..productsFound` (from `productsFound` field)
- Headers matching your curl (accept, x-cg-apikey, user-agent, etc.)
- `NetworkModule` provides configured `OkHttpClient` (timeouts, logging)
- Parser inlined (no cross-module deps): maps ColruytProduct → GroceryItem
- All unit tests pass, APK builds/installs

---

## 🔄 IN PROGRESS / NEXT: WebView Login Flow (User-Friendly Cookie Management)

### Problem
- Colruyt API requires authenticated session (Cookie header)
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