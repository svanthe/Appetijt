package com.svantheemsche.appetijt

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.svantheemsche.appetijt.data.export.DatabaseExporter
import com.svantheemsche.appetijt.data.local.AppetijtDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DatabaseExportImportRoundTripTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Close the database before clearing the instance to avoid leaving open connections
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
        context.deleteDatabase("test-export.db")
        context.deleteDatabase("test-roundtrip-source.db")
    }

    @After
    fun tearDown() {
        // Close the database before clearing the instance to avoid leaving open connections
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
        context.deleteDatabase("test-export.db")
        context.deleteDatabase("test-roundtrip-source.db")
    }

    @Test
    fun exportToUri_writesValidDatabaseWithRows() = runBlocking {
        val testDir = File(context.cacheDir, "test_exports").apply { mkdirs() }
        val outputFile = File(testDir, "test_export.db").apply { delete() }
        val uri = Uri.fromFile(outputFile)

        val room = Room.databaseBuilder(
            context,
            AppetijtDatabase::class.java,
            "test-export.db"
        )
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()

        try {
            val source = room.openHelper.writableDatabase
            source.execSQL(
                "INSERT INTO recipes (id, url, title, imageUrl, sourceApp) " +
                    "VALUES (1, 'https://example.com', 'Test Recipe', 'https://img.com', 'test')"
            )
            source.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-08', 1)")

            val result = DatabaseExporter(room, context).exportToUri(uri)

            assertThat(result).isTrue()
            assertThat(outputFile.exists()).isTrue()
            assertThat(outputFile.length()).isGreaterThan(0L)

            SQLiteDatabase.openDatabase(outputFile.path, null, SQLiteDatabase.OPEN_READONLY).use { exportedDb ->
                exportedDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("ok")
                }
                exportedDb.rawQuery("SELECT title FROM recipes WHERE id = 1", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("Test Recipe")
                }
                exportedDb.rawQuery("SELECT date FROM meal_plan WHERE id = 1", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("2026-12-08")
                }
            }
        } finally {
            room.close()
            outputFile.delete()
        }
    }

    @Test
    fun exportAndImportRoundTrip_replacesAppetijtDatabaseAndRestoresRows() = runBlocking {
        val testDir = File(context.cacheDir, "test_roundtrip").apply { mkdirs() }
        val exportedFile = File(testDir, "exported_roundtrip.db").apply { delete() }
        val exportedUri = Uri.fromFile(exportedFile)

        // 1. Seed source DB and export it
        val sourceRoom = Room.databaseBuilder(
            context,
            AppetijtDatabase::class.java,
            "test-roundtrip-source.db"
        )
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()

        try {
            val sourceDb = sourceRoom.openHelper.writableDatabase
            sourceDb.execSQL(
                "INSERT INTO recipes (id, url, title, imageUrl, sourceApp) " +
                    "VALUES (100, 'https://example.com/exported', 'Exported RoundTrip Recipe', 'https://img.com', 'test')"
            )
            sourceDb.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (100, '2026-12-20', 100)")

            assertThat(DatabaseExporter(sourceRoom, context).exportToUri(exportedUri)).isTrue()
        } finally {
            sourceRoom.close()
        }

        // 2. Seed destination appetijt_database with different rows and import over it
        val targetRoom = AppetijtDatabase.getDatabase(context)
        val targetDb = targetRoom.openHelper.writableDatabase
        targetDb.execSQL(
            "INSERT INTO recipes (id, url, title, imageUrl, sourceApp) " +
                "VALUES (999, 'https://old.com', 'Old Recipe', 'https://old.com', 'old')"
        )
        targetDb.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (999, '2026-12-01', 999)")

        val importResult = DatabaseExporter(targetRoom, context).importFromUri(exportedUri)
        assertThat(importResult).isTrue()

        // 3. Reopen appetijt_database and verify imported rows replaced old rows
        val reopenedRoom = AppetijtDatabase.getDatabase(context)
        try {
            val db = reopenedRoom.openHelper.writableDatabase
            db.query(SimpleSQLiteQuery("SELECT title FROM recipes WHERE id = 100")).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Exported RoundTrip Recipe")
            }
            db.query(SimpleSQLiteQuery("SELECT title FROM recipes WHERE id = 999")).use { cursor ->
                assertThat(cursor.moveToFirst()).isFalse()
            }
            db.query(SimpleSQLiteQuery("SELECT date FROM meal_plan WHERE id = 100")).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("2026-12-20")
            }
        } finally {
            reopenedRoom.close()
            exportedFile.delete()
        }
    }

    @Test
    fun exportSettings_launchesCreateDocumentIntent_andExportsValidDatabase() {
        val testDir = File(context.cacheDir, "test_ui_export").apply { mkdirs() }
        val outputFile = File(testDir, "ui_export.db")
        // Clear any leftover file from previous runs so checks depend on current run output
        outputFile.delete()
        outputFile.createNewFile()
        val outputUri = Uri.fromFile(outputFile)

        Intents.init()
        try {
            intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(
                Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(outputUri))
            )

            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.onNodeWithTag("settings_button").performClick()
                composeRule.onNodeWithTag("settings_export_button")
                    .performScrollTo()
                    .performClick()

                intended(hasAction(Intent.ACTION_CREATE_DOCUMENT))

                // Wait for export to complete by polling until the file is a valid SQLite DB
                // (non-empty file doesn't mean export finished - chunks are written incrementally)
                composeRule.waitUntil(timeoutMillis = 15_000) {
                    outputFile.exists() && outputFile.length() > 0L && isValidSqliteDatabase(outputFile)
                }
            }

            SQLiteDatabase.openDatabase(outputFile.path, null, SQLiteDatabase.OPEN_READONLY).use { exportedDb ->
                exportedDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("ok")
                }
            }
        } finally {
            Intents.release()
            outputFile.delete()
        }
    }

    private fun isValidSqliteDatabase(file: File): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        return try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == "ok"
                }
            }
        } catch (e: Exception) {
            false
        }
    }
}
