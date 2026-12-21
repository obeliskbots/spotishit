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

import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyAudioAnalysis
import com.metrolist.spotify.models.SpotifyCopyright
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistOwner
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifyPlaylistTracksRef
import com.metrolist.spotify.models.SpotifyPodcastSearchResult
import com.metrolist.spotify.models.SpotifyRecommendations
import com.metrolist.spotify.models.SpotifySavedTrack
import com.metrolist.spotify.models.SpotifySearchResult
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.metrolist.spotify.models.SpotifyUser
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Spotify API client that uses the internal GraphQL API (api-partner.spotify.com)
 * for most operations, falling back to the public REST API (api.spotify.com/v1/)
 * only for endpoints without a GraphQL equivalent (top tracks/artists,
 * recommendations, related artists).
 *
 * GraphQL persisted-query hashes sourced from:
 * https://github.com/sonic-liberation/hetu_spotify_gql_client
 */
object Spotify {
    /**
     * Host callbacks. The application installs its implementation at startup. Until then the
     * defaults in [SpotifyHooks] apply.
     */
    @Volatile
    var hooks: SpotifyHooks = SpotifyHooks.None

    /**
     * The primary access token. Assigning a value calls [SpotifyHooks.accessTokenChanged].
     */
    @Volatile
    var accessToken: String? = null
        set(value) {
            field = value
            hooks.accessTokenChanged()
        }

    /**
     * Anonymous web-player token used only for read-only public catalog queries
     * when [accessToken] is unavailable. Assigning this token does not notify
     * [SpotifyHooks.accessTokenChanged].
     */
    @Volatile
    var publicAccessToken: String? = null

    private fun resolveToken(allowPublicToken: Boolean): String? =
        accessToken?.takeIf { it.isNotBlank() }
            ?: if (allowPublicToken) publicAccessToken?.takeIf { it.isNotBlank() } else null

    private const val GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"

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

    private val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    /** Fails a request at once while the host does not allow network use (offline mode). */
    private val offlineGate = okhttp3.Interceptor { chain ->
        if (!hooks.networkAllowed()) throw java.io.IOException("Offline mode")
        chain.proceed(chain.request())
    }

    private val restClient by lazy {
        HttpClient(OkHttp) {
            engine { addInterceptor(offlineGate) }
            install(ContentNegotiation) {
                json(json)
            }
            defaultRequest {
                url("https://api.spotify.com/v1/")
                header("User-Agent", randomUserAgent())
                header("app-platform", "WebPlayer")
                header("Origin", "https://open.spotify.com")
                header("Referer", "https://open.spotify.com/")
            }
            expectSuccess = false
        }
    }

