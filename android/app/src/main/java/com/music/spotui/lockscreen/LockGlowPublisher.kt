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

package com.music.spotui.lockscreen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.threads.Workers
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sends the playing song to [LockGlowWallpaperService], in the main process.
 *
 * The song (title, artist, cover and lyric lines) goes into `files/lockglow/track.json` and
 * `cover.jpg` when it changes. The play state and position go out as a package-private broadcast
 * when they change and when the wallpaper asks for them ([LockGlow.ACTION_PULL]), which it does
 * whenever it becomes visible. Nothing is written while the feature is off.
 */
object LockGlowPublisher {
    private const val TAG = "LockGlow"

    /** While the wallpaper shows a playing song it asks for the state this often. */
    const val VISIBLE_SYNC_MS = 10_000L

    /** What the service reports about the current song. */
    data class Song(
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        /** Catalog track ID (22 characters), or empty when the song has none. */
        val trackId: String,
        /** Normalized cover address of the song, matching the key given to [cover]. */
        val cover: String,
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = Workers.single("Spotishit-lockglow")

    private var app: Context? = null
    private var player: (() -> Player?)? = null
    private var song: (() -> Song?)? = null
    private var resendCover: (() -> Unit)? = null
    private var receiver: BroadcastReceiver? = null
    private var owner: Any? = null

    private var writtenKey: String? = null
    private var writtenCover: String? = null
    private var lyricsFor: String? = null
    private var lines = JSONArray()
    private var synced = false
    private var enabledCache: Boolean? = null

    /**
     * Starts publishing for the playback service [service]. [resendCover] asks the service to pass
     * the current cover to [cover] again. Call on the main thread.
     */
    fun attach(service: Context, player: () -> Player?, resendCover: () -> Unit, song: () -> Song?) {
        this.resendCover = resendCover
        val context = service.applicationContext
        app = context
        owner = service
        this.player = player
        this.song = song
        enabledCache = LockGlow.enabled(context)
        if (receiver == null) {
            val pull = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    songChanged()
                    playbackChanged()
                }
            }
            runCatching {
                ContextCompat.registerReceiver(context, pull, IntentFilter(LockGlow.ACTION_PULL), ContextCompat.RECEIVER_NOT_EXPORTED)
                receiver = pull
            }
        }
        songChanged()
        playbackChanged()
    }

    /** Stops publishing when [service] is destroyed; the wallpaper then shows the user's picture. */
    fun detach(service: Any) {
        if (owner !== service) return
        val context = app
        if (context != null && enabled()) send(context, playing = false, position = 0L, speed = 1f)
        receiver?.let { r -> context?.let { runCatching { it.unregisterReceiver(r) } } }
        receiver = null
        player = null
        song = null
        resendCover = null
        owner = null
    }

    /** Re-reads the setting and republishes everything (after Settings changed something). */
    fun refresh(context: Context) {
        enabledCache = LockGlow.enabled(context)
        writtenKey = null
        writtenCover = null
        lyricsFor = null
        lines = JSONArray()
        synced = false
        if (app != null) {
            main.post {
                songChanged()
                playbackChanged()
                resendCover?.invoke()
            }
        }
    }

    private fun enabled(): Boolean = enabledCache ?: app?.let { LockGlow.enabled(it) } ?: false

    /** The song may have changed: writes its file and asks for its lyrics. Main thread. */
    fun songChanged() {
        val context = app ?: return
        if (!enabled()) return
        val current = song?.invoke() ?: return
        if (current.title.isBlank()) return
        if (!LockGlow.lyrics(context)) {
            if (lyricsFor != null) {
                lyricsFor = null
                lines = JSONArray()
                synced = false
            }
        } else if (current.key != lyricsFor) {
            lyricsFor = current.key
            lines = JSONArray()
            synced = false
            loadLyrics(context, current)
        }
        if (current.key != writtenKey) {
            writtenKey = current.key
            // Picks up a timing change made on the lyrics screen since the last song.
            io.execute { LockGlow.writeConfig(context) }
            writeTrack(context, current)
        }
    }

    /**
     * Better lyrics were stored for the playing song: asks for them again, keeping the lines
     * already shown until the answer arrives. Main thread.
     */
    fun lyricsStored() {
        val context = app ?: return
        if (!enabled() || !LockGlow.lyrics(context)) return
        val current = song?.invoke() ?: return
        if (current.title.isBlank() || current.key != lyricsFor) return
        loadLyrics(context, current)
    }

    /** The play state or position may have changed: sends both. Main thread. */
    fun playbackChanged() {
        val context = app ?: return
        if (!enabled()) return
        val current = player?.invoke()
        val playing = runCatching { current?.isPlaying == true }.getOrDefault(false)
        val position = runCatching { current?.currentPosition ?: 0L }.getOrDefault(0L)
        val speed = runCatching { current?.playbackParameters?.speed ?: 1f }.getOrDefault(1f)
        send(context, playing, position, speed)
    }

    private fun send(context: Context, playing: Boolean, position: Long, speed: Float) {
        runCatching {
            context.sendBroadcast(
                Intent(LockGlow.ACTION_STATE)
                    .setPackage(context.packageName)
                    .putExtra(LockGlow.EXTRA_PLAYING, playing)
                    .putExtra(LockGlow.EXTRA_POSITION, position)
                    .putExtra(LockGlow.EXTRA_AT, SystemClock.elapsedRealtime())
                    .putExtra(LockGlow.EXTRA_SPEED, speed),
            )
        }
    }

    /** The decoded session cover of [key] is ready; the wallpaper uses the same image. */
    fun cover(context: Context, key: String, bytes: ByteArray?) {
        if (bytes == null || bytes.isEmpty()) return
        main.post {
            if (!enabled() || writtenCover == key) return@post
            writtenCover = key
            val folder = LockGlow.folder(context)
            io.execute {
                runCatching {
                    val temp = File(folder, LockGlow.COVER_FILE + ".tmp")
                    temp.writeBytes(bytes)
                    val target = File(folder, LockGlow.COVER_FILE)
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                }
                main.post {
                    song?.invoke()?.let { writeTrack(context, it) }
                }
            }
        }
    }

    /**
     * Loads the song's lyrics through [SpicyData], the same source and cache the lyrics screen
     * uses, keyed by the song's catalog ID and catalog length so the timing belongs to this exact
     * recording. The callback can run twice: first with a saved copy, then with a newer one.
     */
    private fun loadLyrics(context: Context, current: Song) {
        val track = if (current.trackId.isNotBlank()) "spotify:track:${current.trackId}" else ""
        runCatching {
            SpicyData.request(context, track, current.title, current.artist, current.album, current.durationMs) { data, _, _ ->
                if (lyricsFor != current.key) return@request
                // The listener's timing for this song, set on its lyrics screen, applies here too.
                val songOffset = LyricsTrackOffsets.get(context, LyricsTrackOffsets.song(track, current.title, current.artist)).toLong()
                val shown = if (songOffset == 0L || data == null) data
                else runCatching { com.music.spotui.lyrics.LyricsTiming.shifted(data, songOffset) }.getOrDefault(data)
                val parsed = shown?.let { runCatching { linesOf(it) }.getOrNull() }
                if (parsed == null || parsed.length() == 0) return@request
                lines = parsed
                synced = true
                writeTrack(context, current)
            }
        }.onFailure { Log.w(TAG, "lyrics not requested: ${it.javaClass.simpleName}") }
    }

    /**
     * Converts lyrics data to the compact form the wallpaper reads: one array per line with its
     * start and end in ms, its text, and its timed words as `[from, to, start, end]` (character
     * range and times). Lines without times (unsynced lyrics) give an empty result.
     */
    private fun linesOf(data: JSONObject): JSONArray {
        val result = JSONArray()
        val source = data.optJSONArray("lines") ?: return result
        if (data.optString("mode") == "Static") return result
        for (index in 0 until source.length()) {
            val line = source.optJSONObject(index) ?: continue
            val start = line.optLong("start", -1L)
            if (start < 0L) return JSONArray()
            val text = line.optString("text").trim()
            if (text.isEmpty()) continue
            val words = JSONArray()
            val timed = line.optJSONArray("words")
            if (timed != null) {
                for (w in 0 until timed.length()) {
                    val word = timed.optJSONObject(w) ?: continue
                    words.put(JSONArray().put(word.optInt("from")).put(word.optInt("to")).put(word.optLong("start")).put(word.optLong("end")))
                }
            }
            result.put(JSONArray().put(start).put(maxOf(start, line.optLong("end", start))).put(text).put(words))
        }
        return result
    }

    private fun writeTrack(context: Context, current: Song) {
        val showLyrics = LockGlow.lyrics(context)
        val json = JSONObject()
            .put("key", current.key)
            .put("title", current.title)
            .put("artist", current.artist)
            .put("cover", writtenCover ?: "")
            .put("want", current.cover)
            .put("lyrics", showLyrics)
            .put("synced", synced)
            .put("lines", if (showLyrics && synced) lines else JSONArray())
        val folder = LockGlow.folder(context)
        io.execute {
            runCatching {
                val temp = File(folder, LockGlow.TRACK_FILE + ".tmp")
                temp.writeText(json.toString(), Charsets.UTF_8)
                val target = File(folder, LockGlow.TRACK_FILE)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }
            LockGlow.notifyWallpaper(context)
        }
    }
}
