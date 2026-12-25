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
package com.music.spotui.stream

import android.content.Context
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderLineup
import com.music.spotui.plugins.SpotishitPlugins

/**
 * The source orders, one per quality and per use (playing or downloading), as the Order tab of
 * the extension store and the Settings quality pages show and change them.
 *
 * Each order is a [ProviderLineup]: any number of sources, Direct and YouTube always among them
 * (they can be moved but not removed), and the other installed sources either in the order or,
 * when the listener removed them, among the sources not in use. The host asks exactly the sources listed here, in this
 * order ([com.music.spotui.plugin.host.registry.ProviderRegistry.getOrderedProviders]); at a
 * Lossless order the lossless sources are listed, and asked, before the others.
 */
internal object QualityOrder {

    /**
     * One source: its provider ID, the name shown, its switch kind (used by the Wi-Fi and mobile
     * data switches), whether it returns lossless audio, whether it is always part of an order
     * ([locked]) and whether it is built into the app.
     */
    class Row(
        @JvmField val providerId: String,
        @JvmField val name: String,
        @JvmField val kind: String,
        @JvmField val lossless: Boolean,
        @JvmField val locked: Boolean,
        @JvmField val builtIn: Boolean,
    )

    /** One order: the sources asked at [tier] ([rows], in order) and the installed sources not in use ([spare]). */
    class Lineup(
        @JvmField val downloads: Boolean,
        @JvmField val tier: String,
        @JvmField val rows: List<Row>,
        @JvmField val spare: List<Row>,
    ) {
        /** True when the lossless sources are listed, and asked, first. */
        val losslessFirst: Boolean get() = losslessTier(tier)
    }

    /**
     * Maps a stored quality value ("LOW", "NORMAL", "HIGH" or "LOSSLESS") to the tier the host
     * dispatches on, as [PluginRoutes.tierFor] does for the saved setting. Unknown values count as High.
     */
    @JvmStatic
    fun tierFor(stored: String?): String {
        val quality = runCatching { StreamQuality.valueOf(stored.orEmpty()) }.getOrDefault(StreamQuality.HIGH)
        return PluginRoutes.tierFor(quality)
    }

    /** True for the tiers at which the host asks lossless sources before the others. */
    @JvmStatic
    fun losslessTier(tier: String): Boolean = ProviderDefaults.isLosslessTier(tier)

    /**
     * The tiers that have an order of their own. Playing has two, because Data saver asks the
     * sources in the order of High (see [ProviderOrderingStore]); downloading has three.
     */
    @JvmStatic
    fun tiers(downloads: Boolean): List<String> =
        if (downloads) {
            listOf(PluginContract.Quality.DATA_SAVER, PluginContract.Quality.HIGH, PluginContract.Quality.LOSSLESS)
        } else {
            listOf(PluginContract.Quality.HIGH, PluginContract.Quality.LOSSLESS)
        }

    /** The order for playing ([downloads] false) or downloading at [tier]. Empty when the plugin host is not running. */
    @JvmStatic
    fun lineup(context: Context, downloads: Boolean, tier: String): Lineup {
        val host = SpotishitPlugins.host ?: return Lineup(downloads, tier, emptyList(), emptyList())
        val capability = capabilityOf(downloads)
        val lineup = host.registry.lineup(capability, tier)
        val candidates = host.registry.lineupCandidates(capability, tier).associateBy { it.id }
        val kinds = if (downloads) emptyMap() else {
            runCatching { PluginRoutes.sourceRows(context, tier) }.getOrDefault(emptyList())
                .associate { it.providerId to it.kind }
        }
        fun row(id: String): Row? {
            val candidate = candidates[id] ?: return null
            return Row(
                providerId = id,
                name = nameOf(candidate),
                kind = kinds[id] ?: PluginRoutes.kindFor(id) ?: id,
                lossless = host.registry.returnsLossless(candidate),
                locked = ProviderLineup.isAlwaysIncluded(id),
                builtIn = id == ProviderDefaults.DIRECT_ID,
            )
        }
        return Lineup(
            downloads = downloads,
            tier = tier,
            rows = arrange(lineup.active.mapNotNull(::row), tier),
            spare = lineup.spare.mapNotNull(::row),
        )
    }

