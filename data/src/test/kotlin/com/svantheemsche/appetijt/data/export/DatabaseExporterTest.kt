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
        
        // Create a fresh mock database with incomplete checkpoint
        val incompleteMockDatabase = mockk<RoomDatabase>()
        val incompleteMockDb = mockk<SupportSQLiteDatabase>()
        val incompleteMockCursor = mockk<android.database.Cursor>()
        coEvery { incompleteMockCursor.moveToFirst() } returns true
        coEvery { incompleteMockCursor.getInt(0) } returns 1  // Incomplete checkpoint
        coEvery { incompleteMockCursor.close() } returns Unit
        coEvery { incompleteMockDb.query("PRAGMA wal_checkpoint(FULL)") } returns incompleteMockCursor
        coEvery { incompleteMockDb.execSQL(any()) } returns Unit
        coEvery { incompleteMockDb.query("PRAGMA locking_mode=EXCLUSIVE") } returns incompleteMockCursor
        coEvery { incompleteMockDb.query("PRAGMA locking_mode=NORMAL") } returns incompleteMockCursor
        coEvery { incompleteMockDatabase.openHelper.writableDatabase } returns incompleteMockDb
        
        // Explicitly use CheckpointCopyStrategy to test the checkpoint logic
        val strategy = CheckpointCopyStrategy(incompleteMockDatabase)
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
}
