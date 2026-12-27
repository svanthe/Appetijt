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

package com.svantheemsche.appetijt.domain.sync

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import java.io.Reader
import java.math.BigDecimal

/**
 * Parses the nested `products` array returned by grocery product APIs.
 */
object GroceryJsonParser {

    private val multiplierPattern = Regex("""^(\d+(?:[.,]\d+)?)\s*[x×]\s*+(.+)$""")
    private val unitPattern = Regex("""^(\d+(?:[.,]\d+)?)\s*([a-zA-Z]+)$""")
    private const val MAX_CONTENT_MULTIPLIERS = 16

    data class GroceryPage(
        val items: List<GroceryItem>,
        val productsFound: Int,
        val rawProductsReturned: Int,
        val skipped: Int
    )

    fun parse(json: String): Result<List<GroceryItem>> = try {
        Result.success(parseProducts(JsonParser.parseString(json)))
    } catch (e: JsonSyntaxException) {
        Result.failure(SyncError.ParseError("Invalid JSON format: ${e.message}", e))
    } catch (e: SyncError) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
    }

    fun parse(reader: Reader): Result<List<GroceryItem>> = try {
        Result.success(parseProducts(JsonParser.parseReader(reader)))
    } catch (e: JsonSyntaxException) {
        Result.failure(SyncError.ParseError("Invalid JSON format: ${e.message}", e))
    } catch (e: SyncError) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
    }

    /**
     * Parses a paginated API response, including the `productsFound` total used
     * to decide whether another page needs to be fetched.
     *
     * Invalid product entries are skipped individually so one malformed product
     * cannot block catalog pagination. [GroceryPage.rawProductsReturned] preserves
     * the remote page size so callers advance `skip` correctly.
     */
    fun parsePage(json: String): Result<GroceryPage> = try {
        val root = JsonParser.parseString(json)
        val rootObject = root as? JsonObject
            ?: throw SyncError.ParseError("Expected a JSON object at the root")
        val products = rootObject.get("products") as? JsonArray
            ?: throw SyncError.ParseError("Missing 'products' array")
        if (products.size() > GroceryCatalogLimits.MAX_ITEMS) {
            throw SyncError.ParseError(
                "Grocery catalog exceeds maximum of ${GroceryCatalogLimits.MAX_ITEMS} products"
            )
        }
        var skipped = 0
        val items = products.mapNotNull { element ->
            val obj = element as? JsonObject
            if (obj == null) {
                skipped++
                null
            } else {
                try {
                    mapToGroceryItem(obj)
                } catch (e: SyncError.ParseError) {
                    skipped++
                    null
                }
            }
        }
        val productsFound = rootObject.parseIntStrict("productsFound")
        Result.success(
            GroceryPage(
                items = items,
                productsFound = productsFound,
                rawProductsReturned = products.size(),
                skipped = skipped
            )
        )
    } catch (e: JsonSyntaxException) {
        Result.failure(SyncError.ParseError("Invalid JSON format: ${e.message}", e))
    } catch (e: SyncError) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(SyncError.UnknownError("Unexpected error: ${e.message}", e))
    }

    private fun parseProducts(root: JsonElement): List<GroceryItem> {
        val rootObject = root as? JsonObject
            ?: throw SyncError.ParseError("Expected a JSON object at the root")
        val products = rootObject.get("products") as? JsonArray
            ?: throw SyncError.ParseError("Missing 'products' array")
        return products.map { element ->
            val obj = element as? JsonObject
                ?: throw SyncError.ParseError("Product entry is not a JSON object")
            mapToGroceryItem(obj)
        }
    }

    private fun mapToGroceryItem(obj: JsonObject): GroceryItem {
        val technicalArticleNumber = obj.stringOrNull("technicalArticleNumber")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw SyncError.ParseError("Product is missing technicalArticleNumber")
        val skuId = obj.stringOrNull("commercialArticleNumber")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "SKU_$technicalArticleNumber"
        val nameShort = listOf("ShortName", "LongName", "name")
            .firstNotNullOfOrNull { key ->
                obj.stringOrNull(key)?.trim()?.takeIf { it.isNotBlank() }
            }
            ?: "Unknown"
        val rawCategoryPath = obj.stringOrNull("topCategoryName")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val category = CategoryNormalizer.normalize(rawCategoryPath)
        val orderUom = normalizeUnitOfMeasure(obj.stringOrNull("OrderUnit"))
        val (quantity, unit) = normalizeContent(obj.stringOrNull("content"))
            ?: (1.0 to orderUom)
        val providerProductId = (obj.get("GTIN") as? JsonArray)
            ?.mapNotNull { if (it.isJsonPrimitive) it.asString.takeIf(String::isNotBlank) else null }
            ?.firstOrNull()

        return GroceryItem(
            skuId = skuId,
            technicalArticleNumber = technicalArticleNumber,
            nameShort = nameShort,
            mainCategory = category,
            unitOfMeasure = unit,
            standardUnitSize = quantity,
            providerProductId = providerProductId,
            rawCategoryPath = rawCategoryPath
        )
    }

    /**
     * Parses content strings such as "600g", "±1kg", "1,5 L" or "6x1L".
     * Returns null when the content is missing or cannot be interpreted.
     */
    fun parseContent(content: String?): Pair<Double, String>? {
        val normalized = content?.replace(",", ".")?.replace("±", "")?.trim()
        if (normalized.isNullOrBlank()) return null
        var cleaned: String = normalized

        var multiplier = 1.0
        var multiplierCount = 0
        while (true) {
            val multiplierMatch = multiplierPattern.matchEntire(cleaned) ?: break
            if (++multiplierCount > MAX_CONTENT_MULTIPLIERS) return null
            val factor = multiplierMatch.groupValues[1].toDoubleOrNull() ?: return null
            multiplier *= factor
            if (!multiplier.isFinite()) return null
            cleaned = multiplierMatch.groupValues[2].trim()
            if (cleaned.isEmpty()) return null
        }

        val unitMatch = unitPattern.matchEntire(cleaned) ?: return null
        val value = unitMatch.groupValues[1].toDoubleOrNull() ?: return null
        val totalValue = multiplier * value
        if (!totalValue.isFinite()) return null
        return Pair(totalValue, unitMatch.groupValues[2].lowercase())
    }

    private fun normalizeContent(content: String?): Pair<Double, String>? {
        val (quantity, rawUnit) = parseContent(content) ?: return null
        return when (rawUnit.lowercase()) {
            "g", "gr", "gram", "grams" -> quantity to "G"
            "kg" -> quantity to "KG"
            "l", "ltr", "liter", "litre" -> quantity to "L"
            "ml" -> quantity to "ML"
            "cl" -> {
                val converted = quantity * 10.0
                if (converted.isFinite()) converted to "ML" else null
            }
            "dl" -> {
                val converted = quantity * 100.0
                if (converted.isFinite()) converted to "ML" else null
            }
            "p", "stk", "stuk", "stuks" -> quantity to "STK"
            else -> null
        }
    }

    fun normalizeUnitOfMeasure(orderUnit: String?): String =
        when (orderUnit?.trim()?.uppercase()) {
            "P", "STK", "STUK", "STUKS" -> "STK"
            "KG", "K" -> "KG"
            "L", "LTR" -> "L"
            "G", "GR" -> "G"
            "ML" -> "ML"
            else -> "STK"
        }

    fun normalizeCategory(raw: String?): String = CategoryNormalizer.normalize(raw)

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return element.asString
    }

    private fun JsonObject.parseIntStrict(name: String): Int {
        val element = get(name)
            ?: throw SyncError.ParseError("Missing $name in response")
        if (element.isJsonNull || !element.isJsonPrimitive) {
            throw SyncError.ParseError("Invalid $name: expected an integer")
        }
        val primitive = element.asJsonPrimitive
        if (!primitive.isNumber) {
            throw SyncError.ParseError("Invalid $name: ${primitive.asString}")
        }
        val raw = primitive.asString
        val number = try {
            BigDecimal(raw)
        } catch (e: NumberFormatException) {
            throw SyncError.ParseError("Invalid $name: $raw", e)
        }
        val value = try {
            number.intValueExact()
        } catch (e: ArithmeticException) {
            throw SyncError.ParseError("Invalid $name: $raw", e)
        }
        if (value < 0) {
            throw SyncError.ParseError("Invalid $name: $raw")
        }
        return value
    }
}
