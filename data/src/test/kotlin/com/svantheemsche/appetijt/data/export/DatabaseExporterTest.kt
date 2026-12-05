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
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class DatabaseExporterTest {

    private lateinit var mockContext: Context
    private lateinit var mockContentResolver: android.content.ContentResolver
    private lateinit var testDbDir: File

    @Before
    fun setup() {
        mockContext = mockk(relaxed = true)
        mockContentResolver = mockk(relaxed = true)

        val appContext = ApplicationProvider.getApplicationContext<Context>()
        testDbDir = File(appContext.cacheDir, "test_databases").apply { mkdirs() }
        
        coEvery { mockContext.contentResolver } returns mockContentResolver
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")
    }

    @After
    fun teardown() {
        testDbDir.deleteRecursively()
    }

    @Test
    fun `exportToUri returns false on exception`() = runTest {
        val outputUri = Uri.parse("file:///invalid/path/exported.db")
        
        coEvery { mockContentResolver.openOutputStream(outputUri) } throws IOException("Permission denied")

        val exporter = DatabaseExporter(mockContext, AppetijtDatabase::class.java)
        
        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }
}