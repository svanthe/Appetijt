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
import com.svantheemsche.appetijt.domain.matching.IngredientLimits

class RecipeIngredientConverters {
    private val gson = Gson()
    private val listType = object : TypeToken<List<String?>>() {}.type

    @TypeConverter
    fun fromIngredients(value: String?): List<String> {
        if (value.isNullOrBlank() || value.length > MAX_SERIALIZED_INGREDIENTS_LENGTH) {
            return emptyList()
        }
        return parse(value)?.let { parsed ->
            IngredientLimits.sanitizeIngredientLines(parsed.filterNotNull())
        } ?: emptyList()
    }

    @TypeConverter
    fun toIngredients(ingredients: List<String>?): String =
        gson.toJson(IngredientLimits.sanitizeIngredientLines(ingredients.orEmpty()))

    /**
     * Validates that a serialized ingredient column is within the same bounds
     * applied to scraped ingredients before a backup is installed.
     */
    internal fun isWithinBounds(value: String?): Boolean {
        if (value == null || value.isEmpty()) return true
        if (value.length > MAX_SERIALIZED_INGREDIENTS_LENGTH) return false
        if (value.isBlank()) return true
        val parsed = parse(value) ?: return false
        return parsed.size <= IngredientLimits.MAX_BATCH_SIZE &&
            parsed.all { line ->
                line != null && line.length <= IngredientLimits.MAX_RECIPE_LINE_LENGTH
            }
    }

    private fun parse(value: String): List<String?>? =
        try {
            gson.fromJson<List<String?>>(value, listType)
        } catch (e: Exception) {
            null
        }

    internal companion object {
        // Gson escapes characters such as apostrophes as \\uXXXX (6 chars), plus
        // quotes/commas per array entry. Derive the ceiling from the input bounds
        // so every bounded writer output round-trips through the reader.
        internal val MAX_SERIALIZED_INGREDIENTS_LENGTH =
            IngredientLimits.MAX_BATCH_SIZE * (IngredientLimits.MAX_RECIPE_LINE_LENGTH * 6 + 4) + 2
    }
}
