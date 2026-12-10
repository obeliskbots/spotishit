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

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Media cache evictor that removes what the user is least likely to play again soon.
 *
 * Each cached song ("resource", one cache key) is split into its intro, the spans that start in
 * the first [introBytes], and its tail, everything after. Keeping an intro is enough for an
 * instant start, so the tail of a song is worth much less per byte than its intro. When the
 * cache grows past its limit, removable units are ranked by value lost per megabyte freed:
 *
 *  - a tail unit is worth `TAIL_SHARE` × the song's value to the power 1.5, so the tails of
 *    favourite songs are kept while those of rarely played songs go first,
 *  - an intro unit is worth the song's full value plus a fixed instant-start bonus,
 *
 * where a song's value is its [valueOf] score (see [ListeningSignals.affinity]) plus a bonus that
 * fades over the hour after the song was last read or written. Units are removed in rank order
 * until the cache is below [LOW_WATER] of the limit, so eviction runs in batches rather than on
 * every write. Removing an intro also removes what is left of its tail. Keys for which
 * [isProtected] is true (the song playing now, the prepared next song and the next songs in the
 * queue) are never removed.
 *
 * The evictor is called by the cache while it holds its lock, so [valueOf] and [isProtected]
 * must not block.
 */
@OptIn(UnstableApi::class)
class SmartCacheEvictor(
    private val limitBytes: () -> Long,
    private val valueOf: (String) -> Double,
    private val isProtected: (String) -> Boolean,
    private val introBytes: Long = PlaybackCache.INTRO_KEEP_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val keepIntro: (String) -> Boolean = { false },
) : CacheEvictor {

    private val spansByKey = HashMap<String, TreeSet<CacheSpan>>()
    private var currentSize = 0L

    /** Bytes held in the media cache, as reported by the cache's span callbacks. */
    @Volatile
    var trackedBytes: Long = 0L
        private set

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evictIfNeeded(cache, length, key)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spansByKey.getOrPut(span.key) { TreeSet() }.add(span)
        currentSize += span.length
        trackedBytes = currentSize
        evictIfNeeded(cache, 0L, span.key)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        val set = spansByKey[span.key]
        if (set != null && set.remove(span)) {
            currentSize -= span.length
            if (set.isEmpty()) spansByKey.remove(span.key)
        }
        trackedBytes = currentSize
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /**
     * Runs eviction now, for example after the limit was lowered. Holds the cache's monitor, the
     * same one [androidx.media3.datasource.cache.SimpleCache] holds when it calls the evictor.
     */
    fun trim(cache: Cache) = synchronized(cache) { evictIfNeeded(cache, 0L, null) }

    private fun evictIfNeeded(cache: Cache, requiredBytes: Long, writingKey: String?) {
        val limit = limitBytes()
        if (currentSize + requiredBytes <= limit) return
        val target = (limit * LOW_WATER).toLong() - requiredBytes
        val now = clockMs()
        val resources = ArrayList<Resource>()
        for ((key, spans) in spansByKey) {
            if (key == writingKey || isProtected(key)) continue
            var intro = 0L
            var tail = 0L
            var lastTouch = 0L
            for (span in spans) {
                if (span.position < introBytes) intro += span.length else tail += span.length
                if (span.lastTouchTimestamp > lastTouch) lastTouch = span.lastTouchTimestamp
            }
            resources += Resource(key, intro, tail, resourceValue(valueOf(key), now - lastTouch), keepIntro(key))
        }
        val units = plan(resources, currentSize - target)
        var freed = 0L
        var removedResources = 0
        var trimmedTails = 0
        for (unit in units) {
            if (currentSize <= target) break
            val spans = spansByKey[unit.key]?.toList() ?: continue
            val victims = if (unit.tail) spans.filter { it.position >= introBytes } else spans
            if (victims.isEmpty()) continue
            for (span in victims) {
                val before = currentSize
                runCatching { cache.removeSpan(span) }
                freed += before - currentSize
            }
            if (unit.tail) trimmedTails++ else removedResources++
        }
        if (freed > 0L) {
            runCatching {
                Log.i(
                    TAG,
                    "evicted ${freed / MB.toLong()} MB (tails=$trimmedTails songs=$removedResources) " +
                        "size=${currentSize / MB.toLong()} MB limit=${limit / MB.toLong()} MB",
                )
            }
        }
    }

    /** One cached song as eviction sees it. */
    internal data class Resource(
        val key: String,
        val introBytes: Long,
        val tailBytes: Long,
        val value: Double,
        val keepIntro: Boolean = false,
    )

    /** A planned removal: the tail of [key] only, or everything left of it. */
    internal data class Victim(val key: String, val tail: Boolean, val bytes: Long, val loss: Double)

    internal companion object {
        private const val TAG = "PlaybackCache"
        const val MB = 1024.0 * 1024.0

        /** Eviction stops once the cache is below this share of its limit. */
        const val LOW_WATER = 0.92

        /** A tail is worth this share of its song's value. */
        const val TAIL_SHARE = 0.3

        /** Extra value of an intro: it turns a cold start into an instant one. */
        const val INTRO_BONUS = 0.25

        /**
         * A song's value: its affinity plus up to 4 points while it was read or written within
         * the last hour, so a song just warmed ahead or just played is not removed at once.
         */
        /**
         * Chooses what to remove to free at least [excessBytes]: removal units ranked by value
         * lost per megabyte freed, cheapest first (see the class description).
         */
        fun plan(resources: List<Resource>, excessBytes: Long): List<Victim> {
            if (excessBytes <= 0L) return emptyList()
            val units = ArrayList<Victim>(resources.size * 2)
            for (r in resources) {
                if (r.tailBytes > 0L) {
                    units += Victim(r.key, tail = true, bytes = r.tailBytes, loss = Math.pow(r.value, 1.5) * TAIL_SHARE)
                }
                if (r.introBytes > 0L || r.tailBytes > 0L) {
                    units += Victim(r.key, tail = false, bytes = r.introBytes + r.tailBytes, loss = r.value + INTRO_BONUS)
                }
            }
            val byKey = resources.associateBy { it.key }
            units.sortWith(compareBy<Victim> { !it.tail && byKey.getValue(it.key).keepIntro }
                .thenBy { it.loss / (it.bytes.toDouble() / MB).coerceAtLeast(0.05) })
            val out = ArrayList<Victim>()
            val tailGone = HashSet<String>()
            val whollyGone = HashSet<String>()
            var freed = 0L
            for (unit in units) {
                if (freed >= excessBytes) break
                if (unit.key in whollyGone) continue
                if (unit.tail) {
                    tailGone += unit.key
                    freed += unit.bytes
                } else {
                    val r = byKey.getValue(unit.key)
                    freed += r.introBytes + if (unit.key in tailGone) 0L else r.tailBytes
                    whollyGone += unit.key
                }
                out += unit
            }
            return out
        }

        fun resourceValue(affinity: Double, sinceTouchMs: Long): Double {
            val freshness = if (sinceTouchMs in 0 until 3_600_000L) 4.0 * (1.0 - sinceTouchMs / 3_600_000.0) else 0.0
            return affinity.coerceAtLeast(0.0) + freshness
        }
    }
}
