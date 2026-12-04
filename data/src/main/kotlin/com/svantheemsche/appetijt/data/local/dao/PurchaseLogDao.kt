package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.svantheemsche.appetijt.data.local.entity.PurchaseLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PurchaseLogDao {
    @Query("SELECT * FROM purchase_log WHERE id = :id")
    suspend fun getPurchaseLogById(id: Long): PurchaseLogEntity?

    @Query("SELECT * FROM purchase_log WHERE groceryId = :groceryId ORDER BY id DESC")
    fun getPurchaseLogsByGroceryId(groceryId: String): Flow<List<PurchaseLogEntity>>

    @Query("SELECT * FROM purchase_log ORDER BY id DESC")
    fun getAllPurchaseLogs(): Flow<List<PurchaseLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseLog(log: PurchaseLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseLogs(logs: List<PurchaseLogEntity>)

    @Query("DELETE FROM purchase_log WHERE id = :id")
    suspend fun deletePurchaseLogById(id: Long)

    // Frequency aggregates
    @Query("""
        SELECT
            COUNT(*) as totalPurchases,
            SUM(quantityPurchased) as totalQuantity,
            AVG(effectivePricePerUom) as avgPricePerUom,
            (SELECT effectivePricePerUom FROM purchase_log WHERE groceryId = :groceryId ORDER BY id DESC LIMIT 1) as lastPricePerUom
        FROM purchase_log
        WHERE groceryId = :groceryId
    """)
    fun getFrequencyAggregates(groceryId: String): Flow<FrequencyAggregates>

    data class FrequencyAggregates(
        val totalPurchases: Int,
        val totalQuantity: Double,
        val avgPricePerUom: Double,
        val lastPricePerUom: Double
    )
}