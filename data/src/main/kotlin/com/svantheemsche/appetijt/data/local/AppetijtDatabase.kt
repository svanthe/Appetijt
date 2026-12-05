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
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.svantheemsche.appetijt.data.local.converter.DateConverters
import com.svantheemsche.appetijt.data.local.dao.GroceryItemDao
import com.svantheemsche.appetijt.data.local.dao.MealEntryDao
import com.svantheemsche.appetijt.data.local.dao.PurchaseLogDao
import com.svantheemsche.appetijt.data.local.dao.RecipeDao
import com.svantheemsche.appetijt.data.local.entity.GroceryItemEntity
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.PurchaseLogEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.channels.BufferOverflow

@Database(
    entities = [RecipeEntity::class, MealEntryEntity::class, GroceryItemEntity::class, PurchaseLogEntity::class],
    version = 2,
    exportSchema = false
)
@TypeConverters(DateConverters::class)
abstract class AppetijtDatabase : RoomDatabase() {
    abstract fun recipeDao(): RecipeDao
    abstract fun mealEntryDao(): MealEntryDao
    abstract fun groceryItemDao(): GroceryItemDao
    abstract fun purchaseLogDao(): PurchaseLogDao

    companion object {
        @Volatile
        private var INSTANCE: AppetijtDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS grocery_items (
                        skuId TEXT NOT NULL,
                        technicalArticleNumber TEXT NOT NULL,
                        nameShort TEXT NOT NULL,
                        mainCategory TEXT NOT NULL,
                        unitOfMeasure TEXT NOT NULL,
                        standardUnitSize REAL NOT NULL,
                        xtraProductId TEXT,
                        PRIMARY KEY(skuId)
                    )
                """.trimIndent())
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_grocery_items_technicalArticleNumber ON grocery_items (technicalArticleNumber)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_grocery_items_mainCategory ON grocery_items (mainCategory)")

                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS purchase_log (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        groceryId TEXT NOT NULL,
                        quantityPurchased REAL NOT NULL,
                        effectivePricePerUom REAL NOT NULL,
                        FOREIGN KEY(groceryId) REFERENCES grocery_items(skuId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                database.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_log_groceryId ON purchase_log (groceryId)")
            }
        }

        private val migrations = arrayOf(MIGRATION_1_2)
        
        // SharedFlow to notify listeners of database reset
        private val databaseResetFlow = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        
        val databaseResetEvents: SharedFlow<Unit> = databaseResetFlow

        fun getDatabase(context: Context): AppetijtDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = androidx.room.Room.databaseBuilder(
                    context.applicationContext,
                    AppetijtDatabase::class.java,
                    "appetijt_database"
                )
                    .addMigrations(*migrations)
                    // .fallbackToDestructiveMigration() // NEVER enable - would delete user data
                    .build()
                INSTANCE = instance
                instance
            }
        }
        
        /** 
         * Resets the database singleton. Call after a successful restore to ensure
         * a new Room instance is created pointing to the restored database file.
         * Returns the new database instance.
         */
        fun resetDatabase(context: Context): AppetijtDatabase {
            return synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
                val instance = androidx.room.Room.databaseBuilder(
                    context.applicationContext,
                    AppetijtDatabase::class.java,
                    "appetijt_database"
                )
                    .addMigrations(*migrations)
                    .build()
                INSTANCE = instance
                // Emit reset event after new instance is ready
                databaseResetFlow.tryEmit(Unit)
                instance
            }
        }
    }
}
