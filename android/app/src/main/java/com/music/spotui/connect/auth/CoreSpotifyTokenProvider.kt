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
package com.music.spotui.connect.auth

import android.content.Context
import com.metrolist.spotify.Spotify
import com.music.spotui.connect.SpotifyMode
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider as AppSpotifyTokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

data class SpotifyToken(
    val accessToken: String,
    val clientToken: String? = null,
    val expiresAtEpochMs: Long = 0L,
) {
    override fun toString(): String = "SpotifyToken(expiresAtEpochMs=$expiresAtEpochMs)"
}

/**
 * Abstraction for obtaining and refreshing the user's Spotify web access token.
 */
interface SpotifyTokenProvider {
    fun currentToken(): SpotifyToken?
    fun refreshToken(rejectedAccessToken: String?): SpotifyToken?
    fun markRejected(accessToken: String)
    fun clearRejection()
}

/**
 * Supplies Spotify web access tokens directly from the app's own [AppSpotifyTokenProvider]
 * and [SpotifySession] when [SpotifyMode.enabled] is true.
 */
class CoreSpotifyTokenProvider(
    context: Context,
) : SpotifyTokenProvider {

    private val appContext = context.applicationContext
    private var rejectedBearer: String? = null

    @Synchronized
    override fun currentToken(): SpotifyToken? {
        if (!SpotifyMode.enabled(appContext)) return null
        if (SpotifySession.spDc(appContext).isBlank()) return null

        val current = Spotify.accessToken?.takeIf { it.isNotBlank() && it != rejectedBearer }
        if (current != null && AppSpotifyTokenProvider.isTokenValid()) {
            return SpotifyToken(accessToken = current)
        }
        return mintToken()
    }

    @Synchronized
    override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? {
        if (!rejectedAccessToken.isNullOrBlank()) {
            rejectedBearer = rejectedAccessToken
            if (Spotify.accessToken == rejectedAccessToken) {
                Spotify.accessToken = null
            }
        }
        if (!SpotifyMode.enabled(appContext)) return null
        if (SpotifySession.spDc(appContext).isBlank()) return null
        return mintToken()
    }

    @Synchronized
    override fun markRejected(accessToken: String) {
        if (accessToken.isNotEmpty()) {
            rejectedBearer = accessToken
            if (Spotify.accessToken == accessToken) {
                Spotify.accessToken = null
            }
        }
    }

    @Synchronized
    override fun clearRejection() {
        rejectedBearer = null
    }

    private fun mintToken(): SpotifyToken? {
        val ok = runCatching {
            runBlocking(Dispatchers.IO) {
                AppSpotifyTokenProvider.ensureToken(appContext)
            }
        }.getOrDefault(false)
        if (!ok) return null
        val minted = Spotify.accessToken?.takeIf { it.isNotBlank() && it != rejectedBearer } ?: return null
        rejectedBearer = null
        return SpotifyToken(accessToken = minted)
    }
}
