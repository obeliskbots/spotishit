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

import com.metrolist.spotify.models.SpotifyInternalToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.floor

/**
 * Handles Spotify authentication using the web player's internal token endpoint.
 * Uses sp_dc cookies (extracted from WebView login) to obtain access tokens
 * without requiring a Spotify Developer Client ID.
 *
 * Token acquisition requires a TOTP (Time-based One-Time Password) generated
 * from a shared secret that Spotify rotates periodically. The secret and its
 * version are read from a public Gist that is maintained outside Spotify. A
 * successfully read secret is reused for one hour; when the Gist cannot be read,
 * the most recent secret is used.
 *
 * Reference: https://github.com/sonic-liberation/spotube-plugin-spotify
 */
object SpotifyAuth {
    private const val TOKEN_URL = "https://open.spotify.com/api/token"
    private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"

    /** Raw file of the TOTP configuration. Read first. */
    private const val NUANCE_RAW_URL =
        "https://gist.githubusercontent.com/sonic-liberation/22ed9c6ba463899e933427f7de1f0eef/raw/nuances.json"

    /** Gist metadata endpoint. Read when the raw file cannot be used. */
    private const val NUANCE_GIST_API_URL =
        "https://api.github.com/gists/22ed9c6ba463899e933427f7de1f0eef"

    /** How long a fetched TOTP configuration is reused: one hour. */
    private const val NUANCE_CACHE_TTL_MS = 60L * 60L * 1000L

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    // Standard Spotify web login URL without allow_password=1, so Spotify renders
    // federated sign-in options (Google, Facebook, Apple) alongside account registration.
    const val LOGIN_URL =
        "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"

    // Classic email + password login URL. Using allow_password=1 avoids Spotify's
    // passwordless email-challenge flow that can fail inside embedded WebViews.
    const val PASSWORD_LOGIN_URL =
        "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F" +
            "&method=password&allow_password=1&allow_signup=1"

    // Direct entry to Spotify's web signup flow.
    const val SIGNUP_URL = "https://www.spotify.com/signup"

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    /** Serializes fetches so concurrent callers share one network round trip. */
    private val nuanceMutex = Mutex()

    @Volatile
    private var cachedNuance: CachedNuance? = null

    @Serializable
    private data class Nuance(val s: String, val v: Int)

    private data class CachedNuance(val value: Nuance, val fetchedAtMs: Long)

    @Serializable
    private data class GistFile(val content: String)

    @Serializable
    private data class GistFiles(val files: Map<String, GistFile>)

    @Serializable
    private data class ServerTimeResponse(val serverTime: Long)

    /**
     * Builds a token request URL signed with the current TOTP configuration and
     * Spotify server time.
     */
    private suspend fun buildTokenUrl(): String {
        val nuance = fetchNuance()
        val serverTimeSec = fetchServerTime()
        val totp = generateTotp(nuance.s, serverTimeSec)

        return buildString {
            append(TOKEN_URL)
            append("?reason=transport")
            append("&productType=web-player")
            append("&totp=$totp")
            append("&totpServer=$totp")
            append("&totpVer=${nuance.v}")
        }
    }

    /**
     * Fetches an internal web-player access token using session cookies and TOTP.
     *
     * 1. Fetches the TOTP secret (see [fetchNuance])
     * 2. Gets the server time from Spotify
     * 3. Generates a 6-digit TOTP (SHA1, 30s interval)
     * 4. Calls /api/token with the TOTP and sp_dc cookie
     */
    suspend fun fetchAccessToken(
        spDc: String,
        spKey: String = "",
    ): Result<SpotifyInternalToken> = SpotifyRequests.answer {
        val tokenUrl = buildTokenUrl()

        val cookieHeader = buildString {
            append("sp_dc=$spDc")
            if (spKey.isNotEmpty()) {
                append("; sp_key=$spKey")
            }
        }

        val body = withContext(Dispatchers.IO) {
            try {
                httpGet(tokenUrl, mapOf("Cookie" to cookieHeader))
            } catch (error: Spotify.SpotifyException) {
                if (error.statusCode == 401 && spKey.isNotEmpty()) {
                    // Retry with sp_dc alone in case sp_key is stale or mismatched.
                    httpGet(tokenUrl, mapOf("Cookie" to "sp_dc=$spDc"))
                } else {
                    throw error
                }
            }
        }

        readSessionToken(body)
    }

    /** Reads the answer to a request with a session cookie. An anonymous token means that the cookie is no longer valid. */
    internal fun readSessionToken(body: String): SpotifyInternalToken {
        val token = json.decodeFromString<SpotifyInternalToken>(body)
        // An answer without a token says nothing about the cookie; it is a server's failure.
        if (token.accessToken.isBlank()) throw Spotify.SpotifyException(500, "Received no token")
        if (token.isAnonymous) {
            throw Spotify.SpotifyException(
                401,
                "Received anonymous token — sp_dc cookie is invalid or expired",
            )
        }
        return token
    }

    /**
     * Fetches a read-only anonymous web-player access token without user cookies.
     * Used for public catalog lookups such as search and artist metadata when
     * no valid user session cookie is available.
     */
    suspend fun fetchAnonymousToken(): Result<SpotifyInternalToken> = SpotifyRequests.answer {
        val tokenUrl = buildTokenUrl()
        val body = withContext(Dispatchers.IO) {
            httpGet(tokenUrl, emptyMap())
        }
        val token = json.decodeFromString<SpotifyInternalToken>(body)
        if (token.accessToken.isBlank()) {
            throw Spotify.SpotifyException(500, "Received empty anonymous token")
        }
        token
    }

