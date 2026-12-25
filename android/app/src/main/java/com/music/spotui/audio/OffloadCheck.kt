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

package com.music.spotui.audio

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.music.spotui.di.SongPlayer

private const val TAG = "SpotishitAudio"

/**
 * Checks that a song handed to the phone's audio chip (audio offload) is really played by it.
 *
 * The chip decodes the song by itself, and the player sleeps until the chip asks for more data. Some
 * phones report offload as supported and accept the data, but never play it. The player does not
 * notice, because it estimates its position while it sleeps: the song is silent, and the
 * notification counts on. The chip's own position tells the difference, so it is read during the
 * first seconds. When it does not move, the song continues with decoded audio where it stopped.
 *
 * It also lets the chip sleep while a song is paused. Android keeps a paused offloaded output open,
 * and the chip powered, until the app gives the output up, which Media3 never does: 33 mW on a Pixel
 * 7a for as long as the song stays paused. After [PAUSE_MS] the player therefore replaces the output
 * by a new one that has not been started ([SongPlayer.renewPausedOffload]).
 */
@UnstableApi
object OffloadCheck {
    /** How long a song is paused before its output is replaced; Android's own player waits as long. */
    private const val PAUSE_MS = 10_000L

    @Volatile
    private var record: OffloadRecord? = null

    /** False when the audio chip of this phone is known to stay silent. */
    fun trusted(context: Context): Boolean = record(context).trusted

    /** Wraps [provider], so that each offloaded output it opens is checked when it starts to play. */
    fun watch(context: Context, provider: AudioOutputProvider): AudioOutputProvider {
        val app = context.applicationContext
        return object : ForwardingAudioOutputProvider(provider) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val output = super.getAudioOutput(config)
                return if (config.isOffload && output is AudioTrackAudioOutput) WatchedOutput(app, output) else output
            }
        }
    }

    private fun record(context: Context): OffloadRecord = record ?: synchronized(this) {
        record ?: OffloadRecord(
            context.applicationContext.getSharedPreferences("audio_offload", Context.MODE_PRIVATE),
            Build.FINGERPRINT,
        ).also { record = it }
    }

    /** An offloaded output; the player calls it on its playback thread only. */
    private class WatchedOutput(private val app: Context, output: AudioTrackAudioOutput) : ForwardingAudioOutput(output) {
        private val handler = Handler(checkNotNull(Looper.myLooper()))

        // The processor may sleep as soon as the chip has its data or is paused, which would delay
        // the check and the end of the pause.
        private val awake = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Spotishit:offload")
            .apply { setReferenceCounted(false) }

        private val renew = Runnable {
            awake.release()
            Handler(Looper.getMainLooper()).post(SongPlayer::renewPausedOffload)
        }

        private val start = OffloadStart(
            handler,
            position = { output.audioTrack.playbackHeadPosition },
        ) { playing ->
            awake.release()
            if (playing) {
                record(app).played()
            } else {
                Log.w(TAG, "the audio chip does not play; continuing with decoded audio")
                record(app).stayedSilent()
                Handler(Looper.getMainLooper()).post(SongPlayer::replaceSilentOffload)
            }
        }

        override fun play() {
            settle()
            super.play()
            awake.acquire(OffloadStart.LONGEST_MS + 1_000L)
            start.begin()
        }

        override fun pause() {
            settle()
            super.pause()
            awake.acquire(PAUSE_MS + 1_000L)
            handler.postDelayed(renew, PAUSE_MS)
        }

        override fun flush() {
            settle()
            super.flush()
        }

        override fun stop() {
            settle()
            super.stop()
        }

        override fun release() {
            settle()
            super.release()
        }

        /** Ends what waits for a later moment of the state that ends now. */
        private fun settle() {
            start.cancel()
            handler.removeCallbacks(renew)
            awake.release()
        }
    }
}

/**
 * Watches [position] of an output that has just started and reports once whether it plays. The
 * first value is not compared with zero, because a new output can start with the position where the
 * one before it ended.
 */
internal class OffloadStart(
    private val handler: Handler,
    private val position: () -> Int,
    private val report: (playing: Boolean) -> Unit,
) {
    private var looks = 0
    private var lowest = 0

    private val look = object : Runnable {
        override fun run() {
            val now = position()
            if (looks > 0 && now > lowest) return report(true)
            lowest = now
            if (++looks == LOOKS) return report(false)
            handler.postDelayed(this, EVERY_MS)
        }
    }

    fun begin() {
        cancel()
        looks = 0
        handler.postDelayed(look, EVERY_MS)
    }

    fun cancel() = handler.removeCallbacks(look)

    companion object {
        private const val EVERY_MS = 1_000L
        private const val LOOKS = 4

        /** The time after which a silent output is reported. */
        const val LONGEST_MS = EVERY_MS * LOOKS
    }
}

/**
 * Remembers how the audio chip did on this phone. A chip that never played is not used again; one
 * that has played before may fail once, since a single start can go wrong on a phone that otherwise
 * works. After an update of the system ([system] changes) the chip is tried again.
 */
internal class OffloadRecord(private val store: SharedPreferences, private val system: String) {
    init {
        if (store.getString(SYSTEM, null) != system) store.edit().clear().putString(SYSTEM, system).apply()
    }

    val trusted: Boolean
        get() = store.getInt(FAILURES, 0) < if (store.getBoolean(PLAYED, false)) 2 else 1

    fun played() {
        if (store.getBoolean(PLAYED, false) && store.getInt(FAILURES, 0) == 0) return
        store.edit().putBoolean(PLAYED, true).putInt(FAILURES, 0).apply()
    }

    fun stayedSilent() {
        store.edit().putInt(FAILURES, store.getInt(FAILURES, 0) + 1).apply()
    }

    private companion object {
        const val SYSTEM = "system"
        const val PLAYED = "played"
        const val FAILURES = "failures"
    }
}
