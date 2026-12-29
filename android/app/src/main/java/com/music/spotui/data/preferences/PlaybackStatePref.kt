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
import android.content.SharedPreferences
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.TrackRepeat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import org.json.JSONObject

/*
 * The playback session that a fresh app launch restores: the playing track, the queue it
 * came from, the queue position, the source context (for example a playlist) and the
 * shuffle and repeat flags. The session is stored as JSON under `session` in the
 * `PlaybackState` preferences; documents written by older builds kept only a track under
 * `song` and are still read.
 *
 * The queue is kept in its own file under `files/playback-session/` and the preference
 * record names that file, so a track change rewrites only the small record and the queue
 * file is written only when the queue itself changes. Records written by older builds hold
 * the queue inline; they are still read, and are moved to the file layout once in the
 * background. The queue file is complete on disk before the record that names it is
 * committed, and older queue files are removed only after that commit. While shuffle is on, a
 * second small file next to it holds the order before shuffling as rows of that queue.
 *
 * Start-up reads the record and the whole queue in one call on the main thread
 * ([loadLastPlaybackSession]), as earlier builds read the whole record. When the queue file
 * cannot be read, nothing is restored, as with an unreadable record in earlier builds, and the
 * record and the file stay in place: nothing is saved until the listener starts something, so
 * the next start reads them again.
 */
private const val PREF = "PlaybackState"
private const val KEY_SONG = "song"
private const val KEY_SESSION = "session"
private const val QUEUE_DIR = "playback-session"
private const val TAG = "PlaybackSession"
private val QUEUE_NAME = Regex("queue-[a-z0-9-]{1,48}\\.json")

private val playbackJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val queueSerializer = ListSerializer(SongsModel.serializer())

/** Serializes every read-modify-write of the session record and the queue files. */
private val sessionLock = Any()

/**
 * The last queue written to or read from a queue file, held weakly so that an unchanged
 * queue is not written again and a second restore in the same process is not decoded twice.
 */
private class QueueMemo(val file: String, queue: List<SongsModel>) {
    val queue = WeakReference(queue)

    /** The order before shuffling that was last written for [file]. */
    var before = WeakReference<List<SongsModel>>(null)
}

@Volatile
private var queueMemo: QueueMemo? = null

/** Track id of the stored record once known in this process, so a save need not decode it. */
@Volatile
private var storedSongId: Int? = null

/** Url (playback query) of the stored record's track once known in this process. */
@Volatile
private var storedSongUrl: String? = null

/**
 * Forgets what this process remembers about the stored session (the queue held in memory and the
 * stored track), as a newly started process would. For tests.
 */
internal fun resetSessionMemoryForTest() {
    synchronized(sessionLock) {
        queueMemo = null
        storedSongId = null
        storedSongUrl = null
    }
}

/**
 * Called by [saveLastPlayback] after the new queue file is complete and before the record is
 * committed ([STAGE_QUEUE_STORED]), and after the commit before older queue files are removed
 * ([STAGE_COMMITTED]). Tests throw from it to stop a save at that point, as a process kill would.
 */
@Volatile
internal var saveStageForTest: ((String) -> Unit)? = null
internal const val STAGE_QUEUE_STORED = "queue-stored"
internal const val STAGE_COMMITTED = "committed"

/** Set while an inline queue from an older build is being moved to its own file. */
private val migrating = java.util.concurrent.atomic.AtomicBoolean(false)

/**
 * Serialized form of the last playback session. Field names are the stored JSON keys and
 * must stay unchanged.
 */
@Serializable
data class PlaybackSessionRecord(
    val song: SongsModel,
    val queue: List<SongsModel> = emptyList(),
    val songIndex: Int = 0,
    val spotifyContextKind: String? = null,
    val spotifyContextId: String? = null,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    val trackRepeat: TrackRepeat? = null,
    // Name of the file under files/playback-session/ that holds the queue when [queue] is
    // empty. Older builds ignore this key and restore the song alone.
    val queueFile: String? = null,
    val queueSize: Int = 0,
    val inlinePlainOrder: List<SongsModel>? = null,
    // See [QueueDetails]; the order before shuffling has its own file.
    val addedByHand: Int = 0,
    val radio: String? = null,
    val edited: Boolean = false,
    val recommended: Set<Int> = emptySet(),
    val phoneList: PhoneList? = null,
)

