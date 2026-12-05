# Appetijt — Implementation Plan (Fase 2+)

## Overview
Three core features + grocery intelligence bridge:
1. **Database Export** → Google Drive (SAF)
2. **Minimal Grocery Storage** → Frequency tracking
3. **Recipe → Grocery Matching** → Fuzzy + category-aware
4. **Xtra Shopping List Bridge** → Browser automation (Playwright) with bot mitigation

---

## Phase 1: Database Export (Google Drive)

### Goal
Safe, corruption-free export of `appetijt.db` to user's Google Drive via system picker.

### Steps
| Step | Task |
|------|------|
| 1.1 | Enforce `PRAGMA wal_checkpoint(FULL)` before file copy in DB access layer |
| 1.2 | Implement `ActivityResultContracts.CreateDocument("application/x-sqlite3")` |
| 1.3 | Stream `context.getDatabasePath("appetijt_database")` bytes to `Uri` via `ContentResolver.openOutputStream()` |

### Security
- 100% client-side, no OAuth, no intermediate servers
- Uses Android Storage Access Framework (SAF)

---

## Phase 2: Minimal Grocery Storage

### Data Model

#### `GroceryItem` (Reference Data)
```kotlin
@Entity(tableName = "grocery_items")
data class GroceryItem(
    @PrimaryKey(autoGenerate = true) val skuId: Long,
    @ColumnInfo(name = "technical_article_number") val technicalArticleNumber: String, // UNIQUE
    @ColumnInfo(name = "name_short") val nameShort: String,
    @ColumnInfo(name = "main_category") val mainCategory: String,
    @ColumnInfo(name = "unit_of_measure") val unitOfMeasure: String,
    @ColumnInfo(name = "standard_unit_size") val standardUnitSize: Double,
    @ColumnInfo(name = "xtra_product_id") val xtraProductId: String? = null // Cached from Xtra search
)
```

#### `PurchaseLog` (Volume Log — No Dates)
```kotlin
@Entity(tableName = "purchase_log")
data class PurchaseLog(
    @PrimaryKey(autoGenerate = true) val transactionId: Long,
    @ColumnInfo(name = "grocery_id_fk") val groceryIdFk: Long,
    @ColumnInfo(name = "quantity_purchased") val quantityPurchased: Double,
    @ColumnInfo(name = "effective_price_per_uom") val effectivePricePerUom: Double
)
```

#### Ingest (One-Time)
- Parse 228-item JSON → upsert into GroceryItem (dedupe on technicalArticleNumber)
- Populate PurchaseLog with quantities from RecentQuantityOfStockUnits / quantityPriceQuantity
Phase 3: Recipe → Grocery Matching
Ingredient Normalizer
fun normalize(ingredient: String): String =
    ingredient.lowercase()
        .replace(Regex("\\d+[.,]?\\d*\\s*(g|kg|ml|l|tl|el|st|s|stk)"), "")
        .trim()
Matcher Algorithm
normalize(recipe_ingredient)
    │
    ▼
[Exact substring on nameShort] ──► 1 match? ──► AUTO-MATCH
    │
    ├─ 0 matches ──► [Category-filtered fuzzy] ──► 1 match? ──► AUTO-MATCH
    │
    └─ >1 matches ──► AMBIGUOUS → Leave OPEN (manual fallback)
