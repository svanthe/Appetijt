package com.svantheemsche.appetijt.ui.weekmenu

import com.svantheemsche.appetijt.data.export.DatabaseExporter

import androidx.lifecycle.viewModelScope
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import com.svantheemsche.appetijt.domain.model.NormalizedIngredient
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.ui.test.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mockRepository: MealPlanRepository = mockk()
    private val mockGetRecipesUseCase: GetRecipesForDateUseCase = mockk()
    private val mockAddSharedUseCase: AddSharedRecipeUseCase = mockk()
    private val mockGetLibraryUseCase: GetLibraryRecipesUseCase = mockk()
    private val mockAddLibraryUseCase: AddLibraryRecipeToDateUseCase = mockk()
    private val mockDatabaseExporter: DatabaseExporter = mockk()
    private val mockMatcherRepository: RecipeGroceryMatcherRepository = mockk()
    private val todayRecipes = MutableStateFlow<List<Recipe>>(emptyList())
    
    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        every { mockGetRecipesUseCase(any()) } returns flowOf(emptyList())
        every { mockGetRecipesUseCase(LocalDate.now()) } returns todayRecipes
        every { mockGetLibraryUseCase(any()) } returns flowOf(emptyList())
        coEvery { mockRepository.addRecipeFromSharedTextOnce(any(), any(), any(), any()) } coAnswers {
            mockRepository.addRecipeFromSharedText(secondArg(), thirdArg(), arg(3))
        }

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

    private fun groceryItem(tan: String = "TAN1", name: String = "BLOEM") = GroceryItem(
        skuId = "SKU_$tan",
        technicalArticleNumber = tan,
        nameShort = name,
        mainCategory = "Droge voeding",
        unitOfMeasure = "KG",
        standardUnitSize = 1.0
    )

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun init_loadsAppetijtState() = runTest {
        verify(exactly = 1) { mockGetRecipesUseCase(match { it == LocalDate.now() }) }
    }

    @Test
    fun selectDay_updatesStateAndLoadsRecipes() = runTest {
        val testDate = LocalDate.now().plusDays(2)
        val recipes = listOf(Recipe(id = 1, url = "u", title = "T", imageUrl = null, sourceApp = "S"))
        every { mockGetRecipesUseCase(testDate) } returns flowOf(recipes)

        viewModel.selectDay(testDate)
        advanceUntilIdle()

        assertEquals(testDate, viewModel.state.value.selectedDate)
        assertEquals(recipes, viewModel.state.value.recipesForSelectedDay)
        assertNull(viewModel.state.value.errorMessage)
    }

    @Test
    fun selectDay_ignoresUpdatesFromPreviouslySelectedDates() = runTest {
        val firstDate = viewModel.state.value.selectedDate.plusDays(1)
        val secondDate = firstDate.plusDays(1)
        val recipe = Recipe(id = 1, url = "u", title = "T", imageUrl = null, sourceApp = "S")
        val firstDateRecipes = MutableStateFlow<List<Recipe>>(emptyList())
        val secondDateRecipes = MutableStateFlow<List<Recipe>>(emptyList())
        every { mockGetRecipesUseCase(firstDate) } returns firstDateRecipes
        every { mockGetRecipesUseCase(secondDate) } returns secondDateRecipes

        viewModel.selectDay(firstDate)
        advanceUntilIdle()
        viewModel.selectDay(secondDate)
        advanceUntilIdle()

        todayRecipes.value = listOf(recipe)
        firstDateRecipes.value = listOf(recipe)
        advanceUntilIdle()
        assertEquals(secondDate, viewModel.state.value.selectedDate)
        assertTrue(viewModel.state.value.recipesForSelectedDay.isEmpty())

        val selectedDayRecipes = listOf(recipe.copy(id = 2))
        secondDateRecipes.value = selectedDayRecipes
        advanceUntilIdle()
        assertEquals(selectedDayRecipes, viewModel.state.value.recipesForSelectedDay)
    }

    @Test
    fun shiftWeeks_updatesWeekDates() = runTest {
        val initialWeekDates = viewModel.state.value.weekDates
        
        viewModel.shiftWeeks(1)
        var newWeekDates = viewModel.state.value.weekDates
        assertEquals(7, newWeekDates.size)
        assertTrue(newWeekDates[0] == initialWeekDates[0].plusWeeks(1))

        viewModel.shiftWeeks(-2)
        newWeekDates = viewModel.state.value.weekDates
        assertTrue(newWeekDates[0] == initialWeekDates[0].minusWeeks(1))
    }

    @Test
    fun saveSharedRecipe_showsLoadingThenRefreshesOnSuccess() = runTest {
        val testDate = LocalDate.now()
        coEvery { mockRepository.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Success(Unit)

        viewModel.saveSharedRecipe("https://e.com", "Title", testDate)
        advanceUntilIdle()
        
        coVerify { mockRepository.addRecipeFromSharedText("https://e.com", "Title", testDate) }
        verify { mockGetRecipesUseCase(testDate) }
    }

    @Test
    fun `saveSharedRecipe_setsErrorMessageOnFailure`() = runTest {
        val testDate = LocalDate.now()
        coEvery { mockRepository.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Failure(ErrorCodes.NETWORK_ERROR, "Failed")

        viewModel.saveSharedRecipe("https://e.com", testDate)
        advanceUntilIdle()

        assertEquals("Failed", viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun deleteRecipe_callsRepositoryAndRefreshes() = runTest {
        val date = viewModel.state.value.selectedDate
        coEvery { mockRepository.deleteMealEntry(date, 10L) } returns WorkResult.Success(Unit)

        viewModel.deleteRecipe(10L, date)
        advanceUntilIdle()

        coVerify { mockRepository.deleteMealEntry(date, 10L) }
        verify { mockGetRecipesUseCase(date) }
    }

    @Test
    fun moveRecipe_selectsDestinationAndPreservesDisplayedWeek() = runTest {
        viewModel.shiftWeeks(1)
        val displayedWeek = viewModel.state.value.weekDates
        val from = displayedWeek.first()
        val to = from.plusDays(1)
        viewModel.selectDay(from)
        val recipe = Recipe(id = 1, url = "u", title = "T", imageUrl = null, sourceApp = "S")
        every { mockGetRecipesUseCase(to) } returns flowOf(listOf(recipe))
        coEvery { mockRepository.updateRecipeDate(1L, from, to) } returns WorkResult.Success(Unit)

        viewModel.moveRecipe(1L, from, to)
        advanceUntilIdle()

        coVerify { mockRepository.updateRecipeDate(1L, from, to) }
        assertEquals(to, viewModel.state.value.selectedDate)
        assertEquals(displayedWeek, viewModel.state.value.weekDates)
        assertEquals(listOf(recipe), viewModel.state.value.recipesForSelectedDay)
    }

    @Test
    fun searchLibrary_updatesStateAndReloadsLibrary() = runTest {
        val query = "Pasta"
        val recipes = listOf(Recipe(id = 5, url = "u", title = "Pasta", imageUrl = null, sourceApp = "S"))
        every { mockGetLibraryUseCase(query) } returns flowOf(recipes)

        viewModel.searchLibrary(query)
        advanceUntilIdle()

        assertEquals(query, viewModel.state.value.librarySearchQuery)
        assertEquals(recipes, viewModel.state.value.libraryRecipes)
    }

    @Test
    fun addLibraryRecipeToDate_callsUseCaseAndRefreshesIfSelected() = runTest {
        val recipe = Recipe(id = 5, url = "u", title = "P", imageUrl = null, sourceApp = "S")
        val selectedDate = viewModel.state.value.selectedDate
        coEvery { mockAddLibraryUseCase(recipe, selectedDate) } returns WorkResult.Success(Unit)

        viewModel.addLibraryRecipeToDate(recipe, selectedDate)
        advanceUntilIdle()

        coVerify { mockAddLibraryUseCase(recipe, selectedDate) }
        verify { mockGetRecipesUseCase(selectedDate) }
    }

    @Test
    fun addLibraryRecipeToDate_setsErrorMessageOnFailure() = runTest {
        val recipe = Recipe(id = 5, url = "u", title = "P", imageUrl = null, sourceApp = "S")
        val date = LocalDate.now()
        coEvery { mockAddLibraryUseCase(recipe, date) } returns WorkResult.Failure(ErrorCodes.DATABASE_ERROR, "Fail")

        viewModel.addLibraryRecipeToDate(recipe, date)
        advanceUntilIdle()

        assertNotNull(viewModel.state.value.errorMessage)
        assertEquals("Fail", viewModel.state.value.errorMessage)
    }

    @Test
    fun getPlannedDatesFlow_emitsSetsOfDatesWithRecipes() = runTest {
        val dates = viewModel.state.value.weekDates
        every { mockRepository.hasRecipesForDate(any()) } returns flowOf(false)
        every { mockRepository.hasRecipesForDate(dates[0]) } returns flowOf(true)
        every { mockRepository.hasRecipesForDate(dates[2]) } returns flowOf(true)

        val plannedDates = viewModel.getPlannedDatesFlow().first()
        
        assertTrue(plannedDates.contains(dates[0]))
        assertTrue(plannedDates.contains(dates[2]))
        assertFalse(plannedDates.contains(dates[1]))
    }

    @Test
    fun getPlannedDatesFlow_retriesAfterTransientDatabaseError() = runTest {
        val dates = viewModel.state.value.weekDates
        var attempts = 0
        every { mockRepository.hasRecipesForDate(any()) } answers {
            if (firstArg<LocalDate>() == dates[0] && attempts++ == 0) {
                flow { throw IllegalStateException("database closed") }
            } else {
                flowOf(firstArg<LocalDate>() == dates[0])
            }
        }

        val plannedDates = viewModel.getPlannedDatesFlow().first()

        assertTrue(plannedDates.contains(dates[0]))
    }

    @Test
    fun selectDay_survivesRepositoryError() = runTest {
        val testDate = LocalDate.now().plusDays(3)
        every { mockGetRecipesUseCase(testDate) } returns flow { throw IllegalStateException("database closed") }

        viewModel.selectDay(testDate)
        advanceUntilIdle()

        assertEquals(testDate, viewModel.state.value.selectedDate)
    }

    @Test
    fun searchLibrary_survivesRepositoryError() = runTest {
        every { mockGetLibraryUseCase("Pasta") } returns flow { throw IllegalStateException("database closed") }

        viewModel.searchLibrary("Pasta")
        advanceUntilIdle()

        assertEquals("Pasta", viewModel.state.value.librarySearchQuery)
    }

    @Test
    fun matchIngredientsForRecipe_sanitizesBoundsInputAndPublishesResults() = runTest {
        val results = listOf(
            IngredientMatchResult.Matched(
                rawIngredient = "500g bloem",
                normalized = NormalizedIngredient(raw = "500g bloem", quantity = 500.0, unit = "g", item = "bloem"),
                groceryItem = groceryItem(),
                method = MatchMethod.CATEGORY_FILTERED_FUZZY,
                score = 0.9
            )
        )
        coEvery { mockMatcherRepository.matchIngredients(any()) } returns results
        val ingredients = buildList {
            add("  500g   bloem ")
            add("   ")
            add("a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH + 10))
            repeat(IngredientLimits.MAX_BATCH_SIZE + 5) { add("extra $it") }
        }
        val recipe = Recipe(id = 7, url = "u", title = "Pasta", imageUrl = null, sourceApp = "S", ingredients = ingredients)

        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        coVerify {
            mockMatcherRepository.matchIngredients(
                match { lines ->
                    lines.size == IngredientLimits.MAX_BATCH_SIZE &&
                        lines.first() == "500g bloem" &&
                        lines.all { it.length <= IngredientLimits.MAX_RECIPE_LINE_LENGTH }
                }
            )
        }
        val state = viewModel.state.value
        assertEquals(7L, state.matchingIngredientRecipeId)
        assertEquals(results, state.ingredientMatches)
        assertFalse(state.isMatchingIngredients)
        assertNull(state.ingredientMatchError)
    }

    @Test
    fun matchIngredientsForRecipe_showsErrorWhenRecipeHasNoIngredients() = runTest {
        val recipe = Recipe(id = 8, url = "u", title = "Empty", imageUrl = null, sourceApp = "S")

        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(8L, state.matchingIngredientRecipeId)
        assertEquals("No ingredients found for this recipe", state.ingredientMatchError)
        assertFalse(state.isMatchingIngredients)
        coVerify(exactly = 0) { mockMatcherRepository.matchIngredients(any()) }
    }

    @Test
    fun matchIngredientsForRecipe_loadsStoredIngredientsForMetadataRecipe() = runTest {
        val recipe = Recipe(
            id = 7,
            url = "u",
            title = "Soep",
            imageUrl = null,
            sourceApp = "S",
            ingredients = emptyList(),
            hasIngredients = true
        )
        val fullRecipe = recipe.copy(ingredients = listOf("1 ui"))
        coEvery { mockRepository.getRecipeById(7) } returns fullRecipe
        coEvery { mockMatcherRepository.matchIngredients(listOf("1 ui")) } returns listOf(
            IngredientMatchResult.Manual(
                rawIngredient = "1 ui",
                normalized = null,
                reason = ManualMatchReason.NO_CONFIDENT_MATCH
            )
        )

        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        coVerify(exactly = 1) { mockMatcherRepository.matchIngredients(listOf("1 ui")) }
        assertEquals(1, viewModel.state.value.ingredientMatches.size)
        assertNull(viewModel.state.value.ingredientMatchError)
    }

    @Test
    fun matchIngredientsForRecipe_handlesMatcherFailure() = runTest {
        coEvery { mockMatcherRepository.matchIngredients(any()) } throws IllegalStateException("db closed")
        val recipe = Recipe(
            id = 9,
            url = "u",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500g bloem")
        )

        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("Failed to match ingredients", state.ingredientMatchError)
        assertFalse(state.isMatchingIngredients)
        assertTrue(state.ingredientMatches.isEmpty())
    }

    @Test
    fun matchIngredientsForRecipe_reportsUnavailableMatcher() = runTest {
        val viewModelWithoutMatcher = MainViewModel(
            mealPlanRepository = mockRepository,
            getRecipesForDateUseCase = mockGetRecipesUseCase,
            addSharedRecipeUseCase = mockAddSharedUseCase,
            getLibraryRecipesUseCase = mockGetLibraryUseCase,
            addLibraryRecipeToDateUseCase = mockAddLibraryUseCase,
            databaseExporter = mockDatabaseExporter
        )
        val recipe = Recipe(
            id = 9,
            url = "u",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500g bloem")
        )

        viewModelWithoutMatcher.matchIngredientsForRecipe(recipe)

        assertEquals("Grocery matching is not available", viewModelWithoutMatcher.state.value.ingredientMatchError)
        assertFalse(viewModelWithoutMatcher.state.value.isMatchingIngredients)
        viewModelWithoutMatcher.viewModelScope.cancel()
    }

    @Test
    fun dismissIngredientMatches_clearsState() = runTest {
        val recipe = Recipe(
            id = 10,
            url = "u",
            title = "Pasta",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("500g bloem")
        )
        coEvery { mockMatcherRepository.matchIngredients(any()) } returns listOf(
            IngredientMatchResult.Manual(
                rawIngredient = "500g bloem",
                normalized = null,
                reason = ManualMatchReason.BLANK_INGREDIENT
            )
        )
        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        viewModel.dismissIngredientMatches()

        val state = viewModel.state.value
        assertNull(state.matchingIngredientRecipeId)
        assertTrue(state.ingredientMatches.isEmpty())
        assertNull(state.ingredientMatchError)
        assertFalse(state.isMatchingIngredients)
    }

    @Test
    fun updateDependencies_replacesMatcherRepository() = runTest {
        coEvery { mockMatcherRepository.matchIngredients(any()) } returns emptyList()
        val replacement = mockk<RecipeGroceryMatcherRepository>()
        coEvery { replacement.matchIngredients(any()) } returns listOf(
            IngredientMatchResult.Manual(
                rawIngredient = "1 ui",
                normalized = null,
                reason = ManualMatchReason.NO_CONFIDENT_MATCH
            )
        )
        val recipe = Recipe(
            id = 11,
            url = "u",
            title = "Soep",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("1 ui")
        )

        viewModel.updateDependencies(
            repository = mockRepository,
            databaseExporter = mockDatabaseExporter,
            grocerySyncRepository = null,
            groceryIngestionService = null,
            authManager = null,
            recipeGroceryMatcherRepository = replacement
        )
        advanceUntilIdle()
        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        coVerify(exactly = 0) { mockMatcherRepository.matchIngredients(any()) }
        coVerify(exactly = 1) { replacement.matchIngredients(listOf("1 ui")) }
        assertEquals(1, viewModel.state.value.ingredientMatches.size)
    }

    @Test
    fun matchIngredientsForRecipe_isIgnoredDuringDatabaseImport() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        val recipe = Recipe(
            id = 12,
            url = "u",
            title = "Soep",
            imageUrl = null,
            sourceApp = "S",
            ingredients = listOf("1 ui")
        )
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.matchIngredientsForRecipe(recipe)
        advanceUntilIdle()

        coVerify(exactly = 0) { mockMatcherRepository.matchIngredients(any()) }
        assertNull(viewModel.state.value.matchingIngredientRecipeId)
        assertEquals("Database import in progress", viewModel.state.value.snackbarMessage)
        importGate.complete(true)
        importJob.join()
    }

    @Test
    fun selectDay_isIgnoredDuringDatabaseImport() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        val originalDate = viewModel.state.value.selectedDate
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.selectDay(originalDate.plusDays(2))
        advanceUntilIdle()

        assertEquals(originalDate, viewModel.state.value.selectedDate)
        assertTrue(viewModel.state.value.isLoading)
        importGate.complete(false)
        importJob.join()
    }

    @Test
    fun saveSharedRecipe_preservesImportFailureWhileQueuedReplayStarts() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        val saveGate = CompletableDeferred<WorkResult<Unit>>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        coEvery { mockRepository.addRecipeFromSharedText(any(), any(), any()) } coAnswers { saveGate.await() }
        val date = viewModel.state.value.selectedDate
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.saveSharedRecipe("https://e.com/recipe", "Shared recipe", date)
        runCurrent()
        importGate.complete(false)
        importJob.join()
        runCurrent()

        assertEquals("Failed to import database", viewModel.state.value.errorMessage)
        saveGate.complete(WorkResult.Success(Unit))
        advanceUntilIdle()
        assertNull(viewModel.state.value.errorMessage)
    }

    @Test
    fun queuedShareInterruptedBySuccessfulImportReplaysOnRestoredRepository() = runTest {
        val firstUri = mockk<android.net.Uri>()
        val secondUri = mockk<android.net.Uri>()
        val firstGate = CompletableDeferred<Boolean>()
        val secondGate = CompletableDeferred<Boolean>()
        val saveGate = CompletableDeferred<WorkResult<Unit>>()
        coEvery { mockDatabaseExporter.importFromUri(firstUri) } coAnswers { firstGate.await() }
        coEvery { mockDatabaseExporter.importFromUri(secondUri) } coAnswers { secondGate.await() }
        coEvery {
            mockRepository.addRecipeFromSharedText("https://e.com/interrupted", "Interrupted", any())
        } coAnswers { saveGate.await() }
        val replacement = mockk<MealPlanRepository>()
        coEvery { replacement.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Success(Unit)
        coEvery { replacement.addRecipeFromSharedTextOnce(any(), any(), any(), any()) } returns WorkResult.Success(Unit)
        val date = viewModel.state.value.selectedDate
        val firstImport = launch { viewModel.importDatabase(firstUri) }
        runCurrent()
        viewModel.saveSharedRecipe("https://e.com/interrupted", "Interrupted", date)
        runCurrent()
        firstGate.complete(false)
        firstImport.join()
        runCurrent()

        val secondImport = launch { viewModel.importDatabase(secondUri) }
        runCurrent()
        saveGate.complete(WorkResult.Success(Unit))
        runCurrent()
        viewModel.setOnImportSuccess {
            viewModel.updateDependencies(
                repository = replacement,
                databaseExporter = mockDatabaseExporter,
                grocerySyncRepository = null,
                groceryIngestionService = null,
                authManager = null,
                recipeGroceryMatcherRepository = mockMatcherRepository
            )
        }
        secondGate.complete(true)
        secondImport.join()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            replacement.addRecipeFromSharedTextOnce(any(), "https://e.com/interrupted", "Interrupted", date)
        }
    }

    @Test
    fun queuedSharedRecipeFailuresRemainVisibleAfterAnotherQueuedSaveSucceeds() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        coEvery { mockRepository.addRecipeFromSharedText("https://e.com/bad", "Bad", any()) } returns
            WorkResult.Failure(ErrorCodes.NETWORK_ERROR, "Bad recipe")
        coEvery { mockRepository.addRecipeFromSharedText("https://e.com/good", "Good", any()) } returns
            WorkResult.Success(Unit)
        val date = viewModel.state.value.selectedDate
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.saveSharedRecipe("https://e.com/bad", "Bad", date)
        viewModel.saveSharedRecipe("https://e.com/good", "Good", date)
        runCurrent()
        importGate.complete(false)
        importJob.join()
        advanceUntilIdle()

        assertEquals("Bad recipe", viewModel.state.value.errorMessage)
        coVerify(exactly = 1) { mockRepository.addRecipeFromSharedText("https://e.com/good", "Good", date) }
    }

    @Test
    fun saveSharedRecipe_usesRepositoryReplacedByImportCallbackBeforeReplay() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        coEvery { mockRepository.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Success(Unit)
        val replacement = mockk<MealPlanRepository>()
        coEvery { replacement.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Success(Unit)
        coEvery { replacement.addRecipeFromSharedTextOnce(any(), any(), any(), any()) } returns WorkResult.Success(Unit)
        val date = viewModel.state.value.selectedDate
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.saveSharedRecipe("https://e.com/replaced", "Replaced recipe", date)
        runCurrent()
        viewModel.setOnImportSuccess {
            viewModel.updateDependencies(
                repository = replacement,
                databaseExporter = mockDatabaseExporter,
                grocerySyncRepository = null,
                groceryIngestionService = null,
                authManager = null,
                recipeGroceryMatcherRepository = mockMatcherRepository
            )
        }
        importGate.complete(true)
        importJob.join()
        advanceUntilIdle()

        coVerify(exactly = 0) { mockRepository.addRecipeFromSharedText(any(), any(), any()) }
        coVerify(exactly = 1) {
            replacement.addRecipeFromSharedTextOnce(any(), "https://e.com/replaced", "Replaced recipe", date)
        }
    }

    @Test
    fun saveSharedRecipe_isQueuedDuringDatabaseImportAndReplayedAfterFailure() = runTest {
        val uri = mockk<android.net.Uri>()
        val importGate = CompletableDeferred<Boolean>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } coAnswers { importGate.await() }
        coEvery { mockRepository.addRecipeFromSharedText(any(), any(), any()) } returns WorkResult.Success(Unit)
        val date = viewModel.state.value.selectedDate
        val importJob = launch { viewModel.importDatabase(uri) }
        runCurrent()

        viewModel.saveSharedRecipe("https://e.com/recipe", "Shared recipe", date)
        advanceUntilIdle()

        coVerify(exactly = 0) { mockRepository.addRecipeFromSharedText(any(), any(), any()) }
        importGate.complete(false)
        importJob.join()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            mockRepository.addRecipeFromSharedText("https://e.com/recipe", "Shared recipe", date)
        }
    }

    @Test
    fun importDatabase_invokesCallbackOnSuccess() = runTest {
        val uri = mockk<android.net.Uri>()
        coEvery { mockDatabaseExporter.importFromUri(uri) } returns true
        var callbackInvoked = false
        viewModel.setOnImportSuccess { callbackInvoked = true }

        val result = viewModel.importDatabase(uri)

        assertTrue(result)
        assertTrue(callbackInvoked)
        assertFalse(viewModel.state.value.isLoading)
        assertNull(viewModel.state.value.errorMessage)
    }

    @Test
    fun importDatabase_restartsObserversWhenImportFails() = runTest {
        val uri = mockk<android.net.Uri>()
        val selectedDate = viewModel.state.value.selectedDate
        coEvery { mockDatabaseExporter.importFromUri(uri) } returns false

        val result = viewModel.importDatabase(uri)

        assertFalse(result)
        assertEquals("Failed to import database", viewModel.state.value.errorMessage)
        assertFalse(viewModel.state.value.isLoading)
        verify(exactly = 2) { mockGetRecipesUseCase(selectedDate) }
        verify(exactly = 2) { mockGetLibraryUseCase(any()) }
    }

    @Test
    fun importDatabase_restartsObserversWithoutCallback() = runTest {
        val uri = mockk<android.net.Uri>()
        val selectedDate = viewModel.state.value.selectedDate
        coEvery { mockDatabaseExporter.importFromUri(uri) } returns true

        val result = viewModel.importDatabase(uri)

        assertTrue(result)
        verify(exactly = 2) { mockGetRecipesUseCase(selectedDate) }
        verify(exactly = 2) { mockGetLibraryUseCase(any()) }
    }
}