/** What a playback session holds about its queue besides the songs and their order. */
data class QueueDetails(
    /** The songs in the order before shuffling, or null while shuffle is off or it is not known. */
    val before: List<SongsModel>? = null,
    /** How many songs after the current one were added by hand. */
    val addedByHand: Int = 0,
    /** Whether the queue goes on with song radio (see [com.music.spotui.di.CurrentSongState.radio]). */
    val radio: String? = null,
    /** True when the queue is no longer in the order of its Spotify context, which then only names it. */
    val edited: Boolean = false,
    /** The ids of the songs that Autoplay added after the end of the list. */
    val recommended: Set<Int> = emptySet(),
    /** See [com.music.spotui.di.CurrentSongState.phoneList]. */
    val phoneList: PhoneList? = null,
)

/** A session read back from storage, with the queue position resolved and the stored position. */
data class RestoredPlaybackSession(
    val song: SongsModel,
    val positionMs: Long,
    val queue: List<SongsModel>,
    val songIndex: Int,
    val spotifyContextKind: String?,
    val spotifyContextId: String?,
    val shuffle: Boolean,
    val trackRepeat: TrackRepeat,
    val details: QueueDetails = QueueDetails(),
)

/**
 * Saves the session and, when the track changed, resets the stored position through
 * [PlaybackPosition]. A track without a title or url is not stored. Returns whether the record
 * was committed.
 */
fun saveLastPlayback(
    context: Context,
    song: SongsModel,
    queue: List<SongsModel> = listOf(song),
    songIndex: Int = 0,
    spotifyContextKind: String? = null,
    spotifyContextId: String? = null,
    shuffle: Boolean = false,
    repeat: Boolean = false,
    trackRepeat: TrackRepeat = if (repeat) TrackRepeat.ON else TrackRepeat.OFF,
    details: QueueDetails = QueueDetails(),
): Boolean {
    if (song.title.isBlank() || song.url.isBlank()) return false
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    synchronized(sessionLock) {
        val previousSongId = storedSongId ?: loadSessionRecord(preferences)?.song?.id
            ?: runCatching {
                preferences.getString(KEY_SONG, null)?.let { JSONObject(it).optInt("id", -1) }
            }.getOrNull()
            ?: -1
        val storedQueue = queue.ifEmpty { listOf(song) }
        val storedIndex = if (songIndex in 0 until storedQueue.size && storedQueue[songIndex].id == song.id) {
            songIndex
        } else {
            storedQueue.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
        }
        // When the queue file cannot be written, the queue is stored inline as before.
        val queueFile = storeQueue(context, storedQueue, details.before)
        if (queueFile != null && details.before != null) {
            try { storeOrder(context, queueFile, storedQueue, details.before) }
            catch (failure: Exception) {
                log("Queue order not written: ${failure.javaClass.simpleName}")
                queueMemo = null
                return false
            }
        }
        val record = PlaybackSessionRecord(
            song = song,
            queue = if (queueFile == null) storedQueue else emptyList(),
            songIndex = storedIndex,
            spotifyContextKind = spotifyContextKind,
            spotifyContextId = spotifyContextId,
            shuffle = shuffle,
            repeat = repeat,
            trackRepeat = trackRepeat,
            queueFile = queueFile,
            queueSize = storedQueue.size,
            inlinePlainOrder = if (queueFile == null) details.before else null,
            addedByHand = details.addedByHand,
            radio = details.radio,
            edited = details.edited,
            recommended = details.recommended,
            phoneList = details.phoneList,
        )
        saveStageForTest?.invoke(STAGE_QUEUE_STORED)
        val editor = preferences.edit()
        editor.putString(KEY_SESSION, playbackJson.encodeToString(record))
        if (previousSongId != song.id) PlaybackPosition.reset(editor)
        if (editor.commit()) {
            storedSongId = song.id
            storedSongUrl = song.url
            saveStageForTest?.invoke(STAGE_COMMITTED)
            removeOtherQueues(context, queueFile)
            return true
        }
        return false
    }
}

