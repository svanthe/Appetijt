# Appetijt - Test Plan

## App Overview
**Appetijt** (v1.0.0-MVP) — Privacy-first, local-first Android meal planner. Multi-module Clean Architecture (app, data, domain, UI). Key flows: Share Intent → URL extraction → Web scraping → Room DB → Compose UI.

---

## 1. Existing Test Coverage (Unit/Integration)

| Module | Test Files | Focus |
|--------|-----------|-------|
| `:domain` | 5 use case tests, 2 model tests | Business logic, WorkResult, Recipe |
| `:data` | 9 test files | DAOs, RepositoryImpl, Scraper, Extractor, HtmlSanitizer, SourceExtractor, DatabaseExporter, Converters |
| `:ui` | 8 test files | ViewModel, WeekMenuScreen, WeekDaySelector, QuickShiftDialog, AddRecipeDialog, RecipeCard, RecipeLibraryDialog, Theme |
| `:app` | 1 test file | ShareActivityTest (androidTest) |

**Total: ~108 tests** (per README). Target: ≥90% logic coverage.

---

## 2. Test Categories & Scenarios

### 2.1 Unit Tests (JVM — `./gradlew test`)

#### Domain Layer
- **AddSharedRecipeUseCase** — success/failure paths, repository delegation
- **GetRecipesForDateUseCase** — date mapping, empty/loaded states
- **GetLibraryRecipesUseCase** — search query propagation, empty results
- **AddLibraryRecipeToDateUseCase** — duplicate handling, date validation
- **WorkResult** — Success/Failure sealed class equality, cause propagation
- **Recipe** — parcelable, equality, URL validation

#### Data Layer
- **MealPlanRepositoryImpl** — orchestrates extractor → scraper → DB; error mapping to WorkResult
- **RecipeScraper** — Jsoup parsing: title, thumbnail, ingredients, steps; network failure → Failure
- **SharedTextUrlExtractor** — regex extraction from plain text, multiple URLs, no URL
- **HtmlSanitizer** — XSS vectors (script, iframe, onerror), allowed tags preserved
- **SourceExtractor** — domain allowlist, unknown source → "Unknown"
- **DAOs (RecipeDao, MealEntryDao)** — insert, upsert, delete, queries by date, flow emissions
- **DateConverters** — LocalDate ↔ Long round-trip
- **DatabaseExporter** — export to URI, failure handling

#### UI Layer (ViewModel + State)
- **MainViewModel** — init loads week + library; selectDay shifts flow; shiftWeeks updates weekDates; saveSharedRecipe loading/error/success; deleteRecipe refreshes; moveRecipe updates date; searchLibrary debounces; exportDatabase loading/error
- **AppetijtState** — data class copy, default values

### 2.2 Instrumentation Tests (Android — `./gradlew connectedAndroidTest`)

| Test | Scenario |
|------|----------|
| `ShareActivityTest` | `ACTION_SEND` with text/plain → MainActivity.handleShareIntent → repository.addRecipeFromSharedText called |
| Compose UI tests (add) | WeekMenuScreen renders; WeekDaySelector highlights selected/planned; FAB opens AddRecipeDialog; swipe-to-dismiss deletes; long-press opens QuickShiftDialog; library dialog opens, searches, selects |

### 2.3 Manual / Exploratory Testing (Virtual Device)

