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
package com.music.spotui.stream

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.api.v1.PluginError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The built-in Direct provider as seen by the plugin host.
 *
 * Playback and download use the existing Direct entry points, the same calls the shipped routes
 * make: [ProtectedSpotify.begin] claims a playback request, and [DirectSave.start] saves the track
 * Direct is playing. Direct plays and saves through its own engine, so this adapter reports a
 * claim or a committed download rather than a stream. Later failures are reported by Direct's
 * shipped callbacks, and the caller continues the chain with Direct excluded.
 */
internal class DirectProvider : BuiltInProvider {
    override val providerId: String = ProviderDefaults.DIRECT_ID
    override val displayName: String = "Direct (built in)"
    override val capabilities: Set<ProviderCapability> =
        setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)

    /**
     * Direct is left out of the candidates on a device whose DRM module the license service
     * refuses ([DirectDeviceVerdict]), so the dispatcher asks the other sources instead of
     * deferring to Direct.
     */
    override fun supportsQuality(qualityTier: String): Boolean =
        !DirectDeviceVerdict.unavailable(PlaybackAccounts.context())

    suspend fun claimPlayback(context: Context, query: String, song: SongsModel, token: Long): PluginHostResult<PlaybackClaim> =
        withContext(Dispatchers.Main.immediate) {
            if (!SongPlayer.isCurrentPluginRequest(query, token)) {
                return@withContext unsupported("the playback request is no longer current")
            }
            if (SongPlayer.tryPlayDirectSavedCache(context, query, song, token)) {
                return@withContext PluginHostResult.Success(PlaybackClaim(providerId))
            }
            if (PlaybackStart.isInBackoff(context, query)) {
                val remainingMs = PlaybackStart.backoffRemainingMs()
                val rateLimited = PlaybackStart.isHttpRateLimited()
                val errorCode = if (rateLimited) {
                    PluginContract.ErrorCode.ERROR_RATE_LIMITED
                } else {
                    PluginContract.ErrorCode.ERROR_NOT_FOUND
                }
                val userMsg = if (rateLimited) {
                    "Direct playback is temporarily rate-limited"
                } else {
                    "Direct is temporarily unavailable"
                }
                return@withContext PluginHostResult.Failure(
                    PluginHostError.PluginReported(
                        providerId,
                        PluginError(
                            code = errorCode,
                            message = if (rateLimited) "Direct rate-limited (${remainingMs}ms remaining)" else "Direct in cooldown",
                            userMessage = userMsg,
                            retryAfterMs = remainingMs,
                        ),
                    ),
                )
            }
            if (PlaybackStart.beginDirectSingleFlight(context, query, song, token)) {
                PluginHostResult.Success(PlaybackClaim(providerId))
            } else {
                PluginHostResult.Failure(
                    PluginHostError.PluginReported(
                        providerId,
                        PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = "Direct has no playable copy"),
                    ),
                )
            }
        }

    override suspend fun downloadClaimed(track: TrackDescriptor): PluginHostResult<Boolean>? {
        val job = PluginRoutes.downloadJob(track.spotishitTrackId) ?: return null
        // The Direct save entry point captures only the track that Direct is playing, as the
        // shipped download route checks before calling it.
        if (SongPlayer.currentSource != "Direct" || SongPlayer.currentRequest != job.song.url) return null
        val committed = CompletableDeferred<Boolean>()
        val accepted = withContext(Dispatchers.Main) {
            DirectSave.start(job.context, job.song) { saved: Boolean ->
                committed.complete(saved)
                Unit
            }
        }
        if (!accepted) return null
        val saved = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) { committed.await() } ?: false
        return PluginHostResult.Success(saved)
    }

    private fun unsupported(message: String): PluginHostResult.Failure =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = message),
            ),
        )

    private companion object {
        /** Longest wait for Direct to report a save before the download is treated as failed. */
        const val DOWNLOAD_TIMEOUT_MS: Long = 180_000L
    }
}
