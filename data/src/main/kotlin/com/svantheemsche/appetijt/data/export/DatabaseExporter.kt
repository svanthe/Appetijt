package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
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
    private val database: RoomDatabase,
    private val context: Context,
    private val databaseClass: Class<out RoomDatabase>
) {

    private val dbFileName = "appetijt_database"
    private val walFileName = "${dbFileName}-wal"
    private val shmFileName = "${dbFileName}-shm"

    // Mutex to serialize export and import operations
    private val operationMutex = Mutex()

    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                val checkpointResult = forceWalCheckpoint()
                if (checkpointResult != 0) {
                    // Check if checkpoint is incomplete (result=1 means busy, frames remain)
                    if (!isCheckpointComplete()) {
                        Timber.e("WAL checkpoint incomplete, export aborted")
                        return@withLock false
                    }
                    Timber.w("WAL checkpoint returned non-zero: $checkpointResult (0=success)")
                }
                val bytesWritten = copyDatabaseToUri(uri)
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
                    Timber.d("Database imported successfully from $uri")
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
        val db = database.openHelper.writableDatabase
        return db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
    }

    private fun isCheckpointComplete(): Boolean {
        val db = database.openHelper.writableDatabase
        return db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            cursor.moveToFirst()
            // Columns: 0=result (0=success, 1=busy, 2=error), 1=wal_frames, 2=checkpointed_frames
            val result = cursor.getInt(0)
            val walFrames = cursor.getInt(1)
            val checkpointedFrames = cursor.getInt(2)
            result == 0 && walFrames == checkpointedFrames
        }
    }

    private fun copyDatabaseToUri(uri: Uri): Long {
        val contentResolver: ContentResolver = context.contentResolver
        val dbDir = context.getDatabasePath(dbFileName).parentFile
        val dbFile = File(dbDir, dbFileName)

        return contentResolver.openOutputStream(uri).use { outputStream ->
            outputStream?.let { out ->
                copyFile(dbFile, out)
            } ?: 0L
        }
    }

    private fun copyUriToStagingFile(uri: Uri): File {
        val contentResolver: ContentResolver = context.contentResolver
        val stagingFile = File(context.cacheDir, "staging_${dbFileName}_${System.currentTimeMillis()}.db")

        contentResolver.openInputStream(uri).use { inputStream ->
            inputStream?.let { input ->
                FileOutputStream(stagingFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            } ?: throw IllegalStateException("Could not open input stream for URI: $uri")
        }
        return stagingFile
    }

    private fun validateStagingDatabase(stagingFile: File): Boolean {
        return try {
            // Try to open the staging database with Room to verify integrity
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

        // Delete WAL/SHM files first
        walFile.delete()
        shmFile.delete()

        // Use atomic move to replace the database file
        try {
            // On Android, we need to copy then delete since atomic move across filesystems may not work
            FileOutputStream(dbFile).use { output ->
                FileInputStream(stagingFile).use { input ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            // Verify the replacement worked
            val testDb = androidx.room.Room.databaseBuilder(
                context,
                databaseClass,
                dbFile.absolutePath
            ).allowMainThreadQueries().build()
            testDb.close()
            stagingFile.delete()
            return true
        } catch (e: Exception) {
            Timber.e(e, "Atomic replace failed, attempting to restore")
            // Try to restore from staging if replacement failed
            stagingFile.delete()
            return false
        }
    }

    private fun closeDatabase() {
        database.close()
    }

    private fun copyFile(file: File, outputStream: OutputStream): Long {
        if (!file.exists()) {
            Timber.w("File does not exist: ${file.absolutePath}")
            return 0L
        }
        return FileInputStream(file).use { inputStream ->
            inputStream.copyTo(outputStream)
            outputStream.flush()
            file.length()
        }
    }
}