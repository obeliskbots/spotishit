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
package com.music.spotui.downloads

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.ConcurrentHashMap

/**
 * The download state of each song and of the running list download, kept as Compose state so
 * track rows and list headers can draw it whether or not the download panel is open.
 *
 * Every song with a mark to show has its own state object, so a progress change redraws only
 * that song's row; the entry is removed when its mark clears, so the table holds only the songs
 * the download flow is handling, not every track row that was drawn. The
 * download flow ([com.music.spotui.di.SongPlayer.downloadSong]) reports running, progress and
 * the outcome; the download panel reports which songs wait in its queue and the list's totals.
 * Updates may come from any thread and are applied on the main thread.
 */
object DownloadActivity {

    /** Where a song is in the download flow. */
    enum class Phase { QUEUED, RUNNING, DONE, FAILED }

    /**
     * One song's download state. [progress] is between 0 and 1, or below 0 while the size is not
     * known yet (for example while a source prepares the file).
     */
    @Immutable
    data class Row(val phase: Phase, val progress: Float = -1f)

    /**
     * The list download the panel is running: the songs it covers ([urls]), how many of [total]
     * are saved (already saved ones included) or failed, whether songs are still queued or
     * running, and the share done including the progress of songs being saved.
     */
    @Immutable
    data class Batch(
        val urls: Set<String>,
        val total: Int,
        val saved: Int,
        val failed: Int,
        val active: Boolean,
        val fraction: Float,
    )

    private const val DONE_KEEP_MS = 30_000L
    private const val FAILED_KEEP_MS = 10L * 60L * 1000L

    private val main = Handler(Looper.getMainLooper())
    private val rows = ConcurrentHashMap<String, MutableState<Row?>>()

    // The state returned for songs without an entry. Nothing writes it.
    private val idle: State<Row?> = mutableStateOf(null)

    // Counts created entries. [row] reads it, so a reader that received [idle] (or an entry that
    // was removed since) reads [row] again once the song gets a new entry.
    private val created = mutableIntStateOf(0)
    private val running = HashSet<String>()
    private val batchState = mutableStateOf<Batch?>(null)
    private var batchCounts: Batch? = null

    /**
     * The state of the song with address [url], read by its row. Read it again on each
     * composition rather than keeping it with `remember`: a song gets a new state object each time
     * the download flow picks it up again.
     */
    fun row(url: String): State<Row?> {
        created.intValue
        return rows[url] ?: idle
    }

    /** Whether [url] has an entry, for tests. */
    internal fun isTracked(url: String): Boolean = rows.containsKey(url)

    /** The list download the panel is running or last ran, or null. */
    val batch: State<Batch?> get() = batchState

    /** Marks [url] as being saved. */
    fun running(url: String) = onMain {
        set(url, Row(Phase.RUNNING, -1f))
        running += url
        updateFraction()
    }

    /** Records the saved share of [url], between 0 and 1. */
    fun progress(url: String, fraction: Float) = onMain {
        val state = rows[url] ?: return@onMain
        val current = state.value ?: return@onMain
        if (current.phase != Phase.RUNNING) return@onMain
        val next = fraction.coerceIn(0f, 1f)
        if (current.progress >= 0f && kotlin.math.abs(current.progress - next) < 0.01f && next < 1f) return@onMain
        state.value = current.copy(progress = next)
        updateFraction()
    }

    /** Records the outcome of [url]. A saved song shows its done mark briefly, then its saved state. */
    fun finished(url: String, saved: Boolean) = onMain {
        running -= url
        val row = Row(if (saved) Phase.DONE else Phase.FAILED, if (saved) 1f else -1f)
        set(url, row)
        main.postDelayed({ clearIf(url, row) }, if (saved) DONE_KEEP_MS else FAILED_KEEP_MS)
        updateFraction()
    }

    /** Clears the state of [url] after its download was removed, so its row shows no mark. */
    fun forget(url: String) = onMain {
        running -= url
        rows[url]?.let { state -> clear(url, state) }
        updateFraction()
    }

    /** Marks [urls] as waiting in the download panel's queue. Songs already running keep their state. */
    fun queued(urls: Collection<String>) = onMain {
        for (url in urls) {
            val phase = rows[url]?.value?.phase
            if (phase != Phase.RUNNING) set(url, Row(Phase.QUEUED))
        }
    }

    /** Clears the queued state of [urls], for example after the listener stopped the download. */
    fun unqueued(urls: Collection<String>) = onMain {
        for (url in urls) {
            val state = rows[url] ?: continue
            if (state.value?.phase == Phase.QUEUED) clear(url, state)
        }
    }

    /** Publishes the totals of the panel's list download. */
    fun batchChanged(urls: Set<String>, total: Int, saved: Int, failed: Int, active: Boolean) = onMain {
        batchCounts = Batch(urls, total, saved, failed, active, 0f)
        updateFraction()
    }

    private fun updateFraction() {
        val counts = batchCounts ?: return
        var inFlight = 0f
        for (url in running) {
            if (url !in counts.urls) continue
            val progress = rows[url]?.value?.progress ?: continue
            if (progress > 0f) inFlight += progress
        }
        val fraction = if (counts.total <= 0) 0f else ((counts.saved + inFlight) / counts.total).coerceIn(0f, 1f)
        val next = counts.copy(fraction = fraction)
        if (batchState.value != next) batchState.value = next
    }

    private fun set(url: String, row: Row) {
        val state = rows[url]
        if (state == null) {
            rows[url] = mutableStateOf(row)
            created.intValue++
        } else if (state.value != row) {
            state.value = row
        }
    }

    private fun clearIf(url: String, row: Row) {
        val state = rows[url] ?: return
        if (state.value == row) clear(url, state)
    }

    // Clears the mark of [url] and removes its entry. A row still holding [state] sees null.
    private fun clear(url: String, state: MutableState<Row?>) {
        if (state.value != null) state.value = null
        rows.remove(url, state)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post { block() }
    }
}
