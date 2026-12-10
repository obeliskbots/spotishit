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
package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.LyricsResult
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.RemoteDevice
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.ProviderAttemptError
import java.io.File

/**
 * Resolved playback result produced by [PluginDispatcher.resolvePlayback].
 *
 * A stream result is present when the provider returned media for the host to play. A claimed
 * result (`claimed == true`, [streamResult] null) means a built-in provider accepted the request
 * and plays it through its own engine.
 */
data class ResolvedPlayback(
    val providerId: String,
    val providerDisplayName: String,
    val isBuiltIn: Boolean,
    val matchResult: MatchResult?,
    val streamResult: StreamResult?,
    val attempts: List<ProviderAttemptError> = emptyList(),
    val claimed: Boolean = false,
    val streamTier: String? = null,
    val fromPlaybackCache: Boolean = false,
)

/**
 * Completed download result. For a staged download, [stagingFile] holds the verified file that
 * the caller commits atomically. For a download a built-in provider committed itself,
 * [committed] is true and [stagingFile] is null.
 */
data class DownloadOutcome(
    val requestId: String,
    val providerId: String,
    val stagingFile: File?,
    val metadata: AudioMetadata,
    val committed: Boolean = false,
)

/**
 * Progress update emitted while a download transfer is running.
 */
data class DownloadProgress(
    val requestId: String,
    val providerId: String,
    val bytesWritten: Long,
    val totalBytes: Long,
)

/**
 * Resolved lyrics payload with any `ParcelFileDescriptor` content already materialized if present.
 */
data class ResolvedLyrics(
    val providerId: String,
    val result: LyricsResult,
    val resolvedContent: String?,
)

/**
 * Connect device snapshot tagged with the originating Connect provider ID.
 */
data class ProviderRemoteDevice(
    val providerId: String,
    val device: RemoteDevice,
)

/**
 * Side-effect events surfaced by [PluginDispatcher] for host UI presentation.
 */
sealed class DispatcherEvent {
    data class AuthRequired(
        val pluginId: String,
        val displayName: String,
        val authActivityAction: String?,
        val error: PluginError,
    ) : DispatcherEvent()

    data class AccountSuspended(
        val pluginId: String,
        val displayName: String,
        val error: PluginError,
    ) : DispatcherEvent()

    /**
     * Emitted when an extension that requires sign-in is skipped because the user is signed out,
     * or when any extension reports `ERROR_AUTH_REQUIRED`.
     */
    data class SignInNeeded(
        val pluginId: String,
        val displayName: String,
        val trackKey: String? = null,
    ) : DispatcherEvent()
}
