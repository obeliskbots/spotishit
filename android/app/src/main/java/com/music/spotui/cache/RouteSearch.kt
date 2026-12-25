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
package com.music.spotui.cache

import android.content.Context
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DirectPrefetch
import com.music.spotui.stream.PluginRoutes

/**
 * Looks for the source that would serve [song] first and can be cached ahead for work of the
 * priority [work], leaving out the sources in [skip]. Used for one search.
 */
internal class RouteSearch(
    private val context: Context,
    private val song: SongsModel,
    private val work: Tier,
    private val skip: Set<String> = emptySet(),
) {
    /** Why no source was found, for the log. */
    var reason = "no stream source"
        private set

    /** True when [reason] is an ordinary one, which is not logged for every song. */
    val isOrdinary: Boolean get() = reason in ORDINARY_REASONS

    private val tier = PluginRoutes.playbackTier(context)
    private val pin = PluginRoutes.pinFor(context, song)
    private val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
    private val host = PluginRoutes.host()
    private val track by lazy(LazyThreadSafetyMode.NONE) { PluginRoutes.descriptor(song, tier, pinned = false) }
    private val rows by lazy(LazyThreadSafetyMode.NONE) {
        PluginRoutes.sourceRows(context, tier).filter { pinnedId == null || it.providerId == pinnedId }
    }
    private val excluded by lazy(LazyThreadSafetyMode.NONE) {
        PluginRoutes.unplayableExclusions(song) +
            if (pinnedId != null) emptySet() else PluginRoutes.switchedOffFor(context, song)
    }

    /**
     * Speculative work (rows on screen, opened pages, predictions, library and favourites) may
     * start only the first external extension in the order. Any other extension is used only
     * while it already runs, so caching ahead never starts a second extension process; the
     * next song and the queue may start the extension that will serve them.
     */
    private val isSpeculative = work != Tier.NEXT && work != Tier.QUEUE
    private val firstExternalId by lazy(LazyThreadSafetyMode.NONE) {
        rows.firstOrNull { row ->
            row.providerId != ProviderDefaults.DIRECT_ID && !row.isOrpheon && row.providerId !in excluded &&
                !(pinnedId == null && host?.dispatcher?.isKnownUnavailable(row.providerId, track) == true) &&
                host?.dispatcher?.servesNothing(row.providerId, tier) != true
        }?.providerId
    }

    /** What the search does after it looked at one source. */
    private sealed interface Step {
        class Found(val route: PrefetchRoute) : Step

        /** The next source in the order may serve the song. */
        data object Next : Step

        /** The song waits for a tap or a later pass; no source further down is asked for it. */
        data object Stop : Step
    }

    private fun next(why: String): Step {
        reason = why
        return Step.Next
    }

    private fun stop(why: String): Step {
        reason = why
        return Step.Stop
    }

    /** The first source that serves the song now, or null and a [reason]. */
    fun find(): PrefetchRoute? {
        if (!PluginRoutes.streamRouted()) return null
        if (pin is PluginRoutes.Pin.Unrouted) {
            reason = "pinned to an unrouted source"
            return null
        }
        for (row in rows) {
            if (row.providerId in excluded || row.providerId in skip) continue
            val step = when {
                row.providerId == ProviderDefaults.DIRECT_ID -> direct()
                row.isOrpheon -> orpheon(row.providerId)
                else -> external(row.providerId)
            }
            when (step) {
                is Step.Found -> return step.route
                Step.Stop -> return null
                Step.Next -> Unit
            }
        }
        return null
    }

    private fun direct(): Step =
        if (PrefetchPlan.directPriority(work) != null && DirectPrefetch.enabled(context)) {
            Step.Found(PrefetchRoute.Direct(tier, track))
        } else {
            stop("direct-only")
        }

    private fun orpheon(providerId: String): Step {
        val provider = OrpheonRuntime.streamProvider(providerId) ?: return Step.Next
        if (provider.isCatalogMiss(track)) return Step.Next
        // A paused extension is skipped like a song it does not carry, so the next
        // cacheable source in the order is used.
        if (provider.isPaused()) return next("$providerId is paused")
        if (!ExtensionPacing.tryStart(providerId, PrefetchPlan.urgencyOf(work))) return stop(PACED)
        return Step.Found(PrefetchRoute.Orpheon(provider, providerId, tier, track))
    }

    private fun external(providerId: String): Step {
        val host = host ?: return Step.Next
        // A source that the app added itself runs in this process, so nothing has to be started for it.
        val extension = host.catalog.findById(providerId)
        if (extension == null && !PluginRoutes.isAddedSource(providerId)) return Step.Next
        if (pinnedId == null && host.dispatcher.isKnownUnavailable(providerId, track)) return Step.Next
        restReason(host, providerId)?.let { return next(it) }
        val streams = PrefetchRoute.streamsOf(providerId, extension)
        if (isSpeculative && StreamKeeping.failedLately(streams, song.spotifyTrackId)) return next(FAILED)
        if (extension != null && !host.bindingManager.isBound(extension.pluginId)) {
            if (!BackgroundBudget.mayStartExternalForPrefetch(context)) return stop(DEFERRED)
            // A later source that is not running is left for a tap; Direct or a running
            // source further down the order may still take the song.
            if (isSpeculative && providerId != firstExternalId) return next(DEFERRED)
        }
        if (!mayPrepare(providerId, extension)) {
            // While the budget of the accounts is spent, the next source is considered, so
            // Direct can still prepare the song with another account.
            val otherAccounts = providerId == SpotifyAccountPool.SIDIFY_ID && SpotifyAccountPool.spreadPrefetch(context)
            return if (otherAccounts) Step.Next else stop(DEFERRED)
        }
        // This source would play the song, but nothing of its stream can be kept until then.
        if (!StreamKeeping.worthAsking(streams, song.spotifyTrackId)) return stop("not-kept")
        // Songs cached ahead are spaced out per extension, so a long list does not send a
        // burst of requests to one extension's server (see ExtensionPacing).
        if (!ExtensionPacing.tryStart(providerId, PrefetchPlan.urgencyOf(work))) return stop(PACED)
        return Step.Found(PrefetchRoute.External(providerId, tier, track, streams))
    }

    /** Why [providerId] is left alone by background work for now, or null when it is not. */
    private fun restReason(host: PluginHost, providerId: String): String? {
        // A provider that asked for a rate-limit wait gets no speculative work until the
        // wait has passed. Playback skips it meanwhile too, so the next source is the one
        // worth caching.
        val waitMs = host.dispatcher.rateLimitRemainingMs(providerId)
        if (waitMs > 0L) return "$providerId rate limited for ${seconds(waitMs)} s"
        // A provider whose server failed several requests in a row is left alone by
        // background work for a while; the next source is cached instead.
        val heldMs = host.dispatcher.backgroundHoldRemainingMs(providerId)
        if (heldMs > 0L) return "$providerId failing, held for ${seconds(heldMs)} s"
        // So is one that had none of the songs it was asked for lately.
        return if (host.dispatcher.servesNothing(providerId, tier)) "$providerId serves nothing" else null
    }

    private fun seconds(ms: Long): Long = (ms + 999L) / 1000L

    /**
     * Whether the source prepares songs for this work at all.
     *
     * Sidify requests a licence for every track it prepares. Only the next track is prepared
     * ahead by default; the spread setting also allows the queue, the rows on screen and the first
     * rows of an opened page, within the per-account budget of [SpotifyAccountPool].
     *
     * Other extensions backed by a user account (such as NoteBurner) are cached ahead for songs
     * that are likely to be played soon: the queue, the rows on screen and the first rows of an
     * opened page. Predictions, library passes and whole favourites are left out so speculative
     * requests to the account stay bounded.
     */
    private fun mayPrepare(providerId: String, extension: DiscoveredPlugin?): Boolean = when {
        providerId == SpotifyAccountPool.SIDIFY_ID -> work == Tier.NEXT ||
            (work <= Tier.CONTEXT && SpotifyAccountPool.prefetchAllowed(context, providerId))
        extension != null && extension.hostAccounts.isNotEmpty() -> work <= Tier.CONTEXT
        else -> work <= Tier.CONTEXT || work == Tier.LIBRARY
    }

    private companion object {
        const val DEFERRED = "external-deferred"
        const val PACED = "paced"
        const val FAILED = "failed lately"
        val ORDINARY_REASONS = setOf(DEFERRED, "direct-only", PACED, "not-kept", FAILED)
    }
}
