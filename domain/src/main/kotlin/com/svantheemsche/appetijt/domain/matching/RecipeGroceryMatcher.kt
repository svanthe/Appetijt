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

package com.svantheemsche.appetijt.domain.matching

import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import com.svantheemsche.appetijt.domain.model.NormalizedIngredient

/**
 * Matches normalized recipe ingredients against the local grocery catalog:
 * 1. exact `technicalArticleNumber` (TAN) match,
 * 2. fuzzy name match restricted to the inferred category when known,
 * 3. manual selection with ranked suggestions as fallback.
 */
object RecipeGroceryMatcher {
    const val MIN_AUTO_MATCH_SCORE = 0.75
    const val MAX_MANUAL_SUGGESTIONS = 5
    const val MAX_RECIPE_LINE_LENGTH = IngredientLimits.MAX_RECIPE_LINE_LENGTH

    private const val ITEM_WEIGHT = 0.85
    private const val QUALIFIER_WEIGHT = 0.15
    private const val MAX_ALTERNATIVES = 3

    private val DIGITS_ONLY = Regex("""^\d+$""")

    private val CONTRADICTORY_QUALIFIER_PAIRS = listOf(
        "gezouten" to "ongezouten",
        "gezuurd" to "ongezuurd",
        "gezoet" to "ongezoet"
    )

    fun match(
        rawIngredient: String,
        catalog: List<GroceryItem>,
        technicalArticleNumber: String? = null
    ): IngredientMatchResult {
        if (isTooLong(rawIngredient)) return ingredientTooLong(rawIngredient)
        val trimmedTan = technicalArticleNumber?.trim()?.takeIf { it.isNotEmpty() }
        val normalized = IngredientNormalizer.normalize(rawIngredient)
        if (normalized == null) {
            if (trimmedTan == null) {
                return IngredientMatchResult.Manual(
                    rawIngredient = rawIngredient,
                    normalized = null,
                    suggestions = emptyList(),
                    reason = ManualMatchReason.BLANK_INGREDIENT
                )
            }
            return match(NormalizedIngredient(raw = rawIngredient), catalog, trimmedTan)
        }
        return match(normalized, catalog, trimmedTan)
    }

    fun match(
        ingredient: NormalizedIngredient,
        catalog: List<GroceryItem>,
        technicalArticleNumber: String? = null
    ): IngredientMatchResult {
        if (isTooLong(ingredient.raw)) return ingredientTooLong(ingredient.raw)
        val explicitTan = technicalArticleNumber?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveIngredient = if (explicitTan != null) {
            ingredient.copy(technicalArticleNumber = explicitTan)
        } else {
            ingredient
        }
        val raw = effectiveIngredient.raw
        val tan = effectiveIngredient.technicalArticleNumber?.trim()?.takeIf { it.isNotEmpty() }

        val tanMatch = tan?.let { findExactTan(it, catalog) }
        if (tanMatch != null) {
            return IngredientMatchResult.Matched(
                rawIngredient = raw,
                normalized = effectiveIngredient,
                groceryItem = tanMatch,
                method = MatchMethod.EXACT_TAN,
                score = 1.0
            )
        }

        val implicitTan = findImplicitTan(effectiveIngredient, tan)
        val normalizedIngredient = when {
            implicitTan == null -> effectiveIngredient
            implicitTan.fromBareNumber -> effectiveIngredient.copy(
                quantity = null,
                technicalArticleNumber = implicitTan.value
            )
            else -> effectiveIngredient.copy(technicalArticleNumber = implicitTan.value)
        }
        val implicitTanMatch = implicitTan?.let { findExactTan(it.value, catalog) }
        if (implicitTanMatch != null) {
            return IngredientMatchResult.Matched(
                rawIngredient = raw,
                normalized = normalizedIngredient,
                groceryItem = implicitTanMatch,
                method = MatchMethod.EXACT_TAN,
                score = 1.0
            )
        }

        val itemTokens = IngredientText.tokenize(normalizedIngredient.item)
            .filterNot { token -> IngredientNormalizer.isQuantityMeasurementToken(token) }
        if (itemTokens.isEmpty()) {
            return IngredientMatchResult.Manual(
                rawIngredient = raw,
                normalized = normalizedIngredient,
                suggestions = emptyList(),
                reason = if (tan != null || implicitTan != null) {
                    ManualMatchReason.TAN_NOT_FOUND
                } else {
                    ManualMatchReason.BLANK_INGREDIENT
                }
            )
        }
        val qualifierTokens = normalizedIngredient.qualifiers
            .flatMap { qualifier -> IngredientText.tokenize(qualifier) }
            .filterNot { token -> IngredientNormalizer.isQuantityMeasurementToken(token) }

        val scored = catalog.mapNotNull { item ->
            val productTokens = IngredientText.tokenize(item.nameShort)
                .filterNot { token -> IngredientNormalizer.isQuantityMeasurementToken(token) }
            if (hasContradictoryQualifier(qualifierTokens, productTokens)) return@mapNotNull null
            val score = score(itemTokens, qualifierTokens, productTokens)
            if (score > 0.0) ScoredCandidate(item, score) else null
        }.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenBy { it.item.nameShort.length }
                .thenBy { it.item.skuId }
                .thenBy { it.item.technicalArticleNumber }
        )

