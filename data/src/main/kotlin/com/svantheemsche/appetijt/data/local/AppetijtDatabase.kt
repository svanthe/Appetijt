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

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.svantheemsche.appetijt.data.local.converter.DateConverters
import com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.dao.MealEntryDao
import com.svantheemsche.appetijt.data.local.dao.ProcessedShareRequestDao
import com.svantheemsche.appetijt.data.local.dao.PurchaseLogDao
import com.svantheemsche.appetijt.data.local.dao.RecipeDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.ProcessedShareRequestEntity
import com.svantheemsche.appetijt.data.local.entity.PurchaseLogEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity

@Database(
    entities = [
        RecipeEntity::class,
        MealEntryEntity::class,
        GroceryItemEntity::class,
        PurchaseLogEntity::class,
        ProcessedShareRequestEntity::class
    ],
    version = AppetijtDatabase.DATABASE_VERSION,
    exportSchema = false
)
@TypeConverters(DateConverters::class, RecipeIngredientConverters::class)
abstract class AppetijtDatabase : RoomDatabase() {
    abstract fun recipeDao(): RecipeDao
    abstract fun mealEntryDao(): MealEntryDao
    abstract fun groceryItemDao(): GroceryItemDao
    abstract fun purchaseLogDao(): PurchaseLogDao
    abstract fun processedShareRequestDao(): ProcessedShareRequestDao

    companion object {
        const val DATABASE_VERSION = 5

        /**
         * Room identity hash of the v1 schema, required for restoring old backups.
         * Verified against the room_master_table hash emitted by the generated v1
         * AppetijtDatabase_Impl.
         */
        const val V1_IDENTITY_HASH = "e862937afb3e3cefd658a492cfbf1513"

        /** Room identity hash of the v2 schema, required for restoring v2 backups. */
        const val V2_IDENTITY_HASH = "56d41086dbe117b12761cf7cc41d4724"

        /** Room identity hash of the v3 schema, required for restoring v3 backups. */
        const val V3_IDENTITY_HASH = "8c6d7b97636a168d7babbcc2229e2dbe"

        @Volatile
        private var INSTANCE: AppetijtDatabase? = null

        /** Resets the cached database instance. Call after restoring a database file. */
        fun clearInstance() {
            INSTANCE?.close()
            INSTANCE = null
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `grocery_items` (
                        `skuId` TEXT NOT NULL,
                        `technicalArticleNumber` TEXT NOT NULL,
                        `nameShort` TEXT NOT NULL,
                        `mainCategory` TEXT NOT NULL,
                        `unitOfMeasure` TEXT NOT NULL,
                        `standardUnitSize` REAL NOT NULL,
                        `providerProductId` TEXT,
                        PRIMARY KEY(`skuId`)
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_grocery_items_technicalArticleNumber` " +
                        "ON `grocery_items` (`technicalArticleNumber`)"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_grocery_items_mainCategory` " +
                        "ON `grocery_items` (`mainCategory`)"
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `purchase_log` (
                        `transactionId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `groceryIdFk` TEXT NOT NULL,
                        `quantityPurchased` REAL NOT NULL,
                        `effectivePricePerUom` REAL NOT NULL,
                        FOREIGN KEY(`groceryIdFk`) REFERENCES `grocery_items`(`skuId`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_purchase_log_groceryIdFk` " +
                        "ON `purchase_log` (`groceryIdFk`)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `grocery_items` ADD COLUMN `rawCategoryPath` TEXT"
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Backups exported for compatibility with the previous release use the v3
                // schema version while already carrying the optional ingredients column.
                val hasIngredients = database.query("PRAGMA table_info(`recipes`)").use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == "ingredients") {
                            found = true
                            break
                        }
                    }
                    found
                }
                if (!hasIngredients) {
                    database.execSQL(
                        "ALTER TABLE `recipes` ADD COLUMN `ingredients` TEXT NOT NULL DEFAULT ''"
                    )
                }
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `processed_share_requests` (
                        `requestId` TEXT NOT NULL,
                        PRIMARY KEY(`requestId`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Migration from v2 to v1 (downgrade) - drops tables added in v2
        private val MIGRATION_2_1 = object : Migration(2, 1) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("DROP TABLE IF EXISTS purchase_log")
                database.execSQL("DROP TABLE IF EXISTS grocery_items")
            }
        }

        internal fun buildDatabase(context: android.content.Context, name: String): AppetijtDatabase {
            return Room.databaseBuilder(
                context,
                AppetijtDatabase::class.java,
                name
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_2_1, MIGRATION_3_4, MIGRATION_4_5)
                .build()
        }

        fun getDatabase(context: android.content.Context): AppetijtDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = buildDatabase(context.applicationContext, "appetijt_database")
                INSTANCE = instance
                instance
            }
        }
    }
}