    /** The sources asked at [tier], in order (see [lineup]). */
    @JvmStatic
    fun rows(context: Context, downloads: Boolean, tier: String): List<Row> = lineup(context, downloads, tier).rows

    /** Name of the first source asked at [tier], or null when there is none. */
    @JvmStatic
    fun first(context: Context, downloads: Boolean, tier: String): String? =
        rows(context, downloads, tier).firstOrNull()?.name

    /**
     * Moves the source at [from] to [to] (positions in [Lineup.rows]) and saves the order. At a
     * Lossless order a source cannot move across the line between the lossless sources and the
     * others, since the host asks every lossless source first. Returns false when nothing changed.
     */
    @JvmStatic
    fun move(context: Context, downloads: Boolean, tier: String, from: Int, to: Int): Boolean {
        val current = lineup(context, downloads, tier)
        val ids = current.rows.toMutableList()
        if (from !in ids.indices || to !in ids.indices || from == to) return false
        if (current.losslessFirst && ids[from].lossless != ids[to].lossless) return false
        ids.add(to, ids.removeAt(from))
        return save(current, ids.map { it.providerId })
    }

    /**
     * Saves [ids], the sources of the order of [tier] in a new sequence (after a drag). The list
     * must hold the same sources as the order; at a Lossless order the lossless sources stay first.
     * Returns false when nothing changed.
     */
    @JvmStatic
    fun reorder(context: Context, downloads: Boolean, tier: String, ids: List<String>): Boolean {
        val current = lineup(context, downloads, tier)
        if (ids.toSet() != current.rows.map { it.providerId }.toSet() || ids.size != current.rows.size) return false
        val byId = current.rows.associateBy { it.providerId }
        val ordered = arrange(ids.map { byId.getValue(it) }, tier).map { it.providerId }
        return save(current, ordered)
    }

    /** Takes [providerId] out of the order. Direct and YouTube cannot be removed. Returns false when nothing changed. */
    @JvmStatic
    fun remove(context: Context, downloads: Boolean, tier: String, providerId: String): Boolean {
        if (ProviderLineup.isAlwaysIncluded(providerId)) return false
        val current = lineup(context, downloads, tier)
        if (current.rows.none { it.providerId == providerId }) return false
        return save(current, current.rows.map { it.providerId }.filter { it != providerId })
    }

    /**
     * Adds the unused source [providerId] to the order: after the last lossless source when it
     * returns lossless audio at a Lossless order, else at the end. Returns false when the source
     * cannot serve this quality.
     */
    @JvmStatic
    fun add(context: Context, downloads: Boolean, tier: String, providerId: String): Boolean {
        val current = lineup(context, downloads, tier)
        val joining = current.spare.firstOrNull { it.providerId == providerId } ?: return false
        return save(current, placed(current, current.rows, joining))
    }

    /**
     * True when Direct is asked before the other sources in every order for playing. At a Lossless
     * order that means the sources without lossless audio, since the lossless ones always go first.
     */
    @JvmStatic
    fun directFirst(context: Context): Boolean = tiers(downloads = false).all { tier ->
        val rows = rows(context, false, tier)
        val at = rows.indexOfFirst { it.providerId == ProviderDefaults.DIRECT_ID }
        at >= 0 && at == front(rows, tier)
    }

    /**
     * Moves Direct to the front of the orders for playing (see [directFirst]), or back to the place
     * it had before. When it had none, it goes behind the other sources, before YouTube.
     */
    @JvmStatic
    fun setDirectFirst(context: Context, first: Boolean) {
        val places = Tune.prefs(context)
        for (tier in tiers(downloads = false)) {
            val rows = rows(context, false, tier)
            val from = rows.indexOfFirst { it.providerId == ProviderDefaults.DIRECT_ID }
            if (from < 0) continue
            val front = front(rows, tier)
            val key = DIRECT_PLACE + tier
            if (first) {
                if (from > front) places.edit().putInt(key, from - front).apply()
                move(context, false, tier, from, front)
            } else if (from == front) {
                move(context, false, tier, from, placeBehind(rows, tier, places.getInt(key, rows.size)))
                places.edit().remove(key).apply()
            }
        }
    }