/** Stores the playback position of the current track; [PlaybackPosition] ignores non-positive values. */
fun saveLastPosition(context: Context, positionMs: Long) {
    PlaybackPosition.save(context, positionMs)
}

/**
 * Stores [positionMs] as the resume position when [songUrl] is the track of the stored session,
 * and returns whether it was stored. A position reported for a track that is no longer the
 * stored one (the session already moved on to the next track) is dropped, so it can never become
 * the resume position of another track. Takes the session lock; call it off the main thread.
 */
fun saveLastPosition(context: Context, songUrl: String, positionMs: Long): Boolean {
    if (songUrl.isBlank() || positionMs <= 0L) return false
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    synchronized(sessionLock) {
        val stored = storedSongUrl
            ?: loadSessionRecord(preferences)?.song?.url?.also { storedSongUrl = it }
        if (stored != songUrl) {
            log("Resume position not stored: the stored session names another track")
            return false
        }
        PlaybackPosition.save(context, positionMs)
        return true
    }
}

/**
 * The stored session with its whole queue, or null when nothing was saved, the stored document
 * is unreadable or its queue file cannot be read. In the last case the record and the queue file
 * are left as they are. A song that is no longer part of its queue is looked up by id; when it is
 * missing the queue position falls back to the first entry.
 */
fun loadLastPlaybackSession(context: Context): RestoredPlaybackSession? =
    // Read under the session lock, so a save running at the same time cannot replace the record
    // or remove its queue file between the two reads.
    synchronized(sessionLock) { loadLastPlaybackSessionLocked(context) }

private fun loadLastPlaybackSessionLocked(context: Context): RestoredPlaybackSession? {
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    val raw = preferences.getString(KEY_SESSION, null)
    // The record is decoded once; a record that holds its queue inline is moved to the file
    // layout from this decoded copy.
    val record = raw?.let(::decodeSessionRecord)
    if (record != null) {
        storedSongId = record.song.id
        storedSongUrl = record.song.url
        val queue = when {
            record.queue.isNotEmpty() -> {
                // A record from an older build: move its queue to a file once, off this thread.
                if (record.queue.size > 1) migrateInlineQueue(context, raw, record)
                record.queue
            }
            record.queueFile != null -> {
                // One retry covers a read that failed for a passing reason.
                readQueue(context, record.queueFile)?.takeIf { queueMatches(it, record) }
                    ?: readQueue(context, record.queueFile, useMemo = false)?.takeIf { queueMatches(it, record) }
                    ?: run {
                        log("Saved queue not read; nothing is restored and the record and its queue file are kept")
                        return null
                    }
            }
            else -> listOf(record.song)
        }.ifEmpty { listOf(record.song) }
        val restored = restoredFrom(context, preferences, record, queue, record.songIndex)
        log("Session restored at ${restored.positionMs} ms, ${queue.size} queue entries")
        return restored
    }
    return loadLegacySong(context, preferences)
}

/**
 * The stored session as [record] describes it, with [queue] as its queue. The song's row is
 * [songIndex] when that row of [queue] holds the song, otherwise the first row that does, or 0.
 */
private fun restoredFrom(
    context: Context,
    preferences: SharedPreferences,
    record: PlaybackSessionRecord,
    queue: List<SongsModel>,
    songIndex: Int,
): RestoredPlaybackSession {
    val index = if (songIndex in queue.indices && queue[songIndex].id == record.song.id) {
        songIndex
    } else {
        queue.indexOfFirst { it.id == record.song.id }.takeIf { it >= 0 } ?: 0
    }
    return RestoredPlaybackSession(
        song = record.song,
        positionMs = PlaybackPosition.read(context, preferences),
        queue = queue,
        songIndex = index,
        spotifyContextKind = record.spotifyContextKind,
        spotifyContextId = record.spotifyContextId,
        shuffle = record.shuffle,
        trackRepeat = record.trackRepeat ?: if (record.repeat) TrackRepeat.ON else TrackRepeat.OFF,
        details = QueueDetails(
            before = when {
                !record.shuffle -> null
                record.inlinePlainOrder != null -> record.inlinePlainOrder
                record.queueFile != null -> readOrder(context, record.queueFile, queue)
                else -> null
            },
            addedByHand = record.addedByHand,
            radio = record.radio,
            edited = record.edited,
            recommended = record.recommended,
            phoneList = record.phoneList,
        ),
    )
}

