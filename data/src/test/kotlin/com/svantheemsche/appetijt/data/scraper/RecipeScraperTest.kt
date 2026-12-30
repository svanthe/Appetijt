package com.svantheemsche.appetijt.data.scraper

import com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters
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
                      "url": "https://example.com/recipe-1",
                      "recipeIngredient": [
                        "500 g <b>spaghetti</b>",
                        "  2   eieren ",
                        "1 blik tomaten (400 g)",
                        "1 blik tomaten (400 g)",
                        "   "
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
    fun `parseDocument matches requested recipe url with simple relative resolution`() {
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
                    "recipeIngredient": ["200 g pasta", "2 eieren"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta", "2 eieren"), result.ingredients)

        val idHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": ["Recipe", "NewsArticle"],
                  "@id": "https://example.com/recipe-1#recipe",
                  "recipeIngredient": ["1 teen knoflook"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val idResult = scraper.parseDocument(testUrl, Jsoup.parse(idHtml))

        assertEquals(listOf("1 teen knoflook"), idResult.ingredients)
    }

    @Test
    fun `parseDocument requires a requested-url match for ingredients`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/other-recipe",
                    "recipeIngredient": ["200 g pasta"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument ignores tracking query parameters when matching recipe urls`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe-1",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val tracked = scraper.parseDocument(
            "https://example.com/recipe-1?utm_source=share&fbclid=abc",
            Jsoup.parse(html)
        )
        assertEquals(listOf("1 krop sla"), tracked.ingredients)

        val significantQuery = scraper.parseDocument(
            "https://example.com/recipe-1?id=2",
            Jsoup.parse(html)
        )
        assertTrue(significantQuery.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument resolves relative recipe and canonical urls against the document base`() {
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
            <body></body>
            </html>
        """.trimIndent()

        val canonicalResult = scraper.parseDocument(
            "https://example.com/pasta?utm_source=share",
            Jsoup.parse(canonicalHtml)
        )
        assertEquals(listOf("200 g pasta"), canonicalResult.ingredients)

        val baseHtml = """
            <html>
            <head>
              <base href="https://example.com/recipes/">
              <link rel="canonical" href="pancakes">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/view/pancakes",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/pancakes",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val baseResult = scraper.parseDocument(
            "https://example.com/view/42",
            Jsoup.parse(baseHtml, "https://example.com/view/42")
        )
        assertEquals(listOf("right recipe"), baseResult.ingredients)

        val relativeRecipeHtml = """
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
            <body></body>
            </html>
        """.trimIndent()

        val relativeRecipeResult = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(relativeRecipeHtml, "https://example.com/recipes/soup")
        )
        assertEquals(listOf("right recipe"), relativeRecipeResult.ingredients)
    }

    @Test
    fun `parseDocument ignores an unusable base url`() {
        val html = """
            <html>
            <head>
              <base href="javascript:void(0)">
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "/recipe-1",
                  "recipeIngredient": ["200 g pasta"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta"), result.ingredients)
    }

    @Test
    fun `parseDocument prefers primary document url over requested url`() {
        val html = """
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
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "http://example.com/recipe",
            Jsoup.parse(html),
            "https://example.com/recipe"
        )

        assertEquals(listOf("current recipe"), result.ingredients)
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
            <body></body>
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
    fun `parseDocument prefers a complete recipe node when an id reference appears first`() {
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
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument("https://example.com/recipe", Jsoup.parse(html))

        assertEquals(listOf("1 ui"), result.ingredients)
    }

    @Test
    fun `parseDocument preserves local relative id matching when no url is present`() {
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
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("1 krop sla"), result.ingredients)
    }

    @Test
    fun `parseDocument prioritizes explicit url identity over id`() {
        val unrelatedUrlHtml = """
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
            <body></body>
            </html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(unrelatedUrlHtml)).ingredients.isEmpty())

        val matchingUrlHtml = """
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
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("200 g pasta"),
            scraper.parseDocument(testUrl, Jsoup.parse(matchingUrlHtml)).ingredients
        )
    }

    @Test
    fun `parseDocument supports mainEntityOfPage and url objects as identities`() {
        val mainEntityHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "mainEntityOfPage": {"@id": "$testUrl"},
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(mainEntityHtml)).ingredients
        )

        val urlObjectHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": {"@id": "/other-recipe"},
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(urlObjectHtml)).ingredients.isEmpty())

        val matchingUrlObjectHtml = urlObjectHtml.replace("\"/other-recipe\"", "\"/recipe-1\"")
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(matchingUrlObjectHtml)).ingredients
        )

        val mainEntityUrlHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "@id": "#recipe",
                  "mainEntityOfPage": {"@type": "WebPage", "url": "/recipe-1"},
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(mainEntityUrlHtml)).ingredients
        )

        val blankNodeMainEntityUrlHtml = """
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
                    "mainEntityOfPage": {"@id": "_:page", "url": "/recipe-1"},
                    "recipeIngredient": ["1 krop sla"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(blankNodeMainEntityUrlHtml)).ingredients
        )

        val urnMainEntityUrlHtml = """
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
                    "@id": "#recipe",
                    "mainEntityOfPage": {
                      "@type": "WebPage",
                      "@id": "urn:uuid:f81d4fae-7dec-11d0-a765-00a0c91e6bf6",
                      "url": "/recipe-1"
                    },
                    "recipeIngredient": ["1 ui"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 ui"),
            scraper.parseDocument(testUrl, Jsoup.parse(urnMainEntityUrlHtml)).ingredients
        )

        listOf(
            """{"@type":"WebPage","@id":"_:page"}""",
            """"_:page""""
        ).forEach { mainEntity ->
            val rejectedReferenceHtml = """
                <html>
                <head>
                  <script type="application/ld+json">
                    {
                      "@type": "Recipe",
                      "@id": "#recipe",
                      "mainEntityOfPage": $mainEntity,
                      "recipeIngredient": ["1 krop sla"]
                    }
                  </script>
                </head>
                <body></body>
                </html>
            """.trimIndent()
            assertEquals(
                listOf("1 krop sla"),
                scraper.parseDocument(testUrl, Jsoup.parse(rejectedReferenceHtml)).ingredients
            )
        }
    }

    @Test
    fun `parseDocument ignores opaque mainEntityOfPage object id and matches url-like recipe id`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "@id": "#recipe",
                  "mainEntityOfPage": {"@id": "f81d4fae-7dec-11d0-a765-00a0c91e6bf6"},
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(html)).ingredients
        )
    }

    @Test
    fun `parseDocument keeps url-less fallback when mainEntityOfPage object id is opaque`() {
        listOf(
            """"@id": "f81d4fae-7dec-11d0-a765-00a0c91e6bf6",""",
            """"@id": "recipe-slug","""
        ).forEach { idField ->
            val html = """
                <html>
                <head>
                  <script type="application/ld+json">
                    {
                      "@type": "Recipe",
                      $idField
                      "mainEntityOfPage": {"@id": "recipe-slug"},
                      "recipeIngredient": ["1 krop sla"]
                    }
                  </script>
                </head>
                <body></body>
                </html>
            """.trimIndent()
            assertEquals(
                listOf("1 krop sla"),
                scraper.parseDocument(testUrl, Jsoup.parse(html)).ingredients
            )
        }
    }

    @Test
    fun `parseDocument accepts a single recipe without a usable url identity`() {
        val html = javaClass.getResource("/html/colruyt_recipe_no_url_identity.html")!!.readText()

        val result = scraper.parseDocument(
            "https://www.colruyt.be/nl/recepten/one-pot-pasta-met-runderreepjes-en-courgette",
            Jsoup.parse(html)
        )

        assertEquals(
            listOf("500 g gemarineerde runderreepjes", "100 g erwten (diepvries)"),
            result.ingredients
        )

        val blankNodeHtml = """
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
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(blankNodeHtml)).ingredients
        )

        val opaqueIdHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "Recipe",
                  "@id": "recipe-1",
                  "recipeIngredient": ["1 krop sla"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("1 krop sla"),
            scraper.parseDocument(testUrl, Jsoup.parse(opaqueIdHtml)).ingredients
        )
    }

    @Test
    fun `parseDocument does not fall back to url-less recipes on multi-recipe pages`() {
        val mixedHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/other-recipe",
                    "recipeIngredient": ["200 g pasta"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(mixedHtml)).ingredients.isEmpty())

        val multipleUrlLessHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "recipeIngredient": ["1 krop sla"]
                  },
                  {
                    "@type": "Recipe",
                    "recipeIngredient": ["200 g pasta"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(multipleUrlLessHtml)).ingredients.isEmpty())
    }

    @Test
    fun `parseDocument selects path-relative id recipes`() {
        val html = """
            <html>
            <head>
              <base href="https://example.com/">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "@id": "recipes/other#recipe",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "@id": "recipes/soup#recipe",
                    "recipeIngredient": ["right recipe"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/recipes/soup",
            Jsoup.parse(html, "https://example.com/recipes/soup")
        )

        assertEquals(listOf("right recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument uses canonical url before conflicting final and requested urls`() {
        val html = """
            <html>
            <head>
              <link rel="canonical" href="/recipes/soup">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/final",
                    "recipeIngredient": ["final recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/soup",
                    "recipeIngredient": ["canonical recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/go/share",
                    "recipeIngredient": ["requested recipe"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/go/share",
            Jsoup.parse(html),
            "https://example.com/recipes/final"
        )

        assertEquals(listOf("canonical recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument matches canonical rel token case-insensitively`() {
        val html = """
            <html>
            <head>
              <link rel="alternate CANONICAL" href="/recipes/soup">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/other",
                    "recipeIngredient": ["wrong recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/soup",
                    "recipeIngredient": ["canonical recipe"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(
            "https://example.com/go/share",
            Jsoup.parse(html),
            "https://example.com/view/42"
        )

        assertEquals(listOf("canonical recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument falls through canonical to final and requested urls`() {
        val canonicalMissHtml = """
            <html>
            <head>
              <link rel="canonical" href="/recipes/canonical">
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipes/final",
                    "recipeIngredient": ["final recipe"]
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/go/share",
                    "recipeIngredient": ["requested recipe"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val finalResult = scraper.parseDocument(
            "https://example.com/go/share",
            Jsoup.parse(canonicalMissHtml),
            "https://example.com/recipes/final"
        )
        assertEquals(listOf("final recipe"), finalResult.ingredients)

        val finalMissHtml = canonicalMissHtml.replace("/recipes/final", "/recipes/other")
        val requestedResult = scraper.parseDocument(
            "https://example.com/go/share",
            Jsoup.parse(finalMissHtml),
            "https://example.com/recipes/final"
        )
        assertEquals(listOf("requested recipe"), requestedResult.ingredients)
    }

    @Test
    fun `parseDocument disables url-less fallback when node budget is exhausted`() {
        val values = (0 until RecipeScraper.MAX_JSON_LD_NODES).joinToString(",") { "\"value $it\"" }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {"@type":"Recipe","recipeIngredient":["wrong recipe"]},
                  $values
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument disables url-less fallback when the depth limit truncates traversal`() {
        val deepRecipe = buildString {
            repeat(RecipeScraper.MAX_JSON_LD_DEPTH + 2) { append("{\"child\":") }
            append("""{"@type":"Recipe","recipeIngredient":["deep recipe"]}""")
            repeat(RecipeScraper.MAX_JSON_LD_DEPTH + 2) { append("}") }
        }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {"@type":"Recipe","recipeIngredient":["wrong recipe"]},
                  $deepRecipe
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument continues bounded traversal after a depth cutoff`() {
        val deepSubtree = buildString {
            repeat(RecipeScraper.MAX_JSON_LD_DEPTH + 2) { append("{\"child\":") }
            append("""{"@type":"Recipe","recipeIngredient":["too deep"]}""")
            repeat(RecipeScraper.MAX_JSON_LD_DEPTH + 2) { append("}") }
        }
        val sameScriptHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {"@type":"Recipe","recipeIngredient":["wrong recipe"]},
                  $deepSubtree,
                  {"@type":"Recipe","url":"$testUrl","recipeIngredient":["right recipe"]}
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("right recipe"),
            scraper.parseDocument(testUrl, Jsoup.parse(sameScriptHtml)).ingredients
        )

        val laterScriptHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                [{"@type":"Recipe","recipeIngredient":["wrong recipe"]}, $deepSubtree]
              </script>
              <script type="application/ld+json">
                {"@type":"Recipe","url":"$testUrl","recipeIngredient":["right recipe"]}
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("right recipe"),
            scraper.parseDocument(testUrl, Jsoup.parse(laterScriptHtml)).ingredients
        )
    }

    @Test
    fun `parseDocument disables url-less fallback when the script cap truncates the page`() {
        val scripts = buildString {
            append("""<script type="application/ld+json">{"@type":"Recipe","recipeIngredient":["wrong recipe"]}</script>""")
            repeat(RecipeScraper.MAX_JSON_LD_SCRIPTS - 1) {
                append("""<script type="application/ld+json">{"@type":"WebPage"}</script>""")
            }
            append("""<script type="application/ld+json">{"@type":"WebPage"}</script>""")
        }
        val html = "<html><head>$scripts</head><body></body></html>"

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument keeps url-less fallback when unusable scripts are skipped`() {
        val oversized = """
            {
              "@type": "Recipe",
              "recipeIngredient": ["oversized"],
              "description": "${"a".repeat(RecipeScraper.MAX_JSON_LD_CHARS)}"
            }
        """.trimIndent()
        val html = """
            <html>
            <head>
              <script type="application/ld+json">$oversized</script>
              <script type="application/ld+json">{not valid json</script>
              <script type="application/ld+json">
                {"@type":"Recipe","recipeIngredient":["single recipe"]}
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("single recipe"), result.ingredients)
    }

    @Test
    fun `parseDocument blocks fallback for an overlong url-like id but allows an opaque id`() {
        val overlongUrlId = "https://example.com/${"a".repeat(4096)}"
        val overlongUrlHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {"@type":"Recipe","@id":"$overlongUrlId","recipeIngredient":["wrong recipe"]}
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(overlongUrlHtml)).ingredients.isEmpty())

        val overlongOpaqueId = "A".repeat(4096)
        val overlongOpaqueHtml = """
            <html>
            <head>
              <script type="application/ld+json">
                {"@type":"Recipe","@id":"$overlongOpaqueId","recipeIngredient":["single recipe"]}
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        assertEquals(
            listOf("single recipe"),
            scraper.parseDocument(testUrl, Jsoup.parse(overlongOpaqueHtml)).ingredients
        )
    }

    @Test
    fun `parseDocument does not fall back for a url-less recipe containing another recipe`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "recipeIngredient": ["wrong outer recipe"],
                  "isBasedOn": {
                    "@type": "Recipe",
                    "url": "https://example.com/other-recipe",
                    "recipeIngredient": ["nested recipe"]
                  }
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument finds a matching recipe after more than ten non-matching recipes`() {
        val nonMatching = (0 until 12).joinToString(",") { index ->
            """{"@type":"Recipe","url":"https://example.com/other-$index","recipeIngredient":["wrong $index"]}"""
        }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [$nonMatching,{"@type":"Recipe","url":"$testUrl","recipeIngredient":["late match"]}]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("late match"), result.ingredients)
    }

    @Test
    fun `parseDocument bounds JSON-LD node traversal`() {
        val nonMatching = (0 until RecipeScraper.MAX_JSON_LD_NODES).joinToString(",") {
            """{"@type":"Recipe"}"""
        }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [$nonMatching,{"@type":"Recipe","url":"$testUrl","recipeIngredient":["late match"]}]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertTrue(result.ingredients.isEmpty())
    }

    @Test
    fun `parseDocument prefers a matching recipe that has ingredients`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                [
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipe-1"
                  },
                  {
                    "@type": "Recipe",
                    "url": "https://example.com/recipe-1",
                    "recipeIngredient": ["2 eieren"]
                  }
                ]
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("2 eieren"), result.ingredients)
    }

    @Test
    fun `parseDocument supports legacy ingredients and ignores structured entries`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe-1",
                  "recipeIngredient": null,
                  "ingredients": [
                    " 200 g   bloem ",
                    {"text": "2 eieren"},
                    "1 zakje gist"
                  ]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g bloem", "1 zakje gist"), result.ingredients)
    }

    @Test
    fun `parseDocument accepts a single recipeIngredient string`() {
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe-1",
                  "recipeIngredient": " 1  eetlepel olie "
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("1 eetlepel olie"), result.ingredients)
    }

    @Test
    fun `parseDocument skips malformed and oversized JSON-LD scripts`() {
        val oversized = """
            {
              "@type": "Recipe",
              "url": "https://example.com/recipe-1",
              "recipeIngredient": ["oversized"],
              "description": "${"a".repeat(512 * 1024)}"
            }
        """.trimIndent()
        val html = """
            <html>
            <head>
              <script type="application/ld+json">$oversized</script>
              <script type="application/ld+json">{not valid json</script>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe-1",
                  "recipeIngredient": ["200 g pasta"]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(listOf("200 g pasta"), result.ingredients)
    }

    @Test
    fun `parseDocument stops at recipe depth script and ingredient bounds`() {
        val longLine = "a".repeat(RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH * 2)
        val ingredients = (0 until RecipeIngredientConverters.MAX_INGREDIENTS + 10)
            .joinToString(",") { index ->
                if (index == 0) "\"$longLine\"" else "\"ingredient $index\""
            }
        val html = """
            <html>
            <head>
              <script type="application/ld+json">
                {
                  "@type": "Recipe",
                  "url": "https://example.com/recipe-1",
                  "recipeIngredient": [$ingredients]
                }
              </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()

        val result = scraper.parseDocument(testUrl, Jsoup.parse(html))

        assertEquals(RecipeIngredientConverters.MAX_INGREDIENTS, result.ingredients.size)
        assertEquals(
            RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH,
            result.ingredients.first().length
        )
        assertEquals("ingredient 1", result.ingredients[1])

        val deeplyNested = buildString {
            repeat(14) { append("{\"child\":") }
            append(
                """
                {"@type":"Recipe","url":"https://example.com/recipe-1","recipeIngredient":["too deep"]}
                """.trimIndent()
            )
            repeat(14) { append("}") }
        }
        val deepHtml = """
            <html><head><script type="application/ld+json">$deeplyNested</script></head></html>
        """.trimIndent()
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(deepHtml)).ingredients.isEmpty())

        val scripts = (0 until 20).joinToString("") {
            """<script type="application/ld+json">{"@type":"WebPage"}</script>"""
        } + """
            <script type="application/ld+json">
              {"@type":"Recipe","url":"https://example.com/recipe-1","recipeIngredient":["too many scripts"]}
            </script>
        """
        val scriptLimitHtml = "<html><head>$scripts</head></html>"
        assertTrue(scraper.parseDocument(testUrl, Jsoup.parse(scriptLimitHtml)).ingredients.isEmpty())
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
