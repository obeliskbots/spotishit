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

import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.debug.ExtensionDebug

/** Writes to the extension debug journal which source a song was played from, and why not from others. */
internal object PlaybackJournal {

    /**
     * Writes one playback event per source involved in a playback decision: the source that
     * played, and every source that could not play or was passed over, with the reason the
     * dispatcher recorded.
     */
    fun record(
        track: TrackDescriptor,
        interactiveTap: Boolean,
        pinnedProviderId: String?,
        result: PluginHostResult<ResolvedPlayback>,
        elapsedMs: Long,
    ) {
        runCatching {
            val label = label(track, interactiveTap, pinnedProviderId)
            val attempts = when (result) {
                is PluginHostResult.Success -> result.value.attempts
                is PluginHostResult.Failure -> (result.error as? PluginHostError.AllProvidersFailed)?.attempts.orEmpty()
            }
            attempts.forEach { recordAttempt(it, label) }
            when (result) {
                is PluginHostResult.Success -> recordPlayed(result.value, track, label, attempts.size, elapsedMs)
                is PluginHostResult.Failure -> recordPinnedFailure(result.error, label, elapsedMs)
            }
        }
    }

    private fun label(track: TrackDescriptor, interactiveTap: Boolean, pinnedProviderId: String?) = buildString {
        append('"').append(track.title.ifBlank { track.spotishitTrackId }).append('"')
        if (track.artists.isNotEmpty()) append(" by ").append(track.artists.joinToString(", "))
        append(if (interactiveTap) " (tap" else " (background")
        if (pinnedProviderId != null) append(", pinned to ").append(pinnedProviderId)
        append(", ").append(track.preferredQuality).append(')')
    }

    private fun recordAttempt(attempt: ProviderAttemptError, label: String) {
        val reason = when (val error = attempt.error) {
            is PluginHostError.PluginReported -> error.pluginError.message.ifBlank { error.message }
            else -> error.message
        }
        val skipped = reason.startsWith("Skipped") || reason.startsWith("Deferred")
        ExtensionDebug.record(
            attempt.providerId,
            ExtensionDebug.Kind.PLAYBACK,
            if (skipped) ExtensionDebug.Level.INFO else ExtensionDebug.Level.WARN,
            (if (skipped) ExtensionDebug.SKIPPED + " " else "Could not play ") + "$label: $reason",
        )
    }

    private fun recordPlayed(
        played: ResolvedPlayback,
        track: TrackDescriptor,
        label: String,
        otherAttempts: Int,
        elapsedMs: Long,
    ) {
        val how = when {
            played.claimed -> "claimed by the built-in source"
            played.fromPlaybackCache -> "from the playback cache"
            else -> "tier ${played.streamTier ?: track.preferredQuality}"
        }
        ExtensionDebug.record(
            played.providerId,
            ExtensionDebug.Kind.PLAYBACK,
            ExtensionDebug.Level.INFO,
            "${ExtensionDebug.PLAYED} $label, $how, after $otherAttempts other attempt(s)",
            elapsedMs,
        )
    }

    private fun recordPinnedFailure(error: PluginHostError, label: String, elapsedMs: Long) {
        val pinned = error as? PluginHostError.PinnedUnavailable ?: return
        ExtensionDebug.record(
            pinned.pluginId,
            ExtensionDebug.Kind.PLAYBACK,
            ExtensionDebug.Level.WARN,
            "Could not play $label: ${pinned.userMessage}",
            elapsedMs,
        )
    }
}
