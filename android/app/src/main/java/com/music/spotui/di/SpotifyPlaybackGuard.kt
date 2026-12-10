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

package com.music.spotui.di

import com.music.spotui.BuildConfig
import com.music.spotui.data.entity.SongsModel
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure decision rules for the embedded Spotify web player.
 *
 * Every function takes the observed state (playback flags, the Spotify item kind and id that is
 * playing, native-media metadata, timestamps and generations) and returns a verdict. The rules
 * decide when the app may trust a native or browser signal, when a route command is safe to
 * dispatch, when a completion may advance the queue, and how a failed tab unmute should be
 * handled. The object holds no state; callers supply all inputs.
 *
 * Spotify item kinds are `track` and `episode`. Spotify ids for tracks are 22 characters of base-62.
 */
object SpotifyPlaybackGuard {
    private val routeCommands = setOf("playTrack", "playTrackSilent", "playEpisode", "continueContext")
    private val playableKinds = setOf("track", "episode")
    private val spotifyTrackId = Regex("[A-Za-z0-9]{22}")
    private val adMetadata = Regex(
        "(?i)^(?:advertisement|advertising\\s+message|sponsored(?:\\s+(?:message|content))?|paid\\s+promotion)(?:\\s+(?:from|by)\\s+.+)?$",
    )
    private val artistSeparator = Regex("\\s+(?:and|feat|ft)\\s+|\\s*,\\s*")
    private val numericRun = Regex("\\d+")
    private val combiningMarks = Regex("[\\u0300-\\u036f]")
    private val nonAlphanumeric = Regex("[^a-z0-9]+")

    /** How a completed track hands off to the next queue entry. */
    enum class CompletionHandoff {
        /** Advance immediately. */
        ADVANCE,

        /** Pause the player, then advance. */
        PAUSE_THEN_ADVANCE,
    }

    /** Phases of the native output gate that keeps native audio silent until the browser is verified. */
    enum class NativeOutputGatePhase {
        IDLE,
        WAITING_FOR_FIRST_PLAY,
        WAITING_FOR_FIRST_TERMINAL,
        WAITING_FOR_REPLACEMENT_PLAY,
        OPEN,
    }

    /** What to do after a tab unmute attempt fails. */
    enum class TabUnmuteFailureAction {
        /** Keep the current state and do nothing. */
        HOLD,

        /** Try the unmute again. */
        RETRY,

        /** Give up on this unmute. */
        ABORT,
    }

    /** Whether the playing item matches the expected item, and whether it is audible. */
    data class PlaybackSignals(
        val audible: Boolean,
        val exactRequestedItemPlaying: Boolean,
    )

    /** The next gate phase, and whether native output should be released. */
    data class NativeOutputGateDecision(
        val phase: NativeOutputGatePhase,
        val releaseOutput: Boolean = false,
    )

    /** Starts the native output gate in [NativeOutputGatePhase.WAITING_FOR_FIRST_PLAY]. */
    fun armNativeOutputGate(): NativeOutputGatePhase = NativeOutputGatePhase.WAITING_FOR_FIRST_PLAY

    /** True while native output must stay muted: every phase except [NativeOutputGatePhase.IDLE] and [NativeOutputGatePhase.OPEN]. */
    fun shouldMuteNativeOutput(phase: NativeOutputGatePhase): Boolean =
        phase != NativeOutputGatePhase.IDLE && phase != NativeOutputGatePhase.OPEN

    /**
     * Applies a native play event that matches the expected item. The first play moves the gate to
     * waiting for its terminal event. A replacement play releases output. Other phases are unchanged.
     */
    fun onExactNativePlay(phase: NativeOutputGatePhase): NativeOutputGateDecision = when (phase) {
        NativeOutputGatePhase.WAITING_FOR_FIRST_PLAY ->
            NativeOutputGateDecision(NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL, releaseOutput = false)
        NativeOutputGatePhase.WAITING_FOR_REPLACEMENT_PLAY -> NativeOutputGateDecision(phase, releaseOutput = true)
        else -> NativeOutputGateDecision(phase, releaseOutput = false)
    }

