package com.svantheemsche.appetijt.data.repository

import com.svantheemsche.appetijt.data.local.dao.MealEntryDao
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class MealPlanRepositoryImplTest {

    private val recipeDao = mockk<RecipeDao>()
    private val mealEntryDao = mockk<MealEntryDao>()
    private val scraper = mockk<RecipeScraper>()
    private val extractor = mockk<SharedTextUrlExtractor>()

    private val repository = MealPlanRepositoryImpl(
        recipeDao, mealEntryDao, scraper, extractor
    )

    @Test
    fun `addRecipeFromSharedText returns success when everything succeeds`() = runBlocking {
        // Given
        val text = "Check this: https://example.com"
        val url = "https://example.com"
        val date = LocalDate.now()
        val metadata = Recipe(
            url = url,
            title = "Title",
            imageUrl = "image",
            sourceApp = "App",
            ingredients = listOf("500 g bloem")
        )

        every { extractor.extractUrl(text) } returns WorkResult.Success(url)
        every { extractor.extractTitleGuess(any(), any()) } returns null
        coEvery { scraper.scrape(url) } returns WorkResult.Success(metadata)
        coEvery { recipeDao.insertRecipe(any()) } returns 1L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        // When
        val result = repository.addRecipeFromSharedText(text, date)

        // Then
        assertTrue(result is WorkResult.Success)
        coVerify { recipeDao.insertRecipe(match { it.ingredients == listOf("500 g bloem") }) }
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
    fun `getRecipesForDate hydrates bounded ingredients for metadata rows`() = runBlocking {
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
        assertEquals(true, result[0].hasIngredients)
    }

    @Test
    fun `getRecipesForDate hydrates at most 50 recipes and keeps availability beyond cap`() = runBlocking {
        val date = LocalDate.now()
        val rows = (1L..52L).map { id ->
            RecipeMetadataEntity(
                id = id,
                url = "u$id",
                title = "T$id",
                imageUrl = null,
                sourceApp = "S",
                hasIngredients = true
            )
        }
        every { mealEntryDao.getRecipesForDate(date) } returns flowOf(rows)
        coEvery { recipeDao.getRecipesByIds(any()) } returns (1L..50L).map { id ->
            RecipeEntity(
                id = id,
                url = "u$id",
                title = "T$id",
                imageUrl = null,
                sourceApp = "S",
                ingredients = listOf("ingredient $id")
            )
        }

        val result = repository.getRecipesForDate(date).first()

        coVerify(exactly = 1) { recipeDao.getRecipesByIds((1L..50L).toList()) }
        assertEquals(52, result.size)
        assertEquals(listOf("ingredient 1"), result.first().ingredients)
        assertEquals(emptyList<String>(), result[50].ingredients)
        assertEquals(true, result[50].hasIngredients)
    }

    @Test
    fun `getRecipesForDate skips hydration when no recipe has ingredients`() = runBlocking {
        val date = LocalDate.now()
        val rows = listOf(
            RecipeMetadataEntity(
                id = 1L,
                url = "u1",
                title = "T1",
                imageUrl = null,
                sourceApp = "S1",
                hasIngredients = false
            )
        )
        every { mealEntryDao.getRecipesForDate(date) } returns flowOf(rows)

        val result = repository.getRecipesForDate(date).first()

        assertEquals(emptyList<String>(), result.single().ingredients)
        assertEquals(false, result.single().hasIngredients)
        coVerify(exactly = 0) { recipeDao.getRecipesByIds(any()) }
    }

    @Test
    fun `getRecipeById hydrates the full recipe including ingredients`() = runBlocking {
        coEvery { recipeDao.getRecipeById(3L) } returns RecipeEntity(
            id = 3L,
            url = "u3",
            title = "T3",
            imageUrl = null,
            sourceApp = "S3",
            ingredients = listOf("500 g bloem", "2 eieren")
        )

        val recipe = repository.getRecipeById(3L)

        assertEquals(
            Recipe(
                id = 3L,
                url = "u3",
                title = "T3",
                imageUrl = null,
                sourceApp = "S3",
                ingredients = listOf("500 g bloem", "2 eieren")
            ),
            recipe
        )
        assertEquals(true, recipe?.hasIngredients)
    }

    @Test
    fun `getRecipeById returns null when stored recipe no longer exists`() = runBlocking {
        coEvery { recipeDao.getRecipeById(99L) } returns null

        assertNull(repository.getRecipeById(99L))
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
    fun `getAllUniqueRecipes returns metadata-only unique recipes`() = runBlocking {
        // Given
        val rows = listOf(
            RecipeMetadataEntity(
                id = 1,
                url = "u",
                title = "T",
                imageUrl = null,
                sourceApp = "S",
                hasIngredients = true
            )
        )
        every { recipeDao.getAllUniqueRecipes() } returns flowOf(rows)

        // When
        val result = repository.getAllUniqueRecipes().first()

        // Then
        assertEquals(1, result.size)
        assertEquals("T", result[0].title)
        assertEquals(emptyList<String>(), result[0].ingredients)
        assertEquals(true, result[0].hasIngredients)
    }

    @Test
    fun `searchInLibrary returns metadata-only filtered recipes`() = runBlocking {
        // Given
        val query = "Pasta"
        val rows = listOf(
            RecipeMetadataEntity(
                id = 1,
                url = "u",
                title = "Pasta",
                imageUrl = null,
                sourceApp = "S",
                hasIngredients = false
            )
        )
        every { recipeDao.searchInLibrary("%$query%") } returns flowOf(rows)

        // When
        val result = repository.searchInLibrary(query).first()

        // Then
        assertEquals(1, result.size)
        assertEquals("Pasta", result[0].title)
        assertEquals(emptyList<String>(), result[0].ingredients)
        assertEquals(false, result[0].hasIngredients)
    }

    @Test
    fun `addRecipeToDate clones recipe and saves entry`() = runBlocking {
        // Given
        val recipe = Recipe(
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem")
        )
        val date = LocalDate.now()
        coEvery { recipeDao.insertRecipe(any()) } returns 10L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        // When
        val result = repository.addRecipeToDate(recipe, date)

        // Then
        assertTrue(result is WorkResult.Success)
        coVerify { recipeDao.insertRecipe(match { it.title == "T" && it.ingredients == listOf("500 g bloem") }) }
        coVerify { mealEntryDao.insertMealEntry(match { it.recipeId == 10L && it.date == date }) }
        coVerify(exactly = 0) { recipeDao.getRecipeById(any()) }
    }

    @Test
    fun `addRecipeToDate clones recipe without ingredients without reloading stored row`() = runBlocking {
        val recipe = Recipe(
            id = 5L,
            url = "https://example.com/empty",
            title = "Empty",
            imageUrl = null,
            sourceApp = "S"
        )
        coEvery { recipeDao.insertRecipe(any()) } returns 10L
        coEvery { mealEntryDao.insertMealEntry(any()) } returns Unit

        val result = repository.addRecipeToDate(recipe, LocalDate.now())

        assertTrue(result is WorkResult.Success)
        coVerify(exactly = 0) { recipeDao.getRecipeById(any()) }
        coVerify {
            recipeDao.insertRecipe(
                match {
                    it.title == "Empty" && it.ingredients == emptyList<String>()
                }
            )
        }
    }

    @Test
    fun `addRecipeToDate hydrates ingredients from stored row for metadata-only recipe`() = runBlocking {
        val recipe = Recipe(
            id = 5L,
            url = "https://example.com/pasta",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            hasIngredients = true
        )
        val date = LocalDate.now()
        coEvery { recipeDao.getRecipeById(5L) } returns RecipeEntity(
            id = 5L,
            url = "https://example.com/pasta",
            title = "Pasta",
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
                match {
                    it.ingredients == listOf("500 g bloem", "2 eieren") &&
                        it.url == "https://example.com/pasta"
                }
            )
        }
    }

    @Test
    fun `addRecipeToDate hydrates ingredients from stored row for metadata-only recipe with negative id`() = runBlocking {
        val recipe = Recipe(
            id = -5L,
            url = "https://example.com/pasta",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            hasIngredients = true
        )
        val date = LocalDate.now()
        coEvery { recipeDao.getRecipeById(-5L) } returns RecipeEntity(
            id = -5L,
            url = "https://example.com/pasta",
            title = "Pasta",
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
                match {
                    it.ingredients == listOf("500 g bloem", "2 eieren") &&
                        it.url == "https://example.com/pasta"
                }
            )
        }
    }

    @Test
    fun `addRecipeToDate rejects stale metadata when stored row changed`() = runBlocking {
        val recipe = Recipe(
            id = 5L,
            url = "https://example.com/pasta",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            hasIngredients = true
        )
        coEvery { recipeDao.getRecipeById(5L) } returns RecipeEntity(
            id = 5L,
            url = "https://example.com/pasta",
            title = "Different title",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem")
        )

        val result = repository.addRecipeToDate(recipe, LocalDate.now())

        assertTrue(result is WorkResult.Failure)
        coVerify(exactly = 0) { recipeDao.insertRecipe(any()) }
        coVerify(exactly = 0) { mealEntryDao.insertMealEntry(any()) }
    }

    @Test
    fun `addRecipeToDate rejects stale metadata when stored row was deleted`() = runBlocking {
        val recipe = Recipe(
            id = 5L,
            url = "https://example.com/pasta",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            hasIngredients = true
        )
        coEvery { recipeDao.getRecipeById(5L) } returns null

        val result = repository.addRecipeToDate(recipe, LocalDate.now())

        assertTrue(result is WorkResult.Failure)
        coVerify(exactly = 0) { recipeDao.insertRecipe(any()) }
        coVerify(exactly = 0) { mealEntryDao.insertMealEntry(any()) }
    }
}
