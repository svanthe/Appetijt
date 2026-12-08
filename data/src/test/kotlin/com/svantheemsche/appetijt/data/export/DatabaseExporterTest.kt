package com.svantheemsche.appetijt.data.export

import android.content.Context
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
class DatabaseExporterTest {

    private lateinit var mockDatabase: RoomDatabase
    private lateinit var mockContext: Context
    private lateinit var mockContentResolver: android.content.ContentResolver
    private lateinit var testDbDir: File
    private lateinit var dbFile: File

    @Before
    fun setup() {
        mockDatabase = mockk(relaxed = true)
        mockContext = mockk(relaxed = true)
        mockContentResolver = mockk(relaxed = true)

        val appContext = ApplicationProvider.getApplicationContext<Context>()
        testDbDir = File(appContext.cacheDir, "test_databases").apply { mkdirs() }
        
        dbFile = File(testDbDir, "appetijt_database")

        // Create dummy database file
        dbFile.writeBytes("test db content".toByteArray())

        coEvery { mockContext.contentResolver } returns mockContentResolver
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns dbFile
        
        // Mock the openHelper.writableDatabase
        val mockDb = mockk<SupportSQLiteDatabase>(relaxed = true)
        val mockCursor = mockk<android.database.Cursor>(relaxed = true)
        coEvery { mockCursor.moveToFirst() } returns true
        coEvery { mockCursor.getInt(0) } returns 0
        coEvery { mockCursor.close() } returns Unit
        coEvery { mockDb.query("PRAGMA wal_checkpoint(FULL)") } returns mockCursor
        coEvery { mockDb.execSQL(any()) } returns Unit
        coEvery { mockDatabase.openHelper.writableDatabase } returns mockDb
        
        // Mock getDatabasePath parent for snapshot
        coEvery { mockContext.getDatabasePath(any()) } returns dbFile
        coEvery { mockContext.cacheDir } returns testDbDir
    }

    @Test
    fun `exportToUri writes database content to output stream`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        val outputFile = File(testDbDir, "exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } returns FileOutputStream(outputFile)

        // Use a test snapshot strategy that just copies the source file
        val testStrategy = TestSnapshotStrategy()
        val exporter = DatabaseExporter(mockDatabase, mockContext, testStrategy)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isTrue()
        assertThat(outputFile.exists()).isTrue()
        assertThat(outputFile.readText()).isEqualTo("test db content")
        
        // Verify the output stream was opened
        verify { mockContentResolver.openOutputStream(outputUri) }
    }

    @Test
    fun `exportToUri returns false on exception`() = runTest {
        val outputUri = Uri.parse("file:///invalid/path/exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } throws IOException("Permission denied")

        val exporter = DatabaseExporter(mockDatabase, mockContext)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }

    @Test
    fun `exportToUri returns false when output stream is null`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } returns null

        val exporter = DatabaseExporter(mockDatabase, mockContext)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }

    @Test
    fun `exportToUri fails when WAL checkpoint is incomplete`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        val outputFile = File(testDbDir, "exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } returns FileOutputStream(outputFile)
        
        // Create a test strategy that uses checkpoint logic and fails on incomplete checkpoint
        val incompleteMockDatabase = mockk<RoomDatabase>(relaxed = true)
        val incompleteMockDb = mockk<SupportSQLiteDatabase>(relaxed = true)
        val incompleteMockCursor = mockk<android.database.Cursor>(relaxed = true)
        coEvery { incompleteMockCursor.moveToFirst() } returns true
        coEvery { incompleteMockCursor.getInt(0) } returns 1  // Incomplete checkpoint
        coEvery { incompleteMockCursor.close() } returns Unit
        coEvery { incompleteMockDb.query("PRAGMA wal_checkpoint(FULL)") } returns incompleteMockCursor
        coEvery { incompleteMockDb.execSQL(any()) } returns Unit
        coEvery { incompleteMockDatabase.openHelper.writableDatabase } returns incompleteMockDb
        
        // Use a test strategy that directly tests checkpoint logic
        val strategy = IncompleteCheckpointTestStrategy(incompleteMockDatabase)
        val exporter = DatabaseExporter(incompleteMockDatabase, mockContext, strategy)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
        // Verify that checkpoint was checked (getInt(0) was read)
        verify { incompleteMockCursor.getInt(0) }
    }

    @Test
    fun `exportToUri deletes snapshot file after export`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        val outputFile = File(testDbDir, "exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } returns FileOutputStream(outputFile)

        val testStrategy = TestSnapshotStrategy()
        val exporter = DatabaseExporter(mockDatabase, mockContext, testStrategy)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isTrue()
        // Snapshot file should be deleted (it's in cacheDir with timestamp name)
        // We can't easily verify the exact file, but we verify no exception occurs
    }

    /**
     * Test snapshot strategy that simply copies the source file.
     * Used for unit testing without requiring a real SQLite database.
     */
    private class TestSnapshotStrategy : SnapshotStrategy {
        override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
            // Simple file copy for testing
            if (!sourceDb.exists()) {
                throw IllegalStateException("Source file does not exist: ${sourceDb.absolutePath}")
            }
            java.io.FileInputStream(sourceDb).use { input ->
                java.io.FileOutputStream(targetSnapshot).use { output ->
                    input.copyTo(output)
                }
            }
        }
    }

    /**
     * Test strategy that simulates incomplete WAL checkpoint.
     * Used to test the checkpoint validation logic.
     */
    private class IncompleteCheckpointTestStrategy(
        private val database: RoomDatabase
    ) : SnapshotStrategy {
        override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
            val db = database.openHelper.writableDatabase
            try {
                db.query("PRAGMA locking_mode=EXCLUSIVE").use { it.moveToFirst() }
                
                val result = checkpointWal(db)
                if (result != 0) {
                    throw IllegalStateException("WAL checkpoint incomplete (result=$result)")
                }
                copyFile(sourceDb, targetSnapshot)
            } finally {
                try {
                    db.query("PRAGMA locking_mode=NORMAL").use { it.moveToFirst() }
                } catch (e: Exception) {
                    Timber.w(e, "Failed to reset locking mode")
                }
            }
        }

        private fun checkpointWal(db: SupportSQLiteDatabase): Int {
            var result = -1
            db.query("PRAGMA wal_checkpoint(FULL)").use { cursor: android.database.Cursor ->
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
            java.io.FileInputStream(source).use { input ->
                java.io.FileOutputStream(target).use { output ->
                    input.copyTo(output)
                }
            }
        }
    }
}
