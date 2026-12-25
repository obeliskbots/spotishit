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

package com.music.spotui.playcount

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.threads.Workers
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * The saved state of Spotify Catchup: the plays waiting to be sent, the listen in progress (so a
 * listen survives the end of the process), the plays sent recently and running totals.
 *
 * It lives in one small JSON file in the app's private files, replaced atomically on every
 * change, so the file is always either the old or the new state and never a mix. The state in
 * memory is changed on the main thread only; the file is written on a background thread in the
 * order of the changes.
 */
class CatchupStore internal constructor(private val disk: Disk) {
    internal constructor(context: Context) : this(PrivateFiles(context))

    /** Where the state is kept. */
    internal interface Disk {
        /** The text saved as [name], or null when there is none or it cannot be read. */
        fun read(name: String): String?

        /** Saves [text] as [name], or removes it when null, after everything saved before. */
        fun write(name: String, text: String?)

        /** Waits until everything is saved, at most [timeoutMs]. */
        fun flush(timeoutMs: Long)
    }

    /** A play Spotify missed, waiting to be sent. */
    data class Entry(
        val id: String,
        val key: String,
        val owner: String,
        val trackId: String,
        val title: String,
        val artist: String,
        val cover: String,
        val startedAt: Long,
        val durationMs: Long,
        val segments: List<CatchupRules.Segment>,
        val reason: String,
        val attempts: Int = 0,
        /** True while a replay of it runs (or ran when the process ended). */
        val replaying: Boolean = false,
        /** How long the page played it during the current or last replay. */
        val replayedMs: Long = 0L,
        /** Whether the page played it at all during the current or last replay. */
        val landed: Boolean = false,
        /** Wall time of the last replay try, or 0. */
        val triedAt: Long = 0L,
    ) {
        val listenedMs: Long get() = CatchupRules.listenedMs(segments)
        val uri: String get() = "spotify:track:$trackId"
    }

    /** The listen being heard now, saved so that it is not lost when the process ends. */
    data class Draft(
        val entry: Entry,
        val lastPositionMs: Long,
        val pageMs: Long,
        val excluded: Boolean,
        val savedAt: Long,
        /** Time of the listen while the hidden page was still starting the song. */
        val startingMs: Long = 0L,
    )

    /** A play that Catchup finished with. */
    data class Done(
        val id: String,
        val trackId: String,
        val title: String,
        val artist: String,
        val cover: String,
        val listenedMs: Long,
        val sentMs: Long,
        val doneAt: Long,
        /** "sent", "partial" (stopped after Spotify had it) or "unavailable" (could not be played). */
        val outcome: String,
    )

    /** Everything the store holds besides the listen in progress ([draft]). */
    data class State(
        val pending: List<Entry> = emptyList(),
        val recent: List<Done> = emptyList(),
        /** Keys of listens already queued or finished, to refuse the same listen twice. */
        val keys: List<String> = emptyList(),
        val sentCount: Int = 0,
        val sentMs: Long = 0L,
        /** Whether the listener has been told once that Catchup saved a play. */
        val introduced: Boolean = false,
    )

    var state: State = read()
        private set

    /**
     * The listen in progress, kept in its own small file so that saving it every few seconds
     * never rewrites the list of waiting plays.
     */
    var draft: Draft? = readDraft()
        private set

    /** Replaces the state with [change] of it and saves it. Main thread. */
    fun update(change: (State) -> State) {
        val next = change(state)
        if (next == state) return
        state = next
        disk.write(STATE_FILE, encode(next).toString())
    }

    /**
     * Saves [value] as the listen in progress, or removes it when null. Main thread. Written after
     * any earlier [update], so a listen that was just queued is on disk before its draft goes.
     */
    fun saveDraft(value: Draft?) {
        if (value == draft) return
        draft = value
        disk.write(DRAFT_FILE, value?.let { draftJson(it).toString() })
    }

    /** Saves the current state now and waits for the file to be written, at most [timeoutMs]. */
    fun flush(timeoutMs: Long = 1_000L) = disk.flush(timeoutMs)

    private fun read(): State = runCatching { disk.read(STATE_FILE)?.let { decode(JSONObject(it)) } }
        .onFailure { Log.w(TAG, "catch-up state unreadable; starting empty", it) }.getOrNull() ?: State()

    private fun readDraft(): Draft? = runCatching { disk.read(DRAFT_FILE)?.let { draftOf(JSONObject(it)) } }.getOrNull()

    /** The app's private files. */
    private class PrivateFiles(context: Context) : Disk {
        private val folder = File(context.filesDir, "spotify_catchup")
        private val writer = Workers.single("SpotishitCatchupStore")

        private fun file(name: String) = AtomicFile(File(folder, name))

