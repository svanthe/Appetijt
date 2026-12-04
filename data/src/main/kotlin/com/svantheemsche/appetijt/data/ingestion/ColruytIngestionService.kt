package com.svantheemsche.appetijt.data.ingestion

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.svantheemsche.appetijt.data.repository.GrocerySyncRepositoryImpl
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.Result
import kotlin.collections.toMutableList

interface ColruytIngestionService {
    suspend fun ingestAll(branchId: String = "924"): Result<SyncResult>
    suspend fun ingestPage(branchId: String, skip: Int, size: Int): Result<PageResult>
    suspend fun ingestFrom(skip: Int, branchId: String = "924"): Result<IngestionProgress>
}

data class PageResult(
    val products: List<GroceryItem>,
    val totalFound: Int,
    val productsReturned: Int
)

data class IngestionProgress(
    val syncResult: SyncResult,
    val lastSuccessfulSkip: Int,
    val hasMore: Boolean
)

private data class ColruytResponse(
    val products: List<ColruytProduct>
)

private data class ColruytProduct(
    val technicalArticleNumber: String,
    val commercialArticleNumber: String? = null,
    val name: String? = null,
    val LongName: String? = null,
    val ShortName: String? = null,
    val content: String? = null,
    val topCategoryName: String? = null,
    val OrderUnit: String? = null,
    val price: Price? = null,
    val GTIN: List<String>? = null,
    val IsBio: Boolean? = null
)

private data class Price(
    val basicPrice: Double? = null,
    val measurementUnitPrice: Double? = null,
    val measurementUnit: String? = null
)