    /**
     * Returns the current TOTP configuration.
     *
     * A configuration fetched less than [NUANCE_CACHE_TTL_MS] ago is returned from memory. Otherwise
     * the raw Gist file is read, and the Gist metadata endpoint is read when the raw file does not
     * yield a usable entry. A successful fetch replaces the cached configuration. When both reads
     * fail, the cached configuration is returned even if it has expired; with no cached value the
     * call fails with a 503 error that names both failures.
     */
    private suspend fun fetchNuance(): Nuance = nuanceMutex.withLock {
        val now = System.currentTimeMillis()
        cachedNuance
            ?.takeIf { now - it.fetchedAtMs < NUANCE_CACHE_TTL_MS }
            ?.let { return@withLock it.value }

        var rawFailure: Throwable? = null
        var apiFailure: Throwable? = null
        val fresh = withContext(Dispatchers.IO) {
            val raw = runCatching { selectLatestNuance(httpGet(NUANCE_RAW_URL, emptyMap())) }
            rawFailure = raw.exceptionOrNull()
            raw.getOrNull() ?: runCatching {
                val gist = json.decodeFromString<GistFiles>(httpGet(NUANCE_GIST_API_URL, emptyMap()))
                val content = gist.files.values.firstOrNull()?.content
                    ?: throw Spotify.SpotifyException(500, "Gist has no files")
                selectLatestNuance(content)
            }.also { apiFailure = it.exceptionOrNull() }.getOrNull()
        }

        if (fresh != null) {
            cachedNuance = CachedNuance(fresh, now)
            return@withLock fresh
        }
        cachedNuance?.let { return@withLock it.value }
        throw Spotify.SpotifyException(
            503,
            "Failed to fetch current TOTP configuration " +
                "(raw: ${safeMessage(rawFailure)}; API: ${safeMessage(apiFailure)})",
        )
    }

    /**
     * Parses a JSON list of TOTP configurations and returns the entry with the highest version.
     * Entries with a blank secret or a version of zero or less are ignored. When two entries share
     * the highest version, the first one in the list is returned.
     */
    private fun selectLatestNuance(body: String): Nuance {
        val nuances = json.decodeFromString<List<Nuance>>(body)
        return nuances.asSequence()
            .filter { it.s.isNotBlank() && it.v > 0 }
            .maxByOrNull { it.v }
            ?: throw Spotify.SpotifyException(500, "No valid nuance data found")
    }

    /** The first line of [error]'s message, at most 160 characters, for use in error text. */
    private fun safeMessage(error: Throwable?): String =
        error?.message?.lineSequence()?.firstOrNull()?.take(160) ?: "unknown error"

    private suspend fun fetchServerTime(): Long = withContext(Dispatchers.IO) {
        val body = try {
            httpGet(SERVER_TIME_URL, emptyMap())
        } catch (e: Exception) {
            throw Spotify.SpotifyException(
                503,
                "Failed to fetch Spotify server time: ${e.message}",
            )
        }
        val response = json.decodeFromString<ServerTimeResponse>(body)
        response.serverTime
    }

    /**
     * Generates a 6-digit TOTP using HMAC-SHA1 (RFC 6238).
     * @param secret Base32-encoded shared secret
     * @param serverTimeSec Spotify server time in seconds since epoch
     */
    private fun generateTotp(secret: String, serverTimeSec: Long): String {
        val key = base32Decode(secret)
        val interval = 30L
        val timeStep = floor(serverTimeSec.toDouble() / interval).toLong()

        val timeBytes = ByteArray(8)
        var value = timeStep
        for (i in 7 downTo 0) {
            timeBytes[i] = (value and 0xFF).toByte()
            value = value shr 8
        }

        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(timeBytes)

        val offset = hash[hash.size - 1].toInt() and 0x0F
        val code = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)

        val otp = code % 1_000_000
        return otp.toString().padStart(6, '0')
    }

    private fun base32Decode(input: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val cleaned = input.uppercase().replace("=", "")

        val output = mutableListOf<Byte>()
        var buffer = 0
        var bitsLeft = 0

        for (c in cleaned) {
            val value = alphabet.indexOf(c)
            if (value < 0) continue
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                output.add(((buffer shr bitsLeft) and 0xFF).toByte())
            }
        }

        return output.toByteArray()
    }

    private fun httpGet(urlString: String, extraHeaders: Map<String, String>): String {
        if (!Spotify.hooks.networkAllowed()) throw java.io.IOException("Offline")
        val connection = URL(urlString).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            connection.setRequestProperty("Accept-Language", "en")
            for ((key, value) in extraHeaders) {
                connection.setRequestProperty(key, value)
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { reader ->
                    val buffer = CharArray(8 * 1024)
                    var used = 0
                    while (used < buffer.size) {
                        val count = reader.read(buffer, used, buffer.size - used)
                        if (count <= 0) break
                        used += count
                    }
                    String(buffer, 0, used)
                } ?: ""
                throw Spotify.SpotifyException(
                    responseCode,
                    "HTTP $responseCode: $errorBody",
                )
            }

            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
