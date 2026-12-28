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
    fun `matches a bullet-prefixed bare numeric TAN preserving leading zeros`() {
        val catalog = listOf(item("0026444", "BONI PANNENK 600G"))

        val result = assertMatched(RecipeGroceryMatcher.match("• 0026444", catalog))

        assertEquals(MatchMethod.EXACT_TAN, result.method)
        assertEquals("0026444", result.groceryItem.technicalArticleNumber)
        assertEquals("0026444", result.normalized.technicalArticleNumber)
        assertNull(result.normalized.quantity)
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
    fun `strips attached unit aliases without removing product names`() {
        val catalog = listOf(
            item("TAN1", "KNOFLOOK", "Groenten en fruit", "SKU1"),
            item("TAN2", "7UP", "Dranken", "SKU2"),
            item("TAN3", "3X", "Overig", "SKU3")
        )

        val garlic = assertMatched(RecipeGroceryMatcher.match("knoflook 2teentjes", catalog))
        assertEquals("SKU1", garlic.groceryItem.skuId)

        val productName = assertMatched(RecipeGroceryMatcher.match("2 7Up", catalog))
        assertEquals("SKU2", productName.groceryItem.skuId)

        val shortProduct = assertMatched(RecipeGroceryMatcher.match("3X", catalog))
        assertEquals("SKU3", shortProduct.groceryItem.skuId)

        val pakChoiCatalog = listOf(item("TAN4", "2 PAK CHOI", "Groenten en fruit", "SKU4"))
        val pakChoi = assertMatched(RecipeGroceryMatcher.match("2 pak choi", pakChoiCatalog))
        assertEquals("SKU4", pakChoi.groceryItem.skuId)

        val pakBloemCatalog = listOf(item("TAN5", "2 PAK BLOEM", "Droge voeding", "SKU5"))
        val pakBloem = assertMatched(RecipeGroceryMatcher.match("2 pak bloem", pakBloemCatalog))
        assertEquals("SKU5", pakBloem.groceryItem.skuId)

        val cucumberCatalog = listOf(item("TAN6", "KOMKOMMER", "Groenten en fruit", "SKU6"))
        val cucumber = assertMatched(RecipeGroceryMatcher.match("2x komkommer", cucumberCatalog))
        assertEquals("SKU6", cucumber.groceryItem.skuId)

        val tomatoCatalog = listOf(item("TAN7", "TOMATEN", "Conserven", "SKU7"))
        val splitMultipack = assertMatched(
            RecipeGroceryMatcher.match("1 blik tomaten 2x 400g", tomatoCatalog)
        )
        assertEquals("SKU7", splitMultipack.groceryItem.skuId)
    }

    @Test
    fun `allows fresh or dried herb forms when both alternatives are listed`() {
        val freshOnly = listOf(item("TAN1", "VERSE BASILICUM", "Groenten en fruit"))
        val driedOnly = listOf(item("TAN2", "GEDROOGDE BASILICUM", "Droge voeding"))

        val freshResult = assertMatched(
            RecipeGroceryMatcher.match("basilicum (vers of gedroogd)", freshOnly)
        )
        assertEquals("TAN1", freshResult.groceryItem.technicalArticleNumber)

        val driedResult = assertMatched(
            RecipeGroceryMatcher.match("basilicum (vers of gedroogd)", driedOnly)
        )
        assertEquals("TAN2", driedResult.groceryItem.technicalArticleNumber)

        val strictDried = assertManual(
            RecipeGroceryMatcher.match("gedroogde basilicum", freshOnly)
        )
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, strictDried.reason)

        val pestoOnly = listOf(item("TAN3", "BASILICUM PESTO", "Conserven"))
        val pestoResult = assertManual(
            RecipeGroceryMatcher.match("basilicum (vers of gedroogd)", pestoOnly)
        )
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, pestoResult.reason)

        val negatedDried = assertManual(
            RecipeGroceryMatcher.match("verse basilicum (geen gedroogde)", driedOnly)
        )
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, negatedDried.reason)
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
    fun `does not auto-match opposite qualifiers`() {
        val salted = item("TAN1", "GEZOUTEN BOTER", "Zuivel")
        val result = assertManual(
            RecipeGroceryMatcher.match("ongezouten boter", listOf(salted))
        )

        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, result.reason)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `resolves negated qualifiers before contradiction checks`() {
        val unsalted = item("TAN1", "ONGEZOUTEN BOTER", "Zuivel")
        val negated = assertMatched(
            RecipeGroceryMatcher.match("boter (niet gezouten)", listOf(unsalted))
        )
        assertEquals("TAN1", negated.groceryItem.technicalArticleNumber)

        val negatedProduct = item("TAN2", "BOTER NIET GEZOUTEN", "Zuivel")
        val opposite = assertMatched(
            RecipeGroceryMatcher.match("ongezouten boter", listOf(negatedProduct))
        )
        assertEquals("TAN2", opposite.groceryItem.technicalArticleNumber)

        val inlineNegated = assertMatched(
            RecipeGroceryMatcher.match("200 g niet gezouten boter", listOf(unsalted))
        )
        assertEquals("TAN1", inlineNegated.groceryItem.technicalArticleNumber)

        val doubleNegated = assertMatched(
            RecipeGroceryMatcher.match(
                "pindakaas (niet gezouten, niet gezoet, optioneel)",
                listOf(item("TAN3", "ONGEZOUTEN ONGEZOET PINDAKAAS", "Ontbijt"))
            )
        )
        assertEquals("TAN3", doubleNegated.groceryItem.technicalArticleNumber)

        val noNoteDoubleNegated = assertMatched(
            RecipeGroceryMatcher.match(
                "pindakaas (niet gezouten, niet gezoet)",
                listOf(item("TAN4", "ONGEZOUTEN ONGEZOET PINDAKAAS", "Ontbijt"))
            )
        )
        assertEquals("TAN4", noNoteDoubleNegated.groceryItem.technicalArticleNumber)

        val notGrated = assertManual(
            RecipeGroceryMatcher.match(
                "200 g niet geraspte kaas",
                listOf(item("TAN5", "GERASPTE KAAS", "Zuivel"))
            )
        )
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, notGrated.reason)

        val notGratedShortForm = assertManual(
            RecipeGroceryMatcher.match(
                "200 g niet geraspt kaas",
                listOf(item("TAN6", "GERASPTE KAAS", "Zuivel"))
            )
        )
        assertEquals(ManualMatchReason.NO_CONFIDENT_MATCH, notGratedShortForm.reason)

        val lactoseFreeMilk = assertMatched(
            RecipeGroceryMatcher.match(
                "melk",
                listOf(item("TAN7", "MELK ZONDER LACTOSE", "Zuivel"))
            )
        )
        assertEquals("TAN7", lactoseFreeMilk.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `rejects confidently matching a truncated ingredient line`() {
        val truncatedLine = IngredientLimits.sanitizeIngredientLines(
            listOf("500g bloem " + "x".repeat(600) + " ongezouten")
        ).single()

        val result = assertManual(
            RecipeGroceryMatcher.match(truncatedLine, listOf(item("TAN1", "BLOEM", "Droge voeding")))
        )

        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, result.reason)

        val sanitized = IngredientLimits.sanitizeIngredientLines(
            listOf("boter ".repeat(100))
        ).single()
        val normalized = IngredientNormalizer.normalize(sanitized)!!
        val normalizedResult = assertManual(
            RecipeGroceryMatcher.match(normalized, listOf(item("TAN2", "BOTER", "Zuivel")))
        )
        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, normalizedResult.reason)
    }

    @Test
    fun `allows either qualifier when the ingredient lists both alternatives`() {
        val salted = item("TAN1", "GEZOUTEN BOTER", "Zuivel")
        val unsalted = item("TAN2", "ONGEZOUTEN BOTER", "Zuivel")

        val saltedResult = assertMatched(
            RecipeGroceryMatcher.match("boter (gezouten of ongezouten)", listOf(salted))
        )
        assertEquals("TAN1", saltedResult.groceryItem.technicalArticleNumber)

        val unsaltedResult = assertMatched(
            RecipeGroceryMatcher.match("boter (gezouten of ongezouten)", listOf(unsalted))
        )
        assertEquals("TAN2", unsaltedResult.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches split multipack measurements without stripping product names`() {
        val catalog = listOf(item("TAN1", "TOMATEN", "Groenten en fruit"))

        val splitResult = assertMatched(RecipeGroceryMatcher.match("2x 400g tomaten", catalog))
        assertEquals("TAN1", splitResult.groceryItem.technicalArticleNumber)

        val attachedResult = assertMatched(RecipeGroceryMatcher.match("2x400g tomaten", catalog))
        assertEquals("TAN1", attachedResult.groceryItem.technicalArticleNumber)

        val productNameResult = assertMatched(
            RecipeGroceryMatcher.match("3X", listOf(item("TAN3", "3X", "Overig", "SKU3")))
        )
        assertEquals("TAN3", productNameResult.groceryItem.technicalArticleNumber)

        val qualifiedProductResult = assertMatched(
            RecipeGroceryMatcher.match(
                "1 3X 500ml light",
                listOf(item("TAN4", "BONI 3X 500ML LIGHT", "Overig", "SKU4"))
            )
        )
        assertEquals("TAN4", qualifiedProductResult.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `matches alphanumeric ingredient names with a quantity`() {
        val catalog = listOf(item("TAN1", "7UP", "Dranken"))

        val result = assertMatched(RecipeGroceryMatcher.match("2 7Up", catalog))

        assertEquals(MatchMethod.CATEGORY_FILTERED_FUZZY, result.method)
        assertEquals("TAN1", result.groceryItem.technicalArticleNumber)
    }

    @Test
    fun `returns manual result for ingredient lines exceeding the configured length`() {
        val tooLong = "a".repeat(RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH + 1)

        val result = assertManual(RecipeGroceryMatcher.match(tooLong, listOf(item("TAN1", "BLOEM"))))

        assertEquals(ManualMatchReason.INGREDIENT_TOO_LONG, result.reason)
        assertEquals(RecipeGroceryMatcher.MAX_RECIPE_LINE_LENGTH, result.rawIngredient.length)
        assertEquals(emptyList<GroceryItem>(), result.suggestions)
    }

    @Test
    fun `matchAll rejects batches exceeding the configured size`() {
        val batch = List(RecipeGroceryMatcher.MAX_BATCH_SIZE + 1) { "500g bloem" }

        val error = runCatching {
            RecipeGroceryMatcher.matchAll(batch, emptyList())
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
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
}
