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

package com.music.spotui.automix

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.CrossfadeTiming
import com.music.spotui.stream.SoundFx
import java.util.WeakHashMap

/**
 * Automix: transitions that follow the music.
 *
 * While Automix is on, each player's sound processor measures the song as it plays
 * ([AutomixMeter]) and [AutomixStore] keeps what it learns. When a song nears its end, the
 * crossfade watcher asks [decide] when to start the blend, how long it lasts, where the next song
 * starts and whether the low ends are exchanged. The first time a song plays, its ending is not
 * known yet and the blend follows what the meter hears ([AutomixPlanner.liveFade]).
 *
 * Measuring needs the decoded audio, so audio offload stays off while Automix is on.
 */
object Automix {
    private const val TAG = "SpotishitAutomix"
    /** Preference in the sound settings that turns Automix on. */
    const val PREF_ENABLED = "automix"

    /** True while players should measure their audio for Automix. Read on the playback thread. */
    @JvmField
    @Volatile
    var metering = false

    private val expected = WeakHashMap<Any, Long>()
    private var lastKey: String? = null
    private var lastOutgoing: TrackShape? = null
    private var lastIncoming: TrackShape? = null
    private var lastPlan: AutomixPlan? = null
    private var lastTiming: TransitionTiming? = null
    private var lastStyleKey: String? = null

