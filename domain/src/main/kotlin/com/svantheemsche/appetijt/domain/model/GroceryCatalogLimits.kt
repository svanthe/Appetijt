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

/**
 * Bounds the stored grocery catalog accepted through ingestion/import and the
 * subset materialized for ingredient matching.
 *
 * Field limits keep individual rows well inside an Android SQLite cursor
 * window (see issue #33) while still allowing the full provider catalog.
 */
object GroceryCatalogLimits {
    const val MAX_ITEMS = 25_000
    const val MAX_IDENTIFIER_LENGTH = 128
    const val MAX_NAME_LENGTH = 512
    const val MAX_CATEGORY_LENGTH = 128
    const val MAX_RAW_CATEGORY_PATH_LENGTH = 512
}
