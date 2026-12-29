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
import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.ingestion.GroceryIngestionService
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.repository.MealPlanRepository
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import com.svantheemsche.appetijt.domain.usecase.AddLibraryRecipeToDateUseCase
import com.svantheemsche.appetijt.domain.usecase.AddSharedRecipeUseCase
import com.svantheemsche.appetijt.domain.usecase.GetLibraryRecipesUseCase
import com.svantheemsche.appetijt.domain.usecase.GetRecipesForDateUseCase
import com.svantheemsche.appetijt.ui.test.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class GroceryViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mockRepository: MealPlanRepository = mockk()
    private val mockGetRecipesUseCase: GetRecipesForDateUseCase = mockk()
    private val mockAddSharedUseCase: AddSharedRecipeUseCase = mockk()
    private val mockGetLibraryUseCase: GetLibraryRecipesUseCase = mockk()
    private val mockAddLibraryUseCase: AddLibraryRecipeToDateUseCase = mockk()
    private val mockDatabaseExporter: DatabaseExporter = mockk()
    private val mockGrocerySyncRepository: GrocerySyncRepository = mockk()
    private val mockIngestionService: GroceryIngestionService = mockk()
    private val mockAuthManager: GroceryAuthManager = mockk()
    private var hasSession = false

    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        every { mockGetRecipesUseCase(any()) } returns flowOf(emptyList())
        every { mockGetLibraryUseCase(any()) } returns flowOf(emptyList())
        coEvery { mockAuthManager.hasSession() } answers { hasSession }
        coEvery { mockAuthManager.clearCookies() } answers {
            hasSession = false
            true
        }

        viewModel = MainViewModel(
            mealPlanRepository = mockRepository,
            getRecipesForDateUseCase = mockGetRecipesUseCase,
            addSharedRecipeUseCase = mockAddSharedUseCase,
            getLibraryRecipesUseCase = mockGetLibraryUseCase,
            addLibraryRecipeToDateUseCase = mockAddLibraryUseCase,
            databaseExporter = mockDatabaseExporter,
            grocerySyncRepository = mockGrocerySyncRepository,
            groceryIngestionService = mockIngestionService,
            authManager = mockAuthManager,
            recipeGroceryMatcherRepository = null
        )
    }

    @Test
    fun `refreshCatalogConnection reflects stored session`() {
        assertFalse(viewModel.state.value.isCatalogConnected)

        hasSession = true
        viewModel.refreshCatalogConnection()

        assertTrue(viewModel.state.value.isCatalogConnected)
    }

    @Test
    fun `notifyCatalogConnected shows success snackbar`() {
        hasSession = true

        viewModel.notifyCatalogConnected()

        assertTrue(viewModel.state.value.isCatalogConnected)
        assertEquals("Grocery account connected", viewModel.state.value.snackbarMessage)
    }

    @Test
    fun `importGroceryData success updates last sync result and snackbar`() = runTest {
        val uri = Uri.parse("content://test/grocery.json")
        val syncResult = SyncResult(inserted = 2, updated = 1, unchanged = 3, conflicts = 4)
        coEvery { mockGrocerySyncRepository.importFromDocument(uri.toString()) } returns Result.success(syncResult)

        viewModel.importGroceryData(uri)
        advanceUntilIdle()

        assertEquals(syncResult, viewModel.state.value.lastSyncResult)
        assertEquals(
            "Grocery data imported: 2 new, 1 updated, 3 unchanged, 4 conflicts",
            viewModel.state.value.snackbarMessage
        )
        assertFalse(viewModel.state.value.isGrocerySyncing)
    }

    @Test
    fun `importGroceryData failure surfaces error in snackbar`() = runTest {
        val uri = Uri.parse("content://test/grocery.json")
        coEvery { mockGrocerySyncRepository.importFromDocument(uri.toString()) } returns
            Result.failure(SyncError.ParseError("bad json"))

        viewModel.importGroceryData(uri)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.snackbarMessage!!.contains("bad json"))
        assertFalse(viewModel.state.value.isGrocerySyncing)
    }

    @Test
    fun `failed database import refreshes catalog connection after cancelled sync`() = runTest {
        val uri = Uri.parse("content://test/database.backup")
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        val started = CompletableDeferred<Unit>()
        coEvery { mockIngestionService.ingestAll(any()) } coAnswers {
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
            Result.failure(SyncError.IoError("cancelled"))
        }
        coEvery { mockDatabaseExporter.importFromUri(uri) } returns false

        viewModel.syncCatalog()
        runCurrent()
        assertTrue(started.isCompleted)
        hasSession = false
        val imported = viewModel.importDatabase(uri)
        advanceUntilIdle()

        assertFalse(imported)
        assertFalse(viewModel.state.value.isCatalogConnected)
        assertEquals("Failed to import database", viewModel.state.value.errorMessage)
    }

    @Test
    fun `syncCatalog refuses to call API when not connected`() = runTest {
        viewModel.syncCatalog()
        advanceUntilIdle()

        coVerify(exactly = 0) { mockIngestionService.ingestAll(any()) }
        assertEquals("Connect your grocery account in Settings first", viewModel.state.value.snackbarMessage)
    }

    @Test
    fun `syncCatalog on 401 clears cookies and prompts reconnect`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        coEvery { mockIngestionService.ingestAll(any()) } returns
            Result.failure(SyncError.AuthError("HTTP 401"))

        viewModel.syncCatalog()
        advanceUntilIdle()

        coVerify { mockAuthManager.clearCookies() }
        assertFalse(viewModel.state.value.isCatalogConnected)
        assertTrue(viewModel.state.value.snackbarMessage!!.contains("session expired"))
        assertFalse(viewModel.state.value.isGrocerySyncing)
    }

    @Test
    fun `syncCatalog success updates last sync result and remains connected`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        val syncResult = SyncResult(inserted = 5, updated = 0, unchanged = 1)
        coEvery { mockIngestionService.ingestAll(any()) } returns Result.success(syncResult)

        viewModel.syncCatalog()
        advanceUntilIdle()

        assertEquals(syncResult, viewModel.state.value.lastSyncResult)
        assertTrue(viewModel.state.value.isCatalogConnected)
        assertEquals(
            "Grocery sync complete: 5 new, 0 updated, 1 unchanged, 0 conflicts",
            viewModel.state.value.snackbarMessage
        )
    }

    @Test
    fun `syncCatalog non-auth failure records error and refreshes disconnected session`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        coEvery { mockIngestionService.ingestAll(any()) } answers {
            hasSession = false
            Result.failure(SyncError.IoError("network down"))
        }

        viewModel.syncCatalog()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.isCatalogConnected)
        assertTrue(viewModel.state.value.lastSyncError!!.contains("network down"))
        assertTrue(viewModel.state.value.snackbarMessage!!.contains("network down"))
    }

    @Test
    fun `syncCatalog clears previous sync error on new attempt`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        coEvery { mockIngestionService.ingestAll(any()) } returns
            Result.failure(SyncError.IoError("temporary failure"))
        viewModel.syncCatalog()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.lastSyncError != null)

        coEvery { mockIngestionService.ingestAll(any()) } returns
            Result.success(SyncResult(inserted = 1, updated = 0, unchanged = 0))
        viewModel.syncCatalog()
        advanceUntilIdle()

        assertNull(viewModel.state.value.lastSyncError)
    }

    @Test
    fun `disconnectCatalog clears session and updates connected state`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isCatalogConnected)

        viewModel.disconnectCatalog()
        advanceUntilIdle()

        coVerify { mockAuthManager.clearCookies() }
        assertFalse(viewModel.state.value.isCatalogConnected)
        assertEquals("Grocery account disconnected", viewModel.state.value.snackbarMessage)
    }

    @Test
    fun `disconnectCatalog failure keeps authentication state and surfaces error`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        coEvery { mockAuthManager.clearCookies() } returns false

        viewModel.disconnectCatalog()
        advanceUntilIdle()

        assertTrue(viewModel.state.value.isCatalogConnected)
        assertEquals("Failed to disconnect grocery account", viewModel.state.value.snackbarMessage)
    }

    @Test
    fun `syncCatalog is rejected while disconnect is in progress`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        val releaseClear = CompletableDeferred<Unit>()
        coEvery { mockAuthManager.clearCookies() } coAnswers {
            releaseClear.await()
            hasSession = false
            true
        }

        viewModel.disconnectCatalog()
        runCurrent()
        viewModel.syncCatalog()
        advanceUntilIdle()

        coVerify(exactly = 0) { mockIngestionService.ingestAll(any()) }
        assertEquals("Wait for grocery disconnect to finish", viewModel.state.value.snackbarMessage)

        releaseClear.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.isCatalogConnected)
    }

    @Test
    fun `importGroceryData is rejected while disconnect is in progress`() = runTest {
        hasSession = true
        viewModel.refreshCatalogConnection()
        advanceUntilIdle()
        val releaseClear = CompletableDeferred<Unit>()
        coEvery { mockAuthManager.clearCookies() } coAnswers {
            releaseClear.await()
            hasSession = false
            true
        }

        viewModel.disconnectCatalog()
        runCurrent()
        viewModel.importGroceryData(Uri.parse("content://test/grocery.json"))
        advanceUntilIdle()

        coVerify(exactly = 0) { mockGrocerySyncRepository.importFromDocument(any()) }
        assertEquals("Wait for grocery disconnect to finish", viewModel.state.value.snackbarMessage)

        releaseClear.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.isCatalogConnected)
    }

    @Test
    fun `clearSnackbarMessage only clears matching message`() {
        hasSession = true
        viewModel.notifyCatalogConnected()
        val message = viewModel.state.value.snackbarMessage

        viewModel.clearSnackbarMessage("other")

        assertEquals(message, viewModel.state.value.snackbarMessage)

        viewModel.clearSnackbarMessage(message)

        assertNull(viewModel.state.value.snackbarMessage)
    }

    @Test
    fun `updateDependencies clears stale grocery dependencies when omitted`() = runTest {
        every { mockRepository.getRecipesForDate(any()) } returns flowOf(emptyList())
        every { mockRepository.getAllUniqueRecipes() } returns flowOf(emptyList())
        val uri = Uri.parse("content://test/grocery.json")

        viewModel.updateDependencies(
            repository = mockRepository,
            databaseExporter = mockDatabaseExporter,
            grocerySyncRepository = null,
            groceryIngestionService = null,
            authManager = null,
            recipeGroceryMatcherRepository = null
        )
        viewModel.importGroceryData(uri)
        advanceUntilIdle()

        assertEquals("Grocery storage is not available", viewModel.state.value.snackbarMessage)
        coVerify(exactly = 0) { mockGrocerySyncRepository.importFromDocument(any()) }
    }
}
