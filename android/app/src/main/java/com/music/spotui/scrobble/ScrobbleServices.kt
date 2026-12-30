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
package com.music.spotui.scrobble

import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** The outcome of sending a batch of listens. */
sealed class SendResult {
    /** [accepted] reached the service; [refused] were turned down for good and are dropped. */
    data class Done(val accepted: List<String>, val refused: List<String> = emptyList()) : SendResult()

    /** Nothing was stored; try again after at least [waitMs] (0 uses the queue's backoff). */
    data class Retry(val reason: String, val waitMs: Long = 0) : SendResult()

    /** The service no longer accepts the stored sign-in. The listens stay queued. */
    data class SignedOut(val reason: String) : SendResult()
}

/** A service that receives listens. */
interface ScrobbleService {
    val id: String
    val name: String

    /** Most listens one request may carry. */
    val batchLimit: Int

    /** Tells the service what is playing now. Failures are ignored by the caller. */
    fun nowPlaying(track: ScrobbleTrack): SendResult

    /** Sends [listens], all for this service. */
    fun submit(listens: List<PendingListen>): SendResult
}

/** Shared HTTP client for the scrobbling services, with short timeouts. */
internal object ScrobbleHttp {
    val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** A generic client name; no personal details are sent in headers. */
    val userAgent: String by lazy {
        "Spotishit/" + runCatching { com.music.spotui.BuildConfig.VERSION_NAME }.getOrDefault("1")
    }
}

/**
 * Last.fm, through its web service API version 2.0 (https://www.last.fm/api).
 *
 * Every write is signed with the application secret, as the API requires: the parameters are
 * sorted by name, joined as name and value, followed by the secret, and hashed with MD5. Sign-in
 * uses the desktop authorization flow: the app asks for a token, the listener allows access on
 * last.fm in the browser, and the app then exchanges the token for a session key. The listener's
 * password never passes through the app.
 */