#### A. Share Intent Ingestion
| # | Steps | Expected |
|---|-------|----------|
| 1 | In Chrome/any app, share a recipe URL (https://www.colruyt.be/..., https://www.ah.nl/...) to Appetijt | App opens (or resumes), shows loading, then recipe appears on selected day |
| 2 | Share plain text containing multiple URLs | First valid recipe URL extracted and scraped |
| 3 | Share non-recipe text (no URL) | Toast: "No text content found in the shared link." |
| 4 | Share from app that sends `EXTRA_SUBJECT` as title | Title pre-fills if scraper fails |
| 5 | Share while app is in background (process killed) | `onNewIntent` handles it, same flow |

#### B. Weekly Meal Plan Navigation
| # | Steps | Expected |
|---|-------|----------|
| 1 | Launch app → current week displayed, today selected | Week header shows month/year; today highlighted |
| 2 | Tap ◀ / ▶ arrows | Week shifts ±7 days; selector updates; recipes for new selected day load |
| 3 | Tap a different day in selector | `selectDay` called; recipes for that day load |
| 4 | Days with recipes show indicator dot | `getPlannedDatesFlow` emits correct set |

#### C. Recipe Management (CRUD)
| # | Steps | Expected |
|---|-------|----------|
| 1 | FAB → AddRecipeDialog → paste valid URL → Add | Scraping runs; success → recipe card appears on selected day |
| 2 | FAB → AddRecipeDialog → paste invalid URL → Add | Error message in list (WorkResult.Failure) |
| 3 | Swipe recipe card left → delete icon → confirm | `deleteRecipe` called; card animates out; day refreshes |
| 4 | Long-press recipe → QuickShiftDialog → pick another day | `moveRecipe` called; recipe removed from source day, appears on target day |
| 5 | Tap recipe card | Opens original URL in browser |

#### D. Archive / Library ('t Archief)
| # | Steps | Expected |
|---|-------|----------|
| 1 | Tap "'t Archief" button → dialog opens | Shows all saved recipes (libraryRecipes flow) |
| 2 | Type in search box | `searchLibrary` debounces; list filters |
| 3 | Tap a library recipe | `addLibraryRecipeToDate` → recipe added to selected day; dialog dismisses |
| 4 | Add same library recipe twice to same day | Duplicate handling (upsert or ignore) — no crash |

#### E. Export / Backup
| # | Steps | Expected |
|---|-------|----------|
| 1 | Tap download icon → system file picker → choose location | `DatabaseExporter.exportToUri` returns true; .db file written |
| 2 | Open exported .db with SQLite browser | Tables: `recipes`, `meal_plan`; data intact |

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:92bde00872181f90c19d4975a30ca67e3152d8c731241bbf8a570e9a576a97fd -->

#### F. Theme & Persistence
| # | Steps | Expected |
|---|-------|----------|
| 1 | Toggle system dark/light mode | App follows system (default) |
| 2 | Force-stop app → reopen | The displayed week starts at today, today is selected, and the library search query is empty |

<!-- /coderabbit-ai-generated:v1 -->

#### G. Edge Cases / Stress
| # | Steps | Expected |
|---|-------|----------|
| 1 | Rapid week shifts (◀◀◀▶▶▶) | No race conditions; final week correct |
| 2 | Share 5 recipes rapidly | All processed; no ANR; DB consistent |
| 3 | Scraper timeout (slow network) | Loading spinner → error message; no crash |
| 4 | Corrupted HTML (malformed) | HtmlSanitizer strips dangerous tags; title/thumb extracted if possible |
| 5 | Database full (simulate) | WorkResult.Failure surfaced to UI |

---

## 3. Test Execution Checklist

| Phase | Command | Gate |
|-------|---------|------|
| **Unit** | `./gradlew test` | All 108+ tests pass; coverage ≥90% (Jacoco) |
| **Instrumented** | `./gradlew connectedAndroidTest` (device running) | ShareActivityTest + Compose UI tests pass |
| **Lint** | `./gradlew lint` | No errors; warnings reviewed |
| **Manual** | Run scenarios in §2.3 on virtual device (API 34) | All ✅; file bugs for ❌ |

---

## 4. Virtual Device Setup

```bash
# Create AVD (API 34, arm64 for M-series)
avdmanager create avd -n test_mealplanner -k "system-images;android-34;default;arm64-v8a" --device "pixel_7"
# Launch
emulator -avd test_mealplanner -gpu swiftshader_indirect -no-snapshot-load
```

Install debug APK:
```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 5. Known Risks / Areas to Watch

| Area | Risk | Mitigation |
|------|------|------------|
| RecipeScraper (network) | Flaky external sites | MockWebServer in unit tests; timeout config |
| HtmlSanitizer | XSS bypass | OWASP test vectors in `HtmlSanitizerTest` |
| Share Intent | Process death / `onNewIntent` | Test both cold start and resume |
| Room migrations | Schema changes | Export/import test; `RoomDatabase.TestingSupport` |
| Coil image loading | Broken thumbnails | Placeholder/error drawables in RecipeCard |

---

## 6. Sign-off

| Role | Name | Date | Status |
|------|------|------|--------|
| QA Engineer | — | — | Pending |
| Developer | — | — | Pending |

---
*Generated from codebase inspection. Update as features evolve.*