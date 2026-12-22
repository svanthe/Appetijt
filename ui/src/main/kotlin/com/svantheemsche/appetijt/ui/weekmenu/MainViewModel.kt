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
import com.svantheemsche.appetijt.domain.model.WorkResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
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
    private var databaseExporter: DatabaseExporter
) : ViewModel() {

    // Callback to be invoked after successful database import
    // This survives activity recreation because it's stored in the ViewModel
    private var onImportSuccess: (() -> Unit)? = null

    fun setOnImportSuccess(callback: () -> Unit) {
        this.onImportSuccess = callback
    }

    private val _state = MutableStateFlow(AppetijtState())
    val state: StateFlow<AppetijtState> = _state

    private var displayedWeekStart: LocalDate = LocalDate.now()
    private var selectedDayJob: Job? = null
    private var libraryJob: Job? = null

    init {
        val weekDates = (0 until 7).map { displayedWeekStart.plusDays(it.toLong()) }
        _state.update { it.copy(weekDates = weekDates) }
        selectDay(displayedWeekStart)
        loadLibrary()
    }

    fun shiftWeeks(weeks: Long) {
        displayedWeekStart = displayedWeekStart.plusWeeks(weeks)
        val newWeekDates = (0 until 7).map { displayedWeekStart.plusDays(it.toLong()) }
        
        _state.update { it.copy(weekDates = newWeekDates) }
        
        val selectedDate = _state.value.selectedDate
        selectDay(selectedDate)
    }

    fun selectDay(date: LocalDate) {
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
            when (result) {
                is WorkResult.Success -> selectDay(toDate)
                is WorkResult.Failure -> {
                    _state.update { it.copy(errorMessage = result.message ?: "Failed to move recipe") }
                }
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
        Timber.d("MainViewModel.importDatabase called with uri: $uri")
        _state.update { it.copy(isLoading = true, errorMessage = null) }
        return viewModelScope.async {
            try {
                // The exporter closes the current Room instance. Stop the DAO collectors first
                // so no query can run against the database while it is being replaced.
                stopDatabaseObservers()
                val success = databaseExporter.importFromUri(uri)
                Timber.d("Import database result: $success")
                if (!success) {
                    restartDatabaseObservers()
                    _state.update { it.copy(isLoading = false, errorMessage = "Failed to import database") }
                    return@async false
                }
                
                _state.update { it.copy(isLoading = false) }
                // Invoke the success callback to trigger reinitialization
                val callback = onImportSuccess
                if (callback != null) {
                    callback()
                } else {
                    restartDatabaseObservers()
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Import database failed")
                restartDatabaseObservers()
                _state.update { it.copy(isLoading = false, errorMessage = "Failed to import database: ${e.message}") }
                false
            }
        }.await()
    }

    private suspend fun stopDatabaseObservers() {
        selectedDayJob?.cancelAndJoin()
        selectedDayJob = null
        libraryJob?.cancelAndJoin()
        libraryJob = null
    }

    private fun restartDatabaseObservers() {
        selectDay(_state.value.selectedDate)
        loadLibrary()
    }

    fun updateDependencies(repository: MealPlanRepository, databaseExporter: DatabaseExporter) {
        // This method is called after database import to update the repository and exporter
        this.mealPlanRepository = repository
        this.databaseExporter = databaseExporter
        // Recreate use cases that depend on the repository
        this.getRecipesForDateUseCase = GetRecipesForDateUseCase(repository)
        this.getLibraryRecipesUseCase = com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase(repository)
        this.addSharedRecipeUseCase = AddSharedRecipeUseCase(repository)
        this.addLibraryRecipeToDateUseCase = com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase(repository)
        // Restart the selected day collector to use the new repository
        val selectedDate = _state.value.selectedDate
        selectDay(selectedDate)
        // Restart the library collector with the new repository
        loadLibrary()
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
}
