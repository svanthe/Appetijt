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

package com.svantheemsche.appetijt.data.local.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeIngredientConvertersTest {

    private val converters = RecipeIngredientConverters()

    @Test
    fun `decodes valid ingredients and drops null and blank entries`() {
        val decoded = converters.fromIngredients(
            """[null, "  500   g  bloem ", "", "2 eieren"]"""
        )

        assertEquals(listOf("500 g bloem", "2 eieren"), decoded)
    }

    @Test
    fun `treats empty malformed and oversized serialized values as no ingredients`() {
        val huge = "[" + "\"a\",".repeat(100_000) + "\"b\"]"

        assertEquals(emptyList<String>(), converters.fromIngredients(null))
        assertEquals(emptyList<String>(), converters.fromIngredients(""))
        assertEquals(emptyList<String>(), converters.fromIngredients("not json"))
        assertEquals(emptyList<String>(), converters.fromIngredients(huge))
    }

    @Test
    fun `sanitizes oversized lines and batch sizes on read and write`() {
        val longLine = "a".repeat(RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH + 20)
        val manyLines = List(RecipeIngredientConverters.MAX_INGREDIENTS + 5) { "ingredient $it" }

        val encoded = converters.toIngredients(listOf(longLine) + manyLines)
        val decoded = converters.fromIngredients(encoded)

        assertEquals(RecipeIngredientConverters.MAX_INGREDIENTS, decoded.size)
        assertEquals(RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH, decoded.first().length)
        assertTrue(decoded.first().endsWith("…"))
    }

    @Test
    fun `validates restore bounds without accepting invalid payloads`() {
        val oversizedLine = "\"" + "a".repeat(RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH + 1) + "\""
        val oversizedBatch = List(RecipeIngredientConverters.MAX_INGREDIENTS + 1) { "\"line\"" }
            .joinToString(prefix = "[", postfix = "]")

        assertTrue(converters.isWithinBounds(""))
        assertTrue(converters.isWithinBounds("[]"))
        assertTrue(converters.isWithinBounds("""["500 g bloem"]"""))
        assertFalse(converters.isWithinBounds("""[null, "500 g bloem"]"""))
        assertFalse(converters.isWithinBounds("[$oversizedLine]"))
        assertFalse(converters.isWithinBounds(oversizedBatch))
        assertFalse(converters.isWithinBounds("not json"))
    }

    @Test
    fun `round-trips bounded values containing heavily escaped characters`() {
        val ingredients = List(RecipeIngredientConverters.MAX_INGREDIENTS) { "a'".repeat(256) }

        val encoded = converters.toIngredients(ingredients)

        assertTrue(encoded.length > RecipeIngredientConverters.MAX_INGREDIENTS * RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH)
        assertEquals(ingredients, converters.fromIngredients(encoded))
    }
}
