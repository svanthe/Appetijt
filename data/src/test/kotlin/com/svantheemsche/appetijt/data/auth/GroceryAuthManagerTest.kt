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
        manager.clearCookies()
    }

    @Test
    fun `saveCookies returns false when commit fails`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putString(any(), any()) } returns editor
        every { editor.commit() } returns false
        val prefs = mockk<SharedPreferences>()
        every { prefs.edit() } returns editor
        val manager = GroceryAuthManagerImpl(context) { prefs }

        assertFalse(manager.saveCookies("clpbff_session=abc"))
    }
}
