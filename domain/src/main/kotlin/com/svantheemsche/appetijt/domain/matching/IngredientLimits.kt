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

/**
 * Upper bounds applied before untrusted recipe ingredient lines reach the
 * normalizer and grocery catalog matcher (see issue #41).
 */
object IngredientLimits {
    const val MAX_RECIPE_LINE_LENGTH = 512
    const val MAX_BATCH_SIZE = 100
    const val MAX_CONCURRENT_MATCHES = 1
    const val TRUNCATION_MARKER = '…'

    fun isTruncatedLine(line: String): Boolean = line.endsWith(TRUNCATION_MARKER)

    /**
     * Truncates an oversized line without leaving a dangling high surrogate
     * that would render as a replacement character.
     */
    fun truncateLine(raw: String, maxLength: Int = MAX_RECIPE_LINE_LENGTH): String {
        if (raw.length <= maxLength) return raw
        var end = maxLength.coerceAtLeast(0)
        if (end > 0 && raw[end - 1].isHighSurrogate()) {
            end--
        }
        return raw.substring(0, end)
    }
}
