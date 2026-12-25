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
import com.music.spotui.stream.CrossfadeTiming
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** A transition style the listener can choose on the Transitions page. */
enum class TransitionStyle(
    val id: String,
    val title: String,
    val blurb: String,
    /** True when the style changes the sound itself, so both songs need decoded audio. */
    val shapesSound: Boolean,
) {
    SMART("smart", "Smart", "Picks the right transition for each pair of songs", true),
    FADE("fade", "Fade", "One song fades into the next", false),
    RISE("rise", "Rise", "The song thins out and builds, then the next one drops in", true),
    ECHO("echo", "Echo out", "The song echoes away on the beat as the next begins", true),
    BRAKE("brake", "Tape stop", "The song slows to a stop, then the next one starts", true),
    FILTER("filter", "DJ filter", "Highs and lows sweep from one song to the next", true),
    SWAP("swap", "Bass swap", "The two songs trade their bass halfway through", true),
    CUT("cut", "Beat cut", "A clean cut on the beat", false),
    ;

    companion object {
        fun of(id: String?): TransitionStyle? = entries.firstOrNull { it.id == id }

        /** The styles one blend can use; [SMART] chooses among these. */
        val CONCRETE = listOf(FADE, RISE, ECHO, BRAKE, FILTER, SWAP, CUT)
    }
}

/** A filter on one side of a blend: high-pass or low-pass at [cutoffHz]. */
data class TransitionFilter(val highPass: Boolean, val cutoffHz: Float)

/**
 * Everything a blend sets at one moment, from [Transitions.frame]. Levels are linear gains
 * from 0 to 1. [outgoingDry] and [outgoingEchoSend] are the outgoing song's direct sound and
 * the part of it sent into the echo; [outgoingRate] is its playback rate for the tape stop
 * (1 is normal, 0 stopped). [incomingPlays] says whether the incoming song should be playing.
 */
data class TransitionFrame(
    val outgoingVolume: Float,
    val incomingVolume: Float,
    val outgoingFilter: TransitionFilter? = null,
    val incomingFilter: TransitionFilter? = null,
    val outgoingDry: Float = 1f,
    val outgoingEchoSend: Float = 0f,
    val outgoingRate: Float = 1f,
    val incomingPlays: Boolean = true,
)

/**
 * The timing of one blend after a style has been applied: it starts when the outgoing song
 * reaches [mixOutAtMs] and lasts [fadeMs]. The incoming song is heard from [incomingEntry] of the
 * blend on, at its position [incomingStartMs]. All of it is song time, which is not clock time
 * while the listener has changed the speed.
 */
data class TransitionTiming(
    val style: TransitionStyle,
    val mixOutAtMs: Long,
    val fadeMs: Int,
    val incomingStartMs: Long,
    val incomingEntry: Float,
    val beatMs: Double,
    /** Speed of the incoming song during the blend (tempo match), 1 when unchanged. */
    val incomingSpeed: Float,
) {
    /**
     * Where the incoming song's player starts. When the song has enough audio before
     * [incomingStartMs], the player starts with the blend from this earlier point (muted until
     * its entry), so it reaches [incomingStartMs] on the beat without a start delay. Otherwise
     * this is [incomingStartMs] and the player starts at the entry.
     */
    val standbyStartMs: Long
        get() {
            val lead = (incomingEntry * fadeMs * incomingSpeed).toLong()
            return if (lead > 0 && incomingStartMs - lead >= 0) incomingStartMs - lead else incomingStartMs
        }

    /** True when the incoming player starts with the blend rather than at its entry. */
    val playsFromStart: Boolean
        get() = incomingEntry <= 0f || standbyStartMs != incomingStartMs

    /** This timing, planned by the clock, in the song time of a song that plays at [speed]. */
    fun inSongTime(speed: Float): TransitionTiming = copy(
        mixOutAtMs = CrossfadeTiming.songTime(mixOutAtMs, speed),
        fadeMs = CrossfadeTiming.songTime(fadeMs.toLong(), speed).toInt(),
    )
}

/**
 * Transition styles: which one is chosen, how it shapes the blend over time, and what the next
 * blend will be. The audio itself is changed by the blend loop in
 * [com.music.spotui.stream.CrossfadeStart] (volumes, filters, the incoming start) and by
 * [com.music.spotui.audio.CrossfadeFilterAudioProcessor] (echo and tape stop).
 *
 * The choices are kept in the `spotishit_sound` preferences: `xf_style` (style id) and
 * `xf_tempo` (tempo match). Before `xf_style` existed, DJ mode (`crossfade_dj_mode` in
 * `settings_prefs`) chose the filter blend, so that setting still selects [TransitionStyle.FILTER]
 * until a style is picked.
 */
