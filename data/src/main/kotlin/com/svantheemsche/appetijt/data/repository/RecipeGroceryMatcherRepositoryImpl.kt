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
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxCatalogItems: Int = GroceryCatalogLimits.MAX_ITEMS
) : RecipeGroceryMatcherRepository {

    override suspend fun matchIngredient(
        rawIngredient: String,
        technicalArticleNumber: String?
    ): IngredientMatchResult {
        if (isTooLong(rawIngredient)) {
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
        require(rawIngredients.size <= IngredientLimits.MAX_BATCH_SIZE) {
            "Ingredient batch exceeds maximum of ${IngredientLimits.MAX_BATCH_SIZE} lines"
        }
        if (rawIngredients.all { isTooLong(it) || it.isBlank() }) {
            return rawIngredients.map { ingredient ->
                if (isTooLong(ingredient)) {
                    ingredientTooLong(ingredient)
                } else {
                    RecipeGroceryMatcher.match(ingredient, emptyList())
                }
            }
        }
        return bounded {
            val tanCandidates = rawIngredients
                .filterNot(::isTooLong)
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

    private fun isTooLong(raw: String): Boolean =
        raw.length > IngredientLimits.MAX_RECIPE_LINE_LENGTH ||
            IngredientLimits.isTruncatedLine(raw)

    private fun ingredientTooLong(rawIngredient: String): IngredientMatchResult.Manual =
        IngredientMatchResult.Manual(
            rawIngredient = IngredientLimits.truncateLine(rawIngredient),
            normalized = null,
            suggestions = emptyList(),
            reason = ManualMatchReason.INGREDIENT_TOO_LONG
        )

    private suspend fun loadCatalog(tanCandidates: List<String> = emptyList()): List<GroceryItem> {
        val catalog = groceryItemDao.getGroceryItemsForMatching(maxCatalogItems)
            .map { entity -> entity.toDomain() }
            .toMutableList()
        val knownTans = catalog.mapTo(mutableListOf()) { it.technicalArticleNumber.trim() }
        val unresolved = mutableListOf<String>()
        for (candidate in tanCandidates) {
            val trimmedTan = candidate.trim()
            if (trimmedTan.isEmpty()) continue
            if (knownTans.any { it.equals(trimmedTan, ignoreCase = true) }) continue
            val exactTanItem = groceryItemDao
                .getGroceryItemByTechnicalArticleNumberIgnoreCase(trimmedTan)
                ?.toDomain()
            if (exactTanItem != null) {
                catalog += exactTanItem
                knownTans += exactTanItem.technicalArticleNumber.trim()
            } else if (unresolved.none { it.equals(trimmedTan, ignoreCase = true) }) {
                unresolved += trimmedTan
            }
        }
        if (unresolved.isNotEmpty()) {
            catalog += findTansByUnicodeIgnoreCase(unresolved)
        }
        return catalog
    }

    private suspend fun findTansByUnicodeIgnoreCase(
        requestedTans: List<String>
    ): List<GroceryItem> {
        val resolved = HashMap<String, GroceryItem>()
        groceryItemDao.getGroceryItemsForTanFallback().use { cursor ->
            val skuIndex = cursor.getColumnIndexOrThrow("skuId")
            val tanIndex = cursor.getColumnIndexOrThrow("technicalArticleNumber")
            val nameIndex = cursor.getColumnIndexOrThrow("nameShort")
            val categoryIndex = cursor.getColumnIndexOrThrow("mainCategory")
            val unitIndex = cursor.getColumnIndexOrThrow("unitOfMeasure")
            val sizeIndex = cursor.getColumnIndexOrThrow("standardUnitSize")
            val providerIndex = cursor.getColumnIndexOrThrow("providerProductId")
            val rawPathIndex = cursor.getColumnIndexOrThrow("rawCategoryPath")
            while (resolved.size < requestedTans.size && cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val storedTan = cursor.getString(tanIndex)?.trim().orEmpty()
                val matchingCandidates = requestedTans.filter { candidate ->
                    candidate !in resolved && storedTan.equals(candidate, ignoreCase = true)
                }
                if (matchingCandidates.isEmpty()) continue
                val item = GroceryItemEntity(
                    skuId = cursor.getString(skuIndex),
                    technicalArticleNumber = cursor.getString(tanIndex),
                    nameShort = cursor.getString(nameIndex),
                    mainCategory = cursor.getString(categoryIndex),
                    unitOfMeasure = cursor.getString(unitIndex),
                    standardUnitSize = cursor.getDouble(sizeIndex),
                    providerProductId = nullableString(cursor, providerIndex),
                    rawCategoryPath = nullableString(cursor, rawPathIndex)
                ).toDomain()
                for (candidate in matchingCandidates) {
                    resolved[candidate] = item
                }
            }
        }
        return requestedTans.mapNotNull { resolved[it] }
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
            if (trimmed.isNotEmpty() && trimmed.all(Char::isDigit)) {
                candidates += trimmed
            }
        }
        return candidates.distinct()
    }

    private fun GroceryItemEntity.toDomain(): GroceryItem = GroceryItem(
        skuId = skuId,
        technicalArticleNumber = technicalArticleNumber,
        nameShort = nameShort.cleanBounded(GroceryCatalogLimits.MAX_NAME_LENGTH),
        mainCategory = mainCategory.cleanBounded(GroceryCatalogLimits.MAX_CATEGORY_LENGTH),
        unitOfMeasure = unitOfMeasure.cleanBounded(GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH),
        standardUnitSize = standardUnitSize,
        providerProductId = providerProductId?.cleanBounded(
            GroceryCatalogLimits.MAX_IDENTIFIER_LENGTH
        ),
        rawCategoryPath = rawCategoryPath?.cleanBounded(
            GroceryCatalogLimits.MAX_RAW_CATEGORY_PATH_LENGTH
        )
    )

    private fun String.cleanBounded(maxLength: Int): String =
        IngredientLimits.truncateLine(replace('\u0000', ' '), maxLength)

    private companion object {
        // Process-wide so replacing the repository after a database import cannot
        // bypass the bound with multiple in-flight catalog scans.
        val MATCH_SEMAPHORE = Semaphore(IngredientLimits.MAX_CONCURRENT_MATCHES)
    }
}
