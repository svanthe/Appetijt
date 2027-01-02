package com.svantheemsche.appetijt.ui.weekmenu
import com.svantheemsche.appetijt.data.export.DatabaseExporter

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.MatchMethod
import com.svantheemsche.appetijt.domain.model.NormalizedIngredient
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import com.svantheemsche.appetijt.ui.test.MainDispatcherRule
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class WeekMenuScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @OptIn(ExperimentalCoroutinesApi::class)
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mockRepository: MealPlanRepository = mockk()
    private val mockGetRecipesUseCase: GetRecipesForDateUseCase = mockk()
    private val mockAddSharedUseCase: AddSharedRecipeUseCase = mockk()
    private val mockGetLibraryUseCase: GetLibraryRecipesUseCase = mockk(relaxed = true)
    private val mockAddLibraryUseCase: AddLibraryRecipeToDateUseCase = mockk(relaxed = true)
    private val mockDatabaseExporter: DatabaseExporter = mockk()
    private val mockMatcherRepository: RecipeGroceryMatcherRepository = mockk()
    
    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        every { mockGetRecipesUseCase(any()) } returns flowOf(emptyList())
        every { mockRepository.hasRecipesForDate(any()) } returns flowOf(false)

        // Initialize the ViewModel with mocked dependencies
        viewModel = MainViewModel(
            mealPlanRepository = mockRepository,
            getRecipesForDateUseCase = mockGetRecipesUseCase,
            addSharedRecipeUseCase = mockAddSharedUseCase,
            getLibraryRecipesUseCase = mockGetLibraryUseCase,
            addLibraryRecipeToDateUseCase = mockAddLibraryUseCase,
            databaseExporter = mockDatabaseExporter,
            recipeGroceryMatcherRepository = mockMatcherRepository
        )
    }

    @Test
    fun weekMenuScreen_displaysTitleAndFab() {
        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = {},
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Appetijt").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Add Recipe").assertIsDisplayed()
    }

    @Test
    fun weekMenuScreen_topBarHasNoOverflowMenuAndKeepsMonthLabelAndSettingsActions() {
        var exportClicks = 0
        var importClicks = 0
        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = { exportClicks++ },
                    onImport = { importClicks++ },
                    onImportGrocery = {},
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("overflow_menu_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("More options").assertDoesNotExist()
        composeTestRule.onNodeWithTag("month_year_label").assertIsDisplayed()
        composeTestRule.onNodeWithTag("archive_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_button").performClick()

        composeTestRule.onNodeWithTag("settings_export_button")
            .performScrollTo()
            .performClick()
        assertEquals(1, exportClicks)
        composeTestRule.onNodeWithTag("settings_dialog_title").assertDoesNotExist()

        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.onNodeWithTag("settings_import_button")
            .performScrollTo()
            .performClick()
        assertEquals(1, importClicks)
    }

    @Test
    fun weekMenuScreen_displaysRecipesForSelectedDay() {
        val today = LocalDate.now()
        val recipes = listOf(
            Recipe(id = 1, url = "u1", title = "Recipe 1", imageUrl = null, sourceApp = "App")
        )
        every { mockGetRecipesUseCase(today) } returns flowOf(recipes)
        
        viewModel.selectDay(today)

        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = {},
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Recipe 1").assertIsDisplayed()
    }

    @Test
    fun recipeCard_matchActionRunsMatcherAndShowsResults() {
        val today = LocalDate.now()
        val recipe = Recipe(
            id = 1,
            url = "u1",
            title = "Pannenkoeken",
            imageUrl = null,
            sourceApp = "App",
            ingredients = listOf("500 g bloem")
        )
        val flour = GroceryItem(
            skuId = "SKU1",
            technicalArticleNumber = "TAN1",
            nameShort = "BLOEM",
            mainCategory = "Droge voeding",
            unitOfMeasure = "KG",
            standardUnitSize = 1.0
        )
        coEvery { mockMatcherRepository.matchIngredients(listOf("500 g bloem")) } returns listOf(
            IngredientMatchResult.Matched(
                rawIngredient = "500 g bloem",
                normalized = NormalizedIngredient(
                    raw = "500 g bloem",
                    quantity = 500.0,
                    unit = "g",
                    item = "bloem"
                ),
                groceryItem = flour,
                method = MatchMethod.CATEGORY_FILTERED_FUZZY,
                score = 0.85
            )
        )
        every { mockGetRecipesUseCase(today) } returns flowOf(listOf(recipe))
        viewModel.selectDay(today)

        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = {},
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("match_ingredients_1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ingredient_match_dialog_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_result_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("BLOEM (Droge voeding, 85%)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_close_button").performClick()
        composeTestRule.onNodeWithTag("ingredient_match_dialog_title").assertDoesNotExist()
    }

    @Test
    fun recipeCard_matchActionHydratesMetadataOnlyRecipeBeforeMatching() {
        val today = LocalDate.now()
        val metadataRecipe = Recipe(
            id = 2,
            url = "u2",
            title = "Soep",
            imageUrl = null,
            sourceApp = "App",
            hasIngredients = true
        )
        val storedRecipe = metadataRecipe.copy(ingredients = listOf("1 ui"))
        val onion = GroceryItem(
            skuId = "SKU2",
            technicalArticleNumber = "TAN2",
            nameShort = "UI",
            mainCategory = "Groenten",
            unitOfMeasure = "KG",
            standardUnitSize = 1.0
        )
        coEvery { mockRepository.getRecipeById(2L) } returns storedRecipe
        coEvery { mockMatcherRepository.matchIngredients(listOf("1 ui")) } returns listOf(
            IngredientMatchResult.Matched(
                rawIngredient = "1 ui",
                normalized = NormalizedIngredient(
                    raw = "1 ui",
                    quantity = 1.0,
                    item = "ui"
                ),
                groceryItem = onion,
                method = MatchMethod.CATEGORY_FILTERED_FUZZY,
                score = 0.9
            )
        )
        every { mockGetRecipesUseCase(today) } returns flowOf(listOf(metadataRecipe))
        viewModel.selectDay(today)

        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = {},
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("match_ingredients_2").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ingredient_match_result_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("UI (Groenten, 90%)").assertIsDisplayed()
    }

    @Test
    fun settingsDialog_showsCatalogStatusAndInvokesConnect() {
        var connectClicks = 0
        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = {},
                    onConnectCatalog = { connectClicks++ }
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.onNodeWithTag("settings_dialog_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("catalog_status").assertTextEquals("Not connected")
        composeTestRule.onNodeWithTag("sync_catalog_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("connect_catalog_button").performClick()

        assertEquals(1, connectClicks)
    }

    @Test
    fun settingsDialog_showsSyncErrorDisconnectActionAndExportScope() {
        var disconnectClicks = 0
        composeTestRule.setContent {
            MaterialTheme {
                SettingsDialog(
                    isCatalogConnected = true,
                    isGrocerySyncing = false,
                    lastSyncResult = null,
                    lastSyncError = "Grocery sync failed: network down",
                    onConnectCatalog = {},
                    onDisconnectCatalog = { disconnectClicks++ },
                    onSyncCatalog = {},
                    onImportGrocery = {},
                    onExport = {},
                    onImport = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("last_sync_error")
            .assertTextEquals("Grocery sync failed: network down")
        composeTestRule.onNodeWithTag("disconnect_catalog_button").performClick()
        composeTestRule.onNodeWithText("grocery catalog, and purchase data", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(1, disconnectClicks)
    }

    @Test
    fun settingsDialog_importGroceryInvokesCallback() {
        var importClicks = 0
        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(
                    viewModel = viewModel,
                    onExport = {},
                    onImport = {},
                    onImportGrocery = { importClicks++ },
                    onConnectCatalog = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.onNodeWithTag("import_grocery_button").performScrollTo().performClick()

        assertEquals(1, importClicks)
    }
}
