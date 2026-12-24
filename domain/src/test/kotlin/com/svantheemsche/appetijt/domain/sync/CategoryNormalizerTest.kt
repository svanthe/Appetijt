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

import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryNormalizerTest {

    @Test
    fun `normalizes provider path override`() {
        assertEquals(
            "Charcuterie",
            CategoryNormalizer.normalize("Bereidingen/Charcuterie/Vis/Veggie")
        )
    }

    @Test
    fun `keeps curated provider labels and normalizes casing`() {
        assertEquals("Groenten en fruit", CategoryNormalizer.normalize("  groenten   en fruit  "))
        assertEquals("Droge voeding", CategoryNormalizer.normalize("DROGE VOEDING"))
        assertEquals("Colruyt-beenhouwerij", CategoryNormalizer.normalize("colruyt-beenhouwerij"))
        assertEquals("Overig", CategoryNormalizer.normalize("overig"))
    }

    @Test
    fun `ignores noisy trailing veggie tag`() {
        assertEquals("Vis", CategoryNormalizer.normalize("Bereidingen/Vis/Veggie"))
        assertEquals("Overig", CategoryNormalizer.normalize("Veggie"))
    }

    @Test
    fun `falls back to the last meaningful segment for unknown categories`() {
        assertEquals("Foo Bar", CategoryNormalizer.normalize("Onbekend/Foo   Bar/Veggie"))
    }

    @Test
    fun `falls back for null and blank paths`() {
        assertEquals("Overig", CategoryNormalizer.normalize(null))
        assertEquals("Overig", CategoryNormalizer.normalize(""))
        assertEquals("Overig", CategoryNormalizer.normalize(" / / "))
    }
}
