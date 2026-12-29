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

package com.svantheemsche.appetijt.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.data.local.entity.PurchaseLogEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GroceryDaoTest {

    private lateinit var database: AppetijtDatabase
    private lateinit var groceryItemDao: GroceryItemDao
    private lateinit var purchaseLogDao: PurchaseLogDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppetijtDatabase::class.java
        ).allowMainThreadQueries().build()
        groceryItemDao = database.groceryItemDao()
        purchaseLogDao = database.purchaseLogDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun item(sku: String, tan: String, name: String = "Item $tan", category: String = "Overig") =
        GroceryItemEntity(
            skuId = sku,
            technicalArticleNumber = tan,
            nameShort = name,
            mainCategory = category,
            unitOfMeasure = "G",
            standardUnitSize = 100.0
        )

    @Test
    fun `upsertAllAndCount tracks inserts updates unchanged and conflicts`() = runBlocking {
        val first = groceryItemDao.upsertAllAndCount(listOf(item("SKU1", "TAN1", "Original")))
        assertEquals(1, first.inserted)
        assertEquals(0, first.updated)
        assertEquals(0, first.unchanged)
        assertEquals(0, first.conflicts)

        purchaseLogDao.insertPurchaseLog(
            PurchaseLogEntity(groceryIdFk = "SKU1", quantityPurchased = 2.0, effectivePricePerUom = 1.5)
        )

        val sameButDifferentSku = groceryItemDao.upsertAllAndCount(
            listOf(item("OTHER-SKU", "TAN1", "Original"))
        )
        assertEquals(1, sameButDifferentSku.unchanged)

        val update = groceryItemDao.upsertAllAndCount(
            listOf(item("ANY-SKU", "TAN1", "Renamed"))
        )
        assertEquals(1, update.updated)
        val stored = groceryItemDao.getGroceryItemByTechnicalArticleNumber("TAN1")
        assertNotNull(stored)
        assertEquals("SKU1", stored!!.skuId)
        assertEquals("Renamed", stored.nameShort)
        val logs = purchaseLogDao.getAllPurchaseLogs().first()
        assertEquals(1, logs.size)
        assertEquals("SKU1", logs.single().groceryIdFk)

        val conflict = groceryItemDao.upsertAllAndCount(
            listOf(item("SKU1", "TAN2", "Different article"))
        )
        assertEquals(1, conflict.conflicts)
        assertNull(groceryItemDao.getGroceryItemByTechnicalArticleNumber("TAN2"))
    }

    @Test
    fun `grocery item queries filter by category and name`() = runBlocking {
        groceryItemDao.upsertAllAndCount(
            listOf(
                item("SKU1", "TAN1", "Pasta", "Drooggoed"),
                item("SKU2", "TAN2", "Paneermeel", "Drooggoed"),
                item("SKU3", "TAN3", "Melk", "Zuivel")
            )
        )

        assertEquals(2, groceryItemDao.getGroceryItemsByCategory("Drooggoed").first().size)
        assertEquals(1, groceryItemDao.searchGroceryItems("melk").first().size)
        assertEquals(3, groceryItemDao.getAllGroceryItems().first().size)
        assertEquals(1, groceryItemDao.getGroceryItemBySku("SKU2")?.let { 1 } ?: 0)
    }

    @Test
    fun `frequency aggregates summarize purchase logs`() = runBlocking {
        groceryItemDao.upsertAllAndCount(listOf(item("SKU1", "TAN1", "Pasta")))

        purchaseLogDao.insertPurchaseLog(
            PurchaseLogEntity(groceryIdFk = "SKU1", quantityPurchased = 2.0, effectivePricePerUom = 1.5)
        )
        purchaseLogDao.insertPurchaseLog(
            PurchaseLogEntity(groceryIdFk = "SKU1", quantityPurchased = 3.0, effectivePricePerUom = 2.5)
        )

        val aggregates = purchaseLogDao.getFrequencyAggregates("SKU1").first()
        assertEquals(2, aggregates.totalPurchases)
        assertEquals(5.0, aggregates.totalQuantity, 0.0)
        assertEquals(2.0, aggregates.avgPricePerUom, 0.0)
        assertEquals(2.5, aggregates.lastPricePerUom, 0.0)
    }

    @Test
    fun `deleting grocery item cascades purchase logs`() = runBlocking {
        groceryItemDao.upsertAllAndCount(listOf(item("SKU1", "TAN1", "Pasta")))
        purchaseLogDao.insertPurchaseLog(
            PurchaseLogEntity(groceryIdFk = "SKU1", quantityPurchased = 1.0, effectivePricePerUom = 1.0)
        )

        groceryItemDao.deleteGroceryItemBySku("SKU1")

        assertEquals(0, purchaseLogDao.getAllPurchaseLogs().first().size)
    }

    @Test
    fun `upsertAllAndCount enforces the item cap while allowing updates`() = runBlocking {
        val first = groceryItemDao.upsertAllAndCount(
            listOf(item("SKU1", "TAN1", "One"), item("SKU2", "TAN2", "Two")),
            maxItems = 2
        )
        assertEquals(2, first.inserted)

        val second = groceryItemDao.upsertAllAndCount(
            listOf(item("SKU1", "TAN1", "One renamed"), item("SKU3", "TAN3", "Three")),
            maxItems = 2
        )

        assertEquals(0, second.inserted)
        assertEquals(1, second.updated)
        assertEquals(1, second.conflicts)
        assertEquals(2, groceryItemDao.countGroceryItems())
        assertEquals("One renamed", groceryItemDao.getGroceryItemBySku("SKU1")?.nameShort)
        assertNull(groceryItemDao.getGroceryItemByTechnicalArticleNumber("TAN3"))
    }

    @Test
    fun `matching queries bound oversized legacy fields and exclude oversized identifiers`() = runBlocking {
        groceryItemDao.insertGroceryItems(
            listOf(
                GroceryItemEntity(
                    skuId = "SKU_LEGACY",
                    technicalArticleNumber = "TAN_LEGACY",
                    nameShort = "A".repeat(3000),
                    mainCategory = "C".repeat(1000),
                    unitOfMeasure = "D".repeat(1000),
                    standardUnitSize = 1.0,
                    providerProductId = "P".repeat(1000),
                    rawCategoryPath = "R".repeat(5000)
                ),
                GroceryItemEntity(
                    skuId = "SKU_" + "S".repeat(600),
                    technicalArticleNumber = "TAN_HUGE_ID",
                    nameShort = "Huge",
                    mainCategory = "Overig",
                    unitOfMeasure = "G",
                    standardUnitSize = 1.0
                )
            )
        )

        val matching = groceryItemDao.getGroceryItemsForMatching(10)

        assertEquals(1, matching.size)
        val legacy = matching.single()
        assertEquals("SKU_LEGACY", legacy.skuId)
        assertEquals(2048, legacy.nameShort.length)
        assertEquals(512, legacy.mainCategory.length)
        assertEquals(512, legacy.unitOfMeasure.length)
        assertEquals(512, legacy.providerProductId?.length)
        assertEquals(2048, legacy.rawCategoryPath?.length)

        groceryItemDao.getGroceryItemsForTanFallback().use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("SKU_LEGACY", cursor.getString(cursor.getColumnIndexOrThrow("skuId")))
            assertEquals(2048, cursor.getString(cursor.getColumnIndexOrThrow("nameShort")).length)
            assertFalse(cursor.moveToNext())
        }
    }

    @Test
    fun `ignore case TAN lookup trims ASCII whitespace`() = runBlocking {
        groceryItemDao.insertGroceryItems(listOf(item("SKU1", "  ABC-12  ", "One")))

        val found = groceryItemDao.getGroceryItemByTechnicalArticleNumberIgnoreCase("abc-12")

        assertNotNull(found)
        assertEquals("SKU1", found!!.skuId)
        assertNull(groceryItemDao.getGroceryItemByTechnicalArticleNumberIgnoreCase("missing"))
    }

    @Test
    fun `matching projection preserves text after embedded NUL characters`() = runBlocking {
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

        val matching = groceryItemDao.getGroceryItemsForMatching(10)

        assertEquals(1, matching.size)
        assertEquals("\u0000MELK", matching.single().nameShort)
        assertEquals("\u0000Zuivel", matching.single().mainCategory)
        assertEquals("\u0000Path", matching.single().rawCategoryPath)
        groceryItemDao.getGroceryItemsForTanFallback().use { cursor ->
            assertTrue(cursor.moveToFirst())
            val nameIndex = cursor.getColumnIndexOrThrow("nameShort")
            assertEquals("\u0000MELK", cursor.getString(nameIndex))
        }
    }
}
