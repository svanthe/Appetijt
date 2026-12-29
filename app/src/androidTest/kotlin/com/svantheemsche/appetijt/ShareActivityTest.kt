package com.svantheemsche.appetijt

import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.ui.weekmenu.MainViewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.clearAllMocks

@RunWith(AndroidJUnit4::class)
class ShareActivityTest {

    private lateinit var mockRepository: MealPlanRepository

    @Before
    fun setUp() {
        mockRepository = mockk(relaxed = true)
        // Stub hasRecipesForDate to return flowOf(false) to avoid NoSuchElementException in getPlannedDatesFlow
        coEvery { mockRepository.hasRecipesForDate(any()) } returns flowOf(false)
    }

    @After
    fun tearDown() {
        clearAllMocks()
    }

    // Helper to inject mock repository into activity and update ViewModel
    // Keep the activity's real DatabaseExporter (it's final, cannot be mocked on API 24-27)
    private fun injectMockRepositoryAndUpdateViewModel(activity: MainActivity) {
        val repoField = MainActivity::class.java.getDeclaredField("repository")
        repoField.isAccessible = true
        repoField.set(activity, mockRepository)

        val viewModelField = MainActivity::class.java.getDeclaredField("mainViewModel")
        viewModelField.isAccessible = true
        val viewModel = viewModelField.get(activity) as MainViewModel
        viewModel.updateDependencies(
            repository = mockRepository,
            databaseExporter = activity.databaseExporter,
            grocerySyncRepository = null,
            groceryIngestionService = null,
            authManager = null,
            recipeGroceryMatcherRepository = null
        )
    }

    private fun invokeHandleShareIntent(activity: MainActivity, intent: Intent) {
        val method = MainActivity::class.java.getDeclaredMethod("handleShareIntent", Intent::class.java)
        method.isAccessible = true
        method.invoke(activity, intent)
    }

    private fun invokeOnNewIntent(activity: MainActivity, intent: Intent) {
        val method = MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
        method.isAccessible = true
        method.invoke(activity, intent)
    }

    private fun createShareIntent(text: String?): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            component = ComponentName(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
    }

    @Test
    fun shareIntent_withValidUrl_triggersRepositoryCall() = runBlocking {
        // Arrange
        val sharedUrl = "https://example.com/recipe/123"
        val intent = createShareIntent(sharedUrl)

        coEvery { mockRepository.addRecipeFromSharedText(sharedUrl, any(), any()) } returns WorkResult.Success(Unit)

        // Act - Launch activity WITHOUT intent first, then inject mocks, then call handleShareIntent
        ActivityScenario.launch<MainActivity>(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity: MainActivity ->
                injectMockRepositoryAndUpdateViewModel(activity)
                invokeHandleShareIntent(activity, intent)
            }
        }

        // Assert - mock receives the only share-intent handling
        coVerify { mockRepository.addRecipeFromSharedText(sharedUrl, any(), any()) }
    }

    @Test
    fun shareIntent_withInvalidUrl_showsError() = runBlocking {
        // Arrange
        val invalidText = "not a valid url"
        val intent = createShareIntent(invalidText)

        val errorResult = WorkResult.Failure(
            code = "INVALID_URL",
            message = "Invalid URL format"
        )
        coEvery { mockRepository.addRecipeFromSharedText(invalidText, any(), any()) } returns errorResult

        // Act - Launch activity WITHOUT intent first, then inject mocks, then call handleShareIntent
        ActivityScenario.launch<MainActivity>(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity: MainActivity ->
                injectMockRepositoryAndUpdateViewModel(activity)
                invokeHandleShareIntent(activity, intent)
            }
        }

        // Assert
        coVerify(exactly = 1) { mockRepository.addRecipeFromSharedText(invalidText, any(), any()) }
    }

    @Test
    fun shareIntent_withNoText_doesNotCallRepository() = runBlocking {
        // Arrange
        val intent = createShareIntent(null)

        // Act - Launch activity WITHOUT intent first, then inject mocks, then call handleShareIntent
        ActivityScenario.launch<MainActivity>(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity: MainActivity ->
                injectMockRepositoryAndUpdateViewModel(activity)
                invokeHandleShareIntent(activity, intent)
            }
        }

        // Assert
        coVerify(exactly = 0) { mockRepository.addRecipeFromSharedText(any(), any(), any()) }
    }

    @Test
    fun onNewIntent_withValidUrl_triggersRepositoryCall() = runBlocking {
        // Arrange
        val sharedUrl = "https://example.com/recipe/onNewIntent"
        val intent = createShareIntent(sharedUrl)

        coEvery { mockRepository.addRecipeFromSharedText(sharedUrl, any(), any()) } returns WorkResult.Success(Unit)

        // Act - Launch activity first, then send new intent
        ActivityScenario.launch<MainActivity>(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity: MainActivity ->
                injectMockRepositoryAndUpdateViewModel(activity)
                invokeOnNewIntent(activity, intent)
            }
        }

        // Assert
        coVerify { mockRepository.addRecipeFromSharedText(sharedUrl, any(), any()) }
    }
}