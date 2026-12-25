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
package com.music.spotui.podcast

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.di.SongPlayer
import com.music.spotui.queue.QueueTools
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Listening options for podcast episodes: what headset and car buttons do while an episode plays,
 * the order of a show's episodes, and the "New" marks on episodes released since the listener
 * last opened the show. The podcast speed is kept with the other speeds in `SoundFx`.
 *
 * Options are stored on this device in `spotishit_podcast_extras`.
 */
object PodcastExtras {
    private const val PREFS = "spotishit_podcast_extras"
    private const val KEY_HEADSET = "headset_skips"
    private const val KEY_BACK = "skip_back_ms"
    private const val KEY_FORWARD = "skip_forward_ms"
    private const val KEY_UNPLAYED_FIRST = "unplayed_first"
    private const val KEY_NEW_MARKS = "new_marks"
    private const val KEY_CAPTIONS = "show_captions"
    private const val KEY_COMMENTS = "show_comments"
    private const val VISIT_PREFIX = "visit:"

    /** The skip lengths offered in Settings, in milliseconds. */
    @JvmField
    val SKIP_CHOICES = longArrayOf(10_000L, 15_000L, 30_000L)

    /** The default skip length in both directions. */
    const val DEFAULT_SKIP_MS = 15_000L

    /** On a first visit to a show, episodes released this recently count as new. */
    const val FIRST_VISIT_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /** Episodes older than this are never marked new, however long ago the last visit was. */
    const val NEW_LIMIT_MS = 30L * 24 * 60 * 60 * 1000

    /** A visit sooner than this after the previous one does not move the "seen" time forward. */
    private const val VISIT_GAP_MS = 10L * 60 * 1000

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether next and previous on headsets and cars skip within an episode. On by default. */
    @JvmStatic
    fun headsetSkips(context: Context): Boolean = prefs(context).getBoolean(KEY_HEADSET, true)

