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

package com.svantheemsche.appetijt.data.scraper

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.svantheemsche.appetijt.data.BuildConfig
import com.svantheemsche.appetijt.data.local.converter.RecipeIngredientConverters
import com.svantheemsche.appetijt.data.security.SourceExtractor
import com.svantheemsche.appetijt.data.utils.HtmlSanitizer
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.model.WorkResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.TlsVersion
import okhttp3.logging.HttpLoggingInterceptor
import org.jsoup.Jsoup
import timber.log.Timber
import java.io.IOException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class RecipeScraper(
    customConnectionSpecs: List<ConnectionSpec>? = null,
    private val scrapeDelayMs: Long = 0L
) {

    private val loggingInterceptor = HttpLoggingInterceptor { message ->
        Timber.tag("RecipeScraperNetwork").d(message)
    }.apply {
        level = HttpLoggingInterceptor.Level.BASIC
    }

    // Enforce modern TLS versions for security (HIGH Finding Mitigation)
    private val connectionSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
        .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_3)
        .build()

    private val client = OkHttpClient.Builder()
        .addInterceptor(loggingInterceptor)
        .connectionSpecs(
            customConnectionSpecs ?: if (BuildConfig.DEBUG) {
                listOf(connectionSpec, ConnectionSpec.CLEARTEXT)
            } else {
                listOf(connectionSpec)
            }
        )
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // High-quality Android Mobile User Agent
    private val userAgent = "Mozilla/5.0 (Linux; Android 13; SM-S901B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"

    suspend fun scrape(url: String): WorkResult<Recipe> = withContext(Dispatchers.IO) {
        Timber.d("Starting scrape for URL: $url")
        try {
            if (!url.startsWith("http")) {
                Timber.e("Invalid URL format: $url")
                return@withContext WorkResult.Failure(
                    code = ErrorCodes.INVALID_URL,
                    message = "Invalid link format. Please provide a valid website URL."
                )
            }

            if (scrapeDelayMs > 0) {
                delay(scrapeDelayMs)
            }

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "nl-BE,nl;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Referer", "https://www.google.com/")
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .build()

            val response = executeRequest(request)
            
            response.use { resp ->
                val html = resp.body?.string() ?: ""

                if (resp.isSuccessful) {
                    val doc = Jsoup.parse(html, url)
                    val recipe = parseDocument(url, doc)
                    return@withContext WorkResult.Success(recipe)
                } else {
                    // Even if unsuccessful (404/403), try to parse the HTML for Meta tags
                    // as some sites (like XTRA) return metadata in the body of an error page
                    if (html.isNotBlank()) {
                        val doc = Jsoup.parse(html, url)
                        val recipe = parseDocument(url, doc)
                        
                        // If we actually found a real title (not generic error text), treat as success
                        val isGenericErrorTitle = listOf("404", "not found", "error", "forbidden", "access denied")
                            .any { recipe.title.lowercase().contains(it) }

                        if (!isGenericErrorTitle && recipe.title != URL(url).host) {
                            Timber.d("Recovered metadata from error page: ${recipe.title}")
                            return@withContext WorkResult.Success(recipe)
                        }
                    }

                    val msg = when (resp.code) {
                        403 -> "This website doesn't allow saving recipes automatically."
                        404 -> "The recipe could not be found."
                        else -> "The website encountered an error. Please try again later."
                    }
                    Timber.e("Request failed with code ${resp.code}")
                    return@withContext WorkResult.Failure(
                        code = ErrorCodes.NETWORK_ERROR,
                        message = msg
                    )
                }
            }
        } catch (e: UnknownHostException) {
            Timber.e("Host not found: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.NETWORK_ERROR,
                message = "Could not find the website. Please check your internet connection.",
                cause = e
            )
        } catch (e: java.net.SocketTimeoutException) {
            Timber.e("Timeout: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.NETWORK_ERROR,
                message = "The website took too long to respond. It might be down or very slow.",
                cause = e
            )
        } catch (e: IOException) {
            Timber.e("Network error: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.NETWORK_ERROR,
                message = "Network error while connecting to the website.",
                cause = e
            )
        } catch (e: Exception) {
            Timber.e(e, "Unexpected error: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.UNKNOWN_ERROR,
                message = "Connection error: ${e.localizedMessage ?: "Check the link and try again."}",
                cause = e
            )
        }
    }

    private suspend fun executeRequest(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation {
            call.cancel()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) {
                    continuation.resumeWith(Result.failure(e))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isCancelled) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    internal fun parseDocument(url: String, doc: org.jsoup.nodes.Document): Recipe {
        val sourceApp = SourceExtractor.getCleanSourceName(url)
        
        // 1. Title extraction order: og:title -> h1 -> <title> -> host/domain
        var title = doc.select("meta[property=og:title]").attr("content").ifBlank {
            doc.select("h1").first()?.text()?.ifBlank {
                doc.title().ifBlank {
                    URL(url).host
                }
            } ?: doc.title().ifBlank { URL(url).host }
        }

        // Clean up common "404" or "Not Found" generic titles
        val errorKeywords = listOf("404", "not found", "niet beschikbaar", "niet gevonden", "onbeschikbaar", "error")
        if (errorKeywords.any { title.lowercase().contains(it) }) {
            title = if (sourceApp == "Xtra") "Xtra Recept" else if (sourceApp == "Colruyt") "Colruyt Recept" else URL(url).host
        }

        // 2. Image extraction order: og:image -> twitter:image -> null
        val imageUrl = doc.select("meta[property=og:image]").attr("content").ifBlank {
            doc.select("meta[name=twitter:image]").attr("content").ifBlank {
                null
            }
        }

        return Recipe(
            url = url,
            title = HtmlSanitizer.sanitize(title),
            imageUrl = imageUrl,
            sourceApp = sourceApp,
            ingredients = extractIngredients(doc, url)
        )
    }

    private fun extractIngredients(doc: org.jsoup.nodes.Document, pageUrl: String): List<String> {
        val recipes = mutableListOf<JsonObject>()
        val scripts = doc.select("script[type=application/ld+json]")
        for (script in scripts.take(MAX_JSON_LD_SCRIPTS)) {
            if (recipes.size >= MAX_JSON_LD_RECIPES) break
            val rawJson = script.data()
            if (rawJson.isBlank() || rawJson.length > MAX_JSON_LD_CHARS) continue
            val parsed = try {
                JsonParser.parseString(rawJson)
            } catch (e: Exception) {
                Timber.d(e, "Ignoring invalid recipe JSON-LD")
                continue
            }
            collectRecipeObjects(parsed, 0, recipes)
        }
        val recipe = selectRecipe(recipes, pageUrl) ?: return emptyList()
        return ingredientLines(recipe)
    }

    private fun ingredientLines(recipe: JsonObject): List<String> {
        val lines = mutableListOf<String>()
        ingredientElement(recipe)?.let { value ->
            collectIngredientStrings(value, lines)
        }
        return lines
    }

    private fun ingredientElement(recipe: JsonObject): JsonElement? =
        recipe.get("recipeIngredient")?.takeUnless { it.isJsonNull }
            ?: recipe.get("ingredients")?.takeUnless { it.isJsonNull }

    private fun collectRecipeObjects(
        element: JsonElement?,
        depth: Int,
        out: MutableList<JsonObject>
    ) {
        if (element == null || depth > MAX_JSON_LD_DEPTH || out.size >= MAX_JSON_LD_RECIPES) return
        when (element) {
            is JsonArray -> {
                for (child in element) collectRecipeObjects(child, depth + 1, out)
            }
            is JsonObject -> {
                if (isRecipeObject(element)) {
                    out += element
                } else {
                    for ((_, value) in element.entrySet()) {
                        collectRecipeObjects(value, depth + 1, out)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun selectRecipe(recipes: List<JsonObject>, pageUrl: String): JsonObject? {
        if (recipes.isEmpty()) return null
        val target = try {
            URI(pageUrl.trim())
        } catch (e: Exception) {
            return null
        }
        val matching = recipes.filter { recipe ->
            recipeUrls(recipe).any { candidateUrl ->
                val candidate = resolveUrl(candidateUrl, target) ?: return@any false
                sameUrl(candidate, target)
            }
        }
        return matching.firstOrNull { ingredientLines(it).isNotEmpty() } ?: matching.firstOrNull()
    }

    private fun recipeUrls(recipe: JsonObject): List<String> {
        val urls = mutableListOf<String>()
        for (key in listOf("url", "@id")) {
            val value = recipe.get(key) ?: continue
            if (value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                urls += value.asString
            } else if (value.isJsonArray) {
                for (entry in value.asJsonArray) {
                    if (entry.isJsonPrimitive && entry.asJsonPrimitive.isString) {
                        urls += entry.asString
                    }
                }
            }
        }
        return urls
    }

    private fun resolveUrl(rawUrl: String, baseUrl: URI): URI? =
        try {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) null else baseUrl.resolve(trimmed)
        } catch (e: Exception) {
            null
        }

    private fun sameUrl(candidate: URI, target: URI): Boolean {
        val candidateHost = candidate.host ?: return false
        val targetHost = target.host ?: return false
        return candidate.scheme.equals(target.scheme, ignoreCase = true) &&
            candidateHost.equals(targetHost, ignoreCase = true) &&
            normalizedPort(candidate) == normalizedPort(target) &&
            candidate.rawPath == target.rawPath &&
            candidate.rawQuery == target.rawQuery
    }

    private fun normalizedPort(uri: URI): Int {
        if (uri.port != -1) return uri.port
        return when (uri.scheme?.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }
    }

    private fun isRecipeObject(obj: JsonObject): Boolean {
        val type = obj.get("@type")
        if (type == null) {
            return obj.has("recipeIngredient") || obj.has("ingredients")
        }
        return when {
            type.isJsonPrimitive && type.asJsonPrimitive.isString -> isRecipeType(type.asString)
            type.isJsonArray -> type.asJsonArray.any { entry ->
                entry.isJsonPrimitive && entry.asJsonPrimitive.isString &&
                    isRecipeType(entry.asString)
            }
            else -> false
        }
    }

    private fun isRecipeType(value: String): Boolean =
        value.equals("Recipe", ignoreCase = true) ||
            value.endsWith("/Recipe", ignoreCase = true) ||
            value.endsWith("#Recipe", ignoreCase = true)

    private fun collectIngredientStrings(element: JsonElement, out: MutableList<String>) {
        if (out.size >= RecipeIngredientConverters.MAX_INGREDIENTS) return
        when {
            element.isJsonArray -> {
                for (entry in element.asJsonArray) {
                    if (out.size >= RecipeIngredientConverters.MAX_INGREDIENTS) break
                    if (entry.isJsonPrimitive && entry.asJsonPrimitive.isString) {
                        addIngredient(entry.asString, out)
                    }
                }
            }
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                addIngredient(element.asString, out)
            }
        }
    }

    private fun addIngredient(rawLine: String, out: MutableList<String>) {
        if (out.size >= RecipeIngredientConverters.MAX_INGREDIENTS) return
        val maxLength = RecipeIngredientConverters.MAX_INGREDIENT_LINE_LENGTH
        val boundedRaw = rawLine.take(maxLength * 4)
        var sanitized = HtmlSanitizer.sanitize(boundedRaw)
        if (sanitized.length > maxLength) {
            sanitized = sanitized.take(maxLength)
            if (sanitized.isNotEmpty() && sanitized.last().isHighSurrogate()) {
                sanitized = sanitized.dropLast(1)
            }
        }
        if (sanitized.isNotBlank()) out += sanitized
    }

    private companion object {
        const val MAX_JSON_LD_SCRIPTS = 20
        const val MAX_JSON_LD_CHARS = 512 * 1024
        const val MAX_JSON_LD_DEPTH = 12
        const val MAX_JSON_LD_RECIPES = 10
    }
}
