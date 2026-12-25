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
package com.music.spotui.plugin.host.registry

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.LyricsQuery
import com.music.spotui.plugin.api.v1.LyricsResult
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.RemoteDevice
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult

/**
 * Records that a [BuiltInProvider] accepted a playback request. The provider keeps playing the
 * request itself; the host does not receive a stream.
 *
 * @property providerId the stable ID of the provider that claimed the request
 */
data class PlaybackClaim(val providerId: String)

/**
 * Opaque hook representing a built-in Spotishit host provider so it can participate in
 * capability ordering and fallback alongside external plugins without exposing internal
 * host implementations to the plugin module.
 */
interface BuiltInProvider {
    /** Stable identifier for this built-in provider (for example `"direct"`). */
    val providerId: String

    /** Human-readable provider name for UI and pinned error messages. */
    val displayName: String

    /** Capabilities supported by this built-in provider. */
    val capabilities: Set<ProviderCapability>

    /** Default priority used when no explicit user ordering exists; higher runs earlier. */
    val defaultPriority: Int
        get() = 50

    /**
     * True for a provider that serves only the requests that name it. It takes no part in the
     * order of the sources and is not asked for any other song.
     */
    val pinnedOnly: Boolean
        get() = false

    /** Whether this provider should be considered for [qualityTier]. */
    fun supportsQuality(qualityTier: String): Boolean = true

    /** Whether this provider is permitted on [networkType]. */
    fun supportsNetwork(networkType: Int): Boolean = true

    suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Match unsupported"),
            ),
        )

    suspend fun resolveStream(
        track: TrackDescriptor,
        previousMatch: MatchResult?,
    ): PluginHostResult<StreamResult> =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Stream unsupported"),
            ),
        )

    /**
     * Returns true when this provider already holds a fresh, verified stream for [track] in memory
     * so interactive dispatch can serve it immediately without waiting behind slower extensions.
     */
    fun hasCachedStream(track: TrackDescriptor): Boolean = false

    /**
     * Speculative prefetch hints for upcoming or visible tracks. Built-in providers that support
     * precaching (such as Orpheon extensions) override this to resolve and warm intro prefixes.
     */
    suspend fun prefetchHints(tracks: List<TrackDescriptor>, urgent: Boolean) {}

    /**
     * Claims playback of [track] through the provider's own engine, which starts the audio itself.
     * Returns `null` when the provider does not claim playback; the dispatcher then calls
     * [resolveStream]. A success means the provider accepted the request. Failures after the
     * claim are reported by the provider and handled by its caller, which may ask the dispatcher
     * for the next candidate.
     */
    suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim>? = null

    /**
     * Downloads [track] through the provider's own engine. The result is `true` when the provider
     * committed a complete file, `false` when it did not. Returns `null` when the provider does
     * not handle downloads this way; the dispatcher then uses [startDownload] and [canDownload].
     */
    suspend fun downloadClaimed(track: TrackDescriptor): PluginHostResult<Boolean>? = null

    suspend fun canDownload(track: TrackDescriptor): Boolean = false

    suspend fun startDownload(
        request: DownloadRequest,
        callback: IDownloadCallback,
    ): PluginHostResult<Unit> =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Download unsupported"),
            ),
        )

    suspend fun cancelDownload(requestId: String) {}

    suspend fun fetchLyrics(query: LyricsQuery): PluginHostResult<LyricsResult> =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Lyrics unsupported"),
            ),
        )

    suspend fun getRemoteDevices(): PluginHostResult<List<RemoteDevice>> =
        PluginHostResult.Success(emptyList())

    suspend fun getActiveRemoteDevice(): PluginHostResult<RemoteDevice?> =
        PluginHostResult.Success(null)

    suspend fun transferToRemote(
        deviceId: String,
        spotifyTrackId: String,
        positionMs: Long,
    ): PluginError = PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Connect unsupported")

    suspend fun pauseRemote(deviceId: String): PluginError =
        PluginError(code = PluginContract.ErrorCode.ERROR_UNSUPPORTED, message = "Connect unsupported")

    suspend fun queryRemoteTrackPosition(spotifyTrackId: String): Long = -1L
}