    /**
     * Moves the gate to waiting for its first terminal event when a guarded bootstrap play arrives
     * while playback is requested, owned, not hidden behind the browser, and output is silenced.
     */
    fun onGuardedNativeBootstrapPlay(
        phase: NativeOutputGatePhase,
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        outputSilenced: Boolean,
    ): NativeOutputGatePhase =
        if (phase == NativeOutputGatePhase.WAITING_FOR_FIRST_PLAY &&
            playbackRequested && ownsPlayback && !browserVisible && outputSilenced
        ) {
            NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL
        } else {
            phase
        }

    /** A terminal native event moves the gate from waiting for its first terminal to waiting for a replacement play. */
    fun onNativeTerminal(phase: NativeOutputGatePhase): NativeOutputGatePhase =
        if (phase == NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL) {
            NativeOutputGatePhase.WAITING_FOR_REPLACEMENT_PLAY
        } else {
            phase
        }

    /**
     * True when the first decoder position has been reached, progress has been monotonic for at
     * least two samples, enough time has passed since the first play, and the position has moved
     * forward by at least [minimumProgressMs] (both minimums are clamped to zero or more).
     */
    fun hasStableFirstDecoderProgress(
        firstPositionMs: Long,
        previousPositionMs: Long,
        currentPositionMs: Long,
        monotonicSamples: Int,
        elapsedSinceFirstPlayMs: Long,
        minimumProgressMs: Long = 3_500L,
        minimumStableElapsedMs: Long = 2_500L,
    ): Boolean =
        firstPositionMs >= 0 &&
            previousPositionMs >= firstPositionMs &&
            currentPositionMs > previousPositionMs &&
            monotonicSamples >= 2 &&
            elapsedSinceFirstPlayMs >= minimumStableElapsedMs.coerceAtLeast(0L) &&
            currentPositionMs - firstPositionMs >= minimumProgressMs.coerceAtLeast(0L)

    /**
     * Reports whether a play signal matches the expected item. Both [PlaybackSignals] fields are set
     * to `rawPlaying` only when the item is the expected track or episode with a non-blank id and
     * the current item matches it.
     */
    fun playbackSignals(
        rawPlaying: Boolean,
        ownsPlayback: Boolean,
        playbackRequested: Boolean = true,
        expectedKind: String?,
        expectedId: String?,
        currentKind: String,
        currentId: String,
    ): PlaybackSignals {
        val matches = ownsPlayback && playbackRequested && isPlayableKind(expectedKind) &&
            !expectedId.isNullOrBlank() && currentKind == expectedKind && currentId == expectedId
        return PlaybackSignals(audible = rawPlaying && matches, exactRequestedItemPlaying = rawPlaying && matches)
    }

    /** True when the route the browser reports matches the expected item and playback has started. */
    fun hasStartedRequestedRoutePlayback(
        rawPlaying: Boolean,
        ownsPlayback: Boolean,
        playbackRequested: Boolean,
        expectedKind: String?,
        expectedId: String?,
        routeKind: String,
        routeId: String,
    ): Boolean =
        rawPlaying && ownsPlayback && playbackRequested && isPlayableKind(expectedKind) &&
            !expectedId.isNullOrBlank() && routeKind == expectedKind && routeId == expectedId

    /** Returns [CompletionHandoff.ADVANCE] when the handoff is guarded, and otherwise [CompletionHandoff.PAUSE_THEN_ADVANCE]. */
    fun completionHandoff(handoffGuarded: Boolean): CompletionHandoff =
        if (handoffGuarded) CompletionHandoff.ADVANCE else CompletionHandoff.PAUSE_THEN_ADVANCE

    /**
     * Reports whether a completed track may advance the queue. It may not when the ended item is the
     * silently prefetched one.
     */
    fun shouldAdvanceCompletion(endedId: String, silentPrefetchId: String?): Boolean =
        silentPrefetchId == null || silentPrefetchId.isBlank() || endedId != silentPrefetchId

