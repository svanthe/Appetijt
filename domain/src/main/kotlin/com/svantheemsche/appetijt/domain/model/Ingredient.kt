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

package com.svantheemsche.appetijt.domain.model

/**
 * Parsed and normalized recipe ingredient line.
 *
 * [item] contains the base ingredient name; descriptive qualifiers (for example
 * `volkoren` in `500g volkoren bloem`) are kept separately in [qualifiers] so
 * matching can still prefer the exact variant.
 */
data class NormalizedIngredient(
    val raw: String,
    val quantity: Double? = null,
    val unit: String? = null,
    val item: String = "",
    val qualifiers: List<String> = emptyList(),
    val technicalArticleNumber: String? = null
)

enum class MatchMethod {
    EXACT_TAN,
    CATEGORY_FILTERED_FUZZY,
    MANUAL
}

enum class ManualMatchReason {
    BLANK_INGREDIENT,
    INGREDIENT_TOO_LONG,
    TAN_NOT_FOUND,
    NO_CONFIDENT_MATCH
}

sealed class IngredientMatchResult {
    abstract val rawIngredient: String
    abstract val normalized: NormalizedIngredient?

    data class Matched(
        override val rawIngredient: String,
        override val normalized: NormalizedIngredient,
        val groceryItem: GroceryItem,
        val method: MatchMethod,
        val score: Double,
        val alternatives: List<GroceryItem> = emptyList()
    ) : IngredientMatchResult()

    data class Manual(
        override val rawIngredient: String,
        override val normalized: NormalizedIngredient?,
        val suggestions: List<GroceryItem> = emptyList(),
        val reason: ManualMatchReason
    ) : IngredientMatchResult()
}
