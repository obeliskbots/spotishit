/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The layout follows the current-line strip of Revera
 * (base/app/src/main/java/com/music/spotui/ui/immersive/player/PlayerControls.kt, commit
 * 78e6d58bc46a157bd0d386fc18bd9b7376cb1d14), GPL-3.0, by caruno-git and contributors, which
 * is based on Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0. This is Spotishit's own code.
 */

package com.music.spotui.ui.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.awaitVisible
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.widget.WidgetLyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.math.floor

/** Time a song's lyrics may take to arrive before the strip gives its room back. */
private const val LOAD_TIMEOUT_MS = 8_000L

/**
 * Which line of synced lyrics is sung at a playback position, and how much of it, for the
 * lyrics strip under the cover. Pure, so the timing can be pinned by unit tests.
 */
internal object NowLyricFrames {
    /** A line is shown this long before its start, so it is on screen as it begins. */
    const val LINE_LEAD_MS = 120L

    /** A pause longer than this between two lines shows the pause dots. */
    const val GAP_MS = 3_500L

    /** A line stays until this long after its end. */
    const val LINGER_MS = 600L

    /**
     * What the strip shows: a sung line ([pause] false) or the pause dots. [key] names the line
     * or pause, so a change of it animates.
     */
    data class Slot(val key: String, val text: String, val pause: Boolean, val wordTimed: Boolean)

    /**
     * The strip at a position: the [slot] and its progress. For a word-timed line [lit] is the
     * number of characters sung so far, with a fraction for the character being sung; for a line
     * without word times it is the line's length. For the pause dots it is the share of the
     * pause that has passed, 0 to 1.
     */
    data class Frame(val slot: Slot, val lit: Float)

    /** The frame of [lines] at [positionMs], or null when there are no lines. */
    fun at(lines: List<WidgetLyrics.Line>, positionMs: Long): Frame? {
        if (lines.isEmpty()) return null
        val at = positionMs + LINE_LEAD_MS
        var index = -1
        for (i in lines.indices) {
            if (lines[i].start <= at) index = i else break
        }
        if (index < 0) {
            val first = lines[0]
            val share = if (first.start <= 0L) 1f else (positionMs.toFloat() / first.start).coerceIn(0f, 1f)
            return Frame(Slot("intro", "", pause = true, wordTimed = false), share)
        }
        val line = lines[index]
        val next = lines.getOrNull(index + 1)
        val ended = at > line.end + LINGER_MS
        if (ended && next == null) return Frame(Slot("end", "", pause = true, wordTimed = false), 0f)
        if (ended && next != null && next.start - line.end > GAP_MS) {
            val from = line.end + LINGER_MS
            val span = (next.start - from).coerceAtLeast(1L)
            val share = ((positionMs - from).toFloat() / span).coerceIn(0f, 1f)
            return Frame(Slot("gap:$index", "", pause = true, wordTimed = false), share)
        }
        val slot = Slot("line:$index", line.text, pause = false, wordTimed = line.words.isNotEmpty())
        return Frame(slot, litCharacters(line, positionMs))
    }

    /** How many characters of [line] are sung at [positionMs], with a fraction for the current one. */
    fun litCharacters(line: WidgetLyrics.Line, positionMs: Long): Float {
        if (line.words.isEmpty()) return line.text.length.toFloat()
        var lit = 0f
        for (word in line.words) {
            if (positionMs >= word.end) {
                lit = maxOf(lit, word.to.toFloat())
            } else if (positionMs >= word.start) {
                val span = (word.end - word.start).coerceAtLeast(1L)
                val share = ((positionMs - word.start).toFloat() / span).coerceIn(0f, 1f)
                lit = maxOf(lit, word.from + (word.to - word.from) * share)
                break
            } else {
                break
            }
        }
        return lit.coerceIn(0f, line.text.length.toFloat())
    }
}

/**
 * A playback clock for the strip. Some audio outputs report the position in steps of a few
 * hundred milliseconds; between readings the position is carried forward at the playback speed,
 * and a reading ahead of that estimate, or far behind it (a seek), sets it again.
 */
internal class NowLyricClock {
    private var baseMs = 0L
    private var baseAt = 0L

    /** The position to show at [nowMs], from the [reportedMs] reading. */
    fun read(reportedMs: Long, playing: Boolean, speed: Float, nowMs: Long): Long {
        if (!playing || baseAt == 0L) {
            baseMs = reportedMs
            baseAt = nowMs
            return reportedMs
        }
        val estimate = baseMs + ((nowMs - baseAt) * speed).toLong()
        if (reportedMs > estimate || estimate - reportedMs > RESYNC_MS) {
            baseMs = reportedMs
            baseAt = nowMs
            return reportedMs
        }
        return estimate
    }

    private companion object {
        const val RESYNC_MS = 600L
    }
}

/** One answer of a lyrics request; [data] is null when there are no lyrics. */
private class LyricsAnswer(val data: JSONObject?)

/**
 * The line being sung, one line at a time, under the cover on Now Playing, as in Revera. Words
 * light up as they are sung when the lyrics have word times. Tapping it opens the full-screen
 * lyrics. It is shown only when the listener switches it on (see NowLayout.showsLyricLine).
 *
 * The strip keeps its room while a song's lyrics load, so the cover does not change size at each
 * song change, and gives it up once it is known that the song has no synced lyrics or when
 * [enabled] is false. While [active] is false (full-screen lyrics cover Now Playing) it stays in
 * place but stops following the clock.
 *
 * The lyrics come from [SpicyData], the source and cache the lyrics screen uses, and the
 * listener's timing settings (the global offset and the song's own offset) apply here too.
 */
@Composable
internal fun NowLyricStrip(
    trackId: String,
    title: String,
    artist: String,
    album: String,
    durationMs: Long,
    playing: Boolean,
    enabled: Boolean,
    active: Boolean,
    position: () -> Long,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext
    val track = if (trackId.isNotBlank()) "spotify:track:$trackId" else ""
    val requestKey = "$trackId|$title|$artist"
    // Null while the lyrics are loading; empty when the song has no synced lyrics.
    var lines by remember(requestKey) { mutableStateOf<List<WidgetLyrics.Line>?>(null) }
    LaunchedEffect(requestKey, enabled) {
        if (!enabled || lines != null) return@LaunchedEffect
        if (title.isBlank()) {
            lines = emptyList()
            return@LaunchedEffect
        }
        // The answer can come twice (a saved copy, then a newer one), on any thread.
        val answers = Channel<LyricsAnswer>(Channel.CONFLATED)
        val asked = runCatching {
            SpicyData.request(app, track, title, artist, album, durationMs) { data, _, _ -> answers.trySend(LyricsAnswer(data)) }
        }.isSuccess
        if (!asked) {
            lines = emptyList()
            return@LaunchedEffect
        }
        var waiting = true
        while (true) {
            val answer = if (waiting) withTimeoutOrNull(LOAD_TIMEOUT_MS) { answers.receive() } else answers.receive()
            waiting = false
            if (answer == null) {
                // No answer in time: the room is given back; lyrics that arrive later still show.
                if (lines == null) lines = emptyList()
                continue
            }
            val parsed = answer.data?.let { data ->
                withContext(Dispatchers.Default) { runCatching { WidgetLyrics.parse(data) }.getOrNull() }
            }.orEmpty()
            // A later answer without lines does not take away lines already shown.
            if (parsed.isNotEmpty() || lines.isNullOrEmpty()) lines = parsed
        }
    }
    // Read again when the strip becomes active, which includes the return from the lyrics screen,
    // where the song's offset can be changed.
    val offsetMs = remember(requestKey, active) { WidgetLyrics.offset(app) + LyricsTrackOffsets.get(app, LyricsTrackOffsets.song(track, title, artist)).toLong() }

    var slot by remember(requestKey) { mutableStateOf<NowLyricFrames.Slot?>(null) }
    val lit = remember(requestKey) { mutableFloatStateOf(0f) }
    val currentPosition by rememberUpdatedState(position)
    val loaded = lines.orEmpty()
    LaunchedEffect(loaded, playing, offsetMs, active, enabled) {
        if (loaded.isEmpty()) {
            slot = null
            return@LaunchedEffect
        }
        if (!active || !enabled) return@LaunchedEffect
        val wordTimed = loaded.any { it.words.isNotEmpty() }
        val clock = NowLyricClock()
        while (true) {
            if (!SpicyPerformance.analyze()) {
                awaitVisible()
                continue
            }
            // Waiting for a frame keeps the loop still while Now Playing is not on screen.
            awaitFrameStep { }
            val reported = currentPosition()
            val shown = clock.read(reported, playing, SongPlayer.getPlaybackSpeed(), SystemClock.uptimeMillis()) - offsetMs
            val frame = NowLyricFrames.at(loaded, shown)
            if (frame != null) {
                if (frame.slot != slot) slot = frame.slot
                lit.floatValue = frame.lit
            }
            if (!playing) delay(250L) else if (!wordTimed) delay(67L)
        }
    }

    val shownSlot = slot
    AnimatedVisibility(
        visible = enabled && lines?.isEmpty() != true,
        enter = expandVertically(tween(320)) + fadeIn(tween(320)),
        exit = shrinkVertically(tween(260)) + fadeOut(tween(200)),
        modifier = modifier,
    ) {
        val rowHeight = 28.dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 25.dp, end = 25.dp, top = 2.dp, bottom = 6.dp)
                .height(rowHeight)
                .clipToBounds()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Open lyrics",
                    onClick = onOpen,
                ),
        ) {
            if (shownSlot == null) return@Box
            AnimatedContent(
                targetState = shownSlot,
                contentKey = { it.key },
                transitionSpec = {
                    (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 3 })
                        .togetherWith(fadeOut(tween(180)) + slideOutVertically(tween(220)) { -it / 3 })
                },
                label = "nowLyricStrip",
            ) { item ->
                Box(modifier = Modifier.fillMaxWidth().height(rowHeight), contentAlignment = Alignment.CenterStart) {
                    // Only the line on screen follows the clock; one sliding out shows as sung.
                    val current = item.key == slot?.key
                    if (item.pause) {
                        PauseDots(if (current) lit else null)
                    } else {
                        SweptLine(item.text, if (current && item.wordTimed) lit else null)
                    }
                }
            }
        }
    }
}

/**
 * One lyric line on a single row, shrinking to fit before it is shortened. With [lit] the sung
 * characters are drawn bright over a dim copy; without it the whole line is bright.
 */
@Composable
private fun SweptLine(text: String, lit: State<Float>?) {
    val style = LocalTextStyle.current.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 19.sp, stepSize = 0.5.sp)
    if (lit == null) {
        BasicText(
            text = Lang.name(text),
            style = style.copy(color = Color.White),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize = autoSize,
        )
        return
    }
    val layout = remember(text) { LayoutHolder() }
    Box {
        BasicText(
            text = Lang.name(text),
            style = style.copy(color = Color.White.copy(alpha = 0.42f)),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize = autoSize,
            onTextLayout = { layout.result = it },
        )
        BasicText(
            text = Lang.name(text),
            style = style.copy(color = Color.White),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize = autoSize,
            // The bright copy is cut at the sung position when drawn, so the sweep needs no new layout.
            // Isolating it in its own graphicsLayer keeps word-sweep redraws off surrounding layers.
            modifier = Modifier.redrawnAlone(room = 8.dp).drawWithContent {
                val result = layout.result ?: return@drawWithContent
                val x = sweepX(result, lit.value)
                val rtl = text.isNotEmpty() && result.getParagraphDirection(0) == ResolvedTextDirection.Rtl
                if (rtl) {
                    clipRect(left = x) { this@drawWithContent.drawContent() }
                } else {
                    clipRect(right = x) { this@drawWithContent.drawContent() }
                }
            },
        )
    }
}

/** Holds the dim copy's layout for the bright copy's clip; not observed, so it causes no recomposition. */
@Stable
private class LayoutHolder {
    var result: TextLayoutResult? = null
}

/** The horizontal position after [lit] characters of a single-line layout, between characters for a fraction. */
private fun sweepX(layout: TextLayoutResult, lit: Float): Float {
    val length = layout.layoutInput.text.length
    if (length == 0 || lit <= 0f) {
        return if (length > 0 && layout.getParagraphDirection(0) == ResolvedTextDirection.Rtl) layout.size.width.toFloat() else 0f
    }
    val whole = floor(lit).toInt().coerceIn(0, length)
    val fraction = lit - whole
    val width = layout.size.width.toFloat()
    val a = layout.getHorizontalPosition(whole, true).coerceIn(0f, width)
    if (whole >= length || fraction <= 0f) return a
    val b = layout.getHorizontalPosition(whole + 1, true).coerceIn(0f, width)
    return a + (b - a) * fraction
}

/** Three dots for an intro or a long pause; with [share] they fill as the pause runs out. */
@Composable
private fun PauseDots(share: State<Float>?) {
    Canvas(modifier = Modifier.size(width = 40.dp, height = 12.dp).redrawnAlone()) {
        val radius = size.height / 2.6f
        val gap = (size.width - radius * 2) / 2f
        val passed = share?.value ?: 0f
        for (i in 0 until 3) {
            val fill = ((passed * 3f) - i).coerceIn(0f, 1f)
            drawCircle(
                color = Color.White.copy(alpha = 0.3f + 0.7f * fill),
                radius = radius * (0.85f + 0.15f * fill),
                center = Offset(radius + gap * i, size.height / 2f),
            )
        }
    }
}