    /** The position for Direct [places] behind the first one it can have, but not behind YouTube, the last resort. */
    internal fun placeBehind(rows: List<Row>, tier: String, places: Int): Int =
        (front(rows, tier) + places).coerceAtMost(rows.indexOfLast { it.providerId != ProviderDefaults.YOUTUBE_ID })

    /** The first position in [rows] that Direct can have at [tier]. */
    internal fun front(rows: List<Row>, tier: String): Int = if (losslessTier(tier)) rows.count { it.lossless } else 0

    /** Start of the key that keeps Direct's place in the order of a tier while Direct is first. */
    private const val DIRECT_PLACE = "direct_place_"

    /** Puts back the recommended order for [tier]: the default sources first, the rest by priority. */
    @JvmStatic
    fun reset(downloads: Boolean, tier: String) {
        val host = SpotishitPlugins.host ?: return
        val capability = capabilityOf(downloads)
        host.orderingStore.resetLineup(capability, tier)
        val available = host.registry.lineupCandidates(capability, tier).map { it.id }
        val fresh = ProviderLineup.arrange(null, ProviderDefaults.seedFor(capability, tier), available)
        host.orderingStore.setLineup(capability, fresh.active, emptyList(), tier)
    }

    /** True when the source of [kind] is asked on Wi-Fi ([wifi]) or on mobile data. */
    @JvmStatic
    fun usedOn(context: Context, wifi: Boolean, kind: String): Boolean = Tune.sourceEnabled(context, wifi, kind)

    /** Switches the source of [kind] on or off for Wi-Fi ([wifi]) or mobile data, for every order. */
    @JvmStatic
    fun setUsedOn(context: Context, wifi: Boolean, kind: String, on: Boolean) {
        val edit = Tune.prefs(context).edit()
        if (on) edit.remove(Tune.sourceKey(wifi, kind)) else edit.putBoolean(Tune.sourceKey(wifi, kind), false)
        edit.apply()
    }

    /** The tier the order screen opens on: the one used on the current network, or by downloads. */
    @JvmStatic
    fun currentTier(context: Context, downloads: Boolean): String =
        if (downloads) PluginRoutes.downloadTier(context) else PluginRoutes.playbackTier(context)

    /**
     * Saves [ids] as the order of [current]. Every installed source that is not in it is kept out
     * from now on, so only a newly installed extension joins on its own, and only while there is room.
     */
    private fun save(current: Lineup, ids: List<String>): Boolean {
        val host = SpotishitPlugins.host ?: return false
        val capability = capabilityOf(current.downloads)
        val before = current.rows.map { it.providerId }
        if (ids == before) return false
        val leftOut = host.orderingStore.getLeftOut(capability, current.tier) +
            current.spare.map { it.providerId } + before.filter { it !in ids }
        host.orderingStore.setLineup(capability, ids, leftOut.filter { it !in ids }, current.tier)
        return true
    }

    /** IDs of [rows] with [joining] added after the last lossless source or at the end (see [add]). */
    private fun placed(current: Lineup, rows: List<Row>, joining: Row): List<String> {
        val ids = rows.map { it.providerId }.toMutableList()
        val at = if (current.losslessFirst && joining.lossless) rows.indexOfLast { it.lossless } + 1 else ids.size
        ids.add(at, joining.providerId)
        return ids
    }

    /** The rows in the order they are asked: lossless sources first at a Lossless order. */
    private fun arrange(rows: List<Row>, tier: String): List<Row> {
        if (!losslessTier(tier)) return rows
        val (lossless, rest) = rows.partition { it.lossless }
        return lossless + rest
    }

    private fun capabilityOf(downloads: Boolean): ProviderCapability =
        if (downloads) ProviderCapability.DOWNLOAD else ProviderCapability.STREAM

    /** The built-in Direct source shows its short name; other sources show their own. */
    private fun nameOf(candidate: ProviderCandidate): String =
        if (candidate.id == ProviderDefaults.DIRECT_ID) "Direct" else candidate.displayName.substringBefore(" (built in)")
}
