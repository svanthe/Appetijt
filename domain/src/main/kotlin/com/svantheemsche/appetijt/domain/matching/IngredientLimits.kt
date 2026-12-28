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
 * normalizer and grocery catalog matcher.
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

    /**
     * Collapses whitespace, drops blank lines, bounds line length, and keeps at
     * most [MAX_BATCH_SIZE] lines. Input beyond a bound is ignored instead of
     * being fed to normalization or matching.
     */
    fun sanitizeIngredientLines(lines: Iterable<String>): List<String> {
        val result = ArrayList<String>(minOf(MAX_BATCH_SIZE, 16))
        for (line in lines) {
            if (result.size >= MAX_BATCH_SIZE) break
            val sanitized = sanitizeLine(line)
            if (sanitized.isNotEmpty()) result += sanitized
        }
        return result
    }

    private fun sanitizeLine(raw: String): String {
        val output = StringBuilder(minOf(raw.length, MAX_RECIPE_LINE_LENGTH))
        var pendingSpace = false
        var truncated = false
        for (char in raw) {
            if (char.isWhitespace()) {
                if (output.isNotEmpty()) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                if (output.length >= MAX_RECIPE_LINE_LENGTH - 1) {
                    truncated = true
                    break
                }
                output.append(' ')
                pendingSpace = false
            }
            if (output.length >= MAX_RECIPE_LINE_LENGTH) {
                truncated = true
                break
            }
            output.append(char)
        }
        if (truncated) {
            if (output.length >= MAX_RECIPE_LINE_LENGTH) {
                output.setLength(MAX_RECIPE_LINE_LENGTH - 1)
            }
            if (output.isNotEmpty() && output.last().isHighSurrogate()) {
                output.deleteCharAt(output.length - 1)
            }
            output.append(TRUNCATION_MARKER)
        }
        if (output.isNotEmpty() && output.last().isHighSurrogate()) {
            output.deleteCharAt(output.length - 1)
        }
        return output.toString().trim()
    }
}
