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

package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the [Spotify] client supplied with a valid web access token.
 *
 * A token is minted from the stored `sp_dc` cookie (and the optional `sp_key`
 * cookie) through [SpotifyAuth.fetchAccessToken]. The token is reused until
 * one minute before its reported expiry, after which the next call mints a new
 * one. Calls are serialised so that concurrent callers share one request.
 */
object SpotifyTokenProvider {
    private const val TAG = "SpotifyTokenProvider"

    /** Refresh margin before the reported expiry, in milliseconds. */
    private const val EXPIRY_MARGIN_MS = 60_000L

    /**
     * Minimum time a freshly fetched token is reused before another fetch is attempted.
     * Prevents a tight refresh loop when the token endpoint returns a cached token whose
     * remaining lifetime is already inside [EXPIRY_MARGIN_MS].
     */
    private const val MIN_TOKEN_REUSE_MS = 30_000L

    /** Cooldown after a 401 primary token failure for the same sp_dc cookie. */
    private const val PRIMARY_401_COOLDOWN_MS = 60_000L

    private val mutex = Mutex()
    private val publicMutex = Mutex()

    @Volatile
    private var expiresAtMs: Long = 0L
    private var primary401AtMs: Long = 0L
    private var failedSpDc: String = ""

    @Volatile
    private var publicToken: String? = null

    @Volatile
    private var publicExpiresAtMs: Long = 0L

    internal fun effectiveExpiryMs(reportedExpiryMs: Long, nowMs: Long): Long =
        maxOf(reportedExpiryMs, nowMs + EXPIRY_MARGIN_MS + MIN_TOKEN_REUSE_MS)

    /**
     * Returns true when [Spotify] holds a token that is still valid or when a
     * new token was minted. Returns false when no `sp_dc` cookie is stored or
     * when the token request fails.
     */
    suspend fun ensureToken(context: Context): Boolean = mutex.withLock {
        val now = System.currentTimeMillis()
        if (Spotify.accessToken != null && now < expiresAtMs - EXPIRY_MARGIN_MS) {
            return@withLock true
        }
        val spDc = SpotifySession.spDc(context)
        if (spDc.isBlank()) {
            Log.w(TAG, "No sp_dc cookie set — Spotify data unavailable")
            if (Spotify.accessToken != null) {
                Spotify.accessToken = null
                expiresAtMs = 0L
            }
            return@withLock false
        }
        if (spDc == failedSpDc && now - primary401AtMs < PRIMARY_401_COOLDOWN_MS) {
            return@withLock false
        }
        val spKey = SpotifySession.spKey(context)
        val res = SpotifyAuth.fetchAccessToken(spDc, spKey)
        com.music.spotui.stream.PlaybackStart.auditNetworkRequest(
            "token_refresh",
            "api/token",
            if (res.isSuccess) 200 else 0,
        )
        res.fold(
            onSuccess = { token ->
                val fetchDoneMs = System.currentTimeMillis()
                val previousToken = Spotify.accessToken
                failedSpDc = ""
                primary401AtMs = 0L
                expiresAtMs = effectiveExpiryMs(token.accessTokenExpirationTimestampMs, fetchDoneMs)
                Spotify.accessToken = token.accessToken
                Log.d(TAG, "Spotify token refreshed")
                if (token.accessToken != previousToken) {
                    com.music.spotui.connect.ConnectManager.onTokenAvailable()
                }
                true
            },
            onFailure = { error ->
                if ((error as? Spotify.SpotifyException)?.statusCode == 401) {
                    failedSpDc = spDc
                    primary401AtMs = System.currentTimeMillis()
                    if (Spotify.accessToken != null) {
                        Spotify.accessToken = null
                        expiresAtMs = 0L
                    }
                }
                Log.e(TAG, "Failed to fetch Spotify token", error)
                false
            },
        )
    }

    /**
     * Returns a bearer token suitable for read-only public catalog queries
     * (search, artist metadata, album pages). Uses the signed-in primary token
     * when available and falls back to a cached anonymous web-player token when
     * primary authentication is absent or rejected.
     */
    suspend fun ensureReadToken(context: Context): String? {
        if (ensureToken(context)) {
            val primary = Spotify.accessToken
            if (!primary.isNullOrBlank()) {
                return primary
            }
        }
        return publicMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = publicToken
            if (!cached.isNullOrBlank() && now < publicExpiresAtMs - EXPIRY_MARGIN_MS) {
                Spotify.publicAccessToken = cached
                return@withLock cached
            }
            val res = SpotifyAuth.fetchAnonymousToken()
            res.fold(
                onSuccess = { token ->
                    val fetchDoneMs = System.currentTimeMillis()
                    publicToken = token.accessToken
                    publicExpiresAtMs = effectiveExpiryMs(token.accessTokenExpirationTimestampMs, fetchDoneMs)
                    Spotify.publicAccessToken = token.accessToken
                    Log.d(TAG, "Anonymous catalog token refreshed")
                    token.accessToken
                },
                onFailure = { error ->
                    Log.w(TAG, "Failed to fetch anonymous catalog token", error)
                    null
                },
            )
        }
    }

    /**
     * Returns true when either a valid primary token or a valid anonymous
     * catalog token is ready on [Spotify] for read-only catalog requests.
     */
    suspend fun ensurePublicCatalogToken(context: Context): Boolean =
        !ensureReadToken(context).isNullOrBlank()

    /** Returns true when a primary token is held and has not reached the refresh margin. */
    fun isTokenValid(): Boolean =
        Spotify.accessToken != null && System.currentTimeMillis() < expiresAtMs - EXPIRY_MARGIN_MS

    /**
     * Returns the currently valid token for read-only catalog requests without
     * performing network I/O, or null when a refresh is needed.
     */
    fun currentReadToken(): String? {
        val now = System.currentTimeMillis()
        val primary = Spotify.accessToken
        if (!primary.isNullOrBlank() && now < expiresAtMs - EXPIRY_MARGIN_MS) {
            return primary
        }
        val anon = publicToken
        if (!anon.isNullOrBlank() && now < publicExpiresAtMs - EXPIRY_MARGIN_MS) {
            return anon
        }
        return null
    }

    /**
     * Marks cached tokens as expired so the next read request mints a fresh token.
     */
    fun invalidateReadToken() {
        expiresAtMs = 0L
        primary401AtMs = 0L
        failedSpDc = ""
        publicToken = null
        publicExpiresAtMs = 0L
        Spotify.publicAccessToken = null
    }

    /**
     * Installs a token minted elsewhere (for example by the web player login)
     * together with its expiry timestamp in milliseconds.
     */
    fun setMintedToken(accessToken: String, expiresAtMs: Long) {
        val previousToken = Spotify.accessToken
        failedSpDc = ""
        primary401AtMs = 0L
        this.expiresAtMs = if (accessToken.isNotBlank()) {
            effectiveExpiryMs(expiresAtMs, System.currentTimeMillis())
        } else {
            expiresAtMs
        }
        Spotify.accessToken = accessToken
        if (accessToken.isNotBlank() && accessToken != previousToken) {
            com.music.spotui.connect.ConnectManager.onTokenAvailable()
        }
    }
}