    /**
     * Reports whether the browser must be sent the exact route. A route is needed unless the expected
     * item is already the playing current item.
     */
    fun needsExactRoute(
        expectedKind: String?,
        expectedId: String?,
        currentKind: String,
        currentId: String,
        playing: Boolean,
    ): Boolean {
        if (!isPlayableKind(expectedKind) || expectedId.isNullOrBlank()) return false
        return !(playing && currentKind == expectedKind && currentId == expectedId)
    }

    /** True when the current item is the expected track or episode. */
    fun isExactCurrentItem(
        expectedKind: String?,
        expectedId: String?,
        currentKind: String,
        currentId: String,
    ): Boolean =
        isPlayableKind(expectedKind) && !expectedId.isNullOrBlank() &&
            currentKind == expectedKind && currentId == expectedId

    /** Reports whether a route recovery nudge is useful: native metadata matches, or the current item is exact. */
    fun shouldNudgeNativeRouteRecovery(
        expectedKind: String?,
        expectedId: String?,
        currentKind: String,
        currentId: String,
        nativeMetadataMatchesExpected: Boolean,
    ): Boolean =
        nativeMetadataMatchesExpected || isExactCurrentItem(expectedKind, expectedId, currentKind, currentId)

    /** True for the command types that name a track, episode or context to play. */
    fun isRouteCommand(type: String): Boolean = type in routeCommands

    /** True for the silent track command. */
    fun isSilentRouteCommand(type: String): Boolean = type == "playTrackSilent"

    private fun numericParts(version: String): List<Int> =
        numericRun.findAll(version).mapNotNull { it.value.toIntOrNull() }.toList()

    /**
     * Compares dotted version strings part by part. Missing parts count as zero. Returns true only
     * when the bundled version is strictly newer than the installed one.
     */
    fun shouldUpgradeBundledExtension(installedVersion: String, bundledVersion: String): Boolean {
        val installed = numericParts(installedVersion)
        val bundled = numericParts(bundledVersion)
        if (installed.isEmpty() || bundled.isEmpty()) return false
        val length = max(installed.size, bundled.size)
        for (index in 0 until length) {
            val installedPart = installed.getOrElse(index) { 0 }
            val bundledPart = bundled.getOrElse(index) { 0 }
            if (bundledPart != installedPart) return bundledPart > installedPart
        }
        return false
    }

    /**
     * Reports whether a browser tab may be updated by the bridge. The tab must belong to the expected
     * extension and session, be muted-state aware, and carry no other tab properties.
     */
    fun shouldAllowBridgeTabUpdate(
        expectedExtensionId: String,
        actualExtensionId: String,
        sameSession: Boolean,
        muted: Boolean?,
        active: Boolean?,
        autoDiscardable: Boolean?,
        highlighted: Boolean?,
        pinned: Boolean?,
        url: String?,
    ): Boolean =
        actualExtensionId == expectedExtensionId && sameSession && muted != null &&
            active == null && autoDiscardable == null && highlighted == null && pinned == null && url == null

    /**
     * Decides what to do after a tab unmute fails. The result is [TabUnmuteFailureAction.HOLD]
     * unless every expected identity matches, the lifecycle generation is current, and the native
     * metadata matches. Then [TabUnmuteFailureAction.RETRY] is returned while [attempt] is below
     * [maxAttempts] (at least 1), and [TabUnmuteFailureAction.ABORT] otherwise.
     */
    fun tabUnmuteFailureAction(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        expectedKind: String?,
        expectedId: String?,
        transactionKind: String,
        transactionId: String,
        routeKind: String,
        routeId: String,
        currentKind: String,
        currentId: String,
        nativeMetadataMatchesExpected: Boolean,
        lifecycleGeneration: Long,
        currentGeneration: Long,
        attempt: Int,
        maxAttempts: Int,
    ): TabUnmuteFailureAction {
        val identityHolds = playbackRequested && ownsPlayback && !browserVisible &&
            isPlayableKind(expectedKind) && !expectedId.isNullOrBlank() &&
            transactionKind == expectedKind && transactionId == expectedId &&
            routeKind == expectedKind && routeId == expectedId &&
            currentKind == expectedKind && currentId == expectedId &&
            nativeMetadataMatchesExpected && lifecycleGeneration > 0 && lifecycleGeneration == currentGeneration
        if (!identityHolds) return TabUnmuteFailureAction.HOLD
        return if (attempt < maxAttempts.coerceAtLeast(1)) TabUnmuteFailureAction.RETRY else TabUnmuteFailureAction.ABORT
    }

