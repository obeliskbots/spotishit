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
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher

/** One request for a song: what is wanted, and how the caller takes part in the search. */
internal class PlaybackRequest(
    /** The song with its identity completed, at the quality the listener chose. */
    val track: TrackDescriptor,
    val interactiveTap: Boolean,
    /** The song that plays next, or only the first seconds of a song; see [PluginDispatcher.resolvePlayback]. */
    val upNext: Boolean,
    val openingOnly: Boolean,
    /** A copy of the song that plays next is made; see [PluginDispatcher.resolvePlayback]. */
    val nextCopy: Boolean,
    val waitsForPin: Boolean,
    val pinnedProviderId: String?,
    val excludedProviderIds: Set<String>,
    val matchTimeoutMs: Long,
    /** False once the listener chose another song. */
    val isCurrent: () -> Boolean,
    /** A stream of a source that the host already holds. */
    val cachedStream: (String, TrackDescriptor) -> StreamResult?,
    /** Lets a built-in source play the song itself. */
    val claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>?,
) {
    val isPinned: Boolean get() = track.pinned
}

/** The sources one request has asked so far, in all its passes. */
internal class AskedSources {
    /** Why each source was passed over or could not play the song, in the order they were considered. */
    val attempts = mutableListOf<ProviderAttemptError>()

    /** Pairs of source and quality tier that are not asked again. */
    val attempted = mutableSetOf<Pair<String, String>>()

    /** Built-in sources that declined; they are not asked at a lower tier either. */
    val failedBuiltIns = mutableSetOf<String>()
}

/**
 * Finds the source that plays a song. A search has one [PlaybackPass] for each quality tier it
 * tries. Any thread may start a search, and several run at once; the state of each is its own.
 * [completeIdentity] fills in the ISRC and the length of a track.
 */
