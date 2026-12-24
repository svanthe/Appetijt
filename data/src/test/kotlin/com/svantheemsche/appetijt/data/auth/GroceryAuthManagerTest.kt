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
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GroceryAuthManagerTest {

    @Test
    fun `sanitizeCookies strips newlines and trailing semicolons`() {
        assertEquals(
            "clpbff_session=abc; other=1",
            GroceryAuthManager.sanitizeCookies(" clpbff_session=abc;\r\n other=1;; ")
        )
    }

    @Test
    fun `hasSessionCookie requires non-blank clpbff_session`() {
        assertTrue(GroceryAuthManager.hasSessionCookie("foo=bar; clpbff_session=abc"))
        assertTrue(GroceryAuthManager.hasSessionCookie("clpbff_session=abc; foo=bar"))
        assertFalse(GroceryAuthManager.hasSessionCookie("foo=bar"))
        assertFalse(GroceryAuthManager.hasSessionCookie("clpbff_session="))
        assertFalse(GroceryAuthManager.hasSessionCookie("clpbff_session_extra=abc"))
        assertFalse(GroceryAuthManager.hasSessionCookie(""))
        assertFalse(GroceryAuthManager.hasSessionCookie(null))
    }

    private fun createTestManager(context: Context): GroceryAuthManagerImpl =
        GroceryAuthManagerImpl(context) { ctx ->
            ctx.getSharedPreferences("catalog_auth_test", Context.MODE_PRIVATE)
        }

    @Test
    fun `auth manager saves loads and clears cookies`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()

        assertFalse(manager.hasSession())
        assertNull(manager.getCookies())

        assertTrue(manager.saveCookies("clpbff_session=abc;\n other=1;"))

        assertEquals("clpbff_session=abc; other=1", manager.getCookies())
        assertTrue(manager.hasSession())

        manager.clearCookies()
        assertNull(manager.getCookies())
        assertFalse(manager.hasSession())
    }

    @Test
    fun `saving blank cookies clears stored session`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        assertTrue(manager.saveCookies("clpbff_session=abc"))

        assertTrue(manager.saveCookies("   "))

        assertNull(manager.getCookies())
    }

    @Test
    fun `unavailable encrypted storage fails closed and retries on next access`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var calls = 0
        val manager = GroceryAuthManagerImpl(context) { ctx ->
            calls++
            if (calls == 1) null else ctx.getSharedPreferences("catalog_auth_retry", Context.MODE_PRIVATE)
        }

        assertFalse(manager.saveCookies("clpbff_session=abc"))
        assertNull(manager.getCookies())

        assertTrue(manager.saveCookies("clpbff_session=abc"))
        assertEquals("clpbff_session=abc", manager.getCookies())
    }

    @Test
    fun `preferences factory exception is treated as unavailable storage`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GroceryAuthManagerImpl(context) {
            throw SecurityException("keystore unavailable")
        }

        assertFalse(manager.saveCookies("clpbff_session=abc"))
        assertFalse(manager.saveCookies("   "))
        assertNull(manager.getCookies())
        assertFalse(manager.hasSession())
        assertFalse(manager.clearCookies())
    }

    @Test
    fun `saveCookies returns false when commit fails and rolls back in-memory state`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } returns editor
        every { editor.remove(any()) } returns editor
        every { editor.commit() } returns false
        val rollbackEditor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { rollbackEditor.remove(any()) } returns rollbackEditor
        every { rollbackEditor.putString(any(), any()) } returns rollbackEditor
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString(any(), any()) } returns null
        every { prefs.edit() } returnsMany listOf(editor, rollbackEditor)
        val manager = GroceryAuthManagerImpl(context) { prefs }

        assertFalse(manager.saveCookies("clpbff_session=abc"))
        io.mockk.verify(exactly = 1) { rollbackEditor.apply() }
    }

    @Test
    fun `saved cookies retain scope and are only returned for matching URLs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"

        assertTrue(manager.saveCookies("clpbff_session=abc", apiUrl))

        assertEquals("clpbff_session=abc", manager.getCookiesForUrl("$apiUrl?skip=0&size=50"))
        assertNull(manager.getCookiesForUrl("https://www.colruyt.be/nl/"))
        assertNull(manager.getCookiesForUrl("http://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"))
    }

    @Test
    fun `hasSession requires a session cookie applicable to catalog API URL`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=other; Path=/other; Max-Age=3600")
            )
        )

        assertFalse(manager.hasSession())
        assertEquals("clpbff_session=other", manager.getCookiesForUrl("https://apip.colruyt.be/other"))
    }

    @Test
    fun `response deletion removes applicable inferred capture scopes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL

        assertTrue(manager.saveCookies("clpbff_session=api", apiUrl))
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=; Path=/; Max-Age=0")
            )
        )
        assertNull(manager.getCookiesForUrl(apiUrl))
        assertFalse(manager.hasSession())

        assertTrue(manager.saveCookies("clpbff_session=legacy"))
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=; Path=/; Max-Age=0")
            )
        )
        assertNull(manager.getCookies())
        assertFalse(manager.hasSession())
    }

    @Test
    fun `response cookie scope preserves host-only and explicit domain matching`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=host-only; Path=/; Max-Age=3600")
            )
        )
        assertNull(manager.getCookiesForUrl("https://child.apip.colruyt.be/"))

        manager.clearCookies()
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=domain; Domain=colruyt.be; Path=/; Max-Age=3600")
            )
        )
        assertEquals(
            "clpbff_session=domain",
            manager.getCookiesForUrl("https://child.apip.colruyt.be/")
        )
    }

    @Test
    fun `cookie path matching preserves repeated trailing slashes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL
        assertTrue(manager.saveCookies("clpbff_session=api", apiUrl))

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=other; Path=/gateway//; Max-Age=3600")
            )
        )

        assertEquals("clpbff_session=api", manager.getCookiesForUrl(apiUrl))
        assertEquals(
            "clpbff_session=other",
            manager.getCookiesForUrl("https://apip.colruyt.be/gateway//")
        )
    }

    @Test
    fun `response cookie rotation preserves known cookies with different paths`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=root; Path=/; Max-Age=3600")
            )
        )
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=narrow; Path=/gateway; Max-Age=3600")
            )
        )
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=; Path=/gateway; Max-Age=0")
            )
        )

        val header = manager.getCookiesForUrl(apiUrl)!!
        assertTrue(header.contains("clpbff_session=root"))
        assertFalse(header.contains("clpbff_session=narrow"))
        assertTrue(manager.hasSession())
    }

    @Test
    fun `cookie header orders longer paths first`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = GroceryAuthManager.CATALOG_API_URL

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=root; Path=/; Max-Age=3600")
            )
        )
        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=narrow; Path=/gateway; Max-Age=3600")
            )
        )

        assertEquals(
            "clpbff_session=narrow; clpbff_session=root",
            manager.getCookiesForUrl(apiUrl)
        )
    }

    @Test
    fun `duplicate same-name captured cookies keep the first entry across unrelated updates`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"

        assertTrue(manager.saveCookies("clpbff_session=api; clpbff_session=root", apiUrl))
        assertTrue(
            manager.updateCookiesFromResponse(apiUrl, listOf("tracking=1; Path=/; Max-Age=3600"))
        )

        val header = manager.getCookiesForUrl("$apiUrl?skip=0")!!
        assertTrue(header.contains("clpbff_session=api"))
        assertFalse(header.contains("clpbff_session=root"))
        assertTrue(header.contains("tracking=1"))
    }

    @Test
    fun `updateCookiesFromResponse preserves captured cookie when response scope does not apply`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"
        assertTrue(manager.saveCookies("clpbff_session=api", apiUrl))

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=other; Path=/other; Max-Age=3600")
            )
        )

        assertEquals("clpbff_session=api", manager.getCookiesForUrl("$apiUrl?skip=0"))
        assertEquals("clpbff_session=other", manager.getCookiesForUrl("https://apip.colruyt.be/other"))
    }

    @Test
    fun `updateCookiesFromResponse rotates cookies and preserves future expiry`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = createTestManager(context)
        manager.clearCookies()
        val apiUrl = "https://apip.colruyt.be/gateway/emec.colruyt.protected.bffsvc/cg/nl/api/product-search-prs"
        val rotatedPath = "/gateway/emec.colruyt.protected.bffsvc/cg/nl/api"
        assertTrue(manager.saveCookies("clpbff_session=old", apiUrl))

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf(
                    "clpbff_session=new; Path=$rotatedPath; Max-Age=3600; Secure; HttpOnly"
                )
            )
        )

        assertEquals("clpbff_session=new", manager.getCookiesForUrl("$apiUrl?skip=0"))
        assertNull(manager.getCookiesForUrl("https://apip.colruyt.be/other"))

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=; Path=/; Max-Age=0")
            )
        )
        assertEquals("clpbff_session=new", manager.getCookiesForUrl("$apiUrl?skip=0"))
        assertTrue(manager.hasSession())

        assertTrue(
            manager.updateCookiesFromResponse(
                apiUrl,
                listOf("clpbff_session=; Path=$rotatedPath; Max-Age=0")
            )
        )
        assertNull(manager.getCookiesForUrl("$apiUrl?skip=0"))
        assertFalse(manager.hasSession())
    }
}