/** The track stored by builds that kept only a song under `song`, or null. */
private fun loadLegacySong(context: Context, preferences: SharedPreferences): RestoredPlaybackSession? {
    val legacy = preferences.getString(KEY_SONG, null) ?: return null
    return runCatching {
        val json = JSONObject(legacy)
        val song = SongsModel(
            id = json.optInt("id", -1),
            title = json.optString("title"),
            album = json.optString("album"),
            singer = json.optString("singer"),
            coverUri = json.optString("coverUri"),
            url = json.optString("url"),
            spotifyTrackId = json.optString("spotifyTrackId"),
            explicit = json.optBoolean("explicit", false),
            durationMs = json.optInt("durationMs", 0),
        )
        if (song.title.isBlank() || song.url.isBlank()) {
            null
        } else {
            RestoredPlaybackSession(
                song = song,
                positionMs = PlaybackPosition.read(context, preferences),
                queue = listOf(song),
                songIndex = 0,
                spotifyContextKind = null,
                spotifyContextId = null,
                shuffle = false,
                trackRepeat = TrackRepeat.OFF,
            )
        }
    }.getOrNull()
}

/**
 * Whether a playback session is stored, readable or not. A start that finds nothing restored uses
 * this to tell a first launch (nothing stored) from a stored session that could not be read, which
 * is kept for the next start.
 */
fun hasStoredPlaybackSession(context: Context): Boolean {
    val preferences = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    return preferences.contains(KEY_SESSION) || preferences.contains(KEY_SONG)
}

/** Reads the serialized session; null when absent or when the document cannot be decoded. */
private fun loadSessionRecord(preferences: SharedPreferences): PlaybackSessionRecord? =
    preferences.getString(KEY_SESSION, null)?.let(::decodeSessionRecord)

private fun decodeSessionRecord(raw: String): PlaybackSessionRecord? = runCatching {
    playbackJson.decodeFromString<PlaybackSessionRecord>(raw)
}.getOrNull()

private fun queueDir(context: Context): File = File(context.filesDir, QUEUE_DIR)

/**
 * Writes [queue] to a new queue file and returns its name, or returns the current file's name
 * when it already holds this queue. Returns null when the file cannot be written.
 */
@OptIn(ExperimentalSerializationApi::class)
private fun storeQueue(context: Context, queue: List<SongsModel>, order: List<SongsModel>? = null): String? {
    val dir = queueDir(context)
    queueMemo?.let { memo ->
        val held = memo.queue.get()
        if ((if (order == null) !orderFile(context, memo.file).exists() else memo.before.get() === order && orderFile(context, memo.file).isFile) && held != null && (held === queue || held == queue) && File(dir, memo.file).isFile) return memo.file
    }
    val name = "queue-" + java.lang.Long.toString(System.currentTimeMillis(), 36) + "-" +
        UUID.randomUUID().toString().substring(0, 8) + ".json"
    val target = File(dir, name)
    val temp = File(dir, "$name.tmp")
    return try {
        if (!dir.isDirectory && !dir.mkdirs()) return null
        FileOutputStream(temp).use { file ->
            val out = BufferedOutputStream(file, 64 * 1024)
            playbackJson.encodeToStream(queueSerializer, queue, out)
            out.flush()
            file.fd.sync()
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            return null
        }
        queueMemo = QueueMemo(name, queue)
        name
    } catch (e: Exception) {
        temp.delete()
        log("Queue file not written: ${e.javaClass.simpleName}")
        null
    }
}

/**
 * Whether [queue], read from the record's queue file, belongs to [record]: it has the length the
 * record names (when it names one) and contains the stored track.
 */
private fun queueMatches(queue: List<SongsModel>, record: PlaybackSessionRecord): Boolean =
    (record.queueSize <= 0 || queue.size == record.queueSize) && queue.any { it.id == record.song.id }

/**
 * Reads a queue file named by the stored record; null when it is missing or unreadable. The
 * list held in memory for that file is used unless [useMemo] is false.
 */
