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

import java.text.Normalizer
import java.util.Locale

/**
 * Shared text normalization used by ingredient parsing, category hints and
 * fuzzy grocery name matching.
 */
internal object IngredientText {
    private val DIACRITICS = Regex("\\p{M}+")
    private val APOSTROPHES = Regex("['’`]")
    private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
    private const val MAX_FUZZY_TOKEN_LENGTH = 128

    private val STOP_WORDS = setOf(
        "de", "het", "een", "en", "of", "met", "van", "voor", "per", "in", "op", "aan", "te",
        "the", "and", "with", "of"
    )

    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val withoutDiacritics = decomposed.replace(DIACRITICS, "")
        return withoutDiacritics
            .lowercase(Locale.ROOT)
            .replace(APOSTROPHES, "")
            .replace(NON_ALPHANUMERIC, " ")
            .replace(WHITESPACE, " ")
            .trim()
    }

    fun tokenize(text: String, dropStopWords: Boolean = true): List<String> {
        val folded = fold(text)
        if (folded.isEmpty()) return emptyList()
        return folded.split(' ').filter { token ->
            token.isNotEmpty() && (!dropStopWords || token !in STOP_WORDS)
        }
    }

    private val UNIT_ALIAS_PATTERN = IngredientNormalizer.UNIT_ALIASES
        .joinToString("|") { (alias, _) -> Regex.escape(alias) }

    private val ATTACHED_MEASUREMENT = Regex(
        "^\\d+(?:[.,]\\d+)?(?:x\\d+(?:[.,]\\d+)?)*(?:$UNIT_ALIAS_PATTERN)$"
    )
    private val MULTIPACK_MEASUREMENT = Regex(
        """^\d+(?:[.,]\d+)?(?:x\d+(?:[.,]\d+)?)+$"""
    )
    private val SPLIT_MULTIPACK_PREFIX = Regex(
        """^\d+(?:[.,]\d+)?[x×]$"""
    )

    private val MEASUREMENT_UNIT_TOKENS = IngredientNormalizer.UNIT_ALIASES
        .mapTo(HashSet()) { (alias, _) -> alias }

    private val UNIT_CANONICAL_BY_ALIAS = IngredientNormalizer.UNIT_ALIASES.toMap()

    /**
     * True for standalone or attached measurements such as `500`, `400g`, or
     * `2x250ml`, but not for alphanumeric product names like `7up`.
     */
    fun isMeasurementToken(token: String): Boolean =
        token.isNotEmpty() && (
            token.all(Char::isDigit) ||
                ATTACHED_MEASUREMENT.matches(token) ||
                MULTIPACK_MEASUREMENT.matches(token)
            )

    /** Drops measurement tokens and unit tokens that directly follow them. */
    fun stripMeasurementTokens(tokens: List<String>): List<String> {
        val result = ArrayList<String>(tokens.size)
        var expectsUnit = false
        for ((index, token) in tokens.withIndex()) {
            if (isMeasurementToken(token)) {
                expectsUnit = true
                continue
            }
            if (result.isNotEmpty() &&
                SPLIT_MULTIPACK_PREFIX.matches(token) &&
                isTrailingMeasurement(tokens, index + 1)
            ) {
                expectsUnit = true
                continue
            }
            if (expectsUnit && token in MEASUREMENT_UNIT_TOKENS) {
                if (isProtectedUnitCompound(token, tokens.getOrNull(index + 1))) {
                    expectsUnit = false
                    result += token
                    continue
                }
                expectsUnit = false
                continue
            }
            expectsUnit = false
            result += token
        }
        return result
    }

    private fun isTrailingMeasurement(tokens: List<String>, startIndex: Int): Boolean {
        if (startIndex >= tokens.size) return false
        var hasMeasurement = false
        for (index in startIndex until tokens.size) {
            val token = tokens[index]
            if (isMeasurementToken(token)) {
                hasMeasurement = true
            } else if (token !in MEASUREMENT_UNIT_TOKENS) {
                return false
            }
        }
        return hasMeasurement
    }

    private fun isProtectedUnitCompound(alias: String, nextToken: String?): Boolean {
        val canonicalUnit = UNIT_CANONICAL_BY_ALIAS[alias] ?: return false
        val protectedWords = IngredientNormalizer.PROTECTED_SPACED_COMPOUNDS[canonicalUnit]
            ?: return false
        return nextToken != null && nextToken in protectedWords
    }

    /**
     * Lightweight Dutch plural normalization. Stems are computed identically for
     * both query and catalog tokens, so spelling changes like `appels`/`appel`
     * still match while singular words that end in `s` remain consistent.
     */
    fun stem(token: String): String {
        if (token == "peren") return "peer"
        var value = token
        value = when {
            value.length > 4 && value.endsWith("eren") -> value.dropLast(4)
            value.length > 3 && value.endsWith("en") -> value.dropLast(2)
            value.length > 3 && value.endsWith("s") && !value.endsWith("ss") -> value.dropLast(1)
            else -> value
        }
        if (value.length > 3 && value.endsWith("ss")) {
            value = value.dropLast(1)
        }
        return value
    }

    fun tokenSimilarity(first: String, second: String): Double {
        if (first == second) return 1.0
        val a = stem(first)
        val b = stem(second)
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0

        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        if (shorter.length <= 1) return 0.0
        val maxLength = longer.length
        if (maxLength > MAX_FUZZY_TOKEN_LENGTH) return 0.0

        val levenshteinScore = 1.0 - levenshtein(a, b).toDouble() / maxLength
        val prefixScore = if (
            shorter.length >= 4 &&
            longer.startsWith(shorter) &&
            shorter.length * 10 >= longer.length * 6
        ) {
            0.85
        } else {
            0.0
        }
        val suffixScore = if (
            shorter.length >= 4 &&
            longer.endsWith(shorter) &&
            shorter.length * 10 >= longer.length * 6
        ) {
            0.85
        } else {
            0.0
        }
        return maxOf(levenshteinScore, prefixScore, suffixScore)
    }

    private fun levenshtein(first: String, second: String): Int {
        if (first == second) return 0
        if (first.isEmpty()) return second.length
        if (second.isEmpty()) return first.length
        if (first.length > second.length) return levenshtein(second, first)

        var previous = IntArray(first.length + 1) { it }
        var current = IntArray(first.length + 1)
        for (i in 1..second.length) {
            current[0] = i
            val secondChar = second[i - 1]
            for (j in 1..first.length) {
                val substitutionCost = if (first[j - 1] == secondChar) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + substitutionCost
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[first.length]
    }
}
