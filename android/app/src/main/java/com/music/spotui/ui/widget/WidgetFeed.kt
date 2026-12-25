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

package com.music.spotui.ui.widget

import android.content.Context
import android.util.Log
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.stream.Lang
import com.music.spotui.threads.Workers
import java.util.Calendar

/** One titled group of suggestions on a widget. [key] is one of the KEY_ constants in [WidgetFeed]. */
internal data class WidgetSection(val key: String, val title: String, val items: List<WidgetShortcut>)

/**
 * The suggestions the widgets show when nothing is playing, all read from data the app already
 * keeps on the device:
 *
 * - Jump back in: the Home feed's recently played row when it has one, then the Library items
 *   opened most recently, with Liked Songs first.
 * - Picks for this time of day: songs from the listening history that were finished at this
 *   part of the day in recent weeks (see [DjWidgetBridge.picks]), topped up with the songs the
 *   playback cache expects to be played next.
 * - Made For You: the Home feed row of personal mixes.
 * - Library: Liked Songs and the pinned and recently opened Library items.
 *
 * Nothing here makes a network request; the Home feed is saved when the app loads it.
 */
internal object WidgetFeed {
    private const val TAG = "SpotishitWidgets"

    const val KEY_PICKS = "picks"
    const val KEY_MIX = "mix"
    const val KEY_LIBRARY = "library"

    /** Most items kept per row; the widest layout shows six. */
    const val ROW_ITEMS = 8

    /** Picks are worked out again after this long, or when the part of the day changes. */
    private const val PICKS_MAX_AGE_MS = 30L * 60L * 1000L

    /** The greeting's second line with the name of a DJ preset. */
    private const val MIX_LINE = "Tap DJ for a {} mix"

    /** Titles of the Home feed rows that list recently played items. */
    private val JUMP_TITLE = Regex("(?i)jump back|recently played|recents|back in|listen again|continue|your heavy rotation")

    /** Titles of the Home feed rows with the account's personal mixes. */
    private val MIX_TITLE = Regex("(?i)made for|your top mixes|daily mix|mixes for|for you|discover|recommended|your mixes|radio|on repeat|picked for")

    /**
     * Orders the writes of account rows (Home feed rows, Library shortcuts) with their removal
     * when the account data is retired ([forgetAccount]): a writer checks its account, and the
     * removal reads the signed-in account, under this lock.
     */
    private val accountLock = Any()

    /**
     * Writes the account rows in the order they arrive, away from the caller's thread, because
     * the callers (the Home feed and Library screens) may run on the main thread.
     */
    private val writer = Workers.single("spotishit-widget-rows")

    /** Waits until the account row writes queued so far are done; for tests. */
    internal fun awaitWritesForTest() {
        writer.submit {}.get()
    }

    /**
     * Saves the rows of a Home feed the app has just loaded. Called by the API layer on every
     * load, including loads from its cache; the widgets redraw only when the rows changed. The
     * rows are saved, on a background thread, only while the account [accountKey], read with the
     * account data generation [observed], is still signed in, and are stored with that account.
     */
    fun homeLoaded(context: Context, model: HomeFeedModel, accountKey: String, observed: Long) {
        val app = context.applicationContext
        writer.execute {
            runCatching {
                val sections = model.sections.map { section ->
                    section.title to section.items.mapNotNull { shortcut(it) }.take(ROW_ITEMS + 2)
                }.filter { it.second.isNotEmpty() }
                val changed = synchronized(accountLock) {
                    if (!HomeCache.isCurrent(app, accountKey, observed)) return@runCatching
                    if (sections == WidgetState.homeSections(app)) {
                        false
                    } else {
                        WidgetState.saveHomeSections(app, sections, accountKey)
                        true
                    }
                }
                if (changed) SpotishitWidgets.feedChanged(app)
            }.onFailure { Log.w(TAG, "The Home feed could not be saved for the widgets", it) }
        }
    }

