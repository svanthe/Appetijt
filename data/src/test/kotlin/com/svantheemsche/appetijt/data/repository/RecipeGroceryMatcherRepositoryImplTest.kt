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

package com.svantheemsche.appetijt.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import io.mockk.coEvery
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecipeGroceryMatcherRepositoryImplTest {

    private lateinit var database: AppetijtDatabase
    private lateinit var groceryItemDao: GroceryItemDao
    private lateinit var repository: RecipeGroceryMatcherRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppetijtDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        groceryItemDao = database.groceryItemDao()
        repository = RecipeGroceryMatcherRepositoryImpl(groceryItemDao)
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun entity(sku: String, tan: String, name: String, category: String) =
        GroceryItemEntity(
            skuId = sku,
            technicalArticleNumber = tan,
            nameShort = name,
            mainCategory = category,
            unitOfMeasure = "KG",
            standardUnitSize = 1.0
        )

    @Test
    fun `matches ingredients against stored local catalog`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "VOLKOREN BLOEM 1KG", "Droge voeding"),
                entity("SKU2", "TAN2", "HALFVOLLE MELK", "Zuivel")
            )
        )

        val tanMatch = repository.matchIngredient("500g bloem", technicalArticleNumber = "TAN2")
        assertTrue(tanMatch is IngredientMatchResult.Matched)
        tanMatch as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, tanMatch.method)
        assertEquals("SKU2", tanMatch.groceryItem.skuId)

        val fuzzyMatch = repository.matchIngredient("500g volkoren bloem")
        assertTrue(fuzzyMatch is IngredientMatchResult.Matched)
        fuzzyMatch as IngredientMatchResult.Matched
        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, fuzzyMatch.method)
        assertEquals("SKU1", fuzzyMatch.groceryItem.skuId)

        val milkMatch = repository.matchIngredient("250 ml melk")
        assertTrue(milkMatch is IngredientMatchResult.Matched)
        assertEquals("SKU2", (milkMatch as IngredientMatchResult.Matched).groceryItem.skuId)

        val manual = repository.matchIngredient("2 onbekendingredient")
        assertTrue(manual is IngredientMatchResult.Manual)
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, (manual as IngredientMatchResult.Manual).reason)
    }

    @Test
    fun `matches a batch and handles empty input`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(entity("SKU1", "TAN1", "TOMAAT", "Groenten en fruit"))
        )

        val batch = repository.matchIngredients(listOf("2 tomaten", "   ", "1 onbekendingredient"))

        assertEquals(3, batch.size)
        assertTrue(batch[0] is IngredientMatchResult.Matched)
        assertEquals(
            ManualMatchReason.BLANK_INGREDIENT,
            (batch[1] as IngredientMatchResult.Manual).reason
        )
        assertEquals(
            ManualMatchReason.NO_CONFIDENT_MATCH,
            (batch[2] as IngredientMatchResult.Manual).reason
        )
        assertEquals(emptyList<IngredientMatchResult>(), repository.matchIngredients(emptyList()))
    }

    @Test
    fun `TAN lookup finds items outside the bounded fuzzy catalog window`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "TOMAAT", "Groenten en fruit"),
                entity("SKU2", "26444", "BONI PANNENK", "Charcuterie")
            )
        )
        val limited = RecipeGroceryMatcherRepositoryImpl(groceryItemDao, maxCatalogItems = 1)

        val result = limited.matchIngredient("26444")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("SKU2", result.groceryItem.skuId)
    }

    @Test
    fun `bullet-prefixed bare TAN lookup finds items outside the bounded fuzzy catalog window`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "TOMAAT", "Groenten en fruit"),
                entity("SKU2", "00123", "BONI PANNENK", "Charcuterie")
            )
        )
        val limited = RecipeGroceryMatcherRepositoryImpl(groceryItemDao, maxCatalogItems = 1)

        val result = limited.matchIngredient("• 00123")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("00123", result.groceryItem.technicalArticleNumber)
        assertEquals("SKU2", result.groceryItem.skuId)
    }

    @Test
    fun `TAN lookup trims Unicode whitespace and matches non-ASCII case`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "TOMAAT", "Groenten en fruit"),
                entity("SKU2", "\u00A0ÄBC-12\u00A0", "MELK", "Zuivel")
            )
        )
        val limited = RecipeGroceryMatcherRepositoryImpl(groceryItemDao, maxCatalogItems = 1)

        val result = limited.matchIngredient("500g melk", technicalArticleNumber = " äbc-12 ")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("SKU2", result.groceryItem.skuId)
    }

    @Test
    fun `TAN lookup does not collide on lowercase expansion`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "i\u0307", "TOMAAT", "Groenten en fruit"),
                entity("SKU2", "\u0130", "MELK", "Zuivel")
            )
        )
        val limited = RecipeGroceryMatcherRepositoryImpl(groceryItemDao, maxCatalogItems = 1)

        val result = limited.matchIngredient("500g melk", technicalArticleNumber = "\u0130")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("SKU2", result.groceryItem.skuId)
    }

    @Test
    fun `batch TAN lookup resolves multiple Unicode fallbacks`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "TOMAAT", "Groenten en fruit"),
                entity("SKU2", "\u00A0ABC-12\u00A0", "MELK", "Zuivel"),
                entity("SKU3", "\u00A0XYZ-34\u00A0", "KAAS", "Zuivel")
            )
        )
        val limited = RecipeGroceryMatcherRepositoryImpl(groceryItemDao, maxCatalogItems = 1)

        val results = limited.matchIngredients(
            listOf("500g melk TAN: abc-12", "500g kaas TAN: xyz-34")
        )

        assertEquals(2, results.size)
        assertEquals("SKU2", (results[0] as IngredientMatchResult.Matched).groceryItem.skuId)
        assertEquals("SKU3", (results[1] as IngredientMatchResult.Matched).groceryItem.skuId)
    }

    @Test
    fun `bounded reads truncate legacy fields and exclude oversized identifiers`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", "TAN1", "UI", "Groenten en fruit"),
                GroceryItemEntity(
                    skuId = "SKU2",
                    technicalArticleNumber = "TAN2",
                    nameShort = "A".repeat(800),
                    mainCategory = "C".repeat(300),
                    unitOfMeasure = "D".repeat(300),
                    standardUnitSize = 1.0,
                    providerProductId = "P".repeat(300),
                    rawCategoryPath = "R".repeat(2000)
                ),
                GroceryItemEntity(
                    skuId = "SKU_" + "S".repeat(600),
                    technicalArticleNumber = "TAN_HUGE",
                    nameShort = "HUGE",
                    mainCategory = "Overig",
                    unitOfMeasure = "STK",
                    standardUnitSize = 1.0
                )
            )
        )

        val legacyMatch = repository.matchIngredient("1 ui", technicalArticleNumber = "TAN2")
        assertTrue(legacyMatch is IngredientMatchResult.Matched)
        val item = (legacyMatch as IngredientMatchResult.Matched).groceryItem
        assertEquals("SKU2", item.skuId)
        assertEquals(512, item.nameShort.length)
        assertEquals(128, item.mainCategory.length)
        assertEquals(128, item.unitOfMeasure.length)
        assertEquals(128, item.providerProductId?.length)
        assertEquals(512, item.rawCategoryPath?.length)

        val hugeIdentifier = repository.matchIngredient("", technicalArticleNumber = "TAN_HUGE")
        assertEquals(
            ManualMatchReason.TAN_NOT_FOUND,
            (hugeIdentifier as IngredientMatchResult.Manual).reason
        )
    }

    @Test
    fun `bounded reads normalize NUL text in restored legacy rows`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                GroceryItemEntity(
                    skuId = "SKU_NUL",
                    technicalArticleNumber = "TAN_NUL",
                    nameShort = "\u0000MELK",
                    mainCategory = "\u0000Zuivel",
                    unitOfMeasure = "STK",
                    standardUnitSize = 1.0,
                    rawCategoryPath = "\u0000Path"
                )
            )
        )

        val result = repository.matchIngredient("250 ml melk")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals("SKU_NUL", result.groceryItem.skuId)
        assertEquals(" MELK", result.groceryItem.nameShort)
        assertEquals(" Zuivel", result.groceryItem.mainCategory)
    }

    @Test
    fun `rejects oversized lines and batches at the repository boundary`() = runBlocking {
        val longLine = "500g bloem " + "x".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH)

        val lineResult = repository.matchIngredient(longLine)

        assertEquals(
            ManualMatchReason.INGREDIENT_TOO_LONG,
            (lineResult as IngredientMatchResult.Manual).reason
        )
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, lineResult.rawIngredient.length)
        assertNull(lineResult.normalized)

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.matchIngredients(
                    List(IngredientLimits.MAX_BATCH_SIZE + 1) { "1 ui" }
                )
            }
        }
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `bounds concurrent matches across repository instances`() = runBlocking {
        val dao = mockk<GroceryItemDao>()
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        coEvery { dao.getGroceryItemsForMatching(any()) } coAnswers {
            if (calls.incrementAndGet() == 1) {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
            emptyList()
        }
        val firstRepository = RecipeGroceryMatcherRepositoryImpl(dao)
        val secondRepository = RecipeGroceryMatcherRepositoryImpl(dao)

        val first = async(Dispatchers.Default) {
            firstRepository.matchIngredient("500g bloem")
        }
        firstEntered.await()
        val second = async(Dispatchers.Default) {
            secondRepository.matchIngredient("500g bloem")
        }

        assertNull(withTimeoutOrNull(300) { second.await() })
        assertEquals(1, calls.get())

        releaseFirst.complete(Unit)
        first.await()
        val secondResult = withTimeout(2_000) { second.await() }
        assertEquals(2, calls.get())
        assertTrue(secondResult is IngredientMatchResult.Manual)
    }
}
