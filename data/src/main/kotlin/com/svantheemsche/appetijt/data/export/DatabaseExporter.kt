package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

class DatabaseExporter(
    private val context: Context,
    private val databaseClass: Class<out RoomDatabase>,
    private val sourceDbPath: String? = null
) {

    private val dbFileName = "appetijt_database"
    private val walFileName = "${dbFileName}-wal"
    private val shmFileName = "${dbFileName}-shm"

    // Mutex to serialize export and import operations
    private val operationMutex = Mutex()

    // Get current database instance (always fresh after reset)
    private fun currentDatabase(): RoomDatabase = AppetijtDatabase.getDatabase(context)

    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                val checkpointResult = forceWalCheckpoint()
                if (checkpointResult != 0) {
                    if (!isCheckpointComplete()) {
                        Timber.e("WAL checkpoint incomplete, export aborted")
                        return@withLock false
                    }
                    Timber.w("WAL checkpoint returned non-zero: $checkpointResult (0=success)")
                }
                val bytesWritten = backupDatabaseToUri(uri)
                if (bytesWritten <= 0) {
                    Timber.e("Export wrote 0 bytes")
                    return@withLock false
                }
                Timber.d("Database exported successfully to $uri ($bytesWritten bytes)")
                true
            } catch (e: Exception) {
                Timber.e(e, "Failed to export database")
                false
            }
        }
    }

    suspend fun importFromUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                // Stage 1: Copy to staging file
                val stagingFile = copyUriToStagingFile(uri)

                // Stage 2: Validate staging file can be opened by Room
                if (!validateStagingDatabase(stagingFile)) {
                    stagingFile.delete()
                    Timber.e("Staging database validation failed")
                    return@withLock false
                }

                // Stage 3: Close live database and atomically replace
                closeDatabase()
                val success = atomicReplaceWithStaging(stagingFile)

                if (success) {
                    forceWalCheckpoint()
                    // Reset the Room database singleton to point to the restored file
                    val newDatabase = AppetijtDatabase.resetDatabase(context)
                    // Verify the new instance can open and query (keep connection open for future use)
                    newDatabase.openHelper.writableDatabase
                    Timber.d("Database imported successfully from $uri and Room instance reset")
                } else {
                    Timber.e("Atomic replace failed")
                }
                success
            } catch (e: Exception) {
                Timber.e(e, "Failed to import database")
                false
            }
        }
    }

    private fun forceWalCheckpoint(): Int {
        val db = currentDatabase().openHelper.writableDatabase
        return db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
    }

    private fun isCheckpointComplete(): Boolean {
        val db = currentDatabase().openHelper.writableDatabase
        return db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            cursor.moveToFirst()
            val result = cursor.getInt(0)
            val walFrames = cursor.getInt(1)
            val checkpointedFrames = cursor.getInt(2)
            result == 0 && walFrames == checkpointedFrames
        }
    }

    private fun backupDatabaseToUri(uri: Uri): Long {
        val contentResolver: ContentResolver = context.contentResolver
        val sourcePath = sourceDbPath ?: getDefaultDatabasePath()
        
        return contentResolver.openOutputStream(uri).use { outputStream ->
            outputStream?.let { out ->
                backupDatabaseFile(sourcePath, out)
            } ?: 0L
        }
    }

    private fun getDefaultDatabasePath(): String {
        val dbDir = context.getDatabasePath(dbFileName).parentFile
        return File(dbDir, dbFileName).absolutePath
    }

    private fun backupDatabaseFile(sourcePath: String, outputStream: OutputStream): Long {
        // Use VACUUM INTO for consistent snapshot (requires SQLite 3.27.0+)
        // Fallback: checkpoint + copy on a read-only connection (best effort for older SQLite)
        val sourceDb = android.database.sqlite.SQLiteDatabase.openDatabase(
            sourcePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY
        )
        
        val tempFile = File(context.cacheDir, "backup_${dbFileName}_${System.currentTimeMillis()}.db")
        var copyFile: File? = null
        
        try {
            // Check SQLite version for VACUUM INTO support (SQLite 3.27.0+)
            val sqliteVersion = getSqliteVersion(sourceDb)
            val supportsVacuumInto = sqliteVersion >= 3027000 // 3.27.0 = 3027000
            
            if (supportsVacuumInto) {
                sourceDb.execSQL("VACUUM INTO '${tempFile.absolutePath}'")
            } else {
                // Fallback: create a copy of the database file first (with checkpoint for consistency)
                // Note: This is best-effort on older SQLite; true consistency requires VACUUM INTO
                checkpointDatabase(sourceDb)
                
                copyFile = File(context.cacheDir, "backup_${dbFileName}_${System.currentTimeMillis()}_copy.db")
                FileInputStream(sourcePath).use { input ->
                    FileOutputStream(copyFile).use { output ->
                        input.copyTo(output)
                    }
                }
                
                // Open copy read-write to create consistent snapshot via journal_mode=DELETE
                val writableDb = android.database.sqlite.SQLiteDatabase.openDatabase(
                    copyFile.absolutePath,
                    null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
                )
                try {
                    // Use query API for PRAGMA statements
                    checkpointDatabase(writableDb)
                    setJournalMode(writableDb, "DELETE")
                    // Copy file directly since WAL is disabled on the copy
                    FileInputStream(copyFile.absolutePath).use { input ->
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    setJournalMode(writableDb, "WAL")
                } finally {
                    writableDb.close()
                }
            }
            sourceDb.close()
            
            // Copy temp file to output stream
            return FileInputStream(tempFile).use { input ->
                input.copyTo(outputStream)
                outputStream.flush()
                tempFile.length()
            }
        } finally {
            tempFile.delete()
            copyFile?.delete()
        }
    }

    private fun getSqliteVersion(db: android.database.sqlite.SQLiteDatabase): Int {
        return try {
            db.rawQuery("SELECT sqlite_version()", null).use { cursor ->
                if (cursor.moveToFirst()) {
                    parseSqliteVersion(cursor.getString(0) ?: "0")
                } else 0
            }
        } catch (e: Exception) {
            0
        }
    }

    private fun parseSqliteVersion(versionString: String): Int {
        // Parse "3.42.0" -> 3042000
        val parts = versionString.split(".")
        if (parts.size >= 3) {
            val major = parts[0].toIntOrNull() ?: 0
            val minor = parts[1].toIntOrNull() ?: 0
            val patch = parts[2].toIntOrNull() ?: 0
            return major * 1000000 + minor * 1000 + patch
        }
        return 0
    }

    private fun checkpointDatabase(db: android.database.sqlite.SQLiteDatabase) {
        db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
            cursor.use {
                // Read result but don't need to act on it
            }
        }
    }

    private fun setJournalMode(db: android.database.sqlite.SQLiteDatabase, mode: String) {
        db.rawQuery("PRAGMA journal_mode=$mode", null).use { cursor ->
            cursor.use {
                // Read result but don't need to act on it
            }
        }
    }

    private fun copyUriToStagingFile(uri: Uri): File {
        val contentResolver: ContentResolver = context.contentResolver
        val stagingFile = File(context.cacheDir, "staging_${dbFileName}_${System.currentTimeMillis()}.db")

        try {
            contentResolver.openInputStream(uri).use { inputStream ->
                inputStream?.let { input ->
                    FileOutputStream(stagingFile).use { output ->
                        input.copyTo(output)
                        output.flush()
                    }
                } ?: throw IllegalStateException("Could not open input stream for URI: $uri")
            }
        } catch (e: Exception) {
            stagingFile.delete()
            throw e
        }
        return stagingFile
    }

    private fun validateStagingDatabase(stagingFile: File): Boolean {
        return try {
            val testDb = androidx.room.Room.databaseBuilder(
                context,
                databaseClass,
                stagingFile.absolutePath
            ).allowMainThreadQueries().build()
            testDb.close()
            true
        } catch (e: Exception) {
            Timber.e(e, "Staging database validation failed")
            false
        }
    }

    private fun atomicReplaceWithStaging(stagingFile: File): Boolean {
        val dbDir = context.getDatabasePath(dbFileName).parentFile
        val dbFile = File(dbDir, dbFileName)
        val walFile = File(dbDir, walFileName)
        val shmFile = File(dbDir, shmFileName)

        walFile.delete()
        shmFile.delete()

        try {
            FileOutputStream(dbFile).use { output ->
                FileInputStream(stagingFile).use { input ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            val testDb = androidx.room.Room.databaseBuilder(
                context,
                databaseClass,
                dbFile.absolutePath
            ).allowMainThreadQueries().build()
            testDb.close()
            stagingFile.delete()
            return true
        } catch (e: Exception) {
            Timber.e(e, "Atomic replace failed")
            stagingFile.delete()
            return false
        }
    }

    private fun closeDatabase() {
        currentDatabase().close()
    }
}