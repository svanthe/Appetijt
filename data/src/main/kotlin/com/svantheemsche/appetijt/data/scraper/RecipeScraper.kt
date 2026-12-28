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
import com.svantheemsche.appetijt.data.security.SourceExtractor
import com.svantheemsche.appetijt.data.utils.HtmlSanitizer
import com.svantheemsche.appetijt.domain.matching.IngredientLimits
import com.svantheemsche.appetijt.domain.model.ErrorCodes
import com.svantheemsche.appetijt.domain.model.Recipe
import com.svantheemsche.appetijt.domain.model.WorkResult
import kotlinx.coroutines.CancellationException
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
import java.net.IDN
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
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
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
                val finalUrl = resp.request.url.toString()
                val html = resp.body?.string() ?: ""

                if (resp.isSuccessful) {
                    val doc = Jsoup.parse(html, finalUrl)
                    val recipe = parseDocument(url, doc, finalUrl)
                    return@withContext WorkResult.Success(recipe)
                } else {
                    // Even if unsuccessful (404/403), try to parse the HTML for Meta tags
                    // as some sites (like XTRA) return metadata in the body of an error page
                    if (html.isNotBlank()) {
                        val doc = Jsoup.parse(html, finalUrl)
                        val recipe = parseDocument(url, doc, finalUrl)
                        
                        // If we actually found a real title (not generic error text), treat as success
                        val isGenericErrorTitle = listOf("404", "not found", "error", "forbidden", "access denied")
                            .any { recipe.title.lowercase().contains(it) }

                        if (!isGenericErrorTitle && recipe.title != URL(finalUrl).host) {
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
        } catch (e: CancellationException) {
            throw e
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

    internal fun parseDocument(
        url: String,
        doc: org.jsoup.nodes.Document,
        documentUrl: String = url
    ): Recipe {
        val sourceApp = SourceExtractor.getCleanSourceName(documentUrl)
        
        // 1. Title extraction order: og:title -> h1 -> <title> -> host/domain
        var title = doc.select("meta[property=og:title]").attr("content").ifBlank {
            doc.select("h1").first()?.text()?.ifBlank {
                doc.title().ifBlank {
                    URL(documentUrl).host
                }
            } ?: doc.title().ifBlank { URL(documentUrl).host }
        }

        // Clean up common "404" or "Not Found" generic titles
        val errorKeywords = listOf("404", "not found", "niet beschikbaar", "niet gevonden", "onbeschikbaar", "error")
        if (errorKeywords.any { title.lowercase().contains(it) }) {
            title = if (sourceApp == "Xtra") "Xtra Recept" else if (sourceApp == "Colruyt") "Colruyt Recept" else URL(documentUrl).host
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
            ingredients = extractIngredients(doc, documentUrl, url)
        )
    }

    private fun extractIngredients(
        doc: org.jsoup.nodes.Document,
        documentUrl: String,
        requestedUrl: String
    ): List<String> {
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
        val canonicalLink = doc.selectFirst("link[rel=canonical]")
        val canonicalUrl = canonicalLink?.attr("href")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_URL_REFERENCE_LENGTH }
            ?.let { href ->
                canonicalLink.absUrl("href").trim()
                    .takeIf { it.isNotEmpty() && it.length <= MAX_URL_REFERENCE_LENGTH }
                    ?: resolveUrl(href, documentUrl)?.toString()
            }
            ?.takeIf { it.length <= MAX_URL_REFERENCE_LENGTH }
        val primaryUrls = listOfNotNull(documentUrl, canonicalUrl)
            .filter { it.isNotEmpty() }
            .distinct()
        val fallbackUrls = listOf(requestedUrl.trim()).filter { it.isNotEmpty() }
        val effectiveBaseUrl = doc.baseUri().takeIf { it.isNotBlank() } ?: documentUrl
        val recipe = selectRecipe(recipes, effectiveBaseUrl, primaryUrls, fallbackUrls) ?: return emptyList()
        val lines = mutableListOf<String>()
        (recipe.get("recipeIngredient") ?: recipe.get("ingredients"))?.let { value ->
            collectIngredientStrings(value, lines)
        }
        return IngredientLimits.sanitizeIngredientLines(lines)
    }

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

    private fun selectRecipe(
        recipes: List<JsonObject>,
        documentBaseUrl: String,
        primaryUrls: List<String>,
        fallbackUrls: List<String>
    ): JsonObject? {
        if (recipes.isEmpty()) return null
        val budget = ReferenceBudget(MAX_URL_REFERENCES_TOTAL)
        val candidates = recipes.map { recipe ->
            recipe to recipeReferences(recipe, budget)
        }
        for (pageUrls in listOf(primaryUrls, fallbackUrls)) {
            if (pageUrls.isEmpty()) continue
            val targets = pageUrls.mapNotNull { url -> resolveUrl(url, documentBaseUrl) }
            val matching = candidates.filter { (_, references) ->
                references.matchCandidates.any { candidateUrl ->
                    val candidate = resolveUrl(candidateUrl, documentBaseUrl)
                    candidate != null && targets.any { target -> sameUrl(candidate, target) }
                }
            }
            matching.firstOrNull { (recipe, _) -> hasUsableIngredients(recipe) }?.let { return it.first }
            matching.firstOrNull()?.let { return it.first }
        }
        return candidates.firstOrNull { (recipe, references) ->
            !references.hasExplicitReference && hasUsableIngredients(recipe)
        }?.first ?: candidates.firstOrNull { (_, references) ->
            !references.hasExplicitReference
        }?.first
    }

    private fun hasUsableIngredients(recipe: JsonObject): Boolean {
        val lines = mutableListOf<String>()
        (recipe.get("recipeIngredient") ?: recipe.get("ingredients"))?.let { value ->
            collectIngredientStrings(value, lines)
        }
        return lines.any { it.isNotBlank() }
    }

    private data class RecipeReferences(
        val urlReferences: List<String>,
        val idReferences: List<String>,
        val hasExplicitUrl: Boolean,
        val hasExplicitId: Boolean
    ) {
        val matchCandidates: List<String>
            get() = if (hasExplicitUrl) urlReferences else idReferences

        val hasExplicitReference: Boolean
            get() = hasExplicitUrl || hasExplicitId
    }

    private class ReferenceBudget(var remaining: Int) {
        fun tryConsume(): Boolean {
            if (remaining <= 0) return false
            remaining--
            return true
        }
    }

    private fun recipeReferences(recipe: JsonObject, budget: ReferenceBudget): RecipeReferences {
        val urlReferences = mutableListOf<String>()
        val idReferences = mutableListOf<String>()
        var retainedCount = 0
        var hasExplicitUrl = false
        var hasExplicitId = false
        fun collect(key: String, target: MutableList<String>, onExplicit: () -> Unit) {
            val value = recipe.get(key) ?: return
            collectUrlReferences(
                element = value,
                urls = target,
                depth = 0,
                budget = budget,
                retainedCount = { retainedCount },
                retain = { retainedCount++ },
                markExplicit = onExplicit
            )
        }
        collect("url", urlReferences) { hasExplicitUrl = true }
        collect("@id", idReferences) { hasExplicitId = true }
        return RecipeReferences(urlReferences, idReferences, hasExplicitUrl, hasExplicitId)
    }

    private fun collectUrlReferences(
        element: JsonElement,
        urls: MutableList<String>,
        depth: Int,
        budget: ReferenceBudget,
        retainedCount: () -> Int,
        retain: () -> Unit,
        markExplicit: () -> Unit
    ) {
        if (depth > MAX_JSON_LD_DEPTH) {
            markExplicit()
            return
        }
        when {
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                val value = element.asString.trim()
                if (value.isNotEmpty() && !value.startsWith("_:")) {
                    markExplicit()
                    if (value.length <= MAX_URL_REFERENCE_LENGTH &&
                        retainedCount() < MAX_URL_REFERENCES_PER_RECIPE &&
                        budget.tryConsume()
                    ) {
                        retain()
                        urls += value
                    }
                }
            }
            element.isJsonArray -> {
                for (entry in element.asJsonArray) {
                    if (retainedCount() >= MAX_URL_REFERENCES_PER_RECIPE) {
                        markExplicit()
                        break
                    }
                    collectUrlReferences(entry, urls, depth + 1, budget, retainedCount, retain, markExplicit)
                }
            }
            element.isJsonObject -> {
                val id = element.asJsonObject.get("@id")
                if (id != null) {
                    collectUrlReferences(id, urls, depth + 1, budget, retainedCount, retain, markExplicit)
                } else {
                    markExplicit()
                }
            }
        }
    }

    private fun sameUrl(candidate: URI, target: URI): Boolean {
        val candidateAuthority = normalizedAuthority(candidate) ?: return false
        val targetAuthority = normalizedAuthority(target) ?: return false
        return candidate.scheme.equals(target.scheme, ignoreCase = true) &&
            candidateAuthority == targetAuthority &&
            canonicalPath(candidate) == canonicalPath(target) &&
            normalizedQuery(candidate) == normalizedQuery(target)
    }

    private data class NormalizedAuthority(val host: String, val port: Int)

    private fun normalizedAuthority(uri: URI): NormalizedAuthority? {
        val rawAuthority = uri.rawAuthority ?: return null
        val authority = rawAuthority.substringAfterLast('@')
        if (authority.isEmpty()) return null
        val hostRaw: String
        val portRaw: String?
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end < 0) return null
            hostRaw = authority.substring(0, end + 1)
            portRaw = authority.substring(end + 1).removePrefix(":").takeIf { it.isNotEmpty() }
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon >= 0 && authority.indexOf(':') == colon) {
                hostRaw = authority.substring(0, colon)
                portRaw = authority.substring(colon + 1).takeIf { it.isNotEmpty() }
            } else {
                hostRaw = authority
                portRaw = null
            }
        }
        if (hostRaw.isEmpty()) return null
        val port = if (portRaw != null) {
            portRaw.toIntOrNull()?.takeIf { it in 0..65535 } ?: return null
        } else {
            when (uri.scheme?.lowercase()) {
                "http" -> 80
                "https" -> 443
                else -> -1
            }
        }
        val host = if (hostRaw.startsWith("[")) {
            hostRaw.lowercase()
        } else {
            try {
                IDN.toASCII(hostRaw, IDN.ALLOW_UNASSIGNED).lowercase()
            } catch (e: Exception) {
                return null
            }
        }
        if (host.isEmpty()) return null
        return NormalizedAuthority(host, port)
    }

    /**
     * Produces a stable percent-encoded path for comparison. Unicode and literal
     * characters are encoded consistently with existing escapes, escape hex digits
     * are normalized to uppercase, path case is preserved, and escaped separators
     * such as `%2F` remain distinct from `/`.
     */
    private fun canonicalPath(uri: URI): String {
        val rawPath = uri.rawPath.orEmpty()
        if (rawPath.isEmpty()) {
            return if (uri.scheme?.lowercase() in setOf("http", "https")) "/" else ""
        }
        val builder = StringBuilder(rawPath.length)
        var index = 0
        while (index < rawPath.length) {
            val char = rawPath[index]
            when {
                char == '%' && index + 2 < rawPath.length &&
                    rawPath[index + 1].isHexDigit() &&
                    rawPath[index + 2].isHexDigit() -> {
                    val decoded = (hexValue(rawPath[index + 1]) shl 4) or
                        hexValue(rawPath[index + 2])
                    if (decoded.isUnreservedAscii()) {
                        builder.append(decoded.toChar())
                    } else {
                        builder.append('%')
                        builder.append(rawPath[index + 1].uppercaseChar())
                        builder.append(rawPath[index + 2].uppercaseChar())
                    }
                    index += 3
                }
                char.isAsciiPathCharacter() -> {
                    builder.append(char)
                    index++
                }
                else -> {
                    val codePoint = rawPath.codePointAt(index)
                    val encoded = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                    for (byte in encoded) {
                        val value = byte.toInt() and 0xFF
                        builder.append('%')
                        builder.append(HEX_DIGITS[value ushr 4])
                        builder.append(HEX_DIGITS[value and 0x0F])
                    }
                    index += Character.charCount(codePoint)
                }
            }
        }
        return removeDotSegments(builder.toString())
    }

    private fun removeDotSegments(path: String): String {
        if (path.isEmpty()) return path
        var input = path
        val output = StringBuilder()
        while (input.isNotEmpty()) {
            when {
                input.startsWith("../") -> input = input.substring(3)
                input.startsWith("./") -> input = input.substring(2)
                input.startsWith("/./") -> input = "/" + input.substring(3)
                input == "/." -> input = "/"
                input.startsWith("/../") -> {
                    input = "/" + input.substring(4)
                    removeLastOutputSegment(output)
                }
                input == "/.." -> {
                    input = "/"
                    removeLastOutputSegment(output)
                }
                input == "." || input == ".." -> input = ""
                else -> {
                    val searchStart = if (input.startsWith("/")) 1 else 0
                    val nextSlash = input.indexOf('/', searchStart)
                    val segmentEnd = if (nextSlash == -1) input.length else nextSlash
                    output.append(input, 0, segmentEnd)
                    input = input.substring(segmentEnd)
                }
            }
        }
        return output.toString()
    }

    private fun removeLastOutputSegment(output: StringBuilder) {
        val lastSlash = output.lastIndexOf("/")
        if (lastSlash >= 0) {
            output.setLength(lastSlash)
        } else {
            output.setLength(0)
        }
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun hexValue(char: Char): Int = when (char) {
        in '0'..'9' -> char - '0'
        in 'a'..'f' -> char - 'a' + 10
        else -> char - 'A' + 10
    }

    private fun Int.isUnreservedAscii(): Boolean =
        this in 'a'.code..'z'.code || this in 'A'.code..'Z'.code || this in '0'.code..'9'.code ||
            this == '-'.code || this == '.'.code || this == '_'.code || this == '~'.code

    private fun Char.isAsciiPathCharacter(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
            this in "-._~!$&'()*+,;=:@/"

    private fun normalizedQuery(uri: URI): String {
        val query = uri.rawQuery ?: return ""
        return query.split('&')
            .map { normalizeUnreservedEscapes(it) }
            .filter { part ->
                if (part.isEmpty()) return@filter false
                val name = part.substringBefore('=').lowercase()
                name !in TRACKING_QUERY_PARAMS &&
                    TRACKING_QUERY_PREFIXES.none { prefix -> name.startsWith(prefix) }
            }
            .joinToString("&")
    }

    private fun normalizeUnreservedEscapes(raw: String): String {
        val builder = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val char = raw[index]
            if (char == '%' && index + 2 < raw.length &&
                raw[index + 1].isHexDigit() && raw[index + 2].isHexDigit()
            ) {
                val decoded = (hexValue(raw[index + 1]) shl 4) or hexValue(raw[index + 2])
                if (decoded.isUnreservedAscii()) {
                    builder.append(decoded.toChar())
                } else {
                    builder.append('%')
                    builder.append(raw[index + 1].uppercaseChar())
                    builder.append(raw[index + 2].uppercaseChar())
                }
                index += 3
            } else if (char.code > 0x7F) {
                val codePoint = raw.codePointAt(index)
                val encoded = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                for (byte in encoded) {
                    val value = byte.toInt() and 0xFF
                    builder.append('%')
                    builder.append(HEX_DIGITS[value ushr 4])
                    builder.append(HEX_DIGITS[value and 0x0F])
                }
                index += Character.charCount(codePoint)
            } else {
                builder.append(char)
                index++
            }
        }
        return builder.toString()
    }

    private fun resolveUrl(rawUrl: String, baseUrl: String): URI? {
        val trimmedRaw = rawUrl.trim()
        val trimmedBase = baseUrl.trim()
        if (trimmedRaw.length > MAX_URL_REFERENCE_LENGTH ||
            trimmedBase.length > MAX_URL_REFERENCE_LENGTH
        ) {
            return null
        }
        return try {
            val base = URI(trimmedBase)
            val resolved = when {
                trimmedRaw.startsWith("?") -> {
                    val baseWithoutQuery = trimmedBase.substringBefore('#').substringBefore('?')
                    URI(baseWithoutQuery + trimmedRaw)
                }
                trimmedRaw.startsWith("#") -> {
                    URI(trimmedBase.substringBefore('#') + trimmedRaw)
                }
                trimmedRaw.startsWith("//") -> URI("${base.scheme}:$trimmedRaw")
                trimmedRaw.startsWith("/") -> URI("${base.scheme}://${base.rawAuthority}$trimmedRaw")
                SCHEME_PREFIX.containsMatchIn(trimmedRaw) -> URI(trimmedRaw)
                else -> {
                    val basePath = base.rawPath.orEmpty()
                    val slash = basePath.lastIndexOf('/')
                    val directory = if (slash >= 0) basePath.substring(0, slash + 1) else "/"
                    URI("${base.scheme}://${base.rawAuthority}$directory$trimmedRaw")
                }
            }
            resolved.takeIf { it.toString().length <= MAX_URL_REFERENCE_LENGTH }
        } catch (e: Exception) {
            null
        }
    }

    private fun isRecipeObject(obj: JsonObject): Boolean {
        val type = obj.get("@type")
        if (type == null) return obj.has("recipeIngredient")
        return when {
            type.isJsonPrimitive && type.asJsonPrimitive.isString -> {
                val value = type.asString
                value.equals("Recipe", ignoreCase = true) ||
                    value.endsWith("/Recipe", ignoreCase = true) ||
                    value.endsWith("#Recipe", ignoreCase = true)
            }
            type.isJsonArray -> type.asJsonArray.any { entry ->
                entry.isJsonPrimitive && entry.asJsonPrimitive.isString && run {
                    val value = entry.asString
                    value.equals("Recipe", ignoreCase = true) ||
                        value.endsWith("/Recipe", ignoreCase = true) ||
                        value.endsWith("#Recipe", ignoreCase = true)
                }
            }
            else -> false
        }
    }

    private fun collectIngredientStrings(element: JsonElement, out: MutableList<String>) {
        if (out.size >= IngredientLimits.MAX_BATCH_SIZE) return
        when {
            element.isJsonArray -> {
                for (entry in element.asJsonArray) {
                    if (out.size >= IngredientLimits.MAX_BATCH_SIZE) break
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
        if (out.size >= IngredientLimits.MAX_BATCH_SIZE) return
        val rawLimit = IngredientLimits.MAX_RECIPE_LINE_LENGTH * 4
        val wasCut = rawLine.length > rawLimit
        val boundedRaw = if (wasCut) rawLine.take(rawLimit) else rawLine
        val sanitized = HtmlSanitizer.sanitize(boundedRaw)
        if (sanitized.isNotBlank()) {
            out += if (wasCut) sanitized + IngredientLimits.TRUNCATION_MARKER else sanitized
        }
    }

    internal companion object {
        private const val CALL_TIMEOUT_SECONDS = 30L
        private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        private const val MAX_JSON_LD_SCRIPTS = 20
        private const val MAX_JSON_LD_CHARS = 512 * 1024
        private const val MAX_JSON_LD_DEPTH = 12
        private const val HEX_DIGITS = "0123456789ABCDEF"
        internal const val MAX_JSON_LD_RECIPES = 10
        internal const val MAX_URL_REFERENCES_PER_RECIPE = 4
        internal const val MAX_URL_REFERENCES_TOTAL = 32
        internal const val MAX_URL_REFERENCE_LENGTH = 2048
        val TRACKING_QUERY_PARAMS = setOf("fbclid", "gclid", "igshid", "mc_cid", "mc_eid")
        val TRACKING_QUERY_PREFIXES = listOf("utm_")
    }
}
