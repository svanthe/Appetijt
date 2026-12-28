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

import android.database.Cursor
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.matching.IngredientNormalizer
import com.svantheemsche.appetijt.domain.matching.RecipeGroceryMatcher
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class RecipeGroceryMatcherRepositoryImpl(
    private val groceryItemDao: GroceryItemDao,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : RecipeGroceryMatcherRepository {

    override suspend fun matchIngredient(
        rawIngredient: String,
        technicalArticleNumber: String?
    ): IngredientMatchResult {
        if (rawIngredient.length > RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH) {
            return ingredientTooLong(rawIngredient)
        }
        return bounded {
            RecipeGroceryMatcher.match(
                rawIngredient = rawIngredient,
                catalog = loadCatalog(
                    tanCandidates(rawIngredient) + listOfNotNull(technicalArticleNumber)
                ),
                technicalArticleNumber = technicalArticleNumber
            )
        }
    }

    override suspend fun matchIngredients(
        rawIngredients: List<String>
    ): List<IngredientMatchResult> {
        if (rawIngredients.isEmpty()) return emptyList()
        require(rawIngredients.size <= RecipeGroceryMatcher.MAX_BATCH_SIZE) {
            "Ingredient batch exceeds maximum of ${RecipeGroceryMatcher.MAX_BATCH_SIZE} lines"
        }
        if (rawIngredients.all { it.length > RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH || it.isBlank() }) {
            return rawIngredients.map { ingredient ->
                if (ingredient.length > RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH) {
                    ingredientTooLong(ingredient)
                } else {
                    RecipeGroceryMatcher.match(ingredient, emptyList())
                }
            }
        }
        return bounded {
            val tanCandidates = rawIngredients
                .filter { it.length <= RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH }
                .flatMap(::tanCandidates)
            val catalog = loadCatalog(tanCandidates)
            val results = ArrayList<IngredientMatchResult>(rawIngredients.size)
            for (line in rawIngredients) {
                currentCoroutineContext().ensureActive()
                results += RecipeGroceryMatcher.match(line, catalog)
            }
            results
        }
    }

    private suspend fun <T> bounded(block: suspend () -> T): T =
        MATCH_SEMAPHORE.withPermit {
            withContext(dispatcher) { block() }
        }

    private fun ingredientTooLong(rawIngredient: String): IngredientMatchResult.Manual =
        IngredientMatchResult.Manual(
            rawIngredient = IngredientLimits.truncateLine(rawIngredient),
            normalized = null,
            suggestions = emptyList(),
            reason = ManualMatchReason.INGREDIENT_TOO_LONG
        )

    private suspend fun loadCatalog(tanCandidates: List<String> = emptyList()): List<GroceryItem> {
        val catalog = groceryItemDao.getGroceryItemsForMatching(GroceryCatalogLimits.MAX_ITEMS)
            .map { entity -> entity.toDomain() }
            .toMutableList()
        val seenTans = catalog.mapTo(HashSet()) { it.technicalArticleNumber.trim().lowercase() }
        for (candidate in tanCandidates) {
            val trimmedTan = candidate.trim()
            if (trimmedTan.isEmpty()) continue
            val key = trimmedTan.lowercase()
            if (!seenTans.add(key)) continue
            val exactTanItem = groceryItemDao
                .getGroceryItemByTechnicalArticleNumberIgnoreCase(trimmedTan)
                ?.toDomain()
                ?: findTanByUnicodeIgnoreCase(trimmedTan)
                ?: continue
            catalog += exactTanItem
        }
        return catalog
    }

    private fun findTanByUnicodeIgnoreCase(requestedTan: String): GroceryItem? {
        groceryItemDao.getGroceryItemsForTanFallback().use { cursor ->
            val skuIndex = cursor.getColumnIndexOrThrow("skuId")
            val tanIndex = cursor.getColumnIndexOrThrow("technicalArticleNumber")
            val nameIndex = cursor.getColumnIndexOrThrow("nameShort")
            val categoryIndex = cursor.getColumnIndexOrThrow("mainCategory")
            val unitIndex = cursor.getColumnIndexOrThrow("unitOfMeasure")
            val sizeIndex = cursor.getColumnIndexOrThrow("standardUnitSize")
            val providerIndex = cursor.getColumnIndexOrThrow("providerProductId")
            val rawPathIndex = cursor.getColumnIndexOrThrow("rawCategoryPath")
            while (cursor.moveToNext()) {
                val storedTan = cursor.getString(tanIndex)?.trim().orEmpty()
                if (storedTan.equals(requestedTan, ignoreCase = true)) {
                    return GroceryItemEntity(
                        skuId = cursor.getString(skuIndex),
                        technicalArticleNumber = cursor.getString(tanIndex),
                        nameShort = cursor.getString(nameIndex),
                        mainCategory = cursor.getString(categoryIndex),
                        unitOfMeasure = cursor.getString(unitIndex),
                        standardUnitSize = cursor.getDouble(sizeIndex),
                        providerProductId = nullableString(cursor, providerIndex),
                        rawCategoryPath = nullableString(cursor, rawPathIndex)
                    ).toDomain()
                }
            }
        }
        return null
    }

    private fun nullableString(cursor: Cursor, index: Int): String? =
        if (cursor.isNull(index)) null else cursor.getString(index)

    private fun tanCandidates(rawIngredient: String): List<String> {
        val normalized = IngredientNormalizer.normalize(rawIngredient) ?: return emptyList()
        val candidates = mutableListOf<String>()
        normalized.technicalArticleNumber
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { candidates += it }
        if (normalized.item.isNotEmpty() && normalized.item.all(Char::isDigit)) {
            candidates += normalized.item
        }
        if (normalized.technicalArticleNumber == null && normalized.item.isEmpty()) {
            val trimmed = rawIngredient.trim()
                .trimStart { it.isWhitespace() || it in "-–—•*·" }
                .trim()
            if (trimmed.isNotEmpty() && trimmed.all(Char::isDigit)) {
                candidates += trimmed
            }
        }
        return candidates.distinct()
    }

    private fun GroceryItemEntity.toDomain(): GroceryItem {
        val normalizedName = nameShort.replace('\u0000', ' ')
        return GroceryItem(
            skuId = skuId,
            technicalArticleNumber = technicalArticleNumber,
            nameShort = IngredientLimits.truncateLine(normalizedName, MAX_GROCERY_NAME_LENGTH),
            mainCategory = mainCategory,
            unitOfMeasure = unitOfMeasure,
            standardUnitSize = standardUnitSize,
            providerProductId = providerProductId,
            rawCategoryPath = rawCategoryPath,
            // Both write and read truncation cap names at exactly this length, so a stored
            // maximum-length name is conservatively treated as potentially truncated.
            nameWasTruncated = normalizedName.length >= MAX_GROCERY_NAME_LENGTH - 1
        )
    }

    private companion object {
        // Process-wide so replacing the repository after a database import cannot
        // bypass the bound with multiple in-flight catalog scans.
        val MATCH_SEMAPHORE = Semaphore(RecipeGroceryMatcher.MAX_CONCURRENT_MATCHES)
    }
}
