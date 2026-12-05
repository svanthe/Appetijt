package com.svantheemsche.appetijt.ui.weekmenu

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import com.svantheemsche.appetijt.ui.test.MainDispatcherRule
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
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
    private val mockDatabaseExporter: DatabaseExporter = mockk(relaxed = true)
    private val mockGrocerySyncRepository: GrocerySyncRepository = mockk(relaxed = true)
    
    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        every { mockRepository.hasRecipesForDate(any()) } returns flowOf(false)

        // Initialize the ViewModel with mocked dependencies
        viewModel = MainViewModel(
            mealPlanRepository = mockRepository,
            grocerySyncRepository = mockGrocerySyncRepository,
            databaseExporter = mockDatabaseExporter
        )
    }

    @Test
    fun weekMenuScreen_displaysTitleAndFab() {
        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText("Appetijt").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Add Recipe").assertIsDisplayed()
    }

    @Test
    fun weekMenuScreen_displaysRecipesForSelectedDay() {
        val today = LocalDate.now()
        val recipes = listOf(
            Recipe(id = 1, url = "u1", title = "Recipe 1", imageUrl = null, sourceApp = "App")
        )
        every { mockRepository.hasRecipesForDate(any()) } returns flowOf(false)
        
        viewModel.selectDay(today)

        composeTestRule.setContent {
            MaterialTheme {
                WeekMenuScreen(viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText("Recipe 1").assertIsDisplayed()
    }
}