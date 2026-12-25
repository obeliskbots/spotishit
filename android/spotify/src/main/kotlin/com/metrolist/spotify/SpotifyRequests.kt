/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.metrolist.spotify

import com.metrolist.http.HttpClient
import com.metrolist.http.HttpResponse
import com.metrolist.http.HttpStatusCode
import com.metrolist.http.SystemOrder
import com.metrolist.spotify.Spotify.SpotifyException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends the requests of [Spotify] and of the parts it consists of: catalog (GraphQL) queries and
 * the JSON services of spclient. The tokens and the host's callbacks are those set on [Spotify].
 */
internal object SpotifyRequests {
    private const val GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"

    /**
     * The longest a query waits by itself after a request limit. A server that asks for more is
     * reported at once, so that a page is not kept loading and shows what is stored.
     */
    private const val MAX_WAIT_SEC = 30L

    /** The address of the spclient services, to which a path is added. */
    const val SPCLIENT = "https://spclient.wg.spotify.com/"

    val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    /** Fails a request at once while the host does not allow network use (offline mode). */
    private val offlineGate = Interceptor { chain ->
        if (!Spotify.hooks.networkAllowed()) throw IOException("Offline mode")
        chain.proceed(chain.request())
    }

    /**
     * What every Spotify client shares: the connections, so that a server two of them ask is
     * connected to once, and the offline check.
     */
    val connections: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SystemOrder)
            .addInterceptor(offlineGate)
            .addNetworkInterceptor(DataArrival.interceptor)
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 10 })
            .build()
    }

    /** Sends every catalog query, and the spclient requests of the web player. */
    val client by lazy {
        val catalogConnections = connections.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
        HttpClient(catalogConnections) {
            header("User-Agent", randomUserAgent())
            header("app-platform", "WebPlayer")
            header("Origin", "https://open.spotify.com")
            header("Referer", "https://open.spotify.com/")
            header("Accept", "application/json")
            Spotify.hooks.configureCatalogRequest(this)
        }
    }

    private fun randomUserAgent(): String {
        val osOptions = arrayOf(
            "Windows NT 10.0; Win64; x64",
            "Macintosh; Intel Mac OS X 10_15_7",
            "X11; Linux x86_64",
        )
        val chromeBase = 140
        val chromeMajor = chromeBase - (0..4).random()
        val chromePatch = (0..499).random()
        val os = osOptions.random()
        return "Mozilla/5.0 ($os) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$chromeMajor.0.$chromePatch.0 Safari/537.36"
    }

    /**
     * The answer of [request], or its failure. When the coroutine that asked was cancelled there is
     * nobody left to answer: the cancellation goes on then, so that it is not taken for a failure of
     * the service and remembered or shown as one.
     */
    suspend inline fun <T> answer(request: () -> T): Result<T> =
        runCatching(request).onFailure { currentCoroutineContext().ensureActive() }

    /** Tells the host's logger, when there is one. */
    fun log(level: String, message: String) {
        Spotify.logger?.invoke(level, message)
    }

    /** The account's own token, or for a query that anybody may send, the anonymous one. */
    fun resolveToken(allowPublicToken: Boolean): String? =
        Spotify.accessToken?.takeIf { it.isNotBlank() }
            ?: if (allowPublicToken) Spotify.publicAccessToken?.takeIf { it.isNotBlank() } else null

    /** The account's own token; throws when nobody is signed in. */
    fun accountToken(): String = Spotify.accessToken ?: throw SpotifyException(401, "Not authenticated")

    /**
     * Sends a catalog (GraphQL) query through [SpotifyHooks.catalogQuery]. The default hook sends
     * the request directly through [graphqlPostUncached].
     */
    suspend fun graphqlPost(
        operationName: String,
        variables: JsonObject = buildJsonObject {},
        allowPublicToken: Boolean = false,
    ): JsonObject =
        Spotify.hooks.catalogQuery(operationName, variables) {
            graphqlPostUncached(operationName, variables, allowPublicToken)
        }

    /** The `data` of a catalog query's answer. */
    suspend fun queryData(
        operationName: String,
        variables: JsonObject = buildJsonObject {},
        allowPublicToken: Boolean = false,
    ): JsonObject? = graphqlPost(operationName, variables, allowPublicToken).obj("data")

    /** The failure of a query whose answer does not have the expected parts. */
    fun invalidAnswer(operationName: String) = SpotifyException(500, "Invalid $operationName response", incomplete = true)

    /**
     * How many entries the list that [page] is a part of has. A server in trouble can answer with
     * a page without that number, or with one that has no entries although the list goes on after
     * [offset]. Such an answer fails, because the list would look empty or complete otherwise.
     */
    fun totalOf(page: JsonObject, offset: Int, operationName: String): Int {
        val total = page.int("totalCount") ?: throw invalidAnswer(operationName)
        if (offset < total && page.arr("items").isNullOrEmpty()) throw invalidAnswer(operationName)
        return total
    }

    /** Sends a catalog (GraphQL) query by its registered hash, with retries. */
    private suspend fun graphqlPostUncached(
        operationName: String,
        variables: JsonObject,
        allowPublicToken: Boolean = false,
    ): JsonObject {
        val token =
            resolveToken(allowPublicToken) ?: throw SpotifyException(401, "Not authenticated").also {
                log("E", "GQL $operationName — no token")
            }

        val body = buildGqlBody(operationName, SpotifyHashProvider.getHash(operationName), variables)
        val result = executeGqlWithRetries(operationName, token, body)
        if (result.isPersistedQueryNotFound) {
            log("E", "GQL $operationName hash rejected")
            throw SpotifyException(412, "PersistedQueryNotFound for $operationName — hash may have rotated")
        }
        return result.json!!
    }

    private fun buildGqlBody(
        operationName: String,
        sha256Hash: String,
        variables: JsonObject,
    ): JsonObject =
        buildJsonObject {
            put("variables", variables)
            put("operationName", operationName)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", sha256Hash)
                }
            }
        }

    private class GqlResult(
        val json: JsonObject?,
        val isPersistedQueryNotFound: Boolean,
    )

    private suspend fun executeGqlWithRetries(
        operationName: String,
        token: String,
        body: JsonObject,
    ): GqlResult {
        val maxRetries = 3
        for (attempt in 0 until maxRetries) {
            log(
                "D",
                "GQL POST $operationName" +
                    if (attempt > 0) " [retry $attempt]" else "",
            )

            val response =
                client.post(GQL_URL) {
                    header("Authorization", "Bearer $token")
                    setJson(body.toString())
                }

            log("D", "GQL POST $operationName -> ${response.status.value}")
            Spotify.hooks.recordNetworkRequest("gql", operationName, response.status.value)

            if (response.status == HttpStatusCode.Unauthorized) {
                throw SpotifyException(401, "Token expired or invalid")
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull() ?: (2L * (attempt + 1))
                if (attempt < maxRetries - 1 && retryAfter <= MAX_WAIT_SEC) {
                    log("W", "GQL $operationName -> 429, waiting ${retryAfter}s (attempt ${attempt + 1}/$maxRetries)")
                    delay(retryAfter * 1000)
                    continue
                }
                throw SpotifyException(429, "Rate limited", retryAfterSec = retryAfter)
            }
            if (response.status == HttpStatusCode.PreconditionFailed) {
                return GqlResult(json = null, isPersistedQueryNotFound = true)
            }
            if (response.status.value !in 200..299) {
                val bodyText = response.bodyAsText()
                log("E", "GQL $operationName FAILED: ${response.status.value} — ${bodyText.take(200)}")
                throw SpotifyException(response.status.value, "GraphQL error ${response.status.value}: $bodyText")
            }

            val responseJson = AnswerReader.read(response.readRawBytes()).jsonObject

            val errors = responseJson.arr("errors")
            if (errors != null && errors.isNotEmpty()) {
                val errorMsg = (errors[0] as? JsonObject)?.str("message") ?: "Unknown GraphQL error"
                if (errorMsg.contains("PersistedQueryNotFound", ignoreCase = true)) {
                    return GqlResult(json = null, isPersistedQueryNotFound = true)
                }
                log("E", "GQL $operationName returned error: $errorMsg")
                throw SpotifyException(400, "GraphQL: $errorMsg", graphQlError = true)
            }

            return GqlResult(json = responseJson, isPersistedQueryNotFound = false)
        }

        throw SpotifyException(429, "Rate limited after $maxRetries retries")
    }

    /**
     * Asks an spclient service for JSON and returns its text; any answer but success is thrown.
     * [category] and [subject] name the request in the network record.
     */
    suspend fun spclientJson(path: String, token: String, category: String, subject: String): String {
        val response = client.get(SPCLIENT + path) {
            header("Authorization", "Bearer $token")
        }
        Spotify.hooks.recordNetworkRequest(category, subject, response.status.value)
        if (response.status.value !in 200..299) {
            log("W", "$category($subject) HTTP ${response.status.value}")
            throw SpotifyException(response.status.value, "$category HTTP ${response.status.value}")
        }
        return response.bodyAsText()
    }

    /** Asks [url] for JSON. The answer is returned whatever its status is. */
    suspend fun getJson(url: String, token: String): HttpResponse =
        client.get(url) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
        }

    /** Sends [body] to [url]. The answer is returned whatever its status is. */
    suspend fun postJson(url: String, token: String, body: JsonObject): HttpResponse =
        client.post(url) {
            header("Authorization", "Bearer $token")
            setJson(body.toString())
        }

    /** Runs [read]; null when the service answers that it has nothing (HTTP 404). */
    inline fun nullWhenMissing(read: () -> String): String? =
        try {
            read()
        } catch (e: SpotifyException) {
            if (e.statusCode == 404) null else throw e
        }

    /** Notes [response] in the network record; an answer other than success is thrown, named by [what]. */
    fun checked(response: HttpResponse, category: String, subject: String, what: String): HttpResponse {
        Spotify.hooks.recordNetworkRequest(category, subject, response.status.value)
        if (!response.succeeded) throw SpotifyException(response.status.value, "$what HTTP ${response.status.value}")
        return response
    }

    val HttpResponse.succeeded: Boolean get() = status.value in 200..299

    /** The text field [key] of a JSON answer; null when it is missing or the answer is not JSON. */
    fun textField(answer: String, key: String): String? =
        runCatching { json.parseToJsonElement(answer).jsonObject.str(key) }.getOrNull()

    /** Reads a JSON answer whose top is an object. */
    fun readObject(answer: String): JsonObject = json.parseToJsonElement(answer).jsonObject
}
