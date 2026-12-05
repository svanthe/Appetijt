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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.lifecycleScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.repository.GrocerySyncRepositoryImpl
import com.svantheemsche.appetijt.data.repository.MealPlanRepositoryImpl
import com.svantheemsche.appetijt.data.scraper.RecipeScraper
import com.svantheemsche.appetijt.data.share.SharedTextUrlExtractor
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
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

class MainActivity : ComponentActivity() {

    private lateinit var mainViewModel: MainViewModel
    private lateinit var databaseExporter: DatabaseExporter

    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        uri?.let {
            mainViewModel.exportDatabase(it)
        }
    }

    private val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            mainViewModel.importDatabase(it)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Timber.d("onCreate called")
        
        initializeTheme()
        initializeDependencies()
        observeDatabaseReset()

        mainViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MainViewModel(
                    mealPlanRepository = repository,
                    getRecipesForDateUseCase = GetRecipesForDateUseCase(repository),
                    addSharedRecipeUseCase = AddSharedRecipeUseCase(repository),
                    getLibraryRecipesUseCase = GetLibraryRecipesUseCase(repository),
                    addLibraryRecipeToDateUseCase = AddLibraryRecipeToDateUseCase(repository),
                    databaseExporter = databaseExporter,
                    grocerySyncRepository = grocerySyncRepository
                ) as T
            }
        })[MainViewModel::class.java]
        
        setContent {
            AppetijtTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    WeekMenuScreen(
                        viewModel = mainViewModel,
                        onExport = { triggerDatabaseExport() },
                        onImport = { triggerDatabaseImport() }
                    )
                }
            }
        }

        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            handleShareIntent(intent)
        }
    }

    private fun observeDatabaseReset() {
        lifecycleScope.launch {
            AppetijtDatabase.databaseResetEvents.collect {
                Timber.d("Database reset detected, recreating repositories")
                recreateRepositories()
            }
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
        }
    }

    internal lateinit var repository: MealPlanRepository
    internal lateinit var grocerySyncRepository: GrocerySyncRepository

    private fun initializeDependencies() {
        if (!::repository.isInitialized) {
            recreateRepositories()
        }
    }

    private fun recreateRepositories() {
        val database = AppetijtDatabase.getDatabase(this)
        repository = MealPlanRepositoryImpl(
            recipeDao = database.recipeDao(),
            mealEntryDao = database.mealEntryDao(),
            scraper = RecipeScraper(),
            extractor = SharedTextUrlExtractor()
        )
        grocerySyncRepository = GrocerySyncRepositoryImpl(
            groceryItemDao = database.groceryItemDao(),
            contentResolver = contentResolver
        )
        databaseExporter = DatabaseExporter(database, this, AppetijtDatabase::class.java)
        
        // Update ViewModel with new repositories if already created
        if (::mainViewModel.isInitialized) {
            mainViewModel.updateRepositories(repository, grocerySyncRepository)
        }
    }

    fun triggerDatabaseExport() {
        createDocumentLauncher.launch("appetijt_backup_${System.currentTimeMillis()}.db")
    }

    fun triggerDatabaseImport() {
        openDocumentLauncher.launch(arrayOf("*/*"))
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
}