    private val gqlClient by lazy {
        HttpClient(OkHttp) {
            engine {
                addInterceptor(offlineGate)
                config {
                    connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    writeTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            defaultRequest {
                header("User-Agent", randomUserAgent())
                header("app-platform", "WebPlayer")
                header("Origin", "https://open.spotify.com")
                header("Referer", "https://open.spotify.com/")
                header("Accept", "application/json")
                hooks.configureCatalogRequest(this)
            }
            expectSuccess = false
        }
    }

    /**
     * A failed request. [graphQlError] is set when the server answered with success but the
     * GraphQL answer reported an error; [statusCode] is then 400 and does not come from the server.
     */
    class SpotifyException(
        val statusCode: Int,
        override val message: String,
        val retryAfterSec: Long = 0,
        val graphQlError: Boolean = false,
    ) : Exception(message)

    @Volatile
    var logger: ((level: String, message: String) -> Unit)? = null

    private fun log(
        level: String,
        message: String,
    ) {
        logger?.invoke(level, message)
    }

    // ── JSON navigation helpers ──────────────────────────────────────────

    private fun JsonObject.obj(key: String): JsonObject? =
        try {
            this[key]?.takeIf { it !is JsonNull }?.jsonObject
        } catch (_: Exception) {
            null
        }

    private fun JsonObject.str(key: String): String? =
        try {
            this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        }

    private fun JsonObject.int(key: String): Int? =
        try {
            this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull
        } catch (_: Exception) {
            null
        }

    private fun JsonObject.bool(key: String): Boolean? =
        try {
            this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull
        } catch (_: Exception) {
            null
        }

    private fun JsonObject.arr(key: String): JsonArray? =
        try {
            this[key]?.takeIf { it !is JsonNull }?.jsonArray
        } catch (_: Exception) {
            null
        }

    // ── GraphQL core ─────────────────────────────────────────────────────

    /**
     * Callback invoked when a GQL hash is rejected (PersistedQueryNotFound).
     * The app module sets this to trigger a remote hash refresh.
     */
    @Volatile
    var onHashExpired: ((operationName: String) -> Unit)? = null

    /**
     * Sends a catalog (GraphQL) query through [SpotifyHooks.catalogQuery]. The default hook sends
     * the request directly through [graphqlPostUncached].
     */
    private suspend fun graphqlPost(
        operationName: String,
        variables: JsonObject = buildJsonObject {},
        allowPublicToken: Boolean = false,
    ): JsonObject =
        hooks.catalogQuery(operationName, variables) {
            graphqlPostUncached(operationName, variables, allowPublicToken)
        }

    /** Sends a catalog (GraphQL) query with persisted-query hash negotiation and retries. */
    private suspend fun graphqlPostUncached(
        operationName: String,
        variables: JsonObject,
        allowPublicToken: Boolean = false,
    ): JsonObject {
        val token =
            resolveToken(allowPublicToken) ?: throw SpotifyException(401, "Not authenticated").also {
                log("E", "GQL $operationName — no token")
            }

        val primaryHash = SpotifyHashProvider.getHash(operationName)
        val hashCandidates = buildList {
            add(primaryHash)
            SpotifyHashProvider.getPreviousHash(operationName)?.let { prev ->
                if (prev != primaryHash) add(prev)
            }
        }

        for ((hashIdx, sha256Hash) in hashCandidates.withIndex()) {
            val body = buildGqlBody(operationName, sha256Hash, variables)
            val result = executeGqlWithRetries(operationName, token, body)

            if (result.isPersistedQueryNotFound) {
                if (hashIdx < hashCandidates.lastIndex) {
                    log("W", "GQL $operationName hash rejected, trying previous_hash")
                    continue
                }
                log("E", "GQL $operationName all known hashes rejected, triggering remote refresh")
                onHashExpired?.invoke(operationName)
                throw SpotifyException(412, "PersistedQueryNotFound for $operationName — hash may have rotated")
            }

            return result.json!!
        }

        throw SpotifyException(412, "No valid hash found for $operationName")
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
                gqlClient.post(GQL_URL) {
                    header("Authorization", "Bearer $token")
                    setBody(
                        TextContent(
                            body.toString(),
                            ContentType.Application.Json.withParameter("charset", "UTF-8"),
                        ),
                    )
                }

            log("D", "GQL POST $operationName -> ${response.status.value}")
            hooks.recordNetworkRequest("gql", operationName, response.status.value)

            if (response.status == HttpStatusCode.Unauthorized) {
                throw SpotifyException(401, "Token expired or invalid")
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull() ?: (2L * (attempt + 1))
                if (attempt < maxRetries - 1) {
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

            val responseJson = json.parseToJsonElement(response.bodyAsText()).jsonObject

            val errors = responseJson.arr("errors")
            if (errors != null && errors.isNotEmpty()) {
                val errorMsg = errors[0].jsonObject.str("message") ?: "Unknown GraphQL error"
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

    // ── REST core (fallback for endpoints without GQL equivalent) ────────

    private val restCooldown = java.util.concurrent.atomic.AtomicLong()

    private suspend inline fun <reified T> authenticatedGet(
        endpoint: String,
        failFastOn429: Boolean = false,
        allowPublicToken: Boolean = false,
        crossinline block: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {},
    ): T {
        val token =
            resolveToken(allowPublicToken) ?: throw SpotifyException(401, "Not authenticated").also {
                log("E", "REST $endpoint — no token")
            }

        val maxRetries = if (failFastOn429) 1 else 3
        val maxRetryDelaySec = 3L
        for (attempt in 0 until maxRetries) {
            while (true) {
                val until = restCooldown.get()
                if (until == 0L) break
                val remainingMs = (until - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0L) break
                val remainingSec = (remainingMs + 999L) / 1_000L
                if (failFastOn429 || remainingSec > maxRetryDelaySec) {
                    throw SpotifyException(429, "Rate limited", retryAfterSec = remainingSec)
                }
                delay(remainingMs)
            }
            log(
                "D",
                "REST GET $endpoint" +
                    if (attempt > 0) " [retry $attempt]" else "",
            )
            val response =
                restClient.get(endpoint) {
                    header("Authorization", "Bearer $token")
                    block()
                }
            log("D", "REST GET $endpoint -> ${response.status.value}")
            hooks.recordNetworkRequest(
                if (endpoint.startsWith("audio-analysis")) "audio_analysis" else "rest",
                endpoint,
                response.status.value,
            )

            if (response.status == HttpStatusCode.Unauthorized) {
                throw SpotifyException(401, "Token expired or invalid")
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull() ?: (2L * (attempt + 1))
                val deadline = System.nanoTime() + retryAfter.coerceIn(1L, 86_400L) * 1_000_000_000L
                restCooldown.updateAndGet { current -> if (current == 0L) deadline else maxOf(current, deadline) }
                if (failFastOn429 || retryAfter > maxRetryDelaySec) {
                    log("W", "REST $endpoint -> 429, failing fast (retryAfter=${retryAfter}s)")
                    throw SpotifyException(429, "Rate limited", retryAfterSec = retryAfter)
                }
                if (attempt < maxRetries - 1) {
                    log("W", "REST $endpoint -> 429, waiting ${retryAfter}s (attempt ${attempt + 1}/$maxRetries)")
                    delay(retryAfter * 1000)
                    continue
                }
                throw SpotifyException(429, "Rate limited", retryAfterSec = retryAfter)
            }
            if (response.status.value !in 200..299) {
                val bodyText = response.bodyAsText()
                log("E", "REST $endpoint FAILED: ${response.status.value} — ${bodyText.take(200)}")
                throw SpotifyException(response.status.value, "Spotify API error ${response.status.value}: $bodyText")
            }
            return response.body()
        }

        throw SpotifyException(429, "Rate limited after $maxRetries retries")
    }

    // ── GQL response converters ──────────────────────────────────────────

    private fun parseGqlImage(source: JsonObject): SpotifyImage? {
        val url = source.str("url") ?: return null
        return SpotifyImage(url = url, height = source.int("height"), width = source.int("width"))
    }

    private fun parseGqlImages(sources: JsonArray?): List<SpotifyImage> =
        sources?.mapNotNull { parseGqlImage(it.jsonObject) } ?: emptyList()

    private fun parseGqlSimpleArtist(artistObj: JsonObject): SpotifySimpleArtist? {
        val uri = artistObj.str("uri") ?: return null
        return SpotifySimpleArtist(
            id = uri.substringAfterLast(":"),
            name = artistObj.obj("profile")?.str("name") ?: "",
            uri = uri,
        )
    }

    /**
     * Parses the common track data structure shared across multiple GQL
     * operations (fetchPlaylist, fetchLibraryTracks, queryArtistOverview, etc.).
     *
     * @param albumOverride When non-null, used instead of the `albumOfTrack`
     *   field (needed for album-track responses where no albumOfTrack is present).
     * @param uriOverride When non-null, used as the track URI instead of
     *   reading it from [trackData]. Needed when the URI lives on a wrapper
     *   object (e.g. `track._uri`) rather than inside `track.data`.
     */
    private fun parseGqlTrack(
        trackData: JsonObject,
        albumOverride: SpotifySimpleAlbum? = null,
        uriOverride: String? = null,
    ): SpotifyTrack {
        val uri = uriOverride
            ?: trackData.str("uri")
            ?: trackData.str("_uri")
            ?: ""
        val trackId = uri.substringAfterLast(":")

        val artists =
            trackData.obj("artists")?.arr("items")?.mapNotNull { elem ->
                parseGqlSimpleArtist(elem.jsonObject)
            } ?: emptyList()

        val album =
            albumOverride ?: run {
                val albumData = trackData.obj("albumOfTrack")
                val albumUri = albumData?.str("uri") ?: ""
                val albumId = albumUri.substringAfterLast(":")
                SpotifySimpleAlbum(
                    id = albumId,
                    name = albumData?.str("name") ?: "",
                    images = parseGqlImages(albumData?.obj("coverArt")?.arr("sources")),
                    uri = albumUri.ifEmpty { null },
                )
            }

        return SpotifyTrack(
            id = trackId,
            name = trackData.str("name") ?: "",
            artists = artists,
            album = album,
            durationMs = parseGqlTrackDurationMs(trackData),
            uri = uri.ifEmpty { null },
            isPlayable = trackData.obj("playability")?.bool("playable"),
            // Album track lists (getAlbum) carry the position of each track on its release.
            trackNumber = trackData.int("trackNumber")?.takeIf { it > 0 },
            discNumber = trackData.int("discNumber")?.takeIf { it > 0 },
        )
    }

    /**
     * Extracts track duration in ms from GQL track payload.
     * Tries multiple keys because different operations may return duration
     * as nested (trackDuration.totalMilliseconds or duration.totalMilliseconds)
     * or flat (durationMs / duration_ms).
     */
    private fun parseGqlTrackDurationMs(trackData: JsonObject): Int {
        trackData.obj("trackDuration")?.int("totalMilliseconds")?.let { if (it > 0) return it }
        trackData.obj("duration")?.int("totalMilliseconds")?.let { if (it > 0) return it }
        trackData.int("durationMs")?.let { if (it > 0) return it }
        trackData.int("duration_ms")?.let { if (it > 0) return it }
        // Some APIs return duration in seconds
        trackData.int("duration")?.let { sec -> if (sec > 0) return sec * 1000 }
        return 0
    }

    /**
     * Flattens the nested `images.items[].sources[]` structure used by
     * playlists in the GQL response.
     */
    /**
     * The profile picture of a playlist owner from the owner object of a playlist answer: the
     * smallest source at least 64 pixels wide, else the first one, or null when there is none.
     */
    private fun ownerAvatar(ownerData: JsonObject?): String? {
        val sources = parseGqlImages(ownerData?.obj("avatar")?.arr("sources")).filter { it.url.isNotBlank() }
        val fitting = sources.filter { (it.width ?: 0) >= 64 }.minByOrNull { it.width ?: Int.MAX_VALUE }
        return (fitting ?: sources.firstOrNull())?.url
    }

    private fun parseGqlPlaylistImages(imagesObj: JsonObject?): List<SpotifyImage> =
        imagesObj?.arr("items")?.flatMap { imageGroup ->
            parseGqlImages(imageGroup.jsonObject.arr("sources"))
        } ?: emptyList()

    // ── User Profile (GQL with REST fallback) ──────────────────────────

    suspend fun me(): Result<SpotifyUser> =
        runCatching {
            try {
                val response =
                    graphqlPost(
                        operationName = "profileAttributes",
                    )
                val profile =
                    response.obj("data")?.obj("me")?.obj("profile")
                        ?: throw SpotifyException(500, "Invalid profileAttributes response")

                val uri = profile.str("uri") ?: ""
                SpotifyUser(
                    id = uri.substringAfterLast(":"),
                    displayName = profile.str("name"),
                    email = null,
                    images = parseGqlImages(profile.obj("avatar")?.arr("sources")),
                )
            } catch (e: Exception) {
                log("W", "GQL me() failed, falling back to REST: ${e.message}")
                authenticatedGet<SpotifyUser>("me")
            }
        }

    // ── Artist "About" photo (creatorabout) ─────────────────────────────

    /**
     * The wide artist photo (about 2660 x 1140) that the official mobile and TV clients show on an
     * artist's "About the artist" card and behind the TV player, from spclient's creatorabout
     * endpoint. The artist overview does not return this photo. Returns null when the artist has
     * none or the request fails.
     */
    suspend fun artistAboutImage(artistId: String): String? =
        runCatching {
            val token = accessToken ?: return@runCatching null
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/creatorabout/v0/artist-insights/$artistId?format=json&locale=en",
            ) {
                header("Authorization", "Bearer $token")
            }
            hooks.recordNetworkRequest("artist-about", artistId, response.status.value)
            if (response.status.value !in 200..299) return@runCatching null
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            root.obj("headerImage")?.str("uri")?.takeIf { it.isNotBlank() }
        }.getOrNull()

    // ── Lyrics (color-lyrics — the official synced lyrics endpoint) ─────

    /**
     * The exact synced lyrics the official Spotify client shows, fetched from
     * spclient's color-lyrics endpoint with the web-player token. 404 = the
     * track simply has no lyrics on Spotify.
     */
    suspend fun lyrics(trackId: String): Result<com.metrolist.spotify.models.SpotifyLyrics> =
        runCatching {
            val token =
                accessToken ?: throw SpotifyException(401, "Not authenticated").also {
                    log("E", "lyrics($trackId) — no token")
                }
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/color-lyrics/v2/track/$trackId" +
                    "?format=json&vocalRemoval=false&market=from_token",
            ) {
                header("Authorization", "Bearer $token")
            }
            hooks.recordNetworkRequest("lyrics", trackId, response.status.value)
            if (response.status.value !in 200..299) {
                log("W", "lyrics($trackId) HTTP ${response.status.value}")
                throw SpotifyException(response.status.value, "color-lyrics HTTP ${response.status.value}")
            }
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val lyricsObj =
                root.obj("lyrics") ?: throw SpotifyException(500, "Invalid color-lyrics response")
            val synced = lyricsObj.str("syncType") == "LINE_SYNCED"
            val lines =
                lyricsObj.arr("lines")?.mapNotNull { el ->
                    val o = el.jsonObject
                    val words = o.str("words")?.takeIf { it.isNotBlank() && it != "♪" } ?: return@mapNotNull null
                    com.metrolist.spotify.models.SpotifyLyricLine(
                        startMs = o.str("startTimeMs")?.toLongOrNull() ?: 0L,
                        words = words,
                    )
                }.orEmpty()
            if (lines.isEmpty()) throw SpotifyException(404, "Empty lyrics for $trackId")
            log("D", "lyrics($trackId) OK — ${lines.size} lines, synced=$synced")
            com.metrolist.spotify.models.SpotifyLyrics(synced = synced, lines = lines)
        }

    // ── Playlists (GQL: libraryV3) ──────────────────────────────────────

    /**
     * The playlists in the account's library. [textFilter], when not blank, asks the server for
     * only the playlists whose name contains it; [order] chooses the library order (null for
     * Recents, or "Recently Added" or "Alphabetical").
     */
    suspend fun myPlaylists(
        limit: Int = 50,
        offset: Int = 0,
        textFilter: String = "",
        order: String? = null,
    ): Result<SpotifyPaging<SpotifyPlaylist>> =
        runCatching {
            val vars =
                buildJsonObject {
                    putJsonArray("filters") { add("Playlists") }
                    // Null gives the library's "Recents" order; "Recently Added" and
                    // "Alphabetical" are the other orders the library service accepts.
                    put("order", order)
                    put("textFilter", textFilter)
                    putJsonArray("features") {
                        add("LIKED_SONGS")
                        add("YOUR_EPISODES_V2")
                        add("PRERELEASES")
                        add("EVENTS")
                    }
                    put("limit", limit)
                    put("offset", offset)
                    // Ask Spotify to return every leaf playlist regardless of folder
                    // nesting. Without flatten=true the response only contains root-
                    // level items: top-level playlists plus FolderResponseWrapper
                    // entries whose contents are never expanded — the parser below
                    // ignores non-PlaylistResponseWrapper items, so anything inside
                    // a folder would otherwise be invisible (issues #46, #78).
                    put("flatten", true)
                    putJsonArray("expandedFolders") {}
                    put("folderUri", null as String?)
                    put("includeFoldersWhenFlattening", false)
                }

            val response =
                graphqlPost(
                    operationName = "libraryV3",
                    variables = vars,
                )

            val libraryData =
                response.obj("data")?.obj("me")?.obj("libraryV3")
                    ?: throw SpotifyException(500, "Invalid libraryV3 response")

            val totalCount = libraryData.int("totalCount") ?: 0
            val pagingInfo = libraryData.obj("pagingInfo")

            val rawItems = libraryData.arr("items").orEmpty()
            // Diagnostic mirror of myLibraryNode: collaborative playlists historically
            // surfaced under typenames the strict equality check below silently dropped
            // (issue #37). Logging the typename distribution lets us spot any future
            // schema drift without another round of bug reports.
            val typeCounts = mutableMapOf<String, Int>()
            rawItems.forEach { itemElem ->
                val wrapper = itemElem.jsonObject.obj("item")
                val tn = wrapper?.str("__typename") ?: "<missing>"
                typeCounts[tn] = (typeCounts[tn] ?: 0) + 1
            }
            log("D", "myPlaylists: ${rawItems.size} raw items, typename counts = $typeCounts")

            val playlists =
                rawItems.mapNotNull { itemElem ->
                    val wrapper = itemElem.jsonObject.obj("item") ?: return@mapNotNull null
                    val typeName = wrapper.str("__typename") ?: ""
                    // Match every Playlist*Wrapper variant (Collaborative, etc.) like
                    // myLibraryNode/myArtists already do. The strict equality check
                    // dropped collaborative playlists silently.
                    if (typeName != "PlaylistResponseWrapper" &&
                        !typeName.contains("Playlist", ignoreCase = true)
                    ) return@mapNotNull null
                    parsePlaylistWrapper(wrapper)
                }

            SpotifyPaging(
                items = playlists,
                total = totalCount,
                limit = pagingInfo?.int("limit") ?: limit,
                offset = pagingInfo?.int("offset") ?: offset,
                consumedCount = rawItems.size,
            )
        }

    // ── Library hierarchy (GQL: libraryV3, folders preserved) ───────────

    /**
     * Returns one level of the user's library tree. When [folderUri] is null the
     * response is the library root: top-level playlists plus folder containers.
     * When [folderUri] is set, Spotify treats that folder as the root and returns
     * its direct children (which may include sub-folders).
     *
     * Use this for UIs that want to mirror the user's folder organization. For a
     * flat list of every playlist regardless of nesting, use [myPlaylists].
     */
    suspend fun myLibraryNode(
        folderUri: String? = null,
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<com.metrolist.spotify.models.SpotifyLibraryItem>> =
        runCatching {
            val vars =
                buildJsonObject {
                    putJsonArray("filters") { add("Playlists") }
                    put("order", null as String?)
                    put("textFilter", "")
                    putJsonArray("features") {
                        add("LIKED_SONGS")
                        add("YOUR_EPISODES_V2")
                        add("PRERELEASES")
                        add("EVENTS")
                    }
                    put("limit", limit)
                    put("offset", offset)
                    // flatten=false preserves folder boundaries; folderUri scopes
                    // the response to a single level (null = root).
                    put("flatten", false)
                    putJsonArray("expandedFolders") {}
                    if (folderUri != null) put("folderUri", folderUri) else put("folderUri", null as String?)
                    put("includeFoldersWhenFlattening", true)
                }

            val response =
                graphqlPost(
                    operationName = "libraryV3",
                    variables = vars,
                )

            val libraryData =
                response.obj("data")?.obj("me")?.obj("libraryV3")
                    ?: throw SpotifyException(500, "Invalid libraryV3 response")

            val totalCount = libraryData.int("totalCount") ?: 0
            val pagingInfo = libraryData.obj("pagingInfo")

            val rawItems = libraryData.arr("items").orEmpty()
            // Diagnostic: dump every wrapper's __typename so we can spot any
            // schema variation Spotify ships (the names have shifted historically).
            // Trim once we're confident the recognized set is stable.
            log("D", "myLibraryNode(folder=$folderUri): ${rawItems.size} raw items")
            val typeCounts = mutableMapOf<String, Int>()
            rawItems.forEach { itemElem ->
                val wrapper = itemElem.jsonObject.obj("item")
                val tn = wrapper?.str("__typename") ?: "<missing>"
                typeCounts[tn] = (typeCounts[tn] ?: 0) + 1
            }
            log("D", "myLibraryNode: typename counts = $typeCounts")

            val items =
                rawItems.mapNotNull { itemElem ->
                    val wrapper = itemElem.jsonObject.obj("item") ?: return@mapNotNull null
                    val typeName = wrapper.str("__typename") ?: ""
                    when {
                        typeName == "PlaylistResponseWrapper" || typeName.contains("Playlist", ignoreCase = true) ->
                            parsePlaylistWrapper(wrapper)
                                ?.let { com.metrolist.spotify.models.SpotifyLibraryItem.Playlist(it) }
                        typeName == "FolderResponseWrapper" || typeName.contains("Folder", ignoreCase = true) ->
                            parseFolderWrapper(wrapper)
                                ?.let { com.metrolist.spotify.models.SpotifyLibraryItem.Folder(it) }
                                ?: run {
                                    // Folder typename matched but parsing returned null —
                                    // likely a shape we don't know. Dump the keys so we
                                    // can update parseFolderWrapper.
                                    log("W", "myLibraryNode: failed to parse folder wrapper, keys=${wrapper.keys}, dataKeys=${wrapper.obj("data")?.keys}")
                                    null
                                }
                        else -> {
                            log("D", "myLibraryNode: skipping unknown __typename='$typeName'")
                            null
                        }
                    }
                }

            SpotifyPaging(
                items = items,
                total = totalCount,
                limit = pagingInfo?.int("limit") ?: limit,
                offset = pagingInfo?.int("offset") ?: offset,
                consumedCount = rawItems.size,
            )
        }

    private fun parsePlaylistWrapper(wrapper: JsonObject): SpotifyPlaylist? {
        val data = wrapper.obj("data") ?: return null
        if (data.str("__typename") != "Playlist") return null
        val playlistUri = wrapper.str("_uri") ?: return null
        val playlistId = playlistUri.substringAfterLast(":")
        val ownerData = data.obj("ownerV2")?.obj("data")
        val ownerId = ownerData?.str("uri")?.substringAfterLast(":") ?: ownerData?.str("id") ?: ""
        return SpotifyPlaylist(
            id = playlistId,
            name = data.str("name") ?: "",
            description = data.str("description"),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner = SpotifyPlaylistOwner(
                id = ownerId,
                displayName = ownerData?.str("name"),
                uri = ownerData?.str("uri"),
            ),
            uri = playlistUri,
        )
    }

    private fun parseFolderWrapper(wrapper: JsonObject): com.metrolist.spotify.models.SpotifyLibraryFolder? {
        val uri = wrapper.str("_uri") ?: return null
        // Spotify has shipped this object under several shapes over time; the name
        // and child count have lived in `data` and at the root of the wrapper.
        // Try both so we don't break on a future field reshuffle.
        val name = wrapper.obj("data")?.str("name")
            ?: wrapper.str("name")
            ?: return null
        val total = wrapper.obj("data")?.int("totalLength")
            ?: wrapper.obj("data")?.int("numberOfItems")
            ?: wrapper.int("totalLength")
            ?: 0
        return com.metrolist.spotify.models.SpotifyLibraryFolder(
            uri = uri,
            name = name,
            totalChildren = total,
        )
    }

    // ── Library Artists (GQL: libraryV3 with Artists filter) ───────────

    suspend fun myArtists(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyArtist>> =
        runCatching {
            val vars =
                buildJsonObject {
                    putJsonArray("filters") { add("Artists") }
                    put("order", null as String?)
                    put("textFilter", "")
                    putJsonArray("features") {
                        add("LIKED_SONGS")
                        add("YOUR_EPISODES_V2")
                        add("PRERELEASES")
                        add("EVENTS")
                    }
                    put("limit", limit)
                    put("offset", offset)
                    put("flatten", false)
                    putJsonArray("expandedFolders") {}
                    put("folderUri", null as String?)
                    put("includeFoldersWhenFlattening", true)
                }

            val response =
                graphqlPost(
                    operationName = "libraryV3",
                    variables = vars,
                )

            val libraryData =
                response.obj("data")?.obj("me")?.obj("libraryV3")
                    ?: throw SpotifyException(500, "Invalid libraryV3 response")

            val totalCount = libraryData.int("totalCount") ?: 0
            val pagingInfo = libraryData.obj("pagingInfo")

            val rawItems = libraryData.arr("items").orEmpty()
            val artists =
                rawItems.mapNotNull { itemElem ->
                    val wrapper = itemElem.jsonObject.obj("item") ?: return@mapNotNull null
                    val typeName = wrapper.str("__typename") ?: ""
                    if (!typeName.contains("Artist", ignoreCase = true)) return@mapNotNull null
                    val data = wrapper.obj("data") ?: return@mapNotNull null

                    val artistUri = wrapper.str("_uri") ?: data.str("uri") ?: return@mapNotNull null
                    val artistId = artistUri.substringAfterLast(":")

                    val name = data.obj("profile")?.str("name")
                        ?: data.str("name")
                        ?: return@mapNotNull null

                    val images = data.obj("visuals")?.obj("avatarImage")
                        ?.arr("sources")?.let { parseGqlImages(it) }
                        ?: emptyList()

                    SpotifyArtist(
                        id = artistId,
                        name = name,
                        images = images,
                        uri = artistUri,
                    )
                }

            SpotifyPaging(
                items = artists,
                total = totalCount,
                limit = pagingInfo?.int("limit") ?: limit,
                offset = pagingInfo?.int("offset") ?: offset,
                consumedCount = rawItems.size,
            )
        }

    // ── Library Albums (GQL: libraryV3 with Albums filter) ─────────────

    /** The user's saved albums from their Spotify library. */
    suspend fun myAlbums(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyAlbum>> =
        runCatching {
            val vars =
                buildJsonObject {
                    putJsonArray("filters") { add("Albums") }
                    put("order", null as String?)
                    put("textFilter", "")
                    putJsonArray("features") {
                        add("LIKED_SONGS")
                        add("YOUR_EPISODES_V2")
                        add("PRERELEASES")
                        add("EVENTS")
                    }
                    put("limit", limit)
                    put("offset", offset)
                    put("flatten", false)
                    putJsonArray("expandedFolders") {}
                    put("folderUri", null as String?)
                    put("includeFoldersWhenFlattening", true)
                }

            val response =
                graphqlPost(
                    operationName = "libraryV3",
                    variables = vars,
                )

            val libraryData =
                response.obj("data")?.obj("me")?.obj("libraryV3")
                    ?: throw SpotifyException(500, "Invalid libraryV3 response")

            val totalCount = libraryData.int("totalCount") ?: 0
            val pagingInfo = libraryData.obj("pagingInfo")

            val rawItems = libraryData.arr("items").orEmpty()
            val albums =
                rawItems.mapNotNull { itemElem ->
                    val wrapper = itemElem.jsonObject.obj("item") ?: return@mapNotNull null
                    val typeName = wrapper.str("__typename") ?: ""
                    if (!typeName.contains("Album", ignoreCase = true)) return@mapNotNull null
                    val data = wrapper.obj("data") ?: return@mapNotNull null

                    val albumUri = wrapper.str("_uri") ?: data.str("uri") ?: return@mapNotNull null
                    val albumId = albumUri.substringAfterLast(":")
                    val name = data.str("name") ?: return@mapNotNull null

                    val artists =
                        data.obj("artists")?.arr("items")?.mapNotNull { a ->
                            val an = a.jsonObject.obj("profile")?.str("name") ?: return@mapNotNull null
                            val au = a.jsonObject.str("uri")
                            SpotifySimpleArtist(id = au?.substringAfterLast(":") ?: "", name = an)
                        } ?: emptyList()

                    SpotifyAlbum(
                        id = albumId,
                        name = name,
                        artists = artists,
                        images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
                        releaseDate = data.obj("date")?.int("year")?.toString(),
                        uri = albumUri,
                    )
                }

            SpotifyPaging(
                items = albums,
                total = totalCount,
                limit = pagingInfo?.int("limit") ?: limit,
                offset = pagingInfo?.int("offset") ?: offset,
                consumedCount = rawItems.size,
            )
        }

    // ── Playlist detail (GQL: fetchPlaylist) ────────────────────────────

    suspend fun playlist(playlistId: String): Result<SpotifyPlaylist> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", 0)
                    put("limit", 25)
                    put("enableWatchFeedEntrypoint", true)
                }

            val response =
                graphqlPost(
                    operationName = "fetchPlaylist",
                    variables = vars,
                    allowPublicToken = true,
                )

            val playlist =
                response.obj("data")?.obj("playlistV2")
                    ?: throw SpotifyException(500, "Invalid fetchPlaylist response")

            val ownerData = playlist.obj("ownerV2")?.obj("data")
            val ownerUri = ownerData?.str("uri") ?: ""

            val images = parseGqlPlaylistImages(playlist.obj("images"))

            SpotifyPlaylist(
                id = playlistId,
                name = playlist.str("name") ?: "",
                description = playlist.str("description"),
                images = images,
                owner =
                    SpotifyPlaylistOwner(
                        id = ownerUri.substringAfterLast(":"),
                        displayName = ownerData?.str("name"),
                        uri = ownerUri.ifEmpty { null },
                        image = ownerAvatar(ownerData),
                    ),
                tracks = SpotifyPlaylistTracksRef(total = playlist.obj("content")?.int("totalCount") ?: 0),
                collaborative = (playlist.obj("members")?.arr("items")?.size ?: 0) > 1,
            )
        }

    suspend fun playlistTracks(
        playlistId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyPlaylistTrack>> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", offset)
                    put("limit", limit)
                    put("enableWatchFeedEntrypoint", false)
                }

            val response =
                graphqlPost(
                    operationName = "fetchPlaylist",
                    variables = vars,
                    allowPublicToken = true,
                )

            val content =
                response.obj("data")?.obj("playlistV2")?.obj("content")
                    ?: throw SpotifyException(500, "No content in fetchPlaylist response")

            val tracks =
                content.arr("items")?.mapNotNull { elem ->
                    val itemWrapper = elem.jsonObject.obj("itemV2") ?: return@mapNotNull null
                    val itemData = itemWrapper.obj("data") ?: return@mapNotNull null
                    val wrapperUri = itemWrapper.str("_uri") ?: itemWrapper.str("uri")
                    val uid = elem.jsonObject.str("uid") ?: itemWrapper.str("uid")
                    SpotifyPlaylistTrack(
                        track = parseGqlTrack(itemData, uriOverride = wrapperUri),
                        uid = uid,
                        addedAt = elem.jsonObject.obj("addedAt")?.str("isoString"),
                    )
                } ?: emptyList()

            val reported = tracks.count { it.track?.isPlayable != null }
            val blocked = tracks.count { it.track?.isPlayable == false }
            val withDuration = tracks.count { (it.track?.durationMs ?: 0) > 0 }
            log("D", "playlistTracks: ${tracks.size} rows at offset $offset, $reported with a playability value, $blocked reported unplayable, $withDuration with a duration")

            SpotifyPaging(
                items = tracks,
                total = content.int("totalCount") ?: 0,
                limit = limit,
                offset = offset,
            )
        }

    // ── Playlist Mutations (GQL) ──────────────────────────────────────

    /**
     * Adds tracks to a Spotify playlist via GQL mutation.
     * @param playlistId Playlist ID (without the `spotify:playlist:` prefix).
     * @param trackUris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun addTracksToPlaylist(
        playlistId: String,
        trackUris: List<String>,
    ): Result<Unit> =
        runCatching {
            val vars = buildJsonObject {
                put("playlistUri", "spotify:playlist:$playlistId")
                putJsonArray("playlistItemUris") {
                    trackUris.forEach { add(it) }
                }
                putJsonObject("newPosition") {
                    put("moveType", "BOTTOM_OF_PLAYLIST")
                    put("fromUid", JsonNull)
                }
            }
            log("D", "addTracksToPlaylist: sending mutation for $playlistId with ${trackUris.size} tracks, vars=$vars")
            kotlinx.coroutines.withTimeout(20_000L) {
                graphqlPost(
                    operationName = "addToPlaylist",
                    variables = vars,
                )
            }
            log("D", "addTracksToPlaylist: added ${trackUris.size} tracks to $playlistId")
        }

    /** The signed-in user's id, read once from the profile query and kept for playlist writes. */
    @Volatile
    private var cachedUserId: String? = null

    private suspend fun currentUserId(): String {
        cachedUserId?.takeIf { it.isNotBlank() }?.let { return it }
        val id = me().getOrThrow().id
        if (id.isBlank()) throw SpotifyException(500, "No user id in profile")
        cachedUserId = id
        return id
    }

    /** The signed-in user's id, for example to tell whether a playlist belongs to the user. */
    suspend fun userId(): Result<String> = runCatching { currentUserId() }

    /**
     * Removes a playlist from the user's library. For a playlist the user owns, this is how the
     * official clients delete it; for someone else's playlist it stops following it. The library
     * mutation is tried first and the rootlist change the web player sends is the fallback.
     */
    suspend fun removePlaylist(playlistId: String): Result<Unit> =
        runCatching {
            val uri = "spotify:playlist:$playlistId"
            val viaLibrary = removeFromLibrary(listOf(uri))
            if (viaLibrary.isSuccess) return@runCatching
            log("W", "removePlaylist($playlistId) via library failed: ${viaLibrary.exceptionOrNull()?.message}")
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val userId = currentUserId()
            val body = buildJsonObject {
                putJsonArray("deltas") {
                    add(
                        buildJsonObject {
                            putJsonArray("ops") {
                                add(
                                    buildJsonObject {
                                        put("kind", 3)
                                        putJsonObject("rem") {
                                            putJsonArray("items") { add(buildJsonObject { put("uri", uri) }) }
                                            put("itemsAsKey", true)
                                        }
                                    },
                                )
                            }
                            putJsonObject("info") {
                                putJsonObject("source") { put("client", 5) }
                            }
                        },
                    )
                }
                put("wantResultingRevisions", false)
                put("wantSyncResult", false)
                putJsonArray("nonces") {}
            }
            val response = gqlClient.post(
                "https://spclient.wg.spotify.com/playlist/v2/user/${java.net.URLEncoder.encode(userId, "UTF-8")}/rootlist/changes",
            ) {
                header("Authorization", "Bearer $token")
                setBody(TextContent(body.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
            }
            hooks.recordNetworkRequest("playlist-remove", playlistId, response.status.value)
            if (response.status.value !in 200..299) {
                throw SpotifyException(response.status.value, "rootlist remove HTTP ${response.status.value}")
            }
        }

    /**
     * Creates a new playlist for the current user and adds it to the top of the user's
     * library, in the two steps the web player uses: the playlist service creates a playlist from
     * a name attribute, then a change to the user's rootlist places it in the library. The public
     * REST endpoint is tried only when the playlist service refuses, because it answers HTTP 429
     * to this token type.
     */
    suspend fun createPlaylist(name: String): Result<SpotifyPlaylist> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val created = runCatching { createPlaylistViaService(token, name) }
            created.getOrNull()?.let { return@runCatching it }
            log("W", "createPlaylist($name) via playlist service failed: ${created.exceptionOrNull()?.message}")
            createPlaylistViaRest(token, name)
        }

    private suspend fun createPlaylistViaService(token: String, name: String): SpotifyPlaylist {
        val userId = currentUserId()
        val createBody = buildJsonObject {
            putJsonArray("ops") {
                add(
                    buildJsonObject {
                        put("kind", 6)
                        putJsonObject("updateListAttributes") {
                            putJsonObject("newAttributes") {
                                putJsonObject("values") {
                                    put("name", name)
                                    putJsonArray("formatAttributes") {}
                                    putJsonArray("pictureSize") {}
                                }
                                putJsonArray("noValue") {}
                            }
                        }
                    },
                )
            }
        }
        val created = gqlClient.post("https://spclient.wg.spotify.com/playlist/v2/playlist") {
            header("Authorization", "Bearer $token")
            setBody(TextContent(createBody.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
        }
        hooks.recordNetworkRequest("playlist-create", name, created.status.value)
        val createdText = created.bodyAsText()
        if (created.status.value !in 200..299) {
            throw SpotifyException(created.status.value, "playlist create HTTP ${created.status.value}: ${createdText.take(160)}")
        }
        val uri = runCatching { json.parseToJsonElement(createdText).jsonObject.str("uri") }.getOrNull()
            ?: Regex("spotify:playlist:[A-Za-z0-9]{22}").find(createdText)?.value
            ?: throw SpotifyException(500, "playlist create returned no uri")
        val id = uri.substringAfterLast(":")

        val rootlistBody = buildJsonObject {
            putJsonArray("deltas") {
                add(
                    buildJsonObject {
                        putJsonArray("ops") {
                            add(
                                buildJsonObject {
                                    put("kind", 2)
                                    putJsonObject("add") {
                                        putJsonArray("items") {
                                            add(
                                                buildJsonObject {
                                                    put("uri", uri)
                                                    putJsonObject("attributes") {
                                                        put("timestamp", System.currentTimeMillis().toString())
                                                        putJsonArray("formatAttributes") {}
                                                        putJsonArray("availableSignals") {}
                                                    }
                                                },
                                            )
                                        }
                                        put("addFirst", true)
                                    }
                                },
                            )
                        }
                        putJsonObject("info") {
                            putJsonObject("source") { put("client", 5) }
                        }
                    },
                )
            }
            put("wantResultingRevisions", false)
            put("wantSyncResult", false)
            putJsonArray("nonces") {}
        }
        val placed = gqlClient.post(
            "https://spclient.wg.spotify.com/playlist/v2/user/${java.net.URLEncoder.encode(userId, "UTF-8")}/rootlist/changes",
        ) {
            header("Authorization", "Bearer $token")
            setBody(TextContent(rootlistBody.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
        }
        hooks.recordNetworkRequest("playlist-rootlist", id, placed.status.value)
        if (placed.status.value !in 200..299) {
            // The playlist exists but is not in the library yet; report it so the caller does not
            // create a second one, and log the refusal for diagnosis.
            log("W", "createPlaylist($name) rootlist add HTTP ${placed.status.value}: ${placed.bodyAsText().take(160)}")
        }
        log("D", "createPlaylist($name) OK via playlist service — $id")
        return SpotifyPlaylist(id = id, name = name, uri = uri, public = false)
    }

    private suspend fun createPlaylistViaRest(token: String, name: String): SpotifyPlaylist {
        val body = buildJsonObject {
            put("name", name)
            put("public", false)
        }
        val response = restClient.post("me/playlists") {
            header("Authorization", "Bearer $token")
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }
        if (response.status.value !in 200..299) {
            log("W", "createPlaylist($name) HTTP ${response.status.value}: ${response.bodyAsText().take(200)}")
            throw SpotifyException(response.status.value, "createPlaylist HTTP ${response.status.value}")
        }
        val playlist = json.decodeFromString<SpotifyPlaylist>(response.bodyAsText())
        log("D", "createPlaylist($name) OK — ${playlist.id}")
        return playlist
    }

    /**
     * Removes tracks from a Spotify playlist via GQL mutation.
     * Requires the playlist-scoped [uid] for each item
     * (returned by fetchPlaylist in each content item).
     */
    suspend fun removeTracksFromPlaylist(
        playlistId: String,
        items: List<PlaylistItemRef>,
    ): Result<Unit> =
        runCatching {
            val vars = buildJsonObject {
                put("playlistUri", "spotify:playlist:$playlistId")
                putJsonArray("uids") {
                    items.forEach { item -> add(item.uid) }
                }
            }
            graphqlPost(
                operationName = "removeFromPlaylist",
                variables = vars,
            )
            log("D", "removeTracksFromPlaylist: removed ${items.size} items from $playlistId")
        }

    /**
     * Moves items within a Spotify playlist via GQL mutation.
     * [uids] are playlist-scoped item identifiers returned by fetchPlaylist.
     * [beforeUid] is the uid of the item the moved items should be placed before,
     * or null to move to the end of the playlist.
     */
    suspend fun moveItemsInPlaylist(
        playlistId: String,
        uids: List<String>,
        beforeUid: String?,
    ): Result<Unit> =
        runCatching {
            val vars = buildJsonObject {
                put("playlistUri", "spotify:playlist:$playlistId")
                putJsonArray("uids") {
                    uids.forEach { add(it) }
                }
                putJsonObject("newPosition") {
                    if (beforeUid != null) {
                        put("moveType", "BEFORE_UID")
                        put("fromUid", beforeUid)
                    } else {
                        put("moveType", "BOTTOM_OF_PLAYLIST")
                        put("fromUid", JsonNull)
                    }
                }
            }
            graphqlPost(
                operationName = "moveItemsInPlaylist",
                variables = vars,
            )
            log("D", "moveItemsInPlaylist: moved ${uids.size} items (before=$beforeUid) in $playlistId")
        }

    /**
     * Renames a playlist and/or updates its description via GQL mutation.
     */
    suspend fun editPlaylistAttributes(
        playlistId: String,
        newName: String? = null,
        newDescription: String? = null,
    ): Result<Unit> =
        runCatching {
            if (newName == null && newDescription == null) return@runCatching
            // The playlist service's attribute change is tried first, as the web player uses it;
            // the catalog mutation remains as a fallback.
            val direct = runCatching {
                val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
                postListAttributes(
                    playlistId = playlistId,
                    token = token,
                    category = "playlist-details",
                    values = playlistDetailValues(newName, newDescription),
                    noValue = playlistDetailNoValue(newDescription),
                )
            }
            if (direct.isSuccess) {
                log("D", "editPlaylistAttributes: updated $playlistId through the playlist service")
                return@runCatching
            }
            log("W", "editPlaylistAttributes: playlist service refused (${direct.exceptionOrNull()?.message}), trying the catalog mutation")
            val vars = buildJsonObject {
                put("playlistUri", "spotify:playlist:$playlistId")
                if (newName != null) put("newName", newName)
                if (newDescription != null) put("newDescription", newDescription)
            }
            graphqlPost(
                operationName = "editPlaylistAttributes",
                variables = vars,
            )
            log("D", "editPlaylistAttributes: updated $playlistId (name=$newName)")
        }

    /**
     * The attribute values for a name or description change. A blank description is not sent as
     * a value; it is cleared through [playlistDetailNoValue] instead.
     */
    internal fun playlistDetailValues(name: String?, description: String?): JsonObject = buildJsonObject {
        if (name != null) put("name", name)
        if (!description.isNullOrEmpty()) put("description", description)
        putJsonArray("formatAttributes") {}
        putJsonArray("pictureSize") {}
    }

    /** The attributes to clear: the description (kind 2) when it is set to an empty text. */
    internal fun playlistDetailNoValue(description: String?): List<Int> =
        if (description != null && description.isEmpty()) listOf(2) else emptyList()

    /**
     * Applies one attribute change to [playlistId] through the playlist service's changes
     * endpoint: an UPDATE_LIST_ATTRIBUTES operation (kind 6) with [values], clearing [noValue].
     */
    private suspend fun postListAttributes(
        playlistId: String,
        token: String,
        category: String,
        values: JsonObject,
        noValue: List<Int>,
    ) {
        val changes = buildJsonObject {
            putJsonArray("deltas") {
                add(
                    buildJsonObject {
                        putJsonArray("ops") {
                            add(
                                buildJsonObject {
                                    put("kind", 6)
                                    putJsonObject("updateListAttributes") {
                                        putJsonObject("newAttributes") {
                                            put("values", values)
                                            putJsonArray("noValue") { noValue.forEach { add(it) } }
                                        }
                                    }
                                },
                            )
                        }
                        putJsonObject("info") {
                            putJsonObject("source") { put("client", 5) }
                        }
                    },
                )
            }
            put("wantResultingRevisions", false)
            put("wantSyncResult", false)
            putJsonArray("nonces") {}
        }
        val changed = gqlClient.post("https://spclient.wg.spotify.com/playlist/v2/playlist/$playlistId/changes") {
            header("Authorization", "Bearer $token")
            setBody(TextContent(changes.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
        }
        hooks.recordNetworkRequest(category, playlistId, changed.status.value)
        if (changed.status.value !in 200..299) {
            throw SpotifyException(changed.status.value, "playlist attribute change HTTP ${changed.status.value}")
        }
    }

    /** Who added one item of a playlist, as the playlist's contents report it. */
    data class PlaylistAdder(
        val itemUri: String,
        val uid: String?,
        val userUri: String,
        val name: String,
        val image: String,
    )

    /**
     * Who added each item of [playlistId], read page by page from the playlist contents (up to
     * [maxItems] items). Items without a user (for example those added by an automated
     * playlist) are left out.
     */
    suspend fun playlistAdders(playlistId: String, maxItems: Int = 1000): Result<List<PlaylistAdder>> =
        runCatching {
            val out = ArrayList<PlaylistAdder>()
            var offset = 0
            while (offset < maxItems) {
                val vars = buildJsonObject {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", offset)
                    put("limit", 100)
                    put("enableWatchFeedEntrypoint", false)
                }
                val content = graphqlPost(operationName = "fetchPlaylist", variables = vars)
                    .obj("data")?.obj("playlistV2")?.obj("content")
                    ?: throw SpotifyException(500, "No content in fetchPlaylist response")
                val items = content.arr("items") ?: break
                out += parsePlaylistAdders(items)
                val total = content.int("totalCount") ?: 0
                offset += items.size
                if (items.isEmpty() || offset >= total) break
            }
            log("D", "playlistAdders: ${out.size} items with a user in $playlistId")
            out
        }

    /** What the signed-in user may do with a playlist, as the playlist itself reports it. */
    data class PlaylistAccess(
        val ownerId: String,
        val canEditItems: Boolean,
        val canEditMetadata: Boolean,
        val canAdministratePermissions: Boolean,
        val memberCount: Int,
        /** The playlist's base permission ([PlaylistPermission]), or null when the answer has none. */
        val basePermission: String? = null,
    )

    /**
     * Reads the signed-in user's capabilities on [playlistId] with the user's own token, so the
     * answer describes this user rather than an anonymous visitor.
     */
    suspend fun playlistAccess(playlistId: String): Result<PlaylistAccess> =
        runCatching {
            val vars = buildJsonObject {
                put("uri", "spotify:playlist:$playlistId")
                put("offset", 0)
                put("limit", 1)
                put("enableWatchFeedEntrypoint", false)
            }
            val playlist = graphqlPost(operationName = "fetchPlaylist", variables = vars, allowPublicToken = false)
                .obj("data")?.obj("playlistV2")
                ?: throw SpotifyException(500, "Invalid fetchPlaylist response")
            parsePlaylistAccess(playlist)
        }

    /** Reads [PlaylistAccess] from a `playlistV2` object. Missing capabilities count as not allowed. */
    internal fun parsePlaylistAccess(playlist: JsonObject): PlaylistAccess {
        val caps = playlist.obj("currentUserCapabilities")
        val members = playlist.obj("members")
        return PlaylistAccess(
            ownerId = playlist.obj("ownerV2")?.obj("data")?.str("uri").orEmpty().substringAfterLast(":"),
            canEditItems = caps?.bool("canEditItems") == true,
            canEditMetadata = caps?.bool("canEditMetadata") == true,
            canAdministratePermissions = caps?.bool("canAdministratePermissions") == true,
            memberCount = members?.int("totalCount") ?: members?.arr("items")?.size ?: 0,
            basePermission = playlist.str("basePermission")?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * The base permission levels of a playlist, as the playlist-permission service names them:
     * who may open the playlist without being a member.
     */
    object PlaylistPermission {
        /** Anyone with the link can open the playlist (a public playlist). */
        const val PUBLIC = "VIEWER"

        /** Only the owner and members can open it (a private playlist). */
        const val PRIVATE = "BLOCKED"

        /** Anyone with the link can add songs (a collaborative playlist). */
        const val COLLABORATIVE = "CONTRIBUTOR"
    }

    /**
     * Reads the base permission of [playlistId] ([PlaylistPermission]) with the signed-in user's
     * token: from the playlist itself, else from the playlist-permission service. Null when
     * neither reports it.
     */
    suspend fun playlistBasePermission(playlistId: String): Result<String?> =
        runCatching {
            playlistAccess(playlistId).getOrNull()?.basePermission?.let { return@runCatching it }
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/playlist-permission/v1/playlist/$playlistId/permission/base",
            ) {
                header("Authorization", "Bearer $token")
                header("Accept", "application/json")
            }
            hooks.recordNetworkRequest("playlist-permission", playlistId, response.status.value)
            if (response.status.value !in 200..299) return@runCatching null
            parseBasePermission(response.bodyAsText())
        }

    /** The revision of [playlistId]'s current base permission, or null when it has none yet. */
    private suspend fun baseRevision(token: String, url: String, playlistId: String): String? {
        val response = gqlClient.get(url) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
        }
        hooks.recordNetworkRequest("playlist-permission", playlistId, response.status.value)
        if (response.status.value !in 200..299) return null
        return parseBaseRevision(response.bodyAsText())
    }

    /** Reads the revision from a playlist-permission answer, in the same places as [parseBasePermission]. */
    internal fun parseBaseRevision(text: String): String? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        return sequenceOf(root, root.obj("permission"), root.obj("basePermission"), root.obj("resultingPermission"))
            .filterNotNull()
            .firstNotNullOfOrNull { it.str("revision")?.takeIf(String::isNotBlank) }
    }

    /**
     * Reads a permission level from a playlist-permission answer: a bare permission
     * (`{"permissionLevel":…}`) or one wrapped in `permission`, `basePermission` or
     * `resultingPermission`.
     */
    internal fun parseBasePermission(text: String): String? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val holder = sequenceOf(root, root.obj("permission"), root.obj("basePermission"), root.obj("resultingPermission"))
            .filterNotNull()
            .firstOrNull { !it.str("permissionLevel").isNullOrBlank() }
        return holder?.str("permissionLevel")
    }

    /**
     * Makes [playlistId] public or private as the web player's "Make public" and "Make private"
     * do: the playlist-permission service sets the base permission to [PlaylistPermission.PUBLIC]
     * or [PlaylistPermission.PRIVATE]. A playlist made private is also taken off the user's
     * profile when the library lists it there; that second step is logged and does not fail the
     * change. Only the owner may do this.
     */
    suspend fun setPlaylistPublic(playlistId: String, public: Boolean): Result<Unit> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val level = if (public) PlaylistPermission.PUBLIC else PlaylistPermission.PRIVATE
            val url = "https://spclient.wg.spotify.com/playlist-permission/v1/playlist/$playlistId/permission/base"
            // Once a base permission has been set, the service accepts a change only with the
            // revision it was read at (it answers 409 otherwise), so the current one is read first.
            suspend fun send(revision: String?): io.ktor.client.statement.HttpResponse {
                val body = buildJsonObject {
                    put("permissionLevel", level)
                    if (!revision.isNullOrBlank()) put("revision", revision)
                }.toString()
                var answer = gqlClient.request(url) {
                    method = HttpMethod.Put
                    header("Authorization", "Bearer $token")
                    header("Accept", "application/json")
                    setBody(TextContent(body, ContentType.Application.Json.withParameter("charset", "UTF-8")))
                }
                if (answer.status.value == 404 || answer.status.value == 405) {
                    // The service has taken this change as a POST as well; try it once.
                    answer = gqlClient.post(url) {
                        header("Authorization", "Bearer $token")
                        header("Accept", "application/json")
                        setBody(TextContent(body, ContentType.Application.Json.withParameter("charset", "UTF-8")))
                    }
                }
                return answer
            }
            var response = send(baseRevision(token, url, playlistId))
            if (response.status.value == 409) {
                log("W", "setPlaylistPublic($playlistId): 409, reading the revision again")
                response = send(baseRevision(token, url, playlistId))
            }
            hooks.recordNetworkRequest("playlist-visibility", playlistId, response.status.value)
            if (response.status.value !in 200..299) {
                throw SpotifyException(response.status.value, "base permission HTTP ${response.status.value}: ${response.bodyAsText().take(160)}")
            }
            log("D", "setPlaylistPublic($playlistId, $public) OK")
            if (!public) {
                runCatching { removeFromProfile(token, playlistId) }
                    .onFailure { log("W", "setPlaylistPublic($playlistId): profile listing kept: ${it.message}") }
            }
        }

    /**
     * Clears the "public" item attribute of [playlistId] in the user's rootlist, which is what
     * lists a playlist on the profile. The rootlist is read first so the change names the
     * playlist's current position and the revision it was read at; nothing is sent when the
     * playlist is not listed on the profile.
     */
    private suspend fun removeFromProfile(token: String, playlistId: String) {
        val user = java.net.URLEncoder.encode(currentUserId(), "UTF-8")
        val uri = "spotify:playlist:$playlistId"
        val listed = gqlClient.get(
            "https://spclient.wg.spotify.com/playlist/v2/user/$user/rootlist?decorate=revision,attributes&from=0&length=10000",
        ) {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
        }
        hooks.recordNetworkRequest("playlist-rootlist-read", playlistId, listed.status.value)
        if (listed.status.value !in 200..299) throw SpotifyException(listed.status.value, "rootlist read HTTP ${listed.status.value}")
        val entry = profileEntry(listed.bodyAsText(), uri) ?: return
        val changed = gqlClient.post("https://spclient.wg.spotify.com/playlist/v2/user/$user/rootlist/changes") {
            header("Authorization", "Bearer $token")
            setBody(TextContent(profileRemovalChanges(entry).toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
        }
        hooks.recordNetworkRequest("playlist-unpublish", playlistId, changed.status.value)
        if (changed.status.value !in 200..299) throw SpotifyException(changed.status.value, "rootlist change HTTP ${changed.status.value}")
    }

    /** Where a playlist listed on the profile sits in the rootlist, and the revision it was read at. */
    internal data class ProfileEntry(val revision: String, val index: Int, val uri: String)

    /**
     * Finds [uri] in a rootlist answer and returns its position when its "public" item attribute
     * is set. Null when the playlist is missing, not listed on the profile, or the answer has no
     * revision to base a change on.
     */
    internal fun profileEntry(rootlist: String, uri: String): ProfileEntry? {
        val root = runCatching { json.parseToJsonElement(rootlist).jsonObject }.getOrNull() ?: return null
        val revision = root.str("revision")?.takeIf { it.isNotBlank() } ?: return null
        val contents = root.obj("contents") ?: return null
        val items = contents.arr("items") ?: return null
        val at = items.indexOfFirst { runCatching { it.jsonObject.str("uri") }.getOrNull() == uri }
        if (at < 0) return null
        if (items[at].jsonObject.obj("attributes")?.bool("public") != true) return null
        return ProfileEntry(revision, (contents.int("pos") ?: 0) + at, uri)
    }

    /** The rootlist change that clears the "public" item attribute at [entry]'s position. */
    internal fun profileRemovalChanges(entry: ProfileEntry): JsonObject = buildJsonObject {
        put("baseRevision", entry.revision)
        putJsonArray("deltas") {
            add(
                buildJsonObject {
                    putJsonArray("ops") {
                        add(
                            buildJsonObject {
                                put("kind", 5)
                                putJsonObject("updateItemAttributes") {
                                    put("index", entry.index)
                                    putJsonObject("newAttributes") {
                                        putJsonObject("values") { put("public", false) }
                                        putJsonArray("noValue") {}
                                    }
                                }
                            },
                        )
                    }
                    putJsonObject("info") {
                        putJsonObject("source") { put("client", 5) }
                    }
                },
            )
        }
        put("wantResultingRevisions", false)
        put("wantSyncResult", false)
        putJsonArray("nonces") {}
    }

    /**
     * Reads the adding user of each playlist item in [items] (the `items` array of a
     * fetchPlaylist content page). The smallest avatar picture is kept, since it is shown small.
     */
    internal fun parsePlaylistAdders(items: JsonArray): List<PlaylistAdder> =
        items.mapNotNull { element ->
            val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            val user = item.obj("addedBy")?.obj("data") ?: return@mapNotNull null
            if (user.str("__typename") != "User") return@mapNotNull null
            val wrapper = item.obj("itemV2")
            val itemUri = wrapper?.str("_uri") ?: wrapper?.obj("data")?.str("uri") ?: return@mapNotNull null
            val name = user.str("name")?.takeIf { it.isNotBlank() } ?: user.str("username").orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val avatar = user.obj("avatar")?.arr("sources")
                ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                ?.filter { !it.str("url").isNullOrBlank() }
                ?.minByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 10_000 }
                ?.str("url").orEmpty()
            PlaylistAdder(
                itemUri = itemUri,
                uid = item.str("uid"),
                userUri = user.str("uri").orEmpty(),
                name = name,
                image = avatar,
            )
        }

    /**
     * Replaces the cover picture of [playlistId] with [jpeg], in the three steps the web player
     * uses: the picture is uploaded to the image service, registered with the playlist, and
     * then set as the playlist's picture attribute.
     */
    suspend fun setPlaylistCover(playlistId: String, jpeg: ByteArray): Result<Unit> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val uploaded = gqlClient.post("https://image-upload.spotify.com/v4/playlist") {
                header("Authorization", "Bearer $token")
                setBody(io.ktor.http.content.ByteArrayContent(jpeg, ContentType.Image.JPEG))
            }
            hooks.recordNetworkRequest("playlist-image-upload", playlistId, uploaded.status.value)
            val uploadText = uploaded.bodyAsText()
            if (uploaded.status.value !in 200..299) {
                throw SpotifyException(uploaded.status.value, "image upload HTTP ${uploaded.status.value}")
            }
            val uploadToken = runCatching { json.parseToJsonElement(uploadText).jsonObject.str("uploadToken") }.getOrNull()
                ?: throw SpotifyException(500, "image upload returned no token")

            val registerBody = buildJsonObject { put("uploadToken", uploadToken) }
            val registered = gqlClient.post("https://spclient.wg.spotify.com/playlist/v2/playlist/$playlistId/register-image") {
                header("Authorization", "Bearer $token")
                setBody(TextContent(registerBody.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
            }
            hooks.recordNetworkRequest("playlist-image-register", playlistId, registered.status.value)
            val registerText = registered.bodyAsText()
            if (registered.status.value !in 200..299) {
                throw SpotifyException(registered.status.value, "image register HTTP ${registered.status.value}")
            }
            val picture = runCatching { json.parseToJsonElement(registerText).jsonObject.str("picture") }.getOrNull()
                ?: throw SpotifyException(500, "image register returned no picture")

            postListAttributes(
                playlistId = playlistId,
                token = token,
                category = "playlist-image-set",
                values = buildJsonObject {
                    put("picture", picture)
                    putJsonArray("formatAttributes") {}
                    putJsonArray("pictureSize") {}
                },
                noValue = emptyList(),
            )
            log("D", "setPlaylistCover: updated $playlistId (${jpeg.size} bytes)")
        }

    /**
     * A link that invites people to add songs to [playlistId]: a contributor grant from the
     * playlist permission service, valid for seven days, appended to the playlist's address.
     */
    suspend fun playlistInviteLink(playlistId: String): Result<String> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val body = buildJsonObject {
                putJsonObject("permission") { put("permissionLevel", "CONTRIBUTOR") }
                put("ttlMs", 604_800_000L)
            }
            val response = gqlClient.post(
                "https://spclient.wg.spotify.com/playlist-permission/v1/playlist/$playlistId/permission-grant",
            ) {
                header("Authorization", "Bearer $token")
                setBody(TextContent(body.toString(), ContentType.Application.Json.withParameter("charset", "UTF-8")))
            }
            hooks.recordNetworkRequest("playlist-invite", playlistId, response.status.value)
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                throw SpotifyException(response.status.value, "permission grant HTTP ${response.status.value}")
            }
            val grant = runCatching { json.parseToJsonElement(text).jsonObject.str("token") }.getOrNull()
                ?: throw SpotifyException(500, "permission grant returned no token")
            "https://open.spotify.com/playlist/$playlistId?pt=" + java.net.URLEncoder.encode(grant, "UTF-8")
        }

    /**
     * Reference to a specific item inside a playlist, needed for removal/reorder.
     */
    data class PlaylistItemRef(
        val uri: String,
        val uid: String,
    )

    // ── Liked Songs (GQL: fetchLibraryTracks) ───────────────────────────

    suspend fun likedSongs(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifySavedTrack>> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("offset", offset)
                    put("limit", limit)
                }

            val response =
                graphqlPost(
                    operationName = "fetchLibraryTracks",
                    variables = vars,
                )

            val tracksData =
                response.obj("data")?.obj("me")?.obj("library")?.obj("tracks")
                    ?: throw SpotifyException(500, "Invalid fetchLibraryTracks response")

            val savedTracks =
                tracksData.arr("items")?.mapNotNull { elem ->
                    val trackWrapper = elem.jsonObject.obj("track") ?: return@mapNotNull null
                    val trackData = trackWrapper.obj("data") ?: return@mapNotNull null
                    val wrapperUri = trackWrapper.str("_uri") ?: trackWrapper.str("uri")
                    SpotifySavedTrack(track = parseGqlTrack(trackData, uriOverride = wrapperUri))
                } ?: emptyList()

            SpotifyPaging(
                items = savedTracks,
                total = tracksData.int("totalCount") ?: 0,
                limit = limit,
                offset = offset,
            )
        }

    // ── Library Mutations (GQL: addToLibrary / removeFromLibrary) ──────

    /**
     * Saves tracks/albums/playlists to the user's Spotify library (like).
     * @param uris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun addToLibrary(uris: List<String>): Result<Unit> =
        runCatching {
            val vars = buildJsonObject {
                putJsonArray("libraryItemUris") {
                    uris.forEach { add(it) }
                }
            }
            graphqlPost(
                operationName = "addToLibrary",
                variables = vars,
            )
            log("D", "addToLibrary: added ${uris.size} items")
        }

    /**
     * Removes tracks/albums/playlists from the user's Spotify library (unlike).
     * @param uris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun removeFromLibrary(uris: List<String>): Result<Unit> =
        runCatching {
            val vars = buildJsonObject {
                putJsonArray("libraryItemUris") {
                    uris.forEach { add(it) }
                }
            }
            graphqlPost(
                operationName = "removeFromLibrary",
                variables = vars,
            )
            log("D", "removeFromLibrary: removed ${uris.size} items")
        }

    // ── Top Tracks (REST fallback — no GQL equivalent) ──────────────────

    suspend fun topTracks(
        timeRange: String = "medium_term",
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyTrack>> =
        runCatching {
            authenticatedGet("me/top/tracks", failFastOn429 = true) {
                parameter("time_range", timeRange)
                parameter("limit", limit)
                parameter("offset", offset)
            }
        }

    // ── Top Artists (REST fallback — no GQL equivalent) ─────────────────

    suspend fun topArtists(
        timeRange: String = "medium_term",
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyArtist>> =
        runCatching {
            authenticatedGet("me/top/artists", failFastOn429 = true) {
                parameter("time_range", timeRange)
                parameter("limit", limit)
                parameter("offset", offset)
            }
        }

    // ── Single track (REST: GET tracks/{id}) ────────────────────────────
    // Used to resolve a full SpotifyTrack (artists, album, popularity) from a
    // bare track id — e.g. to seed the recommendation engine.
    suspend fun track(trackId: String): Result<SpotifyTrack> =
        runCatching {
            authenticatedGet<SpotifyTrack>("tracks/$trackId", allowPublicToken = true)
        }

    // ── Track metadata in batches (GQL: decorateContextTracks) ──────────

    /**
     * Name, artists (with ids), album (with id, name and cover art) and length of up to
     * [TRACKS_PER_DECORATE] tracks in one catalog request. This is the query the web player uses
     * to fill in the rows of a context. It answers for the anonymous catalog token too, so it can
     * be used before or without a sign-in. Ids that Spotify does not return are left out of the
     * result.
     */
    suspend fun tracksMetadata(trackIds: List<String>): Result<List<SpotifyTrack>> =
        runCatching {
            val ids = trackIds.filter { it.isNotBlank() }.distinct()
            require(ids.size <= TRACKS_PER_DECORATE) { "At most $TRACKS_PER_DECORATE tracks per request" }
            if (ids.isEmpty()) return@runCatching emptyList()
            val response = graphqlPost(
                operationName = "decorateContextTracks",
                variables = buildJsonObject {
                    putJsonArray("uris") { ids.forEach { add("spotify:track:$it") } }
                },
                allowPublicToken = true,
            )
            response.obj("data")?.arr("tracks").orEmpty().mapNotNull { element ->
                val data = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                if (data.str("__typename") != "Track") return@mapNotNull null
                parseGqlTrack(data).takeIf { it.id.isNotBlank() }
            }
        }

    /** The most tracks [tracksMetadata] sends in one request. */
    const val TRACKS_PER_DECORATE = 50

    // ── The account's top artists and tracks (GQL: userTopContent) ──────

    /** The account's top artists and tracks for one time range, in Spotify's order. */
    data class TopContent(
        val artists: List<SpotifyArtist>,
        val tracks: List<SpotifyTrack>,
    )

    /**
     * The signed-in account's top artists and tracks, as the web player's profile page shows
     * them. [timeRange] is `SHORT_TERM` (about four weeks), `MID_TERM` (about six months) or
     * `LONG_TERM` (about a year). Spotify returns a ranking, not listening time or play counts.
     *
     * Needs the account's own token: the anonymous catalog token is refused for this query.
     * When the catalog query fails for any reason other than a missing sign-in, the REST
     * endpoints `me/top/artists` and `me/top/tracks` are asked instead.
     */
    suspend fun userTopContent(
        timeRange: String,
        artistLimit: Int = 10,
        trackLimit: Int = 10,
    ): Result<TopContent> =
        runCatching {
            try {
                val response = graphqlPost(
                    operationName = "userTopContent",
                    variables = buildJsonObject {
                        put("includeTopArtists", artistLimit > 0)
                        putJsonObject("topArtistsInput") {
                            put("offset", 0)
                            put("limit", artistLimit.coerceAtLeast(1))
                            put("sortBy", "AFFINITY")
                            put("timeRange", timeRange)
                        }
                        put("includeTopTracks", trackLimit > 0)
                        putJsonObject("topTracksInput") {
                            put("offset", 0)
                            put("limit", trackLimit.coerceAtLeast(1))
                            put("sortBy", "AFFINITY")
                            put("timeRange", timeRange)
                        }
                    },
                )
                val profile = response.obj("data")?.obj("me")?.obj("profile")
                    ?: throw SpotifyException(401, "userTopContent returned no profile")
                parseTopContent(profile)
            } catch (e: SpotifyException) {
                if (e.statusCode == 401) throw e
                log("W", "GQL userTopContent failed, falling back to REST: ${e.message}")
                val restRange = when (timeRange) {
                    "SHORT_TERM" -> "short_term"
                    "LONG_TERM" -> "long_term"
                    else -> "medium_term"
                }
                TopContent(
                    artists = if (artistLimit > 0) {
                        topArtists(restRange, artistLimit).getOrThrow().items
                    } else {
                        emptyList()
                    },
                    tracks = if (trackLimit > 0) {
                        topTracks(restRange, trackLimit).getOrThrow().items
                    } else {
                        emptyList()
                    },
                )
            }
        }

    /** Reads the `topArtists` and `topTracks` pages of a `userTopContent` profile. */
    private fun parseTopContent(profile: JsonObject): TopContent {
        val artists = profile.obj("topArtists")?.arr("items").orEmpty().mapNotNull { element ->
            val data = runCatching { element.jsonObject.obj("data") }.getOrNull() ?: return@mapNotNull null
            if (data.str("__typename") != "Artist") return@mapNotNull null
            val uri = data.str("uri") ?: return@mapNotNull null
            SpotifyArtist(
                id = uri.substringAfterLast(":"),
                name = data.obj("profile")?.str("name") ?: "",
                images = parseGqlImages(data.obj("visuals")?.obj("avatarImage")?.arr("sources")),
                uri = uri,
            )
        }
        val tracks = profile.obj("topTracks")?.arr("items").orEmpty().mapNotNull { element ->
            val data = runCatching { element.jsonObject.obj("data") }.getOrNull() ?: return@mapNotNull null
            if (data.str("__typename") != "Track") return@mapNotNull null
            parseGqlTrack(data).takeIf { it.id.isNotBlank() }
        }
        return TopContent(artists, tracks)
    }

    // ── Audio analysis (REST: GET audio-analysis/{id}) ──────────────────
    /**
     * Beat, bar, section, segment and loudness analysis for a track. The request fails on the first
     * HTTP 429 response instead of waiting and retrying.
     */
    suspend fun audioAnalysis(trackId: String): Result<SpotifyAudioAnalysis> =
        runCatching {
            authenticatedGet<SpotifyAudioAnalysis>("audio-analysis/$trackId", failFastOn429 = true)
        }

    // ── Podcasts (REST) ─────────────────────────────────────────────────
    // Catalog search + a show's episode list via the stable REST Web API. Uses
    // the same web bearer token as track/artist reads; episodes play through the
    // hidden Spotify web player (SpotifyWebPlayer.playEpisode).
    /**
     * Searches podcasts. A result that the host prefetched for [query] is used when available;
     * otherwise the request is sent by [searchPodcastsUncached].
     */
    suspend fun searchPodcasts(query: String, limit: Int = 20): Result<SpotifyPodcastSearchResult> =
        hooks.takePrefetchedPodcastSearch(query, limit) ?: searchPodcastsUncached(query, limit)

    /**
     * Podcast search for host code that reaches this object from Java. The Kotlin function returns
     * [Result], an inline class, so its JVM name carries a compiler hash that differs between
     * builds; this wrapper returns [Any] and keeps a stable name for the reflective call.
     */
    suspend fun searchPodcastsForHost(query: String, limit: Int): Any? = searchPodcasts(query, limit)

    /** Sends the podcast search request, without using a prefetched result. */
    suspend fun searchPodcastsUncached(query: String, limit: Int): Result<SpotifyPodcastSearchResult> =
        runCatching {
            authenticatedGet<com.metrolist.spotify.models.SpotifyPodcastSearchResult>(
                "search",
                allowPublicToken = true,
            ) {
                parameter("q", query)
                parameter("type", "show,episode")
                parameter("limit", limit)
                parameter("market", if (accessToken.isNullOrBlank()) "US" else "from_token")
            }
        }

    suspend fun showEpisodes(showId: String, limit: Int = 50): Result<SpotifyPaging<com.metrolist.spotify.models.SpotifyEpisode>> =
        runCatching {
            authenticatedGet<SpotifyPaging<com.metrolist.spotify.models.SpotifyEpisode>>(
                "shows/$showId/episodes",
                allowPublicToken = true,
            ) {
                parameter("limit", limit)
                parameter("market", if (accessToken.isNullOrBlank()) "US" else "from_token")
            }
        }

    suspend fun show(showId: String): Result<com.metrolist.spotify.models.SpotifyShow> =
        runCatching {
            authenticatedGet<com.metrolist.spotify.models.SpotifyShow>(
                "shows/$showId",
                allowPublicToken = true,
            ) {
                parameter("market", if (accessToken.isNullOrBlank()) "US" else "from_token")
            }
        }

    /**
     * Shows matching [query] from the catalog search: podcasts, or audiobooks when [audiobooks]
     * is true. Used for the Podcasts and Audiobooks home filters when the account's home feed
     * offers no such filter.
     */
    suspend fun searchShows(
        query: String,
        audiobooks: Boolean,
        limit: Int = 12,
    ): Result<List<com.metrolist.spotify.models.SpotifyHomeFeedItem.Show>> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("searchTerm", query)
                    put("offset", 0)
                    put("limit", limit)
                    put("numberOfTopResults", 5)
                    put("includeAudiobooks", true)
                    put("includeArtistHasConcertsField", false)
                    put("includePreReleases", false)
                    put("includeLocalConcertsField", false)
                    put("includeAuthors", false)
                }
            val searchData =
                graphqlPost(operationName = "searchDesktop", variables = vars, allowPublicToken = true)
                    .obj("data")?.obj("searchV2")
                    ?: throw SpotifyException(500, "Invalid searchDesktop response")
            val section = searchData.obj(if (audiobooks) "audiobooks" else "podcasts")
            section?.arr("items").orEmpty().mapNotNull { element ->
                val row = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                val data = row.obj("data") ?: row.obj("item")?.obj("data") ?: return@mapNotNull null
                parseHomeShow(data)?.let { if (audiobooks) it.copy(audiobook = true) else it }
            }.distinctBy { it.id }
        }

    // ── Podcasts (GQL and soundfinder) ─────────────────────────────────
    // The show page, its episode list, single episodes and the followed shows use the same catalog
    // queries as the web player. The listening state (position, finished) comes with each episode.

    /** A show's details: name, publisher, description, cover, rating, topics and follow state. */
    suspend fun showDetails(showId: String): Result<com.metrolist.spotify.models.SpotifyShowDetails> =
        runCatching {
            val vars = buildJsonObject {
                put("uri", "spotify:show:$showId")
                put("includeContentCapabilityTrait", true)
                put("includeEpisodeContentRatingsV2", true)
            }
            val response = graphqlPost("queryShowMetadataV2", vars, allowPublicToken = true)
            val data = response.obj("data")?.obj("podcastUnionV2")
                ?: throw SpotifyException(500, "Invalid queryShowMetadataV2 response")
            parseGqlShow(data) ?: throw SpotifyException(404, "Show $showId not found")
        }

    /** One page of a show's episodes, newest first. */
    suspend fun showEpisodePage(
        showId: String,
        offset: Int = 0,
        limit: Int = 50,
    ): Result<com.metrolist.spotify.models.SpotifyEpisodePage> =
        runCatching {
            val vars = buildJsonObject {
                put("uri", "spotify:show:$showId")
                put("offset", offset)
                put("limit", limit)
                put("includeEpisodeContentRatingsV2", true)
            }
            val response = graphqlPost("queryPodcastEpisodes", vars, allowPublicToken = true)
            val episodes = response.obj("data")?.obj("podcastUnionV2")?.obj("episodesV2")
                ?: throw SpotifyException(500, "Invalid queryPodcastEpisodes response")
            val rows = episodes.arr("items").orEmpty()
            val items = rows.mapNotNull { row ->
                row.jsonObject.obj("entity")?.obj("data")?.let { parseGqlEpisode(it) }
            }
            val total = episodes.int("totalCount") ?: (offset + rows.size)
            val next = episodes.obj("pagingInfo")?.int("nextOffset")
                ?: (offset + rows.size).takeIf { rows.isNotEmpty() && it < total }
            com.metrolist.spotify.models.SpotifyEpisodePage(items, total, next)
        }

    /** A single episode with its show and listening state. */
    suspend fun episodeDetails(episodeId: String): Result<com.metrolist.spotify.models.SpotifyEpisodeDetails> =
        runCatching {
            val vars = buildJsonObject {
                put("uri", "spotify:episode:$episodeId")
                put("includeEpisodeContentRatingsV2", true)
            }
            val response = graphqlPost("getEpisodeOrChapter", vars, allowPublicToken = true)
            val data = response.obj("data")?.obj("episodeUnionV2")
                ?: throw SpotifyException(500, "Invalid getEpisodeOrChapter response")
            parseGqlEpisode(data) ?: throw SpotifyException(404, "Episode $episodeId not found")
        }

    // ── Podcast Now Playing: transcript, chapters and comments ────────
    // These calls return the service's JSON as received; the app module turns it into its own
    // models. Field names follow the web player's Now Playing view for episodes.

    /**
     * The web player's Now Playing query for an episode (`queryNpvEpisode`): the show, the
     * description with links and the list of transcripts.
     */
    suspend fun episodeNowPlaying(episodeId: String): Result<JsonObject> =
        runCatching {
            val vars = buildJsonObject { put("uri", "spotify:episode:$episodeId") }
            graphqlPost("queryNpvEpisode", vars, allowPublicToken = true)
        }

    /**
     * The read-along transcript of an episode from spclient's `transcript-read-along/v2`
     * endpoint, as JSON text, with sentences of at most 100 characters as the web player asks
     * for. Returns null when the episode has no transcript (HTTP 404). Needs the signed-in
     * session; the anonymous catalog token is refused.
     */
    suspend fun episodeTranscript(episodeId: String): Result<String?> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/transcript-read-along/v2/episode/$episodeId" +
                    "?format=json&maxSentenceLength=100&excludeCC=false",
            ) {
                header("Authorization", "Bearer $token")
                header("Accept", "application/json")
            }
            hooks.recordNetworkRequest("transcript", episodeId, response.status.value)
            when (response.status.value) {
                in 200..299 -> response.bodyAsText()
                404 -> null
                else -> throw SpotifyException(response.status.value, "transcript HTTP ${response.status.value}")
            }
        }

    /**
     * The chapters of an episode, as the JSON of spclient's context resolver for the list
     * `spotify:list:podcast-chapters:<episode uri>` that the web player reads. Returns null when
     * the episode has no chapters (HTTP 404). Needs the signed-in session.
     */
    suspend fun episodeChapters(episodeId: String): Result<String?> =
        runCatching {
            val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
            val list = "spotify:list:podcast-chapters:" +
                java.net.URLEncoder.encode("spotify:episode:$episodeId", "UTF-8")
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/context-resolve/v1/" + java.net.URLEncoder.encode(list, "UTF-8"),
            ) {
                header("Authorization", "Bearer $token")
                header("Accept", "application/json")
            }
            hooks.recordNetworkRequest("chapters", episodeId, response.status.value)
            when (response.status.value) {
                in 200..299 -> response.bodyAsText()
                404 -> null
                else -> throw SpotifyException(response.status.value, "chapters HTTP ${response.status.value}")
            }
        }

    /**
     * One page of the listener comments on an episode (`getCommentsForEntity`). [pageToken] is
     * the `nextPageToken` of the previous page, or null for the first. Needs the signed-in session.
     */
    suspend fun episodeComments(episodeId: String, pageToken: String? = null): Result<JsonObject> =
        runCatching {
            val vars = buildJsonObject {
                put("uri", "spotify:episode:$episodeId")
                put("token", pageToken)
            }
            graphqlPost("getCommentsForEntity", vars)
        }

    /** One page of the replies to a comment (`getReplies`). */
    suspend fun commentReplies(commentUri: String, pageToken: String? = null): Result<JsonObject> =
        runCatching {
            val vars = buildJsonObject {
                put("commentUri", commentUri)
                put("pageToken", pageToken)
            }
            graphqlPost("getReplies", vars)
        }

    /**
     * Publishes a comment by the signed-in account on an episode (`addComment`). Returns true
     * when the service reports success. Called only when the listener sends a comment.
     */
    suspend fun addEpisodeComment(episodeId: String, text: String): Result<Boolean> =
        runCatching {
            val vars = buildJsonObject {
                put("entityUri", "spotify:episode:$episodeId")
                put("text", text)
            }
            val result = graphqlPost("addComment", vars).obj("data")?.obj("createComment")
            result?.str("__typename") == "SuccessCreateComment" && result.bool("success") == true
        }

    /** Publishes a reply by the signed-in account to a comment (`addCommentReply`). */
    suspend fun addCommentReply(commentUri: String, text: String): Result<Boolean> =
        runCatching {
            val vars = buildJsonObject {
                put("commentUri", commentUri)
                put("text", text)
            }
            val result = graphqlPost("addCommentReply", vars).obj("data")?.obj("createCommentReply")
            result?.str("__typename") == "SuccessCreateCommentReply" && result.bool("success") == true
        }

    /**
     * Sets the signed-in account's reaction on a comment to [reactionUnicode]
     * (`addCommentReaction`), or removes it when null (`deleteCommentReaction`).
     */
    suspend fun setCommentReaction(commentUri: String, reactionUnicode: String?): Result<Boolean> =
        runCatching {
            if (reactionUnicode == null) {
                val vars = buildJsonObject { put("commentUri", commentUri) }
                graphqlPost("deleteCommentReaction", vars).obj("data")?.obj("deleteCommentReaction")
                    ?.str("__typename") == "SuccessDeleteCommentReaction"
            } else {
                val vars = buildJsonObject {
                    put("commentUri", commentUri)
                    put("reactionUnicode", reactionUnicode)
                }
                val result = graphqlPost("addCommentReaction", vars).obj("data")?.obj("putCommentReaction")
                result?.str("__typename") == "SuccessPutCommentReaction" && result.bool("success") == true
            }
        }

    /**
     * Where an episode's audio is published. The web player's soundfinder endpoint reports, per
     * episode, whether the publisher's own file may be used and its address; an HTTP 404 means
     * the episode has no audio there. Episodes without such a file return a null [url].
     */
    suspend fun episodeAudio(episodeId: String): Result<com.metrolist.spotify.models.SpotifyEpisodeAudio> =
        runCatching {
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/soundfinder/v1/unauth/episode/$episodeId/com.widevine.alpha",
            ) {
                accessToken?.let { header("Authorization", "Bearer $it") }
                header("Accept", "application/json")
            }
            hooks.recordNetworkRequest("spclient", "soundfinder", response.status.value)
            if (response.status == HttpStatusCode.NotFound) {
                return@runCatching com.metrolist.spotify.models.SpotifyEpisodeAudio()
            }
            if (response.status.value !in 200..299) {
                throw SpotifyException(response.status.value, "soundfinder HTTP ${response.status.value}")
            }
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val pass = root.str("passthrough")?.uppercase().orEmpty().ifBlank { "NONE" }
            val url = root.str("passthroughUrl")?.takeIf { it.startsWith("http") && pass != "NONE" }
            val copies = root.arr("url").orEmpty().mapNotNull { element ->
                runCatching { element.jsonPrimitive.content }.getOrNull()?.takeIf { it.startsWith("https://") }
            }
            com.metrolist.spotify.models.SpotifyEpisodeAudio(
                url, pass, root.str("format").orEmpty(),
                copyUrls = copies,
                fileId = root.str("fileId").orEmpty().takeIf { it.matches(Regex("[0-9a-f]{40}")) }.orEmpty(),
            )
        }

    /**
     * The shows in the listener's library, read page by page up to [maxItems]. When the library's
     * podcast filter returns nothing (its name differs between accounts), the unfiltered library
     * is read and its shows are kept.
     */
    suspend fun followedShows(maxItems: Int = 500): Result<List<com.metrolist.spotify.models.SpotifyShowDetails>> =
        runCatching {
            val filtered = libraryShows(listOf("Podcasts"), maxItems)
            if (filtered.isNotEmpty()) filtered else libraryShows(emptyList(), maxItems)
        }

    private suspend fun libraryShows(filters: List<String>, maxItems: Int): List<com.metrolist.spotify.models.SpotifyShowDetails> {
        val out = LinkedHashMap<String, com.metrolist.spotify.models.SpotifyShowDetails>()
        var offset = 0
        val pageSize = 50
        while (offset < maxItems) {
            val vars = buildJsonObject {
                putJsonArray("filters") { filters.forEach { add(it) } }
                put("order", null as String?)
                put("textFilter", "")
                putJsonArray("features") {
                    add("LIKED_SONGS")
                    add("YOUR_EPISODES_V2")
                    add("PRERELEASES")
                    add("EVENTS")
                }
                put("limit", pageSize)
                put("offset", offset)
                put("flatten", false)
                putJsonArray("expandedFolders") {}
                put("folderUri", null as String?)
                put("includeFoldersWhenFlattening", true)
            }
            val library = graphqlPost("libraryV3", vars).obj("data")?.obj("me")?.obj("libraryV3")
                ?: throw SpotifyException(500, "Invalid libraryV3 response")
            val rows = library.arr("items").orEmpty()
            for (row in rows) {
                val wrapper = row.jsonObject.obj("item") ?: continue
                val uri = wrapper.str("_uri") ?: wrapper.obj("data")?.str("uri") ?: continue
                if (!uri.startsWith("spotify:show:")) continue
                val data = wrapper.obj("data") ?: continue
                parseGqlShow(data, uri)?.let { out[it.id] = it.copy(saved = true) }
            }
            val total = library.int("totalCount") ?: 0
            val next = library.obj("pagingInfo")?.int("nextOffset")
            offset = when {
                rows.isEmpty() -> break
                next != null && next > offset -> next
                else -> offset + rows.size
            }
            if (offset >= total) break
        }
        return out.values.toList()
    }

    private fun parseGqlShow(data: JsonObject, uriOverride: String? = null): com.metrolist.spotify.models.SpotifyShowDetails? {
        val uri = uriOverride ?: data.str("uri") ?: return null
        val rating = data.obj("rating")?.obj("averageRating")?.get("average")
            ?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        val audiobook = data.str("__typename") == "Audiobook" || data.str("mediaType") == "AUDIOBOOK"
        val authors = gqlPeople(data, "authorsV2", "authors")
        if (audiobook) log("D", "audiobook metadata fields: ${data.keys.sorted().joinToString(",")}")
        return com.metrolist.spotify.models.SpotifyShowDetails(
            id = uri.substringAfterLast(":"),
            name = data.str("name").orEmpty(),
            publisher = data.obj("publisher")?.str("name") ?: data.str("publisher") ?: authors.firstOrNull().orEmpty(),
            // The HTML description keeps the paragraph breaks that the plain one runs together
            // ("Read by …The most …").
            description = (data.str("htmlDescription")?.let(::plainText)?.trim()?.takeIf { it.isNotEmpty() }
                ?: data.str("description")?.trim()).orEmpty(),
            images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
            saved = data.bool("saved") ?: false,
            rating = rating?.takeIf { it > 0 },
            topics = data.obj("topics")?.arr("items").orEmpty().mapNotNull { it.jsonObject.str("title") },
            uri = uri,
            audiobook = audiobook,
            authors = authors,
            narrators = gqlPeople(data, "narratorsV2", "narrators"),
        )
    }

    /**
     * The names in the first of [keys] that lists people. The catalog answers with an array of
     * objects or with an object holding `items`; each entry carries `name`, or `data.name` or
     * `profile.name`.
     */
    private fun gqlPeople(data: JsonObject, vararg keys: String): List<String> {
        for (key in keys) {
            val element = data[key]?.takeIf { it !is JsonNull } ?: continue
            val rows = when (element) {
                is JsonArray -> element
                is JsonObject -> element.arr("items") ?: continue
                else -> continue
            }
            val names = rows.mapNotNull { row ->
                val item = runCatching { row.jsonObject }.getOrNull() ?: return@mapNotNull null
                (item.str("name") ?: item.obj("data")?.str("name") ?: item.obj("profile")?.str("name"))
                    ?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct()
            if (names.isNotEmpty()) return names
        }
        return emptyList()
    }

    /**
     * [html] as plain text: tags removed, common entities decoded and spaces collapsed. Block
     * tags start a new line, and so does a bold lead-in at the very start ("<b>Read by …</b>The
     * …"), which publishers use as a heading.
     */
    internal fun plainText(html: String): String =
        html.replaceFirst(Regex("(?is)^\\s*<(b|strong)>(.{1,100}?)</\\1>"), "$2\n")
            .replace(Regex("(?i)</(p|div|li)>\\s*<(p|div|li)\\b[^>]*>"), "\n")
            .replace(Regex("(?i)<br\\s*/?>|</?p\\b[^>]*>|</?div\\b[^>]*>|</?li\\b[^>]*>|</h[1-6]>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            .replace(Regex("[ \t]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")

    private fun parseGqlEpisode(data: JsonObject): com.metrolist.spotify.models.SpotifyEpisodeDetails? {
        val uri = data.str("uri") ?: return null
        if (!uri.startsWith("spotify:episode:")) return null
        val show = data.obj("podcastV2")?.obj("data")
        val played = data.obj("playedState")
        fun JsonObject.long(key: String): Long? =
            this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
        return com.metrolist.spotify.models.SpotifyEpisodeDetails(
            id = uri.substringAfterLast(":"),
            name = data.str("name").orEmpty(),
            description = data.str("description")?.trim().orEmpty(),
            durationMs = data.obj("duration")?.long("totalMilliseconds") ?: 0L,
            releaseDate = data.obj("releaseDate")?.str("isoString").orEmpty(),
            images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
            showId = show?.str("uri")?.substringAfterLast(":").orEmpty(),
            showName = show?.str("name").orEmpty(),
            showImages = parseGqlImages(show?.obj("coverArt")?.arr("sources")),
            playedPositionMs = played?.long("playPositionMilliseconds") ?: 0L,
            played = played?.str("state") == "COMPLETED",
            explicit = data.obj("contentRating")?.str("label") == "EXPLICIT",
            playable = data.obj("playability")?.bool("playable") ?: true,
            uri = uri,
        )
    }

    // ── Track radio (spclient inspiredby-mix — the web player's autoplay queue) ──

    /**
     * The exact radio queue Spotify's own web player builds after a single track:
     * spclient's inspiredby-mix `seed_to_playlist` resolves the seed track into a
     * station playlist (`spotify:playlist:37i9dQZF1E8…`), whose tracks are then
     * fetched via the regular fetchPlaylist GQL operation. The station usually
     * starts with the seed track itself; callers filter it out as needed.
     */
    suspend fun trackRadio(trackId: String, limit: Int = 50): Result<List<SpotifyTrack>> =
        runCatching {
            val playlistId = trackRadioPlaylistId(trackId).getOrThrow()
            val tracks = playlistTracks(playlistId, limit = limit).getOrThrow()
                .items.mapNotNull { it.track }.filter { it.id.isNotEmpty() }
            log("D", "trackRadio($trackId) OK — station $playlistId, ${tracks.size} tracks")
            tracks
        }

    /**
     * The id of the song radio station playlist for [trackId] (`37i9dQZF1E8…`), as returned by
     * the `seed_to_playlist` endpoint. Used by [trackRadio] and by the "Go to song radio" row on
     * Now Playing, which opens the station as a playlist page.
     */
    suspend fun trackRadioPlaylistId(trackId: String): Result<String> =
        runCatching {
            val token =
                accessToken ?: throw SpotifyException(401, "Not authenticated").also {
                    log("E", "trackRadioPlaylistId($trackId) — no token")
                }
            val response = gqlClient.get(
                "https://spclient.wg.spotify.com/inspiredby-mix/v2/seed_to_playlist/spotify:track:$trackId" +
                    "?response-format=json",
            ) {
                header("Authorization", "Bearer $token")
            }
            if (response.status.value !in 200..299) {
                log("W", "trackRadioPlaylistId($trackId) seed_to_playlist HTTP ${response.status.value}")
                throw SpotifyException(response.status.value, "seed_to_playlist HTTP ${response.status.value}")
            }
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            val playlistUri =
                root.arr("mediaItems")?.firstOrNull()?.jsonObject?.str("uri")
                    ?: throw SpotifyException(500, "No station playlist for $trackId")
            playlistUri.substringAfterLast(":")
        }

    /**
     * Spotify's *own* "you might also like" recommender for a single seed track,
     * via the `internalLinkRecommenderTrack` GQL operation (the SEO recommended
     * tracks shown on a track's web page). This is the cookie-token-compatible
     * replacement for the deprecated REST `/v1/recommendations` endpoint — same
     * backend Spotify uses on open.spotify.com.
     */
    suspend fun recommendedTracks(trackId: String): Result<List<SpotifyTrack>> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:track:$trackId")
                }

            val response =
                graphqlPost(
                    operationName = "internalLinkRecommenderTrack",
                    variables = vars,
                    allowPublicToken = true,
                )

            val items =
                response.obj("data")
                    ?.obj("seoRecommendedTrack")
                    ?.arr("items")
                    ?: JsonArray(emptyList())

            items.mapNotNull { elem ->
                val item = elem.jsonObject
                val trackObj = item.obj("data") ?: return@mapNotNull null
                val uri = item.str("_uri") ?: trackObj.str("uri")
                parseGqlTrack(trackObj, uriOverride = uri).takeIf { it.id.isNotEmpty() }
            }
        }

    // ── Recommendations (REST fallback — no GQL equivalent) ─────────────

    suspend fun recommendations(
        seedTrackIds: List<String> = emptyList(),
        seedArtistIds: List<String> = emptyList(),
        seedGenres: List<String> = emptyList(),
        limit: Int = 50,
    ): Result<SpotifyRecommendations> =
        runCatching {
            authenticatedGet("recommendations") {
                if (seedTrackIds.isNotEmpty()) parameter("seed_tracks", seedTrackIds.joinToString(","))
                if (seedArtistIds.isNotEmpty()) parameter("seed_artists", seedArtistIds.joinToString(","))
                if (seedGenres.isNotEmpty()) parameter("seed_genres", seedGenres.joinToString(","))
                parameter("limit", limit)
            }
        }

    // ── Search (GQL: searchDesktop) ─────────────────────────────────────

    suspend fun search(
        query: String,
        types: List<String> = listOf("track"),
        limit: Int = 20,
        offset: Int = 0,
    ): Result<SpotifySearchResult> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("searchTerm", query)
                    put("offset", offset)
                    put("limit", limit)
                    put("numberOfTopResults", 5)
                    put("includeAudiobooks", true)
                    put("includeArtistHasConcertsField", false)
                    put("includePreReleases", false)
                    put("includeLocalConcertsField", false)
                    put("includeAuthors", false)
                }

            val response =
                graphqlPost(
                    operationName = "searchDesktop",
                    variables = vars,
                    allowPublicToken = true,
                )

            val searchData =
                response.obj("data")?.obj("searchV2")
                    ?: throw SpotifyException(500, "Invalid searchDesktop response")

            log("D", "searchDesktop sections: ${searchData.keys}")
            searchData.obj("podcasts")?.arr("items")?.firstOrNull()?.let { log("D", "PODITEM: ${it.toString().take(700)}") }
            searchData.obj("episodes")?.arr("items")?.firstOrNull()?.let { log("D", "EPITEM: ${it.toString().take(700)}") }
            searchData.obj("audiobooks")?.arr("items")?.firstOrNull()?.let { log("D", "ABITEM: ${it.toString().take(700)}") }

            val tracksSection = searchData.obj("tracksV2")
            val trackItems =
                tracksSection?.arr("items")?.mapNotNull { elem ->
                    val itemWrapper = elem.jsonObject.obj("item") ?: return@mapNotNull null
                    if (itemWrapper.str("__typename") != "TrackResponseWrapper") return@mapNotNull null
                    val data = itemWrapper.obj("data") ?: return@mapNotNull null
                    if (data.str("__typename") != "Track") return@mapNotNull null
                    val wrapperUri = itemWrapper.str("_uri") ?: itemWrapper.str("uri")
                    parseGqlTrack(data, uriOverride = wrapperUri)
                } ?: emptyList()

            val albumsSection = searchData.obj("albumsV2")
            val albumItems =
                albumsSection?.arr("items")?.mapNotNull { elem ->
                    val wrapper = elem.jsonObject
                    if (wrapper.str("__typename") != "AlbumResponseWrapper") return@mapNotNull null
                    val data = wrapper.obj("data") ?: return@mapNotNull null
                    if (data.str("__typename") != "Album") return@mapNotNull null
                    parseGqlSearchAlbum(data)
                } ?: emptyList()

            val artistsSection = searchData.obj("artists")
            val artistItems =
                artistsSection?.arr("items")?.mapNotNull { elem ->
                    val wrapper = elem.jsonObject
                    if (wrapper.str("__typename") != "ArtistResponseWrapper") return@mapNotNull null
                    val data = wrapper.obj("data") ?: return@mapNotNull null
                    if (data.str("__typename") != "Artist") return@mapNotNull null
                    parseGqlSearchArtist(data)
                } ?: emptyList()

            val playlistsSection = searchData.obj("playlists")
            val playlistItems =
                playlistsSection?.arr("items")?.mapNotNull { elem ->
                    val wrapper = elem.jsonObject
                    if (wrapper.str("__typename") != "PlaylistResponseWrapper") return@mapNotNull null
                    val data = wrapper.obj("data") ?: return@mapNotNull null
                    if (data.str("__typename") != "Playlist") return@mapNotNull null
                    parseGqlSearchPlaylist(data)
                } ?: emptyList()

            SpotifySearchResult(
                tracks =
                    SpotifyPaging(
                        items = trackItems,
                        total = tracksSection?.int("totalCount") ?: 0,
                        limit = limit,
                        offset = offset,
                    ),
                albums =
                    if (albumItems.isNotEmpty()) {
                        SpotifyPaging(items = albumItems, total = albumsSection?.int("totalCount") ?: 0, limit = limit, offset = offset)
                    } else {
                        null
                    },
                artists =
                    if (artistItems.isNotEmpty()) {
                        SpotifyPaging(items = artistItems, total = artistsSection?.int("totalCount") ?: 0, limit = limit, offset = offset)
                    } else {
                        null
                    },
                playlists =
                    if (playlistItems.isNotEmpty()) {
                        SpotifyPaging(items = playlistItems, total = playlistsSection?.int("totalCount") ?: 0, limit = limit, offset = offset)
                    } else {
                        null
                    },
            )
        }

