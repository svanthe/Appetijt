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

import com.svantheemsche.appetijt.domain.model.NormalizedIngredient

/**
 * Parses free-form recipe ingredient lines such as `500g volkoren bloem`,
 * `1,5 kg aardappelen`, `1/2 tl zout` or `2 eieren`.
 */
object IngredientNormalizer {
    private val APPROX_PREFIX = Regex(
        """^(?:ca\.?|circa|ongeveer|plusminus|±|~)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val TAN_MARKER = Regex(
        """(?i)\bTAN\b\s*[:#=\-]?\s*([A-Za-z0-9][A-Za-z0-9._-]*)"""
    )
    private val PARENTHETICAL = Regex("""\([^()]*\)""")
    private val NUMBER_AT_START = Regex(
        """^(?:(\d+)\s+(\d+)\s*/\s*(\d+)|(\d+)\s*/\s*(\d+)|(\d+)\s*([¼½¾⅓⅔⅛⅜⅝⅞⅕⅖⅗⅘⅙⅚])|(\d+(?:[.,]\d+)?)|([¼½¾⅓⅔⅛⅜⅝⅞⅕⅖⅗⅘⅙⅚]))"""
    )
    private val RANGE_SEPARATOR = Regex(
        """^(?:-|–|—|tot|à)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val HYPHENATED_WORD_PREFIX = Regex("""^[-–—]\s*\p{L}""")
    private val MULTIPACK_PREFIX = Regex("""^(\d+(?:[.,]\d+)?)\s*[x×]\s*""")

    private val WHITESPACE = Regex("""\s+""")
    private val BULLETS = setOf('-', '–', '—', '•', '*', '·')

    private val UNICODE_FRACTIONS = mapOf(
        '¼' to 0.25,
        '½' to 0.5,
        '¾' to 0.75,
        '⅓' to 1.0 / 3.0,
        '⅔' to 2.0 / 3.0,
        '⅛' to 0.125,
        '⅜' to 0.375,
        '⅝' to 0.625,
        '⅞' to 0.875,
        '⅕' to 0.2,
        '⅖' to 0.4,
        '⅗' to 0.6,
        '⅘' to 0.8,
        '⅙' to 1.0 / 6.0,
        '⅚' to 5.0 / 6.0
    )

    internal val UNIT_GROUPS = mapOf(
        "g" to listOf("g", "gr", "gram", "grams"),
        "kg" to listOf("kg", "kilo", "kilos", "kilogram", "kilograms"),
        "mg" to listOf("mg", "milligram", "milligrams"),
        "ml" to listOf("ml", "milliliter", "milliliters"),
        "cl" to listOf("cl", "centiliter", "centiliters"),
        "dl" to listOf("dl", "deciliter", "deciliters"),
        "l" to listOf("l", "lt", "liter", "liters", "litre", "litres"),
        "el" to listOf("el", "eetlepel", "eetlepels"),
        "tl" to listOf("tl", "theelepel", "theelepels", "theel"),
        "stuk" to listOf("st", "stk", "stuk", "stuks"),
        "teen" to listOf("teen", "tenen", "teentje", "teentjes"),
        "blik" to listOf("blik", "blikken", "blikje", "blikjes"),
        "pot" to listOf("pot", "potten", "potje", "potjes"),
        "bos" to listOf("bos", "bosje", "bosjes", "bundel"),
        "zak" to listOf("zak", "zakje", "zakjes", "zakken"),
        "pak" to listOf("pak", "pakje", "pakjes", "pakken"),
        "doos" to listOf("doos", "doosje", "doosjes", "dozen"),
        "snufje" to listOf("snuf", "snufje", "snufjes"),
        "mespunt" to listOf("mespunt", "mespuntje", "mespuntjes"),
        "scheut" to listOf("scheut", "scheutje", "scheutjes"),
        "handvol" to listOf("handvol", "handje"),
        "takje" to listOf("takje", "takjes"),
        "blaadje" to listOf("blaadje", "blaadjes", "blad", "bladeren"),
        "krop" to listOf("krop", "kropje", "kroppen"),
        "bol" to listOf("bol", "bolletje", "bolletjes", "bollen"),
        "plak" to listOf("plak", "plakje", "plakjes", "plakken"),
        "reep" to listOf("reep", "reepje", "reepjes", "repen"),
        "rol" to listOf("rol", "rolletje", "rollen"),
        "klontje" to listOf("klont", "klontje", "klontjes"),
        "kopje" to listOf("kopje", "kopjes", "kop"),
        "kommetje" to listOf("kommetje", "kommetjes", "kom"),
        "pluk" to listOf("pluk", "plukje"),
        "stengel" to listOf("stengel", "stengels", "steel", "stelen")
    )

    internal val UNIT_ALIASES: List<Pair<String, String>> = UNIT_GROUPS.entries
        .flatMap { (canonical, aliases) ->
            aliases.map { alias -> alias to canonical }
        }
        .sortedByDescending { (alias, _) -> alias.length }

    private val NEGATION_WORDS = setOf("niet", "geen", "zonder")

    private val QUALIFIERS = setOf(
        "volkoren", "tarwe", "spelt", "rogge",
        "wit", "witte", "bruin", "bruine", "rood", "rode", "groen", "groene", "geel", "gele",
        "zwart", "zwarte", "vers", "verse", "gedroogd", "gedroogde", "fijn", "fijne", "grof", "grove",
        "gehakte", "gesneden", "gesnipperd", "gesnipperde", "geraspt", "geraspte",
        "gezeefd", "gezeefde", "gekookt", "gekookte", "gebakken", "gestoomd", "gesmolten",
        "biologisch", "biologische", "bio", "klein", "kleine", "groot", "grote",
        "halfvol", "halfvolle", "vol", "volle", "mager", "magere", "zacht", "zachte",
        "hard", "harde", "rauw", "rauwe", "koud", "koude", "warm", "warme", "lauw", "lauwe",
        "dun", "dunne", "dik", "dikke", "jong", "jonge", "oud", "oude",
        "extra", "vierge", "puur", "pure", "natuurlijk", "natuurlijke",
        "ongezouten", "gezouten", "ongezuurd", "gezuurd", "ongezoet", "gezoet", "light",
        "diepvries", "bevroren"
    )

    fun normalize(raw: String): NormalizedIngredient? {
        if (raw.isBlank()) return null

        var text = stripLeadingBullet(raw.trim())
        val tan = TAN_MARKER.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        if (tan != null) {
            text = TAN_MARKER.replace(text, " ")
        }
        val parentheticalQualifiers = extractParentheticalQualifiers(text)
        text = stripParentheticals(text)
        text = text.replace(WHITESPACE, " ").trim()
        text = text.trim(':', '-', '–', '—', ',', ';').trim()
        if (text.isEmpty()) {
            return NormalizedIngredient(
                raw = raw,
                qualifiers = parentheticalQualifiers,
                technicalArticleNumber = tan
            )
        }

        val quantityResult = parseLeadingQuantity(text)
        val quantity = quantityResult?.quantity
        var remainder = quantityResult?.remainder ?: text

        val unitResult = parseLeadingUnit(remainder)?.takeIf { result ->
            quantityResult != null || result.remainder.isNotEmpty()
        }
        val unit = unitResult?.unit
        if (unitResult != null) {
            remainder = unitResult.remainder
        }

        val tokens = IngredientText.tokenize(remainder).let { allTokens ->
            if (quantity != null) {
                IngredientText.stripMeasurementTokens(allTokens)
            } else {
                allTokens
            }
        }
        if (tokens.isEmpty()) {
            return NormalizedIngredient(
                raw = raw,
                quantity = quantity,
                unit = unit,
                item = "",
                qualifiers = parentheticalQualifiers,
                technicalArticleNumber = tan
            )
        }

        val qualifierEntries = mutableListOf<String>()
        val coreTokens = mutableListOf<String>()
        var tokenIndex = 0
        while (tokenIndex < tokens.size) {
            val token = tokens[tokenIndex]
            val next = tokens.getOrNull(tokenIndex + 1)
            if (token in NEGATION_WORDS && next != null && next in QUALIFIERS) {
                qualifierEntries += "$token $next"
                tokenIndex += 2
            } else if (token in QUALIFIERS) {
                qualifierEntries += token
                tokenIndex++
            } else {
                coreTokens += token
                tokenIndex++
            }
        }
        val (itemTokens, finalQualifiers) = if (coreTokens.isEmpty()) {
            tokens to parentheticalQualifiers
        } else {
            coreTokens to (qualifierEntries + parentheticalQualifiers).distinct()
        }

        return NormalizedIngredient(
            raw = raw,
            quantity = quantity,
            unit = unit,
            item = itemTokens.joinToString(" "),
            qualifiers = finalQualifiers,
            technicalArticleNumber = tan
        )
    }

    internal fun stripLeadingBullet(text: String): String {
        var start = 0
        while (start < text.length && (text[start].isWhitespace() || text[start] in BULLETS)) {
            start++
        }
        return text.substring(start)
    }

    private fun stripParentheticals(text: String): String {
        var current = text
        while (true) {
            val next = PARENTHETICAL.replace(current, " ")
            if (next == current) return current
            current = next
        }
    }

    private val PARENTHETICAL_NOTE_TOKENS = setOf(
        "optioneel", "optionele", "eventueel", "eventuele", "naar", "smaak", "indien", "nodig",
        "garnering", "garnituur", "serveren", "servering", "versieren", "decoratie", "wens",
        "uitgelekt", "afgespoeld", "gespoeld", "gewassen", "geschild", "gepeld",
        "plakjes", "blokjes", "reepjes", "stukjes", "stukken", "plakken", "ringen"
    )

    private val SERVING_GARNISH_NOTE_TOKENS = setOf(
        "garneren", "garnering", "garnituur", "serveren", "servering", "versieren", "decoratie"
    )

    private fun extractParentheticalQualifiers(text: String): List<String> =
        findParentheticalContents(text)
            .flatMap { content ->
                val tokens = IngredientText.tokenize(content).filterNot { token ->
                    token.any(Char::isDigit)
                }
                val servingIndex = tokens.indexOfFirst { token -> token in SERVING_GARNISH_NOTE_TOKENS }
                val containsNote = tokens.any { token -> token in PARENTHETICAL_NOTE_TOKENS }
                when {
                    tokens.isEmpty() -> emptyList()
                    servingIndex == 0 -> emptyList()
                    content.any(Char::isDigit) || containsNote -> buildList {
                        val scopedTokens = if (servingIndex > 0) tokens.take(servingIndex) else tokens
                        for ((index, token) in scopedTokens.withIndex()) {
                            if (token in QUALIFIERS) {
                                val previous = scopedTokens.getOrNull(index - 1)
                                add(
                                    if (previous != null && previous in NEGATION_WORDS) {
                                        "$previous $token"
                                    } else {
                                        token
                                    }
                                )
                            }
                        }
                    }
                    else -> groupNegatedQualifiers(tokens)
                }
            }
            .distinct()
            .toList()

    private fun groupNegatedQualifiers(tokens: List<String>): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val next = tokens.getOrNull(index + 1)
            if (token in NEGATION_WORDS && next != null && next in QUALIFIERS) {
                result += "$token $next"
                index += 2
            } else {
                result += token
                index++
            }
        }
        return result
    }

    private fun findParentheticalContents(text: String): List<String> {
        val contents = mutableListOf<String>()
        var depth = 0
        var start = -1
        for (index in text.indices) {
            when (text[index]) {
                '(' -> {
                    if (depth == 0) start = index + 1
                    depth++
                }
                ')' -> if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        contents += text.substring(start, index)
                        start = -1
                    }
                }
            }
        }
        return contents
    }

    private fun parseLeadingQuantity(text: String): QuantityParse? {
        var current = text.trimStart()
        while (true) {
            val match = APPROX_PREFIX.find(current) ?: break
            val next = current.substring(match.range.last + 1).trimStart()
            if (next.isEmpty()) break
            current = next
        }

        val multipackMatch = MULTIPACK_PREFIX.find(current)
        if (multipackMatch != null) {
            val factor = multipackMatch.groupValues[1].replace(',', '.').toDoubleOrNull()
            val afterPrefix = current.substring(multipackMatch.range.last + 1).trimStart()
            val inner = parseLeadingQuantity(afterPrefix)
            if (factor != null && factor.isFinite() && factor > 0.0 && inner != null) {
                val total = factor * inner.quantity
                if (total.isFinite()) return QuantityParse(total, inner.remainder)
            }
            val hasSeparatorAfterMultiplier = multipackMatch.value.lastOrNull()?.isWhitespace() == true
            if (factor != null && factor.isFinite() && factor > 0.0 &&
                hasSeparatorAfterMultiplier &&
                afterPrefix.isNotEmpty() && afterPrefix.first().isLetter()
            ) {
                return QuantityParse(factor, afterPrefix)
            }
        }

        val first = parseSingleQuantity(current) ?: return null
        if (HYPHENATED_WORD_PREFIX.containsMatchIn(first.remainder)) return null
        val rangeMatch = RANGE_SEPARATOR.find(first.remainder)
        if (rangeMatch != null) {
            val afterSeparator = first.remainder.substring(rangeMatch.range.last + 1).trimStart()
            val second = parseSingleQuantity(afterSeparator)
            if (second != null) {
                // Use the lower bound for an ambiguous range and consume the upper bound
                // so it does not leak into the ingredient name.
                return QuantityParse(first.quantity, second.remainder)
            }
        }
        return QuantityParse(first.quantity, first.remainder)
    }

    private fun parseSingleQuantity(text: String): QuantityParse? {
        val match = NUMBER_AT_START.find(text) ?: return null
        val groups = match.groupValues
        val quantity = when {
            groups[1].isNotEmpty() -> {
                val whole = groups[1].toDoubleOrNull() ?: return null
                val numerator = groups[2].toDoubleOrNull() ?: return null
                val denominator = groups[3].toDoubleOrNull() ?: return null
                if (denominator == 0.0) return null
                whole + numerator / denominator
            }
            groups[4].isNotEmpty() -> {
                val numerator = groups[4].toDoubleOrNull() ?: return null
                val denominator = groups[5].toDoubleOrNull() ?: return null
                if (denominator == 0.0) return null
                numerator / denominator
            }
            groups[6].isNotEmpty() -> {
                val whole = groups[6].toDoubleOrNull() ?: return null
                val fraction = UNICODE_FRACTIONS[groups[7].single()] ?: return null
                whole + fraction
            }
            groups[8].isNotEmpty() -> {
                groups[8].replace(',', '.').toDoubleOrNull() ?: return null
            }
            groups[9].isNotEmpty() -> {
                UNICODE_FRACTIONS[groups[9].single()] ?: return null
            }
            else -> return null
        }
        if (!quantity.isFinite() || quantity < 0.0) return null
        val rawRemainder = text.substring(match.range.last + 1)
        if (rawRemainder.trimStart().startsWith('%')) return null
        if (
            rawRemainder.isNotEmpty() &&
            rawRemainder.first().isLetter() &&
            parseLeadingUnit(rawRemainder) == null
        ) {
            return null
        }
        return QuantityParse(
            quantity = quantity,
            remainder = rawRemainder.trimStart()
        )
    }

    private fun parseLeadingUnit(text: String): UnitParse? {
        if (text.isEmpty()) return null
        for ((alias, canonical) in UNIT_ALIASES) {
            if (!text.regionMatches(0, alias, 0, alias.length, ignoreCase = true)) continue
            val end = alias.length
            if (end < text.length && HYPHENATED_WORD_PREFIX.containsMatchIn(text.substring(end))) {
                continue
            }
            if (end == text.length || !text[end].isLetterOrDigit()) {
                val remainder = text.substring(end).trimStart()
                if (isProtectedSpacedCompound(canonical, remainder)) continue
                return UnitParse(
                    unit = canonical,
                    remainder = remainder
                )
            }
        }
        return null
    }

    private fun isProtectedSpacedCompound(canonicalUnit: String, remainder: String): Boolean {
        val protectedWords = PROTECTED_SPACED_COMPOUNDS[canonicalUnit] ?: return false
        return protectedWords.any { word ->
            remainder.regionMatches(0, word, 0, word.length, ignoreCase = true) &&
                (remainder.length == word.length || !remainder[word.length].isLetterOrDigit())
        }
    }

    internal val PROTECTED_SPACED_COMPOUNDS: Map<String, Set<String>> = mapOf(
        "pak" to setOf("choi")
    )

    private data class QuantityParse(val quantity: Double, val remainder: String)
    private data class UnitParse(val unit: String, val remainder: String)
}