        // After a write that was cut off only the backup may be there, which AtomicFile finds itself.
        override fun read(name: String): String? = try {
            String(file(name).readFully(), Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            null
        }

        override fun write(name: String, text: String?) = writer.execute {
            if (text == null) runCatching { file(name).delete() } else write(file(name), text)
        }

        override fun flush(timeoutMs: Long) {
            runCatching { writer.submit {}.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }

        private fun write(target: AtomicFile, text: String) {
            folder.mkdirs()
            var stream: java.io.FileOutputStream? = null
            try {
                stream = target.startWrite()
                stream.write(text.toByteArray(Charsets.UTF_8))
                target.finishWrite(stream)
            } catch (error: Throwable) {
                if (stream != null) target.failWrite(stream)
                Log.w(TAG, "catch-up state not saved", error)
            }
        }
    }

    companion object {
        private const val TAG = "SpotishitCatchup"
        private const val STATE_FILE = "state.json"
        private const val DRAFT_FILE = "listen.json"
        private const val VERSION = 1
        private const val MAX_RECENT = 60
        private const val MAX_KEYS = 3_000

        fun encode(state: State): JSONObject = JSONObject()
            .put("v", VERSION)
            .put("pending", JSONArray().apply { state.pending.forEach { put(entry(it)) } })
            .put("recent", JSONArray().apply { state.recent.takeLast(MAX_RECENT).forEach { put(done(it)) } })
            .put("keys", JSONArray().apply { state.keys.takeLast(MAX_KEYS).forEach { put(it) } })
            .put("sentCount", state.sentCount)
            .put("sentMs", state.sentMs)
            .put("introduced", state.introduced)

        fun decode(root: JSONObject): State {
            val pending = root.optJSONArray("pending")?.let { list ->
                (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::entryOf) }
            }.orEmpty()
            val recent = root.optJSONArray("recent")?.let { list ->
                (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::doneOf) }
            }.orEmpty()
            val keys = root.optJSONArray("keys")?.let { list ->
                (0 until list.length()).mapNotNull { list.optString(it).takeIf(String::isNotEmpty) }
            }.orEmpty()
            return State(
                pending = pending,
                recent = recent,
                keys = keys,
                sentCount = root.optInt("sentCount"),
                sentMs = root.optLong("sentMs"),
                introduced = root.optBoolean("introduced"),
            )
        }

        fun draftJson(draft: Draft): JSONObject = entry(draft.entry)
            .put("lastPositionMs", draft.lastPositionMs)
            .put("pageMs", draft.pageMs)
            .put("excluded", draft.excluded)
            .put("savedAt", draft.savedAt)
            .put("startingMs", draft.startingMs)

        fun draftOf(json: JSONObject): Draft? = entryOf(json)?.let { entry ->
            Draft(
                entry = entry,
                lastPositionMs = json.optLong("lastPositionMs"),
                pageMs = json.optLong("pageMs"),
                excluded = json.optBoolean("excluded"),
                savedAt = json.optLong("savedAt"),
                startingMs = json.optLong("startingMs"),
            )
        }

        private fun entry(entry: Entry): JSONObject = JSONObject()
            .put("id", entry.id)
            .put("key", entry.key)
            .put("owner", entry.owner)
            .put("track", entry.trackId)
            .put("title", entry.title)
            .put("artist", entry.artist)
            .put("cover", entry.cover)
            .put("startedAt", entry.startedAt)
            .put("durationMs", entry.durationMs)
            .put("segments", JSONArray().apply {
                entry.segments.forEach { put(JSONArray().put(it.startMs).put(it.endMs)) }
            })
            .put("reason", entry.reason)
            .put("attempts", entry.attempts)
            .put("replaying", entry.replaying)
            .put("replayedMs", entry.replayedMs)
            .put("landed", entry.landed)
            .put("triedAt", entry.triedAt)

        private fun entryOf(json: JSONObject): Entry? {
            val id = json.optString("id")
            val track = json.optString("track")
            if (id.isEmpty() || track.isEmpty()) return null
            val parts = json.optJSONArray("segments")
            val segments = if (parts == null) emptyList() else (0 until parts.length()).mapNotNull { index ->
                val pair = parts.optJSONArray(index) ?: return@mapNotNull null
                CatchupRules.Segment(pair.optLong(0), pair.optLong(1))
            }
            return Entry(
                id = id,
                key = json.optString("key"),
                owner = json.optString("owner"),
                trackId = track,
                title = json.optString("title"),
                artist = json.optString("artist"),
                cover = json.optString("cover"),
                startedAt = json.optLong("startedAt"),
                durationMs = json.optLong("durationMs"),
                segments = segments,
                reason = json.optString("reason"),
                attempts = json.optInt("attempts"),
                replaying = json.optBoolean("replaying"),
                replayedMs = json.optLong("replayedMs"),
                landed = json.optBoolean("landed"),
                triedAt = json.optLong("triedAt"),
            )
        }

        private fun done(done: Done): JSONObject = JSONObject()
            .put("id", done.id)
            .put("track", done.trackId)
            .put("title", done.title)
            .put("artist", done.artist)
            .put("cover", done.cover)
            .put("listenedMs", done.listenedMs)
            .put("sentMs", done.sentMs)
            .put("doneAt", done.doneAt)
            .put("outcome", done.outcome)

        private fun doneOf(json: JSONObject): Done? {
            val id = json.optString("id")
            if (id.isEmpty()) return null
            return Done(
                id = id,
                trackId = json.optString("track"),
                title = json.optString("title"),
                artist = json.optString("artist"),
                cover = json.optString("cover"),
                listenedMs = json.optLong("listenedMs"),
                sentMs = json.optLong("sentMs"),
                doneAt = json.optLong("doneAt"),
                outcome = json.optString("outcome"),
            )
        }

        /** Adds [key] to [keys], keeping the newest [MAX_KEYS]. */
        fun withKey(keys: List<String>, key: String): List<String> =
            if (key in keys) keys else (keys + key).takeLast(MAX_KEYS)

        /** Adds [done] to [recent], keeping the newest [MAX_RECENT]. */
        fun withRecent(recent: List<Done>, done: Done): List<Done> = (recent + done).takeLast(MAX_RECENT)
    }
}