    private fun parseGqlSearchAlbum(data: JsonObject): SpotifyAlbum {
        val uri = data.str("uri") ?: ""
        return SpotifyAlbum(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            albumType = data.str("type")?.lowercase(),
            artists =
                data.obj("artists")?.arr("items")?.mapNotNull {
                    parseGqlSimpleArtist(it.jsonObject)
                } ?: emptyList(),
            images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
            releaseDate = data.obj("date")?.int("year")?.toString(),
            uri = uri.ifEmpty { null },
        )
    }

    private fun parseGqlSearchArtist(data: JsonObject): SpotifyArtist {
        val uri = data.str("uri") ?: ""
        return SpotifyArtist(
            id = uri.substringAfterLast(":"),
            name = data.obj("profile")?.str("name") ?: "",
            images = parseGqlImages(data.obj("visuals")?.obj("avatarImage")?.arr("sources")),
            uri = uri.ifEmpty { null },
        )
    }

    private fun parseGqlSearchPlaylist(data: JsonObject): SpotifyPlaylist {
        val uri = data.str("uri") ?: ""
        val ownerData = data.obj("ownerV2")?.obj("data")
        val ownerUri = ownerData?.str("uri") ?: ""

        return SpotifyPlaylist(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            description = data.str("description"),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner =
                SpotifyPlaylistOwner(
                    id = ownerUri.substringAfterLast(":"),
                    displayName = ownerData?.str("name"),
                    uri = ownerUri.ifEmpty { null },
                ),
            uri = uri.ifEmpty { null },
        )
    }

