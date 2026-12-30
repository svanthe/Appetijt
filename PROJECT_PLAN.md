# Appetijt — Project Plan (Revised 2026-12-30)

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
- **Phase 2.6: Recipe→Grocery Matcher** — Merged via PR #34 (`feature/phase2.6-recipe-grocery-matcher`); UI wiring merged via PRs #50/#51, manual end-to-end verification pending
- **Phase 3.1a: Recipe ingredient storage** — Merged via PR #43 (`feature/phase3.1a-recipe-ingredients`); Room v4 schema, ingredient converter/bounds, and `MIGRATION_3_4`
- **Phase 3.2a: JSON-LD ingredient extraction** — Merged via PR #47 (`feature/phase3.2a-jsonld-ingredients`); extract ingredient lines from URL-matched JSON-LD `Recipe` nodes
- **Phase 3.2b: Multi-recipe JSON-LD selection hardening** — Merged via PR #64 (`feature/phase3.2b-jsonld-selection`); canonical → final → requested URL precedence, base/relative URL resolution, tracking-query filtering, URL-like `@id` / `mainEntityOfPage` identities, safe single-recipe URL-less fallback with fail-closed node/depth/script bounds, nested Recipe traversal, duplicate-node preference, and Colruyt fixture; closes #48/#49. Follow-up #65 (filtering opaque `@id` values inside `mainEntityOfPage` objects) closed via PR #67 under 3.2c.
- **Phase 3.3a: Metadata-only reads + hydration** — Merged via PR #50 (`feature/phase3.3a-metadata-reads`); metadata-only library/day reads, bounded hydration, on-demand `getRecipeById`, stale-selection guards, and Match state/hydration in `MainViewModel`
- **Phase 3.3a follow-up: negative-ID hydration** — Merged via PR #54 (`fix/issue-52-negative-id-hydration`); metadata-only recipes hydrate stored ingredients for date addition and matching regardless of ID sign, and unset `id == 0` rows fail via the stale-selection guard instead of silently dropping ingredients
- **Phase 3.3b: Match UI wiring** — Merged via PR #51 (`feature/phase3.3b-match-ui`); Match action and ingredient count on `RecipeCard`, `IngredientMatchDialog`, `WeekMenuScreen` dialog hosting, and Compose coverage
- **Phase 3.5a / 3.1b: Current-v4 restore validation** — Merged via PR #55 (`feature/phase3.5a-v4-restore-validation`); `DatabaseExporter.importFromUri` validates all current-v4 table columns/defaults, FKs (including `ON UPDATE`), strict indexes/PK autoindexes, and ingredient bounds before replacing the live database; regression tests assert rejection leaves the live DB readable. Follow-up review fixes landed in `24f6771` and `0e337ea`.
- **Rollback compatibility decision (#45)** — Closed as documented constraint via PR #58: backups are forward-only, restore of legacy v1/v2/v3 backups remains supported, and users should export before upgrading to enable rollback.
- **Phase 3.3c tracking (#59) and #56 deferral** — Merged via PRs #57/#60: #56 moved to Phase 4 backlog; #59 (top-bar declutter / remove redundant hamburger) linked under optional 3.3c.
- **Phase 3.4a: Bounded catalog/TAN reads and matcher inputs** — Merged via PR #62 (`feature/phase3.4a-catalog-bounds`); caps stored catalog at 25,000 items (JSON import rejects overflow, paginated sync caps new inserts but allows updates), fails fast on oversized declared/returned ingestion sizes, truncates oversized retained fields and skips oversized identifiers (#33 row-size hardening), bounds Match/TAN DAO reads with byte/char projections while preserving NULs, resolves trimmed/Unicode TAN fallbacks via case-insensitive equality and a batched fallback scan, enforces recipe line/batch/concurrency limits (#41) and surfaces `INGREDIENT_TOO_LONG` in the match dialog.
- **Phase 3.2c: Scraper URL/timeout/reference-budget hardening + #65** — Merged via PR #67 (`feature/phase3.2c-scraper-hardening`); RFC-minimal URL matching (IDN/punycode + NFC hosts, default-port equivalence, dot segments including percent-encoded dots, percent-encoding/Unicode equivalence, tracking-query filtering, scheme/query-order/trailing-slash significance, `%2F` distinct from `/`), 30s OkHttp `callTimeout` mapped to timeout `NETWORK_ERROR`, strict trimmed `http`/`https` `HttpUrl` validation, shared per-document reference budgets with fail-closed URL-less fallback, and filtering opaque `@id` values inside `mainEntityOfPage` objects (closes #65).

### ✅ Phase 1.2: Import/Restore — **COMPLETED**
**Implemented** — `DatabaseExporter.importFromUri(uri)`:
- Validates database integrity (PRAGMA integrity_check)
- Validates Appetijt schema (recipes, meal_plan tables)
- Validates Room compatibility (current schema v4, plus legacy v1/v2/v3 backups via `V1_IDENTITY_HASH`/`V2_IDENTITY_HASH`/`V3_IDENTITY_HASH` + migrations)
- Validates complete current-v4 column/default/FK/index structure and ingredient bounds (legacy backups keep permissive column checks and migrate on open)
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
- Match UI wiring merged via PRs #50/#51; manual end-to-end verification still pending.
- CodeRabbit remarks from PR #34 logged as follow-up issues #35–#41.

---

## 🔄 Phase 3 Re-Scoped Plan (2026-12-28)

PR #42 (`feature/phase3-matcher-ui`) grew beyond "match UI wiring" and accumulated several independent hardening efforts (scraper URL canonicalization, catalog/TAN limits, backup/restore validation, durable deferred-share replay and a v5 completion table). It will not be merged. Keep the branch/commits as salvage reference and rebuild Phase 3 from `master` as smaller, independently reviewable PRs.

### Guiding decisions
- **Drop the deferred-share queue from Phase 3** unless it becomes an explicit product requirement. If a share arrives during restore, use a simple deterministic behavior (or a small in-memory/temporary guard) and defer durable cross-store idempotency to its own epic. This removes the v5 `processed_share_requests` table, queue persistence, restore handoff reconciliation, and most of the recent restore edge cases.
- **Do not mix backup/restore schema hardening with matcher UI wiring.** Restore validation changes get their own PR(s) with their own compatibility tests.
- **Do not bundle normalizer/category heuristics with the first UI wiring PR.** The core flow should work with the existing Phase 2.6 matcher; quality refinements follow separately.
- Every phase starts from `master`, has a focused diff, and lands only when `./gradlew test assembleDebug` and a fresh local/remote CodeRabbit review are clean.

### Refined phases and further-split evaluation

| Phase | Scope | Suggested split | Is a further split worthwhile? |
|-------|-------|-----------------|---------------------------------|
| **3.1 Recipe ingredient storage** | Add `Recipe.ingredients` in Room v4, converter/bounds, `MIGRATION_3_4`, DAO/repository mapping | **3.1a** schema/entity/converter/migration + tests (done, PR #43); **3.1b** full v4 restore validation (#44, done PR #55) + rollback compatibility decision (#45 closed as documented constraint: forward-only restore, export before upgrade) | **3.1a: one PR** (small, cohesive). **3.1b: separate PR** because restore validation caused most review churn; v3-readable export rejected as not worth the complexity for a local-only app. |
| **3.2 Scraper ingredient extraction** | Extract recipe ingredient lines from JSON-LD and persist them through the existing scrape/save flow | **3.2a** JSON-LD object collection + ingredient extraction + simple requested-URL match + basic script/size/depth/ingredient bounds (done, PR #47); **3.2b** multi-recipe URL selection hardening (final URL, canonical, relative/base, query tracking, duplicate nodes, precedence; #48, #49; done, PR #64); **3.2c** URL normalization/timeout/truncation-marker hardening (Unicode, percent escapes, IDN, ports, dot segments, call timeout, reference budgets) + follow-up #65 (filter opaque `@id` values inside `mainEntityOfPage` objects), done PR #67 | **Yes for 3.2b/3.2c.** 3.2a shipped with basic matching; URL edge cases are independent follow-ups. 3.2b landed in PR #64; 3.2c landed in PR #67 (closed #65). |
| **3.3 Matcher UI wiring** | Wire existing Phase 2.6 matcher into week menu: Match button, dialog, ViewModel state, ingredient counts | **3.3a** metadata-only library/day reads (#46) + bounded hydration + on-demand `getRecipeById`, stale-selection guards, and Match state/hydration in `MainViewModel` (done, PR #50); **3.3a follow-up #52** negative-ID metadata hydration (done, PR #54); **3.3b** Match action + `IngredientMatchDialog` + `WeekMenuScreen` host + card count/error UX + tests (done, PR #51); **3.3c** optional remaining UX polish (#59 week-menu top-bar declutter / remove redundant hamburger menu) | **3.3a/3.3b landed as focused PRs** (plus #52 follow-up PR #54). 3.3c is optional polish after manual verification. |
| **3.4 Catalog matching hardening** | Make production Match safe against large/legacy catalogs | **3.4a** bounded catalog reads + ingestion/import cardinality limits + Unicode/trimmed TAN fallback (done, PR #62; closes #41 and addresses #33 row-size hardening); **3.4b** matcher quality (negation alternatives, category overrides, truncation safeguards, descriptor handling; #35–#40) | **Yes: 3.4a is security/availability** and landed in PR #62 before making Match broadly available; **3.4b is quality** and can be a follow-up. |
| **3.5 Backup/restore hardening** | Strengthen current-version restore validation without changing product scope | **3.5a** current-v4 schema/default/column/FK/index validation (#44, done PR #55); **3.5b** import normalization + legacy preflight ordering + NUL/bounds checks | **Yes if findings are unrelated.** 3.5a landed with 3.1b; remaining legacy restore hardening stays in 3.5b after Phase 3 UI is merged. |
| **3.6 Deferred share queue (optional, not in Phase 3)** | Persist share intents during restore, atomic completion, restore handoff | Split only if required: queue storage, request-ID completion table, restore reconciliation | **Recommend dropping entirely for now.** If later required, treat as its own multi-PR epic; do not mix with matcher UI. |
| **4 Grocery List Bridge** | Playwright bridge | Unchanged | Later. |

### Remaining order after 3.1a, 3.2a/3.2b, 3.3a/3.3b, #52, #44, and 3.4a merged
1. **3.4b, 3.5b** Hardening/quality follow-ups (#33 `setup_and_test.sh` hash item, #35–#40, etc.).
2. **3.3c** Optional UI polish after manual end-to-end verification: top-bar declutter and redundant hamburger menu removal (#59).
3. **3.6** Deferred queue only if a real requirement emerges.
4. **4** Grocery List Bridge (Playwright); deferred metadata cleanup #56 lives in the Phase 4 backlog.

Previously completed: #48/#49 via 3.2b (PR #64), #52 (PR #54), #44 (PR #55), #45 closed as documented rollback constraint (PR #58), #56 deferred to Phase 4 (PR #57), #59 linked under 3.3c (PR #60), #41 and #33 row-size hardening via 3.4a (PR #62), #65 and 3.2c via PR #67.

---

## 📋 FUTURE PHASES (Not Started)

| Phase | Task | Status |
|-------|------|--------|
| 2.6 | Recipe→Grocery Matcher | ✅ Done (PR #34; Match UI wired via #50/#51; manual verification pending) |
| 3.1 | Recipe ingredient storage + backup compatibility | 3.1a done (PR #43); 3.1b done (#44, PR #55); #45 closed as documented rollback constraint (PR #58, forward-only restore) |
| 3.2 | Scraper ingredient extraction | 3.2a done (PR #47); 3.2b done (#48, #49, PR #64); 3.2c done (PR #67, closes #65) |
| 3.3 | Matcher UI wiring | 3.3a done (PR #50); 3.3b done (PR #51); #52 done (PR #54); optional 3.3c polish (#59); manual verification pending |
| 3.4 | Catalog/matcher hardening | 3.4a done (PR #62); 3.4b planned (#35–#40) |
| 3.5 | Backup/restore hardening | 3.5a done (#44, PR #55); 3.5b planned |
| 3.6 | Deferred share queue | Optional / not planned |
| 4 | Grocery List Bridge (Playwright) | Not Started |

Deferred to Phase 4 backlog: **#56** — align `hasIngredients` metadata with converter empty-list handling so whitespace-only imported ingredients skip hydration reads (low-value performance cleanup, not a release gate).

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
| `data/scraper/RecipeScraper.kt` | JSON-LD recipe ingredient extraction |
| `data/repository/MealPlanRepositoryImpl.kt` | Metadata-only recipe reads, bounded hydration, stale-selection guards |
| `ui/weekmenu/WeekMenuScreen.kt` | Week menu, Match dialog host, and SettingsDialog with grocery account + import UI |
| `ui/weekmenu/MainViewModel.kt` | importGroceryData(), syncCatalog(), connection state, Match state/hydration |
| `ui/components/RecipeCard.kt` | Recipe card, Match action, ingredient count |
| `ui/components/IngredientMatchDialog.kt` | Match progress, results, manual-match entries, and errors |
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

Phase 2.6 (PR #34), 3.1a (PR #43), 3.2a (PR #47), 3.2b (#48/#49, PR #64), 3.3a/3.3b (PRs #50/#51), #46, #52 (PR #54), #44 (PR #55), #45 docs (PR #58), #56 deferral (PR #57), #59 tracking (PR #60), 3.4a (PR #62), and 3.2c/#65 (PR #67) are merged/closed on master. PR #42 remains salvage-only and will not be merged. Manual end-to-end verification of the Match flow is still pending. Next up: **3.4b** matcher quality (#35–#40), then 3.5b hardening (#33 `setup_and_test.sh` hash item), and optional 3.3c polish (#59). Tracked follow-ups: #33, #35–#40, #59, #56 (deferred to Phase 4).