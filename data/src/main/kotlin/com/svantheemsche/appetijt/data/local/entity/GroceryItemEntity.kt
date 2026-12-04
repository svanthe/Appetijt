package com.svantheemsche.appetijt.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "grocery_items",
    indices = [
        Index(value = ["technicalArticleNumber"], unique = true),
        Index(value = ["mainCategory"]),
    ]
)
data class GroceryItemEntity(
    @PrimaryKey val skuId: String,
    val technicalArticleNumber: String,
    val nameShort: String,
    val mainCategory: String,
    val unitOfMeasure: String,
    val standardUnitSize: Double,
    val xtraProductId: String? = null
)