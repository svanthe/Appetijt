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
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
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

    @Test
    fun `migration 3 to 4 adds ingredients column and keeps recipe data`() {
        runBlocking {
            val dbFile = context.getDatabasePath("appetijt_database")
            dbFile.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
                db.execSQL("PRAGMA user_version = 3")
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
                db.execSQL(
                    """
                    CREATE TABLE grocery_items (
                        skuId TEXT NOT NULL,
                        technicalArticleNumber TEXT NOT NULL,
                        nameShort TEXT NOT NULL,
                        mainCategory TEXT NOT NULL,
                        unitOfMeasure TEXT NOT NULL,
                        standardUnitSize REAL NOT NULL,
                        providerProductId TEXT,
                        rawCategoryPath TEXT,
                        PRIMARY KEY(skuId)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber " +
                        "ON grocery_items (technicalArticleNumber)"
                )
                db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
                db.execSQL(
                    """
                    CREATE TABLE purchase_log (
                        transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        groceryIdFk TEXT NOT NULL,
                        quantityPurchased REAL NOT NULL,
                        effectivePricePerUom REAL NOT NULL,
                        FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL(
                    "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                    arrayOf(AppetijtDatabase.V3_IDENTITY_HASH)
                )
                db.execSQL(
                    "INSERT INTO recipes (id, url, title) VALUES (1, 'https://example.com', 'Kept v3 recipe')"
                )
            }

            val database = AppetijtDatabase.getDatabase(context)
            try {
                val kept = database.recipeDao().getRecipeById(1)
                assertEquals("Kept v3 recipe", kept?.title)
                assertEquals(emptyList<String>(), kept?.ingredients)

                database.recipeDao().insertRecipe(
                    RecipeEntity(
                        id = 2,
                        url = "https://example.com/new",
                        title = "New recipe",
                        imageUrl = null,
                        sourceApp = null,
                        ingredients = listOf("500 g bloem", "2 eieren")
                    )
                )
                val loaded = database.recipeDao().getRecipeById(2)
                assertEquals(listOf("500 g bloem", "2 eieren"), loaded?.ingredients)
            } finally {
                AppetijtDatabase.clearInstance()
            }
        }
    }

    @Test
    fun `migration 2 to 3 adds raw category path and keeps grocery data`() {
        runBlocking {
            val dbFile = context.getDatabasePath("appetijt_database")
            dbFile.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
                db.execSQL("PRAGMA user_version = 2")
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
                db.execSQL(
                    """
                    CREATE TABLE grocery_items (
                        skuId TEXT NOT NULL,
                        technicalArticleNumber TEXT NOT NULL,
                        nameShort TEXT NOT NULL,
                        mainCategory TEXT NOT NULL,
                        unitOfMeasure TEXT NOT NULL,
                        standardUnitSize REAL NOT NULL,
                        providerProductId TEXT,
                        PRIMARY KEY(skuId)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber " +
                        "ON grocery_items (technicalArticleNumber)"
                )
                db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
                db.execSQL(
                    """
                    CREATE TABLE purchase_log (
                        transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        groceryIdFk TEXT NOT NULL,
                        quantityPurchased REAL NOT NULL,
                        effectivePricePerUom REAL NOT NULL,
                        FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL(
                    "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                    arrayOf(AppetijtDatabase.V2_IDENTITY_HASH)
                )
                db.execSQL(
                    "INSERT INTO grocery_items (skuId, technicalArticleNumber, nameShort, mainCategory, unitOfMeasure, standardUnitSize) " +
                        "VALUES ('SKU1', 'TAN1', 'Kept item', 'Zuivel', 'L', 1.0)"
                )
            }

            val database = AppetijtDatabase.getDatabase(context)
            try {
                val stored = database.groceryItemDao().getGroceryItemBySku("SKU1")
                assertEquals("Kept item", stored?.nameShort)
                assertEquals(null, stored?.rawCategoryPath)
                database.groceryItemDao().insertGroceryItem(
                    GroceryItemEntity(
                        skuId = "SKU2",
                        technicalArticleNumber = "TAN2",
                        nameShort = "New item",
                        mainCategory = "Charcuterie",
                        unitOfMeasure = "G",
                        standardUnitSize = 100.0,
                        rawCategoryPath = "Bereidingen/Charcuterie/Vis/Veggie"
                    )
                )
                val inserted = database.groceryItemDao().getGroceryItemBySku("SKU2")
                assertEquals("Bereidingen/Charcuterie/Vis/Veggie", inserted?.rawCategoryPath)
            } finally {
                AppetijtDatabase.clearInstance()
            }
        }
    }
}
