package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

interface SnapshotStrategy {
    fun createSnapshot(sourceDb: File, targetSnapshot: File)
}

class VacuumIntoStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val db = database.openHelper.writableDatabase
        db.execSQL("VACUUM INTO '${targetSnapshot.absolutePath}'")
    }
}

class CheckpointCopyStrategy(private val database: RoomDatabase) : SnapshotStrategy {
    override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
        val supportDb = database.openHelper.writableDatabase
        try {
            supportDb.query("PRAGMA locking_mode=EXCLUSIVE", emptyArray()).use { it.moveToFirst() }
            supportDb.query("SELECT 1 FROM sqlite_master LIMIT 1", emptyArray()).use { it.moveToFirst() }
            
            val result = checkpointWal(supportDb)
            if (result != 0) {
                throw IllegalStateException("WAL checkpoint incomplete (result=$result)")
            }
            copyFile(sourceDb, targetSnapshot)
        } finally {
            try {
                supportDb.query("PRAGMA locking_mode=NORMAL", emptyArray()).use { it.moveToFirst() }
                supportDb.query("SELECT * FROM sqlite_master LIMIT 1", emptyArray()).use { it.moveToFirst() }
            } catch (e: Exception) {
                Timber.w(e, "Failed to reset locking mode or release locks")
            }
        }
    }

    private fun checkpointWal(db: SupportSQLiteDatabase): Int {
        var result = -1
        db.query("PRAGMA wal_checkpoint(FULL)", emptyArray()).use { cursor: Cursor ->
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

class DatabaseExporter(
    private val database: RoomDatabase,
    private val context: Context,
    private val snapshotStrategy: SnapshotStrategy? = null
) {
    private val dbFileName = "appetijt_database"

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

    private fun createDatabaseSnapshot(): File {
        val dbDir = context.getDatabasePath(dbFileName).parentFile
        val dbFile = File(dbDir, dbFileName)
        val snapshotFile = File(context.cacheDir, "${dbFileName}_snapshot_${System.currentTimeMillis()}.db")
        val strategy = snapshotStrategy ?: when {
            Build.VERSION.SDK_INT >= 30 -> VacuumIntoStrategy(database)
            else -> CheckpointCopyStrategy(database)
        }
        try {
            strategy.createSnapshot(dbFile, snapshotFile)
        } catch (e: Exception) {
            deleteSnapshot(snapshotFile)
            throw e
        }
        return snapshotFile
    }

    private fun copySnapshotToUri(snapshotFile: File, uri: Uri) {
        val contentResolver: ContentResolver = context.contentResolver
        contentResolver.openOutputStream(uri).use { outputStream ->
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
