package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

class DatabaseExporter(private val database: RoomDatabase, private val context: Context) {

    private val dbFileName = "appetijt_database"
    private val walFileName = "${dbFileName}-wal"
    private val shmFileName = "${dbFileName}-shm"

    suspend fun exportToUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            forceWalCheckpoint()
            copyDatabaseToUri(uri)
            Timber.d("Database exported successfully to $uri")
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to export database")
            false
        }
    }

    suspend fun importFromUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            closeDatabase()
            copyUriToDatabase(uri)
            forceWalCheckpoint()
            Timber.d("Database imported successfully from $uri")
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to import database")
            false
        }
    }

    private fun forceWalCheckpoint() {
        val db = database.openHelper.writableDatabase
        db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: Cursor ->
            cursor.moveToFirst()
            val result = cursor.getInt(0)
            Timber.d("WAL checkpoint result: $result (0=success)")
        }
    }

    private fun copyDatabaseToUri(uri: Uri) {
        val contentResolver: ContentResolver = context.contentResolver
        val dbDir = context.getDatabasePath(dbFileName).parentFile

        val dbFile = File(dbDir, dbFileName)

        contentResolver.openOutputStream(uri).use { outputStream ->
            outputStream?.let { out ->
                copyFile(dbFile, out)
            }
        }
    }

    private fun copyUriToDatabase(uri: Uri) {
        val contentResolver: ContentResolver = context.contentResolver
        val dbDir = context.getDatabasePath(dbFileName).parentFile

        val dbFile = File(dbDir, dbFileName)
        val walFile = File(dbDir, walFileName)
        val shmFile = File(dbDir, shmFileName)

        // Delete existing WAL/SHM files
        walFile.delete()
        shmFile.delete()

        contentResolver.openInputStream(uri).use { inputStream ->
            inputStream?.let { input ->
                FileOutputStream(dbFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
        }
    }

    private fun closeDatabase() {
        database.close()
    }

    private fun copyFile(file: File, outputStream: OutputStream) {
        if (!file.exists()) {
            Timber.w("File does not exist: ${file.absolutePath}")
            return
        }
        FileInputStream(file).use { inputStream ->
            inputStream.copyTo(outputStream)
            outputStream.flush()
        }
    }
}