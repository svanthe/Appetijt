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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.svantheemsche.appetijt.domain.model.IngredientMatchResult
import com.svantheemsche.appetijt.domain.model.ManualMatchReason

/**
 * Shows the matcher results for a recipe's ingredient lines.
 * Matched lines show the selected catalog product; unsupported or ambiguous
 * lines show the manual-match reason and ranked catalog suggestions.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IngredientMatchDialog(
    recipeTitle: String?,
    isMatching: Boolean,
    results: List<IngredientMatchResult>,
    errorMessage: String?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = {
            Text(
                text = recipeTitle?.let { "Ingredients - $it" } ?: "Ingredients",
                modifier = Modifier.testTag("ingredient_match_dialog_title")
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isMatching) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ingredient_match_loading"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Matching ingredients...")
                    }
                }
                errorMessage?.let { error ->
                    Text(
                        text = error,
                        modifier = Modifier.testTag("ingredient_match_error"),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (!isMatching && errorMessage == null && results.isEmpty()) {
                    Text(
                        text = "No ingredient matches to show.",
                        modifier = Modifier.testTag("ingredient_match_empty"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (results.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                            .testTag("ingredient_match_results")
                    ) {
                        itemsIndexed(results) { index, result ->
                            IngredientMatchRow(index = index, result = result)
                            if (index != results.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("ingredient_match_close_button")
            ) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun IngredientMatchRow(
    index: Int,
    result: IngredientMatchResult
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("ingredient_match_result_$index")
    ) {
        Text(
            text = result.rawIngredient.trim(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        when (result) {
            is IngredientMatchResult.Matched -> {
                val confidence = (result.score * 100).toInt()
                Text(
                    text = "${result.groceryItem.nameShort} " +
                        "(${result.groceryItem.mainCategory}, $confidence%)",
                    modifier = Modifier.testTag("ingredient_match_matched_$index"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            is IngredientMatchResult.Manual -> {
                Text(
                    text = "Manual match needed: ${manualReasonLabel(result.reason)}",
                    modifier = Modifier.testTag("ingredient_match_manual_$index"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                if (result.suggestions.isNotEmpty()) {
                    Text(
                        text = "Suggestions: " +
                            result.suggestions.joinToString(", ") { it.nameShort },
                        modifier = Modifier.testTag("ingredient_match_suggestions_$index"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun manualReasonLabel(reason: ManualMatchReason): String = when (reason) {
    ManualMatchReason.BLANK_INGREDIENT -> "blank ingredient line"
    ManualMatchReason.TAN_NOT_FOUND -> "article number not in catalog"
    ManualMatchReason.NO_CONFIDENT_MATCH -> "no confident catalog match"
    ManualMatchReason.INGREDIENT_TOO_LONG -> "ingredient line too long"
}
