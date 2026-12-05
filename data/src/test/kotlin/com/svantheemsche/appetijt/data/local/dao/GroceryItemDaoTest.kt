package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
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
class GroceryItemDaoTest {

    private lateinit var database: AppetijtDatabase
    private lateinit var groceryItemDao: GroceryItemDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppetijtDatabase::class.java
        ).allowMainThreadQueries().build()
        groceryItemDao = database.groceryItemDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun groceryItemDao_insertAndGetBySku_returnsPersistedEntity() = runBlocking {
        // Given
        val item = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Volkoren Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = "X123"
        )

        // When
        groceryItemDao.insertGroceryItem(item)
        val loaded = groceryItemDao.getGroceryItemBySku("SKU123")

        // Then
        assertNotNull(loaded)
        assertEquals(item, loaded)
    }

    @Test
    fun groceryItemDao_getByNonExistentSku_returnsNull() = runBlocking {
        // When
        val loaded = groceryItemDao.getGroceryItemBySku("NONEXISTENT")

        // Then
        assertNull(loaded)
    }

    @Test
    fun groceryItemDao_getByTechnicalArticleNumber_returnsEntity() = runBlocking {
        // Given
        val item = GroceryItemEntity(
            skuId = "SKU456",
            technicalArticleNumber = "TAN789",
            nameShort = "Biologische Melk",
            mainCategory = "Zuivel",
            unitOfMeasure = "L",
            standardUnitSize = 1.0,
            xtraProductId = "X456"
        )
        groceryItemDao.insertGroceryItem(item)

        // When
        val loaded = groceryItemDao.getGroceryItemByTechnicalArticleNumber("TAN789")

        // Then
        assertNotNull(loaded)
        assertEquals("TAN789", loaded!!.technicalArticleNumber)
    }

    @Test
    fun groceryItemDao_getAll_returnsAllItems() = runBlocking {
        // Given
        val item1 = GroceryItemEntity(
            skuId = "SKU1",
            technicalArticleNumber = "TAN1",
            nameShort = "Item 1",
            mainCategory = "Cat1",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        val item2 = GroceryItemEntity(
            skuId = "SKU2",
            technicalArticleNumber = "TAN2",
            nameShort = "Item 2",
            mainCategory = "Cat2",
            unitOfMeasure = "KG",
            standardUnitSize = 0.5,
            xtraProductId = "X2"
        )
        groceryItemDao.insertGroceryItem(item1)
        groceryItemDao.insertGroceryItem(item2)

        // When
        val all = groceryItemDao.getAllGroceryItems().first()

        // Then
        assertEquals(2, all.size)
        assertTrue(all.any { it.skuId == "SKU1" })
        assertTrue(all.any { it.skuId == "SKU2" })
    }

    @Test
    fun groceryItemDao_getByCategory_returnsFilteredItems() = runBlocking {
        // Given
        val item1 = GroceryItemEntity(
            skuId = "SKU1",
            technicalArticleNumber = "TAN1",
            nameShort = "Brood",
            mainCategory = "Bakkerij",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        val item2 = GroceryItemEntity(
            skuId = "SKU2",
            technicalArticleNumber = "TAN2",
            nameShort = "Melk",
            mainCategory = "Zuivel",
            unitOfMeasure = "L",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(item1)
        groceryItemDao.insertGroceryItem(item2)

        // When
        val bakkerijItems = groceryItemDao.getGroceryItemsByCategory("Bakkerij").first()

        // Then
        assertEquals(1, bakkerijItems.size)
        assertEquals("Brood", bakkerijItems[0].nameShort)
    }

    @Test
    fun groceryItemDao_updateItem_updatesExisting() = runBlocking {
        // Given
        val item = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "Old Name",
            mainCategory = "Cat",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(item)

        // When
        val updated = item.copy(nameShort = "New Name", xtraProductId = "X999")
        groceryItemDao.updateGroceryItem(updated)
        val loaded = groceryItemDao.getGroceryItemBySku("SKU123")

        // Then
        assertNotNull(loaded)
        assertEquals("New Name", loaded!!.nameShort)
        assertEquals("X999", loaded.xtraProductId)
    }

    @Test
    fun groceryItemDao_deleteBySku_removesItem() = runBlocking {
        // Given
        val item = GroceryItemEntity(
            skuId = "SKU123",
            technicalArticleNumber = "TAN123",
            nameShort = "To Delete",
            mainCategory = "Cat",
            unitOfMeasure = "STK",
            standardUnitSize = 1.0,
            xtraProductId = null
        )
        groceryItemDao.insertGroceryItem(item)

        // When
        groceryItemDao.deleteGroceryItemBySku("SKU123")
        val loaded = groceryItemDao.getGroceryItemBySku("SKU123")

        // Then
        assertNull(loaded)
    }
}