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

package com.music.spotui.auto

import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.widget.WidgetLyrics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Synced lyrics in the car: the cover beside a few lines of the song, with the line being sung
 * marked by playing bars in the highlight colour of the listener's palette.
 *
 * The lyrics are the ones the widgets and the lock screen use ([WidgetLyrics], loaded through
 * the lyrics screen's source and cache, with the listener's timing for the song). The car limits
 * how often an app may send a new screen, but lets a screen update freely while the titles of its
 * rows stay the same. So the screen shows one page of lines at a time and only moves the mark
 * while the page is sung. Pages overlap by one line, so the next line is always in view. When
 * the page or the song changes, this screen is replaced by a new one for the next page; the car
 * counts a replaced screen like going back one step and opening another, so this can go on for
 * any number of songs.
 */
@UnstableApi
class CarLyricsScreen(carContext: CarContext, link: CarLink) : CarScreen(carContext, link) {

    private var song: SongsModel? = null
    private var lines: List<WidgetLyrics.Line> = emptyList()
    private var view: CarLyricsPages.View? = null
    private var missing = false
    private val openedAt = SystemClock.elapsedRealtime()
    private var ticker: Job? = null

    /** Lines on one page: the rows a pane may hold. */
    private val pageSize: Int = limit(ConstraintManager.CONTENT_LIMIT_TYPE_PANE, 4).coerceIn(2, MAX_ROWS)

    init {
        song = currentSong()
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ticker?.cancel()
                ticker = scope.launch {
                    while (isActive) {
                        tick()
                        delay(TICK_MS)
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                ticker?.cancel()
                ticker = null
            }
        })
        song?.let { ask(it) }
        // The page a fresh screen starts on is worked out before its first template is sent.
        if (WidgetLyrics.ready()) {
            lines = WidgetLyrics.current()
            view = CarLyricsPages.at(lines, position(), pageSize)
        }
    }

    private fun ask(song: SongsModel) {
        val duration = song.durationMs.toLong().takeIf { it > 0 } ?: SongPlayer.getDuration().coerceAtLeast(0L)
        WidgetLyrics.want(carContext, song.spotifyTrackId, song.title, song.singer, duration) {}
    }

    /** Follows the song and the position: moves the mark, or opens the next page or song. */
    private fun tick() {
        val now = currentSong()
        if (now?.id != song?.id) {
            replace()
            return
        }
        if (lines.isEmpty() && WidgetLyrics.ready()) {
            lines = WidgetLyrics.current()
        }
        if (lines.isEmpty()) {
            if (!missing && SystemClock.elapsedRealtime() - openedAt > MISSING_AFTER_MS) {
                missing = true
                invalidate()
            }
            return
        }
        val next = CarLyricsPages.at(lines, position(), pageSize)
        val shown = view
        when {
            shown == null || missing -> {
                missing = false
                view = next
                invalidate()
            }
            next.page != shown.page -> replace()
            next.current != shown.current -> {
                view = next
                invalidate()
            }
        }
    }

    /** Replaces this screen with one for the page and song of the current moment. */
    private fun replace() {
        ticker?.cancel()
        val screens = screenManager
        screens.push(CarLyricsScreen(carContext, link))
        screens.remove(this)
    }

    /** Where the song is, with the lyrics offset and a short lead for the car's display delay. */
    private fun position(): Long =
        SongPlayer.getCurrentPosition().coerceAtLeast(0L) + WidgetLyrics.offset(carContext) + LEAD_MS

    private fun currentSong(): SongsModel? {
        val state = SongPlayer.currentState() ?: return null
        val queue = state.queue.value
        val songId = state.songId.value
        return queue.getOrNull(state.songIndex.value)?.takeIf { it.id == songId } ?: queue.firstOrNull { it.id == songId }
    }

    override fun onGetTemplate(): Template {
        val playing = song
        val header = Header.Builder()
            .setStartHeaderAction(Action.BACK)
            .setTitle(playing?.title?.takeIf { it.isNotBlank() } ?: Lang.t("Lyrics"))
            .build()
        val pane = Pane.Builder()
        playing?.let { pane.setImage(CarStyle.cover(carContext, CarArtwork.uri(carContext, it.coverUri), R.drawable.car_lyrics)) }
        val shown = view
        when {
            playing == null -> pane.addRow(Row.Builder().setTitle(Lang.t("Nothing is playing")).addText(Lang.t("Pick a song and its lyrics show here.")).build())
            shown != null && lines.isNotEmpty() -> {
                for (row in 0 until shown.count) {
                    val line = lines[shown.first + row]
                    val sung = row == shown.current
                    pane.addRow(
                        Row.Builder()
                            .setTitle(line.text.trim().ifEmpty { "♪" })
                            .setImage(
                                if (sung) {
                                    CarStyle.tinted(carContext, R.drawable.car_now_playing, CarStyle.highlight(carContext))
                                } else {
                                    CarStyle.icon(carContext, R.drawable.car_line_dim)
                                },
                                Row.IMAGE_TYPE_SMALL,
                            )
                            .build(),
                    )
                }
            }
            missing -> pane.addRow(
                Row.Builder()
                    .setTitle(Lang.t("No synced lyrics"))
                    .addText(Lang.t("This song has no lyrics with timing yet."))
                    .build(),
            )
            else -> pane.setLoading(true)
        }
        return PaneTemplate.Builder(pane.build()).setHeader(header).build()
    }

    private companion object {
        const val TICK_MS = 200L
        /** The car shows a screen a little after it is sent, so lines are marked this early. */
        const val LEAD_MS = 250L
        /** After this long without lyrics the screen says the song has none. */
        const val MISSING_AFTER_MS = 10_000L
        const val MAX_ROWS = 4
    }
}

/**
 * The pages of the car lyrics screen. Page p holds lines p × (size − 1) to p × (size − 1) +
 * size − 1, so consecutive pages share one line and the line after the sung one is always on
 * the page. In a pause longer than [GAP_MS] (and before the first line) no line is marked and
 * the page of the next line is shown.
 */
internal object CarLyricsPages {

    /** A line counts as sung until this long after its end. */
    const val LINGER_MS = 600L

    /** A pause longer than this between lines shows no mark. */
    const val GAP_MS = 3_500L

    /**
     * What the screen shows: [page], the index of its [first] line, how many lines it holds
     * ([count]) and the row being sung ([current], -1 for none).
     */
    data class View(val page: Int, val first: Int, val count: Int, val current: Int)

    fun at(lines: List<WidgetLyrics.Line>, positionMs: Long, size: Int): View {
        if (lines.isEmpty()) return View(0, 0, 0, -1)
        val rows = size.coerceAtLeast(2)
        val step = rows - 1
        var index = -1
        for (i in lines.indices) {
            if (lines[i].start <= positionMs) index = i else break
        }
        var current = index
        if (index >= 0) {
            val line = lines[index]
            val next = lines.getOrNull(index + 1)
            val ended = positionMs > line.end + LINGER_MS
            if (ended && (next == null || next.start - line.end > GAP_MS)) current = -1
        }
        val anchor = when {
            current >= 0 -> current
            index >= 0 -> minOf(index + 1, lines.lastIndex)
            else -> 0
        }
        val page = anchor / step
        val first = page * step
        val count = minOf(rows, lines.size - first)
        return View(page, first, count, if (current >= 0) current - first else -1)
    }
}
