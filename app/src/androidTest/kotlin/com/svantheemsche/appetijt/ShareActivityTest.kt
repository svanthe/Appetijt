package com.svantheemsche.appetijt

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.repository.MealPlanRepositoryImpl
import com.svantheemsche.appetijt.data.scraper.RecipeScraper
import com.svantheemsche.appetijt.data.share.SharedTextUrlExtractor
import com.svantheemsche.appetijt.domain.model.WorkResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ShareActivityTest {

    private lateinit var testDatabase: AppetijtDatabase
    private lateinit var testRepository: MealPlanRepositoryImpl
    private val testIntent = Intent().apply {
        action = Intent.ACTION_SEND
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "https://example.com/recipe-1")
    }

    @Before
    fun setup() {
        // Use in-memory database for testing
        testDatabase = androidx.room.Room.inMemoryDatabaseBuilder(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            AppetijtDatabase::class.java
        ).allowMainThreadQueries().build()
        
        testRepository = MealPlanRepositoryImpl(
            recipeDao = testDatabase.recipeDao(),
            mealEntryDao = testDatabase.mealEntryDao(),
            scraper = RecipeScraper(),
            extractor = SharedTextUrlExtractor()
        )
    }

    @After
    fun tearDown() {
        testDatabase.close()
    }

    @Test
    fun testShareIntent_Success() = runBlocking {
        val scenario = ActivityScenario.launch(TestMainActivity::class.java)
        scenario.onActivity { activity ->
            activity.testRepository = testRepository
            activity.handleShareIntent(testIntent)
        }
        
        // Verify the recipe was added by checking the repository
        val recipes = testRepository.getRecipesForDate(LocalDate.now()).first()
        assert(recipes.isNotEmpty())
    }

    @Test
    fun testShareIntent_Failure() = runBlocking {
        // Use a URL that will fail scraping
        val failureIntent = Intent().apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "not a valid url")
        }
        
        val scenario = ActivityScenario.launch(TestMainActivity::class.java)
        scenario.onActivity { activity ->
            activity.testRepository = testRepository
            activity.handleShareIntent(failureIntent)
        }
        
        // Should not crash, just show error
    }
}

// Test-specific MainActivity that allows repository injection
class TestMainActivity : MainActivity() {
    lateinit var testRepository: MealPlanRepositoryImpl
    
    override fun initializeDependencies() {
        if (!::repository.isInitialized) {
            repository = testRepository
            databaseExporter = com.svantheemsche.appetijt.data.export.DatabaseExporter(
                testDatabase, applicationContext
            )
        }
    }
    
    private val testDatabase: AppetijtDatabase
        get() = (repository as MealPlanRepositoryImpl).recipeDao().coroutineContext[androidx.room.RoomDatabase] as AppetijtDatabase
}