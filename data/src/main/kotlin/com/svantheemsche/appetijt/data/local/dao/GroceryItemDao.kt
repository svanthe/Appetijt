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
    suspend fun upsertAllAndCount(items: List<GroceryItemEntity>): Pair<Int, Int> {
        val existingByTan = getAllGroceryItemsList().associateBy { it.technicalArticleNumber }
        var inserted = 0
        var updated = 0
        
        for (item in items) {
            val existing = existingByTan[item.technicalArticleNumber]
            if (existing != null) {
                // Update existing item, preserving its skuId (and thus FK relationships)
                val updatedItem = item.copy(skuId = existing.skuId)
                updateGroceryItem(updatedItem)
                updated++
            } else {
                // Insert new item
                insertGroceryItem(item)
                inserted++
            }
        }
        return Pair(inserted, updated)
    }

    @Query("DELETE FROM grocery_items WHERE skuId = :skuId")
    suspend fun deleteGroceryItemBySku(skuId: String)
}