    /** True when the verified output key equals `failureKind:failureId`. A blank key is never stale. */
    fun shouldIgnoreStaleTabUnmuteFailure(verifiedOutputKey: String, failureKind: String, failureId: String): Boolean {
        if (verifiedOutputKey.isBlank()) return false
        return verifiedOutputKey == "$failureKind:$failureId"
    }

    /**
     * Reports whether a tab acknowledgement proves that output is open: the unmute succeeded, the
     * tab reports unmuted, and every identity and generation matches the playing item.
     */
    fun shouldOpenTabOutputFromAck(
        ok: Boolean,
        requestedMuted: Boolean,
        actualMuted: Boolean?,
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        expectedKind: String?,
        expectedId: String?,
        ackKind: String,
        ackId: String,
        routeKind: String,
        routeId: String,
        currentKind: String,
        currentId: String,
        nativeMetadataMatchesExpected: Boolean,
        lifecycleGeneration: Long,
        currentGeneration: Long,
        ackGeneration: Long,
    ): Boolean =
        ok && !requestedMuted && actualMuted == false &&
            playbackRequested && ownsPlayback && !browserVisible &&
            isPlayableKind(expectedKind) && !expectedId.isNullOrBlank() &&
            ackKind == expectedKind && ackId == expectedId &&
            routeKind == expectedKind && routeId == expectedId &&
            currentKind == expectedKind && currentId == expectedId &&
            nativeMetadataMatchesExpected && lifecycleGeneration > 0 &&
            lifecycleGeneration == currentGeneration && ackGeneration == currentGeneration

    /**
     * Reports whether an unexpected stop should be recovered. Recovery happens when playback was
     * requested and owned, the browser is hidden, the item was audible, and the position is not
     * within the last five seconds (or the duration is unknown).
     */
    fun shouldRecoverUnexpectedStop(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        exactItemWasAudible: Boolean,
        positionMs: Long,
        durationMs: Long,
    ): Boolean {
        if (!(playbackRequested && ownsPlayback && !browserVisible && exactItemWasAudible)) return false
        return durationMs <= 0 || positionMs < (durationMs - 5_000L).coerceAtLeast(0L)
    }

    /** True when the title or artist, trimmed, reads as an advertisement or sponsored message. */
    fun isAdvertisementMetadata(title: String?, artist: String?): Boolean {
        val trimmedTitle = (title ?: "").trim()
        val trimmedArtist = (artist ?: "").trim()
        return trimmedTitle.matches(adMetadata) || trimmedArtist.matches(adMetadata)
    }

    /**
     * True while a seek is still expected to settle in the decoder: playback is requested and owned,
     * the browser is hidden, and the seek began at most [graceMs] ago.
     */
    fun isSeekDecoderTransitionGraceActive(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        seekRequestedAtMs: Long,
        nowMs: Long,
        graceMs: Long = 5_000L,
    ): Boolean =
        playbackRequested && ownsPlayback && !browserVisible &&
            seekRequestedAtMs > 0 && nowMs >= seekRequestedAtMs &&
            nowMs - seekRequestedAtMs <= graceMs.coerceAtLeast(0L)

