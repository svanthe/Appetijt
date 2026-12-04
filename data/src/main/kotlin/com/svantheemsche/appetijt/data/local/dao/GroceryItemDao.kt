package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GroceryItemDao {
    @Query("SELECT * FROM grocery_items WHERE skuId = :skuId")
    suspend fun getGroceryItemBySku(skuId: String): GroceryItemEntity?

    @Query("SELECT * FROM grocery_items WHERE technicalArticleNumber = :tan")
    suspend fun getGroceryItemByTechnicalArticleNumber(tan: String): GroceryItemEntity?

    @Query("SELECT * FROM grocery_items")
    fun getAllGroceryItems(): Flow<List<GroceryItemEntity>>

    @Query("SELECT * FROM grocery_items")
    suspend fun getAllGroceryItemsList(): List<GroceryItemEntity>

    @Query("SELECT * FROM grocery_items WHERE mainCategory = :category")
    fun getGroceryItemsByCategory(category: String): Flow<List<GroceryItemEntity>>

    @Query("SELECT technicalArticleNumber FROM grocery_items")
    suspend fun getAllTechnicalArticleNumbers(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroceryItem(item: GroceryItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroceryItems(items: List<GroceryItemEntity>)

    @Transaction
    suspend fun upsertAllAndCount(items: List<GroceryItemEntity>): Pair<Int, Int> {
        val existingTans = getAllTechnicalArticleNumbers().toSet()
        var inserted = 0
        var updated = 0
        for (item in items) {
            if (existingTans.contains(item.technicalArticleNumber)) {
                updated++
            } else {
                inserted++
            }
        }
        insertGroceryItems(items)
        return Pair(inserted, updated)
    }

    @Query("UPDATE grocery_items SET nameShort = :nameShort, mainCategory = :mainCategory, unitOfMeasure = :unitOfMeasure, standardUnitSize = :standardUnitSize, xtraProductId = :xtraProductId WHERE skuId = :skuId")
    suspend fun updateGroceryItem(
        skuId: String,
        nameShort: String,
        mainCategory: String,
        unitOfMeasure: String,
        standardUnitSize: Double,
        xtraProductId: String?
    )

    suspend fun updateGroceryItem(item: GroceryItemEntity) {
        updateGroceryItem(
            skuId = item.skuId,
            nameShort = item.nameShort,
            mainCategory = item.mainCategory,
            unitOfMeasure = item.unitOfMeasure,
            standardUnitSize = item.standardUnitSize,
            xtraProductId = item.xtraProductId
        )
    }

    @Query("DELETE FROM grocery_items WHERE skuId = :skuId")
    suspend fun deleteGroceryItemBySku(skuId: String)
}