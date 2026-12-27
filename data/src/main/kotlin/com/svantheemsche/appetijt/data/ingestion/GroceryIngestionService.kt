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

package com.svantheemsche.appetijt.data.ingestion

import com.svantheemsche.appetijt.data.BuildConfig
import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.sync.GroceryJsonParser
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface GroceryIngestionService {
    suspend fun ingestAll(placeId: String = DEFAULT_PLACE_ID): Result<SyncResult>
    suspend fun ingestPage(
        placeId: String = DEFAULT_PLACE_ID,
        skip: Int,
        size: Int = DEFAULT_PAGE_SIZE
    ): Result<PageResult>

    companion object {
        const val DEFAULT_PLACE_ID = "924"
        const val DEFAULT_PAGE_SIZE = 50
    }
}

data class PageResult(
    val products: List<GroceryItem>,
    val totalFound: Int,
    val productsReturned: Int,
    val skipped: Int = 0
)

private data class HttpResponse(
    val code: Int,
    val body: String,
    val setCookies: List<String>,
    val bodyError: IOException? = null
)

class GroceryIngestionServiceImpl(
    private val okHttpClient: OkHttpClient,
    private val grocerySyncRepository: GrocerySyncRepository,
    private val authManager: GroceryAuthManager,
    private val apiKey: String = BuildConfig.GROCERY_API_KEY,
    private val maxAttempts: Int = 3,
    private val initialBackoffMillis: Long = 1000L,
    private val searchUrl: String = SEARCH_URL,
    private val maxPages: Int = MAX_PAGES
) : GroceryIngestionService {

    override suspend fun ingestAll(placeId: String): Result<SyncResult> {
        var skip = 0
        var inserted = 0
        var updated = 0
        var unchanged = 0
        var conflicts = 0
        var skipped = 0
        var safetyCounter = 0
        var traversalComplete = false

        while (safetyCounter++ < maxPages) {
            val pageResult = ingestPage(placeId, skip, GroceryIngestionService.DEFAULT_PAGE_SIZE)
            if (pageResult.isFailure) {
                return Result.failure(pageResult.exceptionOrNull() ?: SyncError.UnknownError("Failed to fetch page"))
            }
            val page = pageResult.getOrThrow()
            if (page.totalFound > GroceryCatalogLimits.MAX_ITEMS) {
                return Result.failure(
                    SyncError.IoError(
                        "Grocery catalog exceeds maximum of ${GroceryCatalogLimits.MAX_ITEMS} products"
                    )
                )
            }
            if (page.productsReturned == 0) {
                if (skip < page.totalFound) {
                    return Result.failure(
                        SyncError.IoError(
                            "Grocery catalog ended early at $skip of ${page.totalFound} products"
                        )
                    )
                }
                traversalComplete = true
                break
            }

            if (page.products.isNotEmpty()) {
                val syncResult = try {
                    grocerySyncRepository.upsertAll(page.products)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return Result.failure(SyncError.DatabaseError("Failed to store grocery items: ${e.message}", e))
                }

                inserted += syncResult.inserted
                updated += syncResult.updated
                unchanged += syncResult.unchanged
                conflicts += syncResult.conflicts
                skipped += syncResult.skipped
            }
            skipped += page.skipped
            Timber.d(
                "Ingested skip=$skip raw=${page.productsReturned} accepted=${page.products.size} " +
                    "skipped=${page.skipped} totalFound=${page.totalFound}"
            )

            skip += page.productsReturned
            if (skip >= page.totalFound) {
                traversalComplete = true
                break
            }
        }

        if (!traversalComplete) {
            return Result.failure(
                SyncError.IoError("Grocery catalog traversal stopped after $maxPages pages")
            )
        }

        return Result.success(
            SyncResult(
                inserted = inserted,
                updated = updated,
                unchanged = unchanged,
                conflicts = conflicts,
                skipped = skipped
            )
        )
    }

    override suspend fun ingestPage(placeId: String, skip: Int, size: Int): Result<PageResult> {
        val url = buildUrl(placeId, skip, size)
        val bodyResult = fetchPage(url)
        return bodyResult.fold(
            onSuccess = { body ->
                GroceryJsonParser.parsePage(body).fold(
                    onSuccess = { page ->
                        Result.success(
                            PageResult(
                                products = page.items,
                                totalFound = page.productsFound,
                                productsReturned = page.rawProductsReturned,
                                skipped = page.skipped
                            )
                        )
                    },
                    onFailure = { error -> Result.failure(error) }
                )
            },
            onFailure = { error -> Result.failure(error) }
        )
    }

    private fun buildUrl(placeId: String, skip: Int, size: Int) =
        searchUrl.toHttpUrl().newBuilder()
            .addQueryParameter("placeId", placeId)
            .addQueryParameter("size", size.toString())
            .addQueryParameter("sort", "relevancy desc")
            .addQueryParameter("isAvailable", "true")
            .addQueryParameter("wineMatchRequired", "false")
            .addQueryParameter("skip", skip.toString())
            .addQueryParameter("userMostBought", "true")
            .build()

    private suspend fun buildHeaders(url: HttpUrl): Headers {
        val builder = Headers.Builder()
            .add("accept", "*/*")
            .add("accept-language", "nl,en-GB;q=0.9,en;q=0.8")
            .add("origin", "https://www.colruyt.be")
            .add("referer", "https://www.colruyt.be/")
            .add("user-agent", USER_AGENT)
        if (apiKey.isNotBlank()) {
            builder.add("x-cg-apikey", apiKey)
        }
        authManager.getCookiesForUrl(url.toString())?.takeIf { it.isNotBlank() }?.let { cookies ->
            builder.add("cookie", cookies)
        }
        return builder.build()
    }

    private suspend fun fetchPage(url: HttpUrl): Result<String> {
        var lastError: IOException? = null
        for (attempt in 0 until maxAttempts) {
            // Rebuild each attempt so rotated cookies and fresh headers are sent.
            val request = Request.Builder()
                .url(url)
                .headers(buildHeaders(url))
                .get()
                .build()
            try {
                val response = executeCall(okHttpClient.newCall(request))
                val code = response.code
                if (isAuthResponseCode(code)) {
                    val detail = "HTTP $code authentication failure"
                    if (apiKey.isNotBlank()) {
                        return if (authManager.clearCookies()) {
                            Result.failure(SyncError.AuthError(detail))
                        } else {
                            Result.failure(
                                SyncError.IoError("$detail; failed to clear stored grocery session")
                            )
                        }
                    }
                    return Result.failure(
                        SyncError.IoError("$detail: grocery API key is not configured")
                    )
                }
                if (response.setCookies.isNotEmpty()) {
                    val persisted = authManager.updateCookiesFromResponse(
                        url = url.toString(),
                        setCookieHeaders = response.setCookies
                    )
                    if (!persisted) {
                        return Result.failure(
                            SyncError.IoError("Failed to persist rotated grocery session")
                        )
                    }
                }
                response.bodyError?.let { throw it }
                when {
                    code in 200..299 -> return Result.success(response.body)
                    code in 500..599 && attempt < maxAttempts - 1 -> delay(backoffMillis(attempt))
                    else -> return Result.failure(
                        SyncError.IoError(httpErrorMessage(code, response.body))
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < maxAttempts - 1) {
                    delay(backoffMillis(attempt))
                } else {
                    return Result.failure(SyncError.IoError("Network error: ${e.message}", e))
                }
            }
        }
        return Result.failure(SyncError.IoError("Network error: ${lastError?.message}", lastError))
    }

    private fun isAuthResponseCode(code: Int): Boolean =
        code == 401 || code == 403 || code in 300..399

    private fun httpErrorMessage(code: Int, body: String): String = when (code) {
        456 -> "Grocery catalog is blocking automated requests right now (HTTP 456). Please wait a while and try again."
        429 -> "Grocery catalog rate limit reached (HTTP 429). Please wait a while and try again."
        else -> {
            val detail = body.trim()
                .takeIf { text ->
                    text.isNotEmpty() &&
                        text.length <= MAX_ERROR_DETAIL_LENGTH &&
                        !text.contains('<') &&
                        text.none(Char::isISOControl)
                }
            if (detail == null) "API error: $code" else "API error: $code - $detail"
        }
    }

    private suspend fun executeCall(call: Call): HttpResponse =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            val code = it.code
                            val setCookies = it.headers("Set-Cookie")
                            // Do not consume auth-failure bodies: a truncated body must not
                            // turn an auth failure into a network error/retry.
                            var body = ""
                            var bodyError: IOException? = null
                            if (!isAuthResponseCode(code)) {
                                try {
                                    body = it.body?.string() ?: ""
                                } catch (e: IOException) {
                                    // Keep status and Set-Cookie headers so rotation still
                                    // applies before the retryable body failure.
                                    bodyError = e
                                }
                            }
                            HttpResponse(
                                code = code,
                                body = body,
                                setCookies = setCookies,
                                bodyError = bodyError
                            )
                        }
                        if (continuation.isActive) {
                            continuation.resume(result)
                        }
                    } catch (e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }
                }
            })
        }

    private fun backoffMillis(attempt: Int): Long =
        (initialBackoffMillis shl attempt).coerceAtMost(MAX_BACKOFF_MILLIS)

    companion object {
        internal const val SEARCH_URL = GroceryAuthManager.CATALOG_API_URL
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
        private const val MAX_BACKOFF_MILLIS = 30_000L
        private const val MAX_PAGES = 10_000
        private const val MAX_ERROR_DETAIL_LENGTH = 200
    }
}
