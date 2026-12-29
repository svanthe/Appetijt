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

package com.svantheemsche.appetijt.data.repository

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.sync.GroceryJsonParser
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val MAX_JSON_BYTES = 10 * 1024 * 1024

class GrocerySyncRepositoryImpl(
    private val groceryItemDao: GroceryItemDao,
    private val contentResolver: ContentResolver,
    private val maxCatalogItems: Int = GroceryCatalogLimits.MAX_ITEMS
) : GrocerySyncRepository {

    override suspend fun importFromJson(json: String): Result<SyncResult> {
        return withContext(Dispatchers.IO) {
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > MAX_JSON_BYTES) {
                return@withContext Result.failure(
                    SyncError.IoError("JSON input exceeds maximum size of $MAX_JSON_BYTES bytes")
                )
            }
            persistParsed(GroceryJsonParser.parse(json))
        }
    }

    override suspend fun importFromDocument(uri: String): Result<SyncResult> =
        withContext(Dispatchers.IO) {
            try {
                val json = readJsonFromUriCancellable(Uri.parse(uri))
                    ?: return@withContext Result.failure(
                        SyncError.IoError("JSON input exceeds maximum size of $MAX_JSON_BYTES bytes")
                    )
                persistParsed(GroceryJsonParser.parse(json))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(SyncError.IoError("Failed to read URI: ${e.message}", e))
            }
        }

    /**
     * Opens and reads the provider-backed stream on a bounded worker thread.
     * Cancellation signals the provider open and closes the descriptor/stream,
     * unblocking pending reads, and resumes the coroutine immediately. Only one
     * worker is allowed at a time so a provider that ignores cancellation cannot
     * accumulate threads across retries.
     */
    private suspend fun readJsonFromUriCancellable(uri: Uri): String? {
        if (!uriReadInProgress.compareAndSet(false, true)) {
            throw IOException("Another grocery import is still reading a URI")
        }
        return suspendCancellableCoroutine { continuation ->
            val cancelSignal = CancellationSignal()
            val descriptorRef = AtomicReference<AssetFileDescriptor?>(null)
            val streamRef = AtomicReference<InputStream?>(null)
            val worker = Thread({
                var result: String? = null
                var failure: Exception? = null
                try {
                    if (continuation.isCancelled) return@Thread
                    val descriptor = contentResolver.openAssetFileDescriptor(uri, "r", cancelSignal)
                        ?: throw IOException("Could not open input stream for URI: $uri")
                    descriptorRef.set(descriptor)
                    if (continuation.isCancelled) {
                        runCatching { descriptor.close() }
                        return@Thread
                    }
                    result = descriptor.use { afd ->
                        val stream = afd.createInputStream()
                        streamRef.set(stream)
                        if (continuation.isCancelled) {
                            runCatching { stream.close() }
                            null
                        } else {
                            stream.use { readLimitedBytes(it, MAX_JSON_BYTES) }
                        }
                    }
                } catch (e: Exception) {
                    failure = e
                } finally {
                    // Release worker resources and admission before resuming the caller
                    // so an older reader can never clear a retry's admission slot.
                    streamRef.set(null)
                    descriptorRef.set(null)
                    uriReadInProgress.set(false)
                }
                if (continuation.isActive) {
                    if (failure != null) {
                        runCatching { continuation.resumeWithException(failure) }
                    } else {
                        runCatching { continuation.resume(result) }
                    }
                }
            }, "grocery-uri-reader")
            worker.isDaemon = true
            continuation.invokeOnCancellation {
                runCatching { cancelSignal.cancel() }
                streamRef.getAndSet(null)?.let { stream -> runCatching { stream.close() } }
                descriptorRef.getAndSet(null)?.let { descriptor -> runCatching { descriptor.close() } }
            }
            try {
                worker.start()
            } catch (e: Exception) {
                uriReadInProgress.set(false)
                throw e
            }
        }
    }

    private suspend fun persistParsed(parsed: Result<List<GroceryItem>>): Result<SyncResult> {
        return parsed.fold(
            onSuccess = { items ->
                // Explicit full-catalog import size restriction; pages are capped by the DAO.
                if (items.size > maxCatalogItems) {
                    return@fold Result.failure(
                        SyncError.ParseError(
                            "Grocery catalog exceeds maximum of $maxCatalogItems products"
                        )
                    )
                }
                try {
                    Result.success(upsertAll(items))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(SyncError.DatabaseError("Failed to upsert grocery items: ${e.message}", e))
                }
            },
            onFailure = { error -> Result.failure(error) }
        )
    }

    private fun readLimitedBytes(inputStream: InputStream, maxBytes: Int): String? {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var totalBytes = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            totalBytes += read
            if (totalBytes > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return String(output.toByteArray(), StandardCharsets.UTF_8)
    }

    override suspend fun upsertAll(items: List<GroceryItem>): SyncResult {
        return withContext(Dispatchers.IO) {
            val accepted = items.filter { item ->
                val providerProductId = item.providerProductId
                item.skuId.length <= GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH &&
                    item.technicalArticleNumber.length <= GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH &&
                    (providerProductId == null ||
                        providerProductId.length <= GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH)
            }
            val entities = accepted.map { item ->
                GroceryItemEntity(
                    skuId = item.skuId,
                    technicalArticleNumber = item.technicalArticleNumber,
                    nameShort = IngredientLimits.truncateLine(
                        item.nameShort,
                        GroceryCatalogLimits.MAX_NAME_LENGTH
                    ),
                    mainCategory = IngredientLimits.truncateLine(
                        item.mainCategory,
                        GroceryCatalogLimits.MAX_CATEGORY_LENGTH
                    ),
                    unitOfMeasure = IngredientLimits.truncateLine(
                        item.unitOfMeasure,
                        GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH
                    ),
                    standardUnitSize = item.standardUnitSize,
                    providerProductId = item.providerProductId,
                    rawCategoryPath = item.rawCategoryPath?.let {
                        IngredientLimits.truncateLine(
                            it,
                            GroceryCatalogLimits.MAX_RAW_CATEGORY_PATH_LENGTH
                        )
                    }
                )
            }
            // The DAO transaction enforces the item cap across the accumulated catalog
            // while still allowing updates to existing products.
            val result = groceryItemDao.upsertAllAndCount(entities, maxCatalogItems)
            SyncResult(
                inserted = result.inserted,
                updated = result.updated,
                unchanged = result.unchanged,
                conflicts = result.conflicts,
                skipped = items.size - accepted.size
            )
        }
    }

    companion object {
        // Process-scoped admission so replacing the repository after a database import
        // cannot start a second worker while an older provider open is still blocked.
        internal val uriReadInProgress = AtomicBoolean(false)
    }
}
