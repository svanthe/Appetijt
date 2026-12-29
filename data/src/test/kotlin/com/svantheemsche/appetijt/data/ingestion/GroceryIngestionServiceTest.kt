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

package com.svantheemsche.appetijt.data.ingestion

import com.svantheemsche.appetijt.data.auth.GroceryAuthManager
import com.svantheemsche.appetijt.domain.model.GroceryCatalogLimits
import com.svantheemsche.appetijt.domain.model.GroceryItem
import com.svantheemsche.appetijt.domain.model.SyncError
import com.svantheemsche.appetijt.domain.model.SyncResult
import com.svantheemsche.appetijt.domain.sync.GrocerySyncRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class GroceryIngestionServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var fakeRepository: FakeGrocerySyncRepository
    private lateinit var fakeAuthManager: FakeAuthManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        fakeRepository = FakeGrocerySyncRepository()
        fakeAuthManager = FakeAuthManager("clpbff_session=session")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `ingestAll paginates with size 50 and upserts every page`() = runTest {
        server.enqueue(jsonResponse(pageTwoProducts = false))
        server.enqueue(jsonResponse(pageTwoProducts = true))

        val service = createService()
        val result = service.ingestAll().getOrThrow()

        assertEquals(3, result.inserted)
        assertEquals(2, fakeRepository.upsertCalls.size)
        assertEquals(2, fakeRepository.upsertCalls[0].size)
        assertEquals(1, fakeRepository.upsertCalls[1].size)

        val firstRequest = server.takeRequest()
        assertEquals("50", firstRequest.requestUrl?.queryParameter("size"))
        assertEquals("0", firstRequest.requestUrl?.queryParameter("skip"))
        val secondRequest = server.takeRequest()
        assertEquals("50", secondRequest.requestUrl?.queryParameter("size"))
        assertEquals("2", secondRequest.requestUrl?.queryParameter("skip"))
    }

    @Test
    fun `buildHeaders sends stored session cookie and api key`() = runTest {
        server.enqueue(jsonResponse(pageTwoProducts = false))

        val service = createService(apiKey = "test-api-key")
        assertTrue(service.ingestPage(placeId = "924", skip = 0).isSuccess)

        val request = server.takeRequest()
        assertEquals("clpbff_session=session", request.getHeader("cookie"))
        assertEquals("test-api-key", request.getHeader("x-cg-apikey"))
        assertTrue(request.getHeader("user-agent")!!.startsWith("Mozilla/5.0"))
        assertEquals("924", request.requestUrl?.queryParameter("placeId"))
    }

    @Test
    fun `401 clears stored cookies and returns AuthError`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))

        val service = createService()
        val result = service.ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.AuthError)
        assertEquals(1, fakeAuthManager.clearCalls)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `401 without API key does not clear a valid session`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("missing key"))

        val result = createService(apiKey = "").ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(0, fakeAuthManager.clearCalls)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `forbidden response returns AuthError and clears cookies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))

        val result = createService().ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.AuthError)
        assertEquals(1, fakeAuthManager.clearCalls)
    }

    @Test
    fun `retries server errors with backoff before succeeding`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(jsonResponse(pageTwoProducts = false))

        val service = createService(maxAttempts = 3, initialBackoffMillis = 1L)
        val result = service.ingestPage(placeId = "924", skip = 0)

        assertTrue(result.isSuccess)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `returns IOError after exhausting server error retries`() = runTest {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(502)) }

        val service = createService(maxAttempts = 2, initialBackoffMillis = 1L)
        val result = service.ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `invalid json returns ParseError`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))

        val service = createService()
        val result = service.ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.ParseError)
    }

    @Test
    fun `ingestAll skips malformed products while advancing by raw page count`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": 3,
                  "products": [
                    {"technicalArticleNumber": "   ", "ShortName": "Broken"},
                    {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P"}
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": 3,
                  "products": [
                    {"technicalArticleNumber": "2", "commercialArticleNumber": "SKU2", "ShortName": "Two", "content": "200g", "OrderUnit": "P"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = createService().ingestAll().getOrThrow()

        assertEquals(2, result.inserted)
        assertEquals(1, result.skipped)
        assertEquals(2, server.requestCount)
        server.takeRequest()
        val secondRequest = server.takeRequest()
        assertEquals("2", secondRequest.requestUrl?.queryParameter("skip"))
    }

    @Test
    fun `ingestAll fails fast when productsFound exceeds the catalog limit`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": ${GroceryCatalogLimits.MAX_ITEMS + 1},
                  "products": [
                    {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = createService().ingestAll()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(1, server.requestCount)
        assertTrue(fakeRepository.upsertCalls.isEmpty())
    }

    @Test
    fun `ingestAll fails before upserting when a page exceeds the configured catalog limit`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": 2,
                  "products": [
                    {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One"},
                    {"technicalArticleNumber": "2", "commercialArticleNumber": "SKU2", "ShortName": "Two"},
                    {"technicalArticleNumber": "3", "commercialArticleNumber": "SKU3", "ShortName": "Three"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = createService(maxCatalogItems = 2).ingestAll()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(1, server.requestCount)
        assertTrue(fakeRepository.upsertCalls.isEmpty())
    }

    @Test
    fun `ingestAll includes repository skipped counts`() = runTest {
        server.enqueue(jsonResponse(pageTwoProducts = false))
        server.enqueue(jsonResponse(pageTwoProducts = true))
        fakeRepository.skippedPerUpsert = 2

        val result = createService().ingestAll().getOrThrow()

        assertEquals(4, result.skipped)
    }

    @Test
    fun `rotated session cookie is saved and sent on the next request`() = runTest {
        server.enqueue(
            jsonResponse(pageTwoProducts = false)
                .addHeader("Set-Cookie", "clpbff_session=rotated; Path=/; HttpOnly")
        )
        server.enqueue(jsonResponse(pageTwoProducts = true))

        val service = createService()
        assertTrue(service.ingestPage(placeId = "924", skip = 0).isSuccess)
        assertEquals("clpbff_session=rotated", fakeAuthManager.getCookies())
        assertTrue(service.ingestPage(placeId = "924", skip = 2).isSuccess)

        server.takeRequest()
        val secondRequest = server.takeRequest()
        assertEquals("clpbff_session=rotated", secondRequest.getHeader("cookie"))
    }

    @Test
    fun `expired session cookie from Set-Cookie clears stored cookies`() = runTest {
        server.enqueue(
            jsonResponse(pageTwoProducts = false)
                .addHeader("Set-Cookie", "clpbff_session=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT")
        )

        val service = createService()
        assertTrue(service.ingestPage(placeId = "924", skip = 0).isSuccess)

        assertEquals(1, fakeAuthManager.clearCalls)
        assertTrue(fakeAuthManager.getCookies().isNullOrBlank())
    }

    @Test
    fun `rotated cookie from retryable server error is sent on retry`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .addHeader("Set-Cookie", "clpbff_session=rotated; Path=/; HttpOnly")
        )
        server.enqueue(jsonResponse(pageTwoProducts = false))

        val service = createService(maxAttempts = 2, initialBackoffMillis = 1L)
        assertTrue(service.ingestPage(placeId = "924", skip = 0).isSuccess)
        assertEquals("clpbff_session=rotated", fakeAuthManager.getCookies())

        assertEquals("clpbff_session=session", server.takeRequest().getHeader("cookie"))
        assertEquals("clpbff_session=rotated", server.takeRequest().getHeader("cookie"))
    }

    @Test
    fun `rotated cookie is persisted before retrying a body read failure`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "clpbff_session=rotated; Path=/; HttpOnly")
                .setBody("x".repeat(1_000_000))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        server.enqueue(jsonResponse(pageTwoProducts = false))

        val service = createService(maxAttempts = 2, initialBackoffMillis = 1L)
        assertTrue(service.ingestPage(placeId = "924", skip = 0).isSuccess)
        assertEquals("clpbff_session=rotated", fakeAuthManager.getCookies())

        assertEquals("clpbff_session=session", server.takeRequest().getHeader("cookie"))
        assertEquals("clpbff_session=rotated", server.takeRequest().getHeader("cookie"))
    }

    @Test
    fun `failed rotated cookie persistence fails ingestion without upserting`() = runTest {
        fakeAuthManager.updateResult = false
        server.enqueue(
            jsonResponse(pageTwoProducts = false)
                .addHeader("Set-Cookie", "clpbff_session=rotated; Path=/; HttpOnly")
        )

        val result = createService().ingestAll()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(1, fakeAuthManager.updateCalls)
        assertEquals(0, fakeRepository.upsertCalls.size)
    }

    @Test
    fun `authentication failure clears session even when rotation persistence fails`() = runTest {
        fakeAuthManager.updateResult = false
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .addHeader("Set-Cookie", "clpbff_session=rotated; Path=/; HttpOnly")
                .setBody("unauthorized")
        )

        val result = createService().ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.AuthError)
        assertEquals(1, fakeAuthManager.clearCalls)
        assertNull(fakeAuthManager.getCookies())
    }

    @Test
    fun `failed cookie clear on authentication failure is not reported as AuthError`() = runTest {
        fakeAuthManager.clearResult = false
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))

        val result = createService().ingestPage(placeId = "924", skip = 0)

        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(1, fakeAuthManager.clearCalls)
    }

    @Test
    fun `ingestAll reports failure when page limit leaves products unfetched`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": 2,
                  "products": [
                    {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = createService(maxPages = 1).ingestAll()

        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(1, server.requestCount)
        assertEquals(1, fakeRepository.upsertCalls.size)
    }

    @Test
    fun `ingestAll fails when an empty page still reports unvisited products`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "productsFound": 2,
                  "products": [
                    {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P"}
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"productsFound": 2, "products": []}"""
            )
        )

        val result = createService().ingestAll()

        assertTrue(result.exceptionOrNull() is SyncError.IoError)
        assertEquals(2, server.requestCount)
        assertEquals(1, fakeRepository.upsertCalls.size)
    }

    @Test
    fun `cancelling ingest cancels the in-flight HTTP call`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val capturedCall = AtomicReference<Call?>()
        val service = createService(
            readTimeoutSeconds = 30,
            interceptor = Interceptor { chain ->
                capturedCall.set(chain.call())
                chain.proceed(chain.request())
            }
        )

        val job = launch(Dispatchers.Default) {
            service.ingestPage(placeId = "924", skip = 0)
        }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(5_000) { job.cancelAndJoin() }

        assertTrue(job.isCancelled)
        assertNotNull(capturedCall.get())
        assertTrue(capturedCall.get()!!.isCanceled())
    }

    private fun createService(
        apiKey: String = "key",
        maxAttempts: Int = 3,
        initialBackoffMillis: Long = 1L,
        readTimeoutSeconds: Long = 5,
        maxPages: Int = 10_000,
        maxCatalogItems: Int = GroceryCatalogLimits.MAX_ITEMS,
        interceptor: Interceptor? = null
    ): GroceryIngestionServiceImpl {
        val builder = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        if (interceptor != null) {
            builder.addInterceptor(interceptor)
        }
        val client = builder.build()
        return GroceryIngestionServiceImpl(
            okHttpClient = client,
            grocerySyncRepository = fakeRepository,
            authManager = fakeAuthManager,
            apiKey = apiKey,
            maxAttempts = maxAttempts,
            initialBackoffMillis = initialBackoffMillis,
            searchUrl = server.url("/search").toString(),
            maxPages = maxPages,
            maxCatalogItems = maxCatalogItems
        )
    }

    private fun jsonResponse(pageTwoProducts: Boolean): MockResponse {
        val body = if (!pageTwoProducts) {
            """
            {
              "productsFound": 3,
              "products": [
                {"technicalArticleNumber": "1", "commercialArticleNumber": "SKU1", "ShortName": "One", "content": "100g", "OrderUnit": "P"},
                {"technicalArticleNumber": "2", "commercialArticleNumber": "SKU2", "ShortName": "Two", "content": "200g", "OrderUnit": "P"}
              ]
            }
            """.trimIndent()
        } else {
            """
            {
              "productsFound": 3,
              "products": [
                {"technicalArticleNumber": "3", "commercialArticleNumber": "SKU3", "ShortName": "Three", "content": "300g", "OrderUnit": "P"}
              ]
            }
            """.trimIndent()
        }
        return MockResponse().setResponseCode(200).setBody(body)
    }

    private class FakeGrocerySyncRepository : GrocerySyncRepository {
        val upsertCalls = mutableListOf<List<GroceryItem>>()
        var skippedPerUpsert = 0

        override suspend fun importFromJson(json: String): Result<SyncResult> =
            Result.success(upsertAll(emptyList()))

        override suspend fun importFromDocument(uri: String): Result<SyncResult> =
            Result.success(upsertAll(emptyList()))

        override suspend fun upsertAll(items: List<GroceryItem>): SyncResult {
            upsertCalls += items
            return SyncResult(
                inserted = items.size,
                updated = 0,
                unchanged = 0,
                skipped = skippedPerUpsert
            )
        }
    }

    private class FakeAuthManager(private var cookies: String?) : GroceryAuthManager {
        var clearCalls = 0
        var updateCalls = 0
        var updateResult = true
        var clearResult = true

        override suspend fun saveCookies(cookies: String, scopeUrl: String?): Boolean {
            this.cookies = cookies
            return true
        }

        override suspend fun getCookies(): String? = cookies

        override suspend fun getCookiesForUrl(url: String): String? = cookies

        override suspend fun updateCookiesFromResponse(
            url: String,
            setCookieHeaders: List<String>
        ): Boolean {
            updateCalls++
            if (!updateResult) return false
            val target = url.toHttpUrlOrNull() ?: return false
            val cookiesByName = linkedMapOf<String, String>()
            cookies?.split(';')?.forEach { part ->
                val trimmed = part.trim()
                val equalsIndex = trimmed.indexOf('=')
                if (equalsIndex > 0) {
                    cookiesByName[trimmed.substring(0, equalsIndex).trim()] = trimmed
                }
            }
            var changed = false
            val now = System.currentTimeMillis()
            for (header in setCookieHeaders) {
                val cookie = Cookie.parse(target, header) ?: continue
                if (cookie.expiresAt <= now) {
                    cookiesByName.remove(cookie.name)
                } else {
                    cookiesByName[cookie.name] = "${cookie.name}=${cookie.value}"
                }
                changed = true
            }
            if (!changed) return true
            val merged = cookiesByName.values.joinToString("; ")
            if (merged.isBlank()) return clearCookies()
            cookies = merged
            return true
        }

        override suspend fun clearCookies(): Boolean {
            clearCalls++
            if (!clearResult) return false
            cookies = null
            return true
        }

        override suspend fun hasSession(): Boolean = GroceryAuthManager.hasSessionCookie(cookies)
    }
}
