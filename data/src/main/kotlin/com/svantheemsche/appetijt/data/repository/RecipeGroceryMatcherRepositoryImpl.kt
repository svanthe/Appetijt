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

import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.matching.RecipeGroceryMatcher
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
                catalog = loadCatalog(),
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
            RecipeGroceryMatcher.matchAll(
                rawIngredients = rawIngredients,
                catalog = loadCatalog()
            )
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

    private suspend fun loadCatalog(): List<GroceryItem> =
        groceryItemDao.getAllGroceryItemsList().map { entity -> entity.toDomain() }

    private fun GroceryItemEntity.toDomain(): GroceryItem = GroceryItem(
        skuId = skuId,
        technicalArticleNumber = technicalArticleNumber,
        nameShort = IngredientLimits.truncateLine(nameShort, MAX_GROCERY_NAME_LENGTH),
        mainCategory = mainCategory,
        unitOfMeasure = unitOfMeasure,
        standardUnitSize = standardUnitSize,
        providerProductId = providerProductId,
        rawCategoryPath = rawCategoryPath,
        nameWasTruncated = nameShort.length > MAX_GROCERY_NAME_LENGTH
    )

    private companion object {
        // Process-wide so replacing the repository after a database import cannot
        // bypass the bound with multiple in-flight catalog scans.
        val MATCH_SEMAPHORE = Semaphore(RecipeGroceryMatcher.MAX_CONCURRENT_MATCHES)
    }
}
