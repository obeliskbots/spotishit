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
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.SESSION_PROOF_WINDOW_MS
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.UNAVAILABLE_NOT_FOUND_MS
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.WRONG_TRACK_MS
import com.music.spotui.plugin.host.dispatch.SourceFailures.TRACK_MISS_COOLDOWN_MS
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.singleWorker
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the host remembers about its sources: which of them could not play a song or played other
 * audio for it, which ended while it was asked or has a failing server, and when each last
 * played something.
 *
 * Any thread may ask and record. The records about songs are kept over a restart in
 * [missCacheFile] and [unavailableFile], which one worker writes.
 */
internal class SourceMemory(
    private val missCacheFile: File?,
    private val unavailableFile: File?,
    private val clockMs: () -> Long,
    private val deathCooldownMs: Long,
    private val timings: SourceTimings?,
) {
    /** End of the time for which taps skip an extension whose process ended, in [monotonicMs] time. */
    private val extensionDeathUntilMs = ConcurrentHashMap<String, Long>()

    /**
     * End of the time for which a provider is skipped for a track after any recent failure for
     * it, keyed like [trackMissKey].
     */
    private val trackMissUntilMs = ConcurrentHashMap<String, Long>()

    /**
     * Confirmed "this provider cannot play this track" records, keyed like [trackMissKey], with
     * the time until which an unpinned interactive request skips the provider for the track.
     * Only answers about the track itself are recorded (see [SourceFailures.unavailabilityFor]); network
     * errors, timeouts, rate limits and process failures never are.
     */
    private val unavailableUntilMs = ConcurrentHashMap<String, Long>()

    /**
     * Tracks for which the host found that a provider served different audio (see
     * [reportWrongTrack]), keyed by provider and track for every tier, with the time the verdict ends. A later
     * successful lookup does not clear these entries, because a lookup that returns the wrong
     * recording also succeeds.
     */
    private val wrongTrackUntilMs = ConcurrentHashMap<String, Long>()

    /** Last time each provider served any track, used to tell a track refusal from a session problem. */
    private val lastSuccessMs = ConcurrentHashMap<String, Long>()

    /**
     * Time of the last network failure of each provider for each track, keyed like
     * [trackMissKey]. A provider that keeps reporting a network failure for one track while it
     * serves other tracks is skipped for that track for a while (see [SourceFailures.isRepeatedNetworkFailure]).
     */
    private val networkFailureAtMs = ConcurrentHashMap<String, Long>()

    /**
     * Network failures each provider reported in a row, for any track, since its last served
     * track. [SERVER_FAILURE_STREAK] of them hold its background requests back; see
     * [backgroundHoldRemainingMs].
     */
    private val serverFailureStreaks = ConcurrentHashMap<String, Int>()

    /** End of each provider's background hold, in [monotonicMs] time. */
    private val backgroundHoldUntilMs = ConcurrentHashMap<String, Long>()

    /** Background holds started for each provider since its last served track. */
    private val backgroundHolds = ConcurrentHashMap<String, Int>()

    /**
     * The lookups in a row that a source ended with a sign-in refusal, since it last served a track:
     * how many there were, how long the last one took and when it ended, in [clockMs] time.
     */
    private class SignInRefusals(val count: Int, val tookMs: Long, val atMs: Long)

    private val signInRefusals = ConcurrentHashMap<String, SignInRefusals>()
    private val unavailablePersistDirty = AtomicBoolean(false)
    private val missPersistDirty = AtomicBoolean(false)
    private val missPersistExecutor = singleWorker("plugin-miss-save")

    init {
        loadPersistedTrackMisses()
        loadUnavailable()
    }

    /** Remaining interactive cooldown for [pluginId] after its process ended, or 0. */
    fun deathCooldownRemainingMs(pluginId: String): Long {
        val until = extensionDeathUntilMs[pluginId] ?: return 0L
        val remaining = until - monotonicMs()
        if (remaining <= 0L) extensionDeathUntilMs.remove(pluginId, until)
        return remaining.coerceAtLeast(0L)
    }

    /** Remaining interactive miss cooldown for ([pluginId], [track], [tier]), or 0. */
    fun trackMissCooldownRemainingMs(pluginId: String, track: TrackDescriptor, tier: String): Long {
        val key = trackMissKey(pluginId, track, tier)
        val until = trackMissUntilMs[key] ?: return 0L
        val remaining = until - System.currentTimeMillis()
        if (remaining <= 0L) trackMissUntilMs.remove(key, until)
        return remaining.coerceAtLeast(0L)
    }

    private fun noteTrackMiss(pluginId: String, track: TrackDescriptor, tier: String, durationMs: Long) {
        if (durationMs <= 0L) return
        val now = System.currentTimeMillis()
        if (trackMissUntilMs.size >= MAX_TRACK_MISS_ENTRIES) {
            val it = trackMissUntilMs.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value <= now) it.remove()
            }
            if (trackMissUntilMs.size >= MAX_TRACK_MISS_ENTRIES) {
                trackMissUntilMs.clear()
            }
        }
        val key = trackMissKey(pluginId, track, tier)
        val candidateUntil = now + durationMs
        val prev = trackMissUntilMs[key]
        val merged = trackMissUntilMs.merge(key, candidateUntil) { existing, updated -> maxOf(existing, updated) }
        if (prev == null || (merged != null && merged > prev)) {
            schedulePersistTrackMisses()
        }
    }

    private fun clearTrackMiss(pluginId: String, track: TrackDescriptor, tier: String) {
        if (trackMissUntilMs.remove(trackMissKey(pluginId, track, tier)) != null) {
            schedulePersistTrackMisses()
        }
    }

    /**
     * True when [pluginId] confirmed it cannot play [track] (the long record) or failed it in the
     * last [TRACK_MISS_COOLDOWN_MS] for a reason other than a network problem, timeout
     * or rate limit. Background work uses this to move to the next source instead of asking the
     * same provider again.
     */
    fun isKnownUnavailable(pluginId: String, track: TrackDescriptor): Boolean =
        unavailableRemainingMs(pluginId, track, track.preferredQuality) > 0L ||
            trackMissCooldownRemainingMs(pluginId, track, track.preferredQuality) > 0L

    /** Remaining time [pluginId] is skipped for [track] at [tier] after a confirmed refusal, or 0. */
    fun unavailableRemainingMs(pluginId: String, track: TrackDescriptor, tier: String): Long {
        val key = trackMissKey(pluginId, track, tier)
        val wrongKey = songKey(pluginId, track)
        val wrongUntil = wrongTrackUntilMs[wrongKey]
        if (wrongUntil != null) {
            val wrongRemaining = wrongUntil - clockMs()
            if (wrongRemaining > 0L) return wrongRemaining
            wrongTrackUntilMs.remove(wrongKey, wrongUntil)
        }
        val until = unavailableUntilMs[key] ?: return 0L
        val remaining = until - clockMs()
        if (remaining <= 0L) {
            unavailableUntilMs.remove(key, until)
            return 0L
        }
        return remaining
    }

    /**
     * Records that [pluginId] served audio that is not [track]: the host compared the decoded
     * stream with the track's catalog length and they differ. Unpinned playback and background
     * caching skip the provider for this track for [WRONG_TRACK_MS]; a pin still asks it.
     */
    fun reportWrongTrack(pluginId: String, track: TrackDescriptor) {
        wrongTrackUntilMs[songKey(pluginId, track)] = clockMs() + WRONG_TRACK_MS
        scheduleSaveUnavailable()
        logSources { "$pluginId served different audio for ${canonicalTrackKey(track)}; skipping it for this track" }
    }

    /** True while [pluginId] is skipped for [track] because it served different audio. */
    fun isWrongTrack(pluginId: String, track: TrackDescriptor): Boolean {
        val until = wrongTrackUntilMs[songKey(pluginId, track)] ?: return false
        return until > clockMs()
    }

    /**
     * Forgets for which tracks [pluginId] had no audio or the wrong audio. Called when an extension
     * was installed, updated, signed in to or set up differently, because its earlier answers may
     * no longer hold then.
     */
    fun forgetTrackMisses(pluginId: String) {
        timings?.forgetRefusals(pluginId)
        signInRefusals.remove(pluginId)
        fun forget(verdicts: MutableMap<String, Long>) = verdicts.keys.removeIf { it.startsWith("$pluginId|") }
        if (forget(unavailableUntilMs) or forget(wrongTrackUntilMs)) scheduleSaveUnavailable()
        if (forget(trackMissUntilMs)) schedulePersistTrackMisses()
    }

    /**
     * Records how a finished request for [track] at [tier] ended: a served song ends the holds on
     * [pluginId], a failure starts the one that belongs to it.
     */
    fun noteExtensionOutcome(
        pluginId: String,
        track: TrackDescriptor,
        tier: String,
        outcome: PluginHostResult<ResolvedPlayback>,
        interactiveTap: Boolean = true,
    ) {
        when (outcome) {
            is PluginHostResult.Success ->
                if (!outcome.value.fromPlaybackCache) noteServed(pluginId, track, tier)
            is PluginHostResult.Failure -> noteFailure(pluginId, track, tier, outcome.error, interactiveTap)
        }
    }

    private fun noteServed(pluginId: String, track: TrackDescriptor, tier: String) {
        extensionDeathUntilMs.remove(pluginId)
        signInRefusals.remove(pluginId)
        serverFailureStreaks.remove(pluginId)
        backgroundHoldUntilMs.remove(pluginId)
        backgroundHolds.remove(pluginId)
        clearTrackMiss(pluginId, track, tier)
        networkFailureAtMs.remove(trackMissKey(pluginId, track, tier))
        val now = clockMs()
        val previousSuccess = lastSuccessMs.put(pluginId, now)
        val cleared = unavailableUntilMs.remove(trackMissKey(pluginId, track, tier)) != null
        if (cleared || previousSuccess == null || now - previousSuccess > 10 * 60_000L) scheduleSaveUnavailable()
    }

    private fun noteFailure(
        pluginId: String,
        track: TrackDescriptor,
        tier: String,
        error: PluginHostError,
        interactiveTap: Boolean,
    ) {
        noteUnavailable(pluginId, track, tier, error, interactiveTap)
        when {
            error is PluginHostError.PluginReported && SourceFailures.isTrackRefusal(error) ->
                noteTrackMiss(pluginId, track, tier, TRACK_MISS_COOLDOWN_MS)
            error is PluginHostError.PluginReported && SourceFailures.isNetworkFailure(error) ->
                noteNetworkFailure(pluginId, track, tier)
            // A server that takes the request and never answers fails like one that says so.
            error is PluginHostError.Timeout -> noteServerFailure(pluginId)
            error is PluginHostError.RemoteDead -> noteDeath(pluginId)
        }
    }

    /** Remembers for a longer time that [pluginId] cannot play [track], when [error] confirms that. */
    private fun noteUnavailable(
        pluginId: String,
        track: TrackDescriptor,
        tier: String,
        error: PluginHostError,
        interactiveTap: Boolean,
    ) {
        val unavailableForMs = SourceFailures.unavailabilityFor(
            error = error,
            lastSuccessAtMs = lastSuccessMs[pluginId],
            nowMs = clockMs(),
            allowAuthRefusal = interactiveTap,
        )
        if (unavailableForMs <= 0L) return
        unavailableUntilMs[trackMissKey(pluginId, track, tier)] = clockMs() + unavailableForMs
        scheduleSaveUnavailable()
        logSources {
            "$pluginId cannot play ${canonicalTrackKey(track)}; skipping it for this track for ${unavailableForMs / 3_600_000L} h"
        }
    }

    private fun noteNetworkFailure(pluginId: String, track: TrackDescriptor, tier: String) {
        noteServerFailure(pluginId)
        val key = trackMissKey(pluginId, track, tier)
        val now = clockMs()
        if (networkFailureAtMs.size >= MAX_TRACK_MISS_ENTRIES) {
            networkFailureAtMs.entries.removeIf { now - it.value > TRACK_MISS_COOLDOWN_MS }
            if (networkFailureAtMs.size >= MAX_TRACK_MISS_ENTRIES) networkFailureAtMs.clear()
        }
        val previous = networkFailureAtMs.put(key, now)
        if (!SourceFailures.isRepeatedNetworkFailure(previous, lastSuccessMs[pluginId], now)) return
        noteTrackMiss(pluginId, track, tier, NETWORK_TRACK_MISS_COOLDOWN_MS)
        logSources {
            "$pluginId reported a network failure for ${canonicalTrackKey(track)} again while it serves other tracks; " +
                "taps skip it for this track for ${NETWORK_TRACK_MISS_COOLDOWN_MS / 60_000L} min"
        }
    }

    private fun noteDeath(pluginId: String) {
        if (deathCooldownMs <= 0L) return
        extensionDeathUntilMs[pluginId] = monotonicMs() + deathCooldownMs
        warnAboutSource {
            "Extension $pluginId ended during playback; interactive playback skips it for ${deathCooldownMs}ms"
        }
    }

    /**
     * Counts a network failure or a timeout of [pluginId]. After [SERVER_FAILURE_STREAK] in a row
     * without a served track, its server is evidently failing, so background requests (cache
     * warming) leave it alone for [SERVER_FAILURE_HOLD_MS], doubling with each further streak up
     * to [MAX_SERVER_FAILURE_HOLD_MS]. Taps still ask it, and a served track ends the hold.
     */
    private fun noteServerFailure(pluginId: String) {
        val streak = serverFailureStreaks.merge(pluginId, 1, Int::plus) ?: 1
        if (streak < SERVER_FAILURE_STREAK) return
        serverFailureStreaks.remove(pluginId)
        val holds = backgroundHolds.merge(pluginId, 1, Int::plus) ?: 1
        val holdMs = (SERVER_FAILURE_HOLD_MS shl (holds - 1).coerceIn(0, 8)).coerceAtMost(MAX_SERVER_FAILURE_HOLD_MS)
        backgroundHoldUntilMs[pluginId] = monotonicMs() + holdMs
        logSources { "$pluginId reported $streak network failures in a row; background requests wait ${holdMs / 1000L} s" }
    }

    /**
     * Milliseconds left before background requests may ask [pluginId] again after its server
     * failed several requests in a row (see [noteServerFailure]) or it refused the sign-in (see
     * [refusesSignIn]), or 0. Taps are not held back.
     */
    fun backgroundHoldRemainingMs(pluginId: String): Long {
        val serverMs = (backgroundHoldUntilMs[pluginId] ?: 0L) - monotonicMs()
        return maxOf(serverMs, signInHoldRemainingMs(pluginId), 0L)
    }

    /** When the background hold of [pluginId] ends, in [monotonicMs] time, or 0 when there is none. */
    fun backgroundHoldEndMs(pluginId: String): Long =
        backgroundHoldRemainingMs(pluginId).let { if (it > 0L) monotonicMs() + it else 0L }

    /**
     * Notes that [pluginId] refused the sign-in for a tapped song on every account it could be
     * asked with, the last one after [tookMs].
     */
    fun noteSignInRefused(pluginId: String, tookMs: Long) {
        val refusals = signInRefusals.compute(pluginId) { _, last ->
            SignInRefusals((last?.count ?: 0) + 1, tookMs, clockMs())
        }
        if (refusals?.count == SIGN_IN_REFUSALS) {
            logSources { "$pluginId refused the sign-in repeatedly; it is asked last for ${SIGN_IN_HOLD_MS / 60_000L} min" }
        }
    }

    /**
     * True for [SIGN_IN_HOLD_MS] after [pluginId] refused the sign-in for [SIGN_IN_REFUSALS] songs in
     * a row, or for one song as often. The next songs would be refused as well, so they are looked
     * for in the other sources first. A served song or a change of the accounts ends it.
     */
    fun refusesSignIn(pluginId: String): Boolean = signInHoldRemainingMs(pluginId) > 0L

    private fun signInHoldRemainingMs(pluginId: String): Long {
        val refusals = signInRefusals[pluginId]?.takeIf { it.count >= SIGN_IN_REFUSALS } ?: return 0L
        return (refusals.atMs + SIGN_IN_HOLD_MS - clockMs()).coerceIn(0L, SIGN_IN_HOLD_MS)
    }

    /** True when [pluginId] refused the sign-in for the song it was asked for last. */
    fun refusedSignIn(pluginId: String): Boolean = signInRefusals.containsKey(pluginId)

    /**
     * True when the last thing [pluginId] did was to refuse the sign-in after [longMs] or more, not
     * longer ago than [SIGN_IN_HOLD_MS]. A tap then does not wait for it before it asks the next source.
     */
    fun refusedAfter(pluginId: String, longMs: Long): Boolean {
        val refusals = signInRefusals[pluginId] ?: return false
        return refusals.tookMs >= longMs && clockMs() - refusals.atMs in 0..SIGN_IN_HOLD_MS
    }

    /**
     * True when [pluginId] returned a stream for none of the songs it was asked for lately at the
     * class of quality of [tier] (see [SourceTimings.servesNothing]), for example because its service
     * has moved and answers every search with "not found". Asking it ahead of time then only starts
     * its process, so background work and prefetch offers leave it out. Playback still asks it in
     * its place in the order, and the first song it serves brings it back.
     */
    fun servesNothing(pluginId: String, tier: String): Boolean =
        timings?.servesNothing(pluginId, ProviderDefaults.isLosslessTier(tier)) == true

    /** Notes that the application prepared a song from [pluginId] itself, in its place in the order. */
    fun noteNeeded(pluginId: String, tier: String) {
        timings?.noteNeeded(pluginId, ProviderDefaults.isLosslessTier(tier))
    }

    /**
     * True when [pluginId] served a track within [SESSION_PROOF_WINDOW_MS]. Its account session
     * then evidently works, so a sign-in refusal for one track concerns that track only.
     */
    fun servedRecently(pluginId: String): Boolean {
        val at = lastSuccessMs[pluginId] ?: return false
        return clockMs() - at in 0..SESSION_PROOF_WINDOW_MS
    }

    fun trackMissKey(pluginId: String, track: TrackDescriptor, tier: String): String {
        val canonicalTrack = canonicalTrackKey(track)
        return "$pluginId|$canonicalTrack|${tier.lowercase()}"
    }

    /** Names [track] of [pluginId] at every tier. */
    fun songKey(pluginId: String, track: TrackDescriptor): String = "$pluginId|${canonicalTrackKey(track)}"

    /** Names [track] for every source and tier. */
    fun canonicalTrackKey(track: TrackDescriptor): String {
        val spotifyId = track.spotifyTrackId?.trim().orEmpty()
        if (spotifyId.isNotEmpty()) return "spotify:track:$spotifyId"
        val raw = track.spotishitTrackId.substringBefore('|')
        return raw.ifBlank { track.spotishitTrackId }
    }

    private fun loadPersistedTrackMisses() {
        val file = missCacheFile ?: return
        runCatching {
            if (!file.isFile) return
            val now = System.currentTimeMillis()
            val maxUntil = now + TRACK_MISS_COOLDOWN_MS
            for (line in file.readLines(StandardCharsets.UTF_8)) {
                val sep = line.indexOf('\t')
                if (sep <= 0 || sep >= line.lastIndex) continue
                val until = line.substring(0, sep).toLongOrNull() ?: continue
                if (until <= now + 5_000L) continue
                val key = line.substring(sep + 1)
                if (key.isNotBlank()) {
                    trackMissUntilMs[key] = minOf(until, maxUntil)
                }
            }
        }
    }

    private fun schedulePersistTrackMisses() {
        val file = missCacheFile ?: return
        if (!missPersistDirty.compareAndSet(false, true)) return
        runCatching {
            missPersistExecutor.execute {
                missPersistDirty.set(false)
                savePersistedTrackMisses(file)
            }
        }
    }

    private fun savePersistedTrackMisses(file: File) {
        runCatching {
            val now = System.currentTimeMillis()
            val sb = StringBuilder()
            var count = 0
            for ((key, until) in trackMissUntilMs) {
                if (count >= MAX_TRACK_MISS_ENTRIES) break
                if (until > now + 5_000L) {
                    sb.append(until).append('\t').append(key).append('\n')
                    count++
                }
            }
            replace(file, sb.toString())
        }
    }

    private fun loadUnavailable() {
        val file = unavailableFile ?: return
        runCatching {
            if (!file.isFile) return
            val now = clockMs()
            for (line in file.readLines(StandardCharsets.UTF_8)) {
                val parts = line.split('\t')
                if (parts.size == 3 && parts[0] == "S") {
                    parts[2].toLongOrNull()?.let { lastSuccessMs[parts[1]] = it }
                    continue
                }
                if (parts.size >= 3 && parts[0] == "W") {
                    val wrongUntil = parts[1].toLongOrNull() ?: continue
                    if (wrongUntil <= now) continue
                    val wrongKey = parts.drop(2).joinToString("\t")
                    if (wrongKey.isNotBlank()) wrongTrackUntilMs[wrongKey] = minOf(wrongUntil, now + WRONG_TRACK_MS)
                    continue
                }
                if (parts.size < 2) continue
                val until = parts[0].toLongOrNull() ?: continue
                if (until <= now) continue
                val storedKey = line.substring(line.indexOf('\t') + 1)
                val key = storedKey.removePrefix("confirmed\t")
                // Older NoteBurner versions reported temporary licensing misses as missing tracks.
                if (storedKey == key && key.startsWith("${ProviderDefaults.NOTEBURNER_ID}|")) continue
                if (key.isNotBlank()) unavailableUntilMs[key] = minOf(until, now + MAX_UNAVAILABLE_MS)
            }
        }
    }

    private fun scheduleSaveUnavailable() {
        val file = unavailableFile ?: return
        if (!unavailablePersistDirty.compareAndSet(false, true)) return
        runCatching {
            missPersistExecutor.execute {
                unavailablePersistDirty.set(false)
                runCatching {
                    val now = clockMs()
                    val sb = StringBuilder()
                    for ((id, at) in lastSuccessMs) sb.append("S\t").append(id).append('\t').append(at).append('\n')
                    for ((key, until) in wrongTrackUntilMs) {
                        if (until > now) sb.append("W\t").append(until).append('\t').append(key).append('\n')
                    }
                    var count = 0
                    for ((key, until) in unavailableUntilMs) {
                        if (until <= now || count >= MAX_UNAVAILABLE_ENTRIES) continue
                        sb.append(until).append('\t')
                        if (key.startsWith("${ProviderDefaults.NOTEBURNER_ID}|")) sb.append("confirmed\t")
                        sb.append(key).append('\n')
                        count++
                    }
                    replace(file, sb.toString())
                }
            }
        }
    }

    /** Puts [text] in the place of [file] in one step, so that an interrupted write leaves the earlier records. */
    private fun replace(file: File, text: String) {
        val parent = file.parentFile
        if (parent != null && !parent.isDirectory) parent.mkdirs()
        val tmp = File(parent, file.name + ".tmp")
        tmp.writeText(text, StandardCharsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    companion object {
        /** How long a provider is skipped for a track after repeated network failures for it. */
        const val NETWORK_TRACK_MISS_COOLDOWN_MS: Long = 15 * 60_000L

        /** Network failures in a row, without a served track, that start a background hold. */
        const val SERVER_FAILURE_STREAK = 3

        /** First background hold after [SERVER_FAILURE_STREAK] failures; it doubles with each further streak. */
        const val SERVER_FAILURE_HOLD_MS = 30_000L

        /** Sign-in refusals in a row, without a served track, after which a source is asked last. */
        const val SIGN_IN_REFUSALS = 2

        /** How long a source is asked last after its last sign-in refusal. */
        const val SIGN_IN_HOLD_MS = 30L * 60_000L

        /** Longest background hold after repeated network failures. */
        const val MAX_SERVER_FAILURE_HOLD_MS = 10L * 60_000L

        private const val MAX_TRACK_MISS_ENTRIES: Int = 512
        private const val MAX_UNAVAILABLE_MS: Long = UNAVAILABLE_NOT_FOUND_MS
        private const val MAX_UNAVAILABLE_ENTRIES: Int = 4096
    }
}
