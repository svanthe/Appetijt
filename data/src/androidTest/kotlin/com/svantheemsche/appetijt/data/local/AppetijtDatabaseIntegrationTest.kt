package com.svantheemsche.appetijt.data.local

import android.content.Context
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
class AppetijtDatabaseIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppetijtDatabase
    private lateinit var dbFile: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext<Context>()
        dbFile = File(context.getDatabasePath("appetijt_database").absolutePath)
        
        // Clean up any existing test database
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()

        db = AppetijtDatabase.getDatabase(context)
    }

    @After
    fun teardown() {
        db.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `database is created and persists data`() = runBlocking {
        val recipeDao = db.recipeDao()
        val mealEntryDao = db.mealEntryDao()

        // Insert a recipe
        val recipe = com.svantheemsche.appetijt.data.local.entity.RecipeEntity(
            id = 0,
            url = "https://example.com/recipe",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = "test"
        )
        val recipeId = recipeDao.insertRecipe(recipe)

        assertThat(recipeId).isGreaterThan(0L)

        // Verify recipe is retrievable
        val retrieved = recipeDao.getRecipeById(recipeId)
        assertThat(retrieved).isNotNull()
        assertThat(retrieved!!.title).isEqualTo("Test Recipe")

        // Insert meal entry
        val mealEntry = com.svantheemsche.appetijt.data.local.entity.MealEntryEntity(
            id = 0,
            date = LocalDate.now(),
            recipeId = recipeId
        )
        mealEntryDao.insertMealEntry(mealEntry)

        // Verify meal entry
        val entries = mealEntryDao.getEntriesForDate(LocalDate.now()).first()
        assertThat(entries).hasSize(1)
        assertThat(entries[0].recipeId).isEqualTo(recipeId)
    }

    @Test
    fun `database file exists on disk after operations`() = runBlocking {
        val recipeDao = db.recipeDao()
        
        val recipe = com.svantheemsche.appetijt.data.local.entity.RecipeEntity(
            id = 0,
            url = "https://example.com/persist",
            title = "Persistence Test",
            imageUrl = null,
            sourceApp = "test"
        )
        recipeDao.insertRecipe(recipe)

        // Force checkpoint to ensure WAL is synced
        val supportDb = db.openHelper.writableDatabase
        supportDb.query("PRAGMA wal_checkpoint(FULL)").close()

        // Database file should exist
        assertThat(dbFile.exists()).isTrue()
        assertThat(dbFile.length()).isGreaterThan(0L)
    }

    @Test
    fun `database can be reopened and data persists`() = runBlocking {
        val recipeDao = db.recipeDao()
        
        val recipe = com.svantheemsche.appetijt.data.local.entity.RecipeEntity(
            id = 0,
            url = "https://example.com/reopen",
            title = "Reopen Test",
            imageUrl = null,
            sourceApp = "test"
        )
        val recipeId = recipeDao.insertRecipe(recipe)

        // Close and reopen database
        db.close()
        val reopenedDb = AppetijtDatabase.getDatabase(context)

        val reopenedDao = reopenedDb.recipeDao()
        val retrieved = reopenedDao.getRecipeById(recipeId)

        assertThat(retrieved).isNotNull()
        assertThat(retrieved!!.title).isEqualTo("Reopen Test")

        reopenedDb.close()
    }

    @Test
    fun `database supports concurrent reads`() = runBlocking {
        val recipeDao = db.recipeDao()
        
        val recipe = com.svantheemsche.appetijt.data.local.entity.RecipeEntity(
            id = 0,
            url = "https://example.com/concurrent",
            title = "Concurrent Test",
            imageUrl = null,
            sourceApp = "test"
        )
        recipeDao.insertRecipe(recipe)

        // Multiple concurrent reads
        val results = (1..10).map { _ ->
            recipeDao.getRecipeById(1)
        }.awaitAll()

        results.forEach { result ->
            assertThat(result).isNotNull()
            assertThat(result!!.title).isEqualTo("Concurrent Test")
        }
    }
}