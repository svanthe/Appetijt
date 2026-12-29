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
    fun `truncateLine keeps input within the limit unchanged`() {
        assertEquals("500g bloem", IngredientLimits.truncateLine("500g bloem"))
    }

    @Test
    fun `truncateLine caps length without splitting a surrogate pair`() {
        val input = "a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH - 1) + "😀"

        val truncated = IngredientLimits.truncateLine(input)

        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH - 1, truncated.length)
        assertEquals("a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH - 1), truncated)
    }

    @Test
    fun `isTruncatedLine only detects the trailing truncation marker`() {
        assertTrue(IngredientLimits.isTruncatedLine("500g bloem…"))
        assertFalse(IngredientLimits.isTruncatedLine("500g bloem"))
    }

    @Test
    fun `limits match stored recipe ingredient converter bounds`() {
        assertEquals(512, IngredientLimits.MAX_RECIPE_LINE_LENGTH)
        assertEquals(100, IngredientLimits.MAX_BATCH_SIZE)
        assertEquals(1, IngredientLimits.MAX_CONCURRENT_MATCHES)
    }
}