internal class PlaybackSearch(
    val registry: ProviderRegistry,
    private val catalog: PluginCatalog,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    val timeoutConfig: HostTimeoutConfig,
    val ioDispatcher: CoroutineDispatcher,
    val memory: SourceMemory,
    val turns: BackgroundTurns,
    val effects: FailureEffects,
    val lookup: SourceLookup,
    val preparations: SongPreparations,
    val openings: SongOpenings,
    val timings: SourceTimings?,
    private val completeIdentity: suspend (TrackDescriptor) -> TrackDescriptor,
) {
    /** See [PluginDispatcher.hedgeDelayOverride]. */
    @Volatile
    var hedgeDelayOverride: (() -> Long?)? = null

    /** See [PluginDispatcher.accountRefusalRedirect]. */
    @Volatile
    var accountRefusalRedirect: ((providerId: String, tried: MutableSet<String>) -> Boolean)? = null

    /** See [PluginDispatcher.strictOrder]. */
    @Volatile
    var strictOrder: () -> Boolean = { false }

    /** See [PluginDispatcher.maxParallelLookups]. */
    @Volatile
    var maxParallelLookups: Int = 0

    private val playbackSourceAtMs = ConcurrentHashMap<String, Long>()

    /** The song tapped last, until it is heard. */
    val unplayed = UnplayedSong()

    /** See [PluginDispatcher.tapProgress]. */
    val tapProgress = AtomicInteger()

    /** Notes that a tap asked the source [id]. */
    fun noteAsked(request: PlaybackRequest, id: String) {
        unplayed.asked(memory.canonicalTrackKey(request.track), id)
        if (request.isCurrent()) tapProgress.incrementAndGet()
    }

    /** Notes that the source [id], asked by a tap, could not play the song. */
    fun noteFailed(request: PlaybackRequest, id: String) {
        unplayed.failed(memory.canonicalTrackKey(request.track), id)
        if (request.isCurrent()) tapProgress.incrementAndGet()
    }

    /**
     * Monotonic time in milliseconds (`System.nanoTime` based) at which [providerId] last
     * supplied a stream for playback itself (a tap, or the song that plays next), or null if it
     * has not. Streams for the playback cache and source checks do not count: an extension that
     * only fills the cache is not the source of what is playing.
     */
    fun lastPlaybackSourceAtMs(providerId: String): Long? = playbackSourceAtMs[providerId]

    /** See [PluginDispatcher.resolvePlayback]. */
    suspend fun resolve(
        track: TrackDescriptor,
        interactiveTap: Boolean,
        pinnedProviderId: String?,
        excludedProviderIds: Set<String>,
        enrichIdentity: Boolean,
        isCurrent: () -> Boolean,
        cachedStream: (String, TrackDescriptor) -> StreamResult?,
        upNext: Boolean,
        openingOnly: Boolean,
        nextCopy: Boolean,
        waitsForPin: Boolean,
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>?,
    ): PluginHostResult<ResolvedPlayback> {
        val started = System.currentTimeMillis()
        val conditions = deviceConditionsProvider.current()
        val isPinned = pinnedProviderId != null || track.pinned
        val identity = if (enrichIdentity) completeIdentity(track) else track
        val request = PlaybackRequest(
            track = conditions.applyHintsTo(identity).copy(pinned = isPinned),
            interactiveTap = interactiveTap,
            upNext = upNext,
            openingOnly = openingOnly,
            nextCopy = nextCopy,
            waitsForPin = waitsForPin,
            pinnedProviderId = pinnedProviderId,
            excludedProviderIds = excludedProviderIds,
            matchTimeoutMs = when {
                isPinned -> timeoutConfig.matchPinnedTimeoutMs
                interactiveTap -> timeoutConfig.matchTappedTimeoutMs
                else -> timeoutConfig.matchBackgroundTimeoutMs
            },
            isCurrent = isCurrent,
            cachedStream = cachedStream,
            claimBuiltIn = claimBuiltIn,
        )
        val result = search(request, conditions.networkType)
        if (result is PluginHostResult.Success && !result.value.claimed && !result.value.fromPlaybackCache &&
            (interactiveTap || upNext)
        ) {
            playbackSourceAtMs[result.value.providerId] = monotonicMs()
        }
        PlaybackJournal.record(track, interactiveTap, pinnedProviderId, result, System.currentTimeMillis() - started)
        return result
    }

    private suspend fun search(request: PlaybackRequest, networkType: Int): PluginHostResult<ResolvedPlayback> {
        val requestedTier = request.track.preferredQuality
        val passTiers = if (requestedTier in PREMIUM_TIERS) {
            listOf(requestedTier, PluginContract.Quality.LOSSLESS)
        } else {
            listOf(requestedTier)
        }

        // A tap that follows the order exactly also asks sources that wait out a rate limit, in
        // their place: the wait may have been started by background work, and a source that is
        // still refusing answers at once, so the next one is asked right after.
        val strictTap = request.interactiveTap && request.pinnedProviderId == null &&
            runCatching { strictOrder() }.getOrDefault(false)
        // Background work (prefetch, cache warming) at a lossless tier is shared among the lossless
        // sources instead of always going to the first one; see
        // [BackgroundTurns.spreadAcrossLosslessSources]. The standby for the next song and the
        // listener's exact order keep the order as it is.
        val spreadBackground = !request.interactiveTap && !request.upNext && !request.isPinned && turns.spacingMs > 0L &&
            !runCatching { strictOrder() }.getOrDefault(false)

        val asked = AskedSources()
        val places = Places(request, strictTap)
        for (place in FIRST_PLACE..UnplayedSong.AT_THE_END) {
            if (!places.taken(place)) continue
            for (tier in passTiers) {
                val all = registry.getOrderedProviders(
                    capability = ProviderCapability.STREAM,
                    qualityTier = tier,
                    networkType = networkType,
                    pinnedProviderId = request.pinnedProviderId,
                    excludedProviderIds = request.excludedProviderIds,
                    includeCoolingDown = strictTap,
                )
                val ordered = all.filter { places.of(it, tier) == place }
                val candidates = if (spreadBackground && ProviderDefaults.isLosslessTier(tier)) {
                    turns.spreadAcrossLosslessSources(ordered)
                } else {
                    ordered
                }
                val isOnlySource = all.size == 1 && tier == passTiers.last()
                val pass = PlaybackPass(this, request, asked, tier, candidates, isOnlySource)
                for (index in candidates.indices) {
                    if (!request.isCurrent()) throw selectionChanged()
                    val step = pass.consider(index)
                    if (step is PassStep.Done) return step.result
                }
            }
        }
        return PluginHostResult.Failure(
            if (request.pinnedProviderId != null && asked.attempts.isEmpty()) {
                pinnedSourceMissing(request.pinnedProviderId, request.excludedProviderIds)
            } else {
                PluginHostError.AllProvidersFailed("stream", asked.attempts)
            },
        )
    }

    /**
     * When each source is asked in one [request]: in its place in the listener's order, or, on a tap
     * that is not pinned, after the others. Later come the sources that did not start the song
     * before ([UnplayedSong]) and, unless the tap follows the order exactly ([strict]), those that
     * refuse the sign-in for now ([SourceMemory.refusesSignIn]). A stream the host holds needs no
     * request, so it keeps its place.
     */
    private inner class Places(private val request: PlaybackRequest, private val strict: Boolean) {
        private val mayMove = request.interactiveTap && !request.isPinned
        private val before =
            if (mayMove) {
                unplayed.begin(memory.canonicalTrackKey(request.track), request.excludedProviderIds)
            } else {
                emptyMap()
            }
        private val places = HashMap<Pair<String, String>, Int>()

        /** The place of [candidate] at [tier], which stays the same during the request. */
        fun of(candidate: ProviderCandidate, tier: String): Int = places.getOrPut(candidate.id to tier) {
            when {
                !mayMove || placeOf(candidate.id) == FIRST_PLACE -> FIRST_PLACE
                request.cachedStream(candidate.id, request.track.copy(preferredQuality = tier)) != null -> FIRST_PLACE
                else -> placeOf(candidate.id)
            }
        }

        private fun placeOf(id: String): Int =
            if (!strict && memory.refusesSignIn(id)) UnplayedSong.AT_THE_END else before[id] ?: FIRST_PLACE

        /** Whether a source stands at [place]; known once the sources of the first place were asked. */
        fun taken(place: Int): Boolean = place == FIRST_PLACE || places.containsValue(place)
    }

    /** The failure when the source a song is pinned to was not among those that could be asked. */
    private fun pinnedSourceMissing(pinnedProviderId: String, excludedProviderIds: Set<String>): PluginHostError {
        val displayName = catalog.findById(pinnedProviderId)?.displayName
            ?: registry.listBuiltInProviders().firstOrNull { it.providerId == pinnedProviderId }?.displayName
            ?: pinnedProviderId
        // The caller rules the pinned source out after its stream failed during playback (for
        // example a server error); that is not an answer about whether it has the track.
        val message = if (pinnedProviderId in excludedProviderIds) {
            "$displayName could not play this track"
        } else {
            "$displayName doesn't have this track"
        }
        return PluginHostError.PinnedUnavailable(
            pluginId = pinnedProviderId,
            pluginDisplayName = displayName,
            userMessage = message,
        )
    }

    /** Checks complete local streams in provider order without asking providers to resolve audio. */
    suspend fun resolveCached(
        track: TrackDescriptor,
        pinnedProviderId: String?,
        excludedProviderIds: Set<String>,
        cachedStream: (String, TrackDescriptor) -> StreamResult?,
    ): ResolvedPlayback? {
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.STREAM,
            qualityTier = track.preferredQuality,
            pinnedProviderId = pinnedProviderId,
            excludedProviderIds = excludedProviderIds,
        )
        for (candidate in candidates) {
            if (!isExtensionCandidate(candidate) || (pinnedProviderId == null && memory.isWrongTrack(candidate.id, track))) continue
            val stream = cachedStream(candidate.id, track) ?: continue
            return ResolvedPlayback(
                providerId = candidate.id,
                providerDisplayName = candidate.displayName,
                isBuiltIn = candidate is ProviderCandidate.BuiltIn,
                matchResult = null,
                streamResult = stream,
                streamTier = track.preferredQuality,
                fromPlaybackCache = true,
            )
        }
        return null
    }

    companion object {
        /** The place of a source that is asked in the listener's order. */
        private const val FIRST_PLACE = 0

        /** Tiers that fall back to Lossless when no candidate serves them. */
        private val PREMIUM_TIERS: Set<String> = setOf(PluginContract.Quality.ATMOS, PluginContract.Quality.HIRES)
    }
}
