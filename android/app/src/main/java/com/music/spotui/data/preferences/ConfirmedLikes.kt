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

package com.music.spotui.data.preferences

import android.content.Context

/**
 * One like change that the Spotify library has confirmed. The entry is kept for a
 * short time so that an older snapshot or page cannot undo the change.
 *
 * [songId] is the local song id used by the liked preference, [trackId] is the
 * Spotify track id, [saved] is the confirmed state and [at] is the time of the
 * confirmation in epoch milliseconds.
 */
data class ConfirmedLike(
    val songId: String,
    val trackId: String,
    val saved: Boolean,
    val at: Long,
)

/**
 * Rules for recently confirmed like changes. The functions are pure so that they
 * can be tested without an Android runtime.
 *
 * A confirmed removal is a tombstone: it hides its song from a snapshot, from a
 * page that was requested before the removal and from the final list until the
 * library lists the song as removed, or until the entry expires. A confirmed
 * addition keeps its song in the liked preference and in the displayed list until
 * the library lists it.
 */
object ConfirmedLikeRules {

    /**
     * How long a confirmed change is kept. A library page request completes in
     * seconds, and the library normally reflects a change within that time. After
     * the entry expires, the removal is also written into the cached snapshot, so
     * the song stays hidden without the entry.
     */
    const val EXPIRY_MS: Long = 5L * 60L * 1000L

    /** Drops the entries that are older than [EXPIRY_MS] at [now], or were noted while the device had a later date. */
    fun live(entries: Map<String, ConfirmedLike>, now: Long): Map<String, ConfirmedLike> =
        entries.filterValues { now - it.at in 0 until EXPIRY_MS }

    /**
     * The song ids whose change the fresh library list already reflects: an
     * addition that the list contains, or a removal that the list no longer contains.
     */
    fun confirmed(entries: Map<String, ConfirmedLike>, freshIds: Set<String>): Set<String> =
        entries.values
            .filter { if (it.saved) it.songId in freshIds else it.songId !in freshIds }
            .map { it.songId }
            .toSet()

    /**
     * Applies the confirmed changes to a fresh library list. Confirmed removals are
     * dropped even when [fresh] still contains them. A confirmed addition that
     * [fresh] lacks is restored from [cached] and placed at the top, because the
     * library lists the newest additions first. Songs that [cached] does not hold
     * cannot be restored.
     */
    fun <T> applyFresh(
        fresh: List<T>,
        cached: List<T>?,
        entries: Map<String, ConfirmedLike>,
        idOf: (T) -> String,
    ): List<T> {
        val removed = entries.values.filterNot { it.saved }.map { it.songId }.toSet()
        val added = entries.values.filter { it.saved }.map { it.songId }.toSet()
        val base = fresh.filterNot { idOf(it) in removed }
        val present = base.mapTo(HashSet()) { idOf(it) }
        val restored = cached.orEmpty()
            .filter { idOf(it) in added && idOf(it) !in present }
            .distinctBy { idOf(it) }
        return restored + base
    }

    /** Removes the songs with a confirmed removal from a cached snapshot, so that an older copy cannot show them. */
    fun <T> applyCached(cached: List<T>, entries: Map<String, ConfirmedLike>, idOf: (T) -> String): List<T> {
        val removed = entries.values.filterNot { it.saved }.map { it.songId }.toSet()
        return cached.filterNot { idOf(it) in removed }
    }

    /** Serialises entries as one line per entry: song id, track id, saved flag (1 or 0) and time. */
    fun encode(entries: Map<String, ConfirmedLike>): String =
        entries.values.joinToString("\n") { entry ->
            listOf(entry.songId, entry.trackId, if (entry.saved) "1" else "0", entry.at.toString())
                .joinToString("\t")
        }

    /** Parses the output of [encode]. Malformed lines are skipped. */
    fun decode(text: String?): Map<String, ConfirmedLike> {
        if (text.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, ConfirmedLike>()
        text.lineSequence().forEach { line ->
            val parts = line.split('\t')
            if (parts.size != 4) return@forEach
            val at = parts[3].toLongOrNull() ?: return@forEach
            if (parts[0].isEmpty() || parts[1].isEmpty()) return@forEach
            if (parts[2] != "0" && parts[2] != "1") return@forEach
            result[parts[0]] = ConfirmedLike(parts[0], parts[1], parts[2] == "1", at)
        }
        return result
    }
}

/**
 * Persistent store of recently confirmed like changes, one list per account key in
 * the `ConfirmedLikes` preference file. The entries survive a restart so that a
 * removal confirmed before the app was closed still hides its song on the next load.
 */
object ConfirmedLikeStore {

    private const val PREFS = "ConfirmedLikes"

    /** The live entries of [account] at [now]. Expired entries are dropped from the store. */
    @Synchronized
    fun load(context: Context, account: String, now: Long): Map<String, ConfirmedLike> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = ConfirmedLikeRules.decode(prefs.getString(account, null))
        val live = ConfirmedLikeRules.live(all, now)
        if (live.size != all.size) write(context, account, live)
        return live
    }

    /** Stores [entry] for [account], replacing any earlier entry of the same song. */
    @Synchronized
    fun record(context: Context, account: String, entry: ConfirmedLike) {
        val current = load(context, account, entry.at).toMutableMap()
        current[entry.songId] = entry
        write(context, account, current)
    }

    /** Stores [entries] for [account] in one write, each replacing any earlier entry of the same song. */
    @Synchronized
    fun recordAll(context: Context, account: String, entries: List<ConfirmedLike>) {
        if (entries.isEmpty()) return
        val current = load(context, account, entries.maxOf { it.at }).toMutableMap()
        for (entry in entries) current[entry.songId] = entry
        write(context, account, current)
    }

    /** Removes the entries of [songIds] for [account], so the library's own list decides their state again. */
    @Synchronized
    fun forget(context: Context, account: String, songIds: Set<String>) {
        if (songIds.isEmpty()) return
        val current = load(context, account, System.currentTimeMillis())
        if (current.keys.none { it in songIds }) return
        write(context, account, current.filterKeys { it !in songIds })
    }

    /** Removes every entry that the fresh library list [freshIds] reflects. */
    @Synchronized
    fun confirm(context: Context, account: String, freshIds: Set<String>) {
        val current = load(context, account, System.currentTimeMillis())
        val done = ConfirmedLikeRules.confirmed(current, freshIds)
        if (done.isEmpty()) return
        write(context, account, current.filterKeys { it !in done })
    }

    private fun write(context: Context, account: String, entries: Map<String, ConfirmedLike>) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (entries.isEmpty()) editor.remove(account) else editor.putString(account, ConfirmedLikeRules.encode(entries))
        editor.apply()
    }
}
