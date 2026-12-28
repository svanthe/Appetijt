package com.svantheemsche.appetijt.data.scraper

import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.WorkResult
import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionSpec
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecipeScraperTest {

    private val scraper = RecipeScraper(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT))
    private val testUrl = "https://example.com/recipe-1"
    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `scrape returns success when server returns 200 with valid html`() = runBlocking {
        val html = "<html><head><meta property=\"og:title\" content=\"Pasta\"></head><body></body></html>"
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val url = mockWebServer.url("/test").toString()
        val result = scraper.scrape(url)

        assertTrue(result is WorkResult.Success)
        assertEquals("Pasta", (result as WorkResult.Success).data.title)
    }

    @Test
    fun `scrape recovers metadata from 404 page if html is present`() = runBlocking {
        val html = "<html><head><meta property=\"og:title\" content=\"Xtra Recipe\"></head><body></body></html>"
        mockWebServer.enqueue(MockResponse().setResponseCode(404).setBody(html))

        val url = mockWebServer.url("/fail").toString()
        val result = scraper.scrape(url)

        // It should recover because Xtra often sends metadata even on 404s
        assertTrue(result is WorkResult.Success)
        assertEquals("Xtra Recipe", (result as WorkResult.Success).data.title)
    }

    @Test
    fun `scrape returns failure for 403 error without recovery metadata`() = runBlocking {
        mockWebServer.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))

        val url = mockWebServer.url("/blocked").toString()
        val result = scraper.scrape(url)

        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.NETWORK_ERROR, (result as WorkResult.Failure).code)
    }

    @Test
    fun `scrape handles network exceptions`() = runBlocking {
        mockWebServer.shutdown() // Force connection error

        val result = scraper.scrape("http://localhost:12345/fail")

        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.NETWORK_ERROR, (result as WorkResult.Failure).code)
    }

    @Test
    fun `scrape returns failure on unexpected exception`() = runBlocking {
        // This is tricky to force, but we can try a malformed URL that passes the http check
        val result = scraper.scrape("http://[::1]:999999/") // Invalid port

        assertTrue(result is WorkResult.Failure)
        // Should catch as UNKNOWN_ERROR or NETWORK_ERROR depending on how it fails
    }

    @Test
    fun `parseDocument handles missing image and title tags`() {
        val doc = Jsoup.parse("<html><body></body></html>")
        val result = scraper.parseDocument("https://test.com", doc)
        
        assertEquals("test.com", result.title)
        assertNull(result.imageUrl)
    }

    @Test
    fun `parseDocument recovers title from h1 if og title missing`() {
        val html = "<html><body><h1>H1 Title</h1></body></html>"
        val doc = Jsoup.parse(html)
        val result = scraper.parseDocument("https://test.com", doc)
        assertEquals("H1 Title", result.title)
    }

    @Test
    fun `parseDocument uses Colruyt fallback for error pages`() {
        val doc = Jsoup.parse("<html><title>Error 404</title></html>")
        val result = scraper.parseDocument("https://www.colruyt.be/recept", doc)
        assertEquals("Colruyt Recept", result.title)
    }

    @Test
    fun `parseDocument uses Xtra fallback for error pages`() {
        val doc = Jsoup.parse("<html><title>Page Not Found</title></html>")
        val result = scraper.parseDocument("https://mijnxtra.be/recept", doc)
        assertEquals("Xtra Recept", result.title)
    }

    @Test
    fun `parseDocument extracts recipe ingredients from JSON-LD graph`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@graph": [
                    {"@type": "WebPage", "name": "Pasta"},
                    {
                      "@type": "Recipe",
                      "name": "Pasta",
                      "recipeIngredient": [
                        "500 g <b>spaghetti</b>",
                        "  2   eieren ",
                        "1 blik tomaten (400 g)",
                        "1 blik tomaten (400 g)"
                      ]
                    }
                  ]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(
            listOf(
                "500 g spaghetti",
                "2 eieren",
                "1 blik tomaten (400 g)",
                "1 blik tomaten (400 g)"
            ),
            result.ingredients
        )
    }

    @Test
    fun `parseDocument uses only the recipe matching the page url`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@graph": [
                    {
                      "@type": "Recipe",
                      "url": "https://example.com/recipe-1",
                      "recipeIngredient": ["200 g pasta", "2 eieren"]
                    },
                    {
                      "@type": "Recipe",
                      "url": "https://example.com/other-recipe",
                      "recipeIngredient": ["1 krop sla", "1 komkommer"]
                    }
                  ]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta", "2 eieren"), result.ingredients)
    }

    @Test
    fun `parseDocument resolves relative recipe urls without confusing path suffixes`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "/other/recipe-1",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "/recipe-1",
                    "recipeIngredient": ["200 g pasta"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta"), result.ingredients)

        val caseHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/cake",
                    "recipeIngredient": ["lowercase"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/Cake",
                    "recipeIngredient": ["uppercase"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val caseResult = scraper.parseDocument("https://example.com/Cake", Jsoup.parse(caseHtml))

        assertEquals(listOf("uppercase"), caseResult.ingredients)

        val canonicalHtml = """
            <html>
            <head>
              <link rel="canonical" href="/pasta">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "/other",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "/pasta",
                    "recipeIngredient": ["200 g pasta"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val canonicalResult = scraper.parseDocument(
            "https://example.com/pasta?utm_source=share",
            Jsoup.parse(canonicalHtml)
        )

        assertEquals(listOf("200 g pasta"), canonicalResult.ingredients)

        val fixedBaseHtml = """
            <html>
            <head>
              <link rel="canonical" href="https://example.com/recipes/pancakes">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "pancakes",
                    "recipeIngredient": ["wrong relative recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/pancakes",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val fixedBaseResult = scraper.parseDocument(
            "https://example.com/share/42",
            Jsoup.parse(fixedBaseHtml)
        )

        assertEquals(listOf("right recipe"), fixedBaseResult.ingredients)

        val escapedHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/a%2Fb",
                    "recipeIngredient": ["wrong escaped recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/a/b",
                    "recipeIngredient": ["right unescaped recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val escapedResult = scraper.parseDocument(
            "https://example.com/recipes/a/b",
            Jsoup.parse(escapedHtml)
        )

        assertEquals(listOf("right unescaped recipe"), escapedResult.ingredients)

        val requestedSchemeHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/other-recipe",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "http://example.com/recipe",
                    "recipeIngredient": ["requested url recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val requestedSchemeResult = scraper.parseDocument(
            "http://example.com/recipe",
            Jsoup.parse(requestedSchemeHtml),
            "https://example.com/recipe"
        )

        assertEquals(listOf("requested url recipe"), requestedSchemeResult.ingredients)

        val bothUrlsHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "http://example.com/recipe",
                    "recipeIngredient": ["old recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipe",
                    "recipeIngredient": ["current recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val bothUrlsResult = scraper.parseDocument(
            "http://example.com/recipe",
            Jsoup.parse(bothUrlsHtml),
            "https://example.com/recipe"
        )

        assertEquals(listOf("current recipe"), bothUrlsResult.ingredients)
    }

    @Test
    fun `cross-host redirect to an empty error page still returns failure`() = runBlocking {
        val finalUrl = "http://127.0.0.1:${mockWebServer.port}/missing"
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", finalUrl)
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("<html><body></body></html>")
        )

        val result = scraper.scrape(mockWebServer.url("/go/42").toString())

        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.NETWORK_ERROR, (result as WorkResult.Failure).code)
    }

    @Test
    fun `scrape selects ingredients using the final url after a redirect`() = runBlocking {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "/recipes/soup",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "/recipes/pancakes",
                    "recipeIngredient": ["200 g bloem", "2 eieren"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()
        val finalUrl = mockWebServer.url("/recipes/pancakes").toString()
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", finalUrl)
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(html)
        )

        val sharedUrl = mockWebServer.url("/go/42").toString()
        val result = scraper.scrape(sharedUrl)

        assertTrue(result is WorkResult.Success)
        val recipe = (result as WorkResult.Success).data
        assertEquals(sharedUrl, recipe.url)
        assertEquals(listOf("200 g bloem", "2 eieren"), recipe.ingredients)
    }

    @Test
    fun `parseDocument resolves relative canonical links against the html base element`() {
        val html = """
            <html>
            <head>
              <base href="https://example.com/recipes/">
              <link rel="canonical" href="pasta">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/view/pasta",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/pasta",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/view/42",
            Jsoup.parse(html, "https://example.com/view/42")
        )

        assertEquals(listOf("right recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument treats empty and root HTTP paths as equivalent`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/",
            Jsoup.parse(html)
        )

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument prefers a complete recipe node when an id appears on a reference first`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@graph": [
                    {"@type":"WebPage","mainEntity":{"@type":"Recipe","@id":"#recipe"}},
                    {"@type":"Recipe","@id":"#recipe","recipeIngredient":["1 ui"]}
                  ]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipe",
            Jsoup.parse(html)
        )
        assertEquals(listOf("1 ui"), result.ingredients)
    }

    @Test
    fun `parseDocument marks an ingredient cut by the raw input bound as truncated`() {
        val ingredient = "100 g boter" + " ".repeat(2048) + "ongezouten"
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "recipeIngredient": ["$ingredient"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument("https://example.com/recipe", Jsoup.parse(html))

        assertEquals(1, result.ingredients.size)
        assertTrue(IngredientLimits.isTruncatedLine(result.ingredients.single()))
    }

    @Test
    fun `parseDocument resolves relative recipe references against the html base element`() {
        val html = """
            <html>
            <head>
              <base href="https://example.com/">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "recipes/other",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "recipes/soup",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(html, "https://example.com/recipes/soup")
        )

        assertEquals(listOf("right recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument matches recipe url while ignoring tracking query parameters`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/soup",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/soup?utm_source=share&fbclid=abc",
            Jsoup.parse(html)
        )

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument compares equivalent unicode and percent-encoded recipe paths`() {
        val unicodeHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/purée",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val unicodeResult = scraper.parseDocument(
            "https://example.com/pur%C3%A9e",
            Jsoup.parse(unicodeHtml)
        )

        assertEquals(listOf("1 krop sla"), unicodeResult.ingredients)

        val encodedHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/pur%c3%a9e",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val encodedResult = scraper.parseDocument(
            "https://example.com/purée",
            Jsoup.parse(encodedHtml)
        )

        assertEquals(listOf("1 krop sla"), encodedResult.ingredients)
    }

    @Test
    fun `parseDocument preserves canonically equivalent unicode path distinctions`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/cafe\u0301",
                    "recipeIngredient": ["decomposed recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/caf\u00e9",
                    "recipeIngredient": ["composed recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/caf\u00e9",
            Jsoup.parse(html)
        )

        assertEquals(listOf("composed recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument decodes percent-encoded unreserved path characters`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipes/%73oup",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(html)
        )

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument keeps escaped path separators distinct after case normalization`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipes/a%2fb",
                  "recipeIngredient": ["wrong escaped recipe"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/a%2Fb",
            Jsoup.parse(html)
        )

        assertEquals(listOf("wrong escaped recipe"), result.ingredients)

        val mismatch = scraper.parseDocument(
            "https://example.com/recipes/a/b",
            Jsoup.parse(html)
        )

        assertEquals(emptyList<String>(), mismatch.ingredients)
    }

    @Test
    fun `parseDocument decodes percent-encoded unreserved query characters`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe?id=%31",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipe?id=1",
            Jsoup.parse(html)
        )

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument preserves query-only recipe references and empty query names`() {
        val queryOnlyHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "?id=1",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val queryOnly = scraper.parseDocument(
            "https://example.com/recipe.php?id=1",
            Jsoup.parse(queryOnlyHtml)
        )
        assertEquals(listOf("1 krop sla"), queryOnly.ingredients)

        val emptyNameHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipe?=1",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipe?=2",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val emptyName = scraper.parseDocument(
            "https://example.com/recipe?=2",
            Jsoup.parse(emptyNameHtml)
        )
        assertEquals(listOf("right recipe"), emptyName.ingredients)
    }

    @Test
    fun `parseDocument normalizes dot segments in recipe paths`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipes/../soup",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/soup",
            Jsoup.parse(html)
        )
        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument keeps consecutive path slashes distinct`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes//soup",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/soup",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(html)
        )
        assertEquals(listOf("right recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument prefers usable ingredients when duplicate recipe nodes match`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/soup",
                    "recipeIngredient": ["", " "]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/soup",
                    "recipeIngredient": ["1 krop sla"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/soup",
            Jsoup.parse(html)
        )
        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument compares unicode query parameters and internationalized hosts`() {
        val unicodeQueryHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe?name=purée",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val queryResult = scraper.parseDocument(
            "https://example.com/recipe?name=pur%C3%A9e",
            Jsoup.parse(unicodeQueryHtml)
        )
        assertEquals(listOf("1 krop sla"), queryResult.ingredients)

        val idnHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://bücher.example/recipe",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val idnResult = scraper.parseDocument(
            "https://xn--bcher-kva.example/recipe",
            Jsoup.parse(idnHtml)
        )
        assertEquals(listOf("1 krop sla"), idnResult.ingredients)
    }

    @Test
    fun `parseDocument preserves explicit ports on internationalized hosts`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://bücher.example:444/recipe",
                    "recipeIngredient": ["wrong endpoint"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://bücher.example/recipe",
                    "recipeIngredient": ["right endpoint"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://xn--bcher-kva.example/recipe",
            Jsoup.parse(html)
        )
        assertEquals(listOf("right endpoint"), result.ingredients)
    }

    @Test
    fun `parseDocument preserves empty segments in relative recipe references`() {
        val html = """
            <html>
            <head>
              <base href="/">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "recipes//soup",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "recipes/soup",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(html, "https://example.com/recipes/soup")
        )
        assertEquals(listOf("right recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument keeps non-tracking query parameters significant`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/soup?id=1",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/soup?id=2",
            Jsoup.parse(html)
        )

        assertEquals(emptyList<String>(), result.ingredients)
    }

    @Test
    fun `parseDocument treats blank node identifiers as url-less recipes`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "Recipe",
                  "@id": "_:recipe",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument ignores unrelated recipe with an explicit url`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/soup",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(emptyList<String>(), result.ingredients)
    }

    @Test
    fun `parseDocument reads url objects as explicit recipe urls`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": {"@id": "/soup"},
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(emptyList<String>(), result.ingredients)

        val matchingHtml = html.replace("\"url\": {\"@id\": \"/soup\"}", "\"url\": {\"@id\": \"/recipe-1\"}")
        val matchingResult = scraper.parseDocument(testUrl, Jsoup.parse(matchingHtml))

        assertEquals(listOf("1 krop sla"), matchingResult.ingredients)

        val nestedUrl = "[".repeat(20) + "\"/recipe-1\"" + "]".repeat(20)
        val deepHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {"@type":"Recipe","url":$nestedUrl,"recipeIngredient":["1 krop sla"]}
              </script>
            </head>
            </html>
        """.trimIndent()
        val deepResult = scraper.parseDocument(testUrl, Jsoup.parse(deepHtml))

        assertEquals(emptyList<String>(), deepResult.ingredients)
    }

    @Test
    fun `parseDocument requires an explicit url to match instead of letting @id override it`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/other-recipe",
                  "@id": "$testUrl",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(emptyList<String>(), result.ingredients)
    }

    @Test
    fun `parseDocument matches an explicit url even when @id differs`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "$testUrl",
                  "@id": "https://example.com/other-id",
                  "recipeIngredient": ["200 g pasta"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta"), result.ingredients)
    }

    @Test
    fun `parseDocument preserves local @id matching when no url is present`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "@id": "/recipe-1",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument bounds url references per recipe and in total`() {
        val references = (0..RecipeScraper.MAX_URL_REFERENCES_PER_RECIPE)
            .joinToString(",") { index -> "\"https://example.com/other-$index\"" }
        val beyondPerRecipe = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": [$references, "$testUrl"],
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val perRecipeResult = scraper.parseDocument(testUrl, Jsoup.parse(beyondPerRecipe))
        assertEquals(emptyList<String>(), perRecipeResult.ingredients)

        val nonMatchingRecipe = """
            {"@type":"Recipe","url":[$references],"recipeIngredient":["wrong"]}
        """.trimIndent()
        val nonMatchingCount = RecipeScraper.MAX_URL_REFERENCES_TOTAL /
            RecipeScraper.MAX_URL_REFERENCES_PER_RECIPE
        val recipes = buildList {
            repeat(nonMatchingCount) { index ->
                add(nonMatchingRecipe.replace("wrong", "wrong $index"))
            }
            add("""{"@type":"Recipe","url":"$testUrl","recipeIngredient":["late match"]}""")
        }.joinToString(",")
        val beyondTotal = """
            <html>
            <head>
              <script type="application/ld+json">[$recipes]</script>
            </head>
            </html>
        """.trimIndent()

        val totalResult = scraper.parseDocument(testUrl, Jsoup.parse(beyondTotal))
        assertEquals(emptyList<String>(), totalResult.ingredients)
    }

    @Test
    fun `parseDocument ignores overlong url references`() {
        val longUrl = "https://example.com/" + "a".repeat(RecipeScraper.MAX_URL_REFERENCE_LENGTH)
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "$longUrl",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(longUrl, Jsoup.parse(html))

        assertEquals(emptyList<String>(), result.ingredients)
    }

    @Test
    fun `parseDocument ignores malformed JSON-LD and stops at ingredient bounds`() {
        val longLine = "a".repeat(IngredientLimits.MAX_RECIPE_LINE_LENGTH * 2)
        val ingredients = (0 until IngredientLimits.MAX_BATCH_SIZE + 10).joinToString(",") { index ->
            if (index == 0) "\"$longLine\"" else "\"ingredient $index\""
        }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">{not valid json</script>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "recipeIngredient": [$ingredients]
                }
              </script>
            </head>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(IngredientLimits.MAX_BATCH_SIZE, result.ingredients.size)
        assertEquals(IngredientLimits.MAX_RECIPE_LINE_LENGTH, result.ingredients.first().length)
        assertEquals("ingredient 1", result.ingredients[1])
    }

    @Test
    fun `scrape returns INVALID_URL for non-http urls`() = runBlocking {
        val result = scraper.scrape("ftp://files.com")
        assertTrue(result is WorkResult.Failure)
        assertEquals(ErrorCodes.INVALID_URL, (result as WorkResult.Failure).code)
    }
    
    // Existing parseDocument tests below...

    @Test
    fun `parseDocument returns title and image when OG tags present`() {
        val html = """
            <html>
            <head>
                <meta property="og:title" content="OG Title">
                <meta property="og:image" content="https://example.com/image.jpg">
                <title>HTML Title</title>
            </head>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        assertEquals("OG Title", result.title)
        assertEquals("https://example.com/image.jpg", result.imageUrl)
    }

    @Test
    fun `parseDocument returns fallback title when og title missing`() {
        val html = """
            <html>
            <head>
                <title>HTML Fallback Title</title>
            </head>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        assertEquals("HTML Fallback Title", result.title)
    }

    @Test
    fun `parseDocument returns host fallback when no title tags found`() {
        val html = "<html><body></body></html>"
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        assertEquals("example.com", result.title)
    }

    @Test
    fun `parseDocument returns twitter image when og image missing`() {
        val html = """
            <html>
            <head>
                <meta name="twitter:image" content="https://example.com/twitter.jpg">
            </head>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        assertEquals("https://example.com/twitter.jpg", result.imageUrl)
    }

    @Test
    fun `parseDocument returns null image when no image tags found`() {
        val html = "<html><head><title>Title</title></head></html>"
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        assertNull(result.imageUrl)
    }

    @Test
    fun `parseDocument sanitizes title to prevent XSS`() {
        val html = """
            <html>
            <head>
                <meta property="og:title" content="Recept <script>alert('xss')</script> met Pasta">
            </head>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        
        val result = scraper.parseDocument(testUrl, doc)
        
        // Jsoup.parse().text() removes the <script> tag and its content.
        // We normalize whitespace to avoid failures on double spaces.
        val normalizedResult = result.title.replace(Regex("\\s+"), " ").trim()
        assertEquals("Recept met Pasta", normalizedResult)
    }

    @Test
    fun `parseDocument sanitizes sourceApp`() {
        val maliciousUrl = "https://example.com/<script>alert(1)</script>"
        val doc = Jsoup.parse("<html><body></body></html>")
        
        val result = scraper.parseDocument(maliciousUrl, doc)
        
        // Host should be extracted and sanitized
        assertTrue(!result.sourceApp!!.contains("<script>"))
    }
}