    @JvmStatic
    fun enabled(context: Context): Boolean = context.getSharedPreferences("spotishit_sound", 0).getBoolean(PREF_ENABLED, false)

    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences("spotishit_sound", 0).edit().putBoolean(PREF_ENABLED, on).apply()
        refresh(context)
    }

    /** Reads the setting again. Called whenever the sound settings are reloaded. */
    @JvmStatic
    fun refresh(context: Context) {
        AutomixStore.attach(context)
        metering = enabled(context)
    }

    /** True when the players must hand decoded audio to the sound processor. */
    @JvmStatic
    fun needsPcm(): Boolean = metering

    /**
     * The widest time before the end of a song at which a blend may start, by the clock, for a
     * song that plays at [speed]. The next song is prepared before this point, so the planner can
     * start early on long quiet endings.
     */
    @JvmStatic
    fun window(fadeMs: Int, speed: Float): Int =
        maxOf(fadeMs, CrossfadeTiming.clockTime(TrackShape.TAIL_MS, speed).toInt())

    /** Notes that [player] is about to start at [startMs], so the meter can place what it hears. */
    @JvmStatic
    fun expect(player: ExoPlayer, startMs: Long) {
        synchronized(expected) { expected[player] = startMs }
    }

    /**
     * Places the current measurement of [player] on the song's timeline. Called from the
     * crossfade watcher on the main thread.
     */
    @JvmStatic
    fun observe(player: ExoPlayer?) {
        if (!metering || player == null) return
        val meter = SoundFx.meterOf(player) ?: return
        val start = synchronized(expected) { expected[player] } ?: 0L
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        if (meter.observe(player.currentPosition, duration, start)) {
            synchronized(expected) { expected.remove(player) }
            if (meter.runStartMs() == AutomixMeter.UNKNOWN) Log.d(TAG, "measurement not placed (started away from $start ms)")
        }
    }

    /** What the crossfade watcher should do now. */
    class Decision(
        /** Start the blend now. */
        @JvmField val startNow: Boolean,
        /** How long the blend lasts by the clock. */
        @JvmField val fadeMs: Int,
        /** Where the incoming song starts; prepared on the standby player ahead of the blend. */
        @JvmField val incomingStartMs: Long,
        @JvmField val bassSwap: Boolean,
        /** When to check again, in milliseconds by the clock. */
        @JvmField val delayMs: Long,
        /** The transition style and timing of the blend, or null while nothing is known. */
        @JvmField val timing: TransitionTiming? = null,
    )

    /**
     * Decides the transition from [current] (playing on [outgoing] at [speed], [durationMs] long,
     * at [positionMs]) into [next], with blends of at most [maxFadeMs] by the clock. The blend is
     * planned in song time, so it stays on the beat at every speed.
     */
    @JvmStatic
    fun decide(
        outgoing: ExoPlayer,
        current: SongsModel,
        next: SongsModel,
        maxFadeMs: Int,
        durationMs: Long,
        positionMs: Long,
        standbyReady: Boolean,
        speed: Float,
    ): Decision {
        val remaining = durationMs - positionMs
        val longest = CrossfadeTiming.songTime(maxFadeMs.toLong(), speed).toInt()
        fun clock(songMs: Long): Long = CrossfadeTiming.clockTime(songMs, speed)
        val outKey = SoundFx.automixKey(current)
        val inKey = SoundFx.automixKey(next)
        val outShape = AutomixStore.get(outKey)
        val inShape = AutomixStore.get(inKey)
        val key = "$outKey>$inKey@$durationMs/$longest"
        val styleKey = "${Transitions.style().id}/${Transitions.tempoMatch()}"
        val plan: AutomixPlan?
        val timing: TransitionTiming?
        synchronized(this) {
            if (key != lastKey || outShape !== lastOutgoing || inShape !== lastIncoming || styleKey != lastStyleKey) {
                lastKey = key
                lastOutgoing = outShape
                lastIncoming = inShape
                lastStyleKey = styleKey
                lastPlan = AutomixPlanner.plan(outShape, inShape, durationMs, longest, Transitions.tempoMatch())
                // The style is chosen once per pair of songs, so every check sees the same blend.
                lastTiming = lastPlan?.let {
                    Transitions.timing(it, outShape, inShape, durationMs, it.fadeMs, longest, it.incomingStartMs)
                }
                lastPlan?.let { Log.i(TAG, "plan ${it.describe()}, style ${lastTiming?.style?.id}") }
                lastTiming?.let { Transitions.announce(it, durationMs, speed) }
            }
            plan = lastPlan
            timing = lastTiming
        }
        if (plan != null && timing != null) {
            val until = timing.mixOutAtMs - positionMs
            if (until <= 0) {
                val fade = minOf(timing.fadeMs.toLong(), remaining.coerceAtLeast(500)).toInt()
                val length = clock(fade.toLong()).toInt()
                return Decision(true, length, timing.standbyStartMs, plan.bassSwap && length >= 4_000, 0, timing.copy(fadeMs = fade))
            }
            val wait = clock(until)
            val delay = when {
                !standbyReady -> minOf(500L, wait)
                wait > 1_200 -> minOf(wait - 1_000, 15_000L)
                else -> wait
            }
            return Decision(false, clock(timing.fadeMs.toLong()).toInt(), timing.standbyStartMs, plan.bassSwap, delay.coerceAtLeast(5), timing)
        }
        val meter = SoundFx.meterOf(outgoing)
        val recent = meter?.recentDb(1_000) ?: Float.NaN
        val earlier = meter?.recentDb(1_000, 1_000) ?: Float.NaN
        val reference = meter?.referenceDb() ?: Float.NaN
        val fade = AutomixPlanner.liveFade(remaining, recent, earlier, reference, longest)
        val start = AutomixPlanner.incomingStart(inShape)
        if (fade > 0) {
            Log.i(
                TAG,
                "live blend ${fade} ms with ${remaining} ms left (level ${"%.1f".format(recent)} dB, reference ${"%.1f".format(reference)} dB)",
            )
            val length = minOf(fade.toLong(), remaining.coerceAtLeast(500)).toInt()
            // Without a plan the chosen style starts now; Smart uses a fade.
            val styled = Transitions.timing(null, outShape, inShape, durationMs, length, longest, start)
            val timing = styled.copy(mixOutAtMs = positionMs, fadeMs = minOf(styled.fadeMs.toLong(), remaining.coerceAtLeast(500)).toInt())
            return Decision(true, clock(timing.fadeMs.toLong()).toInt(), timing.standbyStartMs, false, 0, timing)
        }
        val window = maxOf(AutomixPlanner.LIVE_WINDOW_MS, longest.toLong()) + 1_000
        val delay = if (remaining > window) minOf(clock(remaining - window) + 500, if (standbyReady) 15_000L else 500L) else 250L
        return Decision(false, 0, start, false, delay.coerceAtLeast(20))
    }
}