    /**
     * Stores the Library shortcuts for the widgets (see [WidgetState.saveLibrary]), on a
     * background thread, only while the account [accountKey] is signed in and the account data
     * generation is still [observed], the one the rows were loaded under.
     */
    fun libraryLoaded(context: Context, entries: List<LibraryEntry>, artists: List<ArtistsModel>, accountKey: String, observed: Long) {
        val app = context.applicationContext
        writer.execute {
            runCatching {
                synchronized(accountLock) {
                    if (!HomeCache.isCurrent(app, accountKey, observed)) return@runCatching
                    WidgetState.saveLibrary(app, entries, artists, accountKey)
                }
            }.onFailure { Log.w(TAG, "The Library could not be saved for the widgets", it) }
        }
    }

    /**
     * Removes the account rows (Home feed rows and Library shortcuts) that were not saved for
     * the account signed in now, and redraws the widgets. The picks, which come from the
     * listening history on this device, and the playing song stay. Called when the account data
     * is retired (sign-in, sign-out); it reads preferences, so it runs on a background thread.
     * Rows the account signed in since has already saved are kept. The stored widget covers are
     * deleted as well (see [WidgetArt.forgetCovers]).
     */
    fun forgetAccount(context: Context) {
        runCatching {
            val removed = synchronized(accountLock) {
                WidgetState.forgetAccountRows(context, HomeCache.accountCacheKey(context))
            }
            // The covers of the previous account's rows and shortcuts go with them.
            WidgetArt.forgetCovers(context)
            if (removed) SpotishitWidgets.feedChanged(context)
        }.onFailure { Log.w(TAG, "The account rows could not be removed from the widgets", it) }
    }

    /** A widget shortcut for a Home feed card, or null when the card cannot be opened. */
    private fun shortcut(item: HomeItem): WidgetShortcut? = when (item) {
        is HomeItem.Playlist -> item.id.takeIf { it.isNotBlank() }?.let {
            // The widget names the kind itself.
            WidgetShortcut(it, WidgetLinks.KIND_PLAYLIST, item.name, item.imageUrl, item.subtitle.removePrefix("Playlist").removePrefix(" • "))
        }
        is HomeItem.Album -> WidgetShortcut("", WidgetLinks.KIND_ALBUM, item.name, item.imageUrl, item.artists)
        is HomeItem.Artist -> WidgetShortcut(item.id, WidgetLinks.KIND_ARTIST, item.name, item.imageUrl)
        HomeItem.LikedSongs -> WidgetRules.likedSongs()
    }

    /** Items to jump back into, best first, without repeats. */
    fun jump(context: Context, limit: Int = ROW_ITEMS): List<WidgetShortcut> {
        val home = WidgetState.homeSections(context)
            .firstOrNull { JUMP_TITLE.containsMatchIn(it.first) }?.second.orEmpty()
        val library = WidgetState.shortcuts(context)
            .filter { it.recent > 0L }
            .sortedByDescending { it.recent }
        val pinned = WidgetState.shortcuts(context).filter { it.pinned }
        return distinct(listOf(WidgetRules.likedSongs()) + home + library + pinned).take(limit)
    }

    /** The Made For You row, or the first other Home row when the feed has no mixes row. */
    fun madeForYou(context: Context): WidgetSection? {
        val sections = WidgetState.homeSections(context)
            .filterNot { JUMP_TITLE.containsMatchIn(it.first) }
        val chosen = sections.firstOrNull { MIX_TITLE.containsMatchIn(it.first) && it.second.size >= 2 }
            ?: sections.firstOrNull { it.second.size >= 3 }
            ?: return null
        return WidgetSection(KEY_MIX, chosen.first.ifBlank { "Made for you" }, chosen.second.take(ROW_ITEMS))
    }

    /** Liked Songs, then the pinned and recent Library items. */
    fun library(context: Context): WidgetSection? {
        val items = WidgetRules.tiles(WidgetState.shortcuts(context), ROW_ITEMS)
        if (items.size < 2) return null
        return WidgetSection(KEY_LIBRARY, "Your library", items)
    }

    /** The stored picks for this time of day, or null when there are fewer than three. */
    fun picks(context: Context): WidgetSection? {
        val (title, items) = WidgetState.picks(context)
        if (items.size < 3) return null
        return WidgetSection(KEY_PICKS, title.ifBlank { "Picked for you" }, items)
    }

