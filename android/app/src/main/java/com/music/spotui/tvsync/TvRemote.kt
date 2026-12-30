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

package com.music.spotui.tvsync

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Remote control of Spotishit TV from the paired phone.
 *
 * The TV's pairing server hands authenticated, decrypted command objects to [handle]. Playback
 * commands run on the main thread, where the player lives. Queue-level commands (next, previous,
 * playing a list of tracks) need the TV interface's player state and go through the [Controller]
 * that the TV interface registers while it is running; play, pause and seek work without it.
 *
 * Commands (field `cmd`): `toggle`, `play`, `pause`, `next`, `previous`, `seek` (`positionMs`),
 * `seekBy` (`deltaMs`), `volume` (`direction` +1 or -1), `shuffle` (`on`, and `mode`: "off",
 * "shuffle" or "smart_shuffle"), `repeat` (`on`, and `mode`: a TrackRepeat name),
 * `playQueue` (`songs`, `index`, `positionMs`, `context`), `sound` (`prefs`: the phone's sound
 * settings, applied to this TV's audio pipeline) and `state` (`full`: include the queue).
 * Every command answers with the current [state].
 */
object TvRemote {

    private const val TAG = "TvRemote"
    private const val MAX_COMMAND_AGE_MS = 60_000L

    /** Queue operations provided by the running TV interface. */
    interface Controller {
        fun next()
        fun previous()
        fun setShuffle(on: Boolean)
        fun setRepeat(on: Boolean)
        fun playQueue(songs: List<SongsModel>, index: Int)
        fun snapshot(): Snapshot
        fun openNowPlaying()
    }

    /** Track and mode details reported back to the phone. */
    data class Snapshot(
        val title: String,
        val artist: String,
        val album: String,
        val coverUri: String,
        val spotifyTrackId: String,
        val playing: Boolean,
        val shuffle: Boolean,
        val repeat: Boolean,
        val queueSize: Int,
    )

    @Volatile
    var controller: Controller? = null

    private val main = Handler(Looper.getMainLooper())
    private val recentNonces = ArrayDeque<String>()

    /** Runs a decrypted [command] and returns the resulting state. Called on a worker thread. */
    fun handle(context: Context, command: JSONObject): JSONObject {
        val sentAt = command.optLong("sentAt", 0L)
        val nonce = command.optString("nonce")
        if (sentAt > 0L && kotlin.math.abs(System.currentTimeMillis() - sentAt) > MAX_COMMAND_AGE_MS) {
            // The phone stamps commands in the TV's clock, so an old stamp means a replayed request.
            Log.d(TAG, "Ignoring stale remote command ${command.optString("cmd")}")
            return state(context)
        }
        if (nonce.isNotBlank()) {
            synchronized(recentNonces) {
                if (recentNonces.contains(nonce)) return state(context)
                recentNonces.addLast(nonce)
                while (recentNonces.size > 64) recentNonces.removeFirst()
            }
        }
        val cmd = command.optString("cmd")
        if (cmd == "sound") {
            // Disk commit and audio rebuild stay on this worker, not on the UI thread.
            applySound(context, command.optJSONObject("prefs"))
            return state(context, full = command.optBoolean("full", false))
        }
        onMain {
            val c = controller
            when (cmd) {
                "toggle" -> if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play()
                "play" -> SongPlayer.play()
                "pause" -> SongPlayer.pause()
                "next" -> c?.next()
                "previous" -> c?.previous()
                "seek" -> SongPlayer.seekTo(command.optLong("positionMs", 0L).coerceAtLeast(0L))
                "seekBy" -> {
                    val current = SongPlayer.getCurrentPosition()
                    val delta = command.optLong("deltaMs", 0L)
                    val target = current + delta
                    val duration = SongPlayer.getDuration()
                    val end = if (duration > 0L) (duration - 500L).coerceAtLeast(current) else Long.MAX_VALUE
                    val wanted = if (delta >= 0L) target.coerceIn(current, end) else target.coerceAtLeast(0L)
                    SongPlayer.seekTo(wanted)
                }
                "volume" -> {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val direction = if (command.optInt("direction", 1) >= 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                    am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                }
                "shuffle" -> {
                    val mode = command.optString("mode")
                    if (mode.isNotBlank()) com.music.spotui.play.LocalShuffle.set(mode)
                    else c?.setShuffle(command.optBoolean("on"))
                }
                "repeat" -> {
                    val mode = command.optString("mode")
                        .let { name -> com.music.spotui.di.TrackRepeat.entries.firstOrNull { it.name == name } }
                    if (mode != null) SongPlayer.currentState()?.setTrackRepeat(mode)
                    else c?.setRepeat(command.optBoolean("on"))
                }
                "sound" -> applySound(context, command.optJSONObject("prefs"))
                "playQueue" -> {
                    val songs = parseSongs(command.optJSONArray("songs"))
                    if (songs.isNotEmpty() && c != null) {
                        val index = command.optInt("index", 0).coerceIn(0, songs.lastIndex)
                        val position = command.optLong("positionMs", 0L)
                        // The handoff names its start position, the beginning included, so an
                        // earlier position for the same song is not reused.
                        SongPlayer.handOverStart(songs[index].url, position)
                        c.playQueue(songs, index)
                        c.openNowPlaying()
                    }
                }
            }
        }
        return state(context, full = command.optBoolean("full", false))
    }

    /** Name of the preference file that holds the sound settings (equalizer, effects, speed). */
    const val SOUND_PREFS = "spotishit_sound"

    /** Serialises every sound setting of this device for a `sound` command. */
    fun soundPrefsToJson(context: Context): JSONObject {
        val out = JSONObject()
        for ((key, value) in context.getSharedPreferences(SOUND_PREFS, Context.MODE_PRIVATE).all) {
            val entry = when (value) {
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is String -> JSONObject().put("t", "s").put("v", value)
                else -> null
            } ?: continue
            out.put(key, entry)
        }
        return out
    }

    /** A stable text form of sound settings, used to tell whether two sets are the same. */
    fun soundSignature(settings: JSONObject): String =
        settings.keys().asSequence().sorted().joinToString("|") { key -> key + "=" + settings.opt(key).toString() }

    /**
     * Replaces this device's sound settings with [prefs] and applies them to the playing audio.
     * Settings equal to the current ones are ignored: reapplying them resets the audio processors,
     * which interrupts the sound briefly.
     */
    private fun applySound(context: Context, prefs: JSONObject?) {
        if (prefs == null) return
        if (soundSignature(prefs) == soundSignature(soundPrefsToJson(context))) return
        val editor = context.getSharedPreferences(SOUND_PREFS, Context.MODE_PRIVATE).edit().clear()
        for (key in prefs.keys()) {
            val entry = prefs.optJSONObject(key) ?: continue
            when (entry.optString("t")) {
                "b" -> editor.putBoolean(key, entry.optBoolean("v"))
                "i" -> editor.putInt(key, entry.optInt("v"))
                "l" -> editor.putLong(key, entry.optLong("v"))
                "f" -> editor.putFloat(key, entry.optDouble("v").toFloat())
                "s" -> editor.putString(key, entry.optString("v"))
            }
        }
        editor.commit()
        com.music.spotui.stream.SoundFx.applyExternal(context)
        Log.i(TAG, "Applied ${prefs.length()} sound settings from the phone")
    }

    /** Current playback state of the TV as a JSON object; with [full], the queue is included. */
    fun state(context: Context, full: Boolean = false): JSONObject {
        val out = JSONObject()
        onMain {
            if (full) {
                val playing = SongPlayer.currentState()
                val queue = playing?.queue?.value.orEmpty()
                val index = playing?.currentRow() ?: -1
                val start = (index - 50).coerceAtLeast(0)
                out.put("queue", songsToJson(queue.subList(start, (start + 200).coerceAtMost(queue.size))))
                out.put("queueIndex", if (index >= 0) index - start else -1)
            }
            val snap = controller?.snapshot()
            out.put("title", snap?.title.orEmpty())
            out.put("artist", snap?.artist.orEmpty())
            out.put("album", snap?.album.orEmpty())
            out.put("coverUri", snap?.coverUri.orEmpty())
            out.put("spotifyTrackId", snap?.spotifyTrackId.orEmpty())
            out.put("playing", snap?.playing ?: SongPlayer.isPlaying())
            out.put("shuffle", snap?.shuffle ?: false)
            out.put("repeat", snap?.repeat ?: false)
            out.put("shuffleMode", com.music.spotui.play.LocalShuffle.wire())
            SongPlayer.currentState()?.trackRepeat?.value?.let { out.put("repeatMode", it.name) }
            out.put("queueSize", snap?.queueSize ?: 0)
            out.put("positionMs", SongPlayer.getCurrentPosition().coerceAtLeast(0L))
            out.put("durationMs", SongPlayer.getDuration().coerceAtLeast(0L))
            out.put("source", SongPlayer.currentSource)
            out.put("quality", SongPlayer.currentQuality)
            out.put("interfaceRunning", controller != null)
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            out.put("volume", am.getStreamVolume(AudioManager.STREAM_MUSIC))
            out.put("volumeMax", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        }
        out.put("tvName", TvMode.deviceName(context))
        return out
    }

    /** Serialises [songs] for a `playQueue` command. */
    fun songsToJson(songs: List<SongsModel>): JSONArray {
        val arr = JSONArray()
        for (s in songs) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("title", s.title)
                    .put("album", s.album)
                    .put("singer", s.singer)
                    .put("coverUri", s.coverUri)
                    .put("url", s.url)
                    .put("spotifyTrackId", s.spotifyTrackId)
                    .put("explicit", s.explicit)
                    .put("durationMs", s.durationMs),
            )
        }
        return arr
    }

    /** Reads songs serialised by [songsToJson]. */
    fun parseSongs(arr: JSONArray?): List<SongsModel> {
        if (arr == null) return emptyList()
        val out = ArrayList<SongsModel>(arr.length())
        for (i in 0 until minOf(arr.length(), 500)) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (url.isBlank()) continue
            out += SongsModel(
                id = o.optInt("id"),
                title = o.optString("title"),
                album = o.optString("album"),
                singer = o.optString("singer"),
                coverUri = o.optString("coverUri"),
                url = url,
                spotifyTrackId = o.optString("spotifyTrackId"),
                explicit = o.optBoolean("explicit"),
                durationMs = o.optInt("durationMs"),
            )
        }
        return out
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching(block).onFailure { Log.w(TAG, "remote command failed", it) }
            return
        }
        val latch = CountDownLatch(1)
        val error = AtomicReference<Throwable?>(null)
        main.post {
            try {
                block()
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        error.get()?.let { Log.w(TAG, "remote command failed", it) }
    }
}
