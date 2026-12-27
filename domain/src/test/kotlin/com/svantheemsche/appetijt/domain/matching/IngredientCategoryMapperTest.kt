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
    fun `keeps either category when fresh and dried herbs are both allowed`() {
        assertNull(categoryOf("basilicum (vers of gedroogd)"))
        assertEquals(
            listOf("Groenten en fruit", "Droge voeding"),
            IngredientNormalizer.normalize("basilicum (vers of gedroogd)")
                ?.let(IngredientCategoryMapper::resolveCategories)
        )
        assertEquals("Droge voeding", categoryOf("gedroogde basilicum"))
        assertEquals("Groenten en fruit", categoryOf("verse basilicum (geen gedroogde)"))
        assertEquals("Groenten en fruit", categoryOf("tijm (niet gedroogd, optioneel)"))
    }

    @Test
    fun `does not let a dried herb override a non-herb base ingredient`() {
        assertEquals("Groenten en fruit", categoryOf("1 kg aardappelen met gedroogde rozemarijn"))
        assertEquals("Groenten en fruit", categoryOf("1 tomaat met gedroogde basilicum"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde rozemarijn"))
        assertEquals("Droge voeding", categoryOf("gedroogde tijm en basilicum"))
    }

    @Test
    fun `allows plant part words in dried herb descriptions`() {
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde basilicum blaadjes"))
        assertEquals("Droge voeding", categoryOf("1 el gedroogde tijm takjes"))
        assertEquals("Droge voeding", categoryOf("2 takken gedroogde tijm"))
        assertEquals("Droge voeding", categoryOf("gedroogde tijm steeltjes"))
        assertEquals("Droge voeding", categoryOf("gedroogde tijm stengeltjes"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde tijm naar smaak"))
        assertEquals("Droge voeding", categoryOf("gedroogde basilicum ter garnering"))
        assertEquals("Droge voeding", categoryOf("gedroogde basilicum naar wens"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde tijm, verkruimeld"))
        assertEquals("Droge voeding", categoryOf("1 el gedroogde oregano gemalen"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde peterselie zonder steeltjes"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde peterselie zonder steeltjes, verkruimeld"))
        assertEquals("Droge voeding", categoryOf("1 tl gedroogde tijm om te garneren"))
        assertEquals("Groenten en fruit", categoryOf("1 tomaat met gedroogde basilicum naar smaak"))
        assertEquals("Groenten en fruit", categoryOf("1 tomaat met gedroogde basilicum zonder steeltjes"))
        assertEquals("Groenten en fruit", categoryOf("1 tomaat met gedroogde basilicum ter garnering"))
    }

    @Test
    fun `returns null for unknown or blank ingredients`() {
        assertNull(categoryOf("2 onbekendingredient"))
        assertNull(categoryOf("500g"))
        assertNull(categoryOf("   "))
    }
}
