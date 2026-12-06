package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Strategy for creating a consistent database snapshot.
 */
interface SnapshotStrategy {
    fun createSnapshot(sourceDb: File, targetSnapshot: File)
}

/**
 * Uses VACUUM INTO (API 30+, SQLite 3.27+).
 * API 30 is the first Android version with SQLite 3.28+.
 */
class VacuumIntoStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val db = database.openHelper.writableDatabase
        db.execSQL("VACUUM INTO '${targetSnapshot.absolutePath}'")
    }
}

/**
 * Fallback: WAL checkpoint + EXCLUSIVE lock copy.
 * Uses query-based PRAGMA for compatibility with API 24+.
 */
class CheckpointCopyStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val db = database.openHelper.writableDatabase
        try {
            // Use query for row-returning PRAGMA statements (API 24+ compatible)
            db.query("PRAGMA locking_mode=EXCLUSIVE").use { it.moveToFirst() }
            
            val result = checkpointWal(db)
            if (result != 0) {
                throw IllegalStateException("WAL checkpoint incomplete (result=$result)")
            }
            copyFile(sourceDb, targetSnapshot)
        } finally {
            // Use query for row-returning PRAGMA statements (API 24+ compatible)
            try {
                db.query("PRAGMA locking_mode=NORMAL").use { it.moveToFirst() }
            } catch (e: Exception) {
                Timber.w(e, "Failed to reset locking mode")
            }
        }
    }

    private fun checkpointWal(db: androidx.sqlite.db.SupportSQLiteDatabase): Int {
        var result = -1
        db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            if (cursor.moveToFirst()) {
                result = cursor.getInt(0)
            }
        }
        Timber.d("WAL checkpoint result: $result")
        return result
    }

    private fun copyFile(source: File, target: File) {
        if (!source.exists()) {
            throw IllegalStateException("Source file does not exist: ${source.absolutePath}")
        }
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        }
    }
}

/**
 * Exports the Room database to a user-selected URI via Storage Access Framework.
 * Uses WAL checkpoint for consistency and creates a local snapshot before copying.
 */
class DatabaseExporter(
    private val database: RoomDatabase,
    private val context: Context,
    // Allows injecting snapshot strategy for testing
    private val snapshotStrategy: SnapshotStrategy? = null
) {

    private val dbFileName = "appetijt_database"

    /**
     * Exports the database to the given URI.
     * Returns true on success, false on failure.
     */
    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        var snapshotFile: File? = null
        try {
            snapshotFile = createDatabaseSnapshot()
            copySnapshotToUri(snapshotFile, uri)
            Timber.d("Database exported successfully to $uri")
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to export database")
            false
        } finally {
            deleteSnapshot(snapshotFile)
        }
    }

    /**
     * Creates a consistent local snapshot of the database.
     * Uses VACUUM INTO on API 30+ (SQLite 3.27+), falls back to locked copy on older APIs.
     */
    private fun createDatabaseSnapshot(): File {
        val dbDir = context.getDatabasePath(dbFileName).parentFile
        val dbFile = File(dbDir, dbFileName)
        // Use cacheDir for snapshot to avoid leaving files in databases dir
        val snapshotFile = File(context.cacheDir, "${dbFileName}_snapshot_${System.currentTimeMillis()}.db")
        
        val strategy = snapshotStrategy ?: when {
            Build.VERSION.SDK_INT >= 30 -> VacuumIntoStrategy(database)
            else -> CheckpointCopyStrategy(database)
        }
        
        try {
            strategy.createSnapshot(dbFile, snapshotFile)
        } catch (e: Exception) {
            // If primary strategy fails, try fallback
            if (strategy !is CheckpointCopyStrategy) {
                Timber.w(e, "Primary snapshot strategy failed, falling back to checkpoint+copy")
                deleteSnapshot(snapshotFile) // Clean up partial snapshot
                CheckpointCopyStrategy(database).createSnapshot(dbFile, snapshotFile)
            } else {
                throw e
            }
        }
        
        return snapshotFile
    }

    /**
     * Copies the snapshot file to the user-selected URI.
     */
    private fun copySnapshotToUri(snapshotFile: File, uri: Uri) {
        val contentResolver: ContentResolver = context.contentResolver
        
        contentResolver.openOutputStream(uri).use { outputStream ->
            // Treat null output stream as failure
            val out = outputStream ?: throw IllegalStateException("ContentResolver returned null output stream for URI: $uri")
            copyFile(snapshotFile, out)
        }
    }

    /**
     * Copies a file to an output stream.
     */
    private fun copyFile(source: File, outputStream: OutputStream) {
        if (!source.exists()) {
            throw IllegalStateException("Source file does not exist: ${source.absolutePath}")
        }
        FileInputStream(source).use { inputStream ->
            inputStream.copyTo(outputStream)
            outputStream.flush()
        }
    }

    /**
     * Deletes the snapshot file if it exists.
     */
    private fun deleteSnapshot(snapshotFile: File?) {
        snapshotFile?.let { file ->
            if (file.exists() && !file.delete()) {
                Timber.w("Failed to delete snapshot file: ${file.absolutePath}")
            }
        }
    }
}
