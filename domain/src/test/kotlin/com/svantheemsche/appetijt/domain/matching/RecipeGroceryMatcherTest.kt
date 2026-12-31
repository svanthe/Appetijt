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

import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeGroceryMatcherTest {

    private fun item(
        tan: String,
        name: String,
        category: String = "Overig",
        sku: String = "SKU_$tan"
    ) = GroceryItem(
        skuId = sku,
        technicalArticleNumber = tan,
        nameShort = name,
        mainCategory = category,
        unitOfMeasure = "STK",
        standardUnitSize = 1.0
    )

    private fun assertMatched(result: IngredientMatchResult): IngredientMatchResult.Matched {
        assertTrue("Expected a match, got $result", result is IngredientMatchResult.Matched)
        return result as IngredientMatchResult.Matched
    }

    private fun assertManual(result: IngredientMatchResult): IngredientMatchResult.Manual {
        assertTrue("Expected manual fallback, got $result", result is IngredientMatchResult.Manual)
        return result as IngredientMatchResult.Manual
    }

    @Test
    fun `matches exact TAN from ingredient text before fuzzy matching`() {
        val catalog = listOf(
            item("26444", "BONI PANNENK 600G", "Charcuterie"),
            item("999", "BLOEM", "Droge voeding")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("500g bloem TAN: 26444", catalog))

        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("26444", result.groceryItem.technicalArticleNumber)
        assertEquals(1.0, result.score, 0.0)
    }

    @Test
    fun `matches explicit TAN argument`() {
        val catalog = listOf(item("abc-1", "Whatever"))

        val result = assertMatched(
            RecipeGroceryMatcher.match("500g bloem", catalog, technicalArticleNumber = " abc-1 ")
        )

        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("abc-1", result.groceryItem.technicalArticleNumber)
        assertEquals("abc-1", result.normalized.technicalArticleNumber)
    }

    @Test
    fun `matches a bare numeric TAN in the ingredient text`() {
        val catalog = listOf(item("26444", "BONI PANNENK 600G"))

        val result = assertMatched(RecipeGroceryMatcher.match("26444", catalog))

        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("26444", result.groceryItem.technicalArticleNumber)
        assertEquals("26444", result.normalized.technicalArticleNumber)
        assertNull(result.normalized.quantity)
    }

    @Test
    fun `matches a bullet-prefixed bare numeric TAN while preserving leading zeros`() {
        val catalog = listOf(item("00123", "BONI PANNENK 600G"))

        val result = assertMatched(RecipeGroceryMatcher.match("• 26444", listOf(item("26444", "BONI PANNENK 600G"))))
        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("26444", result.groceryItem.technicalArticleNumber)
        assertNull(result.normalized.quantity)

        val leadingZeros = assertMatched(RecipeGroceryMatcher.match("• 00123", catalog))
        assertEquals(MatchMethod.EXACT_TAN, leadingZeros.method)
        assertEquals("00123", leadingZeros.groceryItem.technicalArticleNumber)
        assertEquals("00123", leadingZeros.normalized.technicalArticleNumber)
    }

    @Test
    fun `reports unknown TAN when there is no ingredient name to fuzzy match`() {
        val result = assertManual(
            RecipeGroceryMatcher.match("TAN 00000", listOf(item("26444", "BLOEM")))
        )

        assertEquals(ManualMatchReason.TAN_NOT_FOUND, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `falls back to fuzzy matching when a TAN is unknown but item text exists`() {
        val catalog = listOf(item("999", "BLOEM", "Droge voeding"))

        val result = assertMatched(
            RecipeGroceryMatcher.match("500g bloem TAN 00000", catalog)
        )

        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, result.method)
        assertEquals("999", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `filters fuzzy candidates by inferred category before ranking`() {
        val catalog = listOf(
            item("TAN1", "MELK", "Dranken"),
            item("TAN2", "HALFVOLLE MELK", "Zuivel")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("250 ml melk", catalog))

        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, result.method)
        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `returns manual fallback with suggestions when category hint excludes all candidates`() {
        val milk = item("TAN1", "MELK", "Dranken")

        val result = assertManual(
            RecipeGroceryMatcher.match("250 ml melk", listOf(milk))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(listOf(milk), result.suggestions)
    }

    @Test
    fun `ranks matching qualifiers ahead of plain ingredient names`() {
        val plain = item("TAN1", "BLOEM", "Droge voeding")
        val wholeWheat = item("TAN2", "VOLKOREN BLOEM 1KG", "Droge voeding")

        val result = assertMatched(
            RecipeGroceryMatcher.match("500g volkoren bloem", listOf(plain, wholeWheat))
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
        assertEquals(listOf(plain), result.alternatives)
    }

    @Test
    fun `prefers shorter plain product name for an unqualified ingredient`() {
        val plain = item("TAN1", "BLOEM", "Droge voeding")
        val wholeWheat = item("TAN2", "VOLKOREN BLOEM 1KG", "Droge voeding")

        val result = assertMatched(
            RecipeGroceryMatcher.match("500g bloem", listOf(wholeWheat, plain))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches measurement words without a quantity`() {
        val catalog = listOf(item("TAN1", "ZOUT", "Droge voeding"))

        val result = assertMatched(RecipeGroceryMatcher.match("snufje zout", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches Dutch plural pears against a singular catalog name`() {
        val catalog = listOf(item("TAN1", "PEER", "Groenten en fruit"))

        val result = assertMatched(RecipeGroceryMatcher.match("2 peren", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `preserves product-defining parenthetical text for variant ranking`() {
        val catalog = listOf(
            item("TAN1", "BLOEM", "Droge voeding", "SKU1"),
            item("TAN2", "ZELFRIJZENDE BLOEM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("500 g bloem (zelfrijzend)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `preserves parenthetical qualifier for variant ranking`() {
        val catalog = listOf(
            item("TAN1", "BLOEM", "Droge voeding", "SKU1"),
            item("TAN2", "VOLKOREN BLOEM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("500 g bloem (volkoren)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps canned drinks in their drink category`() {
        val catalog = listOf(item("TAN1", "BIER", "Dranken"))

        val result = assertMatched(RecipeGroceryMatcher.match("1 blik bier", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `uses qualifier to match fresh peppers instead of seasoning`() {
        val catalog = listOf(
            item("TAN1", "PEPER", "Droge voeding", "SKU1"),
            item("TAN2", "RODE PEPER", "Groenten en fruit", "SKU2")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("1 rode peper", catalog))

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches dried herbs in dry goods instead of the fresh produce variant`() {
        val catalog = listOf(
            item("TAN1", "BASILICUM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE BASILICUM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("1 tl gedroogde basilicum", catalog))

        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, result.method)
        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not apply the dried category override to negated dried qualifiers`() {
        val catalog = listOf(
            item("TAN1", "BASILICUM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE BASILICUM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("basilicum (niet gedroogd)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps fresh products eligible when a parenthetical permits fresh or dried`() {
        val freshThyme = item("TAN1", "TIJM", "Groenten en fruit")

        val result = assertMatched(
            RecipeGroceryMatcher.match("tijm (vers of gedroogd)", listOf(freshThyme))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)

        val driedThyme = item("TAN2", "GEDROOGDE TIJM", "Droge voeding")

        val driedResult = assertMatched(
            RecipeGroceryMatcher.match("tijm (vers of gedroogd)", listOf(driedThyme))
        )

        assertEquals("TAN2", driedResult.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `blocks products with inflected or synonymous negated descriptors`() {
        val freshThyme = item("TAN1", "VERSE TIJM", "Groenten en fruit")
        val freshManual = assertManual(
            RecipeGroceryMatcher.match("tijm (niet vers)", listOf(freshThyme))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, freshManual.reason)

        val frozenPeas = item("TAN2", "BEVROREN ERWTEN", "Diepvries")
        val frozenManual = assertManual(
            RecipeGroceryMatcher.match("erwten (niet diepvries)", listOf(frozenPeas))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, frozenManual.reason)
    }

    @Test
    fun `canonicalizes inflected negated descriptors for blocking and scoring`() {
        val catalog = listOf(
            item("TAN1", "GERASPTE KAAS", "Zuivel", "SKU1"),
            item("TAN2", "NIET GERASPTE KAAS", "Zuivel", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("kaas (niet geraspt)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches ingredient after stripping dimension measurement`() {
        val catalog = listOf(item("TAN1", "GEMBER", "Groenten en fruit"))

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 stuk gember 2cm", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `prefers product variant when descriptor starts with a preposition`() {
        val catalog = listOf(
            item("TAN1", "TONIJN", "Vis", "SKU1"),
            item("TAN2", "TONIJN IN OLIE", "Vis", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("tonijn (in olie, uitgelekt)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not treat freshly dried as permitting a fresh product`() {
        val catalog = listOf(
            item("TAN1", "TIJM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE TIJM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("vers gedroogde tijm", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)

        val freshOnly = item("TAN1", "TIJM", "Groenten en fruit")
        val manual = assertManual(
            RecipeGroceryMatcher.match("vers gedroogde tijm", listOf(freshOnly))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, manual.reason)

        val accented = assertMatched(
            RecipeGroceryMatcher.match("vérs gedroogde tijm", catalog)
        )

        assertEquals("TAN2", accented.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not auto-match canned tomatoes when fresh or dried is requested`() {
        val cannedTomatoes = item("TAN1", "TOMATEN", "Conserven")

        val result = assertManual(
            RecipeGroceryMatcher.match(
                "tomaten (vers of gedroogd)",
                listOf(cannedTomatoes)
            )
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(listOf(cannedTomatoes), result.suggestions)
    }

    @Test
    fun `does not infer fresh pepper from a preparation instruction operand`() {
        val catalog = listOf(
            item("TAN1", "PEPER", "Droge voeding", "SKU1"),
            item("TAN2", "RODE PEPER", "Groenten en fruit", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 tl peper (over fijngesneden rode paprika)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)

        val operandResult = assertMatched(
            RecipeGroceryMatcher.match("1 tl peper (over rode paprika in blokjes)", catalog)
        )

        assertEquals("TAN1", operandResult.groceryItem.technicalArticleNumber)

        val prefixedOperandResult = assertMatched(
            RecipeGroceryMatcher.match(
                "1 tl peper (op rode paprika in blokjes strooien)",
                catalog
            )
        )

        assertEquals("TAN1", prefixedOperandResult.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps frozen category when an earlier note is negated`() {
        val catalog = listOf(
            item("TAN1", "ERWTEN", "Groenten en fruit", "SKU1"),
            item("TAN2", "BEVROREN ERWTEN", "Diepvries", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("300 g erwten (niet optioneel, bevroren)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not rank a product with an explicitly negated descriptor`() {
        val catalog = listOf(
            item("TAN1", "KAAS", "Zuivel", "SKU1"),
            item("TAN2", "KAAS GERASPT", "Zuivel", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("200 g kaas (niet geraspt maar in blokjes)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)

        val gratedOnly = item("TAN2", "KAAS GERASPT", "Zuivel")
        val manual = assertManual(
            RecipeGroceryMatcher.match("200 g kaas (niet geraspt)", listOf(gratedOnly))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, manual.reason)
    }

    @Test
    fun `keeps negated fresh out of the next comma-separated descriptor`() {
        val catalog = listOf(
            item("TAN1", "TIJM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE TIJM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("tijm (niet vers, gedroogd)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `prefers product variant that matches an explicit negative phrase`() {
        val catalog = listOf(
            item("TAN1", "BIER", "Dranken", "SKU1"),
            item("TAN2", "NIET-ALCOHOLISCH BIER", "Dranken", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("bier (niet alcoholisch)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches exact product names that contain a negated descriptor`() {
        val nonAlcoholicBeer = item("TAN1", "NIET-ALCOHOLISCH BIER", "Dranken")

        val result = assertMatched(
            RecipeGroceryMatcher.match("niet-alcoholisch bier", listOf(nonAlcoholicBeer))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
        assertEquals(1.0, result.score, 0.0)
    }

    @Test
    fun `allows a descriptor that is both permitted and negated`() {
        val gratedCheese = item("TAN2", "KAAS GERASPT", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match(
                "200 g kaas (geraspt of niet geraspt)",
                listOf(gratedCheese)
            )
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `treats negated fresh qualifier as not requesting fresh produce`() {
        val catalog = listOf(
            item("TAN1", "TIJM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE TIJM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("tijm (gedroogd, niet vers)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `prefers fresh produce for a negated frozen storage descriptor`() {
        val catalog = listOf(
            item("TAN1", "ERWTEN", "Groenten en fruit", "SKU1"),
            item("TAN2", "DIEPVRIES ERWTEN", "Diepvries", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("300 g erwten (niet bevroren en afgespoeld)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches multipack water with a decimal package size`() {
        val water = item("TAN1", "WATER", "Dranken")

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 pak water 6x1,5l", listOf(water))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps standalone fijngemalen descriptor for product ranking`() {
        val catalog = listOf(
            item("TAN1", "KOFFIE BONEN", "Ontbijt", "SKU1"),
            item("TAN2", "FIJNGEMALEN KOFFIE", "Ontbijt", "SKU2")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("koffie (fijngemalen)", catalog))

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps qualifier before preparation instruction in the same parenthetical`() {
        val catalog = listOf(
            item("TAN1", "GEZOUTEN BOTER", "Zuivel", "SKU1"),
            item("TAN2", "ONGEZOUTEN BOTER", "Zuivel", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("200 g boter (ongezouten in blokjes van 1 cm)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `ignores garnish note content for category inference`() {
        val egg = item("TAN1", "EI", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 ei (voor garnering van de salade)", listOf(egg))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `preserves negation scope for descriptors in parentheticals`() {
        val catalog = listOf(
            item("TAN1", "GEZOUTEN BOTER", "Zuivel", "SKU1"),
            item("TAN2", "ONGEZOUTEN BOTER", "Zuivel", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("boter (zacht, niet te zacht, ongezouten)", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps seasoning category for freshly ground pepper`() {
        val catalog = listOf(
            item("TAN1", "PEPER", "Droge voeding", "SKU1"),
            item("TAN2", "RODE PEPER", "Groenten en fruit", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 tl peper (vers gemalen, naar smaak)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `strips attached package sizes from ingredient matching`() {
        val cannedTomatoes = item("TAN1", "TOMATEN", "Conserven")

        val result = assertMatched(
            RecipeGroceryMatcher.match("1 blik tomaten 400g", listOf(cannedTomatoes))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches negated product descriptors against opposite qualifiers`() {
        val unsweetened = item("TAN1", "AMANDELMELK NIET GEZOET", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match("amandelmelk (ongezoet)", listOf(unsweetened))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches inline negated descriptors`() {
        val unsweetened = item("TAN1", "AMANDELMELK NIET GEZOET", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match("amandelmelk niet gezoet", listOf(unsweetened))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `negates either side of a contradictory qualifier pair`() {
        val saltedButter = item("TAN1", "GEZOUTEN BOTER", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match("boter (niet ongezouten)", listOf(saltedButter))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not auto-match unsupported negated storage qualifiers`() {
        val frozenPeas = item("TAN1", "BEVROREN ERWTEN", "Diepvries")

        val result = assertManual(
            RecipeGroceryMatcher.match("300 g niet bevroren erwten", listOf(frozenPeas))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
    }

    @Test
    fun `matches permitted alternative clause in a note parenthetical`() {
        val unsaltedButter = item("TAN1", "ONGEZOUTEN BOTER", "Zuivel")

        val result = assertMatched(
            RecipeGroceryMatcher.match(
                "boter (gezouten, of ongezouten naar smaak)",
                listOf(unsaltedButter)
            )
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps standalone gemalen descriptor for product ranking`() {
        val catalog = listOf(
            item("TAN1", "KOFFIE BONEN", "Ontbijt", "SKU1"),
            item("TAN2", "GEMALEN KOFFIE", "Ontbijt", "SKU2")
        )

        val result = assertMatched(RecipeGroceryMatcher.match("koffie (gemalen)", catalog))

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches repeated inline negations`() {
        val unsaltedUnsweetened = item("TAN1", "PINDAS NIET GEZOUTEN NIET GEZOET", "Droge voeding")

        val result = assertMatched(
            RecipeGroceryMatcher.match(
                "pindas (niet gezouten, niet gezoet)",
                listOf(unsaltedUnsweetened)
            )
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps item category when a digit-bearing parenthetical has free text`() {
        val tuna = item("TAN1", "TONIJN", "Vis")

        val result = assertMatched(
            RecipeGroceryMatcher.match("200 g tonijn (1 blik, in olijfolie)", listOf(tuna))
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `preserves negated dried qualifiers in numeric parentheticals`() {
        val catalog = listOf(
            item("TAN1", "BASILICUM", "Groenten en fruit", "SKU1"),
            item("TAN2", "GEDROOGDE BASILICUM", "Droge voeding", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("basilicum (niet gedroogd, 10 g)", catalog)
        )

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `keeps non-produce categories for dried ingredients`() {
        val curedHam = item("TAN1", "GEDROOGDE HAM", "Charcuterie")

        val result = assertMatched(
            RecipeGroceryMatcher.match("100 g gedroogde ham", listOf(curedHam))
        )

        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, result.method)
        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not auto-match a contradictory qualifier variant`() {
        val saltedButter = item("TAN1", "GEZOUTEN BOTER", "Zuivel")

        val result = assertManual(
            RecipeGroceryMatcher.match("ongezouten boter", listOf(saltedButter))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `allows either variant when the ingredient permits both contradictory qualifiers`() {
        val catalog = listOf(
            item("TAN1", "GEZOUTEN BOTER", "Zuivel", "SKU1"),
            item("TAN2", "ONGEZOUTEN BOTER", "Zuivel", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("boter (gezouten of ongezouten, naar smaak)", catalog)
        )

        assertTrue(result.groceryItem.technicalArticleNumber in setOf("TAN1", "TAN2"))
    }

    @Test
    fun `uses packaging hint to match canned tomatoes instead of fresh tomatoes`() {
        val catalog = listOf(
            item("TAN1", "TOMAAT", "Groenten en fruit", "SKU1"),
            item("TAN2", "TOMATEN", "Conserven", "SKU2")
        )

        val canned = assertMatched(RecipeGroceryMatcher.match("1 blik tomaten", catalog))
        assertEquals("TAN2", canned.groceryItem.technicalArticleNumber)

        val fresh = assertMatched(RecipeGroceryMatcher.match("2 tomaten", catalog))
        assertEquals("TAN1", fresh.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `falls back to manual when a canned ingredient has no canned candidate`() {
        val fresh = item("TAN1", "TOMAAT", "Groenten en fruit")

        val result = assertManual(
            RecipeGroceryMatcher.match("1 blik tomaten", listOf(fresh))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(listOf(fresh), result.suggestions)
    }

    @Test
    fun `matches Dutch plural form against a singular catalog name`() {
        val catalog = listOf(item("TAN1", "TOMAAT", "Groenten en fruit"))

        val result = assertMatched(RecipeGroceryMatcher.match("2 tomaten", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
        assertTrue(result.score >= RecipeGroceryMatcher.MIN_AUTO_MATCH_SCORE)
    }

    @Test
    fun `matches abbreviated catalog product names fuzzily`() {
        val catalog = listOf(item("TAN1", "BONI PANNENK 600G"))

        val result = assertMatched(RecipeGroceryMatcher.match("2 pannenkoeken", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `does not auto-match a short ingredient as a suffix of a longer product`() {
        val catalog = listOf(item("TAN1", "PANEERMEEL", "Droge voeding"))

        val result = assertManual(RecipeGroceryMatcher.match("100 g meel", catalog))

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(listOf("PANEERMEEL"), result.suggestions.map { it.nameShort })
    }

    @Test
    fun `prefers frozen product when ingredient has a storage qualifier`() {
        val catalog = listOf(
            item("TAN1", "ERWTEN", "Groenten en fruit", "SKU1"),
            item("TAN2", "DIEPVRIES ERWTEN", "Diepvries", "SKU2")
        )

        val result = assertMatched(
            RecipeGroceryMatcher.match("300 g diepvries erwten", catalog)
        )

        assertEquals("TAN2", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `falls back to manual with at most five ranked suggestions`() {
        val catalog = (1..7).map { index ->
            item("TAN$index", "BLOEM $index", "Droge voeding", "SKU$index")
        }

        val result = assertManual(RecipeGroceryMatcher.match("500g bl", catalog))

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(RecipeGroceryMatcher.MAX_MANUAL_SUGGESTIONS, result.suggestions.size)
        assertEquals(listOf("SKU1", "SKU2", "SKU3", "SKU4", "SKU5"), result.suggestions.map { it.skuId })
    }

    @Test
    fun `matches alphanumeric ingredient names that follow a quantity`() {
        val catalog = listOf(item("TAN1", "7UP", "Dranken"))

        val result = assertMatched(RecipeGroceryMatcher.match("2 7Up", catalog))

        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
        assertEquals("7up", result.normalized.item)
    }

    @Test
    fun `returns manual result for blank ingredient`() {
        val result = assertManual(RecipeGroceryMatcher.match("   ", listOf(item("TAN1", "BLOEM"))))

        assertEquals("   ", result.rawIngredient)
        assertNull(result.normalized)
        assertEquals(ManualMatchReason.BLANK_INGREDIENT, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `matches an explicit TAN even when ingredient text is blank`() {
        val catalog = listOf(item("TAN1", "BLOEM", "Droge voeding"))

        val result = assertMatched(
            RecipeGroceryMatcher.match("   ", catalog, technicalArticleNumber = "TAN1")
        )

        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
        assertEquals("TAN1", result.normalized.technicalArticleNumber)
        assertEquals("", result.normalized.item)
    }

    @Test
    fun `falls back to manual when explicit TAN with blank ingredient is unknown`() {
        val result = assertManual(
            RecipeGroceryMatcher.match("", listOf(item("TAN1", "BLOEM")), technicalArticleNumber = "TAN2")
        )

        assertEquals(ManualMatchReason.TAN_NOT_FOUND, result.reason)
        assertNull(result.normalized?.quantity)
    }

    @Test
    fun `does not auto-match minced meat to a different product when gehakt is the noun`() {
        val catalog = listOf(
            item("TAN1", "GEMENGD SOEPVLEES", "Colruyt-beenhouwerij"),
            item("TAN2", "GEHAKT", "Colruyt-beenhouwerij", "SKU2")
        )

        val result = assertManual(
            RecipeGroceryMatcher.match("500 g gemengd gehakt", catalog)
        )

        assertEquals("gemengd gehakt", result.normalized?.item)
        assertEquals("GEHAKT", result.suggestions.first().nameShort)
    }

    @Test
    fun `returns manual result when quantity has no item`() {
        val result = assertManual(RecipeGroceryMatcher.match("500g", listOf(item("TAN1", "BLOEM"))))

        assertEquals(ManualMatchReason.BLANK_INGREDIENT, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `returns manual result for empty catalog`() {
        val result = assertManual(RecipeGroceryMatcher.match("500g bloem", emptyList()))

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `matchAll preserves input order and blank handling`() {
        val catalog = listOf(item("TAN1", "BLOEM", "Droge voeding"))

        val results = RecipeGroceryMatcher.matchAll(listOf("500g bloem", " "), catalog)

        assertEquals(2, results.size)
        assertMatched(results[0])
        assertEquals(ManualMatchReason.BLANK_INGREDIENT, assertManual(results[1]).reason)
    }

    @Test
    fun `rejects recipe lines longer than the limit`() {
        val longLine = "500g bloem " + "x".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH)

        val result = assertManual(
            RecipeGroceryMatcher.match(longLine, listOf(item("TAN1", "BLOEM", "Droge voeding")))
        )

        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, result.reason)
        assertNull(result.normalized)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, result.rawIngredient.length)
    }

    @Test
    fun `rejects lines marked as truncated without matching`() {
        val result = assertManual(
            RecipeGroceryMatcher.match(
                "500g bloem…",
                listOf(item("TAN1", "BLOEM", "Droge voeding"))
            )
        )

        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, result.reason)
        assertNull(result.normalized)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }
}