    // ── Browse: New Releases (GQL: queryWhatsNewFeed) ───────────────────

    suspend fun newReleases(
        limit: Int = 20,
        offset: Int = 0,
    ): Result<NewReleasesResponse> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("offset", offset)
                    put("limit", limit)
                    put("onlyUnPlayedItems", false)
                    putJsonArray("includedContentTypes") { add("ALBUM") }
                }

            val response =
                graphqlPost(
                    operationName = "queryWhatsNewFeed",
                    variables = vars,
                )

            val feedData =
                response.obj("data")?.obj("whatsNewFeedItems")
                    ?: throw SpotifyException(500, "Invalid queryWhatsNewFeed response")

            val pagingInfo = feedData.obj("pagingInfo")

            val albums =
                feedData.arr("items")?.mapNotNull { elem ->
                    val content = elem.jsonObject.obj("content") ?: return@mapNotNull null
                    if (content.str("__typename") != "AlbumResponseWrapper") return@mapNotNull null
                    val data = content.obj("data") ?: return@mapNotNull null
                    if (data.str("__typename") != "Album") return@mapNotNull null

                    val uri = data.str("uri") ?: return@mapNotNull null
                    SpotifyAlbum(
                        id = uri.substringAfterLast(":"),
                        name = data.str("name") ?: "",
                        albumType = data.str("albumType")?.lowercase(),
                        artists =
                            data.obj("artists")?.arr("items")?.mapNotNull {
                                parseGqlSimpleArtist(it.jsonObject)
                            } ?: emptyList(),
                        images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
                        releaseDate = data.obj("date")?.str("isoString"),
                        uri = uri,
                    )
                } ?: emptyList()

            NewReleasesResponse(
                albums =
                    SpotifyPaging(
                        items = albums,
                        total = feedData.int("totalCount") ?: 0,
                        limit = pagingInfo?.int("limit") ?: limit,
                        offset = pagingInfo?.int("offset") ?: offset,
                    ),
            )
        }

    // ── Home feed (GQL: home) ──────────────────────────────────────────
    //
    // Returns the fully personalized Spotify home: Daily Mix, Discover Weekly,
    // Release Radar, "Jump back in", "More like <artist>", daylist, etc.
    // Shape matches open.spotify.com landing page, one request for ~21 sections.

    /**
     * The home feed. [facet] is the id of one of the feed's chips ([SpotifyHomeFeed.chips]) to
     * return only that kind of content, or empty for the whole feed.
     */
    suspend fun home(
        sectionItemsLimit: Int = 10,
        timeZone: String = java.util.TimeZone.getDefault().id,
        facet: String = "",
    ): Result<com.metrolist.spotify.models.SpotifyHomeFeed> =
        runCatching {
            log("D", "spotifyHome: GQL home() request — timeZone=$timeZone limit=$sectionItemsLimit facet=$facet")
            val vars =
                buildJsonObject {
                    put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
                    put("timeZone", timeZone)
                    put("sp_t", "")
                    put("facet", facet)
                    put("sectionItemsLimit", sectionItemsLimit)
                    put("includeEpisodeContentRatingsV2", false)
                }

            val response =
                graphqlPost(
                    operationName = "home",
                    variables = vars,
                )

            val homeData =
                response.obj("data")?.obj("home")
                    ?: run {
                        log("E", "spotifyHome: GQL response has no data.home — keys=${response.obj("data")?.keys}")
                        throw SpotifyException(500, "Invalid home response")
                    }

            val greeting = homeData.obj("greeting")?.str("transformedLabel")
            val chips = parseHomeChips(homeData)
            log("D", "spotifyHome: GQL home() OK greeting='$greeting' chips=${chips.joinToString { it.label + "=" + it.id }}")

            val sectionElements =
                homeData.obj("sectionContainer")
                    ?.obj("sections")
                    ?.arr("items")
                    ?: run {
                        log("W", "spotifyHome: no sectionContainer.sections.items in response")
                        return@runCatching com.metrolist.spotify.models.SpotifyHomeFeed(
                            greeting = greeting,
                            sections = emptyList(),
                            chips = chips,
                        )
                    }

            log("D", "spotifyHome: parsing ${sectionElements.size} raw sections")
            val sections =
                sectionElements.mapNotNull { elem ->
                    parseHomeSection(elem.jsonObject)
                }
            log("D", "spotifyHome: parsed ${sections.size}/${sectionElements.size} sections successfully")

            com.metrolist.spotify.models.SpotifyHomeFeed(
                greeting = greeting,
                sections = sections,
                chips = chips,
            )
        }

    /**
     * The filter chips of a home response. Each chip names its facet id and its label; nested
     * chips (sub-filters) are flattened after their parent. Unknown shapes give an empty list.
     */
    private fun parseHomeChips(homeData: JsonObject): List<com.metrolist.spotify.models.SpotifyHomeChip> {
        val out = mutableListOf<com.metrolist.spotify.models.SpotifyHomeChip>()
        fun label(chip: JsonObject): String? =
            chip.obj("label")?.let { it.str("transformedLabel") ?: it.str("translatedBaseText") ?: it.str("text") }
                ?: runCatching { chip.str("label") }.getOrNull()
                ?: chip.obj("title")?.str("transformedLabel")
        fun walk(items: JsonArray?) {
            items?.forEach { element ->
                val chip = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
                val id = chip.str("id") ?: chip.str("uri")
                val text = label(chip)
                if (!id.isNullOrBlank() && !text.isNullOrBlank()) {
                    out += com.metrolist.spotify.models.SpotifyHomeChip(id = id, label = text)
                }
                walk(chip.arr("subChips"))
            }
        }
        runCatching { walk(homeData.arr("homeChips")) }
        return out.distinctBy { it.id }
    }

    private fun parseHomeSection(sectionObj: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedSection? {
        val sectionData = sectionObj.obj("data") ?: return null
        val typename = sectionData.str("__typename") ?: return null
        val titleObj = sectionData.obj("title")
        val title = titleObj?.str("transformedLabel")
            ?: titleObj?.str("translatedBaseText")
            ?: titleObj?.str("text")

        val sectionItems = sectionObj.obj("sectionItems")
        val totalCount = sectionItems?.int("totalCount") ?: 0
        val itemElements = sectionItems?.arr("items") ?: return null

        val items =
            itemElements.mapNotNull { itemElem ->
                parseHomeItem(itemElem.jsonObject)
            }

        if (items.isEmpty()) return null

        return com.metrolist.spotify.models.SpotifyHomeFeedSection(
            sectionUri = sectionObj.str("uri") ?: "",
            title = title,
            typename = typename,
            totalCount = totalCount,
            items = items,
        )
    }

    private fun parseHomeItem(itemObj: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedItem? {
        val content = itemObj.obj("content") ?: return null
        val wrapper = content.str("__typename") ?: return null
        val data = content.obj("data") ?: return null

        return when (wrapper) {
            "PlaylistResponseWrapper" -> parseHomePlaylist(data)
            "AlbumResponseWrapper" -> parseHomeAlbum(data)
            "ArtistResponseWrapper" -> parseHomeArtist(data)
            "PodcastOrAudiobookResponseWrapper", "PodcastResponseWrapper", "AudiobookResponseWrapper" ->
                parseHomeShow(data)
            "EpisodeOrChapterResponseWrapper", "EpisodeResponseWrapper", "ChapterResponseWrapper" ->
                parseGqlEpisode(data)?.let { com.metrolist.spotify.models.SpotifyHomeFeedItem.Episode(it.uri, it) }
            else -> null
        }
    }

    private fun parseHomeShow(data: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedItem.Show? {
        val uri = data.str("uri") ?: return null
        val name = data.str("name") ?: return null
        val publisher = data.obj("publisher")?.str("name")
            ?: data.obj("authors")?.arr("items")?.firstOrNull()?.jsonObject?.str("name")
            ?: data.arr("authors")?.firstOrNull()?.jsonObject?.str("name")
            ?: ""
        val imageUrl = SpotifyImages.largest(parseGqlImages(data.obj("coverArt")?.arr("sources")))
        val audiobook = data.str("__typename") == "Audiobook" || data.str("mediaType") == "AUDIOBOOK"
        return com.metrolist.spotify.models.SpotifyHomeFeedItem.Show(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = name,
            publisher = publisher,
            imageUrl = imageUrl,
            audiobook = audiobook,
        )
    }

    private fun parseHomePlaylist(data: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedItem.Playlist? {
        val uri = data.str("uri") ?: return null
        val imageItem = data.obj("images")?.arr("items")?.firstOrNull()?.jsonObject
        val imageUrl = imageItem?.arr("sources")?.firstOrNull()?.jsonObject?.str("url")
        val colorHex = imageItem?.obj("extractedColors")?.obj("colorDark")?.str("hex")
        val madeFor =
            data.arr("attributes")
                ?.firstOrNull { it.jsonObject.str("key") == "madeFor.username" }
                ?.jsonObject?.str("value")

        return com.metrolist.spotify.models.SpotifyHomeFeedItem.Playlist(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            description = data.str("description"),
            format = data.str("format"),
            totalCount = data.obj("content")?.int("totalCount") ?: 0,
            imageUrl = imageUrl,
            extractedColorHex = colorHex,
            ownerName = data.obj("ownerV2")?.obj("data")?.str("name"),
            madeForUsername = madeFor,
        )
    }

    private fun parseHomeAlbum(data: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedItem.Album? {
        val uri = data.str("uri") ?: return null
        val artists =
            data.obj("artists")?.arr("items")?.mapNotNull {
                parseGqlSimpleArtist(it.jsonObject)
            } ?: emptyList()
        val imageUrl =
            data.obj("coverArt")?.arr("sources")?.firstOrNull()?.jsonObject?.str("url")

        return com.metrolist.spotify.models.SpotifyHomeFeedItem.Album(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            albumType = data.str("type")?.lowercase(),
            artists = artists,
            imageUrl = imageUrl,
        )
    }

    private fun parseHomeArtist(data: JsonObject): com.metrolist.spotify.models.SpotifyHomeFeedItem.Artist? {
        val uri = data.str("uri") ?: return null
        val profile = data.obj("profile")
        val imageUrl =
            data.obj("visuals")?.obj("avatarImage")
                ?.arr("sources")?.firstOrNull()?.jsonObject?.str("url")
        return com.metrolist.spotify.models.SpotifyHomeFeedItem.Artist(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = profile?.str("name") ?: "",
            imageUrl = imageUrl,
        )
    }

    // ── Albums (GQL: getAlbum) ──────────────────────────────────────────

    suspend fun album(albumId: String): Result<SpotifyAlbum> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:album:$albumId")
                    put("locale", "")
                    put("offset", 0)
                    put("limit", 50)
                }

            val response =
                graphqlPost(
                    operationName = "getAlbum",
                    variables = vars,
                    allowPublicToken = true,
                )

            val albumData =
                response.obj("data")?.obj("albumUnion")
                    ?: throw SpotifyException(500, "Invalid getAlbum response")

            val artists =
                albumData.obj("artists")?.arr("items")?.mapNotNull {
                    parseGqlSimpleArtist(it.jsonObject)
                } ?: emptyList()

            val albumImages = parseGqlImages(albumData.obj("coverArt")?.arr("sources"))

            val albumSimple =
                SpotifySimpleAlbum(
                    id = albumId,
                    name = albumData.str("name") ?: "",
                    images = albumImages,
                    releaseDate = albumData.obj("date")?.str("isoString"),
                    albumType = albumData.str("type")?.lowercase(),
                    artists = artists,
                    uri = "spotify:album:$albumId",
                )

            val tracksData = albumData.obj("tracksV2")
            val trackItems =
                tracksData?.arr("items")?.mapNotNull { elem ->
                    val trackObj = elem.jsonObject.obj("track") ?: return@mapNotNull null
                    parseGqlTrack(trackObj, albumOverride = albumSimple)
                } ?: emptyList()

            SpotifyAlbum(
                id = albumId,
                name = albumData.str("name") ?: "",
                albumType = albumData.str("type")?.lowercase(),
                artists = artists,
                images = albumImages,
                releaseDate = albumData.obj("date")?.str("isoString"),
                totalTracks = tracksData?.int("totalCount") ?: 0,
                tracks = SpotifyPaging(items = trackItems, total = tracksData?.int("totalCount") ?: 0),
                uri = "spotify:album:$albumId",
                releaseDatePrecision = albumData.obj("date")?.str("precision")?.lowercase(),
                label = albumData.str("label")?.trim()?.takeIf { it.isNotEmpty() },
                copyrights =
                    albumData.obj("copyright")?.arr("items")?.mapNotNull { item ->
                        val line = item.jsonObject
                        val text = line.str("text")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        SpotifyCopyright(text = text, type = line.str("type"))
                    } ?: emptyList(),
            )
        }

    // ── Artists (GQL: queryArtistOverview) ───────────────────────────────

    suspend fun artist(artistId: String): Result<SpotifyArtist> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }

            val response =
                graphqlPost(
                    operationName = "queryArtistOverview",
                    variables = vars,
                    allowPublicToken = true,
                )

            val artistData =
                response.obj("data")?.obj("artistUnion")
                    ?: throw SpotifyException(500, "Invalid queryArtistOverview response")

            SpotifyArtist(
                id = artistId,
                name = artistData.obj("profile")?.str("name") ?: "",
                images = parseGqlImages(artistData.obj("visuals")?.obj("avatarImage")?.arr("sources")),
                uri = "spotify:artist:$artistId",
            )
        }

    suspend fun artistTopTracks(
        artistId: String,
        market: String = "US",
    ): Result<ArtistTopTracksResponse> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }

            val response =
                graphqlPost(
                    operationName = "queryArtistOverview",
                    variables = vars,
                    allowPublicToken = true,
                )

            val artistData =
                response.obj("data")?.obj("artistUnion")
                    ?: throw SpotifyException(500, "Invalid queryArtistOverview response")

            val topTracksItems =
                artistData.obj("discography")
                    ?.obj("topTracks")?.arr("items") ?: JsonArray(emptyList())

            val tracks =
                topTracksItems.mapNotNull { elem ->
                    val trackObj = elem.jsonObject.obj("track") ?: return@mapNotNull null
                    parseGqlTrack(trackObj)
                }

            ArtistTopTracksResponse(tracks = tracks)
        }

    /**
     * Extracts related artists from the GQL queryArtistOverview endpoint.
     * This avoids the rate-limited REST /related-artists endpoint entirely.
     */
    suspend fun artistRelatedArtists(artistId: String): Result<List<SpotifyArtist>> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }

            val response =
                graphqlPost(
                    operationName = "queryArtistOverview",
                    variables = vars,
                    allowPublicToken = true,
                )

            val artistData =
                response.obj("data")?.obj("artistUnion")
                    ?: throw SpotifyException(500, "Invalid queryArtistOverview response")

            val relatedItems =
                artistData.obj("relatedContent")
                    ?.obj("relatedArtists")
                    ?.arr("items")
                    ?: JsonArray(emptyList())

            relatedItems.mapNotNull { elem ->
                val uri = elem.jsonObject.str("uri") ?: return@mapNotNull null
                val id = uri.substringAfterLast(":")
                val name = elem.jsonObject.obj("profile")?.str("name") ?: return@mapNotNull null
                val images = parseGqlImages(
                    elem.jsonObject.obj("visuals")?.obj("avatarImage")?.arr("sources")
                )
                SpotifyArtist(id = id, name = name, images = images, uri = uri)
            }
        }

    /**
     * Full artist overview in a single GQL round-trip: profile (name, verified,
     * biography), stats (monthly listeners), header/avatar visuals, popular
     * tracks (with play counts), popular releases (discography) and related
     * artists. Every field degrades gracefully to null/empty when the GQL
     * payload doesn't contain it, so a partial response still renders.
     */
    suspend fun artistOverview(artistId: String): Result<SpotifyArtistOverview> =
        runCatching {
            val vars =
                buildJsonObject {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }

            val response =
                graphqlPost(
                    operationName = "queryArtistOverview",
                    variables = vars,
                    allowPublicToken = true,
                )

            val artistData =
                response.obj("data")?.obj("artistUnion")
                    ?: throw SpotifyException(500, "Invalid queryArtistOverview response")

            val profile = artistData.obj("profile")
            val stats = artistData.obj("stats")
            val visuals = artistData.obj("visuals")

            // Monthly listeners can arrive as a number or a string — read content.
            val monthlyListeners =
                stats?.get("monthlyListeners")?.takeIf { it !is JsonNull }
                    ?.jsonPrimitive?.contentOrNull?.toLongOrNull()

            val biography =
                profile?.obj("biography")?.str("text")
                    ?: profile?.str("biography")

            val avatar = parseGqlImages(visuals?.obj("avatarImage")?.arr("sources"))
            val header = parseGqlImages(visuals?.obj("headerImage")?.arr("sources"))
            // First gallery photo: usually a large press photo, used when no header image exists.
            val gallery = parseGqlImages(
                visuals?.obj("gallery")?.arr("items")?.firstOrNull()?.jsonObject?.arr("sources"),
            )

            val discography = artistData.obj("discography")

            // Popular tracks with play counts.
            val topTrackItems =
                discography?.obj("topTracks")?.arr("items") ?: JsonArray(emptyList())
            val topTracks =
                topTrackItems.mapNotNull { elem ->
                    val trackObj = elem.jsonObject.obj("track") ?: return@mapNotNull null
                    val plays =
                        trackObj["playcount"]?.takeIf { it !is JsonNull }
                            ?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                    ArtistOverviewTrack(track = parseGqlTrack(trackObj), playcount = plays)
                }

            // Full discography. Spotify groups releases under several nodes —
            // a curated `popularReleases` plus `albums`, `singles` and
            // `compilations`. Gather them all so the artist page can show the
            // complete discography (deduped by id, newest first), not just the
            // handful Spotify highlights.
            fun parseRelease(
                elem: kotlinx.serialization.json.JsonElement,
                forcedType: String?,
            ): SpotifyAlbum? {
                // Some shapes nest the actual release under `releases.items[0]`.
                val rel = elem.jsonObject.obj("releases")?.arr("items")
                    ?.firstOrNull()?.jsonObject
                    ?: elem.jsonObject
                val uri = rel.str("uri")
                val id = uri?.substringAfterLast(":") ?: rel.str("id") ?: return null
                return SpotifyAlbum(
                    id = id,
                    name = rel.str("name") ?: "",
                    // Spotify's own discography grouping (albums/singles/compilations
                    // node) is authoritative — the item-level `type` field is often
                    // missing or wrong, which made album/EP labels look random.
                    albumType = forcedType ?: rel.str("type")?.lowercase(),
                    images = parseGqlImages(rel.obj("coverArt")?.arr("sources")),
                    releaseDate = rel.obj("date")?.int("year")?.toString(),
                    uri = uri,
                )
            }
            // Parse the typed nodes FIRST so dedupe keeps their (correct) type over
            // whatever the curated popularReleases node claims.
            val releaseNodes = listOf(
                "albums" to "album",
                "singles" to "single",
                "compilations" to "compilation",
                "popularReleases" to null,
            )
            val popularReleases =
                releaseNodes
                    .flatMap { (node, forcedType) ->
                        discography?.obj(node)?.arr("items").orEmpty()
                            .mapNotNull { parseRelease(it, forcedType) }
                    }
                    .distinctBy { it.id }
                    .sortedByDescending { it.releaseDate?.toIntOrNull() ?: 0 }

            // Albums/compilations this artist appears on (features). Same nested
            // `releases.items[0]` shape as popularReleases; degrade to empty.
            val appearsOnItems =
                artistData.obj("relatedContent")?.obj("appearsOn")?.arr("items")
                    ?: JsonArray(emptyList())
            val appearsOn =
                appearsOnItems.mapNotNull { elem ->
                    val rel = elem.jsonObject.obj("releases")?.arr("items")
                        ?.firstOrNull()?.jsonObject
                        ?: elem.jsonObject
                    val uri = rel.str("uri")
                    val id = uri?.substringAfterLast(":") ?: rel.str("id") ?: return@mapNotNull null
                    SpotifyAlbum(
                        id = id,
                        name = rel.str("name") ?: "",
                        albumType = rel.str("type")?.lowercase(),
                        images = parseGqlImages(rel.obj("coverArt")?.arr("sources")),
                        releaseDate = rel.obj("date")?.int("year")?.toString(),
                        uri = uri,
                    )
                }

            val relatedItems =
                artistData.obj("relatedContent")
                    ?.obj("relatedArtists")
                    ?.arr("items")
                    ?: JsonArray(emptyList())
            val related =
                relatedItems.mapNotNull { elem ->
                    val uri = elem.jsonObject.str("uri") ?: return@mapNotNull null
                    val name = elem.jsonObject.obj("profile")?.str("name") ?: return@mapNotNull null
                    SpotifyArtist(
                        id = uri.substringAfterLast(":"),
                        name = name,
                        images = parseGqlImages(
                            elem.jsonObject.obj("visuals")?.obj("avatarImage")?.arr("sources")
                        ),
                        uri = uri,
                    )
                }

            SpotifyArtistOverview(
                id = artistId,
                name = profile?.str("name") ?: "",
                verified = profile?.get("verified")?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
                monthlyListeners = monthlyListeners,
                biography = biography,
                avatarImages = avatar,
                headerImages = header,
                galleryImages = gallery,
                topTracks = topTracks,
                popularReleases = popularReleases,
                appearsOn = appearsOn,
                relatedArtists = related,
            )
        }

    // ── Full discography (GQL: queryArtistDiscographyAll) ──────────────

    /**
     * The artist's complete discography, newest first. The overview query returns only the first
     * page of each release group, so older albums, EPs and singles were missing from artist pages.
     * This pages through `queryArtistDiscographyAll` ([pageSize] releases per request) until the
     * reported total or [maxItems] is reached, de-duplicating by release id.
     *
     * [SpotifyAlbum.albumType] is the lower-case release kind (`album`, `single`, `ep`,
     * `compilation`) and [SpotifyAlbum.releaseDate] the full ISO date when Spotify reports one.
     */
    suspend fun artistDiscography(
        artistId: String,
        maxItems: Int = 600,
        pageSize: Int = 50,
    ): Result<List<SpotifyAlbum>> =
        runCatching {
            val releases = LinkedHashMap<String, SpotifyAlbum>()
            var offset = 0
            var total = Int.MAX_VALUE
            while (offset < total && offset < maxItems) {
                val vars =
                    buildJsonObject {
                        put("uri", "spotify:artist:$artistId")
                        put("offset", offset)
                        put("limit", pageSize)
                        put("order", "DATE_DESC")
                    }
                val response =
                    graphqlPost(
                        operationName = "queryArtistDiscographyAll",
                        variables = vars,
                        allowPublicToken = true,
                    )
                val all =
                    response.obj("data")?.obj("artistUnion")?.obj("discography")?.obj("all")
                        ?: throw SpotifyException(500, "Invalid queryArtistDiscographyAll response")
                total = all.int("totalCount") ?: total
                val rows = all.arr("items").orEmpty()
                if (rows.isEmpty()) break
                for (row in rows) {
                    // Each row groups the editions of one release; the first is the main edition.
                    val rel = row.jsonObject.obj("releases")?.arr("items")?.firstOrNull()?.jsonObject
                        ?: row.jsonObject
                    val uri = rel.str("uri") ?: continue
                    val id = uri.substringAfterLast(":")
                    if (id.isBlank() || releases.containsKey(id)) continue
                    val date = rel.obj("date")
                    releases[id] =
                        SpotifyAlbum(
                            id = id,
                            name = rel.str("name") ?: "",
                            albumType = rel.str("type")?.lowercase(),
                            artists = rel.obj("artists")?.arr("items").orEmpty().mapNotNull {
                                parseGqlSimpleArtist(it.jsonObject)
                            },
                            images = parseGqlImages(rel.obj("coverArt")?.arr("sources")),
                            releaseDate = date?.str("isoString")?.take(10)?.takeIf { it.length >= 4 }
                                ?: date?.int("year")?.toString(),
                            totalTracks = rel.obj("tracks")?.int("totalCount") ?: 0,
                            uri = uri,
                        )
                }
                val next = all.obj("pagingInfo")?.int("nextOffset")
                offset = if (next != null && next > offset) next else offset + rows.size
            }
            log("D", "artistDiscography($artistId): ${releases.size} releases (total=$total)")
            releases.values.toList()
        }

    // ── Related Artists (REST fallback) ─────────────────────────────────

    suspend fun relatedArtists(artistId: String): Result<RelatedArtistsResponse> =
        runCatching {
            authenticatedGet("artists/$artistId/related-artists")
        }

    fun isAuthenticated(): Boolean = accessToken != null

    /**
     * The looping Canvas video URL for a track, or null when it has none. Throws
     * [java.io.IOException] when the lookup fails, including when no token is held.
     */
    suspend fun canvasUrl(trackId: String): String? {
        val token = accessToken ?: throw java.io.IOException("canvas($trackId): no access token")
        return SpotifyCanvas.canvasUrl(trackId, token)
    }
}

