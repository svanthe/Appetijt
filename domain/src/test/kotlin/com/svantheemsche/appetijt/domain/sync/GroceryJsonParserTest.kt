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

import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.SyncError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroceryJsonParserTest {

    @Test
    fun `parse maps product fields`() {
        val json = """
            {
              "productsFound": 1,
              "products": [
                {
                  "technicalArticleNumber": "26444",
                  "commercialArticleNumber": "18086901",
                  "name": "pannenkoeken 11st",
                  "ShortName": "BONI PANNENK 600G",
                  "LongName": "BONI pannenkoeken 11st 600g",
                  "content": "600g",
                  "topCategoryName": "Bereidingen/Charcuterie/Vis/Veggie",
                  "OrderUnit": "P",
                  "GTIN": ["25400141244506"]
                }
              ]
            }
        """.trimIndent()

        val result = GroceryJsonParser.parse(json)

        assertTrue(result.isSuccess)
        val item = result.getOrThrow().single()
        assertEquals("18086901", item.skuId)
        assertEquals("26444", item.technicalArticleNumber)
        assertEquals("BONI PANNENK 600G", item.nameShort)
        assertEquals("Charcuterie", item.mainCategory)
        assertEquals("Bereidingen/Charcuterie/Vis/Veggie", item.rawCategoryPath)
        assertEquals("G", item.unitOfMeasure)
        assertEquals(600.0, item.standardUnitSize, 0.0)
        assertEquals("25400141244506", item.providerProductId)
    }

    @Test
    fun `parse falls back to synthetic sku and order unit when fields are absent`() {
        val json = """
            {
              "products": [
                {
                  "technicalArticleNumber": "123",
                  "LongName": "Brood",
                  "OrderUnit": "KG"
                }
              ]
            }
        """.trimIndent()

        val item = GroceryJsonParser.parse(json).getOrThrow().single()

        assertEquals("SKU_123", item.skuId)
        assertEquals("Brood", item.nameShort)
        assertEquals("Overig", item.mainCategory)
        assertNull(item.rawCategoryPath)
        assertEquals("KG", item.unitOfMeasure)
        assertEquals(1.0, item.standardUnitSize, 0.0)
        assertNull(item.providerProductId)
    }

    @Test
    fun `parsePage returns productsFound and items`() {
        val json = """
            {
              "productsFound": 227,
              "products": [
                {
                  "technicalArticleNumber": "1",
                  "name": "Product",
                  "content": "6x1L"
                }
              ]
            }
        """.trimIndent()

        val page = GroceryJsonParser.parsePage(json).getOrThrow()

        assertEquals(227, page.productsFound)
        assertEquals(1, page.items.size)
        assertEquals("L", page.items.single().unitOfMeasure)
        assertEquals(6.0, page.items.single().standardUnitSize, 0.0)
    }

    @Test
    fun `parsePage does not filter products that use a synthetic sku`() {
        val page = GroceryJsonParser.parsePage(
            """{"productsFound": 1, "products": [{"technicalArticleNumber": "1", "name": "No sku"}]}"""
        ).getOrThrow()

        assertEquals(1, page.productsFound)
        assertEquals(1, page.rawProductsReturned)
        assertEquals(0, page.skipped)
        assertEquals(1, page.items.size)
        assertEquals("SKU_1", page.items.single().skuId)
    }

    @Test
    fun `parsePage skips malformed products while preserving raw count`() {
        val json = """
            {
              "productsFound": 3,
              "products": [
                {"name": "Missing id"},
                "not an object",
                {"technicalArticleNumber": "2", "name": "Valid"}
              ]
            }
        """.trimIndent()

        val page = GroceryJsonParser.parsePage(json).getOrThrow()

        assertEquals(3, page.productsFound)
        assertEquals(3, page.rawProductsReturned)
        assertEquals(2, page.skipped)
        assertEquals(1, page.items.size)
        assertEquals("2", page.items.single().technicalArticleNumber)
    }

    @Test
    fun `parse trims names and falls back past blank fields`() {
        val json = """
            {
              "products": [
                {
                  "technicalArticleNumber": "1",
                  "ShortName": "   ",
                  "LongName": "  Long name  ",
                  "name": "Fallback"
                }
              ]
            }
        """.trimIndent()

        val item = GroceryJsonParser.parse(json).getOrThrow().single()

        assertEquals("Long name", item.nameShort)
    }

    @Test
    fun `parsePage accepts a large pagination total when the page itself is bounded`() {
        val overLimit = GroceryCatalogLimits.MAX_ITEMS + 1
        val result = GroceryJsonParser.parsePage(
            """{"productsFound": $overLimit, "products": [{"technicalArticleNumber": "1", "name": "One"}]}"""
        ).getOrThrow()

        assertEquals(overLimit, result.productsFound)
        assertEquals(1, result.items.size)
    }

    @Test
    fun `parsePage fails when productsFound is missing`() {
        val result = GroceryJsonParser.parsePage("""{"products": []}""")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `parse fails on invalid JSON`() {
        val result = GroceryJsonParser.parse("not json")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `parse fails when product misses technicalArticleNumber`() {
        val result = GroceryJsonParser.parse("""{"products": [{"name": "No id"}]}""")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `parse fails when technicalArticleNumber is blank`() {
        val result = GroceryJsonParser.parse(
            """{"products": [{"technicalArticleNumber": "   ", "name": "Blank id"}]}"""
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `parsePage rejects invalid productsFound values`() {
        listOf("1.5", "-1", "-0.5", "2147483648", "true", "\"10\"").forEach { raw ->
            val result = GroceryJsonParser.parsePage(
                """{"productsFound": $raw, "products": []}"""
            )

            assertTrue("Expected ParseError for productsFound=$raw", result.isFailure)
            assertTrue(result.exceptionOrNull() is SyncError.ParseError)
        }
    }

    @Test
    fun `parse converts centiliter content and falls back for unknown units`() {
        val clJson = """
            {
              "products": [
                {
                  "technicalArticleNumber": "1",
                  "name": "Drink",
                  "content": "75cl",
                  "OrderUnit": "P"
                }
              ]
            }
        """.trimIndent()
        val clItem = GroceryJsonParser.parse(clJson).getOrThrow().single()
        assertEquals("ML", clItem.unitOfMeasure)
        assertEquals(750.0, clItem.standardUnitSize, 0.0)

        val unknownJson = """
            {
              "products": [
                {
                  "technicalArticleNumber": "2",
                  "name": "Mystery",
                  "content": "300 bla",
                  "OrderUnit": "KG"
                }
              ]
            }
        """.trimIndent()
        val unknownItem = GroceryJsonParser.parse(unknownJson).getOrThrow().single()
        assertEquals("KG", unknownItem.unitOfMeasure)
        assertEquals(1.0, unknownItem.standardUnitSize, 0.0)

        val hugeDlJson = """
            {
              "products": [
                {
                  "technicalArticleNumber": "3",
                  "name": "Huge",
                  "content": "1${"0".repeat(307)}dl",
                  "OrderUnit": "KG"
                }
              ]
            }
        """.trimIndent()
        val hugeItem = GroceryJsonParser.parse(hugeDlJson).getOrThrow().single()
        assertEquals("KG", hugeItem.unitOfMeasure)
        assertEquals(1.0, hugeItem.standardUnitSize, 0.0)
    }

    @Test
    fun `parseContent handles common product content formats`() {
        assertEquals(Pair(600.0, "g"), GroceryJsonParser.parseContent("600g"))
        assertEquals(Pair(1.5, "l"), GroceryJsonParser.parseContent("±1,5 L"))
        assertEquals(Pair(6.0, "l"), GroceryJsonParser.parseContent("6x1L"))
        assertEquals(Pair(750.0, "g"), GroceryJsonParser.parseContent("750 g"))
        assertNull(GroceryJsonParser.parseContent(null))
        assertNull(GroceryJsonParser.parseContent(""))
        assertNull(GroceryJsonParser.parseContent("onbekend"))
        assertEquals(Pair(600.0, "g"), GroceryJsonParser.parseContent("2x3x100g"))
        assertNull(GroceryJsonParser.parseContent("1x".repeat(5_000) + "1L"))
    }

    @Test
    fun `normalization helpers map units and categories`() {
        assertEquals("STK", GroceryJsonParser.normalizeUnitOfMeasure("p"))
        assertEquals("KG", GroceryJsonParser.normalizeUnitOfMeasure("KG"))
        assertEquals("L", GroceryJsonParser.normalizeUnitOfMeasure("ltr"))
        assertEquals("STK", GroceryJsonParser.normalizeUnitOfMeasure("unknown"))
        assertEquals("Vis", GroceryJsonParser.normalizeCategory("Bereidingen/Vis"))
        assertEquals(
            "Charcuterie",
            GroceryJsonParser.normalizeCategory("Bereidingen/Charcuterie/Vis/Veggie")
        )
        assertEquals("Overig", GroceryJsonParser.normalizeCategory("  "))
        assertEquals("Overig", GroceryJsonParser.normalizeCategory(null))
    }
}
