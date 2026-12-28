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

import androidx.room.TypeConverter
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class RecipeIngredientConverters {
    private val gson = Gson()
    private val listType = object : TypeToken<List<String?>>() {}.type

    @TypeConverter
    fun fromIngredients(value: String?): List<String> {
        if (value.isNullOrBlank() || value.length > MAX_SERIALIZED_INGREDIENTS_LENGTH) {
            return emptyList()
        }
        val parsed = parse(value) ?: return emptyList()
        return sanitizeIngredientLines(parsed.filterNotNull())
    }

    @TypeConverter
    fun toIngredients(ingredients: List<String>?): String =
        gson.toJson(sanitizeIngredientLines(ingredients.orEmpty()))

    /**
     * Validates a stored ingredient column before a backup can replace the live
     * database, so readers never encounter payloads outside the converter bounds.
     */
    internal fun isWithinBounds(value: String?): Boolean {
        if (value == null || value.isEmpty()) return true
        if (value.length > MAX_SERIALIZED_INGREDIENTS_LENGTH) return false
        if (value.isBlank()) return true
        val parsed = parse(value) ?: return false
        return parsed.size <= MAX_INGREDIENTS &&
            parsed.all { line -> line != null && line.length <= MAX_INGREDIENT_LINE_LENGTH }
    }

    private fun parse(value: String): List<String?>? =
        try {
            gson.fromJson<List<String?>>(value, listType)
        } catch (e: Exception) {
            null
        }

    private fun sanitizeIngredientLines(lines: List<String>): List<String> {
        val result = ArrayList<String>(minOf(MAX_INGREDIENTS, 16))
        for (line in lines) {
            if (result.size >= MAX_INGREDIENTS) break
            val sanitized = sanitizeLine(line)
            if (sanitized.isNotEmpty()) result += sanitized
        }
        return result
    }

    private fun sanitizeLine(raw: String): String {
        val output = StringBuilder(minOf(raw.length, MAX_INGREDIENT_LINE_LENGTH))
        var pendingSpace = false
        var truncated = false
        for (char in raw) {
            if (char.isWhitespace()) {
                if (output.isNotEmpty()) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                if (output.length >= MAX_INGREDIENT_LINE_LENGTH - 1) {
                    truncated = true
                    break
                }
                output.append(' ')
                pendingSpace = false
            }
            if (output.length >= MAX_INGREDIENT_LINE_LENGTH) {
                truncated = true
                break
            }
            output.append(char)
        }
        if (truncated) {
            if (output.length >= MAX_INGREDIENT_LINE_LENGTH) {
                output.setLength(MAX_INGREDIENT_LINE_LENGTH - 1)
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

    internal companion object {
        internal const val MAX_INGREDIENT_LINE_LENGTH = 512
        internal const val MAX_INGREDIENTS = 100
        private const val TRUNCATION_MARKER = '…'

        // Gson escapes characters such as apostrophes as \uXXXX (6 chars), plus
        // quotes/commas per array entry. Derive the ceiling from the input bounds
        // so every bounded writer output round-trips through the reader.
        internal const val MAX_SERIALIZED_INGREDIENTS_LENGTH =
            MAX_INGREDIENTS * (MAX_INGREDIENT_LINE_LENGTH * 6 + 4) + 2
    }
}
