package com.svantheemsche.appetijt.data.export

import android.content.Context
import android.net.Uri
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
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
        coEvery { mockDatabase.openHelper.writableDatabase } returns mockDb
    }

    @Test
    fun `exportToUri writes database content to output stream`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        val outputFile = File(testDbDir, "exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } returns FileOutputStream(outputFile)

        val exporter = DatabaseExporter(mockDatabase, mockContext, AppetijtDatabase::class.java)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isTrue()
        assertThat(outputFile.exists()).isTrue()
        assertThat(outputFile.readText()).isEqualTo("test db content")
        
        verify { mockDatabase.openHelper.writableDatabase }
        verify { mockContentResolver.openOutputStream(outputUri) }
    }

    @Test
    fun `exportToUri returns false on exception`() = runTest {
        val outputUri = Uri.parse("file:///invalid/path/exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } throws IOException("Permission denied")

        val exporter = DatabaseExporter(mockDatabase, mockContext, AppetijtDatabase::class.java)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }
}