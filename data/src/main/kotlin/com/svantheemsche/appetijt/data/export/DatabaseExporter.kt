package com.svantheemsche.appetijt.data.export

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import androidx.room.RoomDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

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
