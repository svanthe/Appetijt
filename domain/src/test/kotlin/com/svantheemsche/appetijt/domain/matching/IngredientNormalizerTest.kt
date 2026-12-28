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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IngredientNormalizerTest {

    @Test
    fun `normalizes documented ingredient example`() {
        val result = IngredientNormalizer.normalize("500g volkoren bloem")

        assertNotNull(result)
        assertEquals(500.0, result!!.quantity!!, 0.0)
        assertEquals("g", result.unit)
        assertEquals("bloem", result.item)
        assertEquals(listOf("volkoren"), result.qualifiers)
        assertEquals("500g volkoren bloem", result.raw)
        assertNull(result.technicalArticleNumber)
    }

    @Test
    fun `parses decimals fractions and unicode fractions`() {
        val decimal = IngredientNormalizer.normalize("1,5 kg aardappelen")!!
        assertEquals(1.5, decimal.quantity!!, 0.0)
        assertEquals("kg", decimal.unit)
        assertEquals("aardappelen", decimal.item)

        val fraction = IngredientNormalizer.normalize("1/2 tl zout")!!
        assertEquals(0.5, fraction.quantity!!, 0.0)
        assertEquals("tl", fraction.unit)
        assertEquals("zout", fraction.item)

        val mixedFraction = IngredientNormalizer.normalize("1 1/2 el honing")!!
        assertEquals(1.5, mixedFraction.quantity!!, 0.0)
        assertEquals("el", mixedFraction.unit)
        assertEquals("honing", mixedFraction.item)

        val unicode = IngredientNormalizer.normalize("½ kopje melk")!!
        assertEquals(0.5, unicode.quantity!!, 0.0)
        assertEquals("kopje", unicode.unit)
        assertEquals("melk", unicode.item)

        val mixedUnicode = IngredientNormalizer.normalize("1½ l water")!!
        assertEquals(1.5, mixedUnicode.quantity!!, 0.0)
        assertEquals("l", mixedUnicode.unit)
        assertEquals("water", mixedUnicode.item)

        val spacedMixedUnicode = IngredientNormalizer.normalize("1 ½ kg bloem")!!
        assertEquals(1.5, spacedMixedUnicode.quantity!!, 0.0)
        assertEquals("kg", spacedMixedUnicode.unit)
        assertEquals("bloem", spacedMixedUnicode.item)
    }

    @Test
    fun `parses ranges using the lower bound and keeps item clean`() {
        val result = IngredientNormalizer.normalize("2-3 tenen knoflook")!!

        assertEquals(2.0, result.quantity!!, 0.0)
        assertEquals("teen", result.unit)
        assertEquals("knoflook", result.item)
    }

    @Test
    fun `parses item without a unit`() {
        val result = IngredientNormalizer.normalize("2 eieren")!!

        assertEquals(2.0, result.quantity!!, 0.0)
        assertNull(result.unit)
        assertEquals("eieren", result.item)
    }

    @Test
    fun `parses measurement words without an explicit quantity`() {
        val snuf = IngredientNormalizer.normalize("snufje zout")!!

        assertNull(snuf.quantity)
        assertEquals("snufje", snuf.unit)
        assertEquals("zout", snuf.item)

        val plain = IngredientNormalizer.normalize("zout")!!

        assertNull(plain.quantity)
        assertNull(plain.unit)
        assertEquals("zout", plain.item)
    }

    @Test
    fun `ignores approximate prefix bullets and parenthetical notes`() {
        val approximated = IngredientNormalizer.normalize("ca. 500 g bloem")!!
        assertEquals(500.0, approximated.quantity!!, 0.0)
        assertEquals("g", approximated.unit)
        assertEquals("bloem", approximated.item)

        val bulleted = IngredientNormalizer.normalize(" - 500 g bloem ")!!
        assertEquals(500.0, bulleted.quantity!!, 0.0)
        assertEquals("bloem", bulleted.item)

        val withNote = IngredientNormalizer.normalize("1 blik tomaten (400 g)")!!
        assertEquals(1.0, withNote.quantity!!, 0.0)
        assertEquals("blik", withNote.unit)
        assertEquals("tomaten", withNote.item)
    }

    @Test
    fun `normalizes unit aliases and leaves unknown words as part of the item`() {
        val spoons = IngredientNormalizer.normalize("2 eetlepels olijfolie")!!
        assertEquals(2.0, spoons.quantity!!, 0.0)
        assertEquals("el", spoons.unit)
        assertEquals("olijfolie", spoons.item)

        val milliliters = IngredientNormalizer.normalize("250 ml melk")!!
        assertEquals("ml", milliliters.unit)
        assertEquals("melk", milliliters.item)

        val cauliflower = IngredientNormalizer.normalize("1 bloemkool")!!
        assertEquals(1.0, cauliflower.quantity!!, 0.0)
        assertNull(cauliflower.unit)
        assertEquals("bloemkool", cauliflower.item)
    }

    @Test
    fun `extracts explicit TAN marker and removes it from the item`() {
        val withItem = IngredientNormalizer.normalize("500g bloem TAN: 26444")!!
        assertEquals(500.0, withItem.quantity!!, 0.0)
        assertEquals("g", withItem.unit)
        assertEquals("bloem", withItem.item)
        assertEquals("26444", withItem.technicalArticleNumber)

        val onlyTan = IngredientNormalizer.normalize("TAN abc-123")!!
        assertEquals("", onlyTan.item)
        assertNull(onlyTan.quantity)
        assertEquals("abc-123", onlyTan.technicalArticleNumber)
    }

    @Test
    fun `preserves recognized qualifiers inside parentheses`() {
        val parenthetical = IngredientNormalizer.normalize("500 g bloem (volkoren)")!!

        assertEquals(500.0, parenthetical.quantity!!, 0.0)
        assertEquals("g", parenthetical.unit)
        assertEquals("bloem", parenthetical.item)
        assertEquals(listOf("volkoren"), parenthetical.qualifiers)

        val combined = IngredientNormalizer.normalize("500 g volkoren bloem (gezeefd)")!!

        assertEquals("bloem", combined.item)
        assertEquals(listOf("volkoren", "gezeefd"), combined.qualifiers)

        val productDefining = IngredientNormalizer.normalize("500 g bloem (zelfrijzend)")!!

        assertEquals("bloem", productDefining.item)
        assertEquals(listOf("zelfrijzend"), productDefining.qualifiers)

        val packagingNote = IngredientNormalizer.normalize("1 blik tomaten (400 g)")!!

        assertEquals(emptyList<String>(), packagingNote.qualifiers)

        val nested = IngredientNormalizer.normalize("500 g bloem (volkoren (biologisch))")!!

        assertEquals("bloem", nested.item)
        assertEquals(listOf("volkoren", "biologisch"), nested.qualifiers)

        val qualifierOnlyItem = IngredientNormalizer.normalize("500 g volkoren (biologisch)")!!

        assertEquals("volkoren", qualifierOnlyItem.item)
        assertEquals(listOf("biologisch"), qualifierOnlyItem.qualifiers)
    }

    @Test
    fun `keeps negation tokens alongside parenthetical qualifiers`() {
        val negated = IngredientNormalizer.normalize("tijm (niet gedroogd, optioneel)")!!
        assertTrue(negated.qualifiers.contains("niet gedroogd"))

        val doubleNegated = IngredientNormalizer.normalize(
            "pindakaas (niet gezouten, niet gezoet, optioneel)"
        )!!
        assertTrue(doubleNegated.qualifiers.contains("niet gezouten"))
        assertTrue(doubleNegated.qualifiers.contains("niet gezoet"))

        val inline = IngredientNormalizer.normalize("200 g niet gezouten boter")!!
        assertEquals("boter", inline.item)
        assertEquals(listOf("niet gezouten"), inline.qualifiers)

        val serving = IngredientNormalizer.normalize("boter (serveren met gezouten crackers)")!!
        assertEquals("boter", serving.item)
        assertEquals(emptyList<String>(), serving.qualifiers)

        val qualifierBeforeServing = IngredientNormalizer.normalize("boter (ongezouten, voor garnering)")!!
        assertEquals("boter", qualifierBeforeServing.item)
        assertEquals(listOf("ongezouten"), qualifierBeforeServing.qualifiers)

        val garantirNote = IngredientNormalizer.normalize("boter (optioneel garneren met gezouten noten)")!!
        assertEquals("boter", garantirNote.item)
        assertEquals(emptyList<String>(), garantirNote.qualifiers)

        val noNoteDoubleNegation = IngredientNormalizer.normalize("pindakaas (niet gezouten, niet gezoet)")!!
        assertTrue(noNoteDoubleNegation.qualifiers.contains("niet gezouten"))
        assertTrue(noNoteDoubleNegation.qualifiers.contains("niet gezoet"))

        val optionalSalt = IngredientNormalizer.normalize("boter (gezouten, optioneel)")!!
        assertEquals(listOf("gezouten"), optionalSalt.qualifiers)

        val positive = IngredientNormalizer.normalize("tijm (gedroogd, optioneel)")!!
        assertEquals(listOf("gedroogd"), positive.qualifiers)
    }

    @Test
    fun `keeps recognized qualifiers when parenthetical mixes preparation notes`() {
        val result = IngredientNormalizer.normalize("1 peper (rood, in ringen)")!!

        assertEquals(1.0, result.quantity!!, 0.0)
        assertEquals("peper", result.item)
        assertEquals(listOf("rood"), result.qualifiers)

        val servingNote = IngredientNormalizer.normalize("1 ei (voor garnering van de salade)")!!

        assertEquals("ei", servingNote.item)
        assertEquals(emptyList<String>(), servingNote.qualifiers)

        val styleNote = IngredientNormalizer.normalize("1 ei (vers, naar smaak)")!!

        assertEquals("ei", styleNote.item)
        assertEquals(listOf("vers"), styleNote.qualifiers)
    }

    @Test
    fun `strips trailing attached measurements from the item`() {
        val result = IngredientNormalizer.normalize("1 blik tomaten 400g")!!

        assertEquals(1.0, result.quantity!!, 0.0)
        assertEquals("blik", result.unit)
        assertEquals("tomaten", result.item)

        val multipack = IngredientNormalizer.normalize("1 pak melk 2x1 l")!!

        assertEquals(1.0, multipack.quantity!!, 0.0)
        assertEquals("pak", multipack.unit)
        assertEquals("melk", multipack.item)

        val splitMultipack = IngredientNormalizer.normalize("2x 400g tomaten")!!

        assertEquals(800.0, splitMultipack.quantity!!, 0.0)
        assertEquals("g", splitMultipack.unit)
        assertEquals("tomaten", splitMultipack.item)

        val splitRange = IngredientNormalizer.normalize("2x 200-300g tomaten")!!

        assertEquals(400.0, splitRange.quantity!!, 0.0)
        assertEquals("g", splitRange.unit)
        assertEquals("tomaten", splitRange.item)

        val unicodeFraction = IngredientNormalizer.normalize("2x ½ l melk")!!

        assertEquals(1.0, unicodeFraction.quantity!!, 0.0)
        assertEquals("l", unicodeFraction.unit)
        assertEquals("melk", unicodeFraction.item)

        val productWithHyphen = IngredientNormalizer.normalize("2x 5-spice kruiden")!!

        assertNull(productWithHyphen.quantity)
        assertEquals("2x 5 spice kruiden", productWithHyphen.item)

        val productWithMeasurement = IngredientNormalizer.normalize("1 3X 500ml")!!

        assertEquals("3x", productWithMeasurement.item)
        assertEquals(1.0, productWithMeasurement.quantity!!, 0.0)

        val productWithQualifier = IngredientNormalizer.normalize("1 3X 500ml light")!!

        assertEquals("3x", productWithQualifier.item)
        assertEquals(listOf("light"), productWithQualifier.qualifiers)
        assertEquals(1.0, productWithQualifier.quantity!!, 0.0)
    }

    @Test
    fun `recognizes spaced count-only multipliers without consuming x-prefixed names`() {
        val xylitol = IngredientNormalizer.normalize("2 xylitol")!!
        assertEquals(2.0, xylitol.quantity!!, 0.0)
        assertEquals("xylitol", xylitol.item)

        val spaced = IngredientNormalizer.normalize("2 x melk")!!
        assertEquals(2.0, spaced.quantity!!, 0.0)
        assertEquals("melk", spaced.item)
    }

    @Test
    fun `normalizes case diacritics and preparation qualifiers`() {
        val creme = IngredientNormalizer.normalize("Crème fraîche")!!
        assertEquals("creme fraiche", creme.item)
        assertNull(creme.quantity)

        val withPreparation = IngredientNormalizer.normalize("500 g bloem, gezeefd")!!
        assertEquals("bloem", withPreparation.item)
        assertEquals(listOf("gezeefd"), withPreparation.qualifiers)
    }

    @Test
    fun `keeps item when every token is a qualifier`() {
        val result = IngredientNormalizer.normalize("gehakt")!!

        assertEquals("gehakt", result.item)
        assertEquals(emptyList<String>(), result.qualifiers)
    }

    @Test
    fun `keeps gehakt as an ingredient noun while extracting gehakte as a qualifier`() {
        val mincedMeat = IngredientNormalizer.normalize("500 g gemengd gehakt")!!
        assertEquals("gemengd gehakt", mincedMeat.item)
        assertEquals(emptyList<String>(), mincedMeat.qualifiers)

        val choppedOnion = IngredientNormalizer.normalize("1 gehakte ui")!!
        assertEquals("ui", choppedOnion.item)
        assertEquals(listOf("gehakte"), choppedOnion.qualifiers)
    }

    @Test
    fun `does not parse hyphenated numeric ingredient names as quantities`() {
        val spice = IngredientNormalizer.normalize("5-spice kruiden")!!

        assertNull(spice.quantity)
        assertNull(spice.unit)
        assertEquals("5 spice kruiden", spice.item)

        val drink = IngredientNormalizer.normalize("7-up")!!

        assertNull(drink.quantity)
        assertEquals("7 up", drink.item)

        val range = IngredientNormalizer.normalize("1-2 tl zout")!!

        assertEquals(1.0, range.quantity!!, 0.0)
        assertEquals("tl", range.unit)
        assertEquals("zout", range.item)

        val attachedName = IngredientNormalizer.normalize("7Up")!!

        assertNull(attachedName.quantity)
        assertEquals("7up", attachedName.item)
    }

    @Test
    fun `does not parse hyphenated ingredient names as units`() {
        val pakChoi = IngredientNormalizer.normalize("2 pak-choi")!!

        assertEquals(2.0, pakChoi.quantity!!, 0.0)
        assertNull(pakChoi.unit)
        assertEquals("pak choi", pakChoi.item)

        val spacedPakChoi = IngredientNormalizer.normalize("2 pak choi")!!

        assertEquals(2.0, spacedPakChoi.quantity!!, 0.0)
        assertNull(spacedPakChoi.unit)
        assertEquals("pak choi", spacedPakChoi.item)

        val packet = IngredientNormalizer.normalize("2 pak rijst")!!

        assertEquals(2.0, packet.quantity!!, 0.0)
        assertEquals("pak", packet.unit)
        assertEquals("rijst", packet.item)

        val percentage = IngredientNormalizer.normalize("100% pindakaas")!!

        assertNull(percentage.quantity)
        assertNull(percentage.unit)
        assertEquals("100 pindakaas", percentage.item)
    }

    @Test
    fun `preserves digits in quantity-bearing alphanumeric ingredient names`() {
        val result = IngredientNormalizer.normalize("2 7Up")!!

        assertEquals(2.0, result.quantity!!, 0.0)
        assertNull(result.unit)
        assertEquals("7up", result.item)
        assertEquals(emptyList<String>(), result.qualifiers)
    }

    @Test
    fun `parses quantity without an item`() {
        val result = IngredientNormalizer.normalize("500g")!!

        assertEquals(500.0, result.quantity!!, 0.0)
        assertEquals("g", result.unit)
        assertEquals("", result.item)
    }

    @Test
    fun `returns null for blank input`() {
        assertNull(IngredientNormalizer.normalize(""))
        assertNull(IngredientNormalizer.normalize("   "))
    }
}
