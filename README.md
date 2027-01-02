# Appetijt (v1.0.0-MVP)

Appetijt is a privacy-focused, local-first Android application designed to help you manage your weekly meal plan. It specializes in seamless ingestion of recipes from third-party apps via the Android 'Share' intent, allowing you to curate your culinary life without external accounts or data tracking.

## Core Features

-   **'t Archief (The Archive)**: A searchable culinary library of every recipe you've ever planned. Easily browse your history and clone recipes back onto your current weekly schedule.
-   **Seamless Ingestion**: Share a recipe link from any app (grocery catalog apps, Dagelijkse Kost, Njam, HelloFresh, etc.) directly to Appetijt.
-   **Automated Scraping & Sanitization**: Automatically extracts titles and thumbnails from shared URLs with OWASP-aligned HTML sanitization to prevent XSS.
-   **Privacy First**: All data is stored locally in a Room database. No accounts, no cloud, no tracking.
-   **Modern Interaction**: Manage your week with intuitive swipe-to-dismiss actions and "Quick-Shift" dialogs to move meals between days instantly.
-   **Visual Identity**: A polished, retro-inspired UI featuring **Fraunces** typography and a tan/gold "Harvest" theme that adapts to light and dark modes.

## Architecture & Data Flow

Appetijt is built using a Multi-Module Clean Architecture approach, ensuring high maintainability and testability.

```mermaid
graph TD
    subgraph "External Apps"
        Share[Share Intent]
    end

    subgraph "App Layer (:app)"
        MA[MainActivity]
    end

    subgraph "Domain Layer (:domain)"
        UC[Use Cases]
    end

    subgraph "Data Layer (:data)"
        Repository[MealPlanRepository]
        Extractor[SharedTextUrlExtractor]
        Scraper[RecipeScraper]
        DB[(Room Database)]
    end

    subgraph "UI Layer (:ui)"
        VM[MainViewModel]
        UI[WeekMenuScreen]
    end

    Share -->|URL Text| MA
    MA -->|Invoke| UC
    UC -->|Handle| Repository
    Repository -->|1. Extract URL| Extractor
    Repository -->|2. Scrape Metadata| Scraper
    Repository -->|3. Save Entity| DB
    DB -->|Flow| VM
    VM -->|State| UI
```

## Tech Stack

-   **Language**: Kotlin 1.9+
-   **UI**: Jetpack Compose (Material 3)
-   **Database**: Room (Local SQLite)
-   **Network/Scraping**: OkHttp3 + Jsoup
-   **Image Loading**: Coil
-   **Testing**: JUnit 4, MockK, Turbine, Robolectric (SDK 33 pinned)

## Project Structure

-   `:app`: Entry point, Activity lifecycle, and manual DI container.
-   `:data`: Room Entities, DAOs, Network Scrapers, and Repository implementations.
-   `:domain`: Pure Kotlin business logic, Use Cases, and Repository interfaces.
-   `:ui`: Reusable Compose components, Themes (Fraunces), and Screen state management.

## Development Guide: Adding a Feature

To maintain the architectural integrity of Appetijt, follow this flow when adding new functionality (e.g., a "Rate Recipe" feature):

```mermaid
sequenceDiagram
    participant UI as :ui (Compose/ViewModel)
    participant Domain as :domain (UseCase)
    participant Repo as :domain (Repository Interface)
    participant Data as :data (Repository Impl)
    participant DB as :data (Room/DAO)

    UI->>Domain: 1. Invoke action (e.g. RateRecipeUseCase)
    Domain->>Repo: 2. Call abstract method
    Repo->>Data: 3. Execute implementation
    Data->>DB: 4. Perform I/O or Scrape
    DB-->>UI: 5. Flow updates UI automatically
```

1.  **Define the Requirement**: If it involves data, start in `:domain` by defining a new `UseCase` and adding the necessary method to `MealPlanRepository` (the interface).
2.  **Implement Logic**: In `:data`, update `MealPlanRepositoryImpl` to handle the new logic. Update Room Entities/DAOs if needed.
3.  **Update UI State**: In `:ui`, add the corresponding action to the `ViewModel`. The `ViewModel` should update the `StateFlow` which the Compose screens observe.
4.  **Verify**: Every new path in `:data` or `:ui` should have a corresponding unit test to maintain the 90%+ coverage.

## Quality & Testing

Appetijt maintains a high standard of quality with over **90% logic coverage** across all modules.

-   **Total Tests**: 108 passing tests.
-   **Environment**: Optimized for JDK 21 with `-noverify` and JVM internal API exposures for stable Robolectric instrumentation.

### Running Tests
To run the full suite with coverage:
```bash
./gradlew test
```

## Getting Started

### Prerequisites
- Android Studio Ladybug (or newer)
- **JDK 21** (Required for build and test stabilization)

### Building
```bash
./gradlew assembleDebug
```

### Grocery Account Sync (Optional)
Grocery catalog sync uses the configured grocery provider's product search API and requires an `x-cg-apikey` header value. Configure it in `local.properties` (not committed) or via an environment variable:

```properties
groceryApiKey=your-key-here
```

or `GROCERY_API_KEY=your-key-here`. Then use **Settings → Connect account** to sign in through the provider's own WebView login (including 2FA). The resulting catalog session cookie string (which includes `clpbff_session`) is stored encrypted with `EncryptedSharedPreferences`; the WebView cookie jar is cleared after capture so cookies are not retained separately by WebView, and no provider credentials are stored by Appetijt. You can also import a grocery product JSON file manually from Settings.

## Backup, Restore & App Version Compatibility

Use **Settings → Data Management → Export Database** to keep a local backup of your database and **Settings → Data Management → Import Database** to restore it. Appetijt's local Room database schema is currently **version 4** (this is separate from the app's release version). Backups are **forward-compatible only**:

- A newer schema version can restore backups written by earlier schema versions; supported older schemas are migrated during import.
- An older schema version cannot open a newer database or restore a newer backup. In particular, an app build on schema v3 cannot open the schema-v4 database or restore a schema-v4 backup.
- A schema-v3-readable export is not provided. If you may need to roll back to an older app build, export your current database before upgrading.

### Rolling back to an older app version

If an upgrade goes badly wrong and you need to revert:

1. If the upgraded app can still start, export a separate backup of its current state first. Clearing app data permanently deletes post-upgrade changes, which a pre-upgrade backup cannot recover.
2. Remove the newer Appetijt installation before installing the older build: uninstalling removes both the newer package and its on-device database. (For a debug build installed via adb, `adb install -d` can downgrade in place, but only for debuggable packages; if you use it, clear Appetijt's app data via Android Settings → App info → Storage → Clear storage before starting the older build so it does not try to open the retained v4 database.)
3. Install the older app version.
4. Use **Settings → Data Management → Import Database** to restore the most recent compatible backup taken before the upgrade.

Changes made after upgrading (including recipe ingredients) are not recoverable in v3.

## License

Appetijt is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

See the [LICENSE](LICENSE) file for details.
