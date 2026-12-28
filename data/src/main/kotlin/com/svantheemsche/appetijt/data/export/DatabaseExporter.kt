package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.room.RoomDatabase
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.emptyArray

interface SnapshotStrategy {
    fun createSnapshot(sourceDb: File, targetSnapshot: File)
}

class VacuumIntoStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val db = database.openHelper.writableDatabase
        db.execSQL("VACUUM INTO ?", arrayOf(targetSnapshot.absolutePath))
    }
}

/** Copies the Room schema and rows through SQLite, including committed data still in the WAL. */
class TransactionalCopyStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val sourcePath = checkNotNull(database.openHelper.writableDatabase.path)
        SQLiteDatabase.openDatabase(
            targetSnapshot.path,
            null,
            SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        ).use { snapshot ->
            snapshot.execSQL("ATTACH DATABASE ? AS source", arrayOf(sourcePath))
            snapshot.beginTransaction()
            try {
                copyTables(snapshot)
                snapshot.rawQuery(
                    "SELECT sql FROM source.sqlite_master WHERE type IN ('index', 'view', 'trigger') AND sql IS NOT NULL ORDER BY type",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) snapshot.execSQL(cursor.getString(0))
                }
                snapshot.rawQuery("PRAGMA source.user_version", null).use { cursor ->
                    check(cursor.moveToFirst())
                    snapshot.version = cursor.getInt(0)
                }
                snapshot.setTransactionSuccessful()
            } finally {
                snapshot.endTransaction()
            }
        }
    }

    private fun copyTables(snapshot: SQLiteDatabase) {
        var hasSequence = false
        snapshot.rawQuery(
            "SELECT name, sql FROM source.sqlite_master WHERE type = 'table' AND sql IS NOT NULL",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                if (name == "sqlite_sequence") hasSequence = true
                if (name.startsWith("sqlite_")) continue
                val quotedName = "\"${name.replace("\"", "\"\"")}\""
                snapshot.execSQL(cursor.getString(1))
                snapshot.execSQL("INSERT INTO main.$quotedName SELECT * FROM source.$quotedName")
            }
        }
        if (hasSequence) {
            snapshot.execSQL("DELETE FROM main.sqlite_sequence")
            snapshot.execSQL("INSERT INTO main.sqlite_sequence SELECT * FROM source.sqlite_sequence")
        }
    }
}