    /**
     * True for a native terminal event that arrives shortly after the exact item started. The event
     * is ignored while [graceMs] has not elapsed since the start.
     */
    fun shouldIgnoreInitialNativeTerminalCallback(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        exactItemWasAudible: Boolean,
        exactPlaybackStartedAtMs: Long,
        nowMs: Long,
        graceMs: Long = 3_000L,
    ): Boolean {
        if (!playbackRequested || !ownsPlayback || browserVisible || !exactItemWasAudible || exactPlaybackStartedAtMs <= 0) {
            return false
        }
        val elapsed = nowMs - exactPlaybackStartedAtMs
        return elapsed >= 0 && elapsed < graceMs.coerceAtLeast(0L)
    }

    /** True when [durationMs] is known and [positionMs] is within [toleranceMs] of its end. */
    fun hasObservedEndpoint(positionMs: Long, durationMs: Long, toleranceMs: Long = 150L): Boolean =
        durationMs > 0 && positionMs >= (durationMs - toleranceMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    /**
     * True when the observed duration is plausible for completion. With no expected duration, at
     * least 30 seconds is required. Otherwise the observed value must be within the larger of five
     * seconds and a quarter of the expected duration.
     */
    fun isPlausibleCompletionDuration(observedDurationMs: Long, expectedDurationMs: Long): Boolean {
        if (observedDurationMs <= 0) return false
        if (expectedDurationMs <= 0) return observedDurationMs >= 30_000L
        return abs(observedDurationMs - expectedDurationMs) <= max(5_000L, expectedDurationMs / 4)
    }

    /**
     * Reports whether a DOM output acknowledgement proves that output is open. The detail must be
     * `dom-output-unmuted` or `stable-dom-output-unmuted`, and all identities and generations must match.
     */
    fun shouldOpenDomOutputFromAck(
        ok: Boolean,
        detail: String,
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        expectedKind: String?,
        expectedId: String?,
        ackId: String,
        routeKind: String,
        routeId: String,
        currentKind: String,
        currentId: String,
        nativeMetadataMatchesExpected: Boolean,
        lifecycleGeneration: Long,
        currentGeneration: Long,
        ackGeneration: Long,
    ): Boolean =
        ok && detail in DOM_OUTPUT_DETAILS &&
            playbackRequested && ownsPlayback && !browserVisible &&
            isPlayableKind(expectedKind) && !expectedId.isNullOrBlank() &&
            ackId == expectedId &&
            routeKind == expectedKind && routeId == expectedId &&
            currentKind == expectedKind && currentId == expectedId &&
            nativeMetadataMatchesExpected && lifecycleGeneration > 0 &&
            lifecycleGeneration == currentGeneration && ackGeneration == currentGeneration

    /**
     * Reports whether the native player may complete the track before autoplay continues. The
     * native metadata must differ from the expected item, the duration must be plausible, and the
     * position must be at the end (within 150 ms).
     */
    fun shouldCompleteVerifiedEndpointBeforeAutoplay(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        startupUnmuteAuthorized: Boolean,
        exactPlaybackEverConfirmed: Boolean,
        nativeMetadataPresent: Boolean,
        nativeMetadataMatchesExpected: Boolean,
        nativePositionMs: Long,
        nativeDurationMs: Long,
        expectedDurationMs: Long = 0L,
    ): Boolean =
        playbackRequested && ownsPlayback && !browserVisible &&
            startupUnmuteAuthorized && exactPlaybackEverConfirmed &&
            nativeMetadataPresent && !nativeMetadataMatchesExpected &&
            isPlausibleCompletionDuration(nativeDurationMs, expectedDurationMs) &&
            hasObservedEndpoint(nativePositionMs, nativeDurationMs)

    /**
     * Reports whether the native player may complete a track whose native metadata matches the
     * expected item. The duration must be plausible and the position must be at the end (within 150 ms).
     */
    fun shouldCompleteVerifiedNativeEndpoint(
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        startupUnmuteAuthorized: Boolean,
        exactPlaybackEverConfirmed: Boolean,
        nativeMetadataMatchesExpected: Boolean,
        nativePositionMs: Long,
        nativeDurationMs: Long,
        expectedDurationMs: Long = 0L,
    ): Boolean =
        playbackRequested && ownsPlayback && !browserVisible &&
            startupUnmuteAuthorized && exactPlaybackEverConfirmed &&
            nativeMetadataMatchesExpected &&
            isPlausibleCompletionDuration(nativeDurationMs, expectedDurationMs) &&
            hasObservedEndpoint(nativePositionMs, nativeDurationMs)

    /**
     * Compares expected and actual title and artist after normalisation. Accents are removed and
     * punctuation is collapsed. Spotify's `<title> song and lyrics by <artist>` page title is also
     * accepted. A blank expected title never matches.
     */
    fun metadataMatchesExpected(
        expectedTitle: String?,
        expectedArtist: String?,
        actualTitle: String?,
        actualArtist: String?,
    ): Boolean {
        val titleKey = metadataKey(expectedTitle)
        val actualTitleKey = metadataKey(actualTitle)
        if (titleKey.isBlank()) return false
        val artistKey = metadataKey(expectedArtist)
        val actualArtistKey = metadataKey(actualArtist)
        if (actualTitleKey == titleKey) {
            if (artistKey.isBlank()) return true
            return artistMetadataMatches(artistKey, actualArtistKey)
        }
        if (artistKey.isBlank() || actualArtistKey.isNotBlank()) return false
        val prefix = "$titleKey song and lyrics by "
        if (!actualTitleKey.startsWith(prefix)) return false
        val artistFromTitle = actualTitleKey.removePrefix(prefix).removeSuffix(" spotify").trim()
        return artistMetadataMatches(artistKey, artistFromTitle)
    }

    private fun artistMetadataMatches(expectedArtistKey: String, actualArtistKey: String): Boolean {
        if (actualArtistKey.isBlank()) return false
        val primaryArtist = artistSeparator.split(expectedArtistKey, 0).firstOrNull() ?: ""
        if (actualArtistKey == expectedArtistKey ||
            actualArtistKey.contains(expectedArtistKey) ||
            expectedArtistKey.contains(actualArtistKey)
        ) {
            return true
        }
        return primaryArtist.length >= 3 && actualArtistKey.contains(primaryArtist)
    }

    private fun metadataKey(value: String?): String {
        val decomposed = Normalizer.normalize(value ?: "", Normalizer.Form.NFKD)
        val lowerCase = combiningMarks.replace(decomposed, "").lowercase(Locale.ROOT)
        return nonAlphanumeric.replace(lowerCase, " ").trim()
    }

    /** True for the `release` build type and the `mute` command type, which need no playback controls. */
    fun canDispatchWithoutControls(type: String): Boolean =
        type == BuildConfig.BUILD_TYPE || type == "mute"

    /**
     * Reports whether a restored browser page that shows `about:blank` should be corrected to the
     * expected URI. The browser must not be parked, the expected URI must be set, and the deadline
     * must not have passed.
     */
    fun shouldCorrectRestoredBlankDocument(
        browserParked: Boolean,
        expectedUri: String?,
        observedUri: String,
        nowMs: Long,
        correctionDeadlineMs: Long,
    ): Boolean {
        if (browserParked || expectedUri.isNullOrBlank() || observedUri != "about:blank" || nowMs > correctionDeadlineMs) {
            return false
        }
        return true
    }

    /** True when the page load succeeded, the browser is not parked, and the URI is on `open.spotify.com`. */
    fun isSpotifyPageReady(loadSucceeded: Boolean, browserParked: Boolean, observedUri: String): Boolean =
        loadSucceeded && !browserParked && observedUri.startsWith("https://open.spotify.com/")

    /**
     * Reports whether a route command may be dispatched. The command must be a route command and the
     * controls must be available. `continueContext` needs a valid playlist id. The other commands
     * need the route kind (`episode` for playEpisode, otherwise `track`) and id to match the command id.
     */
    fun canDispatchRouteCommand(
        type: String,
        commandId: String,
        routeKind: String,
        routeId: String,
        controlsAvailable: Boolean,
    ): Boolean {
        if (!isRouteCommand(type) || !controlsAvailable) return false
        if (type == "continueContext") return spotifyTrackId.matches(commandId)
        val expectedKind = if (type == "playEpisode") "episode" else "track"
        return routeKind == expectedKind && routeId == commandId
    }

    /** Returns the first song in [queue] whose Spotify track id is [spotifyId], or null when the id is blank or absent. */
    fun completedTrack(queue: List<SongsModel>, spotifyId: String): SongsModel? {
        if (spotifyId.isBlank()) return null
        return queue.firstOrNull { it.spotifyTrackId == spotifyId }
    }

    /**
     * Reports whether playback is a mismatched route that should be corrected automatically. It must
     * be mismatched, with the browser hidden and no ad interruption.
     */
    fun shouldAutomateMismatchedPlayback(
        mismatchedPlayback: Boolean,
        browserVisible: Boolean,
        adInterruption: Boolean,
    ): Boolean = mismatchedPlayback && !browserVisible && !adInterruption

    /** True while an advertisement is shown over playback that the app owns and has requested. */
    fun shouldHoldAdInterruption(
        adInterruptionVisible: Boolean,
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
    ): Boolean = adInterruptionVisible && playbackRequested && ownsPlayback && !browserVisible

    /** Arms the ad output gate once for an actual held advertisement on this request. */
    fun shouldArmAdInterruptionGate(
        holdingAdvertisement: Boolean,
        currentAdRequest: String,
        requestKey: String,
    ): Boolean = holdingAdvertisement && currentAdRequest != requestKey

    /**
     * Reports whether native media that reports a different item should be suppressed. This applies
     * while the app owns a playing, hidden browser and the native metadata does not match.
     */
    fun shouldSuppressMismatchedNativeMedia(
        rawPlaying: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        nativeMetadataPresent: Boolean,
        nativeMetadataMatchesExpected: Boolean,
        exactBridgePlayback: Boolean,
        bridgeReportedDifferentItem: Boolean,
    ): Boolean =
        rawPlaying && ownsPlayback && !browserVisible && nativeMetadataPresent &&
            !nativeMetadataMatchesExpected && !exactBridgePlayback && bridgeReportedDifferentItem

    /** True when native media is playing without the app owning playback and the browser is hidden. */
    fun shouldSuppressUnownedNativeMedia(rawPlaying: Boolean, ownsPlayback: Boolean, browserVisible: Boolean): Boolean =
        rawPlaying && !ownsPlayback && !browserVisible

    /**
     * Reports whether a verified route replacement should be suppressed as native playback starts.
     * It is suppressed while the startup unmute is authorized, exact playback was confirmed, and the
     * native metadata is present but does not match.
     */
    fun shouldSuppressVerifiedRouteReplacementAtNativeStart(
        rawPlaying: Boolean,
        playbackRequested: Boolean,
        ownsPlayback: Boolean,
        browserVisible: Boolean,
        startupUnmuteAuthorized: Boolean,
        exactPlaybackEverConfirmed: Boolean,
        nativeMetadataPresent: Boolean,
        nativeMetadataMatchesExpected: Boolean,
    ): Boolean =
        rawPlaying && playbackRequested && ownsPlayback && !browserVisible &&
            startupUnmuteAuthorized && exactPlaybackEverConfirmed &&
            nativeMetadataPresent && !nativeMetadataMatchesExpected

    /**
     * Reports whether a blank browser document should be watched. A blank Spotify document is
     * watched when the browser is visible, or when playback is requested and owned and nothing is audible.
     */
    fun shouldWatchBlankDocument(
        documentBlank: Boolean,
        spotifyDocument: Boolean,
        browserParked: Boolean,
        browserVisible: Boolean,
        ownsPlayback: Boolean,
        playbackRequested: Boolean,
        audible: Boolean,
    ): Boolean {
        if (!documentBlank || !spotifyDocument || browserParked) return false
        if (browserVisible) return true
        return ownsPlayback && playbackRequested && !audible
    }

    private fun isPlayableKind(kind: String?): Boolean = kind != null && kind in playableKinds

    private val DOM_OUTPUT_DETAILS = setOf("dom-output-unmuted", "stable-dom-output-unmuted")
}
