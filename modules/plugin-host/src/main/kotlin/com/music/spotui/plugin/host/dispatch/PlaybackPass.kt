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
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.binding.closeDescriptors
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** What [PlaybackPass.consider] decided for one candidate. */
internal sealed interface PassStep {
    /** Move on to the next candidate in the configured order. */
    object Next : PassStep

    /** Stop and return [result] from [PlaybackSearch.resolve]. */
    class Done(val result: PluginHostResult<ResolvedPlayback>) : PassStep
}

/**
 * One quality-tier pass of a [PlaybackSearch] over the ordered [candidates].
 *
 * The pass is split into several methods so that each stays small enough for the Android
 * runtime to compile; a single method of the previous size was always interpreted, on every
 * tap. What [asked] holds is shared between the passes of a request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlaybackPass(
    private val search: PlaybackSearch,
    private val request: PlaybackRequest,
    private val asked: AskedSources,
    private val tier: String,
    private val candidates: List<ProviderCandidate>,
    /** True when no other source can be asked for the song. */
    private val isOnlySource: Boolean = false,
) {
    private val registry = search.registry
    private val memory = search.memory
    private val timeouts = search.timeoutConfig
    private val track = if (tier == request.track.preferredQuality) request.track else request.track.copy(preferredQuality = tier)
    private val lookups = PassLookups(search, request, asked, track, tier)

    /** When the extensions ahead of a built-in source started to use their shared budget, or -1. */
    private var sharedExtensionBudgetStartMs = -1L

    /** An unpinned tap may ask sources at the same time; everything else asks one after another. */
    private val freeTap = request.interactiveTap && !request.isPinned

    /** True when this tap follows the order exactly (see [PlaybackSearch.strictOrder]). */
    private val strict = request.interactiveTap && runCatching { search.strictOrder() }.getOrDefault(false)
    private val budgetMs = if (strict) 0L else timeouts.extensionLookupBudgetMs
    private val hedgeMs = if (strict) {
        0L
    } else {
        runCatching { search.hedgeDelayOverride?.invoke() }.getOrNull() ?: timeouts.extensionHedgeDelayMs
    }

    /**
     * True when this tap asks the lossless sources of a lossless tier together ([losslessRun]):
     * an unpinned tap that does not follow the order exactly, on a connection that allows
     * parallel requests ([hedgeMs] above zero).
     */
    private val spreadsLossless = freeTap && !strict && hedgeMs > 0L && ProviderDefaults.isLosslessTier(tier)

    /** Asks the candidate at [index], alone or together with later ones, unless it is left out. */
    suspend fun consider(index: Int): PassStep {
        val candidate = candidates[index]
        if (candidate is ProviderCandidate.BuiltIn && candidate.id in asked.failedBuiltIns) return PassStep.Next
        if (candidate.id to tier in asked.attempted) return PassStep.Next
        skipBeforeLookup(candidate)?.let { return it }
        val isExtension = isExtensionCandidate(candidate)
        // Background requests to one extension are spaced out (see [BackgroundTurns]); a
        // tap, or the song that plays next, is asked at once and moves the next background
        // request back. A refusal reported while a background request waited applies to it.
        if (isExtension && request.cachedStream(candidate.id, track) == null) {
            if (request.interactiveTap || request.upNext) {
                search.turns.noteForegroundRequest(candidate.id)
            } else {
                heldBack(candidate)?.let { return it }
                search.turns.awaitTurn(candidate.id, playsNext = request.nextCopy)
                // A hold or rate limit may have started while this request waited its turn.
                heldBack(candidate)?.let { return it }
                skipBeforeLookup(candidate)?.let { return it }
            }
        }
        val hasInstantCache = isExtension && holdsStream(candidate)
        val waitingBuiltIns = if (isExtension && !hasInstantCache && freeTap && tier in STANDARD_TIERS && budgetMs > 0L) {
            candidates.drop(index + 1).filterIsInstance<ProviderCandidate.BuiltIn>().filter {
                !isExtensionCandidate(it) && it.id !in asked.failedBuiltIns && (it.id to tier) !in asked.attempted
            }
        } else {
            emptyList()
        }
        if (candidate is ProviderCandidate.BuiltIn && isExtension && !hasInstantCache && waitingBuiltIns.isNotEmpty()) {
            return leaveToPrefetch(candidate)
        }
        if (spreadsLossless && isExtension && registry.returnsLossless(candidate)) {
            val run = losslessRun(index)
            if (run.size >= 2 && run.first().id == candidate.id) {
                // A longer delay than usual asks for one source at a time while the first one is quick.
                val staggerMs = if (hedgeMs > timeouts.extensionHedgeDelayMs) hedgeMs else minOf(hedgeMs, LOSSLESS_STAGGER_MS)
                return hedgedRun(run, builtInsAfter(index, run), staggerMs)
            }
        }
        if (freeTap && !strict && isExtension && !hasInstantCache) {
            instantStart(index, candidate)?.let { return it }
        }
        if (candidate is ProviderCandidate.External && freeTap && hedgeMs > 0L) {
            val run = externalRun(index)
            val builtIns = waitingBuiltIns.ifEmpty { builtInsAfter(index, run) }
            if (run.size >= 2 || (run.singleOrNull() === candidate && waitingBuiltIns.isEmpty() && builtIns.isNotEmpty())) {
                return hedgedRun(run, builtIns)
            }
        }
        return resolveInOrder(candidate, waitingBuiltIns)
    }

    // Which sources are left out, and which may be asked together.

    /** True when a stream of [candidate] is ready: the host holds one, or the built-in source does. */
    private fun holdsStream(candidate: ProviderCandidate): Boolean =
        request.cachedStream(candidate.id, track) != null ||
            (candidate is ProviderCandidate.BuiltIn && candidate.provider.hasCachedStream(track))

    /** Passes [candidate] over for this tier because of [error]. */
    private fun leaveOut(candidate: ProviderCandidate, error: PluginHostError): PassStep {
        asked.attempted.add(candidate.id to tier)
        asked.attempts += ProviderAttemptError(candidate.id, error)
        return PassStep.Next
    }

    /**
     * On standard quality (Data Saver / High), an uncached built-in extension (such as
     * an Orpheon provider that reports hasCachedStream == false) never stalls an
     * interactive tap ahead of Direct: it starts urgent background prefetch to cache
     * the track for subsequent plays and yields immediately in 0 ms. Cached streams
     * still win in strict order, and Lossless/Hi-Res/Atmos or pinned tracks always wait.
     */
    private fun leaveToPrefetch(candidate: ProviderCandidate.BuiltIn): PassStep {
        CoroutineScope(search.ioDispatcher + SupervisorJob()).launch {
            runCatching { candidate.provider.prefetchHints(listOf(track), urgent = true) }
        }
        return leaveOut(
            candidate,
            reported(
                candidate.id,
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "Deferred uncached ${candidate.displayName} lookup to background prefetch",
            ),
        )
    }

    /**
     * Ends the background request for [candidate] while its server is held back after
     * repeated failures ([SourceMemory.backgroundHoldRemainingMs]) or has served nothing for a
     * long time ([SourceMemory.servesNothing]), or returns null when it may be asked.
     */
    private fun heldBack(candidate: ProviderCandidate): PassStep? {
        val heldMs = memory.backgroundHoldRemainingMs(candidate.id)
        val message = when {
            heldMs > 0L -> "${candidate.displayName} failed several requests in a row; " +
                "background requests wait ${(heldMs + 999L) / 1000L} s"
            memory.servesNothing(candidate.id, tier) -> "${candidate.displayName} had none of the last songs; " +
                "background requests leave it out until it plays one"
            else -> return null
        }
        return leaveOut(
            candidate,
            PluginHostError.PluginReported(
                candidate.id,
                PluginError(code = PluginContract.ErrorCode.ERROR_NETWORK, message = message, retryable = true),
            ),
        )
    }

    /** Skips that apply before any lookup starts, or null when [candidate] is asked. */
    private fun skipBeforeLookup(candidate: ProviderCandidate): PassStep? {
        val isCached = isExtensionCandidate(candidate) && request.cachedStream(candidate.id, track) != null
        // A provider that reported a rate limit is not asked by background work (prefetch,
        // standby, cache warming) until the wait it asked for has passed, also when the
        // request names it as the pinned source. Interactive requests for a pinned track
        // still reach it, so the provider itself can answer with its remaining wait.
        if (!isCached && !request.interactiveTap && isExtensionCandidate(candidate)) {
            val waitMs = registry.rateLimitRemainingMs(candidate.id)
            if (waitMs > 0L) return leaveOut(candidate, rateLimited(candidate, waitMs))
        }
        if (candidate !is ProviderCandidate.External || request.isPinned) return null
        if (!isCached && request.interactiveTap && memory.deathCooldownRemainingMs(candidate.id) > 0L) {
            // The extension's process ended during a recent request. Interactive playback
            // goes to the next provider instead of waiting for another bind and failure.
            return leaveOut(
                candidate,
                PluginHostError.BindingFailed(
                    candidate.id,
                    "Skipped ${candidate.id}: its process ended during a recent request",
                ),
            )
        }
        // Providers are asked in the order the user configured. A provider that recently
        // confirmed it cannot play this exact track (not a network, timeout or rate-limit
        // failure) is skipped on unpinned interactive requests until the record expires,
        // unless the host already holds a cached copy. A wrong-recording verdict also
        // invalidates cached audio for the unpinned track.
        // The same applies for [SourceFailures.TRACK_MISS_COOLDOWN_MS] after any recent failure of
        // this provider for this track, including failures seen by background cache work,
        // so a tap does not wait for an answer that was just given.
        // The only source is asked again after it refused the sign-in, which can work by now.
        val couldNotPlay = request.interactiveTap && !isCached &&
            !(isOnlySource && memory.refusedSignIn(candidate.id)) &&
            (memory.unavailableRemainingMs(candidate.id, track, tier) > 0L ||
                memory.trackMissCooldownRemainingMs(candidate.id, track, tier) > 0L)
        if (!memory.isWrongTrack(candidate.id, track) && !couldNotPlay) return null
        return leaveOut(
            candidate,
            reported(
                candidate.id,
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "Skipped ${candidate.displayName}: it recently could not play this track",
            ),
        )
    }

    private fun rateLimited(candidate: ProviderCandidate, waitMs: Long) = PluginHostError.PluginReported(
        candidate.id,
        PluginError(
            code = PluginContract.ErrorCode.ERROR_RATE_LIMITED,
            message = "Skipped ${candidate.displayName}: rate limited for another ${(waitMs + 999L) / 1000L} s",
            retryAfterMs = waitMs,
        ),
    )

    /** False while [external] is left out after its process ended, or because it cannot play this song. */
    private fun mayPlay(external: ProviderCandidate.External): Boolean =
        memory.deathCooldownRemainingMs(external.id) <= 0L &&
            memory.unavailableRemainingMs(external.id, track, tier) <= 0L

    /** True when [external] failed for this song a short time ago and the host holds no stream of it. */
    private fun failedLately(external: ProviderCandidate.External): Boolean =
        memory.trackMissCooldownRemainingMs(external.id, track, tier) > 0L &&
            request.cachedStream(external.id, track) == null

    /** The external extensions that follow each other in the order from [index] on and may be asked now. */
    private fun externalRun(index: Int): List<ProviderCandidate> =
        candidates.drop(index)
            .takeWhile { it is ProviderCandidate.External }
            .filterIsInstance<ProviderCandidate.External>()
            .filter { (it.id to tier) !in asked.attempted && mayPlay(it) && !failedLately(it) }

    /**
     * The sources a tap at a lossless tier asks together, starting at [index]: every extension
     * in the order that returns lossless audio and may be asked for this song now, whether it
     * runs as a separate process or inside the app. [hedgedRun] starts them one after another
     * a short time apart, at once when one fails, and plays the first answer.
     */
    private fun losslessRun(index: Int): List<ProviderCandidate> =
        candidates.drop(index).filter {
            isExtensionCandidate(it) && registry.returnsLossless(it) &&
                (it.id to tier) !in asked.attempted && it.id !in asked.failedBuiltIns &&
                (it !is ProviderCandidate.External || (mayPlay(it) && !failedLately(it)))
        }

    /**
     * The built-in sources that play a song themselves and directly follow the sources of [run],
     * which begins at [index]. One may play while the last source of the run is only asked on
     * another account ([HedgedRun]).
     */
    private fun builtInsAfter(index: Int, run: List<ProviderCandidate>): List<ProviderCandidate.BuiltIn> =
        candidates.drop(index).dropWhile { it in run }
            .takeWhile { !isExtensionCandidate(it) }
            .filterIsInstance<ProviderCandidate.BuiltIn>()
            .filter { it.id !in asked.failedBuiltIns && (it.id to tier) !in asked.attempted }

    // Asking.

    private fun done(value: ResolvedPlayback): PassStep {
        lookups.answered = true
        return PassStep.Done(PluginHostResult.Success(value.copy(attempts = asked.attempts.toList())))
    }

    /** Records what [candidate] answered; a failure also has its effects on the source. */
    private suspend fun noteAnswer(candidate: ProviderCandidate, answer: PluginHostResult<ResolvedPlayback>) {
        asked.attempted.add(candidate.id to tier)
        if (candidate is ProviderCandidate.External) {
            memory.noteExtensionOutcome(candidate.id, track, tier, answer, request.interactiveTap)
        }
        if (answer is PluginHostResult.Failure) {
            if (candidate is ProviderCandidate.BuiltIn) asked.failedBuiltIns += candidate.id
            asked.attempts += ProviderAttemptError(candidate.id, answer.error)
            search.effects.handle(candidate, answer.error, track.spotishitTrackId)
        }
    }

    /** A scope for lookups that may finish after this request has its song. */
    private suspend fun detachedScope(): CoroutineScope =
        CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())

    /**
     * Closes the descriptors of a playback result that arrives after another provider already
     * served the request, so a late extension stream does not hold its pipe or file open.
     * Also records or clears the per-track miss cooldown once the late external lookup finishes.
     */
    private fun discardWhenDone(candidate: ProviderCandidate, pending: Deferred<PluginHostResult<ResolvedPlayback>>) {
        pending.invokeOnCompletion { error ->
            if (error != null) return@invokeOnCompletion
            val completed = runCatching { pending.getCompleted() }.getOrNull() ?: return@invokeOnCompletion
            if (candidate is ProviderCandidate.External) {
                memory.noteExtensionOutcome(candidate.id, track, tier, completed, request.interactiveTap)
            }
            (completed as? PluginHostResult.Success)?.value?.streamResult?.closeDescriptors()
        }
    }

    /**
     * Instant start for unpinned taps. When this extension has nothing cached for the song, a
     * later extension that already holds the opening of the song plays it once a short grace
     * period passes. For a song no extension has cached yet, the next external extension is
     * asked in parallel after the cold hedge delay. The first playable answer is used either
     * way, and the earlier lookup keeps running in the background so that provider can serve
     * the song from its own cache next time. Returns null when no alternate applies.
     */
    private suspend fun instantStart(index: Int, candidate: ProviderCandidate): PassStep? {
        val graceMs = timeouts.instantFallbackGraceMs
        val coldMs = timeouts.coldHedgeDelayMs
        val laterExtensions = candidates.drop(index + 1)
            .takeWhile { isExtensionCandidate(it) }
            .filter {
                (it.id to tier) !in asked.attempted && it.id !in asked.failedBuiltIns &&
                    (it !is ProviderCandidate.External || mayPlay(it))
            }
        val cachedAlternate = if (graceMs >= 0L) laterExtensions.firstOrNull { holdsStream(it) } else null
        val coldAlternate = if (cachedAlternate == null && coldMs > 0L && candidate is ProviderCandidate.BuiltIn) {
            laterExtensions.firstOrNull {
                it is ProviderCandidate.External && memory.trackMissCooldownRemainingMs(it.id, track, tier) <= 0L
            }
        } else {
            null
        }
        val alternate = cachedAlternate ?: coldAlternate ?: return null
        val race = raceForInstantStart(candidate, alternate, graceMs = if (cachedAlternate != null) graceMs else coldMs)
        race.loserFailure?.let { (loser, failure) -> noteAnswer(loser, failure) }
        noteAnswer(race.winner, race.result)
        val result = race.result as? PluginHostResult.Success ?: return PassStep.Next
        if (race.winner !== candidate) {
            logSources {
                "Instant start: ${race.winner.id} answered first " +
                    "(${if (cachedAlternate != null) "cached" else "cold hedge"}); " +
                    "${candidate.id} finishes its lookup in the background"
            }
        }
        return done(result.value)
    }

    /** Result of [raceForInstantStart]: the answer to use and, when the other side failed first, that failure. */
    private class InstantRace(
        val winner: ProviderCandidate,
        val result: PluginHostResult<ResolvedPlayback>,
        val loserFailure: Pair<ProviderCandidate, PluginHostResult.Failure>?,
    )

    /**
     * Asks [primary] and, when it has not answered within [graceMs], also [alternate]. Returns the
     * first playable answer, preferring [primary] when both finish together. The slower lookup is
     * left to finish in the background; a late stream it opens is closed. When the first answer
     * is a failure, the other lookup is awaited and that failure is returned as [InstantRace.loserFailure].
     */
    private suspend fun raceForInstantStart(
        primary: ProviderCandidate,
        alternate: ProviderCandidate,
        graceMs: Long,
    ): InstantRace {
        val scope = detachedScope()
        val first = scope.async { lookups.resolve(primary) }
        val early = try {
            if (graceMs > 0L) withTimeoutOrNull(graceMs) { first.await() } else null
        } catch (cancel: CancellationException) {
            discardWhenDone(primary, first)
            throw cancel
        }
        if (early != null) return InstantRace(primary, early, null)
        if (first.isCompleted) return InstantRace(primary, first.getCompleted(), null)
        val second = scope.async { lookups.resolve(alternate) }
        try {
            val (doneCandidate, doneResult) = select<Pair<ProviderCandidate, PluginHostResult<ResolvedPlayback>>> {
                first.onAwait { primary to it }
                second.onAwait { alternate to it }
            }
            val primaryDone = doneCandidate === primary
            val other = if (primaryDone) second else first
            val otherCandidate = if (primaryDone) alternate else primary
            if (doneResult !is PluginHostResult.Failure) {
                discardWhenDone(otherCandidate, other)
                return InstantRace(doneCandidate, doneResult, null)
            }
            return InstantRace(otherCandidate, other.await(), doneCandidate to doneResult)
        } catch (cancel: CancellationException) {
            discardWhenDone(primary, first)
            discardWhenDone(alternate, second)
            throw cancel
        }
    }

    /**
     * Asks the built-in providers waiting behind uncached extensions, in order, and returns
     * the first claim. Throws [CancellationException] when the selection changes.
     */
    private suspend fun claimWaitingBuiltIns(waitingBuiltIns: List<ProviderCandidate.BuiltIn>): ResolvedPlayback? {
        for (builtIn in waitingBuiltIns) {
            if (!request.isCurrent()) throw selectionChanged()
            val claim = lookups.resolve(builtIn)
            noteAnswer(builtIn, claim)
            if (claim is PluginHostResult.Success) return claim.value
        }
        return null
    }

    /**
     * Runs two or more extensions: consecutive external extensions, or the lossless sources of
     * a lossless tier ([losslessRun]). A cached one is served first; otherwise they run as a
     * [HedgedRun].
     */
    private suspend fun hedgedRun(
        run: List<ProviderCandidate>,
        waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
        staggerMs: Long? = null,
    ): PassStep {
        // Instant cache fast-path: if any extension in this run already has a verified
        // stream cached (either in the host media cache or in the provider's own
        // prefetched cache), serve the highest-priority cached one immediately rather
        // than stalling behind an uncached earlier extension.
        val cachedFirst = run.firstOrNull { holdsStream(it) }
        if (cachedFirst != null) {
            val answer = lookups.resolve(cachedFirst)
            noteAnswer(cachedFirst, answer)
            if (answer is PluginHostResult.Success) return done(answer.value)
        }
        val remaining = run.filter { (it.id to tier) !in asked.attempted }
        if (remaining.isEmpty()) return PassStep.Next
        return HedgedRun(detachedScope(), remaining, waitingBuiltIns, staggerMs).race()
    }

    /**
     * How long [source] has the song to itself before the next extension is asked as well. An
     * extension often fetches the whole song to answer, also when another one is played in the
     * end, so a source that usually needs longer than [hedgeMs] gets its usual time and a quarter
     * of it, up to [MAX_HEAD_START_MS].
     */
    private fun headStartMs(source: ProviderCandidate): Long {
        val usualMs = runCatching {
            search.timings?.summary(source.id, ProviderDefaults.isLosslessTier(tier))?.medianServedMs
        }.getOrNull() ?: return hedgeMs
        return maxOf(hedgeMs, minOf(usualMs * 5 / 4, MAX_HEAD_START_MS))
    }

    /**
     * Asks [sources] at the same time: the highest-priority extension starts first so fast primary
     * providers win in order, and later extensions join [staggerMs] apart, by default after the
     * head start of the one before ([headStartMs]), or at once when every running one has failed.
     * The first playable result is used and slower responses are discarded cleanly. When no
     * extension has answered within the lookup budget, [waitingBuiltIns] may play the song.
     *
     * A source that refused an account after a long time and asks another one, or refused the last
     * song like that, will probably refuse again: the next source is asked beside it at once.
     */
    private inner class HedgedRun(
        private val scope: CoroutineScope,
        private val sources: List<ProviderCandidate>,
        private val waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
        private val staggerMs: Long?,
    ) {
        private val inFlight = linkedMapOf<ProviderCandidate, Deferred<PluginHostResult<ResolvedPlayback>>>()
        private var nextIndex = 0

        /** When the next extension joins, counted from the start of the run. */
        private var nextJoinsMs = 0L
        private val startedMs = monotonicMs()
        private var builtInsWait = waitingBuiltIns.isNotEmpty()

        /** The sources that will probably refuse the song; [slowRefusals] receives them while they are asked. */
        private val refusing = mutableSetOf<ProviderCandidate>()
        private val slowRefusals = Channel<ProviderCandidate>(Channel.UNLIMITED)

        /**
         * With [PlaybackSearch.maxParallelLookups] set, the stagger only adds an extension while
         * fewer lookups than the limit run; a failure still starts the next one at once.
         */
        private val parallelLimit = search.maxParallelLookups

        private fun hasNext(): Boolean = nextIndex < sources.size

        private fun nextMayJoin(): Boolean = hasNext() && (parallelLimit <= 0 || inFlight.size < parallelLimit)

        suspend fun race(): PassStep {
            launchNext()
            try {
                while (inFlight.isNotEmpty() || hasNext()) {
                    if (!request.isCurrent()) throw selectionChanged()
                    if (inFlight.isEmpty()) {
                        launchNext()
                        continue
                    }
                    val answer = awaitAnswer(timeoutMs = msUntilNextStep())
                    val played = if (answer != null) playable(answer.first, answer.second) else afterWait()
                    if (played != null) {
                        discardAllInFlight()
                        return done(played)
                    }
                }
            } catch (cancel: CancellationException) {
                discardAllInFlight()
                throw cancel
            }
            return PassStep.Next
        }

        private fun launchNext() {
            if (!hasNext()) return
            val source = sources[nextIndex++]
            search.turns.noteForegroundRequest(source.id)
            if (memory.refusedAfter(source.id, timeouts.longRefusalMs)) {
                refusing += source
            } else {
                nextJoinsMs += staggerMs ?: headStartMs(source)
            }
            inFlight[source] = scope.async { lookups.resolve(source) { slowRefusals.trySend(source) } }
        }

        private fun discardAllInFlight() {
            // An extension that is still working in the background is not a miss: the
            // budget only decides when a built-in provider may start. A tap on the same
            // track later must be allowed to ask it again.
            for ((source, pending) in inFlight) discardWhenDone(source, pending)
            inFlight.clear()
        }

        /** Time until the next extension joins or the built-in sources may play, whichever is sooner. */
        private fun msUntilNextStep(): Long {
            val elapsed = monotonicMs() - startedMs
            val untilNextJoins = if (nextMayJoin()) (nextJoinsMs - elapsed).coerceAtLeast(0L) else Long.MAX_VALUE
            return minOf(untilNextJoins, msUntilBuiltIns(elapsed))
        }

        private fun msUntilBuiltIns(elapsed: Long): Long = when {
            !builtInsWait -> Long.MAX_VALUE
            !hasNext() && refusing.containsAll(inFlight.keys) -> 0L
            budgetMs > 0L && tier in STANDARD_TIERS -> (budgetMs - elapsed).coerceAtLeast(0L)
            else -> Long.MAX_VALUE
        }

        private suspend fun awaitAnswer(timeoutMs: Long): Pair<ProviderCandidate, PluginHostResult<ResolvedPlayback>>? =
            select {
                for ((source, pending) in inFlight) {
                    pending.onAwait { source to it }
                }
                slowRefusals.onReceive { source ->
                    refusing += source
                    nextJoinsMs = minOf(nextJoinsMs, monotonicMs() - startedMs)
                    null
                }
                if (timeoutMs < Long.MAX_VALUE) {
                    onTimeout(timeoutMs) { null }
                }
            }

        /** What [source] answered when it can be played. After a failure the next one starts if none is running. */
        private suspend fun playable(
            source: ProviderCandidate,
            answer: PluginHostResult<ResolvedPlayback>,
        ): ResolvedPlayback? {
            inFlight.remove(source)
            noteAnswer(source, answer)
            if (answer is PluginHostResult.Success) return answer.value
            // If nothing else is running yet, start the next extension immediately.
            if (inFlight.isEmpty()) launchNext()
            return null
        }

        /**
         * Lets the next extension join, and the built-in sources play once the budget is used up or
         * only sources that will probably refuse the song are left.
         */
        private suspend fun afterWait(): ResolvedPlayback? {
            val elapsed = monotonicMs() - startedMs
            if (nextMayJoin() && elapsed >= nextJoinsMs) launchNext()
            if (msUntilBuiltIns(elapsed) > 0L) return null
            builtInsWait = false
            logSources { "No extension has answered after ${elapsed}ms; trying built-in playback" }
            return claimWaitingBuiltIns(waitingBuiltIns)
        }
    }

    /**
     * Asks [candidate] on its own. When built-in providers wait behind it on standard quality,
     * all uncached extensions ahead of Direct share one lookup budget: once it runs out, Direct
     * claims playback immediately while the late extension lookup finishes in the background.
     */
    private suspend fun resolveInOrder(
        candidate: ProviderCandidate,
        waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
    ): PassStep {
        val answer = if (waitingBuiltIns.isEmpty()) {
            lookups.resolve(candidate)
        } else {
            when (val budgeted = resolveWithinBudget(candidate, waitingBuiltIns)) {
                is BudgetOutcome.Claimed -> return done(budgeted.playback)
                is BudgetOutcome.Answered -> budgeted.result
            }
        }
        noteAnswer(candidate, answer)
        return when (answer) {
            is PluginHostResult.Success -> done(answer.value)
            is PluginHostResult.Failure ->
                if (request.pinnedProviderId != null) {
                    PassStep.Done(PluginHostResult.Failure(pinnedFailure(candidate, answer.error)))
                } else {
                    PassStep.Next
                }
        }
    }

    private fun pinnedFailure(candidate: ProviderCandidate, error: PluginHostError) = PluginHostError.PinnedUnavailable(
        pluginId = candidate.id,
        pluginDisplayName = candidate.displayName,
        userMessage = SourceFailures.pinnedFailureMessage(candidate.displayName, error),
        causeError = error,
    )

    /** Result of a budgeted extension lookup, see [resolveWithinBudget]. */
    private sealed interface BudgetOutcome {
        /** A waiting built-in provider claimed playback after the budget ran out. */
        class Claimed(val playback: ResolvedPlayback) : BudgetOutcome

        /** The extension answered, within the budget or after the built-ins declined. */
        class Answered(val result: PluginHostResult<ResolvedPlayback>) : BudgetOutcome
    }

    private suspend fun resolveWithinBudget(
        candidate: ProviderCandidate,
        waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
    ): BudgetOutcome {
        val nowBudgetMs = monotonicMs()
        if (sharedExtensionBudgetStartMs < 0L) {
            sharedExtensionBudgetStartMs = nowBudgetMs
        }
        val remainingBudgetMs = (budgetMs - (nowBudgetMs - sharedExtensionBudgetStartMs)).coerceAtLeast(0L)
        val pending = detachedScope().async { lookups.resolve(candidate) }
        try {
            val early = if (remainingBudgetMs <= 0L) null else withTimeoutOrNull(remainingBudgetMs) { pending.await() }
            if (early != null) return BudgetOutcome.Answered(early)
            logSources { "Extension lookup budget reached at ${candidate.id} after ${budgetMs}ms; trying built-in playback" }
            val claimed = claimWaitingBuiltIns(waitingBuiltIns)
            if (claimed != null) {
                // The extension is still working in the background, so this is not a miss for
                // the track; only a real refusal is recorded.
                discardWhenDone(candidate, pending)
                return BudgetOutcome.Claimed(claimed)
            }
            return BudgetOutcome.Answered(pending.await())
        } catch (cancel: CancellationException) {
            discardWhenDone(candidate, pending)
            throw cancel
        }
    }

    companion object {
        /** Tiers at which a tap does not wait for an extension that has nothing cached. */
        val STANDARD_TIERS = setOf(PluginContract.Quality.DATA_SAVER, PluginContract.Quality.HIGH)

        /** Longest head start that a source's usual time gives it before the next extension is asked as well. */
        private const val MAX_HEAD_START_MS = 3_500L

        /** Longest wait between the lossless sources a tap asks together ([losslessRun]). */
        const val LOSSLESS_STAGGER_MS = 1_000L
    }
}
