package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.room.RoomDatabase
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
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
        // Activity recreation can create another exporter while a previous call is unwinding.
        private val exportMutex = Mutex()
    }

    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        exportMutex.withLock {
            var snapshotFile: File? = null
            try {
                snapshotFile = createDatabaseSnapshot()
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

                        // Validate Room compatibility - check user_version matches expected version (1)
                        db.rawQuery("PRAGMA user_version", emptyArray<String>()).use { cursor ->
                            if (cursor.moveToFirst()) {
                                val userVersion = cursor.getInt(0)
                                if (userVersion != 1) {
                                    throw IllegalStateException("Database version mismatch: expected version 1, found $userVersion")
                                }
                            } else {
                                throw IllegalStateException("Failed to read database user_version")
                            }
                        }

                        // Validate complete Room schema - check column structure for required tables
                        // Check recipes table structure
                        db.rawQuery("PRAGMA table_info(recipes)", emptyArray<String>()).use { cursor ->
                            val columns = mutableSetOf<String>()
                            while (cursor.moveToNext()) {
                                columns.add(cursor.getString(1)) // column name
                            }
                            val requiredRecipeColumns = setOf("id", "url", "title", "imageUrl", "sourceApp")
                            if (!columns.containsAll(requiredRecipeColumns)) {
                                throw IllegalStateException("Database schema validation failed: recipes table missing required columns (need: $requiredRecipeColumns, found: $columns)")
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

                        // Validate Room compatibility - check user_version matches expected version (1)
                        db.rawQuery("PRAGMA user_version", emptyArray<String>()).use { cursor ->
                            if (cursor.moveToFirst()) {
                                val userVersion = cursor.getInt(0)
                                if (userVersion != 1) {
                                    throw IllegalStateException("Database version mismatch: expected version 1, found $userVersion")
                                }
                            } else {
                                throw IllegalStateException("Failed to read database user_version")
                            }
                        }

                        // Validate Room schema compatibility by checking room_master_table identity_hash
                        // Room stores the schema hash in room_master_table. We must verify the temp database
                        // has the same schema hash as the current database to ensure Room compatibility.
                        val expectedIdentityHash = getExpectedIdentityHash()
                        db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", emptyArray<String>()).use { cursor ->
                            if (!cursor.moveToFirst()) {
                                throw IllegalStateException("Database schema validation failed: missing room_master_table")
                            }
                            val actualIdentityHash = cursor.getString(0)
                            if (actualIdentityHash != expectedIdentityHash) {
                                throw IllegalStateException("Database schema validation failed: Room schema hash mismatch (expected: $expectedIdentityHash, found: $actualIdentityHash)")
                            }
                        }
                    }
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