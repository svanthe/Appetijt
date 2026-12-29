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
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GrocerySyncRepositoryImplTest {

    private lateinit var context: Context
    private lateinit var database: AppetijtDatabase
    private lateinit var repository: GrocerySyncRepositoryImpl

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppetijtDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = GrocerySyncRepositoryImpl(database.groceryItemDao(), context.contentResolver)
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun `importFromJson upserts products and reports counts`() = runBlocking {
        val json = """
            {
              "productsFound": 2,
              "products": [
                {"technicalArticleNumber": "TAN1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P", "topCategoryName": "Bereidingen/Charcuterie/Vis/Veggie"},
                {"technicalArticleNumber": "TAN2", "commercialArticleNumber": "SKU2", "ShortName": "Two", "content": "200g", "OrderUnit": "P"}
              ]
            }
        """.trimIndent()

        val first = repository.importFromJson(json).getOrThrow()
        assertEquals(2, first.inserted)
        assertEquals(0, first.updated)
        assertEquals(0, first.unchanged)

        val stored = database.groceryItemDao().getGroceryItemByTechnicalArticleNumber("TAN1")
        assertEquals("Charcuterie", stored!!.mainCategory)
        assertEquals("Bereidingen/Charcuterie/Vis/Veggie", stored.rawCategoryPath)

        val second = repository.importFromJson(
            json.replace("One", "One updated")
        ).getOrThrow()
        assertEquals(1, second.updated)
        assertEquals(1, second.unchanged)
    }

    @Test
    fun `importFromJson preserves purchase history when a product name changes`() = runBlocking {
        val json = """
            {
              "productsFound": 1,
              "products": [
                {"technicalArticleNumber": "TAN1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P"}
              ]
            }
        """.trimIndent()
        repository.importFromJson(json).getOrThrow()
        val firstLogId = database.purchaseLogDao().insertPurchaseLogForTechnicalArticleNumber(
            technicalArticleNumber = "TAN1",
            quantityPurchased = 2.0,
            effectivePricePerUom = 1.5
        )
        assertTrue(firstLogId != null)

        val updated = repository.importFromJson(
            json.replace("\"commercialArticleNumber\": \"SKU1\"", "\"commercialArticleNumber\": \"SKU2\"")
                .replace("One", "One renewed")
        ).getOrThrow()

        assertEquals(1, updated.updated)
        val secondLogId = database.purchaseLogDao().insertPurchaseLogForTechnicalArticleNumber(
            technicalArticleNumber = "TAN1",
            quantityPurchased = 1.0,
            effectivePricePerUom = 2.0
        )
        assertTrue(secondLogId != null)
        val logs = database.purchaseLogDao().getAllPurchaseLogs().first()
        assertEquals(2, logs.size)
        assertTrue(logs.all { it.groceryIdFk == "SKU1" })
    }

    @Test
    fun `importFromJson returns ParseError for invalid json`() = runBlocking {
        val result = repository.importFromJson("not json")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `importFromJson rejects catalogs over the configured item limit`() = runBlocking {
        val limited = GrocerySyncRepositoryImpl(
            database.groceryItemDao(),
            context.contentResolver,
            maxCatalogItems = 2
        )
        val json = """
            {
              "productsFound": 3,
              "products": [
                {"technicalArticleNumber": "TAN1", "commercialArticleNumber": "SKU1", "ShortName": "One"},
                {"technicalArticleNumber": "TAN2", "commercialArticleNumber": "SKU2", "ShortName": "Two"},
                {"technicalArticleNumber": "TAN3", "commercialArticleNumber": "SKU3", "ShortName": "Three"}
              ]
            }
        """.trimIndent()

        val result = limited.importFromJson(json)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
        assertEquals(0, database.groceryItemDao().countGroceryItems())
    }

    @Test
    fun `upsertAll truncates oversized retained fields and stays updatable`() = runBlocking {
        val inserted = repository.upsertAll(
            listOf(
                GroceryItem(
                    skuId = "SKU1",
                    technicalArticleNumber = "TAN1",
                    nameShort = "N".repeat(1000),
                    mainCategory = "C".repeat(400),
                    unitOfMeasure = "U".repeat(400),
                    standardUnitSize = 1.0,
                    rawCategoryPath = "R".repeat(2000)
                )
            )
        )

        assertEquals(1, inserted.inserted)
        val stored = database.groceryItemDao().getGroceryItemBySku("SKU1")!!
        assertEquals(GroceryCatalogLimits.MAX_NAME_LENGTH, stored.nameShort.length)
        assertEquals(GroceryCatalogLimits.MAX_CATEGORY_LENGTH, stored.mainCategory.length)
        assertEquals(GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH, stored.unitOfMeasure.length)
        assertEquals(
            GroceryCatalogLimits.MAX_RAW_CATEGORY_PATH_LENGTH,
            stored.rawCategoryPath?.length
        )

        val updated = repository.upsertAll(
            listOf(
                GroceryItem(
                    skuId = "SKU1",
                    technicalArticleNumber = "TAN1",
                    nameShort = "Updated",
                    mainCategory = "Overig",
                    unitOfMeasure = "G",
                    standardUnitSize = 1.0
                )
            )
        )

        assertEquals(1, updated.updated)
        assertEquals("Updated", database.groceryItemDao().getGroceryItemBySku("SKU1")?.nameShort)
    }

    @Test
    fun `upsertAll skips rows with oversized identifiers and reports skipped count`() = runBlocking {
        val result = repository.upsertAll(
            listOf(
                GroceryItem("S".repeat(129), "TAN1", "Huge sku", "Overig", "G", 1.0),
                GroceryItem("SKU2", "T".repeat(129), "Huge tan", "Overig", "G", 1.0),
                GroceryItem(
                    skuId = "SKU3",
                    technicalArticleNumber = "TAN3",
                    nameShort = "Huge provider",
                    mainCategory = "Overig",
                    unitOfMeasure = "G",
                    standardUnitSize = 1.0,
                    providerProductId = "P".repeat(129)
                ),
                GroceryItem("SKU_OK", "TAN_OK", "Valid", "Overig", "G", 1.0)
            )
        )

        assertEquals(1, result.inserted)
        assertEquals(3, result.skipped)
        assertEquals(1, database.groceryItemDao().countGroceryItems())
    }

    @Test
    fun `upsertAll enforces the item cap on new rows while updating existing rows`() = runBlocking {
        val limited = GrocerySyncRepositoryImpl(
            database.groceryItemDao(),
            context.contentResolver,
            maxCatalogItems = 2
        )
        limited.upsertAll(
            listOf(
                GroceryItem("SKU1", "TAN1", "One", "Overig", "G", 1.0),
                GroceryItem("SKU2", "TAN2", "Two", "Overig", "G", 1.0)
            )
        )

        val result = limited.upsertAll(
            listOf(
                GroceryItem("SKU1", "TAN1", "One updated", "Overig", "G", 1.0),
                GroceryItem("SKU3", "TAN3", "Three", "Overig", "G", 1.0)
            )
        )

        assertEquals(0, result.inserted)
        assertEquals(1, result.updated)
        assertEquals(1, result.conflicts)
        assertEquals(2, database.groceryItemDao().countGroceryItems())
    }

    @Test
    fun `importFromUri cancellation closes a blocked stream`() = runBlocking {
        val readStarted = CountDownLatch(1)
        val stream = BlockingInputStream(readStarted)
        val descriptor = mockk<android.content.res.AssetFileDescriptor>(relaxed = true)
        every { descriptor.createInputStream() } returns stream
        val resolver = mockk<android.content.ContentResolver>()
        every {
            resolver.openAssetFileDescriptor(any(), any(), any<android.os.CancellationSignal>())
        } returns descriptor
        val cancellableRepository = GrocerySyncRepositoryImpl(database.groceryItemDao(), resolver)

        val job = launch(Dispatchers.Default) {
            cancellableRepository.importFromDocument("content://test/blocked.json")
        }
        assertTrue(readStarted.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) { job.cancelAndJoin() }

        assertTrue(job.isCancelled)
        assertTrue(stream.isClosed())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (GrocerySyncRepositoryImpl.uriReadInProgress.get() && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        assertFalse(GrocerySyncRepositoryImpl.uriReadInProgress.get())
    }

    private class BlockingInputStream(
        private val readStarted: CountDownLatch
    ) : FileInputStream(FileDescriptor()) {
        private val released = CountDownLatch(1)
        @Volatile
        private var closed = false

        fun isClosed(): Boolean = closed

        override fun read(): Int {
            readStarted.countDown()
            released.await(30, TimeUnit.SECONDS)
            if (closed) throw IOException("stream closed")
            return -1
        }

        override fun read(b: ByteArray): Int = read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = read()

        override fun close() {
            closed = true
            released.countDown()
        }
    }
}