        val categoryHint = IngredientCategoryMapper.resolve(normalizedIngredient)
        val eligible = if (categoryHint != null) {
            scored.filter { candidate ->
                candidate.item.mainCategory.trim().equals(categoryHint, ignoreCase = true)
            }
        } else {
            scored
        }

        val best = eligible.firstOrNull()
        if (best != null && best.score >= MIN_AUTO_MATCH_SCORE) {
            return IngredientMatchResult.Matched(
                rawIngredient = raw,
                normalized = normalizedIngredient,
                groceryItem = best.item,
                method = MatchMethod.CATEGORY_FILTERED_FUZZY,
                score = best.score,
                alternatives = eligible.drop(1).take(MAX_ALTERNATIVES).map { it.item }
            )
        }

        return IngredientMatchResult.Manual(
            rawIngredient = raw,
            normalized = normalizedIngredient,
            suggestions = scored.take(MAX_MANUAL_SUGGESTIONS).map { it.item },
            reason = ManualMatchReason.NO_CONFIDENT_MATCH
        )
    }

    fun matchAll(
        rawIngredients: List<String>,
        catalog: List<GroceryItem>
    ): List<IngredientMatchResult> = rawIngredients.map { match(it, catalog) }

    private fun isTooLong(raw: String): Boolean =
        raw.length > MAX_RECIPE_LINE_LENGTH || IngredientLimits.isTruncatedLine(raw)

    private fun ingredientTooLong(raw: String): IngredientMatchResult.Manual =
        IngredientMatchResult.Manual(
            rawIngredient = IngredientLimits.truncateLine(raw),
            normalized = null,
            suggestions = emptyList(),
            reason = ManualMatchReason.INGREDIENT_TOO_LONG
        )

    private fun findImplicitTan(ingredient: NormalizedIngredient, explicitTan: String?): ImplicitTan? {
        if (explicitTan != null) return null
        if (DIGITS_ONLY.matches(ingredient.item)) return ImplicitTan(ingredient.item, fromBareNumber = false)
        if (ingredient.item.isEmpty() && ingredient.unit == null) {
            val raw = IngredientNormalizer.stripLeadingBullet(ingredient.raw).trim()
            if (DIGITS_ONLY.matches(raw)) return ImplicitTan(raw, fromBareNumber = true)
        }
        return null
    }

    private fun findExactTan(tan: String, catalog: List<GroceryItem>): GroceryItem? {
        return catalog
            .filter { item -> item.technicalArticleNumber.trim().equals(tan, ignoreCase = true) }
            .minWithOrNull(compareBy<GroceryItem>({ it.skuId }, { it.nameShort }))
    }

    private fun hasContradictoryQualifier(
        qualifierTokens: List<String>,
        productTokens: List<String>
    ): Boolean {
        val requested = normalizeNegatedDescriptors(qualifierTokens)
        val offered = normalizeNegatedDescriptors(productTokens)
        return CONTRADICTORY_QUALIFIER_PAIRS.any { (positive, negative) ->
            val permitsBoth = positive in requested && negative in requested
            !permitsBoth && (
                (positive in requested && negative in offered) ||
                    (negative in requested && positive in offered)
                )
        }
    }

    private fun normalizeNegatedDescriptors(tokens: List<String>): List<String> {
        if ("niet" !in tokens) return tokens
        val normalized = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val negated = if (token == "niet" && index + 1 < tokens.size) {
                val next = tokens[index + 1]
                val pair = CONTRADICTORY_QUALIFIER_PAIRS.firstOrNull { (positive, negative) ->
                    next == positive || next == negative
                }
                when {
                    pair == null -> null
                    next == pair.first -> pair.second
                    else -> pair.first
                }
            } else {
                null
            }
            if (negated != null) {
                normalized += negated
                index += 2
            } else {
                normalized += token
                index++
            }
        }
        return normalized
    }

    private fun score(
        itemTokens: List<String>,
        qualifierTokens: List<String>,
        productTokens: List<String>
    ): Double {
        if (itemTokens.isEmpty() || productTokens.isEmpty()) return 0.0

        val itemScore = itemTokens.sumOf { token ->
            bestTokenSimilarity(token, productTokens)
        } / itemTokens.size
        if (itemScore <= 0.0) return 0.0
        if (qualifierTokens.isEmpty()) return itemScore

        val qualifierScore = qualifierTokens.sumOf { token ->
            bestTokenSimilarity(token, productTokens)
        } / qualifierTokens.size
        return itemScore * ITEM_WEIGHT + qualifierScore * QUALIFIER_WEIGHT
    }

    private fun bestTokenSimilarity(queryToken: String, productTokens: List<String>): Double {
        var best = 0.0
        for (productToken in productTokens) {
            val similarity = IngredientText.tokenSimilarity(queryToken, productToken)
            if (similarity > best) {
                best = similarity
                if (best >= 1.0) return 1.0
            }
        }
        return best
    }

    private data class ScoredCandidate(
        val item: GroceryItem,
        val score: Double
    )

    private data class ImplicitTan(
        val value: String,
        val fromBareNumber: Boolean
    )
}
