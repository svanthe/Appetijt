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
import org.junit.Assert.assertNull
import org.junit.Test

class IngredientCategoryMapperTest {

    private fun categoryOf(raw: String): String? =
        IngredientNormalizer.normalize(raw)?.let { IngredientCategoryMapper.resolve(it) }

    @Test
    fun `maps common ingredients to curated categories`() {
        assertEquals("Droge voeding", categoryOf("500g volkoren bloem"))
        assertEquals("Zuivel", categoryOf("250 ml melk"))
        assertEquals("Zuivel", categoryOf("2 eieren"))
        assertEquals("Groenten en fruit", categoryOf("2 tomaten"))
        assertEquals("Colruyt-beenhouwerij", categoryOf("300g kipfilet"))
        assertEquals("Vis", categoryOf("1 zalmfilet"))
        assertEquals("Ontbijt", categoryOf("1 pot pindakaas"))
        assertEquals("Wijn", categoryOf("1 fles rode wijn"))
        assertEquals("Diepvries", categoryOf("250 g diepvrieserwten"))
    }

    @Test
    fun `prefers more specific compound keywords`() {
        assertEquals("Groenten en fruit", categoryOf("1 bloemkool"))
        assertEquals("Zuivel", categoryOf("100 ml kokosmelk"))
        assertEquals("Droge voeding", categoryOf("2 el wijnazijn"))
        assertEquals("Ontbijt", categoryOf("2 sneetjes suikerbrood"))
    }

    @Test
    fun `gives explicit storage qualifiers priority over ingredient keywords`() {
        assertEquals("Diepvries", categoryOf("300 g diepvries erwten"))
        assertEquals("Diepvries", categoryOf("300 g bevroren doperwten"))
        assertEquals("Groenten en fruit", categoryOf("300 g erwten"))
    }

    @Test
    fun `uses packaging units to distinguish canned products`() {
        assertEquals("Conserven", categoryOf("1 blik tomaten"))
        assertEquals("Dranken", categoryOf("1 blik bier"))
        assertEquals("Groenten en fruit", categoryOf("2 tomaten"))
    }

    @Test
    fun `uses fresh qualifiers to distinguish peppers from seasoning`() {
        assertEquals("Groenten en fruit", categoryOf("1 rode peper"))
        assertEquals("Groenten en fruit", categoryOf("1 groene peper"))
        assertEquals("Droge voeding", categoryOf("1 peper"))
        assertEquals("Droge voeding", categoryOf("1 zwarte peper"))
    }

    @Test
    fun `uses dried qualifiers to map dried herbs to dry goods`() {
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde basilicum"))
        assertEquals("Droge voeding", categoryOf("1 el gedroogde oregano"))
        assertEquals("Groenten en fruit", categoryOf("1 takje verse basilicum"))
        assertEquals("Zuivel", categoryOf("100 g mozzarella met gedroogde basilicum"))
    }

    @Test
    fun `returns null for unknown or blank ingredients`() {
        assertNull(categoryOf("2 onbekendingredient"))
        assertNull(categoryOf("500g"))
        assertNull(categoryOf("   "))
    }
}
