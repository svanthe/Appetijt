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

package com.svantheemsche.appetijt.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason
import com.svantheemsche.appetijt.domain.model.MatchMethod
import com.svantheemsche.appetijt.domain.model.NormalizedIngredient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IngredientMatchDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val flour = GroceryItem(
        skuId = "SKU1",
        technicalArticleNumber = "TAN1",
        nameShort = "VOLKOREN BLOEM 1KG",
        mainCategory = "Droge voeding",
        unitOfMeasure = "KG",
        standardUnitSize = 1.0
    )

    private val matched = IngredientMatchResult.Matched(
        rawIngredient = "500 g bloem",
        normalized = NormalizedIngredient(
            raw = "500 g bloem",
            quantity = 500.0,
            unit = "g",
            item = "bloem"
        ),
        groceryItem = flour,
        method = MatchMethod.CATEGORY_FILTERED_FUZZY,
        score = 0.85
    )

    private val manual = IngredientMatchResult.Manual(
        rawIngredient = "2 7Up",
        normalized = NormalizedIngredient(raw = "2 7Up", quantity = 2.0, item = "7up"),
        suggestions = listOf(flour),
        reason = ManualMatchReason.NO_CONFIDENT_MATCH
    )

    @Test
    fun displaysMatchedAndManualResults() {
        composeTestRule.setContent {
            MaterialTheme {
                IngredientMatchDialog(
                    recipeTitle = "Pannenkoeken",
                    isMatching = false,
                    results = listOf(matched, manual),
                    errorMessage = null,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("ingredient_match_dialog_title")
            .assertTextEquals("Ingredients - Pannenkoeken")
        composeTestRule.onNodeWithText("500 g bloem").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_matched_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("VOLKOREN BLOEM 1KG (Droge voeding, 85%)").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 7Up").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_manual_1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Manual match needed: no confident catalog match").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_suggestions_1").assertIsDisplayed()
    }

    @Test
    fun displaysLoadingAndErrorStates() {
        composeTestRule.setContent {
            MaterialTheme {
                IngredientMatchDialog(
                    recipeTitle = null,
                    isMatching = true,
                    results = emptyList(),
                    errorMessage = "Failed to match ingredients",
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Ingredients").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_loading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ingredient_match_error").assertIsDisplayed()
    }

    @Test
    fun displaysTooLongIngredientReason() {
        val tooLong = IngredientMatchResult.Manual(
            rawIngredient = "very long ingredient line",
            normalized = null,
            suggestions = emptyList(),
            reason = ManualMatchReason.INGREDIENT_TOO_LONG
        )
        composeTestRule.setContent {
            MaterialTheme {
                IngredientMatchDialog(
                    recipeTitle = "Soep",
                    isMatching = false,
                    results = listOf(tooLong),
                    errorMessage = null,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Manual match needed: ingredient line too long")
            .assertIsDisplayed()
    }

    @Test
    fun displaysEmptyStateWhenNoResultsAndNoError() {
        composeTestRule.setContent {
            MaterialTheme {
                IngredientMatchDialog(
                    recipeTitle = "Soep",
                    isMatching = false,
                    results = emptyList(),
                    errorMessage = null,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("ingredient_match_empty").assertIsDisplayed()
    }

    @Test
    fun closeButtonInvokesDismiss() {
        var dismissClicks = 0
        composeTestRule.setContent {
            MaterialTheme {
                IngredientMatchDialog(
                    recipeTitle = "Pannenkoeken",
                    isMatching = false,
                    results = listOf(matched),
                    errorMessage = null,
                    onDismiss = { dismissClicks++ }
                )
            }
        }

        composeTestRule.onNodeWithTag("ingredient_match_close_button").performClick()

        assertEquals(1, dismissClicks)
    }
}
