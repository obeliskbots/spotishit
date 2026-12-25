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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * The lookups of one [PlaybackPass]: each asks one source for the song, again where its answer
 * allows that on a tap, and records how long the source took. Lookups of a pass may run at the
 * same time.
 */
internal class PassLookups(
    private val search: PlaybackSearch,
    private val request: PlaybackRequest,
    private val asked: AskedSources,
    /** The song at the quality of this pass. */
    private val track: TrackDescriptor,
    private val tier: String,
) {
    private val isLossless = ProviderDefaults.isLosslessTier(tier)

    /** Set once the song has its source; a stream that another one returns later is not used. */
    @Volatile
    var answered = false

    /**
     * Asks [target], and again after a dead process, a busy answer to a pin or a refused account.
     * [onSlowRefusal] is called before another account is asked when the refusal took long, so that
     * the next source need not wait for that account as well. A source that refused again after an
     * earlier wait, and so rests for longer than the first wait, is asked once for each tap.
     */
    suspend fun resolve(target: ProviderCandidate, onSlowRefusal: () -> Unit = {}): PluginHostResult<ResolvedPlayback> {
        val startedMs = monotonicMs()
        val keepsRefusing = search.registry.rateLimitRemainingMs(target.id) > ProviderRegistry.DEFAULT_RATE_LIMIT_COOLDOWN_MS
        var result = resolveOnce(target)
        if (target is ProviderCandidate.External &&
            (result as? PluginHostResult.Failure)?.error is PluginHostError.RemoteDead && request.isCurrent()
        ) {
            result = resolveOnce(target)
        }
        if (request.isPinned && request.interactiveTap && request.waitsForPin && !keepsRefusing) {
            result = retryWhileBusy(target, result)
        }
        if (target !is ProviderCandidate.External || !request.interactiveTap) return result
        return retryOnOtherAccounts(target, result, startedMs, onSlowRefusal)
    }

    private suspend fun resolveOnce(target: ProviderCandidate): PluginHostResult<ResolvedPlayback> {
        var cacheHit = false
        var lookedUp = false
        val startedNs = System.nanoTime()
        if (request.interactiveTap) search.noteAsked(request, target.id)
        val result = try {
            oncePerSong(target) {
                lookedUp = true
                search.lookup.resolve(
                    candidate = target,
                    track = track,
                    matchTimeoutMs = request.matchTimeoutMs,
                    allowQualityDowngradeRetry = tier == request.track.preferredQuality,
                    attempted = if (tier in PlaybackPass.STANDARD_TIERS) null else asked.attempted,
                    isCurrent = request.isCurrent,
                    cachedStream = { id, wanted -> request.cachedStream(id, wanted)?.also { cacheHit = true } },
                    claimBuiltIn = request.claimBuiltIn,
                    foreground = request.interactiveTap,
                )
            }
        } catch (cancelled: CancellationException) {
            // A lookup stopped because another source answered first still shows how long
            // this one had taken; one stopped because the listener chose another song does not.
            if (request.isCurrent()) noteTiming(target, SourceTimings.Outcome.OVERTAKEN, startedNs)
            throw cancelled
        }
        when (result) {
            is PluginHostResult.Success -> {
                val value = result.value
                if (target is ProviderCandidate.External &&
                    value.streamResult?.transportType == PluginContract.TransportType.SEEKABLE_FD
                ) {
                    search.preparations.gaveFile(target.id)
                }
                if (!cacheHit && !value.claimed && !value.fromPlaybackCache) {
                    noteTiming(target, if (answered) SourceTimings.Outcome.UNUSED else SourceTimings.Outcome.SERVED, startedNs)
                }
            }
            is PluginHostResult.Failure -> {
                if (request.interactiveTap) search.noteFailed(request, target.id)
                val reported = result.error as? PluginHostError.PluginReported
                // A server that failed says nothing about the songs its source has.
                val missing = reported?.pluginError?.code == PluginContract.ErrorCode.ERROR_NOT_FOUND &&
                    !SourceFailures.isNetworkFailure(reported)
                val outcome = if (missing) SourceTimings.Outcome.MISSING else SourceTimings.Outcome.FAILED
                if (lookedUp) noteTiming(target, outcome, startedNs)
            }
        }
        return result
    }

    /** Runs [lookup] so that an extension does not prepare one song twice at once (see [SongPreparations]). */
    private suspend fun oncePerSong(
        target: ProviderCandidate, lookup: suspend () -> PluginHostResult<ResolvedPlayback>,
    ): PluginHostResult<ResolvedPlayback> =
        if (target is ProviderCandidate.External) {
            if (!request.openingOnly) search.openings.whole(target.id, track.spotifyTrackId)
            search.preparations.request(
                song = search.memory.songKey(target.id, track),
                patient = !request.interactiveTap,
                quality = track.preferredQuality,
                joins = { search.preparations.givesFiles(target.id) && request.cachedStream(target.id, track) == null },
                settles = ::refusalOf,
                request = lookup,
            )
        } else {
            lookup()
        }

    /**
     * The [answer] of another lookup of the song when the source refused the song in it, or null. A
     * tap that is not pinned skips a source after such a refusal in any case ([PlaybackPass]).
     */
    private fun refusalOf(answer: Any): PluginHostResult<ResolvedPlayback>? =
        (answer as? PluginHostResult.Failure)?.takeIf { failure ->
            !request.isPinned &&
                (failure.error as? PluginHostError.PluginReported)?.let(SourceFailures::isTrackRefusal) == true
        }

    private fun noteTiming(target: ProviderCandidate, outcome: SourceTimings.Outcome, startedNs: Long) {
        val timings = search.timings ?: return
        val ms = (System.nanoTime() - startedNs) / 1_000_000L
        runCatching { timings.record(target.id, isLossless, outcome, ms) }
    }

    /**
     * A provider that works through one of several accounts can be refused for one account and
     * served for another. On a tap, the application may move it to an account that has not been
     * asked for this song yet, and the song is asked again there. A refusal on every account is
     * remembered ([SourceMemory.noteSignInRefused]).
     */
    private suspend fun retryOnOtherAccounts(
        target: ProviderCandidate.External,
        first: PluginHostResult<ResolvedPlayback>,
        firstAskedMs: Long,
        onSlowRefusal: () -> Unit,
    ): PluginHostResult<ResolvedPlayback> {
        var result = first
        var askedMs = firstAskedMs
        val tried = HashSet<String>()
        var retries = 0
        while (refusesSignIn(result)) {
            val tookMs = monotonicMs() - askedMs
            val moved = retries++ < MAX_ACCOUNT_RETRIES &&
                runCatching { search.accountRefusalRedirect?.invoke(target.id, tried) }.getOrNull() == true
            if (!moved) {
                search.memory.noteSignInRefused(target.id, tookMs)
                return result
            }
            // The listener chose another song meanwhile, which is asked for on the other account.
            if (!request.isCurrent()) return result
            logSources { "${target.id} was refused on one account; asking another account" }
            if (tookMs >= search.timeoutConfig.slowRefusalMs) onSlowRefusal()
            askedMs = monotonicMs()
            result = resolveOnce(target)
        }
        return result
    }

    private fun refusesSignIn(result: PluginHostResult<ResolvedPlayback>): Boolean =
        ((result as? PluginHostResult.Failure)?.error as? PluginHostError.PluginReported)
            ?.pluginError?.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED

    /**
     * On a tap of a song pinned to [target], waits and asks again while the source answers
     * that it receives too many requests, for up to [PINNED_BUSY_WAIT_MS] in all. The listener
     * chose this source for the song, so a short wait that ends in playback serves them better
     * than a failure. The source's own wait is used when it names one that fits in the time
     * left; otherwise the waits of [PINNED_BUSY_STEPS_MS] are used in turn.
     */
    private suspend fun retryWhileBusy(
        target: ProviderCandidate,
        first: PluginHostResult<ResolvedPlayback>,
    ): PluginHostResult<ResolvedPlayback> {
        var result = first
        val startedMs = monotonicMs()
        var attempt = 0
        while (true) {
            val reported = ((result as? PluginHostResult.Failure)?.error as? PluginHostError.PluginReported)
                ?.pluginError ?: return result
            if (reported.code != PluginContract.ErrorCode.ERROR_RATE_LIMITED || !request.isCurrent()) return result
            val leftMs = PINNED_BUSY_WAIT_MS - (monotonicMs() - startedMs)
            val waitMs = reported.retryAfterMs.takeIf { it > 0L }
                ?: PINNED_BUSY_STEPS_MS[attempt.coerceAtMost(PINNED_BUSY_STEPS_MS.size - 1)]
            if (waitMs > leftMs) return result
            logSources { "${target.id} is receiving too many requests; asking again in ${waitMs}ms" }
            delay(waitMs)
            if (!request.isCurrent()) return result
            attempt++
            result = resolveOnce(target)
        }
    }

    private companion object {
        /** Other accounts a tap may ask after a provider is refused on one account. */
        private const val MAX_ACCOUNT_RETRIES = 3

        /** Longest time a tap of a pinned song waits for a source that receives too many requests. */
        private const val PINNED_BUSY_WAIT_MS = 12_000L

        /** Waits between the attempts of [PINNED_BUSY_WAIT_MS] when the source names none. */
        private val PINNED_BUSY_STEPS_MS = longArrayOf(1_500L, 2_500L, 4_000L)
    }
}
