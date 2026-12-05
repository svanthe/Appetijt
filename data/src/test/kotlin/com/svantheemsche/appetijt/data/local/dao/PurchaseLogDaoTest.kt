package com.svantheemsche.appetijt.data.local.dao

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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RobolectricTestRunner
import org.junit.runner.RunWith

@RunWith(RobolectricTestRunner::class)
class PurchaseLogDaoTest {

    private lateinit var database: AppetijtDatabase
    private lateinit var purchaseLogDao: PurchaseLogDao
    private lateinit var groceryItemDao: GroceryItemDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppetijtDatabase::class.java
        ).allowMainThreadQueries().build()
        purchaseLogDao = database.purchaseLogDao()
        groceryItemDao = database.groceryItemDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun purchaseLogDao_insertAndGetById_returnsPersistedEntity() = runBlocking {
        // Given - setup grocery item first
        val groceryItem = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(groceryItem)

        val log = PurchaseLogEntity(
            id = 0,
            groceryId = "SKU123",
            quantityPurchased = 2.0,
            effectivePricePerUom = 1.99
        )

        // When
        val insertedId = purchaseLogDao.insertPurchaseLog(log)
        val loaded = purchaseLogDao.getPurchaseLogById(insertedId)

        // Then
        assertNotNull(loaded)
        assertEquals(log.groceryId, loaded!!.groceryId)
        assertEquals(log.quantityPurchased, loaded.quantityPurchased, 0.001)
        assertEquals(log.effectivePricePerUom, loaded.effectivePricePerUom, 0.001)
    }

    @Test
    fun purchaseLogDao_getByNonExistentId_returnsNull() = runBlocking {
        // When
        val loaded = purchaseLogDao.getPurchaseLogById(999L)

        // Then
        assertNull(loaded)
    }

    @Test
    fun purchaseLogDao_getByGroceryId_returnsAllLogsForItem() = runBlocking {
        // Given
        val groceryItem = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(groceryItem)

        val log1 = PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 1.0, effectivePricePerUom = 1.99)
        val log2 = PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 2.0, effectivePricePerUom = 1.89)
        purchaseLogDao.insertPurchaseLog(log1)
        purchaseLogDao.insertPurchaseLog(log2)

        // When
        val logs = purchaseLogDao.getPurchaseLogsByGroceryId("SKU123").first()

        // Then
        assertEquals(2, logs.size)
        assertTrue(logs.all { it.groceryId == "SKU123" })
    }

    @Test
    fun purchaseLogDao_getAll_returnsAllLogs() = runBlocking {
        // Given
        val groceryItem = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(groceryItem)

        val log1 = PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 1.0, effectivePricePerUom = 1.99)
        val log2 = PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 2.0, effectivePricePerUom = 1.89)
        purchaseLogDao.insertPurchaseLog(log1)
        purchaseLogDao.insertPurchaseLog(log2)

        // When
        val all = purchaseLogDao.getAllPurchaseLogs().first()

        // Then
        assertEquals(2, all.size)
    }

    @Test
    fun purchaseLogDao_getFrequencyAggregates_returnsCorrectCounts() = runBlocking {
        // Given
        val groceryItem = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(groceryItem)

        purchaseLogDao.insertPurchaseLog(PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 1.0, effectivePricePerUom = 2.00))
        purchaseLogDao.insertPurchaseLog(PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 2.0, effectivePricePerUom = 1.50))
        purchaseLogDao.insertPurchaseLog(PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 1.0, effectivePricePerUom = 1.80))

        // When
        val aggregates = purchaseLogDao.getFrequencyAggregates("SKU123").first()

        // Then
        assertNotNull(aggregates)
        assertEquals(3, aggregates.totalPurchases) // 3 transactions
        assertEquals(4.0, aggregates.totalQuantity, 0.001) // 1 + 2 + 1
        assertEquals(1.76, aggregates.avgPricePerUom, 0.01) // (2.00 + 1.50 + 1.80) / 3
        assertEquals(1.80, aggregates.lastPricePerUom, 0.001) // last inserted = 1.80
    }

    @Test
    fun purchaseLogDao_deleteById_removesLog() = runBlocking {
        // Given
        val groceryItem = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(groceryItem)

        val log = PurchaseLogEntity(id = 0, groceryId = "SKU123", quantityPurchased = 1.0, effectivePricePerUom = 1.99)
        val insertedId = purchaseLogDao.insertPurchaseLog(log)

        // When
        purchaseLogDao.deletePurchaseLogById(insertedId)
        val loaded = purchaseLogDao.getPurchaseLogById(insertedId)

        // Then
        assertNull(loaded)
    }
}