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

package com.svantheemsche.appetijt

import android.content.Context
import android.webkit.CookieManager
import timber.log.Timber
import java.util.UUID

/**
 * Persists a cleanup marker while the login WebView may hold cookies, so a process
 * death between saving the encrypted session and clearing the WebView jar is
 * recovered on the next app launch.
 */
internal object GroceryWebViewCleanup {
    private const val PREFS_NAME = "catalog_webview_cleanup"
    private const val KEY_PENDING_TOKEN = "pending_cookie_cleanup_token"

    private data class ActiveCleanup(
        val token: String,
        val callbacks: MutableList<(Boolean) -> Unit> = mutableListOf()
    )

    private val lock = Any()
    private var activeCleanup: ActiveCleanup? = null
    private var liveLoginToken: String? = null

    /**
     * Clears any abandoned cleanup from a previous process before marking a new login
     * cleanup pending. The new marker is only created after the recovery removal
     * and flush have completed, so an in-flight recovery cannot clear the marker or
     * cookies owned by the new login. A same-process recreation reuses the live login
     * marker without clearing the authentication cookies it still needs.
     */
    fun beginLogin(context: Context, onReady: (String?) -> Unit) {
        val pendingToken = readPendingToken(context)
        val reusedToken = synchronized(lock) {
            liveLoginToken?.takeIf { it == pendingToken }
        }
        if (reusedToken != null) {
            onReady(reusedToken)
            return
        }
        if (pendingToken == null) {
            val token = markPending(context)
            if (token != null) {
                synchronized(lock) { liveLoginToken = token }
            }
            onReady(token)
            return
        }
        runCleanup(context, pendingToken) { cleaned ->
            if (!cleaned) {
                onReady(null)
            } else {
                val token = markPending(context)
                if (token != null) {
                    synchronized(lock) { liveLoginToken = token }
                }
                onReady(token)
            }
        }
    }

    fun clearIfPending(context: Context) {
        val token = readPendingToken(context) ?: return
        val isLiveLogin = synchronized(lock) { liveLoginToken == token }
        if (isLiveLogin) return
        runCleanup(context, token) { }
    }

    fun cleanupAfterLogin(context: Context, token: String, onDone: () -> Unit) {
        synchronized(lock) {
            if (liveLoginToken == token) liveLoginToken = null
        }
        runCleanup(context, token) { onDone() }
    }

    fun abandonLogin(token: String?) {
        if (token == null) return
        synchronized(lock) {
            if (liveLoginToken == token) liveLoginToken = null
        }
    }

    private fun markPending(context: Context): String? {
        val token = UUID.randomUUID().toString()
        return try {
            val committed = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING_TOKEN, token)
                .commit()
            if (committed) token else null
        } catch (e: Exception) {
            Timber.w(e, "Failed to mark WebView cookie cleanup pending")
            null
        }
    }

    fun clearPending(context: Context, token: String): Boolean =
        try {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val committed = synchronized(lock) {
                if (prefs.getString(KEY_PENDING_TOKEN, null) != token) {
                    false
                } else {
                    prefs.edit().remove(KEY_PENDING_TOKEN).commit()
                }
            }
            committed
        } catch (e: Exception) {
            Timber.w(e, "Failed to clear WebView cookie cleanup marker")
            false
        }

    private fun readPendingToken(context: Context): String? =
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_PENDING_TOKEN, null)
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Timber.w(e, "Failed to read WebView cookie cleanup marker")
            null
        }

    private fun runCleanup(context: Context, token: String, onDone: (Boolean) -> Unit) {
        var mismatched = false
        val shouldStart = synchronized(lock) {
            val active = activeCleanup
            when {
                active == null -> {
                    activeCleanup = ActiveCleanup(token, mutableListOf(onDone))
                    true
                }
                active.token == token -> {
                    active.callbacks += onDone
                    false
                }
                else -> {
                    mismatched = true
                    false
                }
            }
        }
        if (mismatched) {
            onDone(false)
            return
        }
        if (!shouldStart) return

        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies {
                val flushed = try {
                    cookieManager.flush()
                    true
                } catch (e: RuntimeException) {
                    Timber.w(e, "Failed to flush WebView cookies during cleanup")
                    false
                }
                val success = flushed && clearPending(context, token)
                finishCleanup(token, success)
            }
        } catch (e: RuntimeException) {
            // Keep the marker so cleanup is retried once a WebView provider is available.
            Timber.w(e, "WebView cookie manager unavailable during cleanup")
            finishCleanup(token, false)
        }
    }

    private fun finishCleanup(token: String, success: Boolean) {
        val callbacks = synchronized(lock) {
            val active = activeCleanup
            if (active?.token != token) {
                emptyList()
            } else {
                activeCleanup = null
                active.callbacks.toList()
            }
        }
        callbacks.forEach { it(success) }
    }
}