    @JvmStatic
    fun setHeadsetSkips(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_HEADSET, on).apply()
    }

    /** How far "previous" moves back in an episode. */
    @JvmStatic
    fun skipBackMs(context: Context): Long = choice(prefs(context).getLong(KEY_BACK, DEFAULT_SKIP_MS))

    /** How far "next" moves forward in an episode. */
    @JvmStatic
    fun skipForwardMs(context: Context): Long = choice(prefs(context).getLong(KEY_FORWARD, DEFAULT_SKIP_MS))

    @JvmStatic
    fun setSkipBackMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_BACK, choice(ms)).apply()
    }

    @JvmStatic
    fun setSkipForwardMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_FORWARD, choice(ms)).apply()
    }

    /** A stored skip length, or the default when it is not one of [SKIP_CHOICES]. */
    internal fun choice(ms: Long): Long = if (SKIP_CHOICES.contains(ms)) ms else DEFAULT_SKIP_MS

    /** Whether show pages list unplayed episodes before played ones. Off by default. */
    @JvmStatic
    fun unplayedFirst(context: Context): Boolean = prefs(context).getBoolean(KEY_UNPLAYED_FIRST, false)

    @JvmStatic
    fun setUnplayedFirst(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_UNPLAYED_FIRST, on).apply()
    }

    /** Whether show pages mark episodes released since the last visit as new. On by default. */
    @JvmStatic
    fun newMarks(context: Context): Boolean = prefs(context).getBoolean(KEY_NEW_MARKS, true)

    @JvmStatic
    fun setNewMarks(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_NEW_MARKS, on).apply()
    }

    /**
     * Whether Now Playing shows an episode's read-along transcript in place of the cover when the
     * episode has one. On by default.
     */
    @JvmStatic
    fun showCaptions(context: Context): Boolean = prefs(context).getBoolean(KEY_CAPTIONS, true)

    @JvmStatic
    fun setShowCaptions(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_CAPTIONS, on).apply()
    }

    /** Whether Now Playing shows listener comments under an episode. On by default. */
    @JvmStatic
    fun showComments(context: Context): Boolean = prefs(context).getBoolean(KEY_COMMENTS, true)

    @JvmStatic
    fun setShowComments(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_COMMENTS, on).apply()
    }

    /**
     * Records a visit to [showId] and returns the time of the visit before it (0 for a first
     * visit). Visits within ten minutes of each other count as one, so leaving the page and
     * coming straight back keeps the same episodes marked.
     */
    fun visit(context: Context, showId: String, now: Long = System.currentTimeMillis()): Long {
        if (showId.isBlank()) return 0L
        val p = prefs(context)
        val key = VISIT_PREFIX + showId
        val stored = p.getString(key, null)
        val (previous, last) = parseVisit(stored)
        if (last > 0L && now - last < VISIT_GAP_MS) {
            p.edit().putString(key, "$previous,$now").apply()
            return previous
        }
        p.edit().putString(key, "$last,$now").apply()
        return last
    }

    /** The "previous,last" pair stored for a show. Older single values count as the last visit. */
    internal fun parseVisit(raw: String?): Pair<Long, Long> {
        if (raw.isNullOrBlank()) return 0L to 0L
        val parts = raw.split(',')
        return if (parts.size >= 2) {
            (parts[0].toLongOrNull() ?: 0L) to (parts[1].toLongOrNull() ?: 0L)
        } else {
            0L to (parts[0].toLongOrNull() ?: 0L)
        }
    }

    /**
     * Whether an episode released at [releaseMs] is new: it was released after [previousVisit]
     * (or within the last week on a first visit), is no older than [NEW_LIMIT_MS], and has not
     * been started or played.
     */
    fun isNew(releaseMs: Long, previousVisit: Long, now: Long, heard: Boolean): Boolean {
        if (heard || releaseMs <= 0L || releaseMs > now + 24 * 60 * 60 * 1000L) return false
        if (now - releaseMs > NEW_LIMIT_MS) return false
        return if (previousVisit > 0L) releaseMs > previousVisit else now - releaseMs <= FIRST_VISIT_WINDOW_MS
    }

    /** The release time of an ISO 8601 date or date-time, in milliseconds, or 0 when unknown. */
    fun releaseMs(iso: String): Long {
        if (iso.isBlank()) return 0L
        runCatching { return OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
        return runCatching { LocalDate.parse(iso.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrDefault(0L)
    }

    /**
     * Orders episodes for a show page. With [unplayedFirst], episodes in progress come first, then
     * unplayed ones, then played ones; within each group the original (newest first) order is
     * kept. Without it, the original order is returned.
     *
     * [state] gives 0 for an episode in progress, 1 for unplayed and 2 for played.
     */
    fun <T> order(episodes: List<T>, unplayedFirst: Boolean, state: (T) -> Int): List<T> =
        if (!unplayedFirst) episodes else episodes.sortedBy { state(it) }

    /**
     * Where a skip of [deltaMs] from [positionMs] lands: never before the start, and when the
     * length is known, never closer than one second to the end.
     */
    fun skipTarget(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
        val target = (positionMs + deltaMs).coerceAtLeast(0L)
        return if (durationMs > 0L) target.coerceAtMost((durationMs - 1_000L).coerceAtLeast(0L)) else target
    }

    /** Whether the item playing now is a podcast episode, on this phone or on the device it follows. */
    @JvmStatic
    fun episodePlaying(): Boolean {
        val playing = if (RemoteFollow.active) QueueTools.selectedSong()?.url.orEmpty() else SongPlayer.currentRequest
        return playing.startsWith("episode:")
    }

    /** Whether next and previous should skip within the episode instead of changing items. */
    @JvmStatic
    fun skipsInstead(context: Context): Boolean = episodePlaying() && headsetSkips(context)

    /** Skips forward or back within the playing episode by the chosen length. */
    @JvmStatic
    fun skip(context: Context, forward: Boolean) {
        val delta = if (forward) skipForwardMs(context) else -skipBackMs(context)
        val position = SongPlayer.getCurrentPosition()
        if (position < 0L) return
        SongPlayer.seekTo(skipTarget(position, SongPlayer.getDuration(), delta))
    }
}
