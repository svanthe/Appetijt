package com.svantheemsche.appetijt.data.export

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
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
            assertThat(exported.version).isEqualTo(AppetijtDatabase.DATABASE_VERSION)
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
            object : java.io.ByteArrayOutputStream() {
                override fun close() {
                    firstClosing.complete(Unit)
                    check(allowFirstClose.await(5, TimeUnit.SECONDS))
                    throw IOException("Provider could not finish writing")
                }
            }
        coEvery { mockContentResolver.openOutputStream(secondUri, "wt") } returns java.io.ByteArrayOutputStream()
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

    // =========================================================================
    // IMPORT TESTS - Schema validation tests
    // =========================================================================

    @Test
    fun `importFromUri returns false when input stream is null`() = runTest {
        val inputUri = Uri.parse("content://test/input.db")
        coEvery { mockContext.contentResolver.openInputStream(inputUri) } returns null

        val exporter = DatabaseExporter(mockDatabase, mockContext)

        val result = exporter.importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    fun `importFromUri returns false on IOException`() = runTest {
        val inputUri = Uri.parse("content://test/input.db")
        val tempFile = File(testDbDir, "temp_import.db")
        tempFile.writeText("corrupt data")

        coEvery { mockContext.contentResolver.openInputStream(inputUri) } throws IOException("Read failed")
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        val exporter = DatabaseExporter(mockDatabase, mockContext)

        val result = exporter.importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database with failed integrity check`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "corrupt.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a corrupt SQLite file
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE corrupt (id INTEGER)")
        }
        // Actually corrupt the file
        inputFile.writeBytes("not a sqlite database".toByteArray())

        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        val exporter = DatabaseExporter(mockDatabase, mockContext)

        val result = exporter.importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database missing required tables`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "missing_tables.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a valid SQLite database but without required tables (only room_master_table)
        // Include valid identity_hash so schema hash check doesn't mask the table check
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'e862937afb3e3cefd658a492cfbf1513')")
            db.execSQL("PRAGMA user_version = 1")
        }

        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        val exporter = DatabaseExporter(mockDatabase, mockContext)

        val result = exporter.importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database with wrong user_version`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Create a valid SQLite database with correct tables and identity_hash but wrong user_version
        val inputFile = File(testDbDir, "wrong_version.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a valid SQLite database with correct tables and identity_hash but wrong user_version
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT)")
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'e862937afb3e3cefd658a492cfbf1513')")
            db.execSQL("PRAGMA user_version = 99")
        }

        // Use a real current Room database for expected hash
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "current-db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val exporter = DatabaseExporter(currentRoom, mockContext)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database missing required columns in recipes`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "missing_columns.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a valid SQLite database but missing required columns in recipes
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT)") // missing title, imageUrl, sourceApp
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'e862937afb3e3cefd658a492cfbf1513')")
            db.execSQL("PRAGMA user_version = 1")
        }

        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        // Use a real current Room database so getExpectedIdentityHash() reads a real hash
        // from room_master_table, ensuring the column check is what rejects the import.
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "current-db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val exporter = DatabaseExporter(currentRoom, mockContext)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database missing required columns in meal_plan`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "missing_mealplan_columns.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a valid SQLite database but missing required columns in meal_plan
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT)")
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT)") // missing recipeId
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'e862937afb3e3cefd658a492cfbf1513')")
            db.execSQL("PRAGMA user_version = 1")
        }

        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        // Use a real current Room database so getExpectedIdentityHash() reads a real hash
        // from room_master_table, ensuring the column check is what rejects the import.
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "current-db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val exporter = DatabaseExporter(currentRoom, mockContext)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current database missing grocery tables`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v3_missing_grocery_tables.db")
        val inputUri = Uri.fromFile(inputFile)
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "v3-schema-check.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val identityHash = readIdentityHash(currentRoom)
            SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
                db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT, ingredients TEXT NOT NULL DEFAULT '')")
                db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(identityHash))
                db.execSQL("PRAGMA user_version = ${AppetijtDatabase.DATABASE_VERSION}")
            }
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val result = DatabaseExporter(currentRoom, mockContext).importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with oversized recipe ingredients`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v4_oversized_ingredients.db")
        val inputUri = Uri.fromFile(inputFile)
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "v4-bounds-check.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val oversized = "[\"" +
                "a".repeat(com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters.MAX_SERIALIZED_INGREDIENTS_LENGTH * 4 + 4) +
                "\"]"
            writeV4RestoreFixture(inputFile, readIdentityHash(currentRoom), oversized)
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val result = DatabaseExporter(currentRoom, mockContext).importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with too many recipe ingredient lines`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v4_too_many_ingredients.db")
        val inputUri = Uri.fromFile(inputFile)
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "v4-bounds-check.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val tooMany = List(
                com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters.MAX_INGREDIENTS + 1
            ) { "\"line\"" }.joinToString(prefix = "[", postfix = "]")
            writeV4RestoreFixture(inputFile, readIdentityHash(currentRoom), tooMany)
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val result = DatabaseExporter(currentRoom, mockContext).importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current database missing recipe ingredients column`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v4_missing_ingredients.db")
        val inputUri = Uri.fromFile(inputFile)
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "v4-schema-check.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val identityHash = readIdentityHash(currentRoom)
            SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
                db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT)")
                db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
                db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
                db.execSQL("CREATE TABLE grocery_items (skuId TEXT NOT NULL, technicalArticleNumber TEXT NOT NULL, nameShort TEXT NOT NULL, mainCategory TEXT NOT NULL, unitOfMeasure TEXT NOT NULL, standardUnitSize REAL NOT NULL, providerProductId TEXT, rawCategoryPath TEXT, PRIMARY KEY(skuId))")
                db.execSQL("CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber ON grocery_items (technicalArticleNumber)")
                db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
                db.execSQL("CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, groceryIdFk TEXT NOT NULL, quantityPurchased REAL NOT NULL, effectivePricePerUom REAL NOT NULL, FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(identityHash))
                db.execSQL("PRAGMA user_version = ${AppetijtDatabase.DATABASE_VERSION}")
            }
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val result = DatabaseExporter(currentRoom, mockContext).importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects legacy v2 database missing purchase log columns`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v2_missing_purchase_columns.db")
        val inputUri = Uri.fromFile(inputFile)
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT)")
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
            db.execSQL(
                """
                CREATE TABLE grocery_items (
                    skuId TEXT NOT NULL PRIMARY KEY,
                    technicalArticleNumber TEXT NOT NULL,
                    nameShort TEXT NOT NULL,
                    mainCategory TEXT NOT NULL,
                    unitOfMeasure TEXT NOT NULL,
                    standardUnitSize REAL NOT NULL,
                    providerProductId TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY, groceryIdFk TEXT, quantityPurchased REAL)"
            )
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V2_IDENTITY_HASH)
            )
            db.execSQL("PRAGMA user_version = 2")
        }
        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        val result = DatabaseExporter(mockDatabase, mockContext).importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects legacy v2 database with extra grocery column`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "v2_extra_grocery_column.db")
        val inputUri = Uri.fromFile(inputFile)
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT)")
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
            db.execSQL(
                """
                CREATE TABLE grocery_items (
                    skuId TEXT NOT NULL PRIMARY KEY,
                    technicalArticleNumber TEXT NOT NULL,
                    nameShort TEXT NOT NULL,
                    mainCategory TEXT NOT NULL,
                    unitOfMeasure TEXT NOT NULL,
                    standardUnitSize REAL NOT NULL,
                    providerProductId TEXT,
                    extraColumn TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber " +
                    "ON grocery_items (technicalArticleNumber)"
            )
            db.execSQL(
                "CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)"
            )
            db.execSQL(
                """
                CREATE TABLE purchase_log (
                    transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    groceryIdFk TEXT NOT NULL,
                    quantityPurchased REAL NOT NULL,
                    effectivePricePerUom REAL NOT NULL,
                    FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)"
            )
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V2_IDENTITY_HASH)
            )
            db.execSQL("PRAGMA user_version = 2")
        }
        coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
            context.contentResolver.openInputStream(inputUri)
        }
        coEvery { mockContext.cacheDir } returns testDbDir
        coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

        val result = DatabaseExporter(mockDatabase, mockContext).importFromUri(inputUri)

        assertThat(result).isFalse()
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database with mismatched Room schema hash`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "wrong_schema_hash.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a database with correct tables but different schema hash (extra column changes hash)
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY, url TEXT, title TEXT, imageUrl TEXT, sourceApp TEXT, extra_column TEXT)")
            db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT, recipeId INTEGER)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'different_hash')")
            db.execSQL("PRAGMA user_version = 1")
        }

        // Use a real Room database as the CURRENT database (not the mock)
        // so that getExpectedIdentityHash() reads a real hash from room_master_table
        // This ensures the comparison step is what rejects the import
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "current-db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            coEvery { mockContext.contentResolver.openInputStream(inputUri) } answers {
                context.contentResolver.openInputStream(inputUri)
            }
            coEvery { mockContext.cacheDir } returns testDbDir
            coEvery { mockContext.getDatabasePath("appetijt_database") } returns File(testDbDir, "appetijt_database")

            val exporter = DatabaseExporter(currentRoom, mockContext)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isFalse()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri accepts database with matching Room schema hash`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "matching_schema_hash.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a database by exporting from a real Room database
        // This will have the CORRECT schema hash (matching the current database)
        // Use the same database name as the import test to ensure matching identity_hash
        val sourceRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "import-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val source = sourceRoom.openHelper.writableDatabase
            source.execSQL("INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES (1, 'https://example.com', 'Test Recipe', 'https://img.com', 'test')")
            source.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-08', 1)")

            // Export to file - this will have the correct identity_hash
            val outputFile = File(testDbDir, "exported_for_matching_hash.db")
            val uri = Uri.fromFile(outputFile)
            assertThat(DatabaseExporter(sourceRoom, context).exportToUri(uri)).isTrue()

            // Copy to input file
            java.io.FileInputStream(outputFile).use { input ->
                java.io.FileOutputStream(inputFile).use { output ->
                    input.copyTo(output)
                }
            }
        } finally {
            sourceRoom.close()
        }

        // Use a NEW Room database instance as the CURRENT database
        // It will have the same schema hash as the exported file (same db name)
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "import-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            // Use real context for import (mock doesn't support close())
            val exporter = DatabaseExporter(currentRoom, context)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isTrue()
        } finally {
            currentRoom.close()
        }
    }

    @Test
    @Config(sdk = [29])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri accepts valid database with correct schema`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "valid_import.db")
        val inputUri = Uri.fromFile(inputFile)

        // Create a valid database by exporting from a real Room database
        val room = Room.databaseBuilder(context, AppetijtDatabase::class.java, "import-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val source = room.openHelper.writableDatabase
            source.execSQL("INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES (1, 'https://example.com', 'Test Recipe', 'https://img.com', 'test')")
            source.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-08', 1)")

            // Export to file
            val outputFile = File(testDbDir, "exported_for_import.db")
            val uri = Uri.fromFile(outputFile)
            assertThat(DatabaseExporter(room, context).exportToUri(uri)).isTrue()

            // Copy to input file
            java.io.FileInputStream(outputFile).use { input ->
                java.io.FileOutputStream(inputFile).use { output ->
                    input.copyTo(output)
                }
            }
        } finally {
            room.close()
        }

        // Create a NEW database instance for import (the old one was closed)
        val importRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "import-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            // Use real context for import (mock doesn't support close())
            val exporter = DatabaseExporter(importRoom, context)

            val result = exporter.importFromUri(inputUri)

            assertThat(result).isTrue()
        } finally {
            importRoom.close()
        }
    }

    @Test
    @Config(sdk = [24, 29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri accepts legacy v1 database and migrates on open`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "legacy_v1.db")
        val inputUri = Uri.fromFile(inputFile)
        context.deleteDatabase("appetijt_database")
        AppetijtDatabase.clearInstance()

        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL(
                """
                CREATE TABLE recipes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    imageUrl TEXT,
                    sourceApp TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE meal_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    date TEXT NOT NULL,
                    recipeId INTEGER NOT NULL,
                    FOREIGN KEY(recipeId) REFERENCES recipes(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
            db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V1_IDENTITY_HASH)
            )
            db.execSQL("INSERT INTO recipes (id, url, title) VALUES (1, 'https://example.com/legacy', 'Legacy Recipe')")
            db.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-08', 1)")
            db.execSQL("PRAGMA user_version = 1")
        }

        try {
            val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
            try {
                val exporter = DatabaseExporter(currentRoom, context)
                assertThat(exporter.importFromUri(inputUri)).isTrue()
            } finally {
                currentRoom.close()
            }
            AppetijtDatabase.clearInstance()

            val restored = AppetijtDatabase.getDatabase(context)
            try {
                val db = restored.openHelper.readableDatabase
                db.query("SELECT title FROM recipes WHERE id = 1").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("Legacy Recipe")
                }
                db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'grocery_items'").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                }
                db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'purchase_log'").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                }
                db.query("SELECT name FROM pragma_table_info('grocery_items') WHERE name = 'rawCategoryPath'").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                }
            } finally {
                AppetijtDatabase.clearInstance()
            }
        } finally {
            AppetijtDatabase.clearInstance()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [24, 29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri accepts legacy v2 database and migrates on open`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "legacy_v2.db")
        val inputUri = Uri.fromFile(inputFile)
        context.deleteDatabase("appetijt_database")
        AppetijtDatabase.clearInstance()

        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL(
                """
                CREATE TABLE recipes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    imageUrl TEXT,
                    sourceApp TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE meal_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    date TEXT NOT NULL,
                    recipeId INTEGER NOT NULL,
                    FOREIGN KEY(recipeId) REFERENCES recipes(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
            db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
            db.execSQL(
                """
                CREATE TABLE grocery_items (
                    skuId TEXT NOT NULL,
                    technicalArticleNumber TEXT NOT NULL,
                    nameShort TEXT NOT NULL,
                    mainCategory TEXT NOT NULL,
                    unitOfMeasure TEXT NOT NULL,
                    standardUnitSize REAL NOT NULL,
                    providerProductId TEXT,
                    PRIMARY KEY(skuId)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber " +
                    "ON grocery_items (technicalArticleNumber)"
            )
            db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
            db.execSQL(
                """
                CREATE TABLE purchase_log (
                    transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    groceryIdFk TEXT NOT NULL,
                    quantityPurchased REAL NOT NULL,
                    effectivePricePerUom REAL NOT NULL,
                    FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V2_IDENTITY_HASH)
            )
            db.execSQL("INSERT INTO recipes (id, url, title) VALUES (1, 'https://example.com/legacy-v2', 'Legacy V2 Recipe')")
            db.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-08', 1)")
            db.execSQL(
                "INSERT INTO grocery_items (skuId, technicalArticleNumber, nameShort, mainCategory, unitOfMeasure, standardUnitSize) " +
                    "VALUES ('SKU1', 'TAN1', 'Legacy Item', 'Zuivel', 'L', 1.0)"
            )
            db.execSQL("PRAGMA user_version = 2")
        }

        try {
            val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
            try {
                val exporter = DatabaseExporter(currentRoom, context)
                assertThat(exporter.importFromUri(inputUri)).isTrue()
            } finally {
                currentRoom.close()
            }
            AppetijtDatabase.clearInstance()

            val restored = AppetijtDatabase.getDatabase(context)
            try {
                val db = restored.openHelper.readableDatabase
                db.query("SELECT title FROM recipes WHERE id = 1").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("Legacy V2 Recipe")
                }
                db.query("SELECT nameShort FROM grocery_items WHERE skuId = 'SKU1'").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("Legacy Item")
                }
                db.query("SELECT name FROM pragma_table_info('grocery_items') WHERE name = 'rawCategoryPath'").use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                }
            } finally {
                AppetijtDatabase.clearInstance()
            }
        } finally {
            AppetijtDatabase.clearInstance()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [24, 29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri accepts legacy v3 database and migrates ingredients column on open`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, "legacy_v3.db")
        val inputUri = Uri.fromFile(inputFile)
        context.deleteDatabase("appetijt_database")
        AppetijtDatabase.clearInstance()

        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL(
                """
                CREATE TABLE recipes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    imageUrl TEXT,
                    sourceApp TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE meal_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    date TEXT NOT NULL,
                    recipeId INTEGER NOT NULL,
                    FOREIGN KEY(recipeId) REFERENCES recipes(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
            db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
            db.execSQL(
                """
                CREATE TABLE grocery_items (
                    skuId TEXT NOT NULL,
                    technicalArticleNumber TEXT NOT NULL,
                    nameShort TEXT NOT NULL,
                    mainCategory TEXT NOT NULL,
                    unitOfMeasure TEXT NOT NULL,
                    standardUnitSize REAL NOT NULL,
                    providerProductId TEXT,
                    rawCategoryPath TEXT,
                    PRIMARY KEY(skuId)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber " +
                    "ON grocery_items (technicalArticleNumber)"
            )
            db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
            db.execSQL(
                """
                CREATE TABLE purchase_log (
                    transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    groceryIdFk TEXT NOT NULL,
                    quantityPurchased REAL NOT NULL,
                    effectivePricePerUom REAL NOT NULL,
                    FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V3_IDENTITY_HASH)
            )
            db.execSQL("INSERT INTO recipes (id, url, title) VALUES (1, 'https://example.com/legacy-v3', 'Legacy V3 Recipe')")
            db.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (1, '2026-12-28', 1)")
            db.execSQL(
                "INSERT INTO grocery_items (skuId, technicalArticleNumber, nameShort, mainCategory, unitOfMeasure, standardUnitSize, rawCategoryPath) " +
                    "VALUES ('SKU1', 'TAN1', 'Legacy V3 Item', 'Zuivel', 'L', 1.0, 'Zuivel/Melk')"
            )
            db.execSQL("PRAGMA user_version = 3")
        }

        try {
            val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
            try {
                val exporter = DatabaseExporter(currentRoom, context)
                assertThat(exporter.importFromUri(inputUri)).isTrue()
            } finally {
                currentRoom.close()
            }
            AppetijtDatabase.clearInstance()

            val restored = AppetijtDatabase.getDatabase(context)
            try {
                val keptRecipe = restored.recipeDao().getRecipeById(1)
                assertThat(keptRecipe?.title).isEqualTo("Legacy V3 Recipe")
                assertThat(keptRecipe?.ingredients).isEmpty()
                val keptItem = restored.groceryItemDao().getGroceryItemBySku("SKU1")
                assertThat(keptItem?.nameShort).isEqualTo("Legacy V3 Item")
                assertThat(keptItem?.rawCategoryPath).isEqualTo("Zuivel/Melk")
            } finally {
                AppetijtDatabase.clearInstance()
            }
        } finally {
            AppetijtDatabase.clearInstance()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [29])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri replaces existing database and original data is gone`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Create source database with distinct data
        val sourceRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "import-source.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        val inputFile = File(testDbDir, "import_replace.db")
        val inputUri = Uri.fromFile(inputFile)
        try {
            val source = sourceRoom.openHelper.writableDatabase
            source.execSQL("INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES (100, 'https://import.com', 'Imported Recipe', 'https://img.com', 'import')")
            source.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (100, '2026-12-20', 100)")

            val outputFile = File(testDbDir, "exported_for_replace.db")
            val uri = Uri.fromFile(outputFile)
            assertThat(DatabaseExporter(sourceRoom, context).exportToUri(uri)).isTrue()

            java.io.FileInputStream(outputFile).use { input ->
                java.io.FileOutputStream(inputFile).use { output ->
                    input.copyTo(output)
                }
            }
        } finally {
            sourceRoom.close()
        }

        // Create target database with DIFFERENT pre-existing data
        val targetRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val target = targetRoom.openHelper.writableDatabase
            target.execSQL("INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES (999, 'https://old.com', 'Old Recipe', 'https://old.com', 'old')")
            target.execSQL("INSERT INTO meal_plan (id, date, recipeId) VALUES (999, '2026-12-01', 999)")

            val exporter = DatabaseExporter(targetRoom, context)
            val result = exporter.importFromUri(inputUri)

            assertThat(result).isTrue()
        } finally {
            targetRoom.close()
        }

        // Reopen the database and verify imported data replaced old data
        val verifyRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            verifyRoom.openHelper.writableDatabase.use { db ->
                db.query(SimpleSQLiteQuery("SELECT title FROM recipes WHERE id = 100")).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("Imported Recipe")
                }
                db.query(SimpleSQLiteQuery("SELECT title FROM recipes WHERE id = 999")).use { cursor ->
                    assertThat(cursor.moveToFirst()).isFalse() // Old recipe should be gone
                }
                db.query(SimpleSQLiteQuery("SELECT recipeId FROM meal_plan WHERE id = 100")).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getLong(0)).isEqualTo(100)
                }
                db.query(SimpleSQLiteQuery("SELECT recipeId FROM meal_plan WHERE id = 999")).use { cursor ->
                    assertThat(cursor.moveToFirst()).isFalse() // Old meal plan should be gone
                }
            }
        } finally {
            verifyRoom.close()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects database containing triggers`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
        val inputFile = File(testDbDir, "v2_with_trigger.db")
        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            val currentDb = currentRoom.openHelper.writableDatabase
            currentDb.execSQL("INSERT INTO recipes (id, url, title) VALUES (1, 'https://current.example', 'Current Recipe')")
            val identityHash = readIdentityHash(currentRoom)
            SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
                db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT)")
                db.execSQL("CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
                db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
                db.execSQL("CREATE TABLE grocery_items (skuId TEXT NOT NULL, technicalArticleNumber TEXT NOT NULL, nameShort TEXT NOT NULL, mainCategory TEXT NOT NULL, unitOfMeasure TEXT NOT NULL, standardUnitSize REAL NOT NULL, providerProductId TEXT, rawCategoryPath TEXT, PRIMARY KEY(skuId))")
                db.execSQL("CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber ON grocery_items (technicalArticleNumber)")
                db.execSQL("CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)")
                db.execSQL("CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, groceryIdFk TEXT NOT NULL, quantityPurchased REAL NOT NULL, effectivePricePerUom REAL NOT NULL, FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)")
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(identityHash))
                db.execSQL(
                    "CREATE TRIGGER restore_side_effect AFTER INSERT ON grocery_items " +
                        "BEGIN DELETE FROM recipes; END"
                )
                db.execSQL("PRAGMA user_version = ${AppetijtDatabase.DATABASE_VERSION}")
            }

            val result = DatabaseExporter(currentRoom, context).importFromUri(Uri.fromFile(inputFile))
            assertThat(result).isFalse()
            currentRoom.openHelper.writableDatabase.query(
                "SELECT title FROM recipes WHERE id = 1"
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Current Recipe")
            }
        } finally {
            currentRoom.close()
            AppetijtDatabase.clearInstance()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [24, 29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects legacy v1 database whose migration fails validation`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppetijtDatabase.clearInstance()
        context.deleteDatabase("appetijt_database")
        val inputFile = File(testDbDir, "legacy_v1_invalid.db")
        SQLiteDatabase.openDatabase(inputFile.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL(
                """
                CREATE TABLE recipes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    imageUrl TEXT,
                    sourceApp TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE meal_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    date TEXT NOT NULL,
                    recipeId INTEGER NOT NULL,
                    FOREIGN KEY(recipeId) REFERENCES recipes(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_meal_plan_date ON meal_plan (date)")
            db.execSQL("CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)")
            // A bogus pre-existing grocery table makes MIGRATION_1_2 fail Room schema validation.
            db.execSQL("CREATE TABLE grocery_items (skuId TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)",
                arrayOf(AppetijtDatabase.V1_IDENTITY_HASH)
            )
            db.execSQL("PRAGMA user_version = 1")
        }

        val currentRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            currentRoom.openHelper.writableDatabase.execSQL(
                "INSERT INTO recipes (id, url, title) VALUES (1, 'https://current.example', 'Current Recipe')"
            )
            val result = DatabaseExporter(currentRoom, context).importFromUri(Uri.fromFile(inputFile))
            assertThat(result).isFalse()
            currentRoom.openHelper.writableDatabase.query(
                "SELECT title FROM recipes WHERE id = 1"
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Current Recipe")
            }
        } finally {
            currentRoom.close()
            AppetijtDatabase.clearInstance()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose recipes ingredients default mismatches`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_wrong_ingredients_default.db",
            schema = V4Schema(
                recipesTableSql = "CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT, ingredients TEXT NOT NULL DEFAULT '[]')"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with unexpected recipes column`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_extra_recipes_column.db",
            schema = V4Schema(
                recipesTableSql = "CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT, ingredients TEXT NOT NULL DEFAULT '', extra TEXT)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with incompatible meal_plan column definition`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_bad_meal_plan_column.db",
            schema = V4Schema(
                mealPlanTableSql = "CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date INTEGER NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database missing meal_plan foreign key`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_missing_meal_plan_fk.db",
            schema = V4Schema(
                mealPlanTableSql = "CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database missing meal_plan unique index`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_missing_meal_plan_index.db",
            schema = V4Schema(
                mealPlanIndexSql = listOf(
                    "CREATE INDEX index_meal_plan_date ON meal_plan (date)"
                )
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with wrong meal_plan index uniqueness`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_wrong_meal_plan_index.db",
            schema = V4Schema(
                mealPlanIndexSql = listOf(
                    "CREATE INDEX index_meal_plan_date ON meal_plan (date)",
                    "CREATE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)"
                )
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with unexpected meal_plan unique index`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_extra_meal_plan_unique_index.db",
            schema = V4Schema(
                mealPlanIndexSql = listOf(
                    "CREATE INDEX index_meal_plan_date ON meal_plan (date)",
                    "CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)",
                    "CREATE UNIQUE INDEX index_meal_plan_unexpected ON meal_plan (recipeId)"
                )
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose grocery column has unexpected default`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_grocery_unexpected_default.db",
            schema = V4Schema(
                groceryItemsTableSql = "CREATE TABLE grocery_items (skuId TEXT NOT NULL, technicalArticleNumber TEXT NOT NULL, nameShort TEXT NOT NULL DEFAULT 'x', mainCategory TEXT NOT NULL, unitOfMeasure TEXT NOT NULL, standardUnitSize REAL NOT NULL, providerProductId TEXT, rawCategoryPath TEXT, PRIMARY KEY(skuId))"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose purchase_log column has unexpected default`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_purchase_unexpected_default.db",
            schema = V4Schema(
                purchaseLogTableSql = "CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, groceryIdFk TEXT NOT NULL, quantityPurchased REAL NOT NULL DEFAULT 0, effectivePricePerUom REAL NOT NULL, FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose recipes primary key is not a rowid alias`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_recipes_non_rowid_pk.db",
            schema = V4Schema(
                recipesTableSql = "CREATE TABLE recipes (id INTEGER PRIMARY KEY DESC NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT, ingredients TEXT NOT NULL DEFAULT '')"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose meal_plan primary key is not a rowid alias`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_meal_plan_non_rowid_pk.db",
            schema = V4Schema(
                mealPlanTableSql = "CREATE TABLE meal_plan (id INTEGER PRIMARY KEY DESC NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database with extra recipes index`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_extra_recipes_index.db",
            schema = V4Schema(
                recipesIndexSql = listOf(
                    "CREATE INDEX extra_recipes_title ON recipes (title)"
                )
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose meal_plan foreign key has wrong on update action`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_meal_plan_fk_on_update.db",
            schema = V4Schema(
                mealPlanTableSql = "CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE CASCADE ON DELETE CASCADE)"
            )
        )
    }

    @Test
    @Config(sdk = [29, 33])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun `importFromUri rejects current v4 database whose purchase_log foreign key has wrong on update action`() = runTest {
        assertV4RestoreRejectedAndLiveDatabaseKept(
            fixtureName = "v4_purchase_fk_on_update.db",
            schema = V4Schema(
                purchaseLogTableSql = "CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, groceryIdFk TEXT NOT NULL, quantityPurchased REAL NOT NULL, effectivePricePerUom REAL NOT NULL, FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId) ON UPDATE CASCADE ON DELETE CASCADE)"
            )
        )
    }

    private suspend fun assertV4RestoreRejectedAndLiveDatabaseKept(
        fixtureName: String,
        schema: V4Schema = V4Schema()
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val inputFile = File(testDbDir, fixtureName)
        val inputUri = Uri.fromFile(inputFile)
        val liveRoom = Room.databaseBuilder(context, AppetijtDatabase::class.java, "appetijt_database")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        try {
            liveRoom.openHelper.writableDatabase.execSQL(
                "INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES (999, 'https://old.example', 'Live Recipe', NULL, 'test')"
            )
            writeV4RestoreFixture(
                file = inputFile,
                identityHash = readIdentityHash(liveRoom),
                ingredients = "[]",
                schema = schema
            )

            val result = DatabaseExporter(liveRoom, context).importFromUri(inputUri)

            assertThat(result).isFalse()
            liveRoom.openHelper.writableDatabase.query(
                "SELECT title FROM recipes WHERE id = ?",
                arrayOf(999)
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Live Recipe")
            }
        } finally {
            liveRoom.close()
            context.deleteDatabase("appetijt_database")
            inputFile.delete()
        }
    }

    private data class V4Schema(
        val recipesTableSql: String = "CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT, ingredients TEXT NOT NULL DEFAULT '')",
        val recipesIndexSql: List<String> = emptyList(),
        val mealPlanTableSql: String = "CREATE TABLE meal_plan (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        val mealPlanIndexSql: List<String> = listOf(
            "CREATE INDEX index_meal_plan_date ON meal_plan (date)",
            "CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId)"
        ),
        val groceryItemsTableSql: String = "CREATE TABLE grocery_items (skuId TEXT NOT NULL, technicalArticleNumber TEXT NOT NULL, nameShort TEXT NOT NULL, mainCategory TEXT NOT NULL, unitOfMeasure TEXT NOT NULL, standardUnitSize REAL NOT NULL, providerProductId TEXT, rawCategoryPath TEXT, PRIMARY KEY(skuId))",
        val groceryItemsIndexSql: List<String> = listOf(
            "CREATE UNIQUE INDEX index_grocery_items_technicalArticleNumber ON grocery_items (technicalArticleNumber)",
            "CREATE INDEX index_grocery_items_mainCategory ON grocery_items (mainCategory)"
        ),
        val purchaseLogTableSql: String = "CREATE TABLE purchase_log (transactionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, groceryIdFk TEXT NOT NULL, quantityPurchased REAL NOT NULL, effectivePricePerUom REAL NOT NULL, FOREIGN KEY(groceryIdFk) REFERENCES grocery_items(skuId) ON UPDATE NO ACTION ON DELETE CASCADE)",
        val purchaseLogIndexSql: List<String> = listOf(
            "CREATE INDEX index_purchase_log_groceryIdFk ON purchase_log (groceryIdFk)"
        )
    )

    private fun writeV4RestoreFixture(
        file: File,
        identityHash: String,
        ingredients: String,
        schema: V4Schema = V4Schema()
    ) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.execSQL(schema.recipesTableSql)
            schema.recipesIndexSql.forEach(db::execSQL)
            db.execSQL(schema.mealPlanTableSql)
            schema.mealPlanIndexSql.forEach(db::execSQL)
            db.execSQL(schema.groceryItemsTableSql)
            schema.groceryItemsIndexSql.forEach(db::execSQL)
            db.execSQL(schema.purchaseLogTableSql)
            schema.purchaseLogIndexSql.forEach(db::execSQL)
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(identityHash))
            db.execSQL(
                "INSERT INTO recipes (id, url, title, ingredients) VALUES (1, 'https://example.com', 'Bad Recipe', ?)",
                arrayOf(ingredients)
            )
            db.execSQL("PRAGMA user_version = ${AppetijtDatabase.DATABASE_VERSION}")
        }
    }

    private fun readIdentityHash(room: RoomDatabase): String {
        val db = room.openHelper.writableDatabase
        return db.query(
            "SELECT identity_hash FROM room_master_table WHERE id = ?",
            arrayOf("42")
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }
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