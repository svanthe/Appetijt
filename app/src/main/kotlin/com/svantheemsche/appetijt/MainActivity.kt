/*
 * Appetijt: A local-first meal planning Android application.
 * Copyright (C) 2026 Stefan Van Theemsche
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.svantheemsche.appetijt

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.withTransaction
import androidx.lifecycle.lifecycleScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.data.auth.GroceryAuthManagerImpl
import com.svantheemsche.appetijt.data.di.NetworkModule
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.ingestion.GroceryIngestionService
import com.svantheemsche.appetijt.data.ingestion.GroceryIngestionServiceImpl
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.repository.GrocerySyncRepositoryImpl
import com.svantheemsche.appetijt.data.repository.MealPlanRepositoryImpl
import com.svantheemsche.appetijt.data.repository.RecipeGroceryMatcherRepositoryImpl
import com.svantheemsche.appetijt.data.scraper.RecipeScraper
import com.svantheemsche.appetijt.data.share.SharedTextUrlExtractor
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import com.svantheemsche.appetijt.ui.theme.AppetijtTheme
import com.svantheemsche.appetijt.ui.weekmenu.MainViewModel
import com.svantheemsche.appetijt.ui.weekmenu.WeekMenuScreen
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDate

@OptIn(ExperimentalComposeUiApi::class)
class MainActivity : ComponentActivity() {

    lateinit var repository: MealPlanRepository
    private lateinit var mainViewModel: MainViewModel
    internal lateinit var databaseExporter: DatabaseExporter
    internal lateinit var grocerySyncRepository: GrocerySyncRepository
    internal lateinit var groceryIngestionService: GroceryIngestionService
    internal lateinit var authManager: GroceryAuthManager
    internal lateinit var recipeGroceryMatcherRepository: RecipeGroceryMatcherRepository

    private val groceryLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            mainViewModel.notifyCatalogConnected()
        } else {
            mainViewModel.refreshCatalogConnection()
        }
    }

    private val importGroceryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { mainViewModel.importGroceryData(it) }
    }

    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-sqlite3")) { uri: Uri? ->
        uri?.let {
            mainViewModel.exportDatabase(it)
        }
    }

    private val importDocumentLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        Timber.d("Import document launcher callback fired, uri: $uri")
        uri?.let {
            Timber.d("Calling importDatabase with uri: $it")
            importFromUri(it)
        } ?: run {
            Timber.w("Import document launcher returned null uri")
        }
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch {
            // Successful imports reinitialize via MainViewModel's onImportSuccess callback.
            mainViewModel.importDatabase(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Timber.d("onCreate called")

        initializeTheme()
        initializeDependencies()
        GroceryWebViewCleanup.clearIfPending(applicationContext)

        mainViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MainViewModel(
                    mealPlanRepository = repository,
                    getRecipesForDateUseCase = GetRecipesForDateUseCase(repository),
                    addSharedRecipeUseCase = AddSharedRecipeUseCase(repository),
                    getLibraryRecipesUseCase = GetLibraryRecipesUseCase(repository),
                    addLibraryRecipeToDateUseCase = AddLibraryRecipeToDateUseCase(repository),
                    databaseExporter = databaseExporter,
                    grocerySyncRepository = grocerySyncRepository,
                    groceryIngestionService = groceryIngestionService,
                    authManager = authManager,
                    recipeGroceryMatcherRepository = recipeGroceryMatcherRepository,
                    pendingShareStore = SharedPreferencesPendingShareStore(applicationContext)
                ) as T
            }
        })[MainViewModel::class.java]

        // Set callback to reinitialize dependencies after successful import
        // This callback survives activity recreation because it's stored in the ViewModel
        // Runs synchronously and replaces the ViewModel's repositories before returning,
        // so queued share intents replay against the restored database.
        mainViewModel.setOnImportSuccess {
            reinitializeAfterImport()
        }
        mainViewModel.setOnImportFailure {
            reinitializeAfterImport()
        }

        // Test-mode: Check for auto-trigger flags (debug only, simple prefs for adb access)
        // Flags are consumed (removed) immediately after reading so they never leak across tests.
        if (BuildConfig.DEBUG) {
            val testPrefs = getSharedPreferences("test_flags", Context.MODE_PRIVATE)
            val editor = testPrefs.edit()

            // Auto-trigger import (one-shot flag - consumed after reading)
            val importUri = testPrefs.getString("test_import_uri", null)
            if (importUri != null) {
                Timber.d("Test mode: Auto-triggering import from $importUri")
                editor.remove("test_import_uri")
                triggerTestImport(Uri.parse(importUri))
            }

            // Auto-trigger export (one-shot flag - consumed after reading)
            val exportUri = testPrefs.getString("test_export_uri", null)
            if (exportUri != null) {
                Timber.d("Test mode: Auto-triggering export to $exportUri")
                editor.remove("test_export_uri")
                triggerTestExport(Uri.parse(exportUri))
            }

            editor.apply()
        }

        setContent {
            val isDarkTheme = isSystemInDarkTheme()
            AppetijtTheme(darkTheme = isDarkTheme) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(if (isDarkTheme) "theme_dark" else "theme_light")
                        .semantics { testTagsAsResourceId = true },
                    color = MaterialTheme.colorScheme.background
                ) {
                    WeekMenuScreen(
                        viewModel = mainViewModel,
                        onExport = { triggerDatabaseExport() },
                        onImport = { triggerDatabaseImport() },
                        onImportGrocery = { triggerGroceryImport() },
                        onConnectCatalog = { triggerGroceryLogin() }
                    )
                }
            }
        }

        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            handleShareIntent(intent)
        }
    }

    private fun initializeTheme() {
        val prefs = try {
            val masterKey = MasterKey.Builder(this)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                this,
                "app_settings",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Timber.e(e, "EncryptedSharedPreferences failed, falling back to standard")
            getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        }

        val savedTheme = prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppCompatDelegate.setDefaultNightMode(savedTheme)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        Timber.d("onNewIntent called - Reusing existing instance")
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            handleShareIntent(intent)
        } else if (BuildConfig.DEBUG) {
            // Handle test flags in onNewIntent as well (for test double imports/exports)
            val testPrefs = getSharedPreferences("test_flags", Context.MODE_PRIVATE)
            val editor = testPrefs.edit()

            val importUri = testPrefs.getString("test_import_uri", null)
            if (importUri != null) {
                Timber.d("Test mode (onNewIntent): Auto-triggering import from $importUri")
                editor.remove("test_import_uri")
                triggerTestImport(Uri.parse(importUri))
            }

            val exportUri = testPrefs.getString("test_export_uri", null)
            if (exportUri != null) {
                Timber.d("Test mode (onNewIntent): Auto-triggering export to $exportUri")
                editor.remove("test_export_uri")
                triggerTestExport(Uri.parse(exportUri))
            }

            editor.apply()
        }
    }

    private fun createRecipeScraper(): RecipeScraper {
        if (!BuildConfig.DEBUG) return RecipeScraper()
        val prefs = getSharedPreferences("test_flags", Context.MODE_PRIVATE)
        val delayMs = prefs.getString("test_scrape_delay_ms", null)?.toLongOrNull() ?: 0L
        if (delayMs > 0) {
            // One-shot test flag so the loading state can be asserted deterministically.
            prefs.edit().remove("test_scrape_delay_ms").apply()
        }
        return RecipeScraper(scrapeDelayMs = delayMs.coerceAtLeast(0L))
    }

    open fun initializeDependencies() {
        val database = AppetijtDatabase.getDatabase(this)
        if (!::repository.isInitialized) {
            repository = MealPlanRepositoryImpl(
                recipeDao = database.recipeDao(),
                mealEntryDao = database.mealEntryDao(),
                scraper = createRecipeScraper(),
                extractor = SharedTextUrlExtractor(),
                processedShareRequestDao = database.processedShareRequestDao(),
                transactionRunner = { block -> database.withTransaction { block() } }
            )
        }
        if (!::authManager.isInitialized) {
            authManager = GroceryAuthManagerImpl(applicationContext)
        }
        if (!::grocerySyncRepository.isInitialized) {
            grocerySyncRepository = GrocerySyncRepositoryImpl(
                groceryItemDao = database.groceryItemDao(),
                contentResolver = applicationContext.contentResolver
            )
        }
        if (!::groceryIngestionService.isInitialized) {
            groceryIngestionService = GroceryIngestionServiceImpl(
                okHttpClient = NetworkModule.provideOkHttpClient(),
                grocerySyncRepository = grocerySyncRepository,
                authManager = authManager
            )
        }
        if (!::recipeGroceryMatcherRepository.isInitialized) {
            recipeGroceryMatcherRepository = RecipeGroceryMatcherRepositoryImpl(
                groceryItemDao = database.groceryItemDao()
            )
        }
        if (!::databaseExporter.isInitialized) {
            databaseExporter = DatabaseExporter(database, applicationContext)
        }
    }

    fun reinitializeAfterImport() {
        // Called after database import to reinitialize dependencies with the new database
        val database = AppetijtDatabase.getDatabase(this)
        repository = MealPlanRepositoryImpl(
            recipeDao = database.recipeDao(),
            mealEntryDao = database.mealEntryDao(),
            scraper = RecipeScraper(),
            extractor = SharedTextUrlExtractor(),
            processedShareRequestDao = database.processedShareRequestDao(),
            transactionRunner = { block -> database.withTransaction { block() } }
        )
        grocerySyncRepository = GrocerySyncRepositoryImpl(
            groceryItemDao = database.groceryItemDao(),
            contentResolver = applicationContext.contentResolver
        )
        if (!::authManager.isInitialized) {
            authManager = GroceryAuthManagerImpl(applicationContext)
        }
        groceryIngestionService = GroceryIngestionServiceImpl(
            okHttpClient = NetworkModule.provideOkHttpClient(),
            grocerySyncRepository = grocerySyncRepository,
            authManager = authManager
        )
        recipeGroceryMatcherRepository = RecipeGroceryMatcherRepositoryImpl(
            groceryItemDao = database.groceryItemDao()
        )
        databaseExporter = DatabaseExporter(database, applicationContext)

        // Update ViewModel with new repository and exporter
        mainViewModel.updateDependencies(
            repository = repository,
            databaseExporter = databaseExporter,
            grocerySyncRepository = grocerySyncRepository,
            groceryIngestionService = groceryIngestionService,
            authManager = authManager,
            recipeGroceryMatcherRepository = recipeGroceryMatcherRepository
        )
        Timber.d("Reinitialized database dependencies after import")
    }

    fun triggerDatabaseExport() {
        val testUri = getTestPickerOverrideUri(TEST_EXPORT_PICKER_URI_KEY)
        if (testUri != null) {
            Timber.d("Test mode: Bypassing SAF export picker with $testUri")
            mainViewModel.exportDatabase(testUri)
            return
        }
        createDocumentLauncher.launch("appetijt_backup_${System.currentTimeMillis()}.db")
    }

    fun triggerDatabaseImport() {
        val testUri = getTestPickerOverrideUri(TEST_IMPORT_PICKER_URI_KEY)
        if (testUri != null) {
            Timber.d("Test mode: Bypassing SAF import picker with $testUri")
            importFromUri(testUri)
            return
        }
        importDocumentLauncher.launch("*/*")
    }

    fun triggerGroceryImport() {
        importGroceryLauncher.launch(arrayOf("application/json", "text/plain"))
    }

    fun triggerGroceryLogin() {
        groceryLoginLauncher.launch(Intent(this, GroceryLoginActivity::class.java))
    }

    private fun getTestPickerOverrideUri(key: String): Uri? {
        if (!BuildConfig.DEBUG) return null
        val uriString = getSharedPreferences("test_flags", Context.MODE_PRIVATE)
            .getString(key, null)
        return uriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
    }

    /**
     * Test-only: Trigger database export to a specific URI (bypasses SAF picker)
     * Only available in debug builds.
     */
    @Suppress("UNUSED_PARAMETER")
    fun triggerTestExport(uri: android.net.Uri) {
        if (BuildConfig.DEBUG) {
            Timber.d("Test export triggered to: $uri")
            mainViewModel.exportDatabase(uri)
        } else {
            Timber.w("Test export called in non-debug build")
        }
    }

    /**
     * Test-only: Trigger database import from a specific URI (bypasses SAF picker)
     * Only available in debug builds.
     */
    @Suppress("UNUSED_PARAMETER")
    fun triggerTestImport(uri: android.net.Uri) {
        if (BuildConfig.DEBUG) {
            Timber.d("Test import triggered from: $uri")
            importFromUri(uri)
        } else {
            Timber.w("Test import called in non-debug build")
        }
    }

    fun handleShareIntent(intent: Intent) {
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)

        Timber.d("Shared text and subject received")

        if (sharedText != null) {
            val date = mainViewModel.state.value.selectedDate
            mainViewModel.saveSharedRecipe(sharedText, sharedSubject, date)
        } else {
            Toast.makeText(this, "No text content found in the shared link.", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TEST_EXPORT_PICKER_URI_KEY = "test_export_picker_uri"
        private const val TEST_IMPORT_PICKER_URI_KEY = "test_import_picker_uri"
    }
}