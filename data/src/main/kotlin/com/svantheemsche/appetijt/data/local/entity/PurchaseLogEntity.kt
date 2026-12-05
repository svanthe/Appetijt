package com.svantheemsche.appetijt.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "purchase_log",
    foreignKeys = [
        ForeignKey(
            entity = GroceryItemEntity::class,
            parentColumns = ["skuId"],
            childColumns = ["groceryId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["groceryId"]),
    ]
)
data class PurchaseLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val groceryId: String,
    val quantityPurchased: Double,
    val effectivePricePerUom: Double
)