@kotlinx.serialization.Serializable
data class ArtistTopTracksResponse(
    val tracks: List<SpotifyTrack> = emptyList(),
)

@kotlinx.serialization.Serializable
data class SpotifyArtistOverview(
    val id: String = "",
    val name: String = "",
    val verified: Boolean = false,
    val monthlyListeners: Long? = null,
    val biography: String? = null,
    val avatarImages: List<com.metrolist.spotify.models.SpotifyImage> = emptyList(),
    val headerImages: List<com.metrolist.spotify.models.SpotifyImage> = emptyList(),
    val galleryImages: List<com.metrolist.spotify.models.SpotifyImage> = emptyList(),
    val topTracks: List<ArtistOverviewTrack> = emptyList(),
    val popularReleases: List<com.metrolist.spotify.models.SpotifyAlbum> = emptyList(),
    val appearsOn: List<com.metrolist.spotify.models.SpotifyAlbum> = emptyList(),
    val relatedArtists: List<SpotifyArtist> = emptyList(),
)

@kotlinx.serialization.Serializable
data class ArtistOverviewTrack(
    val track: SpotifyTrack,
    val playcount: Long? = null,
)

@kotlinx.serialization.Serializable
data class RelatedArtistsResponse(
    val artists: List<SpotifyArtist> = emptyList(),
)

@kotlinx.serialization.Serializable
data class NewReleasesResponse(
    val albums: SpotifyPaging<SpotifyAlbum>? = null,
)
