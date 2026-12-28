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

package com.svantheemsche.appetijt

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.svantheemsche.appetijt.ui.weekmenu.PendingShareStore
import com.svantheemsche.appetijt.ui.weekmenu.PendingSharedRecipe
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

class SharedPreferencesPendingShareStore(context: Context) : PendingShareStore {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun load(): List<PendingSharedRecipe> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return@withContext emptyList()
        try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val text = item.optString("text", "")
                    val dateText = item.optString("date", "")
                    if (text.isEmpty() || dateText.isEmpty()) continue
                    val date = runCatching { LocalDate.parse(dateText) }.getOrNull() ?: continue
                    val title = if (item.isNull("title")) null else item.optString("title").ifEmpty { null }
                    val id = item.optString("id", "").ifEmpty {
                        java.util.UUID.nameUUIDFromBytes(
                            "$text\u0000${title.orEmpty()}\u0000$date".toByteArray()
                        ).toString()
                    }
                    add(PendingSharedRecipe(text, title, date, id))
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun save(requests: List<PendingSharedRecipe>): Boolean =
        withContext(Dispatchers.IO) {
            val array = JSONArray()
            requests.forEach { request ->
                array.put(
                    JSONObject()
                        .put("id", request.id)
                        .put("text", request.sharedText)
                        .put("title", request.title ?: JSONObject.NULL)
                        .put("date", request.date.toString())
                )
            }
            prefs.edit().putString(KEY_ITEMS, array.toString()).commit()
        }

    private companion object {
        const val PREFS_NAME = "pending_shared_recipes"
        const val KEY_ITEMS = "items"
    }
}
