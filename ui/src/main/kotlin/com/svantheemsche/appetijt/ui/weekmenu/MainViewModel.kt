/*
 * Appetijt: A local-first meal planning Android application.
 * Copyright (C) 2026 Stefan Van Theemsche
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.svantheemsche.appetijt.ui.weekmenu

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.ingestion.GroceryIngestionService
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * ViewModel responsible for managing the UI state of the meal planner screen.
 * It handles loading the week, tracking the selected day, and executing recipe saving actions.
 */
class MainViewModel(
    private var mealPlanRepository: MealPlanRepository,
    private var getRecipesForDateUseCase: GetRecipesForDateUseCase,
    private var addSharedRecipeUseCase: AddSharedRecipeUseCase,
    private var getLibraryRecipesUseCase: com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase,
    private var addLibraryRecipeToDateUseCase: com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase,
    private var databaseExporter: DatabaseExporter,
    private var grocerySyncRepository: GrocerySyncRepository? = null,
    private var groceryIngestionService: GroceryIngestionService? = null,
    private var authManager: GroceryAuthManager? = null,
    private var recipeGroceryMatcherRepository: RecipeGroceryMatcherRepository? = null,
    private val pendingShareStore: PendingShareStore = PendingShareStore.None
) : ViewModel() {

    // Callback to be invoked after successful database import
    // This survives activity recreation because it's stored in the ViewModel
    private var onImportSuccess: (() -> Unit)? = null
    private var onImportFailure: (() -> Unit)? = null

    fun setOnImportSuccess(callback: () -> Unit) {
        this.onImportSuccess = callback
    }

    fun setOnImportFailure(callback: () -> Unit) {
        this.onImportFailure = callback
    }

    private val _state = MutableStateFlow(AppetijtState())
    val state: StateFlow<AppetijtState> = _state

    private var displayedWeekStart: LocalDate = LocalDate.now()
    private var selectedDayJob: Job? = null
    private var libraryJob: Job? = null
    private var groceryJob: Job? = null
    private var matchIngredientsJob: Job? = null
    private var pendingSharedReplayJob: Job? = null
    private var replayPendingAfterImport = false
    private var inFlightSharedReplay: PendingSharedRecipe? = null
    private var interruptedReplayDuringImport: PendingSharedRecipe? = null
    private var queuedReplayFailureMessage: String? = null
    private val pendingQueueMutex = Mutex()
    private var ingredientMatchGeneration: Long = 0L
    private var isDisconnectingCatalog: Boolean = false
    private var isDatabaseImporting: Boolean = false
    private var catalogRefreshGeneration: Long = 0L
    private val pendingSharedRecipes = ArrayDeque<PendingSharedRecipe>()


    init {
        val weekDates = (0 until 7).map { displayedWeekStart.plusDays(it.toLong()) }
        _state.update { it.copy(weekDates = weekDates) }
        selectDay(displayedWeekStart)
        loadLibrary()
        viewModelScope.launch {
            val hasLoadedPending = pendingQueueMutex.withLock {
                val loaded = pendingShareStore.load()
                    .filter { it.isWithinPendingShareBounds() }
                    .take(MAX_PENDING_SHARED_RECIPES)
                pendingSharedRecipes.addAll(loaded)
                pendingSharedRecipes.isNotEmpty()
            }
            if (hasLoadedPending) {
                flushPendingSharedRecipes()
            }
            refreshCatalogConnectionNow()
        }
    }

    private fun isDatabaseBusy(): Boolean = isDatabaseImporting || replayPendingAfterImport

    fun shiftWeeks(weeks: Long) {
        if (isDatabaseBusy()) return
        displayedWeekStart = displayedWeekStart.plusWeeks(weeks)
        val newWeekDates = (0 until 7).map { displayedWeekStart.plusDays(it.toLong()) }
        
        _state.update { it.copy(weekDates = newWeekDates) }
        
        val selectedDate = _state.value.selectedDate
        selectDay(selectedDate)
    }

    fun selectDay(date: LocalDate) {
        if (isDatabaseBusy()) return
        selectedDayJob?.cancel()
        _state.update { currentState ->
            currentState.copy(
                selectedDate = date,
                recipesForSelectedDay = emptyList(),
                errorMessage = null
            )
        }

        selectedDayJob = viewModelScope.launch {
            try {
                getRecipesForDateUseCase(date).collect { recipes ->
                    _state.update { it.copy(recipesForSelectedDay = recipes, isLoading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A database import can close the Room instance while this collector runs.
                Timber.e(e, "Failed to load recipes for $date")
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    fun saveSharedRecipe(sharedText: String, title: String?, date: LocalDate) {
        if (isDatabaseImporting || replayPendingAfterImport) {
            val pending = PendingSharedRecipe(sharedText, title, date)
            if (!pending.isWithinPendingShareBounds()) {
                _state.update { it.withSnackbar("Shared recipe is too large to defer") }
                return
            }
            viewModelScope.launch {
                val outcome = pendingQueueMutex.withLock {
                    if (reservedPendingShareCount() >= MAX_PENDING_SHARED_RECIPES) {
                        PendingEnqueueOutcome.FULL
                    } else {
                        pendingSharedRecipes.addLast(pending)
                        if (persistQueueLocked()) {
                            PendingEnqueueOutcome.SAVED
                        } else {
                            removePendingRequestLocked(pending)
                            PendingEnqueueOutcome.STORAGE_FAILURE
                        }
                    }
                }
                when (outcome) {
                    PendingEnqueueOutcome.SAVED -> {
                        _state.update { it.withSnackbar("Recipe will be saved after database import") }
                        if (!isDatabaseBusy()) {
                            flushPendingSharedRecipes()
                        }
                    }
                    PendingEnqueueOutcome.FULL ->
                        _state.update { it.withSnackbar("Too many recipes are waiting to be saved") }
                    PendingEnqueueOutcome.STORAGE_FAILURE ->
                        _state.update { it.withSnackbar("Could not save recipe for later") }
                }
            }
            return
        }
        _state.update { it.copy(isLoading = true, errorMessage = null) }

        viewModelScope.launch {
            val result = mealPlanRepository.addRecipeFromSharedText(sharedText, title, date)

            if (result is WorkResult.Success) {
                selectDay(date)
            } else if (result is WorkResult.Failure) {
                Timber.e(result.cause, "Failed to save recipe: ${result.message}")
                _state.update { it.copy(isLoading = false, errorMessage = result.message) }
            }
        }
    }

    fun saveSharedRecipe(sharedText: String, date: LocalDate) {
        saveSharedRecipe(sharedText, null, date)
    }

    fun deleteRecipe(recipeId: Long, date: LocalDate) {
        if (rejectDuringDatabaseImport()) return
        viewModelScope.launch {
            val result = mealPlanRepository.deleteMealEntry(date, recipeId)
            if (result is WorkResult.Success) {
                selectDay(date)
            }
        }
    }

    fun moveRecipe(recipeId: Long, fromDate: LocalDate, toDate: LocalDate) {
        if (rejectDuringDatabaseImport()) return
        viewModelScope.launch {
            val result = mealPlanRepository.updateRecipeDate(recipeId, fromDate, toDate)
            when (result) {
                is WorkResult.Success -> selectDay(toDate)
                is WorkResult.Failure -> {
                    _state.update { it.copy(errorMessage = result.message ?: "Failed to move recipe") }
                }
            }
        }
    }
    fun searchLibrary(query: String) {
        if (isDatabaseBusy()) return
        _state.update { it.copy(librarySearchQuery = query) }
        loadLibrary()
    }

    private fun loadLibrary() {
        val query = _state.value.librarySearchQuery
        libraryJob?.cancel()
        libraryJob = viewModelScope.launch {
            try {
                getLibraryRecipesUseCase(query).collect { recipes ->
                    _state.update { it.copy(libraryRecipes = recipes) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A database import can close the Room instance while this collector runs.
                Timber.e(e, "Failed to load library recipes")
            }
        }
    }

    fun addLibraryRecipeToDate(recipe: Recipe, date: LocalDate) {
        if (rejectDuringDatabaseImport()) return
        viewModelScope.launch {
            val result = addLibraryRecipeToDateUseCase(recipe, date)
            if (result is WorkResult.Success) {
                if (date == _state.value.selectedDate) {
                    selectDay(date)
                }
            } else if (result is WorkResult.Failure) {
                _state.update { it.copy(errorMessage = result.message) }
            }
        }
    }

    /**
     * Runs the recipe ingredient lines through the bounded matcher and exposes the
     * per-line results for the ingredient match dialog.
     */
    fun matchIngredientsForRecipe(recipe: Recipe) {
        if (rejectDuringDatabaseImport()) return
        matchIngredientsJob?.cancel()
        matchIngredientsJob = null
        val generation = ++ingredientMatchGeneration
        val repository = recipeGroceryMatcherRepository
        val initialLines = IngredientLimits.sanitizeIngredientLines(recipe.ingredients)
        val needsStoredIngredients = initialLines.isEmpty() &&
            recipe.hasIngredients &&
            recipe.id > 0
        val error = when {
            repository == null -> "Grocery matching is not available"
            !needsStoredIngredients && initialLines.isEmpty() -> "No ingredients found for this recipe"
            else -> null
        }
        _state.update {
            it.copy(
                matchingIngredientRecipeId = recipe.id,
                ingredientMatches = emptyList(),
                isMatchingIngredients = repository != null && error == null,
                ingredientMatchError = error
            )
        }
        if (repository == null || error != null) return

        matchIngredientsJob = viewModelScope.launch {
            try {
                val resolvedIngredients = if (needsStoredIngredients) {
                    // Reload the complete stored row; metadata rows omit ingredients.
                    mealPlanRepository.getRecipeById(recipe.id)
                        ?.takeIf { stored ->
                            stored.url == recipe.url && stored.title == recipe.title
                        }
                        ?.ingredients
                        .orEmpty()
                } else {
                    recipe.ingredients
                }
                val lines = IngredientLimits.sanitizeIngredientLines(resolvedIngredients)
                if (lines.isEmpty()) {
                    _state.update { current ->
                        if (generation != ingredientMatchGeneration) {
                            current
                        } else {
                            current.copy(
                                isMatchingIngredients = false,
                                ingredientMatchError = "No ingredients found for this recipe"
                            )
                        }
                    }
                    return@launch
                }
                val matches = repository.matchIngredients(lines)
                _state.update { current ->
                    if (generation != ingredientMatchGeneration) {
                        current
                    } else {
                        current.copy(
                            ingredientMatches = matches,
                            isMatchingIngredients = false,
                            ingredientMatchError = null
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to match ingredients for recipe ${recipe.id}")
                _state.update { current ->
                    if (generation != ingredientMatchGeneration) {
                        current
                    } else {
                        current.copy(
                            isMatchingIngredients = false,
                            ingredientMatchError = "Failed to match ingredients"
                        )
                    }
                }
            }
        }
    }

    fun dismissIngredientMatches() {
        matchIngredientsJob?.cancel()
        matchIngredientsJob = null
        ingredientMatchGeneration++
        _state.update {
            it.copy(
                matchingIngredientRecipeId = null,
                ingredientMatches = emptyList(),
                isMatchingIngredients = false,
                ingredientMatchError = null
            )
        }
    }

    private fun rejectDuringDatabaseImport(): Boolean {
        if (!isDatabaseBusy()) return false
        _state.update { it.withSnackbar("Database import in progress") }
        return true
    }

    private fun PendingSharedRecipe.isWithinPendingShareBounds(): Boolean =
        sharedText.length <= MAX_PENDING_SHARE_TEXT_LENGTH &&
            (title?.length ?: 0) <= MAX_PENDING_SHARE_TITLE_LENGTH

    private fun reservedPendingShareCount(): Int {
        val interrupted = interruptedReplayDuringImport
        val reserved = if (
            interrupted != null && pendingSharedRecipes.none { it === interrupted }
        ) {
            1
        } else {
            0
        }
        return pendingSharedRecipes.size + reserved
    }

    private suspend fun persistQueueLocked(): Boolean =
        pendingShareStore.save(pendingSharedRecipes.toList())

    private fun removePendingRequestLocked(request: PendingSharedRecipe): Boolean {
        val iterator = pendingSharedRecipes.iterator()
        while (iterator.hasNext()) {
            if (iterator.next() === request) {
                iterator.remove()
                return true
            }
        }
        return false
    }

    private enum class PendingEnqueueOutcome {
        SAVED,
        FULL,
        STORAGE_FAILURE
    }

    private fun flushPendingSharedRecipes() {
        if (isDatabaseImporting || pendingSharedRecipes.isEmpty()) return
        if (pendingSharedReplayJob?.isActive == true) return
        pendingSharedReplayJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            var lastSuccessDate: LocalDate? = null
            try {
                while (!isDatabaseImporting) {
                    currentCoroutineContext().ensureActive()
                    val request = pendingQueueMutex.withLock { pendingSharedRecipes.firstOrNull() }
                        ?: break
                    val result: WorkResult<Unit>
                    inFlightSharedReplay = request
                    try {
                        result = mealPlanRepository.addRecipeFromSharedTextOnce(
                            request.id,
                            request.sharedText,
                            request.title,
                            request.date
                        )
                        // Keep a failed request queued when an import interrupted replay,
                        // so the import outcome cannot discard it before it is reported.
                        if (!isDatabaseImporting || result is WorkResult.Success) {
                            val persisted = pendingQueueMutex.withLock {
                                if (removePendingRequestLocked(request)) {
                                    persistQueueLocked()
                                } else {
                                    true
                                }
                            }
                            if (!persisted) {
                                _state.update { it.withSnackbar("Could not update queued recipes") }
                            }
                        }
                    } finally {
                        inFlightSharedReplay = null
                    }
                    when (result) {
                        is WorkResult.Success -> lastSuccessDate = request.date
                        is WorkResult.Failure -> {
                            Timber.e(result.cause, "Failed to save queued recipe: ${result.message}")
                            if (queuedReplayFailureMessage == null) {
                                queuedReplayFailureMessage = result.message
                            }
                        }
                    }
                }
                if (isDatabaseImporting) return@launch
                val successDate = lastSuccessDate
                if (successDate != null) {
                    selectDay(successDate)
                }
            } finally {
                val failure = queuedReplayFailureMessage
                if (failure != null) {
                    if (isDatabaseImporting) {
                        _state.update { it.copy(errorMessage = failure) }
                    } else {
                        queuedReplayFailureMessage = null
                        _state.update { it.copy(isLoading = false, errorMessage = failure) }
                    }
                } else if (!isDatabaseImporting && lastSuccessDate == null) {
                    _state.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun exportDatabase(uri: android.net.Uri) {
        _state.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                val success = databaseExporter.exportToUri(uri)
                if (!success) {
                    _state.update { it.copy(errorMessage = "Failed to export database") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Export database failed")
                _state.update { it.copy(errorMessage = "Failed to export database: ${e.message}") }
            } finally {
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    suspend fun importDatabase(uri: android.net.Uri): Boolean {
        if (isDatabaseImporting) return false
        isDatabaseImporting = true
        Timber.d("MainViewModel.importDatabase called with uri: $uri")
        _state.update { it.copy(isLoading = true, errorMessage = null) }
        return viewModelScope.async {
            try {
                // The exporter closes the current Room instance. Stop all DAO collectors and
                // any grocery sync first so nothing writes through a closed database.
                stopDatabaseObservers()
                val interrupted = interruptedReplayDuringImport
                if (interrupted != null) {
                    val persisted = pendingQueueMutex.withLock {
                        if (pendingSharedRecipes.none { it.id == interrupted.id }) {
                            pendingSharedRecipes.addFirst(interrupted)
                            persistQueueLocked()
                        } else {
                            true
                        }
                    }
                    interruptedReplayDuringImport = null
                    if (!persisted) {
                        isDatabaseImporting = false
                        replayPendingAfterImport = false
                        restartDatabaseObservers()
                        _state.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = "Could not preserve pending recipe before import"
                            )
                        }
                        flushPendingSharedRecipes()
                        return@async false
                    }
                }
                val success = databaseExporter.importFromUri(uri)
                Timber.d("Import database result: $success")
                if (!success) {
                    isDatabaseImporting = false
                    replayPendingAfterImport = false
                    interruptedReplayDuringImport = null
                    val failureCallback = onImportFailure
                    val previousReplayFailure = queuedReplayFailureMessage
                    queuedReplayFailureMessage = null
                    val message = if (previousReplayFailure != null) {
                        "Failed to import database; $previousReplayFailure"
                    } else {
                        "Failed to import database"
                    }
                    if (failureCallback != null) {
                        replayPendingAfterImport = true
                        failureCallback()
                        _state.update { it.copy(isLoading = false, errorMessage = message) }
                    } else {
                        restartDatabaseObservers()
                        _state.update { it.copy(isLoading = false, errorMessage = message) }
                        flushPendingSharedRecipes()
                    }
                    return@async false
                }

                _state.update { it.copy(isLoading = false) }
                // Release the import guard before invoking the success callback. Queued
                // shares are replayed only by updateDependencies() after the callback has
                // installed the restored repositories, even if replacement is deferred.
                isDatabaseImporting = false
                val callback = onImportSuccess
                if (callback != null) {
                    // Queue any shares arriving while replacement is pending; updateDependencies
                    // clears this flag and replays them only after dependencies are swapped.
                    replayPendingAfterImport = true
                    callback()
                } else {
                    replayPendingAfterImport = false
                    restartDatabaseObservers()
                    flushPendingSharedRecipes()
                }
                queuedReplayFailureMessage?.let { failure ->
                    queuedReplayFailureMessage = null
                    _state.update { it.copy(errorMessage = failure) }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Import database failed")
                isDatabaseImporting = false
                replayPendingAfterImport = false
                interruptedReplayDuringImport = null
                val failureCallback = onImportFailure
                if (failureCallback != null) {
                    replayPendingAfterImport = true
                    failureCallback()
                    _state.update { it.copy(isLoading = false, errorMessage = "Failed to import database: ${e.message}") }
                } else {
                    restartDatabaseObservers()
                    _state.update { it.copy(isLoading = false, errorMessage = "Failed to import database: ${e.message}") }
                    flushPendingSharedRecipes()
                }
                false
            } finally {
                isDatabaseImporting = false
            }
        }.await()
    }

    fun importGroceryData(uri: Uri) {
        if (isDatabaseBusy()) {
            _state.update { it.withSnackbar("Database import in progress") }
            return
        }
        val repository = grocerySyncRepository
        if (repository == null) {
            _state.update { it.withSnackbar("Grocery storage is not available") }
            return
        }
        if (_state.value.isGrocerySyncing) return
        if (isDisconnectingCatalog) {
            _state.update { it.withSnackbar("Wait for grocery disconnect to finish") }
            return
        }
        _state.update { it.copy(isGrocerySyncing = true, lastSyncError = null) }
        groceryJob = viewModelScope.launch {
            try {
                repository.importFromDocument(uri.toString()).fold(
                    onSuccess = { syncResult ->
                        _state.update {
                            it.copy(
                                isGrocerySyncing = false,
                                lastSyncResult = syncResult,
                                lastSyncError = null
                            ).withSnackbar(formatSyncMessage("Grocery data imported", syncResult))
                        }
                    },
                    onFailure = { error ->
                        val message = "Grocery import failed: ${error.message ?: "unknown error"}"
                        _state.update {
                            it.copy(isGrocerySyncing = false, lastSyncError = message)
                                .withSnackbar(message)
                        }
                    }
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isGrocerySyncing = false) }
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Grocery import failed")
                val message = "Grocery import failed: ${e.message ?: "unknown error"}"
                _state.update {
                    it.copy(isGrocerySyncing = false, lastSyncError = message)
                        .withSnackbar(message)
                }
            } finally {
                _state.update { if (it.isGrocerySyncing) it.copy(isGrocerySyncing = false) else it }
            }
        }
    }

    fun syncCatalog() {
        if (isDatabaseBusy()) {
            _state.update { it.withSnackbar("Database import in progress") }
            return
        }
        val service = groceryIngestionService
        if (service == null) {
            _state.update { it.withSnackbar("Grocery sync is not available") }
            return
        }
        if (!_state.value.isCatalogConnected) {
            _state.update { it.withSnackbar("Connect your grocery account in Settings first") }
            return
        }
        if (_state.value.isGrocerySyncing) return
        if (isDisconnectingCatalog) {
            _state.update { it.withSnackbar("Wait for grocery disconnect to finish") }
            return
        }
        _state.update { it.copy(isGrocerySyncing = true, lastSyncError = null) }
        groceryJob = viewModelScope.launch {
            try {
                service.ingestAll().fold(
                    onSuccess = { syncResult ->
                        refreshCatalogConnectionNow()
                        _state.update {
                            it.copy(
                                isGrocerySyncing = false,
                                lastSyncResult = syncResult,
                                lastSyncError = null
                            ).withSnackbar(formatSyncMessage("Grocery sync complete", syncResult))
                        }
                    },
                    onFailure = { error ->
                        val message = if (error is SyncError.AuthError) {
                            authManager?.clearCookies()
                            refreshCatalogConnectionNow()
                            "Grocery session expired. Please reconnect in Settings."
                        } else {
                            // The service may have cleared an expired/rotated session
                            // before returning a non-auth error.
                            refreshCatalogConnectionNow()
                            "Grocery sync failed: ${error.message ?: "unknown error"}"
                        }
                        _state.update {
                            it.copy(isGrocerySyncing = false, lastSyncError = message)
                                .withSnackbar(message)
                        }
                    }
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isGrocerySyncing = false) }
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Grocery sync failed")
                refreshCatalogConnectionNow()
                val message = "Grocery sync failed: ${e.message ?: "unknown error"}"
                _state.update {
                    it.copy(isGrocerySyncing = false, lastSyncError = message)
                        .withSnackbar(message)
                }
            } finally {
                _state.update { if (it.isGrocerySyncing) it.copy(isGrocerySyncing = false) else it }
            }
        }
    }

    fun disconnectCatalog() {
        if (_state.value.isGrocerySyncing) {
            _state.update { it.withSnackbar("Wait for grocery sync to finish before disconnecting") }
            return
        }
        if (isDisconnectingCatalog) return
        isDisconnectingCatalog = true
        viewModelScope.launch {
            try {
                val cleared = try {
                    authManager?.clearCookies() ?: true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to disconnect grocery account")
                    false
                }
                if (!cleared) {
                    _state.update { it.withSnackbar("Failed to disconnect grocery account") }
                    return@launch
                }
                refreshCatalogConnectionNow()
                _state.update {
                    it.withSnackbar("Grocery account disconnected")
                }
            } finally {
                isDisconnectingCatalog = false
            }
        }
    }

    private suspend fun refreshCatalogConnectionNow(): Boolean {
        val generation = ++catalogRefreshGeneration
        val connected = try {
            authManager?.hasSession() == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to read catalog connection state")
            false
        }
        if (generation != catalogRefreshGeneration) {
            return false
        }
        _state.update { it.copy(isCatalogConnected = connected) }
        return true
    }

    fun refreshCatalogConnection() {
        viewModelScope.launch { refreshCatalogConnectionNow() }
    }

    fun notifyCatalogConnected() {
        viewModelScope.launch {
            if (!refreshCatalogConnectionNow()) return@launch
            _state.update {
                it.withSnackbar(
                    if (it.isCatalogConnected) {
                        "Grocery account connected"
                    } else {
                        "Grocery login did not return a session. Please try again."
                    }
                )
            }
        }
    }

    fun clearSnackbarMessage(expected: String? = null, expectedSnackbarId: Long? = null) {
        _state.update { state ->
            val messageMatches = expected == null || state.snackbarMessage == expected
            val idMatches = expectedSnackbarId == null || state.snackbarId == expectedSnackbarId
            if (messageMatches && idMatches) {
                state.copy(snackbarMessage = null)
            } else {
                state
            }
        }
    }

    private fun AppetijtState.withSnackbar(message: String?): AppetijtState =
        copy(
            snackbarMessage = message,
            snackbarId = if (message == null) snackbarId else snackbarId + 1
        )

    private fun formatSyncMessage(prefix: String, syncResult: com.svantheemsche.appetijt.domain.model.SyncResult): String {
        val base = "$prefix: ${syncResult.inserted} new, ${syncResult.updated} updated, " +
            "${syncResult.unchanged} unchanged, ${syncResult.conflicts} conflicts"
        return if (syncResult.skipped > 0) "$base, ${syncResult.skipped} skipped" else base
    }

    private suspend fun stopDatabaseObservers() {
        interruptedReplayDuringImport = inFlightSharedReplay
        pendingSharedReplayJob?.cancelAndJoin()
        pendingSharedReplayJob = null
        selectedDayJob?.cancelAndJoin()
        selectedDayJob = null
        libraryJob?.cancelAndJoin()
        libraryJob = null
        groceryJob?.cancelAndJoin()
        groceryJob = null
        matchIngredientsJob?.cancelAndJoin()
        dismissIngredientMatches()
        // A cancelled grocery job may have cleared the stored session before it stopped
        // updating state. Refresh from this still-active coroutine so the UI reflects it
        // even when the database import later fails validation.
        refreshCatalogConnectionNow()
        _state.update { if (it.isGrocerySyncing) it.copy(isGrocerySyncing = false) else it }
    }

    private fun restartDatabaseObservers() {
        selectDay(_state.value.selectedDate)
        loadLibrary()
    }

    fun updateDependencies(
        repository: MealPlanRepository,
        databaseExporter: DatabaseExporter,
        grocerySyncRepository: GrocerySyncRepository?,
        groceryIngestionService: GroceryIngestionService?,
        authManager: GroceryAuthManager?,
        recipeGroceryMatcherRepository: RecipeGroceryMatcherRepository? = null
    ) {
        // This method is called after database import to update the repository and exporter.
        // Grocery dependencies are required arguments (nullable for tests that intentionally
        // model unavailable storage) so callers cannot accidentally retain stale DAOs bound
        // to the old, closed Room database.
        this.mealPlanRepository = repository
        this.databaseExporter = databaseExporter
        this.grocerySyncRepository = grocerySyncRepository
        this.groceryIngestionService = groceryIngestionService
        this.authManager = authManager
        this.recipeGroceryMatcherRepository = recipeGroceryMatcherRepository
        dismissIngredientMatches()
        refreshCatalogConnection()
        // Recreate use cases that depend on the repository
        this.getRecipesForDateUseCase = GetRecipesForDateUseCase(repository)
        this.getLibraryRecipesUseCase = com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase(repository)
        this.addSharedRecipeUseCase = AddSharedRecipeUseCase(repository)
        this.addLibraryRecipeToDateUseCase = com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase(repository)
        // Allow observer restarts after replacement, then replay queued shares.
        val shouldReplayQueuedShares = replayPendingAfterImport
        replayPendingAfterImport = false
        // Drop stale listings before the new repository's collectors emit.
        _state.update { it.copy(libraryRecipes = emptyList()) }
        // Restart the selected day collector to use the new repository
        val selectedDate = _state.value.selectedDate
        selectDay(selectedDate)
        // Restart the library collector with the new repository
        loadLibrary()
        if (shouldReplayQueuedShares) {
            flushPendingSharedRecipes()
        }
        Timber.d("Updated ViewModel dependencies after database import")
    }

    /**
     * Returns a flow of dates in the current week that have planned recipes.
     */
    fun getPlannedDatesFlow(): Flow<Set<LocalDate>> {
        return flow {
            while (true) {
                val currentDates = _state.value.weekDates
                if (currentDates.isEmpty()) {
                    emit(emptySet())
                    delay(1000)
                    continue
                }

                val planned = try {
                    currentDates.filter { date ->
                        mealPlanRepository.hasRecipesForDate(date).first()
                    }.toSet()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A database import can close the Room instance while this poll is
                    // in flight. Keep polling; the repository is swapped after import.
                    Timber.w(e, "Failed to load planned dates, retrying")
                    delay(1000)
                    continue
                }

                emit(planned)
                delay(2000)
            }
        }
    }

    private companion object {
        const val MAX_PENDING_SHARED_RECIPES = 16
        const val MAX_PENDING_SHARE_TEXT_LENGTH = 4096
        const val MAX_PENDING_SHARE_TITLE_LENGTH = 256
    }
}
