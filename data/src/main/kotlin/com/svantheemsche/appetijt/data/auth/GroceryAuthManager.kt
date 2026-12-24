/*
 * Appetijt: A local-first meal planning Android application.
 * Copyright (C) 2026 Stefan Van Theemsche
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.svantheemsche.appetijt.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

interface GroceryAuthManager {
    /** Returns false when encrypted storage is unavailable and cookies were not persisted. */
    suspend fun saveCookies(cookies: String): Boolean
    suspend fun getCookies(): String?
    suspend fun clearCookies()
    suspend fun hasSession(): Boolean

    companion object {
        internal const val PREFS_NAME = "catalog_auth"
        internal const val KEY_COOKIES = "catalog_session_cookies"
        private const val SESSION_COOKIE_NAME = "clpbff_session"

        fun sanitizeCookies(cookies: String): String =
            cookies.replace("\r", "")
                .replace("\n", "")
                .trim()
                .trimEnd(';')
                .trim()

        fun hasSessionCookie(cookies: String?): Boolean {
            if (cookies.isNullOrBlank()) return false
            return cookies.split(';').any { part ->
                val trimmed = part.trim()
                trimmed.startsWith("$SESSION_COOKIE_NAME=") &&
                    trimmed.substringAfter('=', missingDelimiterValue = "").isNotBlank()
            }
        }
    }
}

class GroceryAuthManagerImpl(
    context: Context,
    private val preferencesFactory: (Context) -> SharedPreferences? = { createEncryptedPreferences(it) }
) : GroceryAuthManager {

    private val appContext = context.applicationContext
    private val prefsLock = Any()
    private var cachedPrefs: SharedPreferences? = null

    private fun preferences(): SharedPreferences? {
        cachedPrefs?.let { return it }
        return synchronized(prefsLock) {
            cachedPrefs ?: try {
                preferencesFactory(appContext)?.also { cachedPrefs = it }
            } catch (e: Exception) {
                Timber.e(e, "Grocery auth preferences factory failed")
                null
            }
        }
    }

    override suspend fun saveCookies(cookies: String): Boolean {
        val sanitized = GroceryAuthManager.sanitizeCookies(cookies)
        val clearing = sanitized.isBlank()
        return try {
            withContext(Dispatchers.IO) {
                val store = preferences() ?: return@withContext false
                val editor = store.edit()
                if (clearing) {
                    editor.remove(GroceryAuthManager.KEY_COOKIES)
                } else {
                    editor.putString(GroceryAuthManager.KEY_COOKIES, sanitized)
                }
                editor.commit()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to save grocery session cookies")
            false
        }
    }

    override suspend fun getCookies(): String? =
        try {
            withContext(Dispatchers.IO) {
                preferences()?.getString(GroceryAuthManager.KEY_COOKIES, null)?.takeIf { it.isNotBlank() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to read grocery session cookies")
            null
        }

    override suspend fun clearCookies() {
        try {
            withContext(Dispatchers.IO) {
                preferences()?.edit()?.remove(GroceryAuthManager.KEY_COOKIES)?.commit()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to clear grocery session cookies")
        }
    }

    override suspend fun hasSession(): Boolean =
        GroceryAuthManager.hasSessionCookie(getCookies())

    companion object {
        internal fun createEncryptedPreferences(context: Context): SharedPreferences? {
            return try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    GroceryAuthManager.PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (e: Exception) {
                // Never fall back to plaintext storage for session cookies.
                Timber.e(e, "EncryptedSharedPreferences for catalog auth failed")
                null
            }
        }
    }
}
