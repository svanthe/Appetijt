package com.svantheemsche.appetijt.data.repository

import android.content.ContentResolver
import android.net.Uri
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.sync.ColruytJsonParser
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedReader
import java.io.InputStreamReader

private const val MAX_JSON_BYTES = 10 * 1024 * 1024

class GrocerySyncRepositoryImpl(
    private val groceryItemDao: GroceryItemDao,
    private val contentResolver: ContentResolver
) : GrocerySyncRepository {

    override suspend fun importFromJson(json: String): Result<SyncResult> {
        return withContext(Dispatchers.IO) {
            val jsonBytes = json.toByteArray(charset = java.nio.charset.StandardCharsets.UTF_8)
            if (jsonBytes.size > MAX_JSON_BYTES) {
                Result.failure(SyncError.IoError("JSON input exceeds maximum size of $MAX_JSON_BYTES bytes"))
            } else {
                ColruytJsonParser.parse(json).fold(
                    onSuccess = { items ->
                        try {
                            val syncResult = upsertAll(items)
                            Result.success(syncResult)
                        } catch (e: Exception) {
                            Result.failure(SyncError.DatabaseError("Failed to upsert grocery items: ${e.message}", e))
                        }
                    },
                    onFailure = { error ->
                        Result.failure(error)
                    }
                )
            }
        }
    }

    override suspend fun importFromUri(uri: Uri): Result<SyncResult> {
        return withContext(Dispatchers.IO) {
            try {
                contentResolver.openInputStream(uri)?.use { inputStream ->
                    // Read with size limit
                    val reader = BufferedReader(InputStreamReader(inputStream), 8192)
                    val json = readLimitedJson(reader, MAX_JSON_BYTES)
                    if (json == null) {
                        Result.failure(SyncError.IoError("JSON input exceeds maximum size of $MAX_JSON_BYTES bytes"))
                    } else {
                        ColruytJsonParser.parse(json).fold(
                            onSuccess = { items ->
                                try {
                                    val syncResult = upsertAll(items)
                                    Result.success(syncResult)
                                } catch (e: Exception) {
                                    Result.failure(SyncError.DatabaseError("Failed to upsert grocery items: ${e.message}", e))
                                }
                            },
                            onFailure = { error ->
                                Result.failure(error)
                            }
                        )
                    }
                } ?: Result.failure(SyncError.IoError("Could not open input stream for URI: $uri"))
            } catch (e: Exception) {
                Result.failure(SyncError.IoError("Failed to read URI: ${e.message}", e))
            }
        }
    }

    private fun readLimitedJson(reader: BufferedReader, maxBytes: Int): String? {
        val buffer = StringBuilder()
        val charBuffer = CharArray(8192)
        var totalChars = 0
        while (true) {
            val read = reader.read(charBuffer)
            if (read == -1) break
            totalChars += read
            if (totalChars > maxBytes) return null
            buffer.append(charBuffer, 0, read)
        }
        return buffer.toString()
    }

    override suspend fun upsertAll(items: List<com.svantheemsche.appetijt.domain.model.GroceryItem>): SyncResult {
        return withContext(Dispatchers.IO) {
            val entities = items.map { item ->
                GroceryItemEntity(
                    skuId = item.skuId,
                    technicalArticleNumber = item.technicalArticleNumber,
                    nameShort = item.nameShort,
                    mainCategory = item.mainCategory,
                    unitOfMeasure = item.unitOfMeasure,
                    standardUnitSize = item.standardUnitSize,
                    xtraProductId = item.xtraProductId
                )
            }
            val result = groceryItemDao.upsertAllAndCount(entities)
            SyncResult(
                inserted = result.inserted,
                updated = result.updated,
                unchanged = result.unchanged,
                conflicts = result.conflicts
            )
        }
    }
}