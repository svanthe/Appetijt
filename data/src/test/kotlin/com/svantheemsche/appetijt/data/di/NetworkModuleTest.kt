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

package com.svantheemsche.appetijt.data.di

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NetworkModuleTest {

    @Test
    fun `provided client does not follow redirects`() {
        val client = NetworkModule.provideOkHttpClient()

        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(60_000, client.callTimeoutMillis)
    }

    @Test
    fun `redirect response is returned without forwarding credentials`() {
        val source = MockWebServer()
        val target = MockWebServer()
        source.start()
        target.start()
        try {
            source.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", target.url("/target").toString())
            )
            val request = Request.Builder()
                .url(source.url("/start"))
                .header("Cookie", "clpbff_session=secret")
                .header("x-cg-apikey", "api-key")
                .build()

            NetworkModule.provideOkHttpClient().newCall(request).execute().use { response ->
                assertEquals(302, response.code)
            }

            assertEquals(0, target.requestCount)
        } finally {
            source.shutdown()
            target.shutdown()
        }
    }
}
