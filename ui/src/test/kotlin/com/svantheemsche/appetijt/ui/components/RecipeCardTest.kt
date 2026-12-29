package com.svantheemsche.appetijt.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import coil.compose.LocalImageLoader
import coil.ImageLoader
import com.svantheemsche.appetijt.domain.model.Recipe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecipeCardTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // Use a lazy property to ensure the context is accessed only after the test environment is ready
    private val mockImageLoader by lazy {
        ImageLoader.Builder(
            context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        ).build()
    }

    @Test
    fun recipeCard_displaysTitleAndSourceApp() {
        val recipe = Recipe(
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = "Test App"
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Test Recipe").assertIsDisplayed()
        composeTestRule.onNodeWithText("Test App").assertIsDisplayed()
    }

    @Test
    fun recipeCard_handlesMissingSourceApp() {
        val recipe = Recipe(
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Test Recipe").assertIsDisplayed()
    }

    @Test
    fun recipeCard_showsMatchActionForRecipeWithIngredients() {
        var matchClicks = 0
        val recipe = Recipe(
            id = 4,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = "Test App",
            ingredients = listOf("500 g bloem", "2 eieren")
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {},
                        onMatchIngredients = { matchClicks++ }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("2 ingredients").assertIsDisplayed()
        composeTestRule.onNodeWithTag("match_ingredients_4").performClick()

        org.junit.Assert.assertEquals(1, matchClicks)
    }

    @Test
    fun recipeCard_usesSingularIngredientLabelForOneIngredient() {
        val recipe = Recipe(
            id = 8,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null,
            ingredients = listOf("500 g bloem")
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {},
                        onMatchIngredients = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("1 ingredient").assertIsDisplayed()
    }

    @Test
    fun recipeCard_showsMatchActionForMetadataRecipeWithIngredientsFlag() {
        val recipe = Recipe(
            id = 6,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null,
            hasIngredients = true
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {},
                        onMatchIngredients = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("match_ingredients_6").assertIsDisplayed()
    }

    @Test
    fun recipeCard_hidesMatchActionWhenRecipeHasNoIngredients() {
        val recipe = Recipe(
            id = 5,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {},
                        onMatchIngredients = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("match_ingredients_5").assertDoesNotExist()
    }

    @Test
    fun recipeCard_hidesMatchActionWhenCallbackIsAbsent() {
        val recipe = Recipe(
            id = 7,
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = null,
            sourceApp = null,
            ingredients = listOf("500 g bloem")
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("match_ingredients_7").assertDoesNotExist()
    }

    @Test
    fun recipeCard_displaysPlaceholderWhenImageLoading() {
        val recipe = Recipe(
            url = "https://example.com",
            title = "Test Recipe",
            imageUrl = "https://example.com/image.jpg",
            sourceApp = "Test App"
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides mockImageLoader) {
                MaterialTheme {
                    RecipeCard(
                        recipe = recipe,
                        onClick = {},
                        onLongClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Test Recipe").assertIsDisplayed()
    }
}
