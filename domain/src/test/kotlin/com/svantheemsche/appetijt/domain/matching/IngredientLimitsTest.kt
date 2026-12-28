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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IngredientLimitsTest {

    @Test
    fun `sanitizes whitespace and drops blank lines`() {
        val result = IngredientLimits.sanitizeIngredientLines(
            listOf("  500g   bloem  ", "   ", "\t", " 2 eieren ")
        )

        assertEquals(listOf("500g bloem", "2 eieren"), result)
    }

    @Test
    fun `truncates lines to the configured maximum length without breaking surrogates`() {
        val longLine = "a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH + 20)
        val result = IngredientLimits.sanitizeIngredientLines(listOf(longLine))

        assertEquals(1, result.size)
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, result.single().length)
        assertTrue(IngredientLimits.isTruncatedLine(result.single()))

        val emoji = "b".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH - 1) + "\uD83D\uDE00"
        val truncatedEmoji = IngredientLimits.sanitizeIngredientLines(listOf(emoji)).single()
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, truncatedEmoji.length)
        assertTrue(IngredientLimits.isTruncatedLine(truncatedEmoji))

        val splitSurrogate = IngredientLimits.sanitizeIngredientLines(
            listOf("a".repeat(510) + "\uD83D\uDE00" + "b")
        ).single()
        assertTrue(IngredientLimits.isTruncatedLine(splitSurrogate))
        assertEquals(IngredientLimits.TRUNCATION_MARKER, splitSurrogate.last())
        assertFalse(splitSurrogate.dropLast(1).last().isHighSurrogate())
        assertTrue(truncatedEmoji.all { !it.isSurrogate() })
    }

    @Test
    fun `keeps at most the configured batch size`() {
        val input = List(IngredientLimits.MAX_BATCH_SIZE + 25) { "ingredient $it" }

        val result = IngredientLimits.sanitizeIngredientLines(input)

        assertEquals(IngredientLimits.MAX_BATCH_SIZE, result.size)
        assertEquals("ingredient 0", result.first())
        assertEquals("ingredient ${IngredientLimits.MAX_BATCH_SIZE - 1}", result.last())
    }

    @Test
    fun `configured bounds are positive and finite`() {
        assertTrue(IngredientLimits.MAX_RECIPE_LINE_LENGTH > 0)
        assertTrue(IngredientLimits.MAX_BATCH_SIZE > 0)
        assertTrue(IngredientLimits.MAX_CONCURRENT_MATCHES > 0)
    }
}
