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

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.data.auth.GroceryAuthManagerImpl
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Hosts the grocery login page in a WebView. Once the login flow sets the
 * `clpbff_session` cookie, the cookie jar is persisted and the activity returns
 * RESULT_OK to the caller.
 */
class GroceryLoginActivity : ComponentActivity() {

    private lateinit var authManager: GroceryAuthManager
    private lateinit var webView: WebView
    private var completed = false
    private var pendingResultCode = RESULT_CANCELED
    private var saving = false
    private var visitedIdentityProvider = false
    private var webViewDestroyed = false
    private var loginReady = false
    private var cleanupToken: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val cookiePoll = object : Runnable {
        override fun run() {
            if (completed || !loginReady) return
            if (maybeCompleteLogin(webView.url)) return
            handler.postDelayed(this, COOKIE_POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreLoginState(savedInstanceState)
        authManager = GroceryAuthManagerImpl(applicationContext)
        GroceryWebViewCleanup.beginLogin(applicationContext) { token ->
            if (isFinishing || isDestroyed) return@beginLogin
            if (token == null) {
                Timber.e("Failed to prepare WebView cookie cleanup marker")
                Toast.makeText(applicationContext, R.string.grocery_login_error, Toast.LENGTH_LONG).show()
                finishWithoutWebView()
                return@beginLogin
            }
            cleanupToken = token
            startLogin(savedInstanceState)
        }
    }

    private fun restoreLoginState(savedInstanceState: Bundle?) {
        completed = savedInstanceState?.getBoolean(KEY_COMPLETED, false) == true
        pendingResultCode = savedInstanceState?.getInt(KEY_RESULT_CODE, RESULT_CANCELED)
            ?: RESULT_CANCELED
        visitedIdentityProvider = savedInstanceState?.getBoolean(KEY_VISITED_IDENTITY, false) == true
    }

    private fun startLogin(savedInstanceState: Bundle?) {
        if (completed) {
            // The previous instance already saved or failed to save the session.
            // Finish cookie cleanup and return the same pending result.
            finishWithClearedCookies(pendingResultCode)
            return
        }
        try {
            setContentView(R.layout.activity_grocery_login)
            webView = findViewById(R.id.grocery_webview)
            configureWebView()
        } catch (e: RuntimeException) {
            Timber.e(e, "Grocery login WebView unavailable")
            Toast.makeText(applicationContext, R.string.grocery_login_error, Toast.LENGTH_LONG).show()
            finishWithoutWebView()
            return
        }

        val restored = savedInstanceState != null && webView.restoreState(savedInstanceState) != null
        if (!restored) {
            clearAndLoadLoginPage()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    cancelLogin()
                }
            }
        })
        loginReady = true
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            handler.removeCallbacks(cookiePoll)
            handler.post(cookiePoll)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                trackNavigation(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                maybeCompleteLogin(url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    Timber.w("grocery login page error: ${error?.description}")
                    Toast.makeText(
                        applicationContext,
                        R.string.grocery_login_error,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun maybeCompleteLogin(url: String?): Boolean {
        if (completed || saving) return true
        val currentUrl = url ?: webView.url
        trackNavigation(currentUrl)
        // Only accept a session after the identity provider flow has been visited and
        // the WebView is back on a trusted catalog origin. This prevents an anonymous
        // pre-login cookie or an unrelated page from being treated as a signed-in session.
        if (!visitedIdentityProvider || !isCatalogHost(hostOf(currentUrl))) return false
        val cookies = findSessionCookies(currentUrl) ?: return false
        saving = true
        handler.removeCallbacks(cookiePoll)
        lifecycleScope.launch {
            val saved = authManager.saveCookies(cookies, GroceryAuthManager.CATALOG_API_URL)
            saving = false
            completed = true
            pendingResultCode = if (saved) {
                Timber.d("Catalog session cookie captured")
                RESULT_OK
            } else {
                Timber.e("Secure grocery session storage unavailable")
                Toast.makeText(
                    applicationContext,
                    R.string.grocery_login_storage_unavailable,
                    Toast.LENGTH_LONG
                ).show()
                RESULT_CANCELED
            }
            // Clear the WebView jar so the captured cookies are not retained in a
            // second, unencrypted store. Finish only after clearing has completed.
            finishWithClearedCookies(pendingResultCode)
        }
        return true
    }

    private fun cancelLogin() {
        completed = true
        pendingResultCode = RESULT_CANCELED
        finishWithClearedCookies(pendingResultCode)
    }

    private fun finishWithoutWebView() {
        completed = true
        pendingResultCode = RESULT_CANCELED
        GroceryWebViewCleanup.abandonLogin(cleanupToken)
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun finishWithClearedCookies(resultCode: Int) {
        handler.removeCallbacks(cookiePoll)
        // Stop WebView networking and destroy it before deleting cookies so a pending
        // response cannot recreate a session cookie after cleanup completes.
        stopWebView()
        val token = cleanupToken
        if (token == null) {
            finishWithResult(resultCode)
            return
        }
        GroceryWebViewCleanup.cleanupAfterLogin(applicationContext, token) {
            finishWithResult(resultCode)
        }
    }

    private fun finishWithResult(resultCode: Int) {
        if (!isFinishing && !isDestroyed) {
            setResult(resultCode)
            finish()
        }
    }

    private fun stopWebView() {
        if (::webView.isInitialized && !webViewDestroyed) {
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
            webViewDestroyed = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (!completed && loginReady) {
            handler.removeCallbacks(cookiePoll)
            handler.post(cookiePoll)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(cookiePoll)
        super.onPause()
    }

    private fun clearAndLoadLoginPage() {
        try {
            val cookieManager = CookieManager.getInstance()
            // Always start from a clean cookie jar so an expired session cannot be
            // mistaken for a successful login on the first page load.
            cookieManager.removeAllCookies {
                try {
                    cookieManager.flush()
                } catch (e: RuntimeException) {
                    Timber.w(e, "Failed to flush WebView cookies before login")
                }
                if (!isFinishing && !isDestroyed) {
                    webView.loadUrl(LOGIN_URL)
                }
            }
        } catch (e: RuntimeException) {
            Timber.e(e, "CookieManager unavailable before login")
            Toast.makeText(applicationContext, R.string.grocery_login_error, Toast.LENGTH_LONG).show()
            cancelLogin()
        }
    }

    private fun trackNavigation(url: String?) {
        if (isIdentityHost(hostOf(url))) {
            visitedIdentityProvider = true
        }
    }

    private fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val parsed = Uri.parse(url)
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        return parsed.host?.lowercase()
    }

    private fun isCatalogHost(host: String?): Boolean =
        host == CATALOG_HOST || host?.endsWith(".$CATALOG_HOST") == true

    private fun isIdentityHost(host: String?): Boolean =
        host == IDENTITY_HOST || host?.endsWith(".$IDENTITY_HOST") == true

    private fun findSessionCookies(currentUrl: String?): String? {
        // Prefer exactly what the browser would send to the API URL so captured cookies
        // already respect the browser's domain, path, and expiry scope.
        val cookieManager = try {
            CookieManager.getInstance()
        } catch (e: RuntimeException) {
            Timber.w(e, "CookieManager unavailable while reading session")
            return null
        }
        val apiCookies = try {
            cookieManager.getCookie(GroceryAuthManager.CATALOG_API_URL)
        } catch (e: RuntimeException) {
            Timber.w(e, "Failed to read API session cookies")
            null
        }
        if (GroceryAuthManager.hasSessionCookie(apiCookies)) {
            return apiCookies
        }
        // Some login flows complete with the session only visible on a path-scoped
        // catalog URL. Capture just that session cookie; unrelated website cookies
        // remain in the WebView jar, which is cleared after saving. Identity-host-only
        // cookies are intentionally not copied: the browser would not send them to
        // the catalog or API, so a successful return to the catalog does not rely on
        // them and copying them would store a session the API never sees.
        val catalogCandidates = buildList {
            if (currentUrl != null && isCatalogHost(hostOf(currentUrl))) add(currentUrl)
            add(LOGIN_URL)
            add("https://www.$CATALOG_HOST/nl/")
        }.distinct()
        for (candidate in catalogCandidates) {
            val catalogCookies = try {
                cookieManager.getCookie(candidate)
            } catch (e: RuntimeException) {
                Timber.w(e, "Failed to read catalog session cookies")
                null
            } ?: continue
            val sessionCookie = catalogCookies.split(';')
                .map { it.trim() }
                .firstOrNull { GroceryAuthManager.hasSessionCookie(it) }
                ?: continue
            // Keep any API-applicable companion cookies already visible to the API URL.
            return if (apiCookies.isNullOrBlank()) {
                sessionCookie
            } else {
                "$sessionCookie; $apiCookies"
            }
        }
        return null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_COMPLETED, completed)
        outState.putInt(KEY_RESULT_CODE, pendingResultCode)
        outState.putBoolean(KEY_VISITED_IDENTITY, visitedIdentityProvider)
        if (::webView.isInitialized && !webViewDestroyed) {
            webView.saveState(outState)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(cookiePoll)
        stopWebView()
        val token = cleanupToken
        if (isFinishing && !completed && token != null) {
            GroceryWebViewCleanup.cleanupAfterLogin(applicationContext, token) { }
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_COMPLETED = "grocery_login_completed"
        private const val KEY_RESULT_CODE = "grocery_login_result_code"
        private const val KEY_VISITED_IDENTITY = "grocery_login_visited_identity"
        private const val COOKIE_POLL_INTERVAL_MS = 500L
        private const val CATALOG_HOST = "colruyt.be"
        private const val IDENTITY_HOST = "myxtra.be"
        const val LOGIN_URL = "https://www.colruyt.be"
    }
}