class ColruytIngestionServiceImpl(
    private val okHttpClient: OkHttpClient,
    private val grocerySyncRepository: GrocerySyncRepository,
    private val gson: Gson
) : ColruytIngestionService {

    private val baseUrl = "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"
    private val defaultPageSize = 50
    private val unitPattern = Pattern.compile("([\\d.,]+)\\s*([a-zA-Z]+)")

    override suspend fun ingestAll(branchId: String): Result<SyncResult> {
        val progressResult = ingestFrom(skip = 0, branchId = branchId)
        return progressResult.fold(
            onSuccess = { progress ->
                if (progress.hasMore) {
                    // Incomplete ingestion - return failure but include partial counts
                    Result.failure(SyncError.IoError(
                        "Incomplete ingestion: stopped at skip=${progress.lastSuccessfulSkip}, " +
                        "inserted=${progress.syncResult.inserted}, updated=${progress.syncResult.updated}, " +
                        "unchanged=${progress.syncResult.unchanged}. Resume from skip=${progress.lastSuccessfulSkip + defaultPageSize}"
                    ))
                } else {
                    Result.success(progress.syncResult)
                }
            },
            onFailure = { error ->
                Result.failure(error)
            }
        )
    }

    override suspend fun ingestPage(branchId: String, skip: Int, size: Int): Result<PageResult> {
        val url = "$baseUrl?placeId=$branchId&size=$size&sort=relevancy+desc&isAvailable=true&wineMatchRequired=false&skip=$skip&userMostBought=true"

        val request = Request.Builder()
            .url(url)
            .headers(buildHeaders())
            .get()
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "No response body"
                    Result.failure(SyncError.IoError("API error: ${response.code} - $errorBody"))
                } else {
                    val responseBody = response.body?.string() ?: ""
                    parseProducts(responseBody).fold(
                        onSuccess = { products: List<GroceryItem> ->
                            extractTotalFound(responseBody).fold(
                                onSuccess = { totalFound ->
                                    val productsReturned = products.size
                                    Result.success(PageResult(products, totalFound, productsReturned))
                                },
                                onFailure = { error ->
                                    Result.failure(error)
                                }
                            )
                        },
                        onFailure = { error ->
                            Result.failure(error)
                        }
                    )
                }
            }
        } catch (e: IOException) {
            Result.failure(SyncError.IoError("Network error: ${e.message}", e))
        } catch (e: Exception) {
            Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
        }
    }

    override suspend fun ingestFrom(skip: Int, branchId: String): Result<IngestionProgress> {
        var currentSkip = skip
        var totalInserted = 0
        var totalUpdated = 0
        var totalUnchanged = 0
        var hasMore = true
        var lastSuccessfulSkip = skip

        while (hasMore) {
            val pageResult = ingestPage(branchId, currentSkip, defaultPageSize)
            
            if (pageResult.isFailure) {
                // Return progress so caller can resume from lastSuccessfulSkip
                return Result.success(IngestionProgress(
                    syncResult = SyncResult(
                        inserted = totalInserted,
                        updated = totalUpdated,
                        unchanged = totalUnchanged
                    ),
                    lastSuccessfulSkip = lastSuccessfulSkip,
                    hasMore = true
                ))
            }

            val page = pageResult.getOrNull()!!
            if (page.products.isEmpty()) {
                hasMore = false
                break
            }

            // DAO's upsertAllAndCount is already @Transactional
            val syncResult: SyncResult
            try {
                syncResult = grocerySyncRepository.upsertAll(page.products)
            } catch (e: Exception) {
                // Return progress so caller can resume from lastSuccessfulSkip
                return Result.success(IngestionProgress(
                    syncResult = SyncResult(
                        inserted = totalInserted,
                        updated = totalUpdated,
                        unchanged = totalUnchanged
                    ),
                    lastSuccessfulSkip = lastSuccessfulSkip,
                    hasMore = true
                ))
            }

            totalInserted += syncResult.inserted
            totalUpdated += syncResult.updated
            totalUnchanged += syncResult.unchanged
            lastSuccessfulSkip = currentSkip

            Timber.d("Ingested page: skip=$currentSkip, got=${page.products.size}, totalFound=${page.totalFound}")

            currentSkip += defaultPageSize
            hasMore = currentSkip < page.totalFound
        }

        return Result.success(IngestionProgress(
            syncResult = SyncResult(
                inserted = totalInserted,
                updated = totalUpdated,
                unchanged = totalUnchanged
            ),
            lastSuccessfulSkip = lastSuccessfulSkip,
            hasMore = false
        ))
    }

    private fun parseProducts(json: String): Result<List<GroceryItem>> {
        return try {
            val response = gson.fromJson(json, ColruytResponse::class.java)
            val items = response.products.map { mapToGroceryItem(it) }
            Result.success(items)
        } catch (e: com.google.gson.JsonSyntaxException) {
            Result.failure(SyncError.ParseError("Invalid JSON format: ${e.message}", e))
        } catch (e: Exception) {
            Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
        }
    }

    private fun mapToGroceryItem(p: ColruytProduct): GroceryItem {
        val nameShort = p.ShortName ?: p.LongName ?: p.name ?: "Unknown"
        val category = normalizeCategory(p.topCategoryName)
        
        // Parse content for quantity AND unit (e.g., "600g" -> 600, "g")
        val (contentQty, contentUnit) = parseContent(p.content)
        // Normalize order unit as fallback (e.g., "P" -> "STK")
        val orderUom = normalizeUnitOfMeasure(p.OrderUnit)
        
        // Use content unit when available and valid, otherwise fall back to order unit
        val (finalQty, finalUom) = if (contentQty > 0 && contentUnit != "stk") {
            // Content has specific quantity/unit (e.g., 600g, 0.5l), use it
            Pair(contentQty, contentUnit.uppercase())
        } else {
            // Content is just "1 STK" or unparseable, use order unit with default qty 1
            Pair(1.0, orderUom)
        }
        
        val skuId = p.commercialArticleNumber ?: "SKU_${p.technicalArticleNumber}"
        val xtraProductId: String? = p.GTIN?.firstOrNull()

        return GroceryItem(
            skuId = skuId,
            technicalArticleNumber = p.technicalArticleNumber,
            nameShort = nameShort,
            mainCategory = category,
            unitOfMeasure = finalUom,
            standardUnitSize = finalQty,
            xtraProductId = xtraProductId
        )
    }

    private fun parseContent(content: String?): Pair<Double, String> {
        content?.let {
            val matcher = unitPattern.matcher(it.replace(",", ".").trim())
            if (matcher.matches()) {
                val value = matcher.group(1).toDoubleOrNull() ?: 1.0
                val unit = matcher.group(2).lowercase()
                return Pair(value, unit)
            }
        }
        return Pair(1.0, "stk")
    }

    private fun normalizeUnitOfMeasure(orderUnit: String?): String {
        return when (orderUnit?.uppercase()) {
            "P", "STK", "STUK", "STUKS" -> "STK"
            "KG", "K" -> "KG"
            "L", "LTR" -> "L"
            "G", "GR" -> "G"
            "ML" -> "ML"
            else -> "STK"
        }
    }

    private fun normalizeCategory(raw: String?): String {
        return raw?.let {
            it.split("/").last().trim()
        } ?: "Overig"
    }

    private fun buildHeaders(): Headers {
        val headers = Headers.Builder()
            .add("accept", "*/*")
            .add("accept-language", "nl,en-GB;q=0.9,en;q=0.8,fr;q=0.7,ru;q=0.6,de;q=0.5,it;q=0.4")
            .add("dnt", "1")
            .add("origin", "https://www.colruyt.be")
            .add("priority", "u=1, i")
            .add("referer", "https://www.colruyt.be/")
            .add("sec-ch-ua", "\"Not-A.Brand\";v=\"99\", \"Google Chrome\";v=\"157\", \"Chromium\";v=\"157\"")
            .add("sec-ch-ua-mobile", "?0")
            .add("sec-ch-ua-platform", "\"macOS\"")
            .add("sec-fetch-dest", "empty")
            .add("sec-fetch-mode", "cors")
            .add("sec-fetch-site", "same-site")
            .add("sec-gpc", "1")
            .add("user-agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36")
            .add("x-cg-apikey", "a8ylmv13-b285-4788-9e14-0f79b7ed2411")
            .build()
        return headers
    }

    private fun extractTotalFound(json: String): Result<Int> {
        return try {
            val element = JsonParser.parseString(json).asJsonObject
            if (!element.has("productsFound")) {
                Result.failure(SyncError.ParseError("Missing productsFound in response"))
            } else {
                val totalFound = element.get("productsFound").asInt
                if (totalFound < 0) {
                    Result.failure(SyncError.ParseError("Invalid productsFound: $totalFound"))
                } else {
                    Result.success(totalFound)
                }
            }
        } catch (e: Exception) {
            Result.failure(SyncError.ParseError("Failed to parse productsFound: ${e.message}", e))
        }
    }
}