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

import com.music.spotui.data.entity.SongsModel
import java.lang.ref.WeakReference

/**
 * The songs the player can look up by playback query (url) or Spotify track id, with a bounded
 * memory footprint:
 *
 *  - the active queue and the queue before it are indexed as a whole, so every queued song is
 *    always found; the queue before it is let go by [releaseClosedLists] once the song that plays
 *    is in the active queue;
 *  - the last [listLimit] large lists registered by screens (an opened playlist, Liked Songs)
 *    are indexed by reference, so re-registering the same list costs nothing. They are found
 *    for as long as a page holds them, and let go by [releaseClosedLists] after that;
 *  - single songs and small batches are kept in [SongRegistry] tables of the most recently
 *    registered entries.
 *
 * Before, every song registered by any screen stayed in unbounded maps for the life of the
 * process. All methods are thread-safe.
 */
internal class SongLookups(private val listLimit: Int = 3) {

    /** The songs of a list by url and by Spotify track id; later entries win, as with map writes. */
    open class Index(songs: List<SongsModel>) {
        private val all = songs.toTypedArray()
        private val urls = Table { it.url }
        private val spotifyIds = Table { it.spotifyTrackId }

        fun byUrl(url: String): SongsModel? = urls.find(url)

        fun bySpotifyId(id: String): SongsModel? = spotifyIds.find(id)

        fun all(): Sequence<SongsModel> = all.asSequence()

        /**
         * The places of the songs in [all], plus one, by the hash of their [key]; a taken field moves
         * a song to the next free one. A list of 10,000 songs takes a tenth of what a map takes.
         */
        private inner class Table(private val key: (SongsModel) -> String) {
            private val places = IntArray(Integer.highestOneBit(all.size * 4 / 3 + 1) * 2)

            init {
                for ((place, song) in all.withIndex()) if (key(song).isNotBlank()) places[field(key(song))] = place + 1
            }

            fun find(wanted: String): SongsModel? = places[field(wanted)].let { if (it == 0) null else all[it - 1] }

            /** The field that holds the song named [wanted], or the free one where it belongs. */
            private fun field(wanted: String): Int {
                val last = places.size - 1
                var field = wanted.hashCode().let { it xor (it ushr 16) } and last
                while (places[field] != 0 && key(all[places[field] - 1]) != wanted) field = field + 1 and last
                return field
            }
        }
    }

    /** The index of a queue, which it holds. */
    class Indexed(val songs: List<SongsModel>) : Index(songs)

    /** The index of a list that a page holds; it only knows whether the list still exists. */
    private class PageIndex(songs: List<SongsModel>) : Index(songs) {
        private val list = WeakReference(songs)

        fun isOf(songs: List<SongsModel>): Boolean = list.get() === songs

        fun isClosed(): Boolean = list.get() == null
    }

    @Volatile
    private var queue: Indexed? = null
    @Volatile
    private var previousQueue: Indexed? = null
    @Volatile
    private var lists: List<PageIndex> = emptyList()
    private val registries = java.util.concurrent.CopyOnWriteArrayList<SongRegistry<*>>()

    /** Replaces the indexed queue. The previous queue stays findable for now (see [releaseClosedLists]). */
    fun setQueue(songs: List<SongsModel>) {
        val current = queue
        if (current != null && current.songs === songs) return
        val indexed = Indexed(songs)
        synchronized(this) {
            previousQueue = queue
            queue = indexed
        }
        // Entries registered earlier for these songs would shadow the queue's current copies.
        for (registry in registries) registry.forget(indexed)
    }

    /**
     * Re-indexes the active queue after its songs were patched (a cover or a length filled in)
     * without changing which songs it holds; unlike [setQueue], the previous queue is kept.
     */
    fun replaceQueue(songs: List<SongsModel>) {
        val current = queue
        if (current != null && current.songs === songs) return
        val indexed = Indexed(songs)
        synchronized(this) { queue = indexed }
        for (registry in registries) registry.forget(indexed)
    }

    /** Indexes a list shown by a screen; the same list object is indexed only once. */
    fun addList(songs: List<SongsModel>) {
        synchronized(this) {
            val existing = lists.firstOrNull { it.isOf(songs) }
            lists = if (existing != null) {
                listOf(existing) + lists.filter { it !== existing }
            } else {
                (listOf(PageIndex(songs)) + lists).take(listLimit)
            }
        }
    }

    /**
     * Lets go of the songs of lists that no page holds any more, and of the queue before the active
     * one when nothing plays or the active queue holds the song that does, whose url is [playing].
     */
    fun releaseClosedLists(playing: String = "") {
        synchronized(this) {
            lists = lists.filterNot { it.isClosed() }
            if (playing.isEmpty() || queue?.byUrl(playing) != null) previousQueue = null
        }
    }

    fun queueByUrl(url: String): SongsModel? = queue?.byUrl(url) ?: previousQueue?.byUrl(url)

    fun byUrl(url: String): SongsModel? {
        queueByUrl(url)?.let { return it }
        for (list in lists) list.byUrl(url)?.let { return it }
        return null
    }

    fun bySpotifyId(id: String): SongsModel? {
        queue?.bySpotifyId(id)?.let { return it }
        previousQueue?.bySpotifyId(id)?.let { return it }
        for (list in lists) list.bySpotifyId(id)?.let { return it }
        return null
    }

    /** Every indexed song, queue first. */
    fun allSongs(): Sequence<SongsModel> =
        (listOfNotNull(queue, previousQueue) + lists).asSequence().flatMap { it.all() }

    fun queueSize(): Int = queue?.songs?.size ?: 0

    /** These [songs], each as the object the active queue holds when it has an equal one: they then take up memory once. */
    fun asQueued(songs: List<SongsModel>): List<SongsModel> {
        val queue = queue ?: return songs
        return songs.map { song -> queue.bySpotifyId(song.spotifyTrackId)?.takeIf { it == song } ?: song }
    }

    internal fun attach(registry: SongRegistry<*>) {
        registries += registry
    }
}

/**
 * A lookup table whose own entries are limited to the [limit] most recently written; a key that
 * has no entry of its own is answered from the songs indexed in [lookups] through [derive].
 * Entries written with [set] take precedence, so a later update of a song (for example its
 * cover) is returned until the queue is replaced with fresher copies.
 */
internal class SongRegistry<V : Any>(
    private val lookups: SongLookups,
    private val limit: Int = 2_048,
    private val derive: (SongLookups, String) -> V?,
) {
    private val own = object : LinkedHashMap<String, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > limit
    }

    init {
        lookups.attach(this)
    }

    operator fun get(key: String): V? = synchronized(own) { own[key] } ?: derive(lookups, key)

    operator fun set(key: String, value: V) {
        synchronized(own) { own[key] = value }
    }

    fun remove(key: String): V? = synchronized(own) { own.remove(key) }

    /** The table's own values followed by the indexed songs mapped through [derive]. */
    val values: List<V>
        get() {
            val mine = synchronized(own) { own.values.toList() }
            return mine + lookups.allSongs().mapNotNull { derive(lookups, it.url) ?: derive(lookups, it.spotifyTrackId) }
        }

    val ownSize: Int
        get() = synchronized(own) { own.size }

    /** Drops own entries for the songs of [indexed], so the indexed copies are answered. */
    fun forget(indexed: SongLookups.Indexed) {
        synchronized(own) {
            if (own.isEmpty()) return
            for (song in indexed.songs) {
                own.remove(song.url)
                if (song.spotifyTrackId.isNotBlank()) own.remove(song.spotifyTrackId)
            }
        }
    }
}
