package com.svantheemsche.appetijt

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.net.toFile
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
import com.svantheemsche.appetijt.ui.theme.AppetijtTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.svantheemsche.appetijt.ui.weekmenu.MainViewModel
import com.svantheemsche.appetijt.ui.weekmenu.WeekMenuScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class)
class FullExportIntegrationTest {

    @Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var testDbDir: File
    private lateinit var fixtureDbFile: File
    private lateinit var exportedDbFile: File
    private lateinit var database: AppetijtDatabase
    private lateinit var databaseExporter: DatabaseExporter
    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext<Context>()
        
        // Create test database directory
        testDbDir = File(context.cacheDir, "e2e_test_${System.currentTimeMillis()}").apply { mkdirs() }
        
        // Create isolated test database fixture
        fixtureDbFile = File(testDbDir, "test_fixture.db")
        
        // Build a fresh database instance for testing
        database = androidx.room.Room.databaseBuilder(
            context,
            AppetijtDatabase::class.java,
            fixtureDbFile.absolutePath
        ).allowMainThreadQueries().build()
        
        // Create exporter pointing to the fixture database
        databaseExporter = DatabaseExporter(database, context, AppetijtDatabase::class.java, fixtureDbFile.absolutePath)
        
        // Setup ViewModel
        val repository = com.svantheemsche.appetijt.data.repository.MealPlanRepositoryImpl(
            recipeDao = database.recipeDao(),
            mealEntryDao = database.mealEntryDao(),
            scraper = com.svantheemsche.appetijt.data.scraper.RecipeScraper(),
            extractor = com.svantheemsche.appetijt.data.share.SharedTextUrlExtractor()
        )
        
        val grocerySyncRepository = com.svantheemsche.appetijt.data.repository.GrocerySyncRepositoryImpl(
            groceryItemDao = database.groceryItemDao(),
            contentResolver = context.contentResolver
        )

        viewModel = MainViewModel(
            mealPlanRepository = repository,
            getRecipesForDateUseCase = com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase(repository),
            addSharedRecipeUseCase = com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase(repository),
            getLibraryRecipesUseCase = com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase(repository),
            addLibraryRecipeToDateUseCase = com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase(repository),
            databaseExporter = databaseExporter,
            grocerySyncRepository = grocerySyncRepository
        )
    }

    @After
    fun teardown() {
        database.close()
        testDbDir.deleteRecursively()
        if (::exportedDbFile.isInitialized && exportedDbFile.exists()) {
            exportedDbFile.delete()
        }
    }

    @Test
    fun `full flow insert data export database verify export`() = runBlocking {
        // 1. Insert test data into the isolated fixture database
        val recipeDao = database.recipeDao()
        val mealEntryDao = database.mealEntryDao()

        val recipe = RecipeEntity(
            id = 0,
            url = "https://example.com/e2e",
            title = "E2E Test Recipe",
            imageUrl = null,
            sourceApp = "test"
        )
        val recipeId = recipeDao.insertRecipe(recipe)

        val mealEntry = MealEntryEntity(
            id = 0,
            date = LocalDate.now(),
            recipeId = recipeId
        )
        mealEntryDao.insertMealEntry(mealEntry)

        // 2. Export database to a file URI
        exportedDbFile = File(testDbDir, "e2e_export.db")
        val exportUri = Uri.fromFile(exportedDbFile)

        val success = databaseExporter.exportToUri(exportUri)

        // 3. Verify export succeeded
        assertThat(success).isTrue()
        assertThat(exportedDbFile.exists()).isTrue()
        assertThat(exportedDbFile.length()).isGreaterThan(0L)

        // 4. Verify exported database contains the data
        val exportedDb = androidx.room.Room.databaseBuilder(
            context,
            AppetijtDatabase::class.java,
            exportedDbFile.absolutePath
        ).allowMainThreadQueries().build()

        try {
            val exportedRecipeDao = exportedDb.recipeDao()
            val exportedMealDao = exportedDb.mealEntryDao()

            val exportedRecipe = exportedRecipeDao.getRecipeById(recipeId)
            assertThat(exportedRecipe).isNotNull()
            assertThat(exportedRecipe!!.title).isEqualTo("E2E Test Recipe")

            val exportedEntries = exportedMealDao.getEntriesForDate(LocalDate.now()).first()
            assertThat(exportedEntries).hasSize(1)
            assertThat(exportedEntries[0].recipeId).isEqualTo(recipeId)
        } finally {
            exportedDb.close()
        }
    }

    @Test
    fun `database maintains WAL mode and can checkpoint`() = runBlocking {
        val supportDb = database.openHelper.writableDatabase
        
        // Verify WAL mode is active
        val journalModeCursor = supportDb.query("PRAGMA journal_mode")
        journalModeCursor.moveToFirst()
        val journalMode = journalModeCursor.getString(0)
        journalModeCursor.close()
        
        assertThat(journalMode).isEqualTo("wal")
        
        // Force checkpoint
        val checkpointCursor = supportDb.query("PRAGMA wal_checkpoint(FULL)")
        checkpointCursor.moveToFirst()
        val result = checkpointCursor.getInt(0)
        checkpointCursor.close()
        
        // 0 = success, 1 = busy, 2 = error
        assertThat(result).isEqualTo(0)
    }
}