    /** The cover rows a widget with [style] shows, in order, with empty rows left out. */
    fun sections(context: Context, style: WidgetStyle): List<WidgetSection> = buildList {
        if (style.picks) picks(context)?.let(::add)
        if (style.madeForYou) madeForYou(context)?.let(::add)
        if (style.library) library(context)?.let(::add)
    }

    /** True when the stored picks are older than half an hour or from another part of the day. */
    fun picksStale(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val at = WidgetState.prefs(context).getLong(WidgetState.KEY_PICKS_AT, 0L)
        return now - at !in 0..PICKS_MAX_AGE_MS || picksOfOtherPart(context, now)
    }

    /** True when the stored picks were worked out for another part of the day. */
    fun picksOfOtherPart(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val at = WidgetState.prefs(context).getLong(WidgetState.KEY_PICKS_AT, 0L)
        return DjWidgetBridge.partName(at) != DjWidgetBridge.partName(now)
    }

    /**
     * Works out the picks for this part of the day and stores them. Reads the history files,
     * so it runs on the widget worker thread. Returns true when the stored picks changed.
     */
    fun refreshPicks(context: Context): Boolean {
        val app = context.applicationContext
        ListeningSignals.initialize(app)
        val now = System.currentTimeMillis()
        val picked = LinkedHashMap<String, WidgetShortcut>()
        fun offer(song: SongsModel?) {
            if (song == null || song.spotifyTrackId.isBlank() || song.title.isBlank()) return
            if (picked.size >= ROW_ITEMS || picked.containsKey(song.spotifyTrackId)) return
            picked[song.spotifyTrackId] = track(song)
        }
        DjWidgetBridge.picks(app, ROW_ITEMS * 2).forEach { offer(ListeningSignals.song(it.trackId)) }
        if (picked.size < ROW_ITEMS) {
            ListeningSignals.predictions(ROW_ITEMS * 3).forEach { offer(ListeningSignals.song(it.trackId)) }
        }
        val title = Lang.format("Your {} picks", Lang.t(DjWidgetBridge.partName(now)))
        val items = picked.values.toList()
        val old = WidgetState.picks(app)
        WidgetState.savePicks(app, title, items)
        return old.first != title || old.second.map { it.id } != items.map { it.id }
    }

    /** The playable songs for the pick ids, in their order, from the listening history. */
    fun songs(context: Context, trackIds: List<String>): List<SongsModel> {
        ListeningSignals.initialize(context.applicationContext)
        return trackIds.mapNotNull { ListeningSignals.song(it) }
    }

    /** A widget shortcut for a song. */
    fun track(song: SongsModel): WidgetShortcut =
        WidgetShortcut(song.spotifyTrackId, WidgetLinks.KIND_TRACK, song.title, song.coverUri, song.singer)

    /**
     * The greeting's second line: what the DJ would play now, or that it is playing. The sentence
     * with the name of a preset is in the listener's language already.
     */
    fun greetingLine(djActive: Boolean, now: Long = System.currentTimeMillis()): String {
        if (djActive) return "Your DJ is choosing the music"
        val preset = DjWidgetBridge.presetForNow(now)
        if (preset == "For you") return "Tap DJ for a mix made for you"
        // The language tables have the presets as the DJ names them, with a capital letter. Only
        // English writes the name in lower case within the sentence.
        val english = Lang.t(MIX_LINE) == MIX_LINE
        return Lang.format(MIX_LINE, if (english) preset.lowercase() else Lang.t(preset))
    }

    /** The hour of [now] in the device's time zone. */
    fun hour(now: Long = System.currentTimeMillis()): Int =
        Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)

    /** Drops repeated items: the same kind and id, or the same kind and name when there is no id. */
    private fun distinct(items: List<WidgetShortcut>): List<WidgetShortcut> =
        items.filter { it.id != WidgetRules.DOWNLOADED_ID && it.id != WidgetRules.CACHED_ID }
            .distinctBy { it.kind + "|" + it.id.ifBlank { it.name.lowercase() } }
}
