package com.svantheemsche.appetijt.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RecipeTest {

    @Test
    fun `Recipe properties are correctly initialized`() {
        val recipe = Recipe(
            id = 1L,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = "https://example.com/img.jpg",
            sourceApp = "App"
        )

        assertEquals(1L, recipe.id)
        assertEquals("https://example.com", recipe.url)
        assertEquals("Test Recipe", recipe.title)
        assertEquals("https://example.com/img.jpg", recipe.imageUrl)
        assertEquals("App", recipe.sourceApp)
        assertEquals(emptyList<String>(), recipe.ingredients)
        assertEquals(false, recipe.hasIngredients)
    }

    @Test
    fun `Recipe derives hasIngredients from supplied ingredients`() {
        val recipe = Recipe(
            id = 1L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem")
        )

        assertEquals(true, recipe.hasIngredients)
    }

    @Test
    fun `Recipe supports metadata-only rows with ingredients reported as available`() {
        val recipe = Recipe(
            id = 1L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            hasIngredients = true
        )

        assertEquals(emptyList<String>(), recipe.ingredients)
        assertEquals(true, recipe.hasIngredients)
        assertEquals(true, recipe.needsIngredientHydration)
    }

    @Test
    fun `Recipe with loaded ingredients does not need hydration`() {
        val recipe = Recipe(
            id = 1L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem")
        )

        assertEquals(false, recipe.needsIngredientHydration)
    }

    @Test
    fun `Recipe without ingredients does not need hydration`() {
        val recipe = Recipe(
            id = 1L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S"
        )

        assertEquals(false, recipe.needsIngredientHydration)
    }

    @Test
    fun `Recipe copy preserves ingredients`() {
        val recipe = Recipe(
            id = 1L,
            url = "u",
            title = "T",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500 g bloem")
        )
        val copied = recipe.copy(title = "New T")

        assertEquals(listOf("500 g bloem"), copied.ingredients)
    }

    @Test
    fun `Recipe copy works correctly`() {
        val recipe = Recipe(id = 1L, url = "u", title = "T", imageUrl = null, sourceApp = "S")
        val copied = recipe.copy(title = "New T")
        
        assertEquals(1L, copied.id)
        assertEquals("New T", copied.title)
    }
}
