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
package com.music.spotui.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.music.spotui.wear.shared.WearProtocol
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** One row of the phone's queue, as the phone publishes it. */
data class QueueEntry(
    val row: Int,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
)

/** The phone's playing song and player state, as last published by the phone. */
data class NowState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val trackId: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    /** The watch's clock time at which [positionMs] was current. */
    val positionAtMs: Long = 0L,
    val playing: Boolean = false,
    /** How fast the position moves while playing: other than 1 for an episode played faster or slower. */
    val speed: Float = 1f,
    val loading: Boolean = false,
    val liked: Boolean = false,
    /** False for a song that cannot be liked, such as a podcast episode; it has no heart. */
    val savable: Boolean = true,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val speaker: String = "phone",
    val row: Int = 0,
    val queue: List<QueueEntry> = emptyList(),
    val coverKey: String = "",
    val accent: Int = 0,
    /** False until the phone has published once. */
    val known: Boolean = false,
    val stamp: Long = 0L,
) {
    /** True when the watch plays the sound. */
    val onWatch: Boolean get() = speaker == "watch"

    /** True while the position moves on the phone: a song that is still loading stands. */
    val moving: Boolean get() = playing && !loading

    /** The position now, counting the time since the phone read it while playing. */
    fun positionNow(nowMs: Long = System.currentTimeMillis()): Long {
        if (!moving || positionAtMs <= 0L) return positionMs
        val moved = positionMs + ((nowMs - positionAtMs) * speed).toLong()
        return if (durationMs > 0L) moved.coerceIn(0L, durationMs) else moved.coerceAtLeast(0L)
    }
}

/**
 * Whether a state with [stamp], the phone's clock when it was published, replaces the one of [held].
 * Two states cross on their way by moments only; one that is much older comes from a phone whose
 * clock was set back.
 */
internal fun supersedes(stamp: Long, held: Long): Boolean = stamp >= held || held - stamp > 60_000L

/**
 * The watch's connection to the Spotishit phone app over the Wear OS Data Layer.
 *
 * It reads the now-playing data item the phone publishes, keeps the cover picture that comes
 * with it, sends commands, and sends requests that the phone answers with a reply message. The
 * data item survives restarts of either app, so the last known song shows at once when the watch
 * app opens. Every value it exposes is a [StateFlow] for the Compose screens and the tile.
 */
object PhoneLink {
    private const val TAG = "SpotishitWear"
    private const val REQUEST_TIMEOUT_MS = 30_000L
    private const val FIRST_READ_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nextId = AtomicLong(System.currentTimeMillis())
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    private val _now = MutableStateFlow(NowState())
    val now: StateFlow<NowState> = _now

    private val _cover = MutableStateFlow<Bitmap?>(null)
    val cover: StateFlow<Bitmap?> = _cover

    /** True while a phone with the Spotishit app is reachable. */
    private val _phoneReachable = MutableStateFlow(true)
    val phoneReachable: StateFlow<Boolean> = _phoneReachable

    /** Completed when the state the phone published last has been read, or could not be. */
    private val firstRead = CompletableDeferred<Unit>()

    @Volatile private var started = false
    @Volatile private var phoneNode: String? = null
    @Volatile private var coverKey = ""

    /** Reads the last published state and follows whether the phone is in reach. Safe to call more than once. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch {
            readLast(app)
            firstRead.complete(Unit)
        }
        Wearable.getCapabilityClient(app).addListener({ info ->
            val node = info.nodes.firstOrNull { it.isNearby } ?: info.nodes.firstOrNull()
            phoneNode = node?.id
            _phoneReachable.value = node != null
        }, WearProtocol.PHONE_CAPABILITY)
    }

    /** The phone's state once it has been read, for a caller in a process that has just started. */
    suspend fun firstState(context: Context): NowState {
        start(context)
        withTimeoutOrNull(FIRST_READ_MS) { firstRead.await() }
        return now.value
    }

    private suspend fun readLast(app: Context) {
        runCatching {
            val items = Wearable.getDataClient(app).getDataItems(
                Uri.Builder().scheme("wear").path(WearProtocol.NOW_PATH).build(),
            ).await()
            try {
                items.forEach { onData(app, it) }
            } finally {
                items.release()
            }
        }.onFailure { Log.w(TAG, "Could not read the last state: ${it.javaClass.simpleName}") }
    }

