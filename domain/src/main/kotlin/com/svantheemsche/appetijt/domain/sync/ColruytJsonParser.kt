package com.svantheemsche.appetijt.domain.sync

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import java.io.Reader
import java.util.regex.Pattern

object ColruytJsonParser {

    private val gson = Gson()
    private val unitPattern = Pattern.compile("([\\d.,]+)\\s*([a-zA-Z]+)")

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

    fun parse(json: String): Result<List<GroceryItem>> {
        return try {
            val response = gson.fromJson(json, ColruytResponse::class.java)
            val items = response.products.map { mapToGroceryItem(it) }
            Result.success(items)
        } catch (e: JsonSyntaxException) {
            Result.failure(SyncError.ParseError("Invalid JSON format: ${e.message}", e))
        } catch (e: Exception) {
            Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
        }
    }

    fun parse(reader: Reader): Result<List<GroceryItem>> {
        return try {
            val response = gson.fromJson(reader, ColruytResponse::class.java)
            val items = response.products.map { mapToGroceryItem(it) }
            Result.success(items)
        } catch (e: JsonSyntaxException) {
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
            // Extract last part after "/" for cleaner category
            it.split("/").last().trim()
        } ?: "Overig"
    }
}