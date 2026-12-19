package com.svantheemsche.appetijt.test

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileNotFoundException

/**
 * Debug-only ContentProvider that serves test database files for Maestro E2E tests.
 * Allows bypassing the system SAF picker by providing pre-staged test files via content:// URIs.
 *
 * Files are served from the app's internal cache directory: /data/data/com.svantheemsche.appetijt/cache/test_files/
 *
 * Usage in Maestro:
 *   - Export: launch CREATE_DOCUMENT with URI: content://com.svantheemsche.appetijt.test.files/export_test.db
 *   - Import: launch GET_CONTENT with URI: content://com.svantheemsche.appetijt.test.files/import_test.db
 *
 * Test files must be pre-staged via ADB (works on non-rooted devices).
 * The double quotes preserve the inner single quotes through the host shell,
 * so the device shell passes the whole command to run-as's sh -c:
 *   adb push test.db /data/local/tmp/test.db
 *   adb shell run-as com.svantheemsche.appetijt mkdir -p cache/test_files
 *   adb shell run-as com.svantheemsche.appetijt sh -c "'cat /data/local/tmp/test.db > cache/test_files/test.db'"
 */
class TestFileProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.svantheemsche.appetijt.test.files"
        const val SCHEME = "content"
        private const val TAG = "TestFileProvider"
        private const val TEST_FILES_DIR = "test_files"
    }

    override fun onCreate(): Boolean {
        // Ensure test files directory exists
        val context = context ?: return false
        val dir = File(context.cacheDir, TEST_FILES_DIR)
        dir.mkdirs()
        Log.d(TAG, "TestFileProvider created, test files dir: ${dir.absolutePath}")
        return true
    }

    override fun getType(uri: Uri): String? {
        return "application/x-sqlite3"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("No context")
        val fileName = uri.lastPathSegment
            ?: throw FileNotFoundException("No file name in URI: $uri")

        // Validate path traversal - ensure fileName doesn't contain directory traversal sequences
        if (fileName.isBlank() || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            Log.e(TAG, "Path traversal attempt detected: $fileName")
            throw FileNotFoundException("Invalid file name: $fileName")
        }

        val testFilesDir = File(context.cacheDir, TEST_FILES_DIR)
        testFilesDir.mkdirs()
        val file = File(testFilesDir, fileName)

        // Ensure the resolved file is within the test files directory (canonical path check)
        try {
            val canonicalTestDir = testFilesDir.canonicalPath
            val canonicalFile = file.canonicalPath
            if (!canonicalFile.startsWith("$canonicalTestDir${File.separator}")) {
                Log.e(TAG, "Path traversal detected after canonicalization: $canonicalFile not in $canonicalTestDir")
                throw FileNotFoundException("Invalid file path")
            }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving canonical paths", e)
            throw FileNotFoundException("Error validating file path")
        }

        Log.d(TAG, "Opening file: ${file.absolutePath}, exists: ${file.exists()}, mode: $mode")

        val isWrite = mode.contains("w")
        if (!file.exists()) {
            if (isWrite) {
                // For export (write), create the file if it doesn't exist
                file.parentFile?.mkdirs()
                file.createNewFile()
                Log.d(TAG, "Created new file for export: ${file.absolutePath}")
            } else {
                // For import (read), file must exist
                val dir = File(context.cacheDir, TEST_FILES_DIR)
                val files = dir.listFiles()?.joinToString(", ") { it.name } ?: "none"
                Log.e(TAG, "File not found: $fileName. Available: $files")
                throw FileNotFoundException("Test file not found: $fileName. Available: $files")
            }
        }

        // Use ParcelFileDescriptor.parseMode to preserve caller's requested mode
        // (read/write, append, truncate) including the exporter's "wt" mode.
        val accessMode = ParcelFileDescriptor.parseMode(mode)

        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        return null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        return null
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        return 0
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        return 0
    }
}