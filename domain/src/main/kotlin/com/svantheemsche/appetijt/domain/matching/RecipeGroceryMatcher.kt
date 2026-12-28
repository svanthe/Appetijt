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
    const val MAX_BATCH_SIZE = IngredientLimits.MAX_BATCH_SIZE
    const val MAX_CONCURRENT_MATCHES = IngredientLimits.MAX_CONCURRENT_MATCHES

    private const val ITEM_WEIGHT = 0.85
    private const val QUALIFIER_WEIGHT = 0.15
    private const val MAX_ALTERNATIVES = 3

    private val DIGITS_ONLY = Regex("""^\d+$""")
    private val OPPOSITE_QUALIFIERS = listOf(
        "ongezouten" to "gezouten",
        "ongezoet" to "gezoet",
        "ongezuurd" to "gezuurd"
    )

    fun match(
        rawIngredient: String,
        catalog: List<GroceryItem>,
        technicalArticleNumber: String? = null
    ): IngredientMatchResult {
        if (rawIngredient.length > MAX_RECIPE_LINE_LENGTH ||
            IngredientLimits.isTruncatedLine(rawIngredient)
        ) {
            return ingredientTooLong(rawIngredient)
        }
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
        if (ingredient.raw.length > MAX_RECIPE_LINE_LENGTH ||
            IngredientLimits.isTruncatedLine(ingredient.raw)
        ) {
            return ingredientTooLong(ingredient.raw)
        }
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

        val itemTokens = IngredientText.stripMeasurementTokens(
            IngredientText.tokenize(normalizedIngredient.item)
        )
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
        val resolvedQualifiers = resolveQualifiers(
            IngredientText.stripMeasurementTokens(
                normalizedIngredient.qualifiers
                    .flatMap { qualifier -> IngredientText.tokenize(qualifier) }
            )
        )
        val qualifierTokens = resolvedQualifiers.tokens
        val excludedDescriptors = resolvedQualifiers.excludedDescriptors

        val scored = catalog.mapNotNull { item ->
            val resolvedProduct = resolveQualifiers(
                IngredientText.stripMeasurementTokens(
                    IngredientText.tokenize(item.nameShort)
                )
            )
            val productTokens = resolvedProduct.tokens
            if (excludedDescriptors.any { excluded ->
                    productTokens.any { productToken ->
                        canonicalDescriptor(productToken) == canonicalDescriptor(excluded)
                    }
                }
            ) {
                return@mapNotNull null
            }
            val score = score(itemTokens, qualifierTokens, productTokens)
            if (score > 0.0) {
                ScoredCandidate(
                    item = item,
                    score = score,
                    hasContradictoryQualifier = hasContradictoryQualifier(qualifierTokens, productTokens),
                    hasTruncatedName = item.nameWasTruncated
                )
            } else {
                null
            }
        }.sortedWith(
            compareBy<ScoredCandidate> { it.hasContradictoryQualifier }
                .thenByDescending { it.score }
                .thenBy { it.item.nameShort.length }
                .thenBy { it.item.skuId }
                .thenBy { it.item.technicalArticleNumber }
        )

        val categoryHints = IngredientCategoryMapper.resolveCategories(normalizedIngredient)
        val eligible = if (categoryHints != null) {
            scored.filter { candidate ->
                val category = candidate.item.mainCategory.trim()
                categoryHints.any { hint -> category.equals(hint, ignoreCase = true) }
            }
        } else {
            scored
        }

        val best = eligible.firstOrNull { candidate ->
            !candidate.hasContradictoryQualifier &&
                !candidate.hasTruncatedName &&
                candidate.score >= MIN_AUTO_MATCH_SCORE
        }
        if (best != null) {
            return IngredientMatchResult.Matched(
                rawIngredient = raw,
                normalized = normalizedIngredient,
                groceryItem = best.item,
                method = MatchMethod.CATEGORY_FILTERED_FUZZY,
                score = best.score,
                alternatives = eligible
                    .filter { it !== best && !it.hasContradictoryQualifier }
                    .take(MAX_ALTERNATIVES)
                    .map { it.item }
            )
        }

        return IngredientMatchResult.Manual(
            rawIngredient = raw,
            normalized = normalizedIngredient,
            suggestions = scored
                .filterNot { it.hasContradictoryQualifier }
                .take(MAX_MANUAL_SUGGESTIONS)
                .map { it.item },
            reason = ManualMatchReason.NO_CONFIDENT_MATCH
        )
    }

    fun matchAll(
        rawIngredients: List<String>,
        catalog: List<GroceryItem>
    ): List<IngredientMatchResult> {
        require(rawIngredients.size <= MAX_BATCH_SIZE) {
            "Ingredient batch exceeds maximum of $MAX_BATCH_SIZE lines"
        }
        return rawIngredients.map { match(it, catalog) }
    }

    private fun ingredientTooLong(rawIngredient: String): IngredientMatchResult.Manual =
        IngredientMatchResult.Manual(
            rawIngredient = IngredientLimits.truncateLine(rawIngredient),
            normalized = null,
            suggestions = emptyList(),
            reason = ManualMatchReason.INGREDIENT_TOO_LONG
        )

    private fun findImplicitTan(ingredient: NormalizedIngredient, explicitTan: String?): ImplicitTan? {
        if (explicitTan != null) return null
        if (DIGITS_ONLY.matches(ingredient.item)) return ImplicitTan(ingredient.item, fromBareNumber = false)
        if (ingredient.item.isEmpty() && ingredient.unit == null) {
            val raw = IngredientNormalizer.stripLeadingBullet(ingredient.raw.trim()).trim()
            if (DIGITS_ONLY.matches(raw)) return ImplicitTan(raw, fromBareNumber = true)
        }
        return null
    }

    private fun findExactTan(tan: String, catalog: List<GroceryItem>): GroceryItem? {
        return catalog
            .filter { item -> item.technicalArticleNumber.trim().equals(tan, ignoreCase = true) }
            .minWithOrNull(compareBy<GroceryItem>({ it.skuId }, { it.nameShort }))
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

    private val NEGATED_OPPOSITES: Map<String, String> = mapOf(
        "gezouten" to "ongezouten",
        "ongezouten" to "gezouten",
        "gezoet" to "ongezoet",
        "ongezoet" to "gezoet",
        "gezuurd" to "ongezuurd",
        "ongezuurd" to "gezuurd"
    )

    private data class ResolvedQualifiers(
        val tokens: List<String>,
        val excludedDescriptors: List<String>
    )

    private fun resolveQualifiers(tokens: List<String>): ResolvedQualifiers {
        val result = ArrayList<String>(tokens.size)
        val excluded = ArrayList<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token == "niet" || token == "geen" || token == "zonder") {
                val next = tokens.getOrNull(index + 1)
                if (next != null) {
                    val negatedOpposite = NEGATED_OPPOSITES[next]
                    if (negatedOpposite != null) {
                        result += negatedOpposite
                    } else {
                        excluded += next
                    }
                    index += 2
                    continue
                }
            }
            result += token
            index++
        }
        return ResolvedQualifiers(result, excluded)
    }

    private fun canonicalDescriptor(token: String): String {
        val stemmed = IngredientText.stem(token)
        return if (stemmed.length > 4 && stemmed.endsWith('e')) stemmed.dropLast(1) else stemmed
    }

    private fun hasContradictoryQualifier(
        qualifierTokens: List<String>,
        productTokens: List<String>
    ): Boolean = OPPOSITE_QUALIFIERS.any { (positive, negative) ->
        val allowsPositive = positive in qualifierTokens
        val allowsNegative = negative in qualifierTokens
        when {
            allowsPositive && !allowsNegative -> negative in productTokens
            allowsNegative && !allowsPositive -> positive in productTokens
            else -> false
        }
    }

    private data class ScoredCandidate(
        val item: GroceryItem,
        val score: Double,
        val hasContradictoryQualifier: Boolean,
        val hasTruncatedName: Boolean
    )

    private data class ImplicitTan(
        val value: String,
        val fromBareNumber: Boolean
    )
}
