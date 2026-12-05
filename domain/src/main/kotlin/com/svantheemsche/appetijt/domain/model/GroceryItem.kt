package com.svantheemsche.appetijt.domain.model

import java.time.Instant

data class GroceryItem(
    val skuId: String,
    val technicalArticleNumber: String,
    val nameShort: String,
    val mainCategory: String,
    val unitOfMeasure: String,
    val standardUnitSize: Double,
    val xtraProductId: String? = null
)

data class SyncResult(
    val inserted: Int,
    val updated: Int,
    val unchanged: Int,
    val conflicts: Int = 0,
    val timestamp: Instant = Instant.now()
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

    class DatabaseError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("DATABASE_ERROR", "Failed to sync grocery data: $details", cause)

    class UnknownError(
        val details: String,
        cause: Throwable? = null
    ) : SyncError("UNKNOWN_ERROR", "Unknown error: $details", cause)
}