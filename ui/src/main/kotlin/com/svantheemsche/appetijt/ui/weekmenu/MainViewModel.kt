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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * ViewModel responsible for managing the UI state of the meal planner screen.
 * It handles loading the week, tracking the selected day, and executing recipe saving actions.
 */
class MainViewModel(
    private var mealPlanRepository: MealPlanRepository,
    private var grocerySyncRepository: GrocerySyncRepository,
    private val databaseExporter: DatabaseExporter
) : ViewModel() {

    private val _state = MutableStateFlow(AppetijtState())
    val state: StateFlow<AppetijtState> = _state

    private var displayedWeekStart: LocalDate = LocalDate.now()
    private var weekStateJob: kotlinx.coroutines.Job? = null
    private var libraryJob: kotlinx.coroutines.Job? = null

    init {
        loadWeekState()
        loadLibrary()
    }

    /**
     * Updates the repositories after a database reset.
     * Called from MainActivity when database reset is detected.
     * Cancels any ongoing collection jobs and restarts them with new repositories.
     */
    fun updateRepositories(
        newMealPlanRepository: MealPlanRepository,
        newGrocerySyncRepository: GrocerySyncRepository
    ) {
        this.mealPlanRepository = newMealPlanRepository
        this.grocerySyncRepository = newGrocerySyncRepository
        
        // Cancel any ongoing collection jobs
        weekStateJob?.cancel()
        libraryJob?.cancel()
        
        // Reload data with new repositories
        loadWeekState()
        loadLibrary()
    }

    // Use cases created lazily to always use current repository
    private val getRecipesForDateUseCase: GetRecipesForDateUseCase
        get() = GetRecipesForDateUseCase(mealPlanRepository)

    private val addSharedRecipeUseCase: AddSharedRecipeUseCase
        get() = AddSharedRecipeUseCase(mealPlanRepository)

    private val getLibraryRecipesUseCase: com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
        get() = com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase(mealPlanRepository)

    private val addLibraryRecipeToDateUseCase: com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
        get() = com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase(mealPlanRepository)

    init {
        loadWeekState()
        loadLibrary()
    }

    private fun loadWeekState() {
        val today = LocalDate.now()
        displayedWeekStart = today
        val weekDates = (0 until 7).map { today.plusDays(it.toLong()) }

        _state.update { currentState ->
            currentState.copy(
                weekDates = weekDates,
                selectedDate = today,
                isLoading = true,
                errorMessage = null
            )
        }

        weekStateJob?.cancel()
        weekStateJob = viewModelScope.launch {
            getRecipesForDateUseCase(today).collect { recipes ->
                _state.update { it.copy(recipesForSelectedDay = recipes, isLoading = false) }
            }
        }
    }

    fun shiftWeeks(weeks: Long) {
        displayedWeekStart = displayedWeekStart.plusWeeks(weeks)
        val newWeekDates = (0 until 7).map { displayedWeekStart.plusDays(it.toLong()) }

        _state.update { it.copy(weekDates = newWeekDates) }

        val selectedDate = _state.value.selectedDate
        selectDay(selectedDate)
    }

    fun selectDay(date: LocalDate) {
        _state.update { currentState ->
            currentState.copy(
                selectedDate = date,
                recipesForSelectedDay = emptyList(),
                errorMessage = null
            )
        }

        weekStateJob?.cancel()
        weekStateJob = viewModelScope.launch {
            getRecipesForDateUseCase(date).collect { recipes ->
                _state.update { it.copy(recipesForSelectedDay = recipes, isLoading = false) }
            }
        }
    }

    fun saveSharedRecipe(sharedText: String, title: String?, date: LocalDate) {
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
        viewModelScope.launch {
            val result = mealPlanRepository.deleteMealEntry(date, recipeId)
            if (result is WorkResult.Success) {
                selectDay(date)
            }
        }
    }

    fun moveRecipe(recipeId: Long, fromDate: LocalDate, toDate: LocalDate) {
        viewModelScope.launch {
            val result = mealPlanRepository.updateRecipeDate(recipeId, fromDate, toDate)
            if (result is WorkResult.Success) {
                selectDay(fromDate) // Refresh current view
            }
        }
    }

    fun searchLibrary(query: String) {
        _state.update { it.copy(librarySearchQuery = query) }
        loadLibrary()
    }

    private fun loadLibrary() {
        val query = _state.value.librarySearchQuery
        libraryJob?.cancel()
        libraryJob = viewModelScope.launch {
            getLibraryRecipesUseCase(query).collect { recipes ->
                _state.update { it.copy(libraryRecipes = recipes) }
            }
        }
    }

    fun addLibraryRecipeToDate(recipe: Recipe, date: LocalDate) {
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

    fun exportDatabase(uri: android.net.Uri) {
        _state.update { it.copy(isLoading = true, errorMessage = null, exportMessage = null) }
        viewModelScope.launch {
            val success = databaseExporter.exportToUri(uri)
            _state.update { it.copy(isLoading = false) }
            if (success) {
                _state.update { it.copy(exportMessage = "Database exported successfully") }
            } else {
                _state.update { it.copy(errorMessage = "Failed to export database", exportMessage = null) }
            }
        }
    }

    fun importDatabase(uri: android.net.Uri) {
        _state.update { it.copy(isLoading = true, errorMessage = null, exportMessage = null) }
        viewModelScope.launch {
            val success = databaseExporter.importFromUri(uri)
            _state.update { it.copy(isLoading = false) }
            if (success) {
                _state.update { it.copy(exportMessage = "Database imported successfully") }
                loadWeekState()
            } else {
                _state.update { it.copy(errorMessage = "Failed to import database", exportMessage = null) }
            }
        }
    }

    fun importGroceryData(uri: android.net.Uri) {
        _state.update { it.copy(isLoading = true, errorMessage = null, exportMessage = null) }
        viewModelScope.launch {
            val result = grocerySyncRepository.importFromUri(uri)
            _state.update { it.copy(isLoading = false) }
            result.onSuccess { syncResult ->
                _state.update { it.copy(
                    exportMessage = "Grocery data synced: ${syncResult.inserted + syncResult.updated} items (${syncResult.inserted} new, ${syncResult.updated} updated)",
                    lastSyncResult = syncResult
                ) }
            }.onFailure { exception ->
                val errorMsg = when (exception) {
                    is com.svantheemsche.appetijt.domain.model.SyncError -> exception.message
                    else -> "Failed to import grocery data: ${exception.message}"
                }
                _state.update { it.copy(errorMessage = errorMsg) }
            }
        }
    }

    fun toggleSettings() {
        _state.update { it.copy(showSettings = !it.showSettings) }
    }

    fun dismissSettings() {
        _state.update { it.copy(showSettings = false) }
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

                val planned = currentDates.filter { date ->
                    mealPlanRepository.hasRecipesForDate(date).first()
                }.toSet()

                emit(planned)
                delay(2000)
            }
        }
    }
}