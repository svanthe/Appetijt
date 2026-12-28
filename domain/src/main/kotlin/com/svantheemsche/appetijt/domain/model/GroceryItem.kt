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

package com.svantheemsche.appetijt.domain.model

import java.time.Instant

/**
 * A product in the local grocery catalog.
 * [technicalArticleNumber] is the natural key used for syncing.
 */
data class GroceryItem(
    val skuId: String,
    val technicalArticleNumber: String,
    val nameShort: String,
    val mainCategory: String,
    val unitOfMeasure: String,
    val standardUnitSize: Double,
    val providerProductId: String? = null,
    val rawCategoryPath: String? = null,
    /** True when a legacy catalog name was shortened before matching. */
    val nameWasTruncated: Boolean = false
)

data class SyncResult(
    val inserted: Int,
    val updated: Int,
    val unchanged: Int,
    val conflicts: Int = 0,
    val timestamp: Instant = Instant.now(),
    val skipped: Int = 0
) {
    val totalProcessed: Int get() = inserted + updated + unchanged + conflicts
    val totalChanged: Int get() = inserted + updated
}

sealed class SyncError(
    val code: String,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    class ParseError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("PARSE_ERROR", "Failed to parse grocery JSON: $details", cause)

    class IoError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("IO_ERROR", "Failed to read grocery data: $details", cause)

    class AuthError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("AUTH_ERROR", "Grocery session is invalid or expired: $details", cause)

    class DatabaseError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("DATABASE_ERROR", "Failed to sync grocery data: $details", cause)

    class UnknownError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("UNKNOWN_ERROR", "Unknown error: $details", cause)
}