class LastFmService(
    private val apiKey: String,
    private val secret: String,
    private val sessionKey: () -> String,
    private val http: OkHttpClient = ScrobbleHttp.client,
    private val endpoint: String = ENDPOINT,
) : ScrobbleService {
    override val id = LASTFM
    override val name = "Last.fm"
    override val batchLimit = 50

    /** Asks for a token that the listener then allows in the browser. Returns null on failure. */
    fun requestToken(): String? {
        val json = call(signed(mapOf("method" to "auth.getToken", "api_key" to apiKey)), post = false) ?: return null
        return json.optString("token").takeIf { it.isNotBlank() }
    }

    /** The page where the listener allows access for [token]. */
    fun authorizeUrl(token: String): String =
        "https://www.last.fm/api/auth/?api_key=$apiKey&token=$token"

    /** The result of exchanging a token: a session, a wait for the listener, or a failure. */
    sealed class SessionAnswer {
        data class Session(val user: String, val key: String) : SessionAnswer()
        object NotYet : SessionAnswer()
        data class Failed(val reason: String) : SessionAnswer()
    }

    fun requestSession(token: String): SessionAnswer {
        val json = try {
            raw(signed(mapOf("method" to "auth.getSession", "api_key" to apiKey, "token" to token)), post = false)
        } catch (e: IOException) {
            return SessionAnswer.NotYet
        }
        val session = json.optJSONObject("session")
        if (session != null) {
            val key = session.optString("key")
            if (key.isNotBlank()) return SessionAnswer.Session(session.optString("name"), key)
        }
        return when (json.optInt("error")) {
            // 14: the token has not been allowed yet.
            14 -> SessionAnswer.NotYet
            0 -> SessionAnswer.Failed("Last.fm sent an answer Spotishit could not read")
            else -> SessionAnswer.Failed(json.optString("message").ifBlank { "Last.fm refused the sign-in" })
        }
    }

    override fun nowPlaying(track: ScrobbleTrack): SendResult {
        val params = linkedMapOf(
            "method" to "track.updateNowPlaying",
            "api_key" to apiKey,
            "sk" to sessionKey(),
            "artist" to track.artist,
            "track" to track.title,
        )
        if (track.album.isNotBlank()) params["album"] = track.album
        if (track.durationMs > 0) params["duration"] = (track.durationMs / 1000).toString()
        return send(params, emptyList()) { SendResult.Done(emptyList()) }
    }

    override fun submit(listens: List<PendingListen>): SendResult {
        if (listens.isEmpty()) return SendResult.Done(emptyList())
        val params = linkedMapOf("method" to "track.scrobble", "api_key" to apiKey, "sk" to sessionKey())
        listens.forEachIndexed { i, listen ->
            val t = listen.track
            params["artist[$i]"] = t.artist
            params["track[$i]"] = t.title
            params["timestamp[$i]"] = t.startedAt.toString()
            if (t.album.isNotBlank()) params["album[$i]"] = t.album
            if (t.durationMs > 0) params["duration[$i]"] = (t.durationMs / 1000).toString()
        }
        val result = send(params, listens.map { it.id }) { json -> scrobbleOutcome(json, listens) }
        // One bad listen has the whole request refused, so the others are sent without it.
        if (listens.size == 1 || result !is SendResult.Done || result.accepted.isNotEmpty() ||
            result.refused.size != listens.size
        ) return result
        val (first, second) = listens.chunked((listens.size + 1) / 2)
        val begun = submit(first)
        if (begun !is SendResult.Done) return begun
        val rest = submit(second)
        if (rest !is SendResult.Done) return begun
        return SendResult.Done(begun.accepted + rest.accepted, begun.refused + rest.refused)
    }

    private fun send(params: Map<String, String>, ids: List<String>, onSuccess: (JSONObject) -> SendResult): SendResult {
        if (params["sk"].isNullOrBlank()) return SendResult.SignedOut("Not signed in to Last.fm")
        val json = try {
            raw(signed(params), post = true)
        } catch (e: IOException) {
            return SendResult.Retry("Last.fm could not be reached")
        }
        if (!json.has("error")) return onSuccess(json)
        return errorOutcome(json.optInt("error"), json.optString("message"), ids)
    }

    private fun errorOutcome(code: Int, message: String, ids: List<String>): SendResult {
        val reason = message.ifBlank { "Last.fm error $code" }
        return when (code) {
            // Authentication failed, invalid session key, or the token is no longer valid.
            4, 9, 14, 15 -> SendResult.SignedOut(reason)
            // The service is temporarily unavailable or the operation failed on its side.
            8, 11, 16 -> SendResult.Retry(reason, 5 * MINUTE)
            // Too many requests from this application.
            29 -> SendResult.Retry(reason, 30 * MINUTE)
            // The application key or signature is not accepted; a later build may fix it.
            10, 13, 26 -> SendResult.Retry(reason, 6 * 60 * MINUTE)
            // The request itself was malformed: the listens would be refused again.
            6, 7 -> SendResult.Done(emptyList(), refused = ids)
            else -> SendResult.Retry(reason)
        }
    }

    private fun scrobbleOutcome(json: JSONObject, listens: List<PendingListen>): SendResult {
        val items = json.optJSONObject("scrobbles")?.let { scrobbles ->
            scrobbles.optJSONArray("scrobble") ?: scrobbles.optJSONObject("scrobble")?.let { JSONArray().put(it) }
        }
        if (items == null || items.length() != listens.size) {
            // Without a per-listen answer every listen is taken as stored, as the API counts them.
            return SendResult.Done(listens.map { it.id })
        }
        val accepted = ArrayList<String>()
        val refused = ArrayList<String>()
        var dailyLimit = false
        for (i in listens.indices) {
            val code = items.optJSONObject(i)?.optJSONObject("ignoredMessage")?.optString("code")?.toIntOrNull() ?: 0
            when (code) {
                0 -> accepted += listens[i].id
                // 5: the daily scrobble limit was reached; these are sent again tomorrow.
                5 -> dailyLimit = true
                else -> refused += listens[i].id
            }
        }
        if (dailyLimit && accepted.isEmpty() && refused.isEmpty()) {
            return SendResult.Retry("Last.fm daily limit reached", 6 * 60 * MINUTE)
        }
        return SendResult.Done(accepted, refused)
    }

    private fun signed(params: Map<String, String>): Map<String, String> {
        val withSig = LinkedHashMap(params)
        withSig["api_sig"] = signature(params, secret)
        withSig["format"] = "json"
        return withSig
    }

    private fun call(params: Map<String, String>, post: Boolean): JSONObject? = try {
        raw(params, post).takeUnless { it.has("error") }
    } catch (e: IOException) {
        null
    }

    private fun raw(params: Map<String, String>, post: Boolean): JSONObject {
        val request = if (post) {
            val body = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
            Request.Builder().url(endpoint).post(body)
        } else {
            val url = endpoint + "?" + params.entries.joinToString("&") { (k, v) ->
                java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
            }
            Request.Builder().url(url).get()
        }.header("User-Agent", ScrobbleHttp.userAgent).build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code >= 500) throw IOException("HTTP ${response.code}")
            return runCatching { JSONObject(text) }.getOrElse {
                if (response.isSuccessful) JSONObject() else throw IOException("HTTP ${response.code}")
            }
        }
    }

    companion object {
        const val LASTFM = "lastfm"
        const val ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
        private const val MINUTE = 60_000L

        /** The API signature: sorted name and value pairs, then the secret, hashed with MD5. */
        fun signature(params: Map<String, String>, secret: String): String {
            val text = buildString {
                params.toSortedMap().forEach { (k, v) ->
                    if (k != "format" && k != "callback") append(k).append(v)
                }
                append(secret)
            }
            return MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * ListenBrainz, through its listen submission API (https://listenbrainz.readthedocs.io). The
 * listener copies their user token from listenbrainz.org into the app; it is sent in the
 * Authorization header of each request.
 */
class ListenBrainzService(
    private val token: () -> String,
    private val http: OkHttpClient = ScrobbleHttp.client,
    private val root: String = ROOT,
) : ScrobbleService {
    override val id = LISTENBRAINZ
    override val name = "ListenBrainz"
    override val batchLimit = 50

    /** The answer to a token check: the user name, or the reason it failed. */
    sealed class TokenAnswer {
        data class Valid(val user: String) : TokenAnswer()
        data class Invalid(val reason: String) : TokenAnswer()
        data class Unreachable(val reason: String) : TokenAnswer()
    }

    fun validate(candidate: String): TokenAnswer {
        val request = Request.Builder().url("$root/1/validate-token")
            .header("Authorization", "Token ${candidate.trim()}")
            .header("User-Agent", ScrobbleHttp.userAgent)
            .get().build()
        return try {
            http.newCall(request).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                when {
                    response.isSuccessful && json.optBoolean("valid") ->
                        TokenAnswer.Valid(json.optString("user_name"))
                    response.isSuccessful || response.code == 400 || response.code == 401 ->
                        TokenAnswer.Invalid(json.optString("message").ifBlank { "ListenBrainz did not accept this token" })
                    else -> TokenAnswer.Unreachable("ListenBrainz answered HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            TokenAnswer.Unreachable("ListenBrainz could not be reached")
        }
    }

    override fun nowPlaying(track: ScrobbleTrack): SendResult =
        post(JSONObject().put("listen_type", "playing_now").put("payload", JSONArray().put(JSONObject().put("track_metadata", metadata(track)))), emptyList())

    override fun submit(listens: List<PendingListen>): SendResult {
        if (listens.isEmpty()) return SendResult.Done(emptyList())
        val result = post(body(listens), listens.map { it.id })
        // One invalid listen has the service refuse the whole request, so the others are sent without it.
        if (listens.size == 1 || result !is SendResult.Done || result.refused.isEmpty()) return result
        val (first, second) = listens.chunked((listens.size + 1) / 2)
        val begun = submit(first)
        if (begun !is SendResult.Done) return begun
        val rest = submit(second)
        if (rest !is SendResult.Done) return begun
        return SendResult.Done(begun.accepted + rest.accepted, begun.refused + rest.refused)
    }

    private fun post(body: JSONObject, ids: List<String>): SendResult {
        val value = token()
        if (value.isBlank()) return SendResult.SignedOut("No ListenBrainz token")
        val request = Request.Builder().url("$root/1/submit-listens")
            .header("Authorization", "Token $value")
            .header("User-Agent", ScrobbleHttp.userAgent)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> SendResult.Done(ids)
                    response.code == 401 -> SendResult.SignedOut("ListenBrainz no longer accepts the token")
                    response.code == 429 -> {
                        val wait = response.header("X-RateLimit-Reset-In")?.toLongOrNull()?.times(1000) ?: 60_000L
                        SendResult.Retry("ListenBrainz asked to wait", wait)
                    }
                    // A 400 means the listens themselves are invalid and would be refused again.
                    response.code == 400 -> SendResult.Done(emptyList(), refused = ids).also {
                        runCatching { android.util.Log.w("Scrobble", "ListenBrainz refused listens: " + text.take(200)) }
                    }
                    else -> SendResult.Retry("ListenBrainz answered HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            SendResult.Retry("ListenBrainz could not be reached")
        }
    }

    companion object {
        const val LISTENBRAINZ = "listenbrainz"
        const val ROOT = "https://api.listenbrainz.org"

        /** The submission body for [listens]: `single` for one listen, `import` for several. */
        fun body(listens: List<PendingListen>): JSONObject {
            val payload = JSONArray()
            listens.forEach { listen ->
                payload.put(
                    JSONObject()
                        .put("listened_at", listen.track.startedAt)
                        .put("track_metadata", metadata(listen.track)),
                )
            }
            return JSONObject()
                .put("listen_type", if (listens.size == 1) "single" else "import")
                .put("payload", payload)
        }

        fun metadata(track: ScrobbleTrack): JSONObject {
            val info = JSONObject()
                .put("submission_client", "Spotishit")
                .put("media_player", "Spotishit")
            runCatching { info.put("submission_client_version", com.music.spotui.BuildConfig.VERSION_NAME) }
            if (track.durationMs > 0) info.put("duration_ms", track.durationMs)
            if (track.spotifyId.isNotBlank()) {
                info.put("spotify_id", "https://open.spotify.com/track/${track.spotifyId}")
                info.put("music_service", "spotify.com")
            }
            val meta = JSONObject()
                .put("artist_name", track.artist)
                .put("track_name", track.title)
            if (track.album.isNotBlank()) meta.put("release_name", track.album)
            meta.put("additional_info", info)
            return meta
        }
    }
}
