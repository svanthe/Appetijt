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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.TlsVersion
import okhttp3.logging.HttpLoggingInterceptor
import org.jsoup.Jsoup
import timber.log.Timber
import java.io.IOException
import java.io.InterruptedIOException
import java.net.IDN
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class RecipeScraper(
    customConnectionSpecs: List<ConnectionSpec>? = null,
    private val scrapeDelayMs: Long = 0L,
    private val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS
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
        .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // High-quality Android Mobile User Agent
    private val userAgent = "Mozilla/5.0 (Linux; Android 13; SM-S901B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"

    suspend fun scrape(url: String): WorkResult<Recipe> = withContext(Dispatchers.IO) {
        val requestUrl = url.trim()
        Timber.d("Starting scrape for URL: $requestUrl")
        try {
            if (!isScrapableUrl(requestUrl)) {
                Timber.e("Invalid URL format: $requestUrl")
                return@withContext WorkResult.Failure(
                    code = ErrorCodes.INVALID_URL,
                    message = "Invalid link format. Please provide a valid website URL."
                )
            }

            if (scrapeDelayMs > 0) {
                delay(scrapeDelayMs)
            }

            val request = Request.Builder()
                .url(requestUrl)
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
                val finalUrl = resp.request.url.toString()

                if (resp.isSuccessful) {
                    val doc = Jsoup.parse(html, finalUrl)
                    val recipe = parseDocument(requestUrl, doc, finalUrl)
                    return@withContext WorkResult.Success(recipe)
                } else {
                    // Even if unsuccessful (404/403), try to parse the HTML for Meta tags
                    // as some sites (like XTRA) return metadata in the body of an error page
                    if (html.isNotBlank()) {
                        val doc = Jsoup.parse(html, finalUrl)
                        val recipe = parseDocument(requestUrl, doc, finalUrl)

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
        } catch (e: UnknownHostException) {
            Timber.e("Host not found: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.NETWORK_ERROR,
                message = "Could not find the website. Please check your internet connection.",
                cause = e
            )
        } catch (e: SocketTimeoutException) {
            Timber.e("Timeout: ${e.message}")
            WorkResult.Failure(
                code = ErrorCodes.NETWORK_ERROR,
                message = "The website took too long to respond. It might be down or very slow.",
                cause = e
            )
        } catch (e: InterruptedIOException) {
            Timber.e("Call timeout: ${e.message}")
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
        val state = TraversalState(MAX_JSON_LD_NODES)
        val scripts = doc.select("script[type=application/ld+json]")
        val scriptsTruncated = scripts.size > MAX_JSON_LD_SCRIPTS
        for (script in scripts.take(MAX_JSON_LD_SCRIPTS)) {
            if (state.budgetExhausted) break
            val rawJson = script.data()
            if (rawJson.isBlank() || rawJson.length > MAX_JSON_LD_CHARS) continue
            val parsed = try {
                JsonParser.parseString(rawJson)
            } catch (e: Exception) {
                Timber.d(e, "Ignoring invalid recipe JSON-LD")
                continue
            }
            collectRecipeObjects(parsed, 0, recipes, state)
        }
        val baseUrl = effectiveBaseUrl(doc, documentUrl)
        val canonicalUrl = canonicalUrl(doc, baseUrl)
        val targetTiers = listOf(
            listOfNotNull(canonicalUrl),
            listOf(documentUrl),
            listOf(requestedUrl)
        ).map { tier ->
            tier.mapNotNull { resolveUrl(it, baseUrl) }.distinct()
        }
        // Product decision: skipped malformed/oversized scripts are treated as unusable and
        // do not disable the URL-less fallback; node, depth, and script-cap truncation fail closed.
        val allowUrlLessFallback = !scriptsTruncated && !state.budgetExhausted && !state.depthTruncated
        val referenceBudget = ReferenceBudget()
        val recipe = selectRecipe(recipes, baseUrl, targetTiers, allowUrlLessFallback, referenceBudget) ?: return emptyList()
        return ingredientLines(recipe)
    }

    private fun effectiveBaseUrl(doc: org.jsoup.nodes.Document, documentUrl: String): String {
        val baseHref = doc.selectFirst("base[href]")?.attr("href")?.trim()
        if (!baseHref.isNullOrEmpty()) {
            val resolved = resolveUrl(baseHref, documentUrl)
            if (resolved != null && isUsableHttpUrl(resolved)) return resolved.toString()
        }
        return documentUrl
    }

    private fun isUsableHttpUrl(uri: URI): Boolean {
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    private fun canonicalUrl(doc: org.jsoup.nodes.Document, baseUrl: String): String? {
        for (link in doc.select("link[rel]")) {
            val rels = link.attr("rel").split(Regex("\\s+"))
            if (rels.none { it.equals("canonical", ignoreCase = true) }) continue
            val href = link.attr("href").trim()
            if (href.isEmpty()) continue
            resolveUrl(href, baseUrl)?.let { return it.toString() }
        }
        return null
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
        out: MutableList<JsonObject>,
        state: TraversalState
    ) {
        if (element == null) return
        if (depth > MAX_JSON_LD_DEPTH) {
            state.depthTruncated = true
            return
        }
        if (!state.tryConsume()) return
        when (element) {
            is JsonArray -> {
                for (child in element) {
                    if (state.budgetExhausted) break
                    collectRecipeObjects(child, depth + 1, out, state)
                }
            }
            is JsonObject -> {
                if (isRecipeObject(element)) {
                    out += element
                }
                for ((_, value) in element.entrySet()) {
                    if (state.budgetExhausted) break
                    collectRecipeObjects(value, depth + 1, out, state)
                }
            }
            else -> Unit
        }
    }

    private fun selectRecipe(
        recipes: List<JsonObject>,
        baseUrl: String,
        targetTiers: List<List<URI>>,
        allowUrlLessFallback: Boolean,
        referenceBudget: ReferenceBudget
    ): JsonObject? {
        if (recipes.isEmpty()) return null
        val candidates = recipes.map { recipe -> recipe to recipeReferences(recipe, referenceBudget) }
        for (targets in targetTiers) {
            if (targets.isEmpty()) continue
            val matching = candidates.filter { (_, references) ->
                references.matchCandidates.any { candidateUrl ->
                    val candidate = resolveUrl(candidateUrl, baseUrl) ?: return@any false
                    targets.any { target -> sameUrl(candidate, target) }
                }
            }
            matching.firstOrNull { (recipe, _) -> ingredientLines(recipe).isNotEmpty() }?.let { return it.first }
            matching.firstOrNull()?.let { return it.first }
        }
        if (allowUrlLessFallback && !referenceBudget.blocksUrlLessFallback && candidates.size == 1) {
            val (recipe, references) = candidates.single()
            if (!references.hasExplicitReference) return recipe
        }
        return null
    }

    private class ReferenceBudget {
        private var remainingStrings = MAX_REFERENCE_STRINGS
        private var remainingChars = MAX_REFERENCE_CHARS
        private var remainingNodes = MAX_REFERENCE_NODES

        var exhausted: Boolean = false
            private set
        var depthTruncated: Boolean = false
            private set

        val blocksUrlLessFallback: Boolean
            get() = exhausted || depthTruncated

        fun markDepthTruncated() {
            depthTruncated = true
        }

        fun tryConsumeNode(): Boolean {
            if (exhausted) return false
            if (remainingNodes <= 0) {
                exhausted = true
                return false
            }
            remainingNodes--
            return true
        }

        fun tryAddReference(raw: String): Boolean {
            if (exhausted) return false
            if (remainingStrings <= 0 || raw.length > remainingChars) {
                exhausted = true
                return false
            }
            remainingStrings--
            remainingChars -= raw.length
            return true
        }
    }

    private data class RecipeReferences(
        val urlReferences: List<String>,
        val mainEntityReferences: List<String>,
        val idReferences: List<String>,
        val hasExplicitUrl: Boolean,
        val hasExplicitMainEntity: Boolean
    ) {
        val matchCandidates: List<String>
            get() = when {
                hasExplicitUrl -> urlReferences
                hasExplicitMainEntity -> mainEntityReferences
                else -> idReferences
            }

        val hasExplicitReference: Boolean
            get() = hasExplicitUrl || hasExplicitMainEntity || idReferences.isNotEmpty()
    }

    private fun recipeReferences(recipe: JsonObject, budget: ReferenceBudget): RecipeReferences {
        val urlReferences = mutableListOf<String>()
        val hasExplicitUrl = collectReferenceStrings(
            recipe.get("url"),
            urlReferences,
            0,
            requireUrlLike = false,
            requireUrlLikeForObjectIds = false,
            budget = budget
        )
        val mainEntityReferences = mutableListOf<String>()
        val hasExplicitMainEntity = !hasExplicitUrl && collectReferenceStrings(
            recipe.get("mainEntityOfPage"),
            mainEntityReferences,
            0,
            requireUrlLike = false,
            requireUrlLikeForObjectIds = true,
            budget = budget
        )
        val idReferences = mutableListOf<String>()
        if (!hasExplicitUrl && !hasExplicitMainEntity) {
            collectReferenceStrings(
                recipe.get("@id"),
                idReferences,
                0,
                requireUrlLike = true,
                requireUrlLikeForObjectIds = true,
                budget = budget
            )
        }
        return RecipeReferences(
            urlReferences = urlReferences,
            mainEntityReferences = mainEntityReferences,
            idReferences = idReferences,
            hasExplicitUrl = hasExplicitUrl,
            hasExplicitMainEntity = hasExplicitMainEntity
        )
    }

    private fun collectReferenceStrings(
        element: JsonElement?,
        out: MutableList<String>,
        depth: Int,
        requireUrlLike: Boolean,
        requireUrlLikeForObjectIds: Boolean,
        budget: ReferenceBudget
    ): Boolean {
        if (element == null || element.isJsonNull) return false
        if (depth > MAX_JSON_LD_DEPTH) {
            budget.markDepthTruncated()
            return false
        }
        if (!budget.tryConsumeNode()) return false
        return when {
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                val raw = element.asString.trim()
                if (raw.isEmpty() || raw.startsWith("_:")) return false
                if (requireUrlLike && !isUrlLikeId(raw)) return false
                if (!budget.tryAddReference(raw)) return false
                out += raw
                true
            }
            element.isJsonArray -> {
                var present = false
                for (entry in element.asJsonArray) {
                    if (budget.exhausted) break
                    if (
                        collectReferenceStrings(
                            entry,
                            out,
                            depth + 1,
                            requireUrlLike,
                            requireUrlLikeForObjectIds,
                            budget
                        )
                    ) {
                        present = true
                    }
                }
                present
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                var found = false
                val id = obj.get("@id")
                if (id != null && !budget.exhausted) {
                    found = collectReferenceStrings(
                        id,
                        out,
                        depth + 1,
                        requireUrlLike || requireUrlLikeForObjectIds,
                        requireUrlLikeForObjectIds,
                        budget
                    )
                }
                val nestedUrl = obj.get("url")
                if (nestedUrl != null && !nestedUrl.isJsonNull && !budget.exhausted) {
                    if (
                        collectReferenceStrings(
                            nestedUrl,
                            out,
                            depth + 1,
                            requireUrlLike,
                            requireUrlLikeForObjectIds,
                            budget
                        )
                    ) {
                        found = true
                    }
                }
                found
            }
            else -> false
        }
    }

    // Product heuristic: JSON-LD treats any relative IRI as a node identifier, but many
    // sites use opaque GUIDs or bare slugs as @id. Only web-URL-like values participate
    // in matching; opaque identifiers are ignored so single-recipe pages can still fall back.
    private fun isUrlLikeId(raw: String): Boolean =
        raw.startsWith("#") ||
            raw.startsWith("?") ||
            raw.contains('/') ||
            raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)

    private fun resolveUrl(rawUrl: String, baseUrl: String): URI? =
        try {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                null
            } else if (trimmed.startsWith("?")) {
                val baseWithoutFragment = baseUrl.trim().substringBefore('#')
                val baseWithoutQuery = baseWithoutFragment.substringBefore('?')
                URI(baseWithoutQuery + trimmed)
            } else {
                URI(baseUrl.trim()).resolve(trimmed)
            }
        } catch (e: Exception) {
            null
        }

    private fun sameUrl(candidate: URI, target: URI): Boolean {
        val candidateScheme = candidate.scheme?.lowercase(Locale.ROOT) ?: return false
        val targetScheme = target.scheme?.lowercase(Locale.ROOT) ?: return false
        if (candidateScheme != targetScheme) return false
        val candidateAuthority = normalizedAuthority(candidate, candidateScheme) ?: return false
        val targetAuthority = normalizedAuthority(target, targetScheme) ?: return false
        if (candidateAuthority != targetAuthority) return false
        if (canonicalPath(candidate.rawPath) != canonicalPath(target.rawPath)) return false
        return normalizedQuery(candidate) == normalizedQuery(target)
    }

    private fun normalizedAuthority(uri: URI, scheme: String): Pair<String, Int>? {
        val parsedHost = uri.host
        val rawHost: String
        val rawPort: Int
        if (!parsedHost.isNullOrBlank()) {
            rawHost = parsedHost
            rawPort = uri.port
        } else {
            val authority = uri.rawAuthority ?: return null
            val hostPort = authority.substringAfterLast('@')
            if (hostPort.startsWith("[")) {
                val end = hostPort.indexOf(']')
                if (end < 0) return null
                rawHost = hostPort.substring(0, end + 1)
                val rest = hostPort.substring(end + 1)
                rawPort = if (rest.startsWith(":")) {
                    rest.substring(1).toIntOrNull() ?: return null
                } else {
                    -1
                }
            } else {
                val colon = hostPort.lastIndexOf(':')
                if (colon >= 0 && colon < hostPort.length - 1 && hostPort.substring(colon + 1).all { it.isDigit() }) {
                    rawHost = hostPort.substring(0, colon)
                    rawPort = hostPort.substring(colon + 1).toIntOrNull() ?: return null
                } else {
                    rawHost = hostPort
                    rawPort = -1
                }
            }
        }
        val host = normalizedHost(rawHost) ?: return null
        val port = if (rawPort != -1) {
            rawPort
        } else {
            when (scheme) {
                "http" -> 80
                "https" -> 443
                else -> -1
            }
        }
        return host to port
    }

    private fun normalizedHost(rawHost: String): String? {
        val trimmed = rawHost.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val normalized = Normalizer.normalize(trimmed, Normalizer.Form.NFC)
            val ascii = if (normalized.startsWith("[")) {
                normalized
            } else {
                IDN.toASCII(normalized, IDN.ALLOW_UNASSIGNED)
            }
            ascii.lowercase(Locale.ROOT)
        } catch (e: Exception) {
            null
        }
    }

    private fun canonicalPath(rawPath: String?): String {
        val normalized = normalizePercentEncoding(rawPath ?: "")
        val withoutDotSegments = removeDotSegments(normalized)
        return if (withoutDotSegments.isEmpty()) "/" else withoutDotSegments
    }

    private fun normalizePercentEncoding(value: String): String {
        if (value.isEmpty()) return value
        val nfc = Normalizer.normalize(value, Normalizer.Form.NFC)
        val out = StringBuilder(nfc.length)
        var i = 0
        while (i < nfc.length) {
            val c = nfc[i]
            if (c == '%' && i + 2 < nfc.length) {
                val hi = hexValue(nfc[i + 1])
                val lo = hexValue(nfc[i + 2])
                if (hi >= 0 && lo >= 0) {
                    val byte = (hi shl 4) or lo
                    if (byte < 128 && isUnreserved(byte.toChar())) {
                        out.append(byte.toChar())
                    } else {
                        out.append('%')
                        out.append(HEX_DIGITS[hi])
                        out.append(HEX_DIGITS[lo])
                    }
                    i += 3
                    continue
                }
            }
            val codePoint = nfc.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            if (codePoint in 0x21..0x7E) {
                out.append(c)
            } else {
                val bytes = nfc.substring(i, i + charCount).toByteArray(Charsets.UTF_8)
                for (byte in bytes) {
                    val byteValue = byte.toInt() and 0xFF
                    out.append('%')
                    out.append(HEX_DIGITS[byteValue ushr 4])
                    out.append(HEX_DIGITS[byteValue and 0x0F])
                }
            }
            i += charCount
        }
        return out.toString()
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun isUnreserved(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~'

    private fun removeDotSegments(path: String): String {
        if (path.isEmpty()) return path
        val leadingSlash = path.startsWith("/")
        val segments = mutableListOf<String>()
        var start = if (leadingSlash) 1 else 0
        while (start <= path.length) {
            val slash = path.indexOf('/', start)
            val end = if (slash == -1) path.length else slash
            when (val segment = path.substring(start, end)) {
                "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(segment)
            }
            if (slash == -1) break
            start = slash + 1
        }
        val result = buildString {
            if (leadingSlash) append('/')
            append(segments.joinToString("/"))
        }
        return if ((path.endsWith("/.") || path.endsWith("/..")) && segments.isNotEmpty()) {
            "$result/"
        } else {
            result
        }
    }

    private fun normalizedQuery(uri: URI): String {
        val query = uri.rawQuery ?: return ""
        return query.split('&')
            .filter { it.isNotEmpty() }
            .filterNot { part ->
                val name = part.substringBefore('=').lowercase(Locale.ROOT)
                name in TRACKING_QUERY_PARAMS || TRACKING_QUERY_PREFIXES.any { name.startsWith(it) }
            }
            .joinToString("&") { part -> normalizePercentEncoding(part) }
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

    private class TraversalState(private var remaining: Int) {
        var budgetExhausted: Boolean = false
            private set
        var depthTruncated: Boolean = false

        fun tryConsume(): Boolean {
            if (remaining <= 0) {
                budgetExhausted = true
                return false
            }
            remaining--
            return true
        }
    }

    internal companion object {
        const val MAX_JSON_LD_SCRIPTS = 20
        const val MAX_JSON_LD_CHARS = 512 * 1024
        const val MAX_JSON_LD_DEPTH = 12
        const val MAX_JSON_LD_NODES = 1000
        const val DEFAULT_CALL_TIMEOUT_MS = 30_000L
        const val MAX_REFERENCE_STRINGS = 64
        const val MAX_REFERENCE_CHARS = 16 * 1024
        const val MAX_REFERENCE_NODES = 256
        private const val HEX_DIGITS = "0123456789ABCDEF"

        internal fun isScrapableUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val parsed = trimmed.toHttpUrlOrNull() ?: return false
            return parsed.scheme == "http" || parsed.scheme == "https"
        }

        val TRACKING_QUERY_PARAMS = setOf("fbclid", "gclid", "igshid", "mc_cid", "mc_eid")
        val TRACKING_QUERY_PREFIXES = listOf("utm_")
    }
}
