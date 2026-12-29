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

import android.database.Cursor
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import kotlinx.coroutines.flow.Flow

@Dao
interface GroceryItemDao {
    @Query("SELECT * FROM grocery_items WHERE skuId = :skuId")
    suspend fun getGroceryItemBySku(skuId: String): GroceryItemEntity?

    @Query("SELECT * FROM grocery_items WHERE technicalArticleNumber = :technicalArticleNumber")
    suspend fun getGroceryItemByTechnicalArticleNumber(technicalArticleNumber: String): GroceryItemEntity?

    @Query(
        "SELECT skuId, technicalArticleNumber, " +
            "CAST(substr(CAST(nameShort AS BLOB), 1, 2048) AS TEXT) AS nameShort, " +
            "CAST(substr(CAST(mainCategory AS BLOB), 1, 512) AS TEXT) AS mainCategory, " +
            "CAST(substr(CAST(unitOfMeasure AS BLOB), 1, 512) AS TEXT) AS unitOfMeasure, standardUnitSize, " +
            "CAST(substr(CAST(providerProductId AS BLOB), 1, 512) AS TEXT) AS providerProductId, " +
            "CAST(substr(CAST(rawCategoryPath AS BLOB), 1, 2048) AS TEXT) AS rawCategoryPath " +
            "FROM grocery_items " +
            "WHERE LENGTH(CAST(skuId AS BLOB)) <= 512 " +
            "AND LENGTH(CAST(technicalArticleNumber AS BLOB)) <= 512 " +
            "AND TRIM(technicalArticleNumber, ' ' || CHAR(9) || CHAR(10) || CHAR(11) || " +
            "CHAR(12) || CHAR(13)) = :technicalArticleNumber COLLATE NOCASE " +
            "ORDER BY skuId ASC, nameShort ASC LIMIT 1"
    )
    suspend fun getGroceryItemByTechnicalArticleNumberIgnoreCase(
        technicalArticleNumber: String
    ): GroceryItemEntity?

    @Query("SELECT * FROM grocery_items")
    fun getAllGroceryItems(): Flow<List<GroceryItemEntity>>

    @Query("SELECT * FROM grocery_items")
    suspend fun getAllGroceryItemsList(): List<GroceryItemEntity>

    // Bounded column projection keeps restored/legacy oversized text values from
    // being materialized on the Match path before the repository can truncate them.
    // BLOB substr preserves text after embedded NUL characters before CAST AS TEXT.
    // Identifier byte caps equal GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH (128)
    // characters of at most 4 UTF-8 bytes each; text byte caps use 4 bytes per char.
    @Query(
        "SELECT skuId, technicalArticleNumber, " +
            "CAST(substr(CAST(nameShort AS BLOB), 1, 2048) AS TEXT) AS nameShort, " +
            "CAST(substr(CAST(mainCategory AS BLOB), 1, 512) AS TEXT) AS mainCategory, " +
            "CAST(substr(CAST(unitOfMeasure AS BLOB), 1, 512) AS TEXT) AS unitOfMeasure, standardUnitSize, " +
            "CAST(substr(CAST(providerProductId AS BLOB), 1, 512) AS TEXT) AS providerProductId, " +
            "CAST(substr(CAST(rawCategoryPath AS BLOB), 1, 2048) AS TEXT) AS rawCategoryPath " +
            "FROM grocery_items " +
            "WHERE LENGTH(CAST(skuId AS BLOB)) <= 512 " +
            "AND LENGTH(CAST(technicalArticleNumber AS BLOB)) <= 512 " +
            "ORDER BY skuId ASC LIMIT :limit"
    )
    suspend fun getGroceryItemsForMatching(limit: Int): List<GroceryItemEntity>

    @Query(
        "SELECT skuId, technicalArticleNumber, " +
            "CAST(substr(CAST(nameShort AS BLOB), 1, 2048) AS TEXT) AS nameShort, " +
            "CAST(substr(CAST(mainCategory AS BLOB), 1, 512) AS TEXT) AS mainCategory, " +
            "CAST(substr(CAST(unitOfMeasure AS BLOB), 1, 512) AS TEXT) AS unitOfMeasure, standardUnitSize, " +
            "CAST(substr(CAST(providerProductId AS BLOB), 1, 512) AS TEXT) AS providerProductId, " +
            "CAST(substr(CAST(rawCategoryPath AS BLOB), 1, 2048) AS TEXT) AS rawCategoryPath " +
            "FROM grocery_items " +
            "WHERE LENGTH(CAST(skuId AS BLOB)) <= 512 " +
            "AND LENGTH(CAST(technicalArticleNumber AS BLOB)) <= 512 " +
            "ORDER BY skuId ASC, nameShort ASC"
    )
    fun getGroceryItemsForTanFallback(): Cursor

    @Query("SELECT COUNT(*) FROM grocery_items")
    suspend fun countGroceryItems(): Int

    @Query("SELECT * FROM grocery_items WHERE mainCategory = :category")
    fun getGroceryItemsByCategory(category: String): Flow<List<GroceryItemEntity>>

    @Query("SELECT * FROM grocery_items WHERE nameShort LIKE '%' || :query || '%' ORDER BY nameShort")
    fun searchGroceryItems(query: String): Flow<List<GroceryItemEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroceryItem(item: GroceryItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroceryItems(items: List<GroceryItemEntity>): List<Long>

    @Update
    suspend fun updateGroceryItem(item: GroceryItemEntity): Int

    @Query("DELETE FROM grocery_items WHERE skuId = :skuId")
    suspend fun deleteGroceryItemBySku(skuId: String)

    data class UpsertResult(
        val inserted: Int,
        val updated: Int,
        val unchanged: Int,
        val conflicts: Int
    )

    /**
     * Upserts items using technicalArticleNumber as the natural key.
     * Preserves the existing primary key so purchase log foreign keys remain valid.
     */
    @Transaction
    suspend fun upsertAllAndCount(
        items: List<GroceryItemEntity>,
        maxItems: Int = GroceryCatalogLimits.MAX_ITEMS
    ): UpsertResult {
        var inserted = 0
        var updated = 0
        var unchanged = 0
        var conflicts = 0
        var catalogSize = countGroceryItems()

        for (item in items) {
            if (item.skuId.isBlank() || item.technicalArticleNumber.isBlank()) {
                conflicts++
                continue
            }

            val existingByTan = getGroceryItemByTechnicalArticleNumber(item.technicalArticleNumber)
            if (existingByTan != null) {
                val normalized = item.copy(skuId = existingByTan.skuId)
                if (normalized == existingByTan) {
                    unchanged++
                } else {
                    updateGroceryItem(normalized)
                    updated++
                }
            } else {
                val existingBySku = getGroceryItemBySku(item.skuId)
                if (existingBySku != null) {
                    // Incoming SKU already belongs to a different technical article number.
                    conflicts++
                } else if (catalogSize >= maxItems) {
                    conflicts++
                } else {
                    val rowId = insertGroceryItem(item)
                    if (rowId == -1L) {
                        conflicts++
                    } else {
                        inserted++
                        catalogSize++
                    }
                }
            }
        }
        return UpsertResult(inserted, updated, unchanged, conflicts)
    }
}
