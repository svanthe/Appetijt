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
import com.svantheemsche.appetijt.domain.matching.RecipeGroceryMatcher
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.repository.RecipeGroceryMatcherRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RecipeGroceryMatcherRepositoryImpl(
    private val groceryItemDao: GroceryItemDao
) : RecipeGroceryMatcherRepository {

    override suspend fun matchIngredient(
        rawIngredient: String,
        technicalArticleNumber: String?
    ): IngredientMatchResult = withContext(Dispatchers.IO) {
        RecipeGroceryMatcher.match(
            rawIngredient = rawIngredient,
            catalog = loadCatalog(),
            technicalArticleNumber = technicalArticleNumber
        )
    }

    override suspend fun matchIngredients(
        rawIngredients: List<String>
    ): List<IngredientMatchResult> = withContext(Dispatchers.IO) {
        if (rawIngredients.isEmpty()) return@withContext emptyList()
        RecipeGroceryMatcher.matchAll(
            rawIngredients = rawIngredients,
            catalog = loadCatalog()
        )
    }

    private suspend fun loadCatalog(): List<GroceryItem> =
        groceryItemDao.getAllGroceryItemsList().map { entity -> entity.toDomain() }

    private fun GroceryItemEntity.toDomain(): GroceryItem = GroceryItem(
        skuId = skuId,
        technicalArticleNumber = technicalArticleNumber,
        nameShort = nameShort,
        mainCategory = mainCategory,
        unitOfMeasure = unitOfMeasure,
        standardUnitSize = standardUnitSize,
        providerProductId = providerProductId,
        rawCategoryPath = rawCategoryPath
    )
}
