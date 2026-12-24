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
            childColumns = ["groceryIdFk"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["groceryIdFk"])
    ]
)
data class PurchaseLogEntity(
    @PrimaryKey(autoGenerate = true) val transactionId: Long = 0,
    val groceryIdFk: String,
    val quantityPurchased: Double,
    val effectivePricePerUom: Double
)