    /** Looks up the phone again and asks it for a state newer than the one the watch holds. */
    fun refreshPhone(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (!firstState(app).known) readLast(app)
            if (findAgain(app)) send(app, WearProtocol.COMMAND_PATH, WearProtocol.Command.HELLO_HOLDING + now.value.stamp)
        }
    }

    /** Looks the phone up anew, for one that may have gone out of reach or been replaced, and tells whether it is there. */
    suspend fun findAgain(context: Context): Boolean {
        phoneNode = null
        return (findPhone(context.applicationContext) != null).also { _phoneReachable.value = it }
    }

    private suspend fun findPhone(context: Context): String? {
        phoneNode?.let { return it }
        val info = runCatching {
            Wearable.getCapabilityClient(context)
                .getCapability(WearProtocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .await()
        }.getOrNull()
        val node: Node? = info?.nodes?.firstOrNull { it.isNearby } ?: info?.nodes?.firstOrNull()
        phoneNode = node?.id
        return node?.id
    }

    /** The phone's node id, or null when no phone with Spotishit is reachable. */
    suspend fun phone(context: Context): String? = findPhone(context.applicationContext)

    /** Sends a command (see [WearProtocol.Command]) to the phone in the background. */
    fun command(context: Context, text: String) {
        val app = context.applicationContext
        scope.launch {
            if (!send(app, WearProtocol.COMMAND_PATH, text) && findAgain(app)) send(app, WearProtocol.COMMAND_PATH, text)
        }
    }

    /**
     * Sends the request [body] (with its `kind` set) and waits for the phone's reply. Returns null
     * when no phone answers in time.
     */
    suspend fun request(context: Context, body: JSONObject, timeoutMs: Long = REQUEST_TIMEOUT_MS): JSONObject? {
        val app = context.applicationContext
        val id = nextId.incrementAndGet().toString()
        body.put("id", id)
        val reply = CompletableDeferred<JSONObject>()
        waiting[id] = reply
        try {
            val text = body.toString()
            if (!send(app, WearProtocol.REQUEST_PATH, text) && !(findAgain(app) && send(app, WearProtocol.REQUEST_PATH, text))) return null
            return withTimeoutOrNull(timeoutMs) { reply.await() }
        } finally {
            waiting.remove(id)
        }
    }

    private suspend fun send(context: Context, path: String, text: String): Boolean {
        val node = findPhone(context) ?: return false
        return runCatching {
            Wearable.getMessageClient(context).sendMessage(node, path, text.toByteArray(Charsets.UTF_8)).await()
            true
        }.getOrElse {
            Log.w(TAG, "Message to the phone failed: ${it.javaClass.simpleName}")
            false
        }
    }

    /** A message from the phone (called by [PhoneListenerService]). */
    fun onMessage(path: String, data: ByteArray) {
        if (path != WearProtocol.REPLY_PATH) return
        val json = runCatching { JSONObject(String(data, Charsets.UTF_8)) }.getOrNull() ?: return
        waiting[json.optString("id")]?.complete(json)
    }

    /** A changed data item (called by [PhoneListenerService] and at start). */
    fun onData(context: Context, item: DataItem) {
        if (item.uri.path != WearProtocol.NOW_PATH) return
        val map = DataMapItem.fromDataItem(item).dataMap
        val state = parse(map)
        if (!supersedes(state.stamp, _now.value.stamp)) return
        _now.value = state
        val asset = map.getAsset(WearProtocol.Now.COVER)
        if (state.coverKey != coverKey) {
            coverKey = state.coverKey
            if (asset == null) {
                _cover.value = null
            } else {
                val app = context.applicationContext
                scope.launch {
                    val picture = loadCover(app, asset)
                    // Songs can change faster than their covers arrive: only the present one's is shown.
                    if (coverKey != state.coverKey) return@launch
                    _cover.value = picture
                    // The next state of this song brings a cover that could not be read once more.
                    if (picture == null) coverKey = ""
                }
            }
        }
        SpotishitTile.changed(context)
    }

    private suspend fun loadCover(context: Context, asset: Asset): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val response = Wearable.getDataClient(context).getFdForAsset(asset).await()
            response.inputStream.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    internal fun parse(map: DataMap): NowState {
        val queue = ArrayList<QueueEntry>()
        runCatching {
            val rows = JSONArray(map.getString(WearProtocol.Now.QUEUE, "[]"))
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                queue += QueueEntry(
                    row = row.optInt(WearProtocol.QueueRow.ROW),
                    trackId = row.optString(WearProtocol.QueueRow.TRACK_ID),
                    title = row.optString(WearProtocol.QueueRow.TITLE),
                    artist = row.optString(WearProtocol.QueueRow.ARTIST),
                    album = row.optString(WearProtocol.QueueRow.ALBUM),
                    durationMs = row.optLong(WearProtocol.QueueRow.DURATION_MS),
                )
            }
        }
        // The phone's clock and the watch's clock differ; the position is placed on the watch's
        // clock by the time the phone said it was read, which is close enough for a progress ring.
        val positionAt = map.getLong(WearProtocol.Now.POSITION_AT)
        val stamp = map.getLong(WearProtocol.Now.STAMP)
        val receivedAt = System.currentTimeMillis()
        val lag = if (positionAt > 0L && stamp >= positionAt) (stamp - positionAt).coerceAtMost(60_000L) else 0L
        val watchPositionAt = if (positionAt > 0L) receivedAt - lag else 0L
        return NowState(
            title = map.getString(WearProtocol.Now.TITLE, ""),
            artist = map.getString(WearProtocol.Now.ARTIST, ""),
            album = map.getString(WearProtocol.Now.ALBUM, ""),
            trackId = map.getString(WearProtocol.Now.TRACK_ID, ""),
            durationMs = map.getLong(WearProtocol.Now.DURATION_MS),
            positionMs = map.getLong(WearProtocol.Now.POSITION_MS),
            positionAtMs = watchPositionAt,
            playing = map.getBoolean(WearProtocol.Now.PLAYING),
            speed = map.getFloat(WearProtocol.Now.SPEED, 1f),
            loading = map.getBoolean(WearProtocol.Now.LOADING),
            liked = map.getBoolean(WearProtocol.Now.LIKED),
            savable = map.getBoolean(WearProtocol.Now.SAVABLE, true),
            shuffle = map.getBoolean(WearProtocol.Now.SHUFFLE),
            repeat = map.getInt(WearProtocol.Now.REPEAT),
            speaker = map.getString(WearProtocol.Now.SPEAKER, "phone"),
            row = map.getInt(WearProtocol.Now.ROW),
            queue = queue,
            coverKey = map.getString(WearProtocol.Now.COVER_KEY, ""),
            accent = map.getInt(WearProtocol.Now.ACCENT),
            known = true,
            stamp = stamp,
        )
    }

    /** Waits for a Play services task off the main thread. */
    suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            val error = task.exception
            if (task.isSuccessful) continuation.resume(task.result) else continuation.resumeWithException(error ?: IllegalStateException("Task failed"))
        }
    }
}
