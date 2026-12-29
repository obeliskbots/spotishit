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

import android.util.Log
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.binding.closeDescriptors
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.plugin.host.bundle.SitePolicy
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import kotlinx.coroutines.CancellationException

/**
 * Asks one source for one song: a stream the host already holds, a built-in source that plays the
 * song itself, or the source's match followed by its stream. Whether another source is asked
 * afterwards is decided by the caller.
 */
internal class SourceLookup(
    private val bindingManager: PluginBindingManager,
    private val timeoutConfig: HostTimeoutConfig,
    private val signIn: SignInCheck,
    private val refusesLocal: (host: String) -> Boolean,
    private val listenerSites: (String) -> List<String> = { emptyList() },
) {
    /**
     * The stream of [track] from [candidate], or its refusal. A premium quality that the source
     * does not have is asked once more as Lossless when [allowQualityDowngradeRetry] is set; that
     * pair of source and tier is then added to [attempted]. Throws [CancellationException] when
     * [isCurrent] turns false between two steps.
     *
     * [foreground] says that a listener waits for this start (a tap or the continuation of a
     * playing stream); its calls may use the threads that speculative calls leave free.
     */
    suspend fun resolve(
        candidate: ProviderCandidate,
        track: TrackDescriptor,
        matchTimeoutMs: Long,
        allowQualityDowngradeRetry: Boolean,
        attempted: MutableSet<Pair<String, String>>? = null,
        isCurrent: () -> Boolean = { true },
        cachedStream: (String, TrackDescriptor) -> StreamResult? = { _, _ -> null },
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>? =
            BuiltInProvider::claimPlayback,
        foreground: Boolean = true,
    ): PluginHostResult<ResolvedPlayback> {
        if (!isCurrent()) throw selectionChanged()
        if (isExtensionCandidate(candidate)) {
            cachedStream(candidate.id, track)?.let { return played(candidate, track, match = null, stream = it) }
        }
        when (candidate) {
            is ProviderCandidate.External -> {
                signIn.refusal(candidate)?.let { return it }
                if (!isCurrent()) throw selectionChanged()
            }
            is ProviderCandidate.BuiltIn -> when (val claim = claimBuiltIn(candidate.provider, track)) {
                null -> Unit
                is PluginHostResult.Success -> return claimed(candidate)
                is PluginHostResult.Failure -> return claim
            }
        }
        val match = when (val matched = match(candidate, track, matchTimeoutMs, foreground)) {
            is PluginHostResult.Success -> matched.value
            is PluginHostResult.Failure -> return matched
        }

        if (!isCurrent()) throw selectionChanged()
        match?.let { otherRecording(candidate, track, it) }?.let { return it }
        val stream = when (candidate) {
            is ProviderCandidate.BuiltIn -> candidate.provider.resolveStream(track, match)
            is ProviderCandidate.External -> extensionStream(candidate, track, match, foreground, allowQualityDowngradeRetry)
        }
        return when (stream) {
            is PluginHostResult.Success -> played(candidate, track, match, stream.value)
            is PluginHostResult.Failure -> {
                val reported = stream.error as? PluginHostError.PluginReported
                if (!allowQualityDowngradeRetry ||
                    reported?.pluginError?.code != PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE ||
                    !isDowngradableQuality(track.preferredQuality)
                ) {
                    return stream
                }
                attempted?.add(candidate.id to PluginContract.Quality.LOSSLESS)
                resolve(
                    candidate = candidate,
                    track = track.copy(preferredQuality = PluginContract.Quality.LOSSLESS),
                    matchTimeoutMs = matchTimeoutMs,
                    allowQualityDowngradeRetry = false,
                    attempted = attempted,
                    isCurrent = isCurrent,
                    cachedStream = cachedStream,
                    claimBuiltIn = claimBuiltIn,
                    foreground = foreground,
                )
            }
        }
    }

    private fun played(
        candidate: ProviderCandidate,
        track: TrackDescriptor,
        match: MatchResult?,
        stream: StreamResult,
    ): PluginHostResult<ResolvedPlayback> = PluginHostResult.Success(
        ResolvedPlayback(
            providerId = candidate.id,
            providerDisplayName = candidate.displayName,
            isBuiltIn = candidate is ProviderCandidate.BuiltIn,
            matchResult = match,
            streamResult = stream,
            streamTier = track.preferredQuality,
        ),
    )

    private fun claimed(builtIn: ProviderCandidate.BuiltIn): PluginHostResult<ResolvedPlayback> = PluginHostResult.Success(
        ResolvedPlayback(
            providerId = builtIn.id,
            providerDisplayName = builtIn.displayName,
            isBuiltIn = true,
            matchResult = null,
            streamResult = null,
            claimed = true,
        ),
    )

    /** What [candidate] finds for [track], or null when it streams without a match of its own. */
    private suspend fun match(
        candidate: ProviderCandidate,
        track: TrackDescriptor,
        timeoutMs: Long,
        foreground: Boolean,
    ): PluginHostResult<MatchResult?> = when (candidate) {
        is ProviderCandidate.BuiltIn ->
            if (ProviderCapability.MATCH in candidate.provider.capabilities) {
                candidate.provider.matchTrack(track)
            } else {
                PluginHostResult.Success(null)
            }
        is ProviderCandidate.External ->
            if ((candidate.approvedCapabilities and PluginContract.Capability.CAP_MEDIA_MATCH) != 0) {
                extensionMatch(candidate, track, timeoutMs, foreground)
            } else {
                PluginHostResult.Success(null)
            }
    }

    private suspend fun extensionMatch(
        candidate: ProviderCandidate.External,
        track: TrackDescriptor,
        timeoutMs: Long,
        foreground: Boolean,
    ): PluginHostResult<MatchResult> = bindingManager.execute(
        plugin = candidate.plugin,
        operationName = "matchTrack",
        timeoutMs = timeoutMs,
        foreground = foreground,
    ) { session ->
        withPart(candidate.id, PluginContract.Capability.CAP_MEDIA_MATCH, session.mediaSource) { media ->
            val result = media.matchTrack(track)
            if (result == null) {
                PluginHostResult.Failure(
                    PluginHostError.BindingFailed(candidate.id, "matchTrack returned null"),
                )
            } else if (!result.matched) {
                val err = result.error ?: PluginError(
                    code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                    message = "No match found",
                )
                PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err))
            } else {
                PluginHostResult.Success(result)
            }
        }
    }

    /** The refusal of [match] when it is another recording than [track], or null when it can be used. */
    private fun otherRecording(
        candidate: ProviderCandidate,
        track: TrackDescriptor,
        match: MatchResult,
    ): PluginHostResult.Failure? {
        val reason = otherRecordingReason(track, match) ?: return null
        logSources { "${candidate.id} matched '${match.matchedTitle}' for '${track.title}'; not used, $reason" }
        return PluginHostResult.Failure(
            reported(
                candidate.id,
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "${candidate.displayName} found another recording: $reason",
            ),
        )
    }

    /**
     * Why [match] is another recording than [track] by the title and artists its provider reports,
     * or null when it can be used. What the listener chose is never questioned: a song pinned to
     * its provider, and a match that the provider labels as the listener's own alternative.
     */
    private fun otherRecordingReason(track: TrackDescriptor, match: MatchResult): String? {
        if (track.pinned || match.displayLabel.orEmpty().startsWith(LISTENER_CHOICE_LABEL)) return null
        return RecordingIdentity.mismatch(
            wanted = RecordingIdentity.Recording(track.title, track.artists, track.isrc),
            found = RecordingIdentity.Recording(match.matchedTitle.orEmpty(), match.matchedArtists, match.matchedIsrc),
        )
    }

    private suspend fun extensionStream(
        candidate: ProviderCandidate.External,
        track: TrackDescriptor,
        match: MatchResult?,
        foreground: Boolean,
        allowQualityDowngradeRetry: Boolean,
    ): PluginHostResult<StreamResult> = bindingManager.execute(
        plugin = candidate.plugin,
        operationName = "resolveStream",
        timeoutMs = timeoutConfig.resolveStreamTimeoutMs,
        foreground = foreground,
    ) { session ->
        withPart(candidate.id, PluginContract.Capability.CAP_MEDIA_STREAM, session.mediaSource) { media ->
            val stream = media.resolveStream(track, match)
            if (stream == null) {
                PluginHostResult.Failure(
                    PluginHostError.InvalidStreamResult(candidate.id, "resolveStream returned null"),
                )
            } else if (stream.status != PluginContract.StreamStatus.OK) {
                val asksForLossless = allowQualityDowngradeRetry && stream.fallbackToLossless &&
                    isDowngradableQuality(track.preferredQuality)
                refusedStream(candidate.id, stream, asksForLossless)
            } else {
                blockedBySites(candidate, stream) ?: PluginHostResult.Success(stream)
            }
        }
    }

    /**
     * The failure for a [stream] whose status is not OK. With [asksForLossless] it is reported as a
     * missing quality, so [resolve] asks the source for Lossless.
     */
    private fun refusedStream(
        pluginId: String,
        stream: StreamResult,
        asksForLossless: Boolean,
    ): PluginHostResult.Failure {
        stream.closeDescriptors()
        val defaultCode = when (stream.status) {
            PluginContract.StreamStatus.NOT_FOUND -> PluginContract.ErrorCode.ERROR_NOT_FOUND
            PluginContract.StreamStatus.AUTH_REQUIRED -> PluginContract.ErrorCode.ERROR_AUTH_REQUIRED
            else -> PluginContract.ErrorCode.ERROR_UNKNOWN
        }
        val error = stream.error ?: PluginError(
            code = defaultCode,
            message = "Stream status=${stream.status}",
        )
        return PluginHostResult.Failure(
            PluginHostError.PluginReported(
                pluginId,
                if (asksForLossless) error.copy(code = PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE) else error,
            ),
        )
    }

    /** The refusal of a stream address that a sandboxed extension may not use, or null. */
    private fun blockedBySites(candidate: ProviderCandidate.External, stream: StreamResult): PluginHostResult.Failure? {
        if (!candidate.plugin.isSandboxedBundle || stream.transportType != PluginContract.TransportType.URL) return null
        // Servers the listener added count as the extension's own, also on the home network.
        val added = if (candidate.plugin.listenerSites) {
            runCatching { listenerSites(candidate.plugin.pluginId) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val site = SitePolicy.evaluate(stream.streamUrl, candidate.plugin.allowedSites + added)
        val reason = when {
            site is SitePolicy.Decision.Denied -> site.reason
            site is SitePolicy.Decision.Allowed &&
                SitePolicy.evaluate(stream.streamUrl, added) !is SitePolicy.Decision.Allowed &&
                refusesLocal(site.normalizedHost) -> LocalNetworkAccess.REFUSED
            else -> return null
        }
        stream.closeDescriptors()
        runCatching { Log.w("ExtensionNet", "Refused stream URL from ${candidate.id}: $reason") }
        return PluginHostResult.Failure(
            PluginHostError.InvalidStreamResult(candidate.id, "Stream URL blocked by site policy: $reason"),
        )
    }

    private fun isDowngradableQuality(quality: String): Boolean {
        val q = quality.lowercase()
        return q == PluginContract.Quality.ATMOS || q == PluginContract.Quality.HIRES
    }

    private companion object {
        /** How the label of a match begins that the listener chose in the extension for one song. */
        const val LISTENER_CHOICE_LABEL = "Alternative ("
    }
}

/** Ends a request whose song the listener has replaced by another one. */
internal fun selectionChanged() = CancellationException("Playback selection changed")
