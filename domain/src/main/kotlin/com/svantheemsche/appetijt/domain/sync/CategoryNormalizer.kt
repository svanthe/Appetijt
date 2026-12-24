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

package com.svantheemsche.appetijt.domain.sync

/**
 * Maps provider category paths to stable app categories.
 * Keep provider labels intact and use explicit overrides only where the
 * provider path contains noisy or non-category segments.
 */
object CategoryNormalizer {
    const val FALLBACK_CATEGORY = "Overig"
    private val whitespace = Regex("\\s+")

    private val pathMappings: Map<String, String> = mapOf(
        normalizeKey("Bereidingen/Charcuterie/Vis/Veggie") to "Charcuterie"
    )

    private val segmentMappings: Map<String, String> = mapOf(
        normalizeKey("Groenten en fruit") to "Groenten en fruit",
        normalizeKey("Droge voeding") to "Droge voeding",
        normalizeKey("Zuivel") to "Zuivel",
        normalizeKey("Snoep") to "Snoep",
        normalizeKey("Conserven") to "Conserven",
        normalizeKey("Colruyt-beenhouwerij") to "Colruyt-beenhouwerij",
        normalizeKey("Dranken") to "Dranken",
        normalizeKey("Huishouden") to "Huishouden",
        normalizeKey("Ontbijt") to "Ontbijt",
        normalizeKey("Diepvries") to "Diepvries",
        normalizeKey("Borrelhapjes") to "Borrelhapjes",
        normalizeKey("Wijn") to "Wijn",
        normalizeKey("Parfumerie") to "Parfumerie",
        normalizeKey("Huisdieren") to "Huisdieren",
        normalizeKey("Niet-voeding") to "Niet-voeding",
        normalizeKey("Charcuterie") to "Charcuterie",
        normalizeKey("Vis") to "Vis",
        normalizeKey("Overig") to "Overig"
    )

    private val ignoredSegments: Set<String> = setOf(
        normalizeKey("Veggie")
    )

    private fun normalizeKey(value: String): String =
        value.trim().replace(whitespace, " ").lowercase()

    fun normalize(rawPath: String?): String {
        val segments = rawPath
            ?.split('/')
            ?.map { it.trim().replace(whitespace, " ") }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (segments.isEmpty()) return FALLBACK_CATEGORY

        val pathKey = normalizeKey(segments.joinToString("/"))
        pathMappings[pathKey]?.let { return it }

        val candidate = segments.lastOrNull { normalizeKey(it) !in ignoredSegments }
            ?: return FALLBACK_CATEGORY
        return segmentMappings[normalizeKey(candidate)] ?: candidate
    }
}