object Transitions {
    private const val PREF_STYLE = "xf_style"
    private const val PREF_TEMPO = "xf_tempo"

    /** The longest the incoming song's speed may change for tempo match (8 %). */
    const val MAX_TEMPO_CHANGE = 0.08f

    /** Length of a tape stop, the slow-down itself. */
    const val BRAKE_MS = 1_700

    /** Delay of the echo when the tempo is not known. */
    const val DEFAULT_ECHO_MS = 400.0

    @Volatile
    private var style = TransitionStyle.FADE

    @Volatile
    private var tempoMatch = false

    /** The last effect styles Smart used, newest last, so it does not repeat one too often. */
    private val recent = ArrayDeque<TransitionStyle>()

    /** The next blend as planned, for the Transitions page. */
    @JvmStatic
    @Volatile
    var upcoming: Upcoming? = null
        private set

    /**
     * What the next blend will be: the [chosen] style (Smart's choice when [style] is Smart),
     * lasting [fadeMs] by the clock and starting at [mixOutAtMs] of the current song, which is
     * [durationMs] long.
     */
    data class Upcoming(
        val style: TransitionStyle,
        val chosen: TransitionStyle,
        val fadeMs: Int,
        val mixOutAtMs: Long,
        val durationMs: Long,
        val speed: Float,
    )

    /** Reads the stored choices. Called whenever the sound settings are reloaded. */
    @JvmStatic
    fun refresh(context: Context) {
        val prefs = context.getSharedPreferences("spotishit_sound", 0)
        val stored = TransitionStyle.of(prefs.getString(PREF_STYLE, null))
        style = stored ?: when {
            context.getSharedPreferences("settings_prefs", 0).getBoolean("crossfade_dj_mode", false) -> TransitionStyle.FILTER
            // Automix already keeps the audio decoded, so its blends can use Smart at no cost.
            prefs.getBoolean(Automix.PREF_ENABLED, false) -> TransitionStyle.SMART
            else -> TransitionStyle.FADE
        }
        tempoMatch = prefs.getBoolean(PREF_TEMPO, false)
    }

    @JvmStatic
    fun style(): TransitionStyle = style

    @JvmStatic
    fun setStyle(context: Context, value: TransitionStyle) {
        context.getSharedPreferences("spotishit_sound", 0).edit().putString(PREF_STYLE, value.id).apply()
        // The older DJ mode setting follows the filter style, for code that still reads it.
        context.getSharedPreferences("settings_prefs", 0).edit()
            .putBoolean("crossfade_dj_mode", value == TransitionStyle.FILTER).apply()
        style = value
        upcoming = null
    }

    @JvmStatic
    fun tempoMatch(): Boolean = tempoMatch

    @JvmStatic
    fun setTempoMatch(context: Context, on: Boolean) {
        context.getSharedPreferences("spotishit_sound", 0).edit().putBoolean(PREF_TEMPO, on).apply()
        tempoMatch = on
        upcoming = null
    }

    /**
     * True when the chosen style changes the sound of the songs, so the crossfade step must stay
     * in the audio chain (and hardware offload stays off) while transitions are on.
     */
    @JvmStatic
    fun shapesSound(): Boolean = style.shapesSound

    /**
     * Applies the chosen style to a planned blend. [plan] comes from Automix and may be null (no
     * shape known, or Automix off); the blend then starts [fadeMs] before the end of a song of
     * [durationMs]. [maxFadeMs] is the Crossfade length.
     */
    @JvmStatic
    fun timing(
        plan: AutomixPlan?,
        outgoing: TrackShape?,
        incoming: TrackShape?,
        durationMs: Long,
        fadeMs: Int,
        maxFadeMs: Int,
        incomingStartMs: Long,
    ): TransitionTiming {
        val chosen = if (style == TransitionStyle.SMART) smartStyle(plan, outgoing, incoming) else style
        // A tape stop needs a few seconds; a song that is about to end gets a fade instead.
        if (chosen == TransitionStyle.BRAKE && durationMs < 10_000) {
            return shape(
                TransitionStyle.FADE,
                (durationMs - fadeMs).coerceAtLeast(0),
                fadeMs,
                maxFadeMs,
                durationMs,
                incomingStartMs,
                0.0,
                1f,
            )
        }
        val beatMs = plan?.beatMs?.takeIf { it > 0 }
            ?: outgoing?.takeIf { it.bpm > 0 && it.bpmConfidence >= AutomixPlanner.MIN_TEMPO_CONFIDENCE }?.let { 60_000.0 / it.bpm }
            ?: 0.0
        val start = plan?.mixOutAtMs ?: (durationMs - fadeMs).coerceAtLeast(0)
        val speed = plan?.incomingSpeed ?: 1f
        return shape(chosen, start, fadeMs, maxFadeMs, durationMs, incomingStartMs, beatMs, speed)
    }

