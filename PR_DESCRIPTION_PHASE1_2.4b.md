# PR #1: Grocery Backup/Restore + Colruyt Ingestion (Phases 1–2.4b)

## Summary
Implements database backup/restore via Google Drive (Storage Access Framework) and automated Colruyt grocery data ingestion from their private API. Includes manual JSON import fallback and full Room schema migration.

---

## Changes by Phase

### Phase 1: Database Backup/Restore (Google Drive)
- **Export**: `CreateDocument` intent with `application/octet-stream` → WAL checkpoint → copy DB to SAF URI
- **Import**: `OpenDocument` intent with `*/*` → WAL checkpoint → copy SAF URI to DB → re-open database
- **UI**: Bottom FAB row (Export ⤓, Import ⤒, Add Recipe +)
- **Feedback**: Snackbar messages for success/failure with row counts

### Phase 2.1–2.3: Grocery Data Model + Migration
- **Entities**:
  - `GroceryItemEntity` — skuId (PK), technicalArticleNumber (UNIQUE), nameShort, mainCategory, unitOfMeasure, standardUnitSize, xtraProductId
  - `PurchaseLogEntity` — id (auto), groceryId (FK → GroceryItem.skuId, CASCADE), quantityPurchased, effectivePricePerUom
- **DAOs**: Full CRUD + frequency aggregates (`totalPurchases`, `totalQuantity`, `avgPricePerUom`, `lastPricePerUom`)
- **Migration v1→v2**: Creates both tables with indexes (technicalArticleNumber UNIQUE, mainCategory, groceryId)

### Phase 2.4a: Manual JSON Import
- **Settings UI**: Gear icon → SettingsDialog → "Import Grocery Data" button
- **File picker**: `OpenDocument` + `application/json`
- **Parser**: `ColruytJsonParser` (domain module) — parses nested `products` array from Colruyt API format
- **Sync**: `GrocerySyncRepository.upsertAll()` — upserts on `skuId`, returns `SyncResult` (inserted/updated/unchanged)
- **Feedback**: Snackbar with counts

### Phase 2.4b: Colruyt API Ingestion Service
- **Service**: `ColruytIngestionService` + `ColruytIngestionServiceImpl` (data module)
- **Pagination**: `size=50`, `skip=0..productsFound` (from `productsFound` field in response)
- **Headers**: Matches user's curl (accept, x-cg-apikey, user-agent, sec-ch-ua, cookie placeholder)
- **Parser**: Inlined in service (avoids cross-module dependency) — maps ColruytProduct → GroceryItem
- **Network**: `NetworkModule` provides `OkHttpClient` (15s timeouts, HttpLoggingInterceptor)

---

## Key Files Added/Modified

| File | Change Type |
|------|-------------|
| `data/src/main/kotlin/.../local/entity/GroceryItemEntity.kt` | New |
| `data/src/main/kotlin/.../local/entity/PurchaseLogEntity.kt` | New |
| `data/src/main/kotlin/.../local/dao/GroceryItemDao.kt` | New |
| `data/src/main/kotlin/.../local/dao/PurchaseLogDao.kt` | New |
| `data/src/main/kotlin/.../local/AppetijtDatabase.kt` | Modified (migration + entities) |
| `data/src/main/kotlin/.../sync/ColruytJsonParser.kt` | New (domain module) |
| `data/src/main/kotlin/.../repository/GrocerySyncRepository.kt` | New (interface) |
| `data/src/main/kotlin/.../repository/GrocerySyncRepositoryImpl.kt` | New |
| `data/src/main/kotlin/.../ingestion/ColruytIngestionService.kt` | New |
| `data/src/main/kotlin/.../ingestion/ColruytIngestionServiceImpl.kt` | New |
| `data/src/main/kotlin/.../di/NetworkModule.kt` | New |
| `data/src/main/kotlin/.../export/DatabaseExporter.kt` | New |
| `app/src/main/kotlin/.../MainActivity.kt` | Modified (SAF launchers) |
| `ui/src/main/kotlin/.../weekmenu/WeekMenuScreen.kt` | Modified (FAB row + SettingsDialog) |
| `ui/src/main/kotlin/.../weekmenu/MainViewModel.kt` | Modified (importGroceryData) |
| `domain/src/main/kotlin/.../model/GroceryItem.kt` | New (domain model + SyncResult/SyncError) |
| `data/src/androidTest/assets/colruyt_test_data.json` | New (test fixture, 1 product) |

---

## Testing

| Test Suite | Status |
|------------|--------|
| `:data:testDebugUnitTest` | ✅ Passing (DAO tests, parser tests, sync tests) |
| `:app:testDebugUnitTest` | ✅ Passing (ViewModel tests) |
| Instrumented tests | ⏳ ColruytJsonParser test uses test asset |

### Manual Verification
- APK builds: `./gradlew assembleDebug`
- Installs on emulator/device: `adb install app-debug.apk`
- Export → Google Drive → Import roundtrip works
- Manual JSON import: Settings → Import Grocery Data → picks test JSON → shows inserted count

---

## Configuration Notes
- **Kotlin**: 1.9.22
- **Compose Compiler**: 1.5.10 (requires `suppressKotlinVersionCompatibilityCheck=true` in `gradle.properties`)
- **UI module**: Explicit `ui-text`/`ui-graphics`/`ui-unit` deps (1.6.7) to avoid version conflicts

---

## Out of Scope (Future PRs)
- **Phase 2.4c**: WebView login flow for cookie management (separate PR)
- **Phase 2.5**: Category normalizer (Colruyt → app categories)
- **Phase 2.6**: Recipe ingredient → grocery matcher
- **Phase 3**: Xtra app bridge (Playwright automation)

---

## Review Checklist
- [ ] Room migration v1→v2 runs correctly on existing installs
- [ ] SAF export/import handles edge cases (cancelled picker, permission denied)
- [ ] Colruyt API headers are complete (cookie injection TODO in Phase 2.4c)
- [ ] Parser handles missing/null fields gracefully (fallbacks in place)
- [ ] Upsert logic: `skuId` as PK + `technicalArticleNumber` UNIQUE prevents duplicates
- [ ] No date fields in PurchaseLog (by design — frequency only)
- [ ] ProGuard/R8 rules not needed (no reflection in new code)

---

## Deployment
- Min SDK: 24 (Android 7.0)
- Target SDK: 34
- No new permissions required (SAF uses system picker)
- APK size impact: ~200KB (OkHttp + Gson already in deps)
