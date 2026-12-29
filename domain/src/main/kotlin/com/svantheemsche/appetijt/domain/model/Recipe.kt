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

package com.svantheemsche.appetijt.domain.model

data class Recipe(
    val id: Long = 0,
    val url: String,
    val title: String,
    val imageUrl: String?,
    val sourceApp: String?,
    val ingredients: List<String> = emptyList(),
    val hasIngredients: Boolean = ingredients.isNotEmpty()
) {
    /**
     * True when stored ingredients exist but were omitted from a metadata-only
     * read. Callers must load the full recipe before matching its ingredients.
     */
    val needsIngredientHydration: Boolean
        get() = hasIngredients && ingredients.isEmpty()
}
