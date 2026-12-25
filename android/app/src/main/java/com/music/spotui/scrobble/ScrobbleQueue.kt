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
package com.music.spotui.scrobble

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.min

/** One listen waiting to be sent to one service. */
data class PendingListen(
    val id: String,
    val service: String,
    val track: ScrobbleTrack,
    val attempts: Int = 0,
    /** Wall-clock milliseconds before which the listen is not sent again. */
    val notBefore: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("service", service)
        .put("artist", track.artist)
        .put("title", track.title)
        .put("album", track.album)
        .put("durationMs", track.durationMs)
        .put("spotifyId", track.spotifyId)
        .put("startedAt", track.startedAt)
        .put("attempts", attempts)
        .put("notBefore", notBefore)

    companion object {
        fun fromJson(json: JSONObject): PendingListen? {
            val service = json.optString("service").takeIf { it.isNotBlank() } ?: return null
            val track = ScrobbleTrack(
                artist = json.optString("artist"),
                title = json.optString("title"),
                album = json.optString("album"),
                durationMs = json.optLong("durationMs"),
                spotifyId = json.optString("spotifyId"),
                startedAt = json.optLong("startedAt"),
            )
            if (!track.usable || track.startedAt <= 0) return null
            return PendingListen(
                id = json.optString("id").ifBlank { UUID.randomUUID().toString() },
                service = service,
                track = track,
                attempts = json.optInt("attempts"),
                notBefore = json.optLong("notBefore"),
            )
        }
    }
}

/**
 * The listens that have not reached their service yet, kept in a JSON file so they survive
 * restarts and periods without a connection.
 *
 * The file is rewritten in full on every change; with at most [MAX_ENTRIES] small entries this
 * stays a few hundred kilobytes at worst. Writes go to a temporary file that is then renamed, so
 * a process that dies mid-write leaves the previous list. All methods are synchronized; callers
 * run them off the main thread.
 */
class ScrobbleQueue(private val file: File) {

    private var entries: MutableList<PendingListen>? = null

    @Synchronized
    fun all(): List<PendingListen> = loaded().toList()

    @Synchronized
    fun count(service: String? = null): Int =
        loaded().count { service == null || it.service == service }

    /** Adds a listen of [track] for every service in [services]. */
    @Synchronized
    fun add(track: ScrobbleTrack, services: Collection<String>) {
        if (services.isEmpty() || !track.usable) return
        val list = loaded()
        services.forEach { list += PendingListen(UUID.randomUUID().toString(), it, track) }
        // The oldest listens give way when the list is full, which only happens after weeks
        // without a working connection or account.
        while (list.size > MAX_ENTRIES) list.removeAt(0)
        save()
    }

    /** Up to [limit] listens for [service] that may be sent at [nowMs], oldest first. */
    @Synchronized
    fun due(service: String, nowMs: Long, limit: Int): List<PendingListen> =
        loaded().asSequence()
            .filter { it.service == service && it.readyAt(nowMs) <= nowMs }
            .sortedBy { it.track.startedAt }
            .take(limit)
            .toList()

    /** The earliest time after [nowMs] any listen of [service] may be sent again, or null when none waits. */
    @Synchronized
    fun nextAttempt(service: String, nowMs: Long): Long? =
        loaded().filter { it.service == service }.minOfOrNull { it.readyAt(nowMs) }

    /** When a listen may be sent. A wait longer than any this queue sets comes from a clock that was set back. */
    private fun PendingListen.readyAt(nowMs: Long): Long = if (notBefore > nowMs + MAX_WAIT_MS) nowMs else notBefore

    /** Removes listens that were accepted or permanently refused. */
    @Synchronized
    fun remove(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val set = ids.toHashSet()
        if (loaded().removeAll { it.id in set }) save()
    }

    /** Removes every listen of [service]. */
    @Synchronized
    fun clear(service: String) {
        if (loaded().removeAll { it.service == service }) save()
    }

    /** Puts [ids] back with one more attempt and the next wait from [backoffMs]. */
    @Synchronized
    fun postpone(ids: Collection<String>, nowMs: Long, minimumWaitMs: Long = 0) {
        if (ids.isEmpty()) return
        val set = ids.toHashSet()
        val list = loaded()
        for (i in list.indices) {
            val entry = list[i]
            if (entry.id !in set) continue
            val attempts = entry.attempts + 1
            val wait = maxOf(backoffMs(attempts), minimumWaitMs).coerceAtMost(MAX_WAIT_MS)
            list[i] = entry.copy(attempts = attempts, notBefore = nowMs + wait)
        }
        save()
    }

    /**
     * Puts every listen of [service] that is due at [nowMs] back, as [postpone] does. The service
     * asked to wait, or did not answer, and says the same to the listens after the ones it was sent.
     */
    @Synchronized
    fun postponeDue(service: String, nowMs: Long, minimumWaitMs: Long = 0) =
        postpone(due(service, nowMs, Int.MAX_VALUE).map { it.id }, nowMs, minimumWaitMs)

    /** Lets every waiting listen be sent at once, for the Send now button. */
    @Synchronized
    fun releaseAll() {
        val list = loaded()
        for (i in list.indices) list[i] = list[i].copy(notBefore = 0)
        save()
    }

    private fun loaded(): MutableList<PendingListen> {
        entries?.let { return it }
        val list = ArrayList<PendingListen>()
        runCatching {
            if (file.exists()) {
                val array = JSONArray(file.readText())
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let(PendingListen::fromJson)?.let(list::add)
                }
            }
        }
        entries = list
        return list
    }

    private fun save() {
        val array = JSONArray()
        loaded().forEach { array.put(it.toJson()) }
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }

    companion object {
        const val MAX_ENTRIES = 5_000

        private const val MAX_WAIT_MS = 24 * 60 * 60_000L

        /** One minute after the first failure, doubling each time, at most six hours. */
        fun backoffMs(attempts: Int): Long {
            if (attempts <= 0) return 0
            val shift = min(attempts - 1, 20)
            return min(60_000L shl shift, 6 * 60 * 60_000L)
        }
    }
}
