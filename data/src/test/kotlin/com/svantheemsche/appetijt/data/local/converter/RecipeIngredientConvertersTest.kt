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

import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeIngredientConvertersTest {

    private val converters = RecipeIngredientConverters()

    @Test
    fun `decodes valid ingredients and drops null entries`() {
        val decoded = converters.fromIngredients("""[null, "500 g bloem", "2 eieren"]""")

        assertEquals(listOf("500 g bloem", "2 eieren"), decoded)
    }

    @Test
    fun `sanitizes oversized lines and batch sizes on read and write`() {
        val longLine = "a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH + 20)
        val manyLines = List(IngredientLimits.MAX_BATCH_SIZE + 5) { "ingredient $it" }

        val encoded = converters.toIngredients(listOf(longLine) + manyLines)
        val decoded = converters.fromIngredients(encoded)

        assertEquals(IngredientLimits.MAX_BATCH_SIZE, decoded.size)
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, decoded.first().length)
    }

    @Test
    fun `round-trips bounded values containing heavily escaped characters`() {
        val ingredients = List(IngredientLimits.MAX_BATCH_SIZE) { "a'".repeat(256) }

        val encoded = converters.toIngredients(ingredients)

        assertTrue(encoded.length > IngredientLimits.MAX_BATCH_SIZE * IngredientLimits.MAX_RECIPE_LINE_LENGTH)
        assertTrue(converters.isWithinBounds(encoded))
        assertEquals(ingredients, converters.fromIngredients(encoded))
    }

    @Test
    fun `ignores serialized values over the raw size ceiling without parsing`() {
        val huge = "[" + "\"a\",".repeat(100_000) + "\"b\"]"

        assertEquals(emptyList<String>(), converters.fromIngredients(huge))
        assertFalse(converters.isWithinBounds(huge))
    }

    @Test
    fun `validation payload counts empty arrays and nonempty whitespace`() {
        assertEquals(RecipeIngredientConverters.IngredientPayload(0, 0), converters.validate(null))
        assertEquals(RecipeIngredientConverters.IngredientPayload(0, 0), converters.validate(""))
        assertEquals(RecipeIngredientConverters.IngredientPayload(0, 2), converters.validate("[]"))
        assertEquals(RecipeIngredientConverters.IngredientPayload(0, 3), converters.validate("   "))
        assertEquals(
            RecipeIngredientConverters.IngredientPayload(1, """["500 g bloem"]""".length),
            converters.validate("""["500 g bloem"]""")
        )
    }

    @Test
    fun `validates restored ingredient bounds`() {
        val oversizedLine = "\"" + "a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH + 1) + "\""
        val oversizedBatch = List(IngredientLimits.MAX_BATCH_SIZE + 1) { "\"line\"" }
            .joinToString(prefix = "[", postfix = "]")

        assertTrue(converters.isWithinBounds(""))
        assertTrue(converters.isWithinBounds("[]"))
        assertTrue(converters.isWithinBounds("""["500 g bloem"]"""))
        assertFalse(converters.isWithinBounds("""[null, "500 g bloem"]"""))
        assertFalse(converters.isWithinBounds("[$oversizedLine]"))
        assertFalse(converters.isWithinBounds(oversizedBatch))
        assertFalse(converters.isWithinBounds("not json"))
    }
}
