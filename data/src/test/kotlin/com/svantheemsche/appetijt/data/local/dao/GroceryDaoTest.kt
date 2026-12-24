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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
