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
        var inserted = 0
        var updated = 0
        var unchanged = 0
        
        for (item in items) {
            // Look up by SKU first (current stored row)
            val existingBySku = getGroceryItemBySku(item.skuId)
            if (existingBySku != null) {
                // Compare fields with current stored row
                val isSame = existingBySku.nameShort == item.nameShort &&
                    existingBySku.mainCategory == item.mainCategory &&
                    existingBySku.unitOfMeasure == item.unitOfMeasure &&
                    existingBySku.standardUnitSize == item.standardUnitSize &&
                    existingBySku.xtraProductId == item.xtraProductId
                
                if (isSame) {
                    unchanged++
                } else {
                    // Check if incoming TAN conflicts with another SKU
                    val incomingTan = item.technicalArticleNumber
                    val existingTan = existingBySku.technicalArticleNumber
                    if (incomingTan != existingTan) {
                        val tanOwner = getGroceryItemByTechnicalArticleNumber(incomingTan)
                        if (tanOwner != null && tanOwner.skuId != existingBySku.skuId) {
                            // TAN is owned by a different SKU - reject this update to preserve identity
                            // Keep the original TAN, only update other fields
                            val updatedItem = item.copy(
                                skuId = existingBySku.skuId,
                                technicalArticleNumber = existingTan
                            )
                            updateGroceryItem(updatedItem)
                            updated++
                        } else {
                            // Safe to update TAN
                            val updatedItem = item.copy(skuId = existingBySku.skuId)
                            updateGroceryItem(updatedItem)
                            updated++
                        }
                    } else {
                        // TAN unchanged, safe to update other fields
                        val updatedItem = item.copy(skuId = existingBySku.skuId)
                        updateGroceryItem(updatedItem)
                        updated++
                    }
                }
            } else {
                // Check for TAN conflict - lookup inside loop to see rows inserted earlier in batch
                val existingByTan = getGroceryItemByTechnicalArticleNumber(item.technicalArticleNumber)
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