package com.svantheemsche.appetijt.data.export

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

        coEvery { mockContext.cacheDir } returns testDbDir
    }

    @Test
    fun `exportToUri writes database content to output stream`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")
        val outputFile = File(testDbDir, "exported.db")

        coEvery { mockContentResolver.openOutputStream(outputUri, "wt") } returns FileOutputStream(outputFile)

        // Use a test snapshot strategy that just copies the source file
        val testStrategy = TestSnapshotStrategy()
        val exporter = DatabaseExporter(mockDatabase, mockContext, testStrategy)

        val result = exporter.exportToUri(outputUri)

        assertThat(result).isTrue()
        assertThat(outputFile.exists()).isTrue()
        assertThat(outputFile.readText()).isEqualTo("test db content")

        // Verify the output stream was opened
        verify { mockContentResolver.openOutputStream(outputUri, "wt") }
    }

    @Test
    fun `exportToUri returns false on exception`() = runTest {
        val outputUri = Uri.parse("file:///invalid/path/exported.db")

        coEvery { mockContentResolver.openOutputStream(outputUri, "wt") } throws IOException("Permission denied")

        val exporter = DatabaseExporter(mockDatabase, mockContext, TestSnapshotStrategy())

        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }

    @Test
    fun `exportToUri returns false when output stream is null`() = runTest {
        val outputUri = Uri.parse("file://${testDbDir}/exported.db")

        coEvery { mockContentResolver.openOutputStream(outputUri, "wt") } returns null

        val exporter = DatabaseExporter(mockDatabase, mockContext, TestSnapshotStrategy())

        val result = exporter.exportToUri(outputUri)

        assertThat(result).isFalse()
    }

    @Test
    fun `exportToUri removes a partial snapshot without opening the destination`() = runTest {
        val uri = Uri.parse("file://${testDbDir}/exported.db")
        lateinit var partialSnapshot: File
        val failingStrategy = object : SnapshotStrategy {
            override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
                partialSnapshot = targetSnapshot
                targetSnapshot.writeText("partial snapshot")
                throw IOException("Snapshot failed")
            }
        }
        val exporter = DatabaseExporter(mockDatabase, mockContext, failingStrategy)

        assertThat(exporter.exportToUri(uri)).isFalse()
        assertThat(partialSnapshot.exists()).isFalse()
        verify(exactly = 0) { mockContentResolver.openOutputStream(uri, "wt") }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `production snapshot contains committed WAL data and the Room schema`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outputFile = File(testDbDir, "exported.db")
        val uri = Uri.fromFile(outputFile)
        coEvery { mockContentResolver.openOutputStream(uri, "wt") } answers { FileOutputStream(outputFile) }

        val room = Room.databaseBuilder(context, AppetijtDatabase::class.java, "export-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val source = room.openHelper.writableDatabase
            source.execSQL("INSERT INTO recipes (id, url, title) VALUES (7, 'https://example.com', 'Merguez')")
            source.execSQL("INSERT INTO meal_plan (date, recipeId) VALUES ('2026-12-08', 7)")
            source.execSQL("INSERT INTO recipes (id, url, title) VALUES (12, 'https://example.com', 'Deleted')")
            source.execSQL("DELETE FROM recipes WHERE id = 12")
            assertThat(File(source.path + "-wal").length()).isGreaterThan(0L)

            assertThat(DatabaseExporter(room, mockContext).exportToUri(uri)).isTrue()
        } finally {
            room.close()
        }

        SQLiteDatabase.openDatabase(outputFile.path, null, SQLiteDatabase.OPEN_READONLY).use { exported ->
            assertThat(exported.version).isEqualTo(1)
            exported.rawQuery("PRAGMA integrity_check", null).use {
                assertThat(it.moveToFirst()).isTrue()
                assertThat(it.getString(0)).isEqualTo("ok")
            }
            exported.rawQuery("SELECT title FROM recipes JOIN meal_plan ON recipes.id = meal_plan.recipeId", null).use {
                assertThat(it.moveToFirst()).isTrue()
                assertThat(it.getString(0)).isEqualTo("Merguez")
                assertThat(it.moveToNext()).isFalse()
            }
            exported.rawQuery("SELECT seq FROM sqlite_sequence WHERE name = 'recipes'", null).use {
                assertThat(it.moveToFirst()).isTrue()
                assertThat(it.getLong(0)).isEqualTo(12)
            }
        }
    }

    @Test
    fun `exports wait for the previous destination to close even across exporter instances`() = runTest {
        val firstUri = Uri.parse("content://test/first")
        val secondUri = Uri.parse("content://test/second")
        val firstClosing = CompletableDeferred<Unit>()
        val allowFirstClose = CountDownLatch(1)
        val secondStarted = CompletableDeferred<Unit>()
        coEvery { mockContentResolver.openOutputStream(firstUri, "wt") } returns
            object : ByteArrayOutputStream() {
                override fun close() {
                    firstClosing.complete(Unit)
                    check(allowFirstClose.await(5, TimeUnit.SECONDS))
                    throw IOException("Provider could not finish writing")
                }
            }
        coEvery { mockContentResolver.openOutputStream(secondUri, "wt") } returns ByteArrayOutputStream()
        val firstExporter = DatabaseExporter(mockDatabase, mockContext, TestSnapshotStrategy())
        val secondExporter = DatabaseExporter(mockDatabase, mockContext, object : SnapshotStrategy {
            override fun createSnapshot(sourceDb: File, targetSnapshot: File) {
                secondStarted.complete(Unit)
                TestSnapshotStrategy().createSnapshot(sourceDb, targetSnapshot)
            }
        })

        val first = async { firstExporter.exportToUri(firstUri) }
        firstClosing.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { secondExporter.exportToUri(secondUri) }
        try {
            val startedDuringClose = withContext(Dispatchers.Default) {
                withTimeoutOrNull(250) { secondStarted.await() }
            }
            assertThat(startedDuringClose).isNull()
            assertThat(first.isCompleted).isFalse()
        } finally {
            allowFirstClose.countDown()
        }
        assertThat(first.await()).isFalse()
        assertThat(second.await()).isTrue()
        assertThat(testDbDir.listFiles().orEmpty().none { it.name.startsWith("appetijt_database_snapshot_") }).isTrue()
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
