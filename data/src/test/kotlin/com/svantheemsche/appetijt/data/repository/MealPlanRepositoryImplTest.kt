package com.svantheemsche.appetijt.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.dao.MealEntryDao
import com.svantheemsche.appetijt.data.local.dao.ProcessedShareRequestDao
import com.svantheemsche.appetijt.data.local.dao.RecipeDao
import com.svantheemsche.appetijt.data.scraper.RecipeScraper
import com.svantheemsche.appetijt.data.share.SharedTextUrlExtractor
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeMetadataEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class MealPlanRepositoryImplTest {

    private val recipeDao = mockk<RecipeDao>()
    private val mealEntryDao = mockk<MealEntryDao>()
    private val processedShareRequestDao = mockk<ProcessedShareRequestDao>()
    private val scraper = mockk<RecipeScraper>()
    private val extractor = mockk<SharedTextUrlExtractor>()

    private val repository = MealPlanRepositoryImpl(
        recipeDao, mealEntryDao, scraper, extractor, processedShareRequestDao
    ) { block -> block() }

    @Before
    fun setup() {
        coEvery { mealEntryDao.hasRecipeUrlOnDate(any(), any()) } returns false
        coEvery { processedShareRequestDao.isProcessed(any()) } returns false
        coEvery { processedShareRequestDao.markProcessed(any()) } returns Unit
    }

    @Test
    fun `addRecipeFromSharedText returns success when everything succeeds`() = runBlocking {
        // Given
        val text = "Check this: https://example.com"
        val url = "https://example.com"
        val date = LocalDate.now()
        val metadata = Recipe(url = url, title = "Title", imageUrl = "image", sourceApp = "App")

        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { recipeDao.insertRecipe(any()) } returns 1L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        // When
        val result = repository.addRecipeFromSharedText(text, date)

        // Then
        assertTrue(result is WorkResult.Success)
    }

    @Test
    fun `addRecipeFromSharedText returns INVALID_URL when extraction fails`() = runBlocking {
        // Given
        val text = "no url"
        every { extractor.extractUrl(text) } returns WorkResult.Failure(ErrorCodes.INVALID_URL, "Error")

        // When
        val result = repository.addRecipeFromSharedText(text, LocalDate.now())

        // Then
        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.INVALID_URL, (result as WorkResult.Failure).code)
    }

    @Test
    fun `addRecipeFromSharedText uses fallback when scraping fails`() = runBlocking {
        // Given
        val text = "https://example.com"
        val url = "https://example.com"
        val date = LocalDate.now()
        
        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns "Guessed Title"
        coEvery { scraper.scrape(url) } returns WorkResult.Failure(ErrorCodes.NETWORK_ERROR, "Timeout")
        coEvery { recipeDao.insertRecipe(any()) } returns 1L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        // When
        val result = repository.addRecipeFromSharedText(text, date)

        // Then
        assertTrue(result is WorkResult.Success)
        // Verify that it was saved anyway
    }

    @Test
    fun `addRecipeFromSharedText uses EXTRA_SUBJECT title fallback when scraping fails`() = runBlocking {
        val text = "https://nonexistent.invalid/recipe"
        val url = "https://nonexistent.invalid/recipe"
        val subject = "Subject Fallback Recipe"
        val date = LocalDate.now()

        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        coEvery { scraper.scrape(url) } returns WorkResult.Failure(ErrorCodes.NETWORK_ERROR, "Unknown host")
        coEvery { recipeDao.insertRecipe(any()) } returns 1L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        val result = repository.addRecipeFromSharedText(text, subject, date)

        assertTrue(result is WorkResult.Success)
        coVerify { recipeDao.insertRecipe(match { it.title == subject }) }
    }

    @Test
    fun `addRecipeFromSharedText persists scraped ingredients`() = runBlocking {
        val text = "https://example.com"
        val url = "https://example.com"
        val date = LocalDate.now()
        val ingredients = listOf("500 g bloem", "2 eieren")
        val metadata = Recipe(
            url = url,
            title = "Pannenkoeken",
            imageUrl = null,
            sourceApp = "App",
            ingredients = ingredients
        )
        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { recipeDao.insertRecipe(any()) } returns 1L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        val result = repository.addRecipeFromSharedText(text, date)

        assertTrue(result is WorkResult.Success)
        coVerify {
            recipeDao.insertRecipe(
                match { entity -> entity.title == "Pannenkoeken" && entity.ingredients == ingredients }
            )
        }
    }

    @Test
    fun `addRecipeFromSharedText skips duplicate scheduled URL on the same date`() = runBlocking {
        val text = "https://example.com/recipe"
        val url = "https://example.com/recipe"
        val date = LocalDate.now()
        val metadata = Recipe(url = url, title = "Recipe", imageUrl = null, sourceApp = "App")
        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { mealEntryDao.hasRecipeUrlOnDate(url, date) } returns true

        val result = repository.addRecipeFromSharedText(text, date)

        assertTrue(result is WorkResult.Success)
        coVerify(exactly = 0) { recipeDao.insertRecipe(any()) }
        coVerify(exactly = 0) { mealEntryDao.insertMealEntry(any()) }
    }

    @Test
    fun `idempotent replay skips a request whose completion marker exists`() = runBlocking {
        val text = "https://example.com/recipe"
        val url = "https://example.com/recipe"
        val date = LocalDate.now().plusDays(3)
        val metadata = Recipe(url = url, title = "Recipe", imageUrl = null, sourceApp = "App")
        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { processedShareRequestDao.isProcessed("request-1") } returns true

        val result = repository.addRecipeFromSharedTextOnce("request-1", text, null, date)

        assertTrue(result is WorkResult.Success)
        coVerify(exactly = 0) { recipeDao.insertRecipe(any()) }
        coVerify(exactly = 0) { mealEntryDao.insertMealEntry(any()) }
    }

    @Test
    fun `new queued request schedules existing recipe URL on its requested date`() = runBlocking {
        val text = "https://example.com/recipe"
        val url = "https://example.com/recipe"
        val date = LocalDate.now().plusDays(3)
        val metadata = Recipe(url = url, title = "Recipe", imageUrl = null, sourceApp = "App")
        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { recipeDao.insertRecipe(any()) } returns 5L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        val result = repository.addRecipeFromSharedTextOnce("request-2", text, null, date)

        assertTrue(result is WorkResult.Success)
        coVerify(exactly = 1) { recipeDao.insertRecipe(any()) }
        coVerify(exactly = 1) { mealEntryDao.insertMealEntry(any()) }
        coVerify(exactly = 1) { processedShareRequestDao.markProcessed(any()) }
    }

    @Test
    fun `addRecipeFromSharedText returns DATABASE_ERROR when saving fails`() = runBlocking {
        // Given
        val text = "https://example.com"
        val url = "https://example.com"
        val date = LocalDate.now()
        val metadata = Recipe(url = url, title = "Title", imageUrl = "image", sourceApp = "App")

        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { recipeDao.insertRecipe(any()) } throws Exception("DB Error")

        // When
        val result = repository.addRecipeFromSharedText(text, date)

        // Then
        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.DATABASE_ERROR, (result as WorkResult.Failure).code)
    }

    @Test
    fun `library metadata scheduling and getRecipeById preserve stored ingredients`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppetijtDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val realRepository = MealPlanRepositoryImpl(
                database.recipeDao(),
                database.mealEntryDao(),
                scraper,
                extractor,
                database.processedShareRequestDao()
            ) { block -> block() }
            val id = database.recipeDao().insertRecipe(
                RecipeEntity(
                    url = "u",
                    title = "Soup",
                    imageUrl = null,
                    sourceApp = "S",
                    ingredients = listOf("salt")
                )
            )

            val libraryRecipe = realRepository.getAllUniqueRecipes().first().single()
            assertTrue(libraryRecipe.ingredients.isEmpty())
            assertEquals(listOf("salt"), realRepository.getRecipeById(id)?.ingredients)

            val searchRecipe = realRepository.searchInLibrary("Soup").first().single()
            assertTrue(searchRecipe.ingredients.isEmpty())

            val libraryDate = LocalDate.now()
            assertTrue(realRepository.addRecipeToDate(libraryRecipe, libraryDate) is WorkResult.Success)
            assertEquals(
                listOf("salt"),
                realRepository.getRecipesForDate(libraryDate).first().single().ingredients
            )

            val searchDate = libraryDate.plusDays(1)
            assertTrue(realRepository.addRecipeToDate(searchRecipe, searchDate) is WorkResult.Success)
            assertEquals(
                listOf("salt"),
                realRepository.getRecipesForDate(searchDate).first().single().ingredients
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun `getRecipesForDate returns mapped domain recipes`() = runBlocking {
        // Given
        val date = LocalDate.now()
        val rows = listOf(
            RecipeMetadataEntity(
                id = 1L,
                url = "u1",
                title = "T1",
                imageUrl = "i1",
                sourceApp = "S1",
                hasIngredients = true
            )
        )
        every { mealEntryDao.getRecipesForDate(date) } returns flowOf(rows)
        coEvery { recipeDao.getRecipesByIds(listOf(1L)) } returns listOf(
            RecipeEntity(
                id = 1L,
                url = "u1",
                title = "T1",
                imageUrl = "i1",
                sourceApp = "S1",
                ingredients = listOf("500 g bloem", "2 eieren")
            )
        )

        // When
        val result = repository.getRecipesForDate(date).first()

        // Then
        assertEquals(1, result.size)
        assertEquals("T1", result[0].title)
        assertEquals(listOf("500 g bloem", "2 eieren"), result[0].ingredients)
        assertTrue(result[0].hasIngredients)
    }

    @Test
    fun `deleteMealEntry returns success when dao succeeds`() = runBlocking {
        // Given
        val date = LocalDate.now()
        coEvery { mealEntryDao.deleteMealEntry(date, 1L) } returns Unit

        // When
        val result = repository.deleteMealEntry(date, 1L)

        // Then
        assertTrue(result is WorkResult.Success)
    }

    @Test
    fun `deleteMealEntry returns failure when dao throws`() = runBlocking {
        // Given
        coEvery { mealEntryDao.deleteMealEntry(any(), any()) } throws Exception("Fail")

        // When
        val result = repository.deleteMealEntry(LocalDate.now(), 1L)

        // Then
        assertTrue(result is WorkResult.Failure)
    }

    @Test
    fun `updateRecipeDate returns success when rows updated`() = runBlocking {
        // Given
        val from = LocalDate.now()
        val to = from.plusDays(1)
        coEvery { mealEntryDao.recipeExistsOnDate(1L, to) } returns false
        coEvery { mealEntryDao.updateMealEntryDate(1L, from, to) } returns 1

        // When
        val result = repository.updateRecipeDate(1L, from, to)

        // Then
        assertTrue(result is WorkResult.Success)
    }

    @Test
    fun `updateRecipeDate returns failure when no rows updated`() = runBlocking {
        // Given
        coEvery { mealEntryDao.updateMealEntryDate(any(), any(), any()) } returns 0

        // When
        val result = repository.updateRecipeDate(1L, LocalDate.now(), LocalDate.now())

        // Then
        assertTrue(result is WorkResult.Failure)
    }

    @Test
    fun `hasRecipesForDate returns dao flow`() = runBlocking {
        // Given
        every { mealEntryDao.hasEntriesForDate(any()) } returns flowOf(true)

        // When
        val result = repository.hasRecipesForDate(LocalDate.now()).first()

        // Then
        assertTrue(result)
    }

    @Test
    fun `getAllUniqueRecipes returns unique recipes`() = runBlocking {
        // Given
        val entities = listOf(RecipeEntity(id = 1, url = "u", title = "T", imageUrl = null, sourceApp = "S"))
        every { recipeDao.getAllUniqueRecipes() } returns flowOf(entities)

        // When
        val result = repository.getAllUniqueRecipes().first()

        // Then
        assertEquals(1, result.size)
        assertEquals("T", result[0].title)
    }

    @Test
    fun `searchInLibrary returns filtered recipes`() = runBlocking {
        // Given
        val query = "Pasta"
        val entities = listOf(RecipeEntity(id = 1, url = "u", title = "Pasta", imageUrl = null, sourceApp = "S"))
        every { recipeDao.searchInLibrary("%$query%") } returns flowOf(entities)

        // When
        val result = repository.searchInLibrary(query).first()

        // Then
        assertEquals(1, result.size)
        assertEquals("Pasta", result[0].title)
    }

    @Test
    fun `addRecipeToDate rejects a metadata selection whose stored row disappeared`() = runBlocking {
        val recipe = Recipe(id = 8L, url = "u", title = "T", imageUrl = null, sourceApp = "S")
        coEvery { recipeDao.getRecipeById(8L) } returns null

        val result = repository.addRecipeToDate(recipe, LocalDate.now())

        assertTrue(result is WorkResult.Failure)
        assertEquals("Recipe is no longer available", (result as WorkResult.Failure).message)
        coVerify(exactly = 0) { recipeDao.insertRecipe(any()) }
    }

    @Test
    fun `addRecipeToDate loads stored ingredients when library metadata omits them`() = runBlocking {
        val recipe = Recipe(id = 7L, url = "u", title = "T", imageUrl = null, sourceApp = "S")
        val date = LocalDate.now()
        coEvery { recipeDao.getRecipeById(7L) } returns RecipeEntity(
            id = 7L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem", "2 eieren")
        )
        coEvery { recipeDao.insertRecipe(any()) } returns 10L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        val result = repository.addRecipeToDate(recipe, date)

        assertTrue(result is WorkResult.Success)
        coVerify {
            recipeDao.insertRecipe(
                match { entity -> entity.ingredients == listOf("500 g bloem", "2 eieren") }
            )
        }
    }

    @Test
    fun `addRecipeToDate clones recipe and saves entry`() = runBlocking {
        // Given
        val recipe = Recipe(url = "u", title = "T", imageUrl = null, sourceApp = "S")
        val date = LocalDate.now()
        coEvery { recipeDao.insertRecipe(any()) } returns 10L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        // When
        val result = repository.addRecipeToDate(recipe, date)

        // Then
        assertTrue(result is WorkResult.Success)
        coVerify { recipeDao.insertRecipe(match { it.title == "T" }) }
        coVerify { mealEntryDao.insertMealEntry(match { it.recipeId == 10L && it.date == date }) }
    }
}
