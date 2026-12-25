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
package com.music.spotui.preview

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps what the Previews feed learned between sessions, in `files/reel/`: the ranker's state
 * (`state.json`), the regression weights (`model.bin`), the songs already shown (`seen.tsv`) and
 * the songs the listener was about to see (`queue.json`), so the feed resumes where it was left.
 */
class ReelStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "reel")

    /** Everything read back from an earlier session. */
    class Saved(val state: JSONObject?, val model: ByteArray?, val seen: List<String>, val queue: JSONObject?)

    /** A snapshot to write, prepared on the main thread so the files are written without touching the feed. */
    class Snapshot(val state: String, val model: ByteArray, val seen: String, val queue: String)

    /** Reads the saved files. Call it off the main thread. */
    fun read(): Saved {
        dir.mkdirs()
        val state = text("state.json")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val model = File(dir, "model.bin").takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
        val seen = text("seen.tsv")?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val queue = text("queue.json")?.let { runCatching { JSONObject(it) }.getOrNull() }
        return Saved(state, model, seen, queue)
    }

    private fun text(name: String): String? = File(dir, name).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }

    /** Writes [snapshot] in the background; later snapshots wait for earlier ones. */
    fun write(snapshot: Snapshot) {
        scope.launch {
            lock.withLock {
                dir.mkdirs()
                replace("state.json", snapshot.state.toByteArray())
                replace("model.bin", snapshot.model)
                replace("seen.tsv", snapshot.seen.toByteArray())
                replace("queue.json", snapshot.queue.toByteArray())
            }
        }
    }

    private fun replace(name: String, bytes: ByteArray) {
        runCatching {
            val target = File(dir, name)
            val temp = File(dir, "$name.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        }.onFailure { Log.w("SpotishitReel", "could not save $name: ${it.message}") }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val lock = Mutex()

        /** How long a saved queue stays good for resuming. */
        const val QUEUE_KEEP_MS = 18L * 60 * 60 * 1000

        /** The snapshot of [engine] with the feed from [current] on as the resume queue. */
        fun snapshot(engine: ReelEngine, current: Int, now: Long): Snapshot {
            val bytes = ByteArrayOutputStream(140_000)
            DataOutputStream(bytes).use { engine.model.write(it) }
            val upcoming = engine.items.drop(current.coerceAtLeast(0)).take(16)
            val queue = JSONObject().put("savedAt", now).put("items", JSONArray().also { a -> upcoming.forEach { a.put(ReelEngine.itemJson(it)) } })
            return Snapshot(engine.toJson().toString(), bytes.toByteArray(), engine.seenLines().joinToString("\n"), queue.toString())
        }

        /** Restores [saved] into [engine]. Returns the songs to resume with, or an empty list. */
        fun restore(engine: ReelEngine, saved: Saved, now: Long): List<ReelItem> {
            saved.state?.let { runCatching { engine.load(it) } }
            saved.model?.let { bytes -> runCatching { DataInputStream(bytes.inputStream()).use { engine.model.read(it) } } }
            engine.loadSeen(saved.seen)
            val queue = saved.queue ?: return emptyList()
            if (now - queue.optLong("savedAt") !in 0..QUEUE_KEEP_MS) return emptyList()
            val items = queue.optJSONArray("items") ?: return emptyList()
            return (0 until items.length()).mapNotNull { ReelEngine.itemFrom(items.optJSONObject(it)) }
        }
    }
}
