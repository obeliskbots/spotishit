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

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PrefetchHint
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Offers songs that may be played soon to the sources that can prepare them, and remembers which
 * offers were delivered, so the same song is not offered again and again. [completeIdentity] fills
 * in the ISRC and the length of a track.
 */
internal class PrefetchOffers(
    private val registry: ProviderRegistry,
    private val bindingManager: PluginBindingManager,
    private val catalog: PluginCatalog,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig,
    private val scheduler: ExtensionPrefetchScheduler,
    private val rangeBytes: Long,
    private val clockMs: () -> Long,
    private val memory: SourceMemory,
    private val preparations: SongPreparations,
    private val openings: SongOpenings,
    private val timings: SourceTimings?,
    private val completeIdentity: suspend (TrackDescriptor) -> TrackDescriptor,
) {
    /** See [PluginDispatcher.prefetchAllowedForPlugin]. */
    @Volatile
    var allowedForPlugin: (DiscoveredPlugin, String) -> Boolean = { _, _ -> true }

    /** See [PluginDispatcher.opensFromCache]. */
    @Volatile
    var opensFromCache: (pluginId: String, track: TrackDescriptor) -> Boolean = { _, _ -> false }

    /** See [PluginDispatcher.preparedSongRoom]. */
    @Volatile
    var preparedSongRoom: (pluginId: String) -> Int = { Int.MAX_VALUE }

    /** See [PluginDispatcher.prefetchStartsFallbacks]. */
    @Volatile
    var startsFallbacks: Boolean = true

    private val prefetchEpoch = AtomicLong(0L)

    /** The last offer that [cancelAll] ended. */
    @Volatile
    private var endedEpoch = 0L

    /** When an extension was last offered songs that do not play next. */
    private val rowsAt = ConcurrentHashMap<String, Long>()

    /**
     * Prefetch hints already delivered, keyed by the hint's source context and [SourceMemory.trackMissKey]. An
     * extension keeps what it prepared, or its answer that it does not carry the track, so the
     * same track in the same context at the same or a later batch position is not delivered again
     * within [PREFETCH_HINT_REPEAT_MS]. Without this, a song on track repeat sent the same
     * next-row hint at every loop and started the extension's process each time. A track that
     * moves forward in its batch (the queue advanced) or appears in another context is delivered,
     * because extensions read only some contexts and only the first tracks of a batch.
     */
    private val deliveredHints = ConcurrentHashMap<String, DeliveredHint>()

    /** When a hint track was delivered, whether that hint was urgent, and its batch position. */
    private class DeliveredHint(val atMs: Long, val urgent: Boolean, val position: Int)

    /**
     * Dispatches speculative prefetch hints to enabled `CAP_PREFETCH` plugins when device
     * conditions permit. Returns the assigned monotonic epoch, or `null` if skipped by
     * Battery Saver, Data Saver, offline state, or metered network policy. With [pinnedProviderId]
     * the songs are offered to that source only, because the listener chose it for them and no
     * other source ever plays them.
     */
    suspend fun dispatch(
        tracks: List<TrackDescriptor>,
        urgent: Boolean,
        sourceContext: String,
        enrichIdentity: Boolean,
        pinnedProviderId: String? = null,
    ): Long? {
        if (tracks.isEmpty()) return null
        val conditions = deviceConditionsProvider.current()
        if (!conditions.canDispatchPrefetch(urgent)) return null

        val tier = tracks.first().preferredQuality
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.STREAM,
            qualityTier = tier,
            networkType = conditions.networkType,
            pinnedProviderId = pinnedProviderId,
        ).filterNot { memory.servesNothing(it.id, tier) || memory.refusesSignIn(it.id) }
        val notNeeded = notNeeded(candidates, tier)
        val builtIns = candidates
            .filterIsInstance<ProviderCandidate.BuiltIn>()
            .filter { it.id != ProviderDefaults.DIRECT_ID }
            .take(2)
            .filterNot { it.id in notNeeded }
        val plan = scheduler.plan(
            tracks = tracks,
            orderedCandidates = candidates,
            urgent = urgent,
            unmetered = conditions.isConnected && !conditions.isMetered,
        )
        if (plan == null && builtIns.isEmpty()) return null

        // The schedule leaves out a song that it let through a moment ago.
        val nextLeftOut = plan != null && plan.tracks.first() !== tracks.first()
        val epoch = prefetchEpoch.incrementAndGet()
        suspend fun described(track: TrackDescriptor): TrackDescriptor =
            conditions.applyHintsTo(if (enrichIdentity) completeIdentity(track) else track)
        val builtInTracks = if (builtIns.isEmpty()) {
            emptyList()
        } else {
            tracks.filter { it.spotishitTrackId.isNotBlank() }
                .distinctBy { it.spotishitTrackId }
                .take(10)
                .map { described(it) }
        }
        val hint = PrefetchHint(
            tracks = plan?.tracks?.map { described(it) } ?: builtInTracks,
            epoch = epoch,
            urgent = urgent,
            sourceContext = sourceContext,
            extras = conditions.writeHostConfigExtras(Bundle()).apply {
                if (rangeBytes > 0) putLong(PluginContract.ExtraKeys.PREFETCH_RANGE_BYTES, rangeBytes)
            },
        )

        coroutineScope {
            offerToBuiltIns(builtIns, builtInTracks, urgent)
            if (plan != null) offerToExtensions(plan, hint, nextLeftOut, notNeeded, firstExtension(candidates))
        }
        return epoch
    }

    private fun CoroutineScope.offerToBuiltIns(
        builtIns: List<ProviderCandidate.BuiltIn>,
        tracks: List<TrackDescriptor>,
        urgent: Boolean,
    ) {
        for (builtIn in builtIns) {
            val wanted = tracks.filterNot { memory.isKnownUnavailable(builtIn.id, it) }
            if (wanted.isEmpty()) continue
            launch {
                runCatching { builtIn.provider.prefetchHints(wanted, urgent) }
            }
        }
    }

    private fun CoroutineScope.offerToExtensions(
        plan: ExtensionPrefetchScheduler.Plan,
        hint: PrefetchHint,
        nextLeftOut: Boolean,
        notNeeded: Set<String>,
        firstExtension: String?,
    ) {
        for (external in plan.providers) {
            if (isOverdue(plan)) break
            val fallback = external.id != firstExtension
            // A fallback extension that is not running is left alone when the host asks
            // for it ([startsFallbacks]); a tap that needs it starts it. One that is
            // running gets the hint, but the hint does not count as use, so it does not keep
            // the extension's process alive past its idle window.
            val fallbackOnly = fallback && !startsFallbacks
            if (fallbackOnly && !bindingManager.isBound(external.id)) continue
            if (external.id in notNeeded || !allowedForPlugin(external.plugin, hint.sourceContext)) continue
            val next = hint.tracks.first().takeIf { !nextLeftOut && (hint.urgent || hint.sourceContext == PluginDispatcher.QUEUE_NEXT) }
            val wanted = hintFor(external.id, hint, next, fallback) ?: continue
            launch {
                if (!isOverdue(plan)) offer(external, hint, wanted, next, fallbackOnly)
            }
        }
    }

    /** True when a newer offer has replaced [plan]. An urgent offer is delivered either way. */
    private fun isOverdue(plan: ExtensionPrefetchScheduler.Plan): Boolean = !plan.urgent && !scheduler.isCurrent(plan)

    /**
     * Sends [external] the part of [hint] that it wants, except songs that are being requested from
     * it. An extension prepares the first song of a [PluginDispatcher.QUEUE_NEXT] hint to its end,
     * so songs that are sent without the one that plays [next] are sent as rows of the queue.
     */
    private suspend fun offer(
        external: ProviderCandidate.External,
        hint: PrefetchHint,
        wanted: PrefetchHint,
        next: TrackDescriptor?,
        fallbackOnly: Boolean,
    ) {
        // A song that is being requested from the extension needs no hint.
        val songs = wanted.tracks.filter { preparations.beginHint(memory.songKey(external.id, it)) }
        val withoutNext = hint.sourceContext == PluginDispatcher.QUEUE_NEXT && songs.none { it === next }
        val providerHint = wanted.copy(tracks = songs, sourceContext = if (withoutNext) QUEUE else hint.sourceContext)
        for (track in providerHint.tracks) {
            if (hint.urgent || hint.sourceContext == PluginDispatcher.QUEUE_NEXT) {
                openings.whole(external.id, track.spotifyTrackId)
            } else {
                openings.opening(external.id, track.spotifyTrackId)
            }
        }
        val delivered = bindingManager.execute(
            plugin = external.plugin,
            operationName = "prefetchHints",
            timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
            onlyIfBound = fallbackOnly,
            extendsIdle = !fallbackOnly,
        ) { session ->
            val media = session.mediaSource
            // The extension may have taken a while to start.
            if (media != null && providerHint.tracks.isNotEmpty() && hint.epoch > endedEpoch) {
                if (session.discovered.apiVersion >= 2 && session.pluginInfo.apiVersion >= 2) {
                    media.prefetchWithConditions(providerHint, providerHint.extras)
                } else {
                    media.prefetchHints(providerHint)
                }
            }
            PluginHostResult.Success(Unit)
        }
        val arrived = delivered is PluginHostResult.Success
        for (track in providerHint.tracks) preparations.endHint(memory.songKey(external.id, track), arrived)
        if (arrived && hint.epoch > endedEpoch) noteHintDelivered(external.id, hint, providerHint, next)
    }

    /**
     * The sources of [ordered] that prepare songs nobody plays from them: the ones after the first
     * that can be asked now, while the sources before them serve every song
     * ([SourceTimings.isPassedOver]). The first song such a source has to play itself brings its
     * offers back.
     */
    private fun notNeeded(ordered: List<ProviderCandidate>, tier: String): Set<String> {
        val timings = timings ?: return emptySet()
        val first = ordered.firstOrNull(::canBeAsked)
        return ordered.dropWhile { it !== first }.drop(1).map { it.id }
            .filterTo(HashSet()) { timings.isPassedOver(it, ProviderDefaults.isLosslessTier(tier)) }
    }

    /**
     * The extension a song of [ordered] is asked from first. It need not prepare songs itself: an
     * extension after it is a fallback either way, whose prepared songs are played only when this
     * one does not have them.
     */
    private fun firstExtension(ordered: List<ProviderCandidate>): String? =
        ordered.firstOrNull { it is ProviderCandidate.External && canBeAsked(it) }?.id

    private fun canBeAsked(source: ProviderCandidate): Boolean =
        registry.rateLimitRemainingMs(source.id) <= 0L && memory.backgroundHoldRemainingMs(source.id) <= 0L &&
            memory.deathCooldownRemainingMs(source.id) <= 0L

    /**
     * Narrows [hint] to the tracks worth sending to [pluginId], or returns null when none remain.
     * A track is left out when the provider has refused it ([SourceMemory.isKnownUnavailable]), or when the
     * same track was already delivered to the provider within [PREFETCH_HINT_REPEAT_MS] in the
     * same source context, at the same or an earlier batch position and with at least the same
     * urgency. A hint that fails to reach the extension is not recorded, so it is offered again.
     * A [fallback], an extension that is only asked when those before it do not have the song, gets a
     * song that plays next once in any context: the host chooses the source long before the song
     * begins, and each further offer would wake the network for a lookup of its own.
     * When only tracks remain that [opensFromCache] names, the returned hint is empty: it starts
     * the extension and brings it nothing to fetch. An extension that prepares whole songs gets
     * no more of them than it can keep ([preparedSongRoom]), but always the song that plays [next],
     * and another one every [ROW_EVERY_MS]: its files may be whole only because they were played,
     * and one row shows whether it prepares openings.
     */
    private fun hintFor(pluginId: String, hint: PrefetchHint, next: TrackDescriptor?, fallback: Boolean): PrefetchHint? {
        val now = clockMs()
        val kept = hint.tracks.filterIndexed { index, track ->
            val position = index + firstPosition(hint, next)
            if (memory.isKnownUnavailable(pluginId, track)) return@filterIndexed false
            val earlier = deliveredHints[deliveredKey(pluginId, hint.sourceContext, track)]
            val repeated = earlier != null &&
                now - earlier.atMs in 0 until PREFETCH_HINT_REPEAT_MS &&
                position >= earlier.position &&
                (earlier.urgent || !hint.urgent)
            !repeated && !(fallback && offeredAsNext(pluginId, track, now))
        }
        if (kept.isEmpty()) return null
        val fetched = if (hint.urgent) kept else kept.filterNot { opensFromCache(pluginId, it) }
        val always = fetched.any { it === next } || now - (rowsAt[pluginId] ?: 0L) !in 0 until ROW_EVERY_MS
        val wanted = fetched.take(preparedSongRoom(pluginId).coerceAtLeast(if (always) 1 else 0))
        if (wanted.isEmpty() && fetched.isNotEmpty()) return null
        return if (wanted.size == hint.tracks.size) hint else hint.copy(tracks = wanted)
    }

    /** The position of the first song of [hint]: 0 is the place of the song that plays [next], also when it was left out. */
    private fun firstPosition(hint: PrefetchHint, next: TrackDescriptor?): Int =
        if (hint.sourceContext == PluginDispatcher.QUEUE_NEXT && next == null) 1 else 0

    /** Whether [pluginId] was offered [track] as the very next song a while ago. */
    private fun offeredAsNext(pluginId: String, track: TrackDescriptor, now: Long): Boolean =
        deliveredHints[deliveredKey(pluginId, PluginDispatcher.QUEUE_NEXT, track)]
            ?.let { it.position == 0 && now - it.atMs in 0 until PREFETCH_HINT_REPEAT_MS } == true

    /**
     * Records that [delivered], the part of [hint] that [hintFor] kept, reached [pluginId]. Each
     * track is recorded with its position in [hint].
     */
    private fun noteHintDelivered(pluginId: String, hint: PrefetchHint, delivered: PrefetchHint, next: TrackDescriptor?) {
        val now = clockMs()
        if (delivered.tracks.any { it !== next }) rowsAt[pluginId] = now
        if (deliveredHints.size > MAX_DELIVERED_HINTS) {
            deliveredHints.entries.removeIf { now - it.value.atMs >= PREFETCH_HINT_REPEAT_MS }
        }
        for (track in delivered.tracks) {
            val index = hint.tracks.indexOfFirst { it === track }.takeIf { it >= 0 } ?: continue
            val position = index + firstPosition(hint, next)
            deliveredHints[deliveredKey(pluginId, hint.sourceContext, track)] = DeliveredHint(now, hint.urgent, position)
        }
    }

    private fun deliveredKey(pluginId: String, sourceContext: String, track: TrackDescriptor): String =
        sourceContext + "|" + memory.trackMissKey(pluginId, track, track.preferredQuality)

    /**
     * Ends the preparation of every song offered so far, because nobody can tap one of them now and
     * nothing plays. The songs may be offered again at once when the listener returns. An offer
     * that is still on its way to an extension is not delivered any more.
     */
    suspend fun cancelAll() {
        val last = prefetchEpoch.get()
        endedEpoch = last
        deliveredHints.clear()
        scheduler.forgetOffers()
        cancel(last)
    }

    /**
     * Cancels any active prefetch generation across currently bound `CAP_PREFETCH` plugins.
     */
    suspend fun cancel(epoch: Long) {
        for (plugin in catalog.plugins.value) {
            if (!bindingManager.isBound(plugin.pluginId)) continue
            bindingManager.execute(
                plugin = plugin,
                operationName = "cancelPrefetch",
                timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
                onlyIfBound = true,
                extendsIdle = false,
            ) { session ->
                session.mediaSource?.cancelPrefetch(epoch)
                PluginHostResult.Success(Unit)
            }
        }
    }

    companion object {
        /** How long a delivered prefetch hint is not delivered again to the same provider. */
        const val PREFETCH_HINT_REPEAT_MS: Long = 30 * 60_000L

        /** How often an extension without room for prepared songs is offered one that does not play next. */
        internal const val ROW_EVERY_MS: Long = 15 * 60_000L

        /** The source context of songs that may be played soon, but not next. */
        private const val QUEUE = "queue"
        private const val MAX_DELIVERED_HINTS = 512
    }
}
