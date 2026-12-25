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
package com.music.spotui.karaoke

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Karaoke: takes the vocal out of the song that is playing, on the device.
 *
 * Turning it on separates the song with an MDX-Net model (see [KaraokeStems]), downloaded once on
 * first use together with the ONNX Runtime it needs. Until the model is ready, and for protected
 * sources that cannot be read a second time, a simpler reduction of the centre of the stereo image
 * is used after [SIMPLE_AFTER_MS]. It is switched on, and the vocal level (0 to 100 %) is set, in
 * the Speed and pitch card of Now Playing (see com.music.spotui.stream.KaraokeRow). Karaoke turns
 * itself off when the song changes and is not saved.
 */
object Karaoke {

    enum class Mode { OFF, PREPARING, SIMPLE, AI }

    /** What the karaoke controls show. [progress] is set while something is downloading. */
    data class State(
        val mode: Mode = Mode.OFF,
        val level: Float = DEFAULT_LEVEL,
        val detail: String? = null,
        val progress: Float? = null,
    ) {
        val on: Boolean get() = mode != Mode.OFF
    }

    /**
     * Calls [listener] on the main thread with the current state and with every change, until the
     * returned handle is closed. For the view-based controls, which cannot collect [state] themselves.
     */
    @JvmStatic
    fun watch(listener: java.util.function.Consumer<State>): AutoCloseable {
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            state.collect { listener.accept(it) }
        }
        return AutoCloseable { job.cancel() }
    }

    /** The player's reported position, for the stage to estimate where it is in the song. */
    class Hint(val positionMs: Long, val atNanos: Long, val speed: Float, val playing: Boolean)

    const val DEFAULT_LEVEL = 0.1f
    const val SIMPLE_AFTER_MS = 8_000L

    /** What the panel says when the vocal of this song cannot be separated; the log has the reason. */
    private const val SIMPLE_ONLY = "Simple vocal reduction"
    private const val TAG = KaraokeStems.TAG

    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** The share of the vocal that stays audible, 0 to 1. Read by the stage on the audio thread. */
    @Volatile
    var level: Float = DEFAULT_LEVEL
        private set

    @Volatile
    var hint: Hint? = null
        private set

    private class Session(
        val player: ExoPlayer,
        val item: String,
        val processor: Any,
        val stage: KaraokeStage,
        val stems: KaraokeStems?,
        val startedAt: Long,
    ) {
        @Volatile var simple = false
        @Volatile var ready = false
        @Volatile var detail: String? = null
        @Volatile var progress: Float? = null
    }

    @Volatile
    private var session: Session? = null

    /** The stage for [processor] while karaoke is on for its player, else null. Audio thread. */
    @JvmStatic
    fun stageFor(processor: Any): KaraokeStage? = session?.takeIf { it.processor === processor }?.stage

    /** Called by the sound processor when other sound follows a flush, such as after a seek. Audio thread. */
    @JvmStatic
    fun flushed(processor: Any) {
        stageFor(processor)?.flush()
    }

    /** True while karaoke needs decoded audio from the player, which rules out hardware offload. */
    @JvmStatic
    fun active(): Boolean = session != null

    internal fun simpleAllowed(): Boolean = session?.simple == true

    fun toggle(context: Context) {
        if (session != null) stop() else start(context)
    }

    /** Sets how much of the vocal stays audible, 0 to 1. */
    fun setLevel(value: Float) {
        level = value.coerceIn(0f, 1f)
        mutableState.value = mutableState.value.copy(level = level)
    }

    /** Turns karaoke on for the song that is playing. Main thread. */
    @OptIn(UnstableApi::class)
    fun start(context: Context) {
        if (session != null) return
        val app = context.applicationContext
        val player = com.music.spotui.di.SongPlayer.activeExoPlayer()
        if (player == null) {
            com.music.spotui.update.AppNotice.show(app, "Karaoke works on this phone only")
            return
        }
        val processor = com.music.spotui.stream.SoundFx.processorFor(player)
        if (processor == null) {
            com.music.spotui.update.AppNotice.show(app, "Karaoke isn't available here")
            return
        }
        val item = player.currentMediaItem
        val input = KaraokeInput.of(item)
        val separable = input != null && input.readable && OnnxRuntimeLoaderBridge.supported()
        lateinit var created: Session
        val stems = if (separable) KaraokeStems(app, input!!, object : KaraokeStems.Events {
            override fun preparing(what: String, done: Long, total: Long) {
                val mb = { bytes: Long -> (bytes + 512 * 1024) / (1024 * 1024) }
                created.detail = if (what == "model") {
                    "Downloading the vocal model · ${mb(done)} of ${mb(total)} MB"
                } else {
                    "Downloading the AI runtime · ${mb(done)} of ${mb(total)} MB"
                }
                created.progress = if (total > 0) done.toFloat() / total else null
                post()
            }

            override fun ready() {
                created.ready = true
                created.detail = null
                created.progress = null
                post()
            }

            override fun failed() {
                created.simple = true
                created.detail = SIMPLE_ONLY
                created.progress = null
                post()
            }
        }) else null
        val stage = KaraokeStage(stems)
        created = Session(player, itemKey(player), processor, stage, stems, SystemClock.elapsedRealtime())
        if (stems == null) {
            created.simple = true
            created.detail = SIMPLE_ONLY
        }
        level = DEFAULT_LEVEL
        updateHint(player)
        session = created
        stems?.start()
        Log.i(TAG, "Karaoke on: ${if (stems != null) "AI separation" else "simple reduction"}")
        com.music.spotui.di.SongPlayer.applyAudioOffloadForPlayer(app, player)
        publish()
        main.removeCallbacks(tick)
        main.post(tick)
    }

    /** Turns karaoke off. Main thread. */
    fun stop() {
        val ended = session ?: return
        session = null
        hint = null
        ended.stems?.stop()
        main.removeCallbacks(tick)
        mutableState.value = State(level = level)
        Log.i(TAG, "Karaoke off")
        val context = com.music.spotui.stream.SoundFx.appContext()
        if (context != null) com.music.spotui.di.SongPlayer.applyAudioOffloadForPlayer(context, ended.player)
    }

    private val tick = object : Runnable {
        override fun run() {
            val current = session ?: return
            val player = com.music.spotui.di.SongPlayer.activeExoPlayer()
            if (player == null || player !== current.player || itemKey(player) != current.item) {
                stop()
                return
            }
            updateHint(player)
            if (!current.simple && SystemClock.elapsedRealtime() - current.startedAt >= SIMPLE_AFTER_MS) {
                current.simple = true
            }
            publish()
            main.postDelayed(this, 200L)
        }
    }

    private fun updateHint(player: ExoPlayer) {
        hint = Hint(
            positionMs = player.currentPosition,
            atNanos = System.nanoTime(),
            speed = runCatching { player.playbackParameters.speed }.getOrDefault(1f),
            playing = player.isPlaying,
        )
    }

    private fun post() = main.post { publish() }

    private fun publish() {
        val current = session ?: return
        val mode = when {
            current.stage.separating -> Mode.AI
            current.simple -> Mode.SIMPLE
            else -> Mode.PREPARING
        }
        val detail = when (mode) {
            Mode.AI -> null
            Mode.PREPARING -> current.detail ?: "Separating the vocal…"
            else -> current.detail ?: if (current.ready) "Lining up the vocal…" else "Simple vocal reduction until the AI is ready"
        }
        val next = State(mode, level, detail, current.progress.takeIf { mode != Mode.AI })
        if (next != mutableState.value) mutableState.value = next
    }

    private fun itemKey(player: ExoPlayer): String {
        val item = player.currentMediaItem ?: return ""
        return item.mediaId + "|" + item.localConfiguration?.uri
    }
}
