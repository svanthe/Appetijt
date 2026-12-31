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

    private val DESCRIPTOR_ALIASES = mapOf(
        "diepvries" to "bevroren",
        "grove" to "grof",
        "pure" to "puur"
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
        val requestedTokens = normalizeNegatedDescriptors(qualifierTokens)
        val requestedDescriptors = requestedTokens.map(::canonicalDescriptor).toSet()
        val requestedNegativePhrases = unsupportedNegatedPhrases(qualifierTokens)
            .map { phrase -> phrase.map(::canonicalDescriptor) }
            .filterNot { phrase -> phrase[1] in requestedDescriptors }
        val blockedNegatedTokens = requestedNegativePhrases
            .map { phrase -> phrase[1] }

        val scored = catalog.mapNotNull { item ->
            val productTokens = IngredientText.tokenize(item.nameShort)
                .filterNot { token -> IngredientNormalizer.isQuantityMeasurementToken(token) }
            val offeredTokens = normalizeNegatedDescriptors(productTokens)
            val offeredDescriptors = offeredTokens.map(::canonicalDescriptor).toSet()
            if (blockedNegatedTokens.any { it in offeredDescriptors }) return@mapNotNull null
            if (hasContradictoryQualifier(requestedTokens, offeredTokens)) return@mapNotNull null
            val score = score(
                itemTokens,
                requestedTokens,
                requestedNegativePhrases,
                productTokens,
                offeredTokens
            )
            if (score > 0.0) ScoredCandidate(item, score) else null
        }.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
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

    fun extractTanCandidates(rawIngredient: String): List<String> {
        val normalized = IngredientNormalizer.normalize(rawIngredient) ?: return emptyList()
        val candidates = mutableListOf<String>()
        normalized.technicalArticleNumber
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { candidates += it }
        if (normalized.item.isNotEmpty() && DIGITS_ONLY.matches(normalized.item)) {
            candidates += normalized.item
        }
        if (normalized.technicalArticleNumber == null && normalized.item.isEmpty()) {
            val stripped = IngredientNormalizer.stripLeadingBullet(rawIngredient.trim())
            if (stripped.isNotEmpty() && DIGITS_ONLY.matches(stripped)) {
                candidates += stripped
            }
        }
        return candidates.distinct()
    }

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
        requested: List<String>,
        offered: List<String>
    ): Boolean = CONTRADICTORY_QUALIFIER_PAIRS.any { (positive, negative) ->
        val permitsBoth = positive in requested && negative in requested
        !permitsBoth && (
            (positive in requested && negative in offered) ||
                (negative in requested && positive in offered)
            )
    }

    private fun canonicalDescriptor(token: String): String {
        DESCRIPTOR_ALIASES[token]?.let { return it }
        return if (token.length > 3 && token.endsWith("e")) token.dropLast(1) else token
    }

    private fun normalizeNegatedDescriptors(tokens: List<String>): List<String> {
        if ("niet" !in tokens) return tokens
        val normalized = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token == "niet" && index + 1 < tokens.size) {
                val next = tokens[index + 1]
                val pair = CONTRADICTORY_QUALIFIER_PAIRS.firstOrNull { (positive, negative) ->
                    next == positive || next == negative
                }
                if (pair != null) {
                    normalized += if (next == pair.first) pair.second else pair.first
                }
                index += 2
            } else {
                normalized += token
                index++
            }
        }
        return normalized
    }

    private fun unsupportedNegatedPhrases(tokens: List<String>): List<List<String>> {
        val result = mutableListOf<List<String>>()
        var index = 0
        while (index < tokens.size) {
            if (tokens[index] == "niet" && index + 1 < tokens.size) {
                val next = tokens[index + 1]
                val isSupported = CONTRADICTORY_QUALIFIER_PAIRS.any { (positive, negative) ->
                    next == positive || next == negative
                }
                if (!isSupported) result += listOf(tokens[index], next)
                index += 2
            } else {
                index++
            }
        }
        return result
    }

    private fun score(
        itemTokens: List<String>,
        qualifierTokens: List<String>,
        negativePhrases: List<List<String>>,
        productTokens: List<String>,
        qualifierProductTokens: List<String>
    ): Double {
        if (itemTokens.isEmpty() || productTokens.isEmpty()) return 0.0

        val itemScore = itemTokens.sumOf { token ->
            bestTokenSimilarity(token, productTokens)
        } / itemTokens.size
        if (itemScore <= 0.0) return 0.0
        if (qualifierTokens.isEmpty() && negativePhrases.isEmpty()) return itemScore
        if (qualifierTokens.isNotEmpty() && qualifierProductTokens.isEmpty()) return 0.0

        var qualifierTotal = 0.0
        var qualifierCount = 0
        for (token in qualifierTokens) {
            qualifierTotal += bestTokenSimilarity(token, qualifierProductTokens)
            qualifierCount++
        }
        val canonicalProductTokens = productTokens.map(::canonicalDescriptor)
        for (phrase in negativePhrases) {
            if (containsPhrase(canonicalProductTokens, phrase)) qualifierTotal += 1.0
            qualifierCount++
        }
        val qualifierScore = qualifierTotal / qualifierCount
        return itemScore * ITEM_WEIGHT + qualifierScore * QUALIFIER_WEIGHT
    }

    private fun containsPhrase(tokens: List<String>, phrase: List<String>): Boolean =
        phrase.isNotEmpty() && tokens.windowed(phrase.size).any { window -> window == phrase }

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
