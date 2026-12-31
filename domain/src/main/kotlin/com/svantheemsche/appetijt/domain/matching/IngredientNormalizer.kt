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
    private val FRESHLY_DRIED_MODIFIER = Regex("""\bvers(?:e)? (?=gedroogd(?:e)?\b)""")
    private val INSTRUCTION_PREFIX_TOKENS = setOf(
        "op", "over", "in", "onder", "door", "met", "tegen", "naar", "voor", "als", "ter"
    )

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

    private val UNIT_GROUPS = mapOf(
        "g" to listOf("g", "gr", "gram", "grams"),
        "kg" to listOf("kg", "kilo", "kilos", "kilogram"),
        "mg" to listOf("mg", "milligram"),
        "ml" to listOf("ml", "milliliter"),
        "cl" to listOf("cl", "centiliter"),
        "dl" to listOf("dl", "deciliter"),
        "l" to listOf("l", "lt", "liter", "liters", "litre"),
        "cm" to listOf("cm"),
        "mm" to listOf("mm"),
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

    private val UNIT_ALIASES: List<Pair<String, String>> = UNIT_GROUPS.entries
        .flatMap { (canonical, aliases) ->
            aliases.map { alias -> alias to canonical }
        }
        .sortedByDescending { (alias, _) -> alias.length }

    private val SPACED_UNIT_COMPOUNDS = listOf("pak choi")
    private val MEASUREMENT_UNITS = UNIT_ALIASES.joinToString("|") { Regex.escape(it.first) }

    private val ATTACHED_MEASUREMENT = Regex(
        """^(?:\d+(?:[.,]\d+)?[x×])?\d+(?:[.,]\d+)?(?:$MEASUREMENT_UNITS)$""",
        RegexOption.IGNORE_CASE
    )
    private val QUANTITY_MEASUREMENT_SPAN = Regex(
        """(?<![\p{L}\p{N}])(?:\d+(?:[.,]\d+)?[x×])?\d+(?:[.,]\d+)?(?:$MEASUREMENT_UNITS)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_MULTIPLIER = Regex("""^\d+[x×]$""", RegexOption.IGNORE_CASE)

    internal fun isQuantityMeasurementToken(token: String): Boolean =
        token.all(Char::isDigit) ||
            STANDALONE_MULTIPLIER.matches(token) ||
            ATTACHED_MEASUREMENT.matches(token)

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

    private val NEGATABLE_QUALIFIERS = setOf(
        "gezouten", "ongezouten", "gezuurd", "ongezuurd", "gezoet", "ongezoet",
        "gedroogd", "gedroogde"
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

        val tokenSource = if (quantity != null) {
            QUANTITY_MEASUREMENT_SPAN.replace(remainder, " ")
        } else {
            remainder
        }
        val tokens = tokenizeWithoutFreshlyDriedModifier(tokenSource).let { allTokens ->
            if (quantity != null) {
                allTokens.filterNot { token -> isQuantityMeasurementToken(token) }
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

        val qualifierTokens = mutableListOf<String>()
        val coreTokens = mutableListOf<String>()
        var tokenIndex = 0
        while (tokenIndex < tokens.size) {
            val token = tokens[tokenIndex]
            val next = tokens.getOrNull(tokenIndex + 1)
            if (token == "niet" && next != null && next in NEGATABLE_QUALIFIERS) {
                qualifierTokens += token
                qualifierTokens += next
                tokenIndex += 2
            } else if (token in QUALIFIERS) {
                qualifierTokens += token
                tokenIndex++
            } else {
                coreTokens += token
                tokenIndex++
            }
        }
        val (itemTokens, finalQualifiers) = if (coreTokens.isEmpty()) {
            tokens to parentheticalQualifiers
        } else {
            coreTokens to distinctQualifiers(qualifierTokens + parentheticalQualifiers)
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

    private val PARENTHETICAL_TRAILING_NOTE_TOKENS = setOf(
        "optioneel", "optionele", "eventueel", "eventuele", "naar", "smaak", "indien", "nodig",
        "garnering", "garnituur", "serveren", "servering", "versieren", "decoratie", "wens"
    )

    private val PREPARATION_NOTE_TOKENS = setOf(
        "uitgelekt", "afgespoeld", "gespoeld", "gewassen", "geschild", "gepeld",
        "plakjes", "blokjes", "reepjes", "stukjes", "stukken", "plakken", "ringen",
        "fijngemalen", "fijngehakt", "fijngesneden"
    )

    private val PREPARATION_NOTE_PHRASES = listOf(listOf("vers", "gemalen"))
    private val STANDALONE_PRODUCT_DESCRIPTORS = setOf("gemalen", "fijngemalen")

    private fun tokenizeWithoutFreshlyDriedModifier(
        text: String,
        dropStopWords: Boolean = true
    ): List<String> = text.split(',', ';').flatMap { part ->
        val folded = IngredientText.fold(part)
        IngredientText.tokenize(
            FRESHLY_DRIED_MODIFIER.replace(folded, " "),
            dropStopWords = dropStopWords
        )
    }

    private fun extractParentheticalQualifiers(text: String): List<String> =
        findParentheticalContents(text)
            .flatMap { content ->
                val allTokens = tokenizeWithoutFreshlyDriedModifier(content)
                if (allTokens.isEmpty()) return@flatMap emptyList()
                if (allTokens.size == 1 && allTokens[0] in STANDALONE_PRODUCT_DESCRIPTORS) {
                    return@flatMap allTokens
                }
                val hasNotes = content.any(Char::isDigit) ||
                    allTokens.any { token ->
                        token in PARENTHETICAL_TRAILING_NOTE_TOKENS ||
                            token in PREPARATION_NOTE_TOKENS
                    } ||
                    containsPreparationNotePhrase(allTokens)
                if (!hasNotes) {
                    allTokens
                } else {
                    content.split(',', ';').flatMap { segment ->
                        val segmentTokens = tokenizeWithoutFreshlyDriedModifier(segment)
                        val noteStart = segmentTokens.indexOfFirst { token ->
                            token in PARENTHETICAL_TRAILING_NOTE_TOKENS
                        }
                        val withoutNote = if (noteStart >= 0) {
                            var end = noteStart
                            while (end > 0 && segmentTokens[end - 1] == "niet") end--
                            segmentTokens.take(end)
                        } else {
                            segmentTokens
                        }
                        if (containsPreparationNotePhrase(withoutNote)) {
                            return@flatMap emptyList()
                        }
                        val preparationStart = withoutNote.indexOfFirst { token ->
                            token in PREPARATION_NOTE_TOKENS
                        }
                        if (preparationStart >= 0) {
                            val instructionPrefix = IngredientText.tokenize(
                                segment,
                                dropStopWords = false
                            ).firstOrNull()
                            if (instructionPrefix in INSTRUCTION_PREFIX_TOKENS) {
                                return@flatMap emptyList()
                            }
                            return@flatMap leadingQualifiers(withoutNote.take(preparationStart))
                        }
                        if (content.any(Char::isDigit)) {
                            val nonNumeric = withoutNote.filterNot { token ->
                                token.any(Char::isDigit)
                            }
                            extractNegationAwareQualifiers(nonNumeric)
                        } else {
                            if (withoutNote.isEmpty()) emptyList() else withoutNote
                        }
                    }
                }
            }
            .let(::distinctQualifiers)

    private fun containsPreparationNotePhrase(tokens: List<String>): Boolean =
        PREPARATION_NOTE_PHRASES.any { phrase ->
            tokens.windowed(phrase.size).any { window -> window == phrase }
        }

    private fun leadingQualifiers(tokens: List<String>): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val next = tokens.getOrNull(index + 1)
            if (token == "niet" && next != null && next in QUALIFIERS) {
                result += token
                result += next
                index += 2
            } else if (token in QUALIFIERS) {
                result += token
                index++
            } else {
                break
            }
        }
        return result
    }

    private fun extractNegationAwareQualifiers(tokens: List<String>): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val next = tokens.getOrNull(index + 1)
            if (token == "niet" && next != null && next in QUALIFIERS) {
                result += token
                result += next
                index += 2
            } else {
                if (token in QUALIFIERS) result += token
                index++
            }
        }
        return result
    }

    private fun distinctQualifiers(tokens: List<String>): List<String> {
        if (tokens.isEmpty()) return emptyList()
        val units = mutableListOf<List<String>>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val next = tokens.getOrNull(index + 1)
            if (token == "niet" && next != null) {
                units += listOf(token, next)
                index += 2
            } else {
                units += listOf(token)
                index++
            }
        }
        return units.distinct().flatten()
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
        if (startsWithSpacedUnitCompound(text)) return null
        for ((alias, canonical) in UNIT_ALIASES) {
            if (!text.regionMatches(0, alias, 0, alias.length, ignoreCase = true)) continue
            val end = alias.length
            if (end < text.length && HYPHENATED_WORD_PREFIX.containsMatchIn(text.substring(end))) {
                continue
            }
            if (end == text.length || !text[end].isLetterOrDigit()) {
                return UnitParse(
                    unit = canonical,
                    remainder = text.substring(end).trimStart()
                )
            }
        }
        return null
    }

    private fun startsWithSpacedUnitCompound(text: String): Boolean =
        SPACED_UNIT_COMPOUNDS.any { compound ->
            text.regionMatches(0, compound, 0, compound.length, ignoreCase = true) &&
                (text.length == compound.length || !text[compound.length].isLetterOrDigit())
        }

    private data class QuantityParse(val quantity: Double, val remainder: String)
    private data class UnitParse(val unit: String, val remainder: String)
}
