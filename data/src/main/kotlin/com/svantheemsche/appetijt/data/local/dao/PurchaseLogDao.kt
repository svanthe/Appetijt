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

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.svantheemsche.appetijt.data.local.entity.PurchaseLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PurchaseLogDao {
    @Query("SELECT * FROM purchase_log WHERE transactionId = :transactionId")
    suspend fun getPurchaseLogById(transactionId: Long): PurchaseLogEntity?

    @Query("SELECT * FROM purchase_log WHERE groceryIdFk = :groceryIdFk ORDER BY transactionId DESC")
    fun getPurchaseLogsByGroceryId(groceryIdFk: String): Flow<List<PurchaseLogEntity>>

    @Query("SELECT * FROM purchase_log ORDER BY transactionId DESC")
    fun getAllPurchaseLogs(): Flow<List<PurchaseLogEntity>>

    @Query("SELECT skuId FROM grocery_items WHERE technicalArticleNumber = :technicalArticleNumber")
    suspend fun findSkuIdForTechnicalArticleNumber(technicalArticleNumber: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseLog(log: PurchaseLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseLogs(logs: List<PurchaseLogEntity>)

    /**
     * Inserts a purchase by resolving the natural key to the stored (retained) SKU.
     * Returns null when no grocery item has that technical article number.
     */
    @Transaction
    suspend fun insertPurchaseLogForTechnicalArticleNumber(
        technicalArticleNumber: String,
        quantityPurchased: Double,
        effectivePricePerUom: Double
    ): Long? {
        val skuId = findSkuIdForTechnicalArticleNumber(technicalArticleNumber) ?: return null
        return insertPurchaseLog(
            PurchaseLogEntity(
                groceryIdFk = skuId,
                quantityPurchased = quantityPurchased,
                effectivePricePerUom = effectivePricePerUom
            )
        )
    }

    @Query("DELETE FROM purchase_log WHERE transactionId = :transactionId")
    suspend fun deletePurchaseLogById(transactionId: Long)

    @Query(
        """
        SELECT
            COUNT(*) AS totalPurchases,
            COALESCE(SUM(quantityPurchased), 0.0) AS totalQuantity,
            COALESCE(AVG(effectivePricePerUom), 0.0) AS avgPricePerUom,
            COALESCE(
                (SELECT effectivePricePerUom FROM purchase_log
                 WHERE groceryIdFk = :groceryIdFk ORDER BY transactionId DESC LIMIT 1),
                0.0
            ) AS lastPricePerUom
        FROM purchase_log
        WHERE groceryIdFk = :groceryIdFk
        """
    )
    fun getFrequencyAggregates(groceryIdFk: String): Flow<FrequencyAggregates>

    data class FrequencyAggregates(
        val totalPurchases: Int,
        val totalQuantity: Double,
        val avgPricePerUom: Double,
        val lastPricePerUom: Double
    )
}