class DatabaseExporter(
    private val database: RoomDatabase,
    private val context: Context,
    private val snapshotStrategy: SnapshotStrategy? = null
) {
    private val dbFileName = "appetijt_database"

    companion object {
        private const val LEGACY_VERSION_V1 = 1
        private const val LEGACY_VERSION_V2 = 2
        private const val LEGACY_VERSION_V3 = 3

        // Activity recreation can create another exporter while a previous call is unwinding.
        private val exportMutex = Mutex()
    }

    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        exportMutex.withLock {
            var snapshotFile: File? = null
            try {
                snapshotFile = createDatabaseSnapshot()
                makeBackwardCompatibleSnapshot(snapshotFile)
                copySnapshotToUri(snapshotFile, uri)
                Timber.d("Database exported successfully to $uri")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to export database")
                false
            } finally {
                deleteSnapshot(snapshotFile)
            }
        }
    }

    /**
     * Imports a database from a URI returned by SAF GetContent.
     * <p>
     * Process:
     * 1. Copy database from URI input stream to a temporary file (validate first)
     * 2. Close the Room database to release file locks
     * 3. Delete old WAL/SHM files so the new database starts clean
     * 3. Replace the main database atomically
     * 4. Invalidate the cached Room database instance
     * <p>
     * This is the restore counterpart to {@link #exportToUri(Uri)}.
     * Serialized with export via exportMutex to prevent concurrent import/export.
     * The caller must reinitialize database dependencies after successful import.
     */
    suspend fun importFromUri(uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            exportMutex.withLock {
                var tempDbFile: File? = null
                try {
                    // 1. Copy database from URI input stream to a temporary file (validate first)
                    tempDbFile = File.createTempFile("${dbFileName}_import_", ".db", context.cacheDir)
                    val inputStream = context.contentResolver.openInputStream(uri)
                    if (inputStream == null) {
                        Timber.e("Failed to open input stream from URI: $uri")
                        return@withLock false
                    }

                    inputStream.use { stream ->
                        FileOutputStream(tempDbFile!!).use { outputStream ->
                            stream.copyTo(outputStream)
                            outputStream.flush()
                        }
                    }
                    Timber.d("Database copied to temporary file")

                    // Validate the temp file is a valid SQLite database by opening it
                    // Do this BEFORE closing the original database so we can abort without side effects
                    var needsLegacyMigration = false
                    SQLiteDatabase.openDatabase(tempDbFile!!.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        // Use rawQuery for PRAGMA integrity_check which returns rows
                        db.rawQuery("PRAGMA integrity_check", emptyArray<String>()).use { cursor ->
                            if (!cursor.moveToFirst() || cursor.getString(0) != "ok") {
                                throw IllegalStateException("Database integrity check failed")
                            }
                        }

                        // Validate Appetijt schema - check for required tables (recipes, meal_plan)
                        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('recipes', 'meal_plan')", emptyArray<String>()).use { cursor ->
                            val tablesFound = mutableSetOf<String>()
                            while (cursor.moveToNext()) {
                                tablesFound.add(cursor.getString(0))
                            }
                            if (!tablesFound.contains("recipes") || !tablesFound.contains("meal_plan")) {
                                throw IllegalStateException("Database schema validation failed: missing required tables (recipes, meal_plan)")
                            }
                        }

                        // Validate Room compatibility - accept the current version and the
                        // legacy v1/v2 schemas (Room applies migrations after restore).
                        val userVersion = db.rawQuery("PRAGMA user_version", emptyArray<String>()).use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getInt(0)
                            } else {
                                throw IllegalStateException("Failed to read database user_version")
                            }
                        }
                        if (userVersion != AppetijtDatabase.DATABASE_VERSION &&
                            userVersion != LEGACY_VERSION_V3 &&
                            userVersion != LEGACY_VERSION_V2 &&
                            userVersion != LEGACY_VERSION_V1
                        ) {
                            throw IllegalStateException(
                                "Database version mismatch: expected version ${AppetijtDatabase.DATABASE_VERSION} " +
                                    "(or legacy v1/v2/v3), found $userVersion"
                            )
                        }
                        needsLegacyMigration = userVersion != AppetijtDatabase.DATABASE_VERSION

                        // Triggers in a restored database could execute arbitrary writes on
                        // later grocery imports/syncs, so reject them before replacing the DB.
                        db.rawQuery(
                            "SELECT name FROM sqlite_master WHERE type = 'trigger' LIMIT 1",
                            emptyArray<String>()
                        ).use { cursor ->
                            if (cursor.moveToFirst()) {
                                throw IllegalStateException(
                                    "Database schema validation failed: triggers are not allowed (found ${cursor.getString(0)})"
                                )
                            }
                        }

                        // Validate complete Room schema - check column structure for required tables
                        // Check recipes table structure
                        val recipeColumns = mutableSetOf<String>()
                        db.rawQuery("PRAGMA table_info(recipes)", emptyArray<String>()).use { cursor ->
                            while (cursor.moveToNext()) {
                                recipeColumns.add(cursor.getString(1)) // column name
                            }
                        }
                        val recipesHaveIngredients = "ingredients" in recipeColumns
                        val requiredRecipeColumns = if (userVersion == AppetijtDatabase.DATABASE_VERSION) {
                            setOf("id", "url", "title", "imageUrl", "sourceApp", "ingredients")
                        } else {
                            setOf("id", "url", "title", "imageUrl", "sourceApp")
                        }
                        if (!recipeColumns.containsAll(requiredRecipeColumns)) {
                            throw IllegalStateException("Database schema validation failed: recipes table missing required columns (need: $requiredRecipeColumns, found: $recipeColumns)")
                        }
                        if (userVersion == AppetijtDatabase.DATABASE_VERSION) {
                            validateRecipeSchema(db)
                        }

                        if (userVersion == AppetijtDatabase.DATABASE_VERSION || recipesHaveIngredients) {
                            val ingredientConverter = RecipeIngredientConverters()
                            val maxChars = RecipeIngredientConverters.MAX_SERIALIZED_INGREDIENTS_LENGTH
                            val maxBytes = maxChars.toLong() * 4L + 4L
                            db.rawQuery(
                                "SELECT 1 FROM recipes WHERE LENGTH(CAST(ingredients AS BLOB)) > CAST(? AS INTEGER) " +
                                    "OR INSTR(ingredients, CHAR(0)) > 0 LIMIT 1",
                                arrayOf(maxBytes.toString())
                            ).use { cursor ->
                                if (cursor.moveToFirst()) {
                                    throw IllegalStateException(
                                        "Database schema validation failed: recipe ingredients exceed bounds"
                                    )
                                }
                            }
                            db.rawQuery(
                                "SELECT substr(ingredients, 1, ?) FROM recipes",
                                arrayOf((maxChars + 1).toString())
                            ).use { cursor ->
                                while (cursor.moveToNext()) {
                                    val raw = if (cursor.isNull(0)) null else cursor.getString(0)
                                    if (!ingredientConverter.isWithinBounds(raw)) {
                                        throw IllegalStateException(
                                            "Database schema validation failed: recipe ingredients exceed bounds"
                                        )
                                    }
                                }
                            }
                        }

                        // Check meal_plan table structure
                        db.rawQuery("PRAGMA table_info(meal_plan)", emptyArray<String>()).use { cursor ->
                            val columns = mutableSetOf<String>()
                            while (cursor.moveToNext()) {
                                columns.add(cursor.getString(1)) // column name
                            }
                            val requiredMealPlanColumns = setOf("id", "date", "recipeId")
                            if (!columns.containsAll(requiredMealPlanColumns)) {
                                throw IllegalStateException("Database schema validation failed: meal_plan table missing required columns (need: $requiredMealPlanColumns, found: $columns)")
                            }
                        }
                        if (userVersion == AppetijtDatabase.DATABASE_VERSION) {
                            validateMealPlanSchema(db)
                            validateProcessedShareRequestSchema(db)
                        }

                        // Current backups must include the complete current grocery tables.
                        // v2 backups have the grocery tables without rawCategoryPath; v1
                        // backups omit them and are upgraded by Room migrations.
                        when (userVersion) {
                            LEGACY_VERSION_V2 -> validateGrocerySchema(db, includeRawCategoryPath = false)
                            LEGACY_VERSION_V3,
                            AppetijtDatabase.DATABASE_VERSION -> validateGrocerySchema(db, includeRawCategoryPath = true)
                        }

                        // Validate Room schema compatibility by checking room_master_table identity_hash.
                        // Legacy backups must match the known v1/v2/v3 schema hashes so Room can
                        // safely apply migrations on open.
                        val expectedIdentityHash = when (userVersion) {
                            LEGACY_VERSION_V1 -> AppetijtDatabase.V1_IDENTITY_HASH
                            LEGACY_VERSION_V2 -> AppetijtDatabase.V2_IDENTITY_HASH
                            LEGACY_VERSION_V3 -> AppetijtDatabase.V3_IDENTITY_HASH
                            else -> getExpectedIdentityHash()
                        }
                        db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", emptyArray<String>()).use { cursor ->
                            if (!cursor.moveToFirst()) {
                                throw IllegalStateException("Database schema validation failed: missing room_master_table")
                            }
                            val actualIdentityHash = cursor.getString(0)
                            if (actualIdentityHash != expectedIdentityHash) {
                                throw IllegalStateException("Database schema validation failed: Room schema hash mismatch (expected: $expectedIdentityHash, found: $actualIdentityHash)")
                            }
                        }

                        // integrity_check does not verify foreign-key consistency.
                        db.rawQuery("PRAGMA foreign_key_check", emptyArray<String>()).use { cursor ->
                            if (cursor.moveToFirst()) {
                                throw IllegalStateException("Database foreign key check failed")
                            }
                        }
                    }
                    if (needsLegacyMigration) {
                        preflightLegacyMigration(tempDbFile)
                    }
                    normalizeImportedIngredients(tempDbFile)
                    Timber.d("Temporary database file validated (integrity, schema, columns, and version)")

                    // 2. Close the Room database to release file locks
                    database.close()
                    Timber.d("Database closed before import")

                    // 3. Delete old WAL/SHM files so the new database starts clean
                    val dbPath = context.getDatabasePath(dbFileName)
                    val walFile = File(dbPath.parentFile, dbFileName + "-wal")
                    val shmFile = File(dbPath.parentFile, dbFileName + "-shm")
                    walFile.delete()
                    shmFile.delete()
                    Timber.d("Deleted WAL and SHM files before import")

                    // 3. Replace the database file atomically
                    val dbFile = context.getDatabasePath(dbFileName)
                    if (!tempDbFile.renameTo(dbFile)) {
                        Timber.e("Failed to rename temporary database file, attempting recovery")
                        // Recovery: the original database file should still be intact since rename failed
                        // We need to reopen the database and restore dependencies
                        try {
                            // Reopen the original database to keep the system functional
                            // The original database file should still exist since rename failed
                            val originalDbFile = context.getDatabasePath(dbFileName)
                            if (originalDbFile.exists()) {
                                // Force the database to be reopened by clearing the instance
                                // This will allow the next getDatabase() call to reopen the original database
                                AppetijtDatabase.clearInstance()
                                // Force immediate reopen to restore dependencies
                                AppetijtDatabase.getDatabase(context)
                                Timber.w("Import failed (rename failed), database reopened - original database recovered")
                            } else {
                                Timber.e("Original database file missing after failed rename!")
                            }
                        } catch (recoveryError: Exception) {
                            Timber.e(recoveryError, "Recovery failed after import failure")
                        }
                        return@withLock false
                    }
                    Timber.d("Database replaced successfully")

                    // 5. Invalidate the cached Room database instance so the next
                    //    call to AppetijtDatabase.getDatabase() creates a new open
                    //    instance bound to the restored file.
                    AppetijtDatabase.clearInstance()
                    Timber.d("Cleared cached database INSTANCE; next getDatabase() will create a new open instance")

                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to import database from URI")
                    false
                } finally {
                    // Clean up temp file if it still exists (e.g., on failure before rename)
                    tempDbFile?.let { file ->
                        if (file.exists() && !file.delete()) {
                            Timber.w("Failed to delete temporary import file: ${file.absolutePath}")
                        }
                    }
                }
            }
        }

    /**
     * Opens the selected legacy backup with Room in an isolated path so migrations
     * and Room schema validation run before the live database is displaced. On success
     * the temp file is already upgraded to the current schema.
     */
    private fun preflightLegacyMigration(tempDbFile: File) {
        val preflightContext = object : ContextWrapper(context.applicationContext) {
            override fun getDatabasePath(name: String): File = tempDbFile

            override fun openOrCreateDatabase(
                name: String,
                mode: Int,
                factory: SQLiteDatabase.CursorFactory?
            ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

            override fun openOrCreateDatabase(
                name: String,
                mode: Int,
                factory: SQLiteDatabase.CursorFactory?,
                errorHandler: DatabaseErrorHandler?
            ): SQLiteDatabase {
                val db = SQLiteDatabase.openOrCreateDatabase(
                    tempDbFile.absolutePath,
                    factory,
                    errorHandler
                )
                if (mode and Context.MODE_ENABLE_WRITE_AHEAD_LOGGING != 0) {
                    db.enableWriteAheadLogging()
                }
                return db
            }

            override fun deleteDatabase(name: String): Boolean = tempDbFile.delete()
        }
        var preflightDb: AppetijtDatabase? = null
        var migrationFailure: Exception? = null
        var closeFailure: Exception? = null
        try {
            preflightDb = AppetijtDatabase.buildDatabase(preflightContext, dbFileName)
            preflightDb.openHelper.writableDatabase
            Timber.d("Legacy database migration preflight succeeded")
        } catch (e: Exception) {
            migrationFailure = e
        } finally {
            try {
                preflightDb?.close()
            } catch (e: Exception) {
                closeFailure = e
                Timber.w(e, "Failed to close legacy migration preflight database")
            }
        }
        if (closeFailure != null) {
            // Without a successful close, migration pages may exist only in the WAL.
            // Abort the import before the live database can be replaced.
            throw IllegalStateException(
                "Failed to close legacy database migration preflight",
                closeFailure
            )
        }
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val sidecar = File(tempDbFile.path + suffix)
            if (sidecar.exists() && !sidecar.delete()) {
                Timber.w("Failed to delete preflight sidecar: ${sidecar.absolutePath}")
            }
        }
        if (migrationFailure != null) {
            throw IllegalStateException(
                "Legacy database migration preflight failed",
                migrationFailure
            )
        }
    }

    private data class ColumnSpec(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val primaryKey: Boolean,
        val defaultValue: String? = null
    )

    private data class IndexSpec(
        val name: String,
        val unique: Boolean,
        val columns: List<String>
    )

    /**
     * Rewrites accepted noncanonical ingredient arrays (for example `[""]`) to the
     * converter's sanitized representation so availability checks agree with decode.
     */
    private fun normalizeImportedIngredients(tempDbFile: File) {
        SQLiteDatabase.openDatabase(
            tempDbFile.path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { db ->
            val hasIngredients = db.rawQuery("PRAGMA table_info(recipes)", emptyArray<String>()).use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "ingredients") {
                        found = true
                        break
                    }
                }
                found
            }
            if (!hasIngredients) return
            val converter = RecipeIngredientConverters()
            var lastId: Long? = null
            while (true) {
                val updates = mutableListOf<Pair<Long, String>>()
                var batchLastId = lastId
                var rowsRead = 0
                val query = if (lastId == null) {
                    "SELECT id, ingredients FROM recipes ORDER BY id ASC LIMIT 20"
                } else {
                    "SELECT id, ingredients FROM recipes WHERE id > ? ORDER BY id ASC LIMIT 20"
                }
                val args = if (lastId == null) emptyArray() else arrayOf(lastId.toString())
                db.rawQuery(query, args).use { cursor ->
                    while (cursor.moveToNext()) {
                        rowsRead++
                        val id = cursor.getLong(0)
                        batchLastId = id
                        val raw = if (cursor.isNull(1)) null else cursor.getString(1)
                        val normalized = converter.toIngredients(converter.fromIngredients(raw))
                        if (normalized != raw) {
                            updates += id to normalized
                        }
                    }
                }
                if (rowsRead == 0) break
                if (updates.isNotEmpty()) {
                    db.beginTransaction()
                    try {
                        for ((id, value) in updates) {
                            db.execSQL(
                                "UPDATE recipes SET ingredients = ? WHERE id = ?",
                                arrayOf(value, id)
                            )
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
                lastId = batchLastId
            }
        }
    }

    private fun validateRecipeSchema(db: SQLiteDatabase) {
        validateTableColumns(
            db,
            "recipes",
            listOf(
                ColumnSpec("id", "INTEGER", notNull = true, primaryKey = true),
                ColumnSpec("url", "TEXT", notNull = true, primaryKey = false),
                ColumnSpec("title", "TEXT", notNull = true, primaryKey = false),
                ColumnSpec("imageUrl", "TEXT", notNull = false, primaryKey = false),
                ColumnSpec("sourceApp", "TEXT", notNull = false, primaryKey = false),
                ColumnSpec("ingredients", "TEXT", notNull = true, primaryKey = false, defaultValue = "''")
            )
        )
        validateForeignKeys(db, "recipes", expected = emptyList())
        validateIndexes(db, "recipes", expected = emptyList())
    }

    private fun validateMealPlanSchema(db: SQLiteDatabase) {
        validateTableColumns(
            db,
            "meal_plan",
            listOf(
                ColumnSpec("id", "INTEGER", notNull = true, primaryKey = true),
                ColumnSpec("date", "TEXT", notNull = true, primaryKey = false),
                ColumnSpec("recipeId", "INTEGER", notNull = true, primaryKey = false)
            )
        )
        validateForeignKeys(
            db,
            "meal_plan",
            expected = listOf(
                ForeignKeySpec(
                    parentTable = "recipes",
                    fromColumn = "recipeId",
                    toColumn = "id",
                    onDelete = "CASCADE"
                )
            )
        )
        validateIndexes(
            db,
            "meal_plan",
            listOf(
                IndexSpec(
                    name = "index_meal_plan_date",
                    unique = false,
                    columns = listOf("date")
                ),
                IndexSpec(
                    name = "index_meal_plan_date_recipeId",
                    unique = true,
                    columns = listOf("date", "recipeId")
                )
            )
        )
    }

    private fun validateProcessedShareRequestSchema(db: SQLiteDatabase) {
        validateTableColumns(
            db,
            "processed_share_requests",
            listOf(ColumnSpec("requestId", "TEXT", notNull = true, primaryKey = true))
        )
        validateForeignKeys(db, "processed_share_requests", expected = emptyList())
    }

    private fun validateGrocerySchema(db: SQLiteDatabase, includeRawCategoryPath: Boolean) {
        val groceryColumns = buildList {
            add(ColumnSpec("skuId", "TEXT", notNull = true, primaryKey = true))
            add(ColumnSpec("technicalArticleNumber", "TEXT", notNull = true, primaryKey = false))
            add(ColumnSpec("nameShort", "TEXT", notNull = true, primaryKey = false))
            add(ColumnSpec("mainCategory", "TEXT", notNull = true, primaryKey = false))
            add(ColumnSpec("unitOfMeasure", "TEXT", notNull = true, primaryKey = false))
            add(ColumnSpec("standardUnitSize", "REAL", notNull = true, primaryKey = false))
            add(ColumnSpec("providerProductId", "TEXT", notNull = false, primaryKey = false))
            if (includeRawCategoryPath) {
                add(ColumnSpec("rawCategoryPath", "TEXT", notNull = false, primaryKey = false))
            }
        }
        validateTableColumns(
            db,
            "grocery_items",
            groceryColumns
        )
        validateTableColumns(
            db,
            "purchase_log",
            listOf(
                ColumnSpec("transactionId", "INTEGER", notNull = true, primaryKey = true),
                ColumnSpec("groceryIdFk", "TEXT", notNull = true, primaryKey = false),
                ColumnSpec("quantityPurchased", "REAL", notNull = true, primaryKey = false),
                ColumnSpec("effectivePricePerUom", "REAL", notNull = true, primaryKey = false)
            )
        )
        validateForeignKeys(db, "grocery_items", expected = emptyList())
        validateForeignKeys(
            db,
            "purchase_log",
            expected = listOf(
                ForeignKeySpec(
                    parentTable = "grocery_items",
                    fromColumn = "groceryIdFk",
                    toColumn = "skuId",
                    onDelete = "CASCADE"
                )
            )
        )
        validateIndexes(
            db,
            "grocery_items",
            listOf(
                IndexSpec(
                    name = "index_grocery_items_technicalArticleNumber",
                    unique = true,
                    columns = listOf("technicalArticleNumber")
                ),
                IndexSpec(
                    name = "index_grocery_items_mainCategory",
                    unique = false,
                    columns = listOf("mainCategory")
                )
            )
        )
        validateIndexes(
            db,
            "purchase_log",
            listOf(
                IndexSpec(
                    name = "index_purchase_log_groceryIdFk",
                    unique = false,
                    columns = listOf("groceryIdFk")
                )
            )
        )
    }

    private fun validateTableColumns(
        db: SQLiteDatabase,
        table: String,
        expected: List<ColumnSpec>
    ) {
        val actual = linkedMapOf<String, ColumnSpec>()
        db.rawQuery("PRAGMA table_info($table)", emptyArray<String>()).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                actual[name] = ColumnSpec(
                    name = name,
                    type = cursor.getString(2).uppercase(),
                    notNull = cursor.getInt(3) != 0,
                    primaryKey = cursor.getInt(5) != 0,
                    defaultValue = if (cursor.isNull(4)) null else cursor.getString(4)
                )
            }
        }
        if (actual.isEmpty()) {
            throw IllegalStateException(
                "Database schema validation failed: missing required table ($table)"
            )
        }
        val expectedNames = expected.map { it.name }
        val missing = expectedNames.filterNot(actual::containsKey)
        if (missing.isNotEmpty()) {
            throw IllegalStateException(
                "Database schema validation failed: $table table missing required columns " +
                    "(need: $expectedNames, found: ${actual.keys})"
            )
        }
        val unexpected = actual.keys.filterNot(expectedNames::contains)
        if (unexpected.isNotEmpty()) {
            throw IllegalStateException(
                "Database schema validation failed: $table table has unexpected columns ($unexpected)"
            )
        }
        for (spec in expected) {
            val found = actual.getValue(spec.name)
            if (!found.type.equals(spec.type, ignoreCase = true) ||
                found.notNull != spec.notNull ||
                found.primaryKey != spec.primaryKey ||
                found.defaultValue != spec.defaultValue
            ) {
                throw IllegalStateException(
                    "Database schema validation failed: $table column ${spec.name} has incompatible definition " +
                        "(expected type=${spec.type}, notNull=${spec.notNull}, primaryKey=${spec.primaryKey}, " +
                        "default=${spec.defaultValue}; found type=${found.type}, notNull=${found.notNull}, " +
                        "primaryKey=${found.primaryKey}, default=${found.defaultValue})"
                )
            }
        }
    }

    private data class ForeignKeySpec(
        val parentTable: String,
        val fromColumn: String,
        val toColumn: String,
        val onDelete: String
    )

    private fun validateForeignKeys(
        db: SQLiteDatabase,
        table: String,
        expected: List<ForeignKeySpec>
    ) {
        val foundKeys = mutableListOf<ForeignKeySpec>()
        db.rawQuery("PRAGMA foreign_key_list($table)", emptyArray<String>()).use { cursor ->
            while (cursor.moveToNext()) {
                foundKeys += ForeignKeySpec(
                    parentTable = cursor.getString(2),
                    fromColumn = cursor.getString(3),
                    toColumn = cursor.getString(4),
                    onDelete = cursor.getString(6).uppercase()
                )
            }
        }
        val normalizedExpected = expected.map { it.copy(onDelete = it.onDelete.uppercase()) }
        if (foundKeys.size != normalizedExpected.size || foundKeys.toSet() != normalizedExpected.toSet()) {
            throw IllegalStateException(
                "Database schema validation failed: $table foreign key mismatch " +
                    "(expected: $normalizedExpected, found: $foundKeys)"
            )
        }
    }

    private fun validateIndexes(
        db: SQLiteDatabase,
        table: String,
        expected: List<IndexSpec>
    ) {
        data class FoundIndex(
            val unique: Boolean,
            val partial: Boolean,
            val origin: String,
            val columns: List<String>
        )
        val actual = mutableMapOf<String, FoundIndex>()
        db.rawQuery("PRAGMA index_list($table)", emptyArray<String>()).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                val unique = cursor.getInt(2) != 0
                val origin = cursor.getString(3)
                val partial = cursor.getInt(4) != 0
                val columns = mutableListOf<String>()
                db.rawQuery("PRAGMA index_info($name)", emptyArray<String>()).use { indexCursor ->
                    while (indexCursor.moveToNext()) {
                        columns += indexCursor.getString(2)
                    }
                }
                actual[name] = FoundIndex(unique, partial, origin, columns)
            }
        }
        val expectedNames = expected.map { it.name }.toSet()
        for ((name, found) in actual) {
            if (name !in expectedNames && found.unique && found.origin != "pk") {
                throw IllegalStateException(
                    "Database schema validation failed: $table has unexpected unique constraint/index $name"
                )
            }
        }
        for (spec in expected) {
            val found = actual[spec.name]
                ?: throw IllegalStateException(
                    "Database schema validation failed: $table missing index ${spec.name}"
                )
            if (found.partial || found.unique != spec.unique || found.columns != spec.columns) {
                throw IllegalStateException(
                    "Database schema validation failed: $table index ${spec.name} mismatch " +
                        "(expected full unique=${spec.unique}, columns=${spec.columns}; " +
                        "found partial=${found.partial}, unique=${found.unique}, columns=${found.columns})"
                )
            }
        }
    }

    private fun getExpectedIdentityHash(): String {
        // Get the expected identity hash from the current database's room_master_table
        // This must match the temp database's room_master_table for Room compatibility
        // Use the database's writableDatabase directly (without .use) to avoid closing the shared database
        val db = database.openHelper.writableDatabase
        val cursor = db.query("SELECT identity_hash FROM room_master_table WHERE id = ?", arrayOf("42"))
        try {
            if (cursor.moveToFirst()) {
                return cursor.getString(0)
            } else {
                throw IllegalStateException("Failed to read identity_hash from current database's room_master_table")
            }
        } finally {
            cursor.close()
        }
    }

    private fun createDatabaseSnapshot(): File {
        val dbFile = context.getDatabasePath(dbFileName)
        val snapshotFile = File.createTempFile("${dbFileName}_snapshot_", ".db", context.cacheDir)
        val strategy = snapshotStrategy ?: if (Build.VERSION.SDK_INT >= 30) {
            VacuumIntoStrategy(database)
        } else {
            TransactionalCopyStrategy(database)
        }
        var completed = false
        try {
            strategy.createSnapshot(dbFile, snapshotFile)
            completed = true
            return snapshotFile
        } finally {
            if (!completed) deleteSnapshot(snapshotFile)
        }
    }

    /**
     * Exports stay importable by the previous release, which only accepts user_version 3
     * and its Room identity hash. The recipes.ingredients column is additive and ignored
     * by that release; this app's 3 -> 4 migration preserves it when restoring.
     */
    private fun makeBackwardCompatibleSnapshot(snapshotFile: File) {
        SQLiteDatabase.openDatabase(
            snapshotFile.path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        ).use { snapshot ->
            snapshot.beginTransaction()
            try {
                val updated = snapshot.compileStatement(
                    "UPDATE room_master_table SET identity_hash = ? WHERE id = 42"
                ).use { statement ->
                    statement.bindString(1, AppetijtDatabase.V3_IDENTITY_HASH)
                    statement.executeUpdateDelete()
                }
                if (updated != 1) {
                    throw IllegalStateException(
                        "Failed to write backward-compatible identity hash (updated $updated rows)"
                    )
                }
                snapshot.version = LEGACY_VERSION_V3
                snapshot.setTransactionSuccessful()
            } finally {
                snapshot.endTransaction()
            }
        }
    }

    private fun copySnapshotToUri(snapshotFile: File, uri: Uri) {
        val contentResolver: ContentResolver = context.contentResolver
        contentResolver.openOutputStream(uri, "wt").use { outputStream ->
            val out = outputStream ?: throw IllegalStateException("ContentResolver returned null output stream for URI: $uri")
            copyFile(snapshotFile, out)
        }
    }

    private fun copyFile(source: File, outputStream: OutputStream) {
        if (!source.exists()) {
            throw IllegalStateException("Source file does not exist: ${source.absolutePath}")
        }
        FileInputStream(source).use { inputStream ->
            inputStream.copyTo(outputStream)
            outputStream.flush()
        }
    }

    private fun deleteSnapshot(snapshotFile: File?) {
        snapshotFile?.let { file ->
            if (file.exists() && !file.delete()) {
                Timber.w("Failed to delete snapshot file: ${file.absolutePath}")
            }
        }
    }
}