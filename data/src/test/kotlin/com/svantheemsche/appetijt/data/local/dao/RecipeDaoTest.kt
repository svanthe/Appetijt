package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecipeDaoTest {

    private lateinit var database: AppetijtDatabase
    private lateinit var recipeDao: RecipeDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppetijtDatabase::class.java
        ).allowMainThreadQueries().build()
        recipeDao = database.recipeDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun recipeDao_insertAndGetById_returnsPersistedEntity() = runBlocking {
        // Given
        val recipe = RecipeEntity(
            id = 1L,
            url = "https://example.com/recipe",
            title = "Test Recipe",
            imageUrl = "https://example.com/image.jpg",
            sourceApp = "TestApp"
        )

        // When
        recipeDao.insertRecipe(recipe)
        val loaded = recipeDao.getRecipeById(1L)

        // Then
        assertEquals(recipe, loaded)
    }

    @Test
    fun recipeDao_ingredientsRoundTrip_returnsPersistedList() = runBlocking {
        val recipe = RecipeEntity(
            id = 2L,
            url = "https://example.com/ingredients",
            title = "Ingredients Recipe",
            imageUrl = null,
            sourceApp = null,
            ingredients = listOf("500 g bloem", "2 eieren")
        )

        recipeDao.insertRecipe(recipe)
        val loaded = recipeDao.getRecipeById(2L)

        assertEquals(recipe, loaded)
        val libraryRow = recipeDao.getAllUniqueRecipes().first().single { it.id == 2L }
        assertEquals("Ingredients Recipe", libraryRow.title)
        assertEquals(true, libraryRow.hasIngredients)
        val searchRow = recipeDao.searchInLibrary("%Ingredients%").first().single { it.id == 2L }
        assertEquals("Ingredients Recipe", searchRow.title)
        assertEquals(true, searchRow.hasIngredients)
    }

    @Test
    fun recipeDao_libraryMetadataFlagsRecipesWithoutIngredients() = runBlocking {
        recipeDao.insertRecipe(
            RecipeEntity(
                id = 3L,
                url = "https://example.com/empty",
                title = "Empty Recipe",
                imageUrl = null,
                sourceApp = null,
                ingredients = emptyList()
            )
        )

        val row = recipeDao.getAllUniqueRecipes().first().single { it.id == 3L }
        assertEquals(false, row.hasIngredients)
    }

    @Test
    fun recipeDao_getRecipesByIds_returnsFullRowsWithIngredients() = runBlocking {
        recipeDao.insertRecipe(
            RecipeEntity(
                id = 4L,
                url = "https://example.com/four",
                title = "Four",
                imageUrl = null,
                sourceApp = null,
                ingredients = listOf("1 ui", "2 tomaten")
            )
        )
        recipeDao.insertRecipe(
            RecipeEntity(
                id = 5L,
                url = "https://example.com/five",
                title = "Five",
                imageUrl = null,
                sourceApp = null,
                ingredients = emptyList()
            )
        )

        val loaded = recipeDao.getRecipesByIds(listOf(4L, 5L, 999L)).associateBy { it.id }

        assertEquals(setOf(4L, 5L), loaded.keys)
        assertEquals(listOf("1 ui", "2 tomaten"), loaded[4L]?.ingredients)
        assertEquals(emptyList<String>(), loaded[5L]?.ingredients)
    }

    @Test
    fun recipeDao_deleteById_removesRecipe() = runBlocking {
        // Given
        val recipe = RecipeEntity(
            id = 1L,
            url = "https://example.com/recipe",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null
        )
        recipeDao.insertRecipe(recipe)

        // When
        recipeDao.deleteById(1L)
        val loaded = recipeDao.getRecipeById(1L)

        // Then
        assertNull(loaded)
    }
}
