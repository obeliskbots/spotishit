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
import com.music.spotui.plugin.host.registry.ProviderCandidate
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates speculative extension prewarming offers with newest-offer-wins coalescing
 * and bounded track, provider, and cooldown budgets. Built-in Direct providers are never
 * scheduled here.
 *
 * Queue offers (urgent) go to up to [maxProvidersPerOffer] extensions, so a fallback is warm for
 * the songs that play next. Screen offers go to [maxVisibleProvidersPerOffer] extensions only:
 * each sandboxed extension runs in its own process, and starting every fallback extension for
 * every scrolled row costs memory and battery for songs that may never be played. On an
 * unmetered connection screen offers go to [maxProvidersPerOffer] extensions as well, so the
 * source after the first is also ready when the first one cannot play a tapped song.
 */
class ExtensionPrefetchScheduler(
    private val maxTracksPerOffer: Int = DEFAULT_MAX_TRACKS_PER_OFFER,
    private val maxProvidersPerOffer: Int = DEFAULT_MAX_PROVIDERS_PER_OFFER,
    private val maxVisibleProvidersPerOffer: Int = DEFAULT_MAX_VISIBLE_PROVIDERS_PER_OFFER,
    private val trackCooldownMs: Long = DEFAULT_TRACK_COOLDOWN_MS,
    private val maxDispatchesPerWindow: Int = DEFAULT_MAX_DISPATCHES_PER_WINDOW,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    /** Scheduled prefetch plan ready for dispatch to [providers] for [tracks]. */
    data class Plan(
        val offerSequence: Long,
        val urgent: Boolean,
        val tracks: List<TrackDescriptor>,
        val providers: List<ProviderCandidate.External>,
    )

    private val lock = Any()
    private val visibleSequence = AtomicLong(0L)
    private val urgentSequence = AtomicLong(0L)
    private val recentByProviderTrack = LinkedHashMap<String, Long>()
    private val windowTimestamps = ArrayDeque<Long>()

    /**
     * Evaluates an incoming prefetch batch against [orderedCandidates], returning null if
     * no eligible external `CAP_PREFETCH` provider or unbudgeted track remains. [unmetered]
     * lets a screen offer reach as many extensions as a queue offer.
     */
    fun plan(
        tracks: List<TrackDescriptor>,
        orderedCandidates: List<ProviderCandidate>,
        urgent: Boolean,
        unmetered: Boolean = false,
    ): Plan? {
        if (tracks.isEmpty()) return null
        val providerLimit = if (urgent || unmetered) {
            maxProvidersPerOffer
        } else {
            minOf(maxProvidersPerOffer, maxVisibleProvidersPerOffer)
        }
        val eligibleProviders = orderedCandidates
            .asSequence()
            .filterIsInstance<ProviderCandidate.External>()
            .filter { (it.approvedCapabilities and PluginContract.Capability.CAP_PREFETCH) != 0 }
            .take(providerLimit.coerceAtLeast(1))
            .toList()
        if (eligibleProviders.isEmpty()) return null

        val seq = if (urgent) urgentSequence.incrementAndGet() else visibleSequence.incrementAndGet()
        val now = clockMs()
        val uniqueTracks = tracks
            .asSequence()
            .filter { it.spotishitTrackId.isNotBlank() }
            .distinctBy { canonicalTrackId(it) }
            .take(maxTracksPerOffer.coerceAtLeast(1))
            .toList()
        if (uniqueTracks.isEmpty()) return null

        val selectedTracks = synchronized(lock) {
            pruneLocked(now)
            val remainingWindow = (maxDispatchesPerWindow - windowTimestamps.size).coerceAtLeast(0)
            val cap = if (urgent) {
                maxOf(1, remainingWindow).coerceAtMost(uniqueTracks.size)
            } else {
                remainingWindow.coerceAtMost(uniqueTracks.size)
            }
            if (cap <= 0) return null

            val primaryProviderId = eligibleProviders.first().id
            val out = mutableListOf<TrackDescriptor>()
            for (track in uniqueTracks) {
                if (out.size >= cap) break
                val key = "$primaryProviderId|${canonicalTrackId(track)}|${track.preferredQuality}"
                val lastAt = recentByProviderTrack[key]
                if (!urgent && lastAt != null && now - lastAt < trackCooldownMs) {
                    continue
                }
                if (urgent && lastAt != null && now - lastAt < URGENT_MIN_COOLDOWN_MS) {
                    continue
                }
                recentByProviderTrack[key] = now
                windowTimestamps.addLast(now)
                out += track
            }
            out
        }

        if (selectedTracks.isEmpty()) return null
        return Plan(
            offerSequence = seq,
            urgent = urgent,
            tracks = selectedTracks,
            providers = eligibleProviders,
        )
    }

    /** Returns true while [plan] is still the latest offer in its urgency lane (newest-offer-wins). */
    fun isCurrent(plan: Plan): Boolean {
        val current = if (plan.urgent) urgentSequence.get() else visibleSequence.get()
        return plan.offerSequence == current
    }

    /** Lets every song be offered again at once, because the offers made so far have ended. */
    fun forgetOffers() = synchronized(lock) { recentByProviderTrack.clear() }

    private fun pruneLocked(now: Long) {
        while (windowTimestamps.isNotEmpty() && now - windowTimestamps.first() >= windowMs) {
            windowTimestamps.removeFirst()
        }
        val expiryCutoff = now - maxOf(trackCooldownMs, windowMs)
        val iterator = recentByProviderTrack.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value < expiryCutoff) {
                iterator.remove()
            }
        }
    }

    private fun canonicalTrackId(track: TrackDescriptor): String {
        val spotifyId = track.spotifyTrackId?.trim().orEmpty()
        if (spotifyId.isNotEmpty()) return "spotify:track:$spotifyId"
        return track.spotishitTrackId.substringBefore('|')
    }

    companion object {
        const val DEFAULT_MAX_TRACKS_PER_OFFER: Int = 12
        const val DEFAULT_MAX_PROVIDERS_PER_OFFER: Int = 2
        const val DEFAULT_MAX_VISIBLE_PROVIDERS_PER_OFFER: Int = 1
        /**
         * A screen row offered to an extension is not offered again for this long. Scrolling back
         * and forth over the same rows otherwise repeats lookups the extension already made.
         */
        const val DEFAULT_TRACK_COOLDOWN_MS: Long = 180_000L
        const val DEFAULT_MAX_DISPATCHES_PER_WINDOW: Int = 72
        const val DEFAULT_WINDOW_MS: Long = 60_000L
        private const val URGENT_MIN_COOLDOWN_MS: Long = 4_000L
    }
}
