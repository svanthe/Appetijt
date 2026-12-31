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
    fun `keeps recognized qualifiers in a parenthetical that also contains preparation notes`() {
        val result = IngredientNormalizer.normalize("1 peper (rood, in ringen)")!!

        assertEquals(1.0, result.quantity!!, 0.0)
        assertEquals("peper", result.item)
        assertEquals(listOf("rood"), result.qualifiers)
    }

    @Test
    fun `ignores preparation phrases in mixed parentheticals`() {
        val result = IngredientNormalizer.normalize("1 tl peper (vers gemalen, naar smaak)")!!

        assertEquals("peper", result.item)
        assertEquals(emptyList<String>(), result.qualifiers)
    }

    @Test
    fun `keeps complete descriptor segments in mixed parentheticals`() {
        val basil = IngredientNormalizer.normalize("basilicum (niet gedroogd, in ringen)")!!

        assertEquals("basilicum", basil.item)
        assertEquals(listOf("niet", "gedroogd"), basil.qualifiers)

        val flour = IngredientNormalizer.normalize("bloem (zelfrijzend, fijngemalen)")!!

        assertEquals("bloem", flour.item)
        assertEquals(listOf("zelfrijzend"), flour.qualifiers)
    }

    @Test
    fun `keeps inline negation attached to qualifiers`() {
        val result = IngredientNormalizer.normalize("amandelmelk niet gezoet")!!

        assertEquals("amandelmelk", result.item)
        assertEquals(listOf("niet", "gezoet"), result.qualifiers)
    }

    @Test
    fun `preserves negations in numeric and alternative parentheticals`() {
        val numeric = IngredientNormalizer.normalize("basilicum (niet gedroogd, 10 g)")!!

        assertEquals("basilicum", numeric.item)
        assertEquals(listOf("niet", "gedroogd"), numeric.qualifiers)

        val alternatives = IngredientNormalizer.normalize("boter (gezouten, of ongezouten naar smaak)")!!

        assertEquals("boter", alternatives.item)
        assertEquals(listOf("gezouten", "ongezouten"), alternatives.qualifiers)
    }

    @Test
    fun `keeps standalone gemalen descriptor and repeated negations`() {
        val groundCoffee = IngredientNormalizer.normalize("koffie (gemalen)")!!

        assertEquals("koffie", groundCoffee.item)
        assertEquals(listOf("gemalen"), groundCoffee.qualifiers)

        val finelyGroundCoffee = IngredientNormalizer.normalize("koffie (fijngemalen)")!!

        assertEquals("koffie", finelyGroundCoffee.item)
        assertEquals(listOf("fijngemalen"), finelyGroundCoffee.qualifiers)

        val repeatedNegation = IngredientNormalizer.normalize("pindas (niet gezouten, niet gezoet)")!!

        assertEquals("pindas", repeatedNegation.item)
        assertEquals(listOf("niet", "gezouten", "niet", "gezoet"), repeatedNegation.qualifiers)
    }

    @Test
    fun `keeps qualifier before a preparation instruction in the same parenthetical`() {
        val butter = IngredientNormalizer.normalize("200 g boter (ongezouten in blokjes van 1 cm)")!!

        assertEquals("boter", butter.item)
        assertEquals(listOf("ongezouten"), butter.qualifiers)
    }

    @Test
    fun `ignores descriptors inside trailing notes and preparation instruction operands`() {
        val garnish = IngredientNormalizer.normalize(
            "1 tl peper (voor garnering van rode paprika in blokjes)"
        )!!

        assertEquals("peper", garnish.item)
        assertEquals(emptyList<String>(), garnish.qualifiers)

        val preparation = IngredientNormalizer.normalize(
            "1 tl peper (over fijngesneden rode paprika)"
        )!!

        assertEquals("peper", preparation.item)
        assertEquals(emptyList<String>(), preparation.qualifiers)

        val operand = IngredientNormalizer.normalize(
            "1 tl peper (over rode paprika in blokjes)"
        )!!

        assertEquals("peper", operand.item)
        assertEquals(emptyList<String>(), operand.qualifiers)

        val prefixedOperand = IngredientNormalizer.normalize(
            "1 tl peper (op rode paprika in blokjes strooien)"
        )!!

        assertEquals("peper", prefixedOperand.item)
        assertEquals(emptyList<String>(), prefixedOperand.qualifiers)
    }

    @Test
    fun `keeps product descriptor that starts with a preposition`() {
        val tuna = IngredientNormalizer.normalize("tonijn (in olie, uitgelekt)")!!

        assertEquals("tonijn", tuna.item)
        assertEquals(listOf("olie"), tuna.qualifiers)
    }

    @Test
    fun `detects freshly dried modifier after diacritic folding`() {
        val thyme = IngredientNormalizer.normalize("vérs gedroogde tijm")!!

        assertEquals("tijm", thyme.item)
        assertEquals(listOf("gedroogde"), thyme.qualifiers)

        val alternative = IngredientNormalizer.normalize("tijm (vers of gedroogd)")!!

        assertEquals("tijm", alternative.item)
        assertEquals(listOf("vers", "gedroogd"), alternative.qualifiers)

        val separated = IngredientNormalizer.normalize("tijm (niet vers, gedroogd)")!!

        assertEquals("tijm", separated.item)
        assertEquals(listOf("niet", "vers", "gedroogd"), separated.qualifiers)
    }

    @Test
    fun `discards a note together with its negation`() {
        val peas = IngredientNormalizer.normalize("300 g erwten (niet optioneel, bevroren)")!!

        assertEquals("erwten", peas.item)
        assertEquals(listOf("bevroren"), peas.qualifiers)
    }

    @Test
    fun `keeps explicit negation of an unsupported descriptor`() {
        val cheese = IngredientNormalizer.normalize("200 g kaas (niet geraspt maar in blokjes)")!!

        assertEquals("kaas", cheese.item)
        assertEquals(listOf("niet", "geraspt"), cheese.qualifiers)
    }

    @Test
    fun `preserves negated storage descriptors in preparation segments`() {
        val peas = IngredientNormalizer.normalize("300 g erwten (niet bevroren en afgespoeld)")!!

        assertEquals("erwten", peas.item)
        assertEquals(listOf("niet", "bevroren"), peas.qualifiers)
    }

    @Test
    fun `discards garnish note content instead of treating it as a qualifier`() {
        val egg = IngredientNormalizer.normalize("1 ei (voor garnering van de salade)")!!

        assertEquals("ei", egg.item)
        assertEquals(emptyList<String>(), egg.qualifiers)

        val unsaltedButter = IngredientNormalizer.normalize("boter (ongezouten naar smaak)")!!

        assertEquals("boter", unsaltedButter.item)
        assertEquals(listOf("ongezouten"), unsaltedButter.qualifiers)
    }

    @Test
    fun `keeps negation attached to its own descriptor in parentheticals`() {
        val result = IngredientNormalizer.normalize("boter (zacht, niet te zacht, ongezouten)")!!

        assertEquals("boter", result.item)
        assertEquals(listOf("zacht", "niet", "zacht", "ongezouten"), result.qualifiers)
    }

    @Test
    fun `keeps only recognized qualifiers in digit-bearing parentheticals`() {
        val result = IngredientNormalizer.normalize("200 g tonijn (1 blik, in olijfolie)")!!

        assertEquals("tonijn", result.item)
        assertEquals(emptyList<String>(), result.qualifiers)
    }

    @Test
    fun `strips multipack measurements after a quantity`() {
        val result = IngredientNormalizer.normalize("1 pak rijst 2x125g")!!

        assertEquals(1.0, result.quantity!!, 0.0)
        assertEquals("pak", result.unit)
        assertEquals("rijst", result.item)

        val decimal = IngredientNormalizer.normalize("1 pak water 6x1,5l")!!

        assertEquals(1.0, decimal.quantity!!, 0.0)
        assertEquals("pak", decimal.unit)
        assertEquals("water", decimal.item)
    }

    @Test
    fun `strips attached package sizes after a quantity`() {
        val result = IngredientNormalizer.normalize("1 blik tomaten 400g")!!

        assertEquals(1.0, result.quantity!!, 0.0)
        assertEquals("blik", result.unit)
        assertEquals("tomaten", result.item)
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
    fun `strips dimension measurements while preserving numeric names`() {
        val ginger = IngredientNormalizer.normalize("1 stuk gember 2cm")!!

        assertEquals(1.0, ginger.quantity!!, 0.0)
        assertEquals("stuk", ginger.unit)
        assertEquals("gember", ginger.item)

        val millimeter = IngredientNormalizer.normalize("1 stuk gember 5mm")!!

        assertEquals("gember", millimeter.item)
    }

    @Test
    fun `preserves alphanumeric ingredient names after a quantity`() {
        val result = IngredientNormalizer.normalize("2 7Up")!!

        assertEquals(2.0, result.quantity!!, 0.0)
        assertNull(result.unit)
        assertEquals("7up", result.item)
    }

    @Test
    fun `does not parse hyphenated ingredient names as units`() {
        val pakChoi = IngredientNormalizer.normalize("2 pak-choi")!!

        assertEquals(2.0, pakChoi.quantity!!, 0.0)
        assertNull(pakChoi.unit)
        assertEquals("pak choi", pakChoi.item)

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
    fun `does not parse spaced compound ingredient names as units`() {
        val pakChoi = IngredientNormalizer.normalize("2 pak choi")!!

        assertEquals(2.0, pakChoi.quantity!!, 0.0)
        assertNull(pakChoi.unit)
        assertEquals("pak choi", pakChoi.item)

        val packet = IngredientNormalizer.normalize("2 pak rijst")!!

        assertEquals(2.0, packet.quantity!!, 0.0)
        assertEquals("pak", packet.unit)
        assertEquals("rijst", packet.item)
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
