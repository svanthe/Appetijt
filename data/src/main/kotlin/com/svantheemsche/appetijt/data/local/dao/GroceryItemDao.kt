package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroceryItem(item: GroceryItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroceryItems(items: List<GroceryItemEntity>): List<Long>

    @Update
    suspend fun updateGroceryItem(item: GroceryItemEntity): Int

    @Transaction
    suspend fun upsertAllAndCount(items: List<GroceryItemEntity>): Triple<Int, Int, Int> {
        val existingBySku = getAllGroceryItemsList().associateBy { it.skuId }
        var inserted = 0
        var updated = 0
        var unchanged = 0
        
        for (item in items) {
            val existing = existingBySku[item.skuId]
            if (existing != null) {
                // Compare fields to determine if actually changed
                val isSame = existing.nameShort == item.nameShort &&
                    existing.mainCategory == item.mainCategory &&
                    existing.unitOfMeasure == item.unitOfMeasure &&
                    existing.standardUnitSize == item.standardUnitSize &&
                    existing.xtraProductId == item.xtraProductId
                
                if (isSame) {
                    unchanged++
                } else {
                    // Update existing item, preserving its skuId
                    val updatedItem = item.copy(skuId = existing.skuId)
                    updateGroceryItem(updatedItem)
                    updated++
                }
            } else {
                // Check for TAN conflict (different SKU but same TAN)
                val existingByTan = existingBySku.values.find { it.technicalArticleNumber == item.technicalArticleNumber }
                if (existingByTan != null) {
                    // TAN conflict: different SKU but same technicalArticleNumber
                    // Update the existing item with new SKU's data, keep existing SKU
                    val updatedItem = item.copy(skuId = existingByTan.skuId)
                    updateGroceryItem(updatedItem)
                    updated++
                } else {
                    // Insert new item
                    insertGroceryItem(item)
                    inserted++
                }
            }
        }
        return Triple(inserted, updated, unchanged)
    }

    @Query("DELETE FROM grocery_items WHERE skuId = :skuId")
    suspend fun deleteGroceryItemBySku(skuId: String)
}