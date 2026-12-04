package com.svantheemsche.appetijt.domain.sync

import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncResult

interface GrocerySyncRepository {
    suspend fun importFromJson(json: String): Result<SyncResult>
    suspend fun importFromUri(uri: android.net.Uri): Result<SyncResult>
    suspend fun upsertAll(items: List<GroceryItem>): SyncResult
}