Domain Rules (Hardcoded)
Recipe Term
bloem
varkensspiering
uien, look, spinazie, aardappelen
pecorino, provolone
Output
- List<MatchedItem> → groceryId, quantity, matchedConfidence
- List<UnmatchedItem> → recipe text for manual clipboard
Phase 4: Xtra Shopping List Bridge (Browser Automation)
4.1 Auth — In-App WebView
Step	Task
4.1a	On app start: check CookieManager for clpbff_session
4.1b	If present → validate with HEAD https://www.colruyt.be/mijn-colruyt
4.1c	If valid → extract x-cg-apikey from cookie string
4.1d	If missing/expired → launch WebView to colruyt.be/login
4.1e	On success → persist cookie + API key to EncryptedSharedPreferences
4.2 ProductId Resolution (Batch, Human-Paced)
Playwright Persistent Context (Python Backend Service)
# Reuses browser profile with valid cookies
browser = await playwright.chromium.launch_persistent_context(
    user_data_dir="/data/xtra_profile",
    headless=True
)
Resolution Loop
async def resolve_all(page, items):
    for i, item in enumerate(unresolved):
        await asyncio.sleep(random.uniform(1.5, 4.0))  # Jitter
        if i % 12 == 0 and i > 0:
            await asyncio.sleep(random.uniform(30, 60))  # Coffee break
        
        await page.mouse.move(random.randint(100, 800), random.randint(100, 600))
        await page.fill('input[placeholder*="zoeken"]', item.nameShort)
        await page.keyboard.press("Enter")
        await page.wait_for_selector('[data-testid="product-card"]', timeout=10000)
        
        product_id = await page.eval_on_selector(
            '[data-testid="product-card"]', 'el => el.dataset.productId'
        )
        
        if product_id:
            item.xtraProductId = product_id
            db.update(item)
        else:
            failures.append(item)
Bot Mitigation Checklist
- ✅ Persistent browser profile (cookie reuse)
- ✅ Sequential only, no parallel
- ✅ Random delays 1.5-4s + 30-60s every 10-15
- ✅ Random mouse movement before search
- ✅ Exponential backoff on 429/bot page (60s → 120s → 300s)
- ✅ Immediate cache write on success
- ✅ Failures → manual clipboard fallback
4.3 Add to Shopping List
# POST https://apix.colruyt.be/gateway/emec.colruyt.bffsvc/cg/add-items-to-list
# Headers: Cookie: clpbff_session=...; x-cg-apikey=...
# Body: {"items": [{"productId": "...", "description": "...", "createdAt": "...", "updatedAt": "..."}]}
Architecture
Recipe URL
    │
    ▼
[Ingredient Extractor] → [Normalizer] → [Matcher] ──► Matched GroceryItems
    │                                                   │
    │                                                   ▼
    │                                          [ProductId Cache Check]
    │                                                   │
    │                                              ┌────┴────┐
    │                                              ▼         ▼
    │                                        Cached      Uncached
    │                                              │         │
    │                                              ▼         ▼
    │                                        [Add to List]  [Playwright Resolver]
    │                                              │         │
    │                                              ▼         ▼
    │                                        Success     Cache + Retry
    │                                              │
    ▼                                              ▼
[Unmatched → Clipboard] ◄──────────────── [Failures → Clipboard]
Open Decisions (Confirm Before Implementation)
1. Stack: Pure Android (Kotlin) + separate Python/Go backend for Playwright? Or desktop companion script?
2. Credential Storage: EncryptedSharedPreferences (Android) vs. encrypted SQLite?
3. Scheduling: On-demand button vs. WorkManager background sync?
4. Backend Hosting: Local machine (user runs script) vs. cloud function (Firebase/Cloud Run)?
File Structure (Proposed)
app/
├── src/main/java/.../export/          # Phase 1
├── src/main/java/.../grocery/         # Phase 2
│   ├── GroceryItem.kt
│   ├── PurchaseLog.kt
│   ├── GroceryDao.kt
│   └── GroceryRepository.kt
├── src/main/java/.../matcher/         # Phase 3
│   ├── IngredientNormalizer.kt
│   ├── GroceryMatcher.kt
│   └── DomainRules.kt
├── src/main/java/.../xtra/            # Phase 4 (Android side)
│   ├── XtraAuthWebView.kt
│   ├── XtraApiClient.kt
│   └── XtraSyncManager.kt
└── src/main/res/xml/preferences.xml   # EncryptedSharedPreferences config

backend/ (Python)
├── xtra_resolver/
│   ├── resolver.py
│   ├── playwright_context.py
│   └── requirements.txt
└── sync_service.py
Estimated Effort
Phase
1. Export
2. Storage
3. Matcher
4. Xtra Bridge
Save as IMPLEMENTATION_PLAN.md in project root.