    /** The timing of [chosen] from a blend that would start at [start] and last [fadeMs]. */
    internal fun shape(
        chosen: TransitionStyle,
        start: Long,
        fadeMs: Int,
        maxFadeMs: Int,
        durationMs: Long,
        incomingStartMs: Long,
        beatMs: Double,
        speed: Float,
    ): TransitionTiming {
        val latest = (durationMs - 400).coerceAtLeast(0)
        fun beats(count: Int, fallback: Int): Int = if (beatMs > 0) (beatMs * count).roundToInt() else fallback
        // A late entry lands on a bar (or at least a beat) of the outgoing song.
        fun onBeat(entry: Float, fade: Int): Float {
            if (beatMs <= 0 || fade <= 0) return entry
            val unit = if (fade >= beatMs * 8) beatMs * 4 else beatMs
            val snapped = (kotlin.math.round(entry * fade / unit) * unit / fade).toFloat()
            return snapped.coerceIn(0.2f, 0.9f)
        }
        val timing = when (chosen) {
            TransitionStyle.ECHO -> {
                val fade = min(max(fadeMs, 3_000), max(beats(8, 4_000), 2_500)).coerceAtMost(max(maxFadeMs, 3_000))
                TransitionTiming(chosen, start.coerceAtMost(latest), fade, incomingStartMs, 0.12f, beatMs, speed)
            }
            TransitionStyle.BRAKE -> {
                val fade = BRAKE_MS + 250
                TransitionTiming(
                    chosen,
                    start.coerceAtMost((durationMs - fade - 200).coerceAtLeast(0)),
                    fade,
                    incomingStartMs,
                    BRAKE_MS / fade.toFloat(),
                    beatMs,
                    1f,
                )
            }
            TransitionStyle.CUT -> {
                val fade = beats(2, 700).coerceIn(300, 1_600)
                // The cut falls where the blend would have been at its middle, on a beat.
                var middle = start + fadeMs / 2 - fade / 2
                if (beatMs > 0) middle = start + (kotlin.math.round((middle - start) / beatMs) * beatMs).toLong()
                TransitionTiming(chosen, middle.coerceIn(0, latest), fade, incomingStartMs, 0.5f, beatMs, speed)
            }
            TransitionStyle.RISE -> {
                val fade = max(fadeMs, 4_000)
                TransitionTiming(chosen, start.coerceAtMost(latest), fade, incomingStartMs, onBeat(0.55f, fade), beatMs, speed)
            }
            else -> TransitionTiming(chosen, start, fadeMs, incomingStartMs, 0f, beatMs, speed)
        }
        // The blend ends by the end of the outgoing song, so that song never stops on its own
        // while the blend still runs.
        val fitted = timing.mixOutAtMs.coerceAtMost((durationMs - timing.fadeMs).coerceAtLeast(0))
        return if (fitted == timing.mixOutAtMs) timing else timing.copy(mixOutAtMs = fitted)
    }

    /** Records the next blend of a song of [durationMs] that plays at [speed], for the Transitions page. */
    @JvmStatic
    fun announce(timing: TransitionTiming, durationMs: Long, speed: Float) {
        val fadeMs = CrossfadeTiming.clockTime(timing.fadeMs.toLong(), speed).toInt()
        upcoming = Upcoming(style, timing.style, fadeMs, timing.mixOutAtMs, durationMs, timing.incomingSpeed)
    }

    /** Forgets the announced blend, for example when the song changes. */
    @JvmStatic
    fun clearUpcoming() {
        upcoming = null
    }

    /** Records that a blend in [chosen] style has started, for Smart's variety rule. */
    @JvmStatic
    fun used(chosen: TransitionStyle) {
        synchronized(recent) {
            if (chosen == TransitionStyle.FADE) return
            recent.addLast(chosen)
            while (recent.size > 3) recent.removeFirst()
        }
    }

    /** Forgets which styles Smart used recently. */
    internal fun forgetRecent() {
        synchronized(recent) { recent.clear() }
    }

    /**
     * Smart: the style for this pair of songs, from what Automix knows about them.
     *
     * - A quiet ending or a soft intro gets a plain fade, or a bass swap when both are bass heavy.
     * - Beat-matched songs get a bass swap when both are bass heavy, a rise when the next song is
     *   louder or faster, and the DJ filter otherwise.
     * - Two loud edges meeting get an echo out, which hides the clash; a large tempo jump
     *   sometimes gets a tape stop instead; a beat cut stands in when the echo was just used.
     * - Without a plan the blend is a fade.
     *
     * A style used in the last two effect blends is passed over when another fits.
     */
    internal fun smartStyle(plan: AutomixPlan?, outgoing: TrackShape?, incoming: TrackShape?): TransitionStyle {
        if (plan == null) return TransitionStyle.FADE
        val last = synchronized(recent) { recent.toList().takeLast(2) }
        fun pick(vararg options: TransitionStyle): TransitionStyle = options.firstOrNull { it !in last } ?: options.first()
        val outBpm = outgoing?.bpm?.takeIf { outgoing.bpmConfidence >= AutomixPlanner.MIN_TEMPO_CONFIDENCE } ?: 0f
        val inBpm = incoming?.bpm?.takeIf { incoming.bpmConfidence >= AutomixPlanner.MIN_TEMPO_CONFIDENCE } ?: 0f
        val louder = outgoing != null && incoming != null && incoming.refDb.isFinite() && outgoing.refDb.isFinite() &&
            incoming.refDb > outgoing.refDb + 1.5f
        val faster = outBpm > 0 && inBpm > 0 && AutomixTempo.alignTempoOctave(outBpm.toDouble(), inBpm.toDouble()) > outBpm * 1.03
        val tempoJump = outBpm > 0 && inBpm > 0 &&
            abs(AutomixTempo.alignTempoOctave(outBpm.toDouble(), inBpm.toDouble()) / outBpm - 1.0) > 0.18
        return when (plan.style) {
            AutomixStyle.SMOOTH -> if (plan.bassSwap) pick(TransitionStyle.SWAP, TransitionStyle.FADE) else TransitionStyle.FADE
            AutomixStyle.BEAT -> when {
                plan.bassSwap -> pick(TransitionStyle.SWAP, TransitionStyle.FILTER, TransitionStyle.RISE)
                louder || faster -> pick(TransitionStyle.RISE, TransitionStyle.FILTER)
                else -> pick(TransitionStyle.FILTER, TransitionStyle.RISE, TransitionStyle.FADE)
            }
            AutomixStyle.QUICK -> when {
                tempoJump && TransitionStyle.BRAKE !in last -> TransitionStyle.BRAKE
                outBpm > 0 -> pick(TransitionStyle.ECHO, TransitionStyle.CUT, TransitionStyle.FADE)
                else -> pick(TransitionStyle.ECHO, TransitionStyle.FADE)
            }
            AutomixStyle.LIVE -> TransitionStyle.FADE
        }
    }

    /**
     * What [style] sets at [progress] (0 to 1) through a blend. [curve] is the fade curve chosen
     * for plain fades (0 equal power, 1 linear, 2 smooth) and [entry] the share of the blend after
     * which the incoming song is heard.
     */
    @JvmStatic
    fun frame(style: TransitionStyle, progress: Float, curve: Int, entry: Float): TransitionFrame {
        val p = progress.coerceIn(0f, 1f)
        return when (style) {
            TransitionStyle.FADE, TransitionStyle.SMART -> TransitionFrame(fadeCurve(curve, p, false), fadeCurve(curve, p, true))
            TransitionStyle.FILTER -> {
                val s = sigmoid(p)
                TransitionFrame(
                    fadeCurve(0, p, false), fadeCurve(0, p, true),
                    outgoingFilter = TransitionFilter(false, sweep(20_000f, 200f, s)),
                    incomingFilter = TransitionFilter(true, sweep(2_000f, 20f, s)),
                )
            }
            TransitionStyle.SWAP -> {
                // The two songs exchange their low ends over the middle fifth of the blend.
                val swap = ((p - 0.4f) / 0.2f).coerceIn(0f, 1f)
                TransitionFrame(
                    fadeCurve(0, p, false), fadeCurve(0, p, true),
                    outgoingFilter = TransitionFilter(true, sweep(20f, 240f, swap)),
                    incomingFilter = TransitionFilter(true, sweep(240f, 20f, swap)),
                )
            }
            TransitionStyle.RISE -> {
                // The outgoing song loses its low end and thins out as it builds; it falls away
                // just before the incoming song arrives with its bass held back for a moment.
                val build = (p / 0.85f).coerceIn(0f, 1f)
                val out = 1f - smooth(((p - 0.68f) / 0.27f).coerceIn(0f, 1f))
                val inP = ((p - entry) / (1f - entry)).coerceIn(0f, 1f)
                TransitionFrame(
                    outgoingVolume = out,
                    incomingVolume = smooth((inP / 0.55f).coerceIn(0f, 1f)),
                    outgoingFilter = TransitionFilter(true, sweep(20f, 1_600f, build * build)),
                    incomingFilter = TransitionFilter(true, sweep(900f, 20f, smooth(inP))),
                    incomingPlays = p >= entry,
                )
            }
            TransitionStyle.ECHO -> {
                // The direct sound stops at a quarter of the blend; the echo carries on and fades,
                // while the incoming song comes in underneath.
                val dry = 1f - smooth(((p - 0.15f) / 0.12f).coerceIn(0f, 1f))
                val send = if (p < 0.27f) 1f else dry
                val inP = ((p - entry) / 0.55f).coerceIn(0f, 1f)
                TransitionFrame(
                    outgoingVolume = 1f - smooth(((p - 0.8f) / 0.2f).coerceIn(0f, 1f)),
                    incomingVolume = fadeCurve(0, inP, true),
                    outgoingFilter = TransitionFilter(false, sweep(20_000f, 1_800f, (p / 0.9f).coerceIn(0f, 1f))),
                    outgoingDry = dry,
                    outgoingEchoSend = send,
                    incomingPlays = p >= entry,
                )
            }
            TransitionStyle.BRAKE -> {
                // The outgoing song slows to a stop like a turntable switched off, then the
                // incoming song starts at full level.
                val b = (p / entry.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                val rate = (1f - b).pow(1.6f)
                val inP = ((p - entry) / (1f - entry).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                TransitionFrame(
                    outgoingVolume = 1f - smooth(((b - 0.82f) / 0.18f).coerceIn(0f, 1f)),
                    incomingVolume = smooth(inP),
                    outgoingRate = rate,
                    incomingPlays = p >= entry,
                )
            }
            TransitionStyle.CUT -> {
                // A cut at the middle of a two-beat window, with 40 ms ramps so it does not click.
                val edge = 0.04f
                val out = 1f - ((p - (entry - edge)) / edge).coerceIn(0f, 1f)
                val inc = ((p - entry) / edge).coerceIn(0f, 1f)
                TransitionFrame(out, inc, incomingPlays = p >= entry - edge)
            }
        }
    }

    /** The fade curve: 0 equal power, 1 linear, 2 smooth (the "xf_curve" setting). */
    @JvmStatic
    fun fadeCurve(mode: Int, progress: Float, incoming: Boolean): Float {
        val p = progress.coerceIn(0f, 1f)
        if (mode == 1) return if (incoming) p else 1f - p
        if (mode == 2) {
            var s = p * p * (3 - 2 * p)
            s = s * s * (3 - 2 * s)
            return if (incoming) s else 1f - s
        }
        val angle = p * Math.PI / 2.0
        return (if (incoming) kotlin.math.sin(angle) else kotlin.math.cos(angle)).toFloat()
    }

    /** A frequency moved from [from] to [to] on a logarithmic scale by [amount] (0 to 1). */
    internal fun sweep(from: Float, to: Float, amount: Float): Float =
        exp(ln(from) + (ln(to) - ln(from)) * amount.coerceIn(0f, 1f))

    private fun smooth(p: Float): Float = p * p * (3 - 2 * p)

    private fun sigmoid(p: Float): Float = (1.0 / (1.0 + exp(-10.0 * (p - 0.5)))).toFloat()

    /** The echo delay for a beat of [beatMs]: one beat, kept between 250 and 750 ms. */
    @JvmStatic
    fun echoDelayMs(beatMs: Double): Double {
        if (beatMs <= 0) return DEFAULT_ECHO_MS
        var delay = beatMs
        while (delay > 750) delay /= 2
        while (delay < 250) delay *= 2
        return delay
    }
}
