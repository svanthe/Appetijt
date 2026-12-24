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

package com.svantheemsche.appetijt.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppetijtDatabaseMigrationTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
    }

    @After
    fun teardown() {
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
    }

    @Test
    fun `migration 1 to 2 creates grocery tables and keeps existing recipes`() {
        runBlocking {
        val dbFile = context.getDatabasePath("appetijt_database")
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("PRAGMA user_version = 1")
            db.execSQL(
                """
                CREATE TABLE recipes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    imageUrl TEXT,
                    sourceApp TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE meal_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    date TEXT NOT NULL,
                    recipeId INTEGER NOT NULL,
                    FOREIGN KEY(recipeId) REFERENCES recipes(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
            db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V1_IDENTITY_HASH)
            )
            db.execSQL("INSERT INTO recipes (id, url, title) VALUES (1, 'https://example.com', 'Kept recipe')")
        }

        val database = AppetijtDatabase.getDatabase(context)
        try {
            val openHelper = database.openHelper.readableDatabase
            openHelper.query("SELECT title FROM recipes WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Kept recipe", cursor.getString(0))
            }
            openHelper.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'grocery_items'").use { cursor ->
                assertTrue(cursor.moveToFirst())
            }
            openHelper.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'purchase_log'").use { cursor ->
                assertTrue(cursor.moveToFirst())
            }
            database.groceryItemDao().getAllGroceryItemsList()
        } finally {
            AppetijtDatabase.clearInstance()
        }
        }
    }
}
