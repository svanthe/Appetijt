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
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

interface GroceryAuthManager {
    /** Returns false when encrypted storage is unavailable and cookies were not persisted. */
    suspend fun saveCookies(cookies: String, scopeUrl: String? = null): Boolean
    suspend fun getCookies(): String?

    /** Returns only cookies whose stored domain, path, expiry, and secure flags match [url]. */
    suspend fun getCookiesForUrl(url: String): String?

    /**
     * Applies Set-Cookie headers for a request URL, preserving each cookie's
     * domain, path, expiry, and secure metadata. Returns false when the updated
     * cookie state could not be persisted durably.
     */
    suspend fun updateCookiesFromResponse(url: String, setCookieHeaders: List<String>): Boolean

    /** Returns false when the stored session could not be cleared durably. */
    suspend fun clearCookies(): Boolean
    suspend fun hasSession(): Boolean

    companion object {
        internal const val PREFS_NAME = "catalog_auth"
        internal const val KEY_COOKIES = "catalog_session_cookies"
        const val CATALOG_API_URL =
            "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"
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

    private data class StoredCookie(
        val name: String,
        val value: String,
        val domain: String? = null,
        val path: String? = null,
        val expiresAt: Long? = null,
        val secure: Boolean = false,
        val hostOnly: Boolean = false,
        val inferredScope: Boolean = false
    )

    private data class CookieIdentity(
        val name: String,
        val domain: String?,
        val path: String?
    )

    private val appContext = context.applicationContext
    private val gson = Gson()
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

    override suspend fun saveCookies(cookies: String, scopeUrl: String?): Boolean {
        val sanitized = GroceryAuthManager.sanitizeCookies(cookies)
        return try {
            withContext(Dispatchers.IO) {
                val store = preferences() ?: return@withContext false
                if (sanitized.isBlank()) {
                    return@withContext persist(store, null)
                }
                val entries = parseRawCookieHeader(sanitized, scopeUrl)
                if (entries.isEmpty()) {
                    return@withContext persist(store, null)
                }
                persist(store, gson.toJson(entries.toTypedArray()))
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
                val entries = readEntries(preferences())
                entries.takeIf { it.isNotEmpty() }?.joinToString("; ") { "${it.name}=${it.value}" }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to read grocery session cookies")
            null
        }

    override suspend fun getCookiesForUrl(url: String): String? {
        val target = url.toHttpUrlOrNull() ?: return null
        return try {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val entries = readEntries(preferences(), now)
                    .filter { cookie -> matchesUrl(cookie, target, now) }
                    // RFC 6265 section 5.4: more specific (longer) cookie paths sort first.
                    .sortedByDescending { cookie -> cookie.path?.length ?: 0 }
                entries.takeIf { it.isNotEmpty() }
                    ?.joinToString("; ") { "${it.name}=${it.value}" }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to read grocery session cookies for URL")
            null
        }
    }

    override suspend fun updateCookiesFromResponse(
        url: String,
        setCookieHeaders: List<String>
    ): Boolean {
        if (setCookieHeaders.isEmpty()) return true
        val target = url.toHttpUrlOrNull() ?: return false
        return try {
            withContext(Dispatchers.IO) {
                val store = preferences() ?: return@withContext false
                val now = System.currentTimeMillis()
                val cookiesByIdentity = linkedMapOf<CookieIdentity, StoredCookie>()
                readEntries(store, now).forEach { cookiesByIdentity[identityOf(it)] = it }
                var changed = false
                for (header in setCookieHeaders) {
                    val cookie = Cookie.parse(target, header) ?: continue
                    if (cookie.expiresAt <= now) {
                        val deleted = StoredCookie(
                            name = cookie.name,
                            value = cookie.value,
                            domain = cookie.domain,
                            path = cookie.path,
                            secure = cookie.secure,
                            hostOnly = cookie.hostOnly
                        )
                        val identity = identityOf(deleted)
                        changed = cookiesByIdentity.remove(identity) != null || changed
                        if (scopeMatches(deleted, target)) {
                            // Captured headers carry inferred API scope; a server deletion
                            // that applies to this request supersedes those inferred entries,
                            // while cookies with known different identities are preserved.
                            val iterator = cookiesByIdentity.entries.iterator()
                            while (iterator.hasNext()) {
                                val existing = iterator.next().value
                                if (existing.name == deleted.name &&
                                    existing.inferredScope &&
                                    scopeMatches(existing, target)
                                ) {
                                    iterator.remove()
                                    changed = true
                                }
                            }
                        }
                    } else {
                        val updated = StoredCookie(
                            name = cookie.name,
                            value = cookie.value,
                            domain = cookie.domain,
                            path = cookie.path,
                            expiresAt = cookie.expiresAt.takeIf { it != Long.MAX_VALUE },
                            secure = cookie.secure,
                            hostOnly = cookie.hostOnly
                        )
                        val identity = identityOf(updated)
                        if (matchesUrl(updated, target, now)) {
                            // An applicable rotation supersedes inferred same-name cookies
                            // that also apply to this request, while response cookies with
                            // distinct identities are replaced only by identity.
                            cookiesByIdentity.entries.removeAll { (key, existing) ->
                                key != identity &&
                                    key.name == updated.name &&
                                    existing.inferredScope &&
                                    matchesUrl(existing, target, now)
                            }
                        } else {
                            cookiesByIdentity.remove(identity)
                        }
                        cookiesByIdentity[identity] = updated
                        changed = true
                    }
                }
                if (!changed) return@withContext true
                val remaining = cookiesByIdentity.values.filter { it.expiresAt == null || it.expiresAt > now }
                val serialized = if (remaining.isEmpty()) null else gson.toJson(remaining.toTypedArray())
                persist(store, serialized)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to apply rotated grocery session cookies")
            false
        }
    }

    override suspend fun clearCookies(): Boolean {
        return try {
            withContext(Dispatchers.IO) {
                val store = preferences() ?: return@withContext false
                persist(store, null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to clear grocery session cookies")
            false
        }
    }

    override suspend fun hasSession(): Boolean =
        GroceryAuthManager.hasSessionCookie(getCookiesForUrl(GroceryAuthManager.CATALOG_API_URL))

    private fun readEntries(store: SharedPreferences?, now: Long = System.currentTimeMillis()): List<StoredCookie> {
        val raw = store?.getString(GroceryAuthManager.KEY_COOKIES, null) ?: return emptyList()
        return parseStored(raw, now)
    }

    private fun parseStored(raw: String, now: Long): List<StoredCookie> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parsed = if (trimmed.startsWith("[")) {
            try {
                gson.fromJson(trimmed, Array<StoredCookie>::class.java)?.toList()
            } catch (e: Exception) {
                Timber.w(e, "Failed to parse stored cookie metadata; treating as legacy cookie header")
                null
            }
        } else {
            null
        }
        val entries = parsed ?: parseRawCookieHeader(trimmed, scopeUrl = null)
        return entries.filter { entry ->
            entry.name.isNotBlank() && (entry.expiresAt == null || entry.expiresAt > now)
        }
    }

    private fun parseRawCookieHeader(raw: String, scopeUrl: String?): List<StoredCookie> {
        val scope = scopeUrl?.toHttpUrlOrNull()
        return raw.split(';').mapNotNull { part ->
            val trimmed = part.trim()
            val equalsIndex = trimmed.indexOf('=')
            if (equalsIndex <= 0) {
                null
            } else {
                val name = trimmed.substring(0, equalsIndex).trim()
                val value = trimmed.substring(equalsIndex + 1)
                if (name.isBlank()) {
                    null
                } else {
                    StoredCookie(
                        name = name,
                        value = value,
                        domain = scope?.host,
                        path = scope?.encodedPath,
                        secure = scope?.isHttps == true,
                        hostOnly = true,
                        inferredScope = true
                    )
                }
            }
        }.distinctBy { it.name }
    }

    private fun identityOf(cookie: StoredCookie): CookieIdentity =
        CookieIdentity(
            name = cookie.name,
            domain = cookie.domain?.lowercase()?.removePrefix("."),
            path = cookie.path?.let { if (it.isEmpty()) "/" else it }
        )

    private fun matchesUrl(cookie: StoredCookie, target: HttpUrl, now: Long): Boolean =
        (cookie.expiresAt == null || cookie.expiresAt > now) && scopeMatches(cookie, target)

    private fun scopeMatches(cookie: StoredCookie, target: HttpUrl): Boolean {
        if (cookie.secure && !target.isHttps) return false
        val domain = cookie.domain
        if (domain != null) {
            val host = target.host.lowercase()
            val normalizedDomain = domain.lowercase().removePrefix(".")
            if (cookie.hostOnly) {
                if (host != normalizedDomain) return false
            } else if (host != normalizedDomain && !host.endsWith(".$normalizedDomain")) {
                return false
            }
        }
        val path = cookie.path
        if (path != null) {
            val targetPath = target.encodedPath
            val cookiePath = if (path.isEmpty()) "/" else path
            if (targetPath != cookiePath) {
                if (!targetPath.startsWith(cookiePath)) return false
                if (!cookiePath.endsWith("/") && targetPath[cookiePath.length] != '/') {
                    return false
                }
            }
        }
        return true
    }

    private fun persist(store: SharedPreferences, serialized: String?): Boolean {
        val previous = try {
            store.getString(GroceryAuthManager.KEY_COOKIES, null)
        } catch (e: Exception) {
            Timber.w(e, "Failed to read previous grocery session state")
            null
        }
        val success = try {
            val editor = store.edit()
            if (serialized == null) {
                editor.remove(GroceryAuthManager.KEY_COOKIES)
            } else {
                editor.putString(GroceryAuthManager.KEY_COOKIES, serialized)
            }
            editor.commit()
        } catch (e: Exception) {
            Timber.e(e, "Failed to commit grocery session cookies")
            false
        }
        if (!success) {
            // SharedPreferences updates its in-memory map before commit reports disk
            // failure. Restore it so a failed write is never reported as connected.
            try {
                val rollback = store.edit()
                if (previous == null) {
                    rollback.remove(GroceryAuthManager.KEY_COOKIES)
                } else {
                    rollback.putString(GroceryAuthManager.KEY_COOKIES, previous)
                }
                rollback.apply()
            } catch (e: Exception) {
                Timber.e(e, "Failed to roll back in-memory grocery session state")
            }
        }
        return success
    }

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
