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
import java.io.InputStreamReader

class GrocerySyncRepositoryImpl(
    private val groceryItemDao: GroceryItemDao,
    private val contentResolver: ContentResolver
) : GrocerySyncRepository {

    override suspend fun importFromJson(json: String): Result<SyncResult> {
        return withContext(Dispatchers.IO) {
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

    override suspend fun importFromUri(uri: Uri): Result<SyncResult> {
        return withContext(Dispatchers.IO) {
            try {
                contentResolver.openInputStream(uri)?.use { inputStream ->
                    val reader = InputStreamReader(inputStream)
                    ColruytJsonParser.parse(reader).fold(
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
                } ?: Result.failure(SyncError.IoError("Could not open input stream for URI: $uri"))
            } catch (e: Exception) {
                Result.failure(SyncError.IoError("Failed to read URI: ${e.message}", e))
            }
        }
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
            val (inserted, updated, unchanged) = groceryItemDao.upsertAllAndCount(entities)
            SyncResult(
                inserted = inserted,
                updated = updated,
                unchanged = unchanged
            )
        }
    }
}