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
import com.svantheemsche.appetijt.domain.matching.RecipeGroceryMatcher
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `returns manual result for oversized ingredient line without reading catalog`() = runBlocking {
        val oversized = "a".repeat(RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH + 1)

        val result = repository.matchIngredient(oversized)

        assertTrue(result is IngredientMatchResult.Manual)
        result as IngredientMatchResult.Manual
        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, result.reason)
        assertEquals(RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH, result.rawIngredient.length)
    }

    @Test
    fun `bounds legacy oversized catalog names without auto-matching truncated fuzzy names`() = runBlocking {
        val oversizedName = "BLOEM " + "x".repeat(MAX_GROCERY_NAME_LENGTH * 2)
        groceryItemDao.insertGroceryItems(
            listOf(entity("SKU1", "TAN1", oversizedName, "Droge voeding"))
        )

        val fuzzy = repository.matchIngredient("500g bloem")
        assertTrue(fuzzy is IngredientMatchResult.Manual)
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, (fuzzy as IngredientMatchResult.Manual).reason)
        assertEquals(MAX_GROCERY_NAME_LENGTH, fuzzy.suggestions.single().nameShort.length)
        assertTrue(fuzzy.suggestions.single().nameWasTruncated)

        val tanMatch = repository.matchIngredient("500g bloem", technicalArticleNumber = "TAN1")
        assertTrue(tanMatch is IngredientMatchResult.Matched)
        assertEquals(MAX_GROCERY_NAME_LENGTH, (tanMatch as IngredientMatchResult.Matched).groceryItem.nameShort.length)
    }

    @Test
    fun `explicit exact TAN is resolved even when bounded catalog omits it`() = runBlocking {
        val dao = mockk<GroceryItemDao>()
        val repository = RecipeGroceryMatcherRepositoryImpl(dao)
        coEvery { dao.getGroceryItemsForMatching(GroceryCatalogLimits.MAX_ITEMS) } returns
            listOf(entity("SKU1", "TAN1", "MELK", "Zuivel"))
        coEvery { dao.getGroceryItemByTechnicalArticleNumberIgnoreCase("TAN2") } returns
            entity("SKU2", "TAN2", "BLOEM", "Droge voeding")

        val result = repository.matchIngredient("500g bloem", technicalArticleNumber = "TAN2")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("SKU2", result.groceryItem.skuId)
    }

    @Test
    fun `TAN identifiers in ingredient text are resolved outside the bounded catalog case-insensitively`() = runBlocking {
        val dao = mockk<GroceryItemDao>()
        val repository = RecipeGroceryMatcherRepositoryImpl(dao)
        coEvery { dao.getGroceryItemsForMatching(GroceryCatalogLimits.MAX_ITEMS) } returns
            listOf(entity("SKU1", "TAN1", "MELK", "Zuivel"))
        coEvery { dao.getGroceryItemByTechnicalArticleNumberIgnoreCase("123456") } returns
            entity("SKU2", "123456", "BLOEM", "Droge voeding")
        coEvery {
            dao.getGroceryItemByTechnicalArticleNumberIgnoreCase(match { it.equals("abc-1", ignoreCase = true) })
        } returns entity("SKU3", "ABC-1", "SUIKER", "Droge voeding")

        val tanMatch = repository.matchIngredient("500g bloem TAN: 123456")
        assertTrue(tanMatch is IngredientMatchResult.Matched)
        assertEquals("SKU2", (tanMatch as IngredientMatchResult.Matched).groceryItem.skuId)

        val batchMatch = repository.matchIngredients(listOf("100g suiker TAN abc-1"))
        assertTrue(batchMatch.single() is IngredientMatchResult.Matched)
        assertEquals("SKU3", (batchMatch.single() as IngredientMatchResult.Matched).groceryItem.skuId)
    }

    @Test
    fun `fallback TAN lookup trims stored values and stays case-insensitive`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                entity("SKU1", " 123456 ", "BLOEM", "Droge voeding"),
                entity("SKU2", "\t654321\t", "SUIKER", "Droge voeding")
            )
        )

        val stored = groceryItemDao.getGroceryItemByTechnicalArticleNumberIgnoreCase("123456")
        assertEquals("SKU1", stored?.skuId)
        val tabbed = groceryItemDao.getGroceryItemByTechnicalArticleNumberIgnoreCase("654321")
        assertEquals("SKU2", tabbed?.skuId)

        val nonAsciiSku = "é".repeat(65)
        groceryItemDao.insertGroceryItems(
            listOf(entity(nonAsciiSku, "TAN3", "EIEREN", "Zuivel"))
        )
        val byTan = groceryItemDao.getGroceryItemByTechnicalArticleNumberIgnoreCase("TAN3")
        assertEquals(nonAsciiSku, byTan?.skuId)
        assertTrue(
            groceryItemDao.getGroceryItemsForMatching(GroceryCatalogLimits.MAX_ITEMS)
                .any { it.skuId == nonAsciiSku }
        )
    }

    @Test
    fun `embedded NUL in legacy product name keeps the suffix`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(entity("SKU4", "TAN4", "BOTER\u0000 GEZOUTEN", "Zuivel"))
        )

        val result = repository.matchIngredient("boter", technicalArticleNumber = "TAN4")

        assertTrue(result is IngredientMatchResult.Matched)
        result as IngredientMatchResult.Matched
        assertTrue(result.groceryItem.nameShort.contains("GEZOUTEN"))
        assertEquals("BOTER  GEZOUTEN", result.groceryItem.nameShort)
    }

    @Test
    fun `fallback TAN lookup preserves unicode case-insensitive matching`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(entity("SKU5", "\u212A1", "KAAS", "Zuivel"))
        )

        val stored = groceryItemDao.getGroceryItemsForTanFallback().use { cursor ->
            cursor.moveToNext()
            cursor.getString(cursor.getColumnIndexOrThrow("technicalArticleNumber"))
        }
        assertEquals("\u212A1", stored)
        val viaMatcher = repository.matchIngredient("KAAS", technicalArticleNumber = "k1")
        assertTrue(viaMatcher is IngredientMatchResult.Matched)
        assertEquals("SKU5", (viaMatcher as IngredientMatchResult.Matched).groceryItem.skuId)
    }

    @Test
    fun `rejects batches larger than configured maximum`() = runBlocking {
        val batch = List(RecipeGroceryMatcher.MAX_BATCH_SIZE + 1) { "500g bloem" }

        val error = runCatching { repository.matchIngredients(batch) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `batch reports oversized lines as manual matches and still matches normal lines`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(entity("SKU1", "TAN1", "BLOEM", "Droge voeding"))
        )
        val oversized = "a".repeat(RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH + 1)

        val batch = repository.matchIngredients(listOf(oversized, "500g bloem"))

        assertEquals(2, batch.size)
        assertEquals(
            ManualMatchReason.INGREDIENT_TOO_LONG,
            (batch[0] as IngredientMatchResult.Manual).reason
        )
        assertTrue(batch[1] is IngredientMatchResult.Matched)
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
}