@OptIn(ExperimentalSerializationApi::class)
private fun readQueue(context: Context, name: String, useMemo: Boolean = true): List<SongsModel>? {
    if (!QUEUE_NAME.matches(name)) return null
    if (useMemo) queueMemo?.let { memo ->
        if (memo.file == name) memo.queue.get()?.let { return it }
    }
    val file = File(queueDir(context), name)
    return try {
        val queue = BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            playbackJson.decodeFromStream(queueSerializer, input)
        }
        queueMemo = QueueMemo(name, queue)
        queue
    } catch (e: Exception) {
        log("Queue file not read: ${e.javaClass.simpleName}")
        null
    }
}

private fun orderFile(context: Context, queueFile: String): File = File(queueDir(context), "$queueFile.order")

/**
 * Writes the order [before] shuffling for the [queue] stored in [queueFile], as the rows of the
 * queue in that order. Without this file a restart keeps the shuffled order when shuffle is
 * switched off.
 */
@OptIn(ExperimentalSerializationApi::class)
private fun storeOrder(context: Context, queueFile: String, queue: List<SongsModel>, before: List<SongsModel>) {
    val memo = queueMemo?.takeIf { it.file == queueFile }
    if (memo != null && memo.before.get() === before) return
    val rows = HashMap<Int, ArrayDeque<Int>>(queue.size * 2)
    queue.forEachIndexed { row, song -> rows.getOrPut(song.id) { ArrayDeque(1) }.add(row) }
    val order = before.mapNotNull { rows[it.id]?.removeFirstOrNull() }
    val target = orderFile(context, queueFile)
    com.music.spotui.data.AtomicFiles.writeText(target, order.joinToString(" "))
    memo?.before = WeakReference(before)
}

/** The songs of [queue], stored in [queueFile], in the order before shuffling, or null when it is not stored. */
@OptIn(ExperimentalSerializationApi::class)
private fun readOrder(context: Context, queueFile: String, queue: List<SongsModel>): List<SongsModel>? {
    if (!QUEUE_NAME.matches(queueFile)) return null
    val file = orderFile(context, queueFile)
    if (!file.isFile) return null
    return runCatching {
        file.inputStream().buffered().use { input ->
            input.bufferedReader().readText().trim().split(' ').let { tokens ->
                val seen = HashSet<Int>()
                tokens.map { token ->
                    val index = token.toIntOrNull() ?: return@runCatching null
                    if (index !in queue.indices || !seen.add(index)) return@runCatching null
                    queue[index]
                }
            }
        }
    }
        .onFailure { log("Queue order not read: ${it.javaClass.simpleName}") }
        .getOrNull()?.takeIf { it.isNotEmpty() }
}

/** Removes every queue file except [keep] and its order (all of them when [keep] is null), including temporary files. */
private fun removeOtherQueues(context: Context, keep: String?) {
    val files = queueDir(context).listFiles() ?: return
    for (file in files) {
        if (keep == null || file.name != keep && file.name != "$keep.order") file.delete()
    }
}

/**
 * Rewrites a record that still holds its queue inline in the file layout, on a background
 * thread. [record] is [raw] as start-up decoded it, so the record is not decoded a second time.
 * The rewrite happens only while the stored record is still exactly [raw], so a newer session
 * saved in the meantime is never replaced.
 */
private fun migrateInlineQueue(context: Context, raw: String, record: PlaybackSessionRecord) {
    if (!migrating.compareAndSet(false, true)) return
    val app = context.applicationContext ?: context
    Thread({
        runCatching {
            val preferences = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            synchronized(sessionLock) {
                if (preferences.getString(KEY_SESSION, null) != raw) return@runCatching
                if (record.queue.isEmpty()) return@runCatching
                val name = storeQueue(app, record.queue) ?: return@runCatching
                val moved = record.copy(queue = emptyList(), queueFile = name, queueSize = record.queue.size)
                if (preferences.edit().putString(KEY_SESSION, playbackJson.encodeToString(moved)).commit()) {
                    removeOtherQueues(app, name)
                    log("Moved a saved queue of ${record.queue.size} tracks to its own file")
                }
            }
        }
        migrating.set(false)
    }, "spotishit-session-move").apply { isDaemon = true }.start()
}

private fun log(message: String) {
    try {
        Log.i(TAG, message)
    } catch (_: RuntimeException) {
        // android.util.Log is not available in plain JVM tests.
    }
}
