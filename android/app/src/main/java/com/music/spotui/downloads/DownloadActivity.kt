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
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.plugin.host.dispatch.tellsNoFile
import com.music.spotui.stream.SongSources
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** What is being saved on the phone. */
object DownloadActivity : DownloadBoard()

/**
 * The download state of each song and of the running list download, kept as Compose state so
 * track rows and list headers can draw it whether or not the download panel is open. The phone
 * ([DownloadActivity]) and Google Drive ([com.music.spotui.drive.DriveDownloads]) have one each.
 *
 * Every song with a mark to show has its own state object, so a progress change redraws only
 * that song's row; the entry is removed when its mark clears, so the table holds only the songs
 * the download flow is handling, not every track row that was drawn. The
 * download flow ([com.music.spotui.di.SongPlayer.downloadSong]) reports running, progress and
 * the outcome; the download panel reports which songs wait in its queue and the list's totals.
 * Updates may come from any thread and are applied on the main thread.
 */
open class DownloadBoard {

    /** Where a song is in the download flow. */
    enum class Phase { QUEUED, RUNNING, DONE, FAILED }

    /** What is being done for a song that is on its way. */
    @Immutable
    sealed interface Work {
        /** Nothing is sent for the song at the moment. It goes on by itself. */
        sealed interface Idle : Work

        /** [source] is asked for the song, for a [lossless] file or a compressed one, or sends it once there is progress. */
        data class From(val source: String, val lossless: Boolean = false) : Work

        /** [source] takes no requests at the moment and is asked again at [untilMs], in milliseconds since the epoch. */
        data class Waiting(val source: String, val untilMs: Long) : Idle

        /**
         * Other songs are on their way from the source that is asked next. [source] names it when it is
         * taken slowly because it limits its requests.
         */
        data class InLine(val source: String? = null) : Idle

        /** The phone has no connection, and the song goes on once it has one. */
        data object Offline : Idle

        /** The file of the source is complete and is converted, tagged and put into its place. */
        data object Saving : Work

        /** The file is on the phone and goes to its place. */
        data object Sending : Work
    }

    /**
     * One song's download state. [progress] is between 0 and 1, or below 0 while the size is not
     * known yet (for example while a source prepares the file). [work] is known for a running song
     * once a source is asked.
     */
    @Immutable
    data class Row(val phase: Phase, val progress: Float = -1f, val work: Work? = null)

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

    /** The songs of a list that come here in their order, a few at a time. */
    internal fun interface Queue {
        /** Begins with the next songs when there is a place for them (see [standsBack]). Called on the main thread. */
        fun goOn()
    }

    private val main = Handler(Looper.getMainLooper())
    private val rows = ConcurrentHashMap<String, MutableState<Row?>>()
    private val queues: MutableSet<Queue> = Collections.newSetFromMap(WeakHashMap())

    // The state returned for songs without an entry. Nothing writes it.
    private val idle: State<Row?> = mutableStateOf(null)

    /** The songs whose source rests. Their stage is read from here, so that the progress of others counts nothing anew. */
    private val waits = mutableStateOf<Map<String, Work.Idle>>(emptyMap())

    // Counts created entries. [row] reads it, so a reader that received [idle] (or an entry that
    // was removed since) reads [row] again once the song gets a new entry.
    private val created = mutableIntStateOf(0)
    private val running = HashSet<String>()

    /** The [reason] for which a source had no file of a song, and whether it [tellsNoFile] or only gave no answer. */
    private class Refusal(val reason: String, val tellsNoFile: Boolean)

    /** Why each source had no file of a song at its last download: by address, then by source id. */
    private val refusals = ConcurrentHashMap<String, Map<String, Refusal>>()

    // Counts the changes of [refusals], so that a page that shows them follows.
    private val refused = mutableIntStateOf(0)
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

    /** What the song [url] waits for while its source takes no requests, or null. Compose state. */
    fun waiting(url: String): Work.Waiting? = waits.value[url] as? Work.Waiting

    /** Whether the song [url] waits for a source of its own, so that the songs after it may go on. Compose state. */
    internal fun standsBack(url: String): Boolean = waits.value[url].standsBack

    private val Work?.standsBack: Boolean get() = this is Work.Waiting || this is Work.InLine && source != null

    /** Why nothing is sent for the song [url], which is on its way, at the moment, or null. Compose state. */
    fun idle(url: String): Work.Idle? = waits.value[url]

    /** Lets [queue], which is held weakly, go on whenever a song begins to wait for its source. Main thread only. */
    internal fun attach(queue: Queue) {
        queues += queue
    }

    /** Whether [url] has an entry, for tests. */
    internal fun isTracked(url: String): Boolean = rows.containsKey(url)

    /** Whether the song [url] belongs to the list download that is running. */
    internal fun inList(url: String): Boolean = batchState.value?.let { it.active && it.total > 1 && url in it.urls } == true

    /** The list download the panel is running or last ran, or null. */
    val batch: State<Batch?> get() = batchState

    /** Why the sources, by their ids, had no file of the song [url] when it was last downloaded. Compose state. */
    fun refusals(url: String): Map<String, String> {
        refused.intValue
        return refusals[url].orEmpty().mapValues { it.value.reason }
    }

    /** Whether each source that gave no file of the song [url] when it was last downloaded said that it has none. */
    internal fun allRefused(url: String): Boolean = refusals[url].orEmpty().run { isNotEmpty() && values.all { it.tellsNoFile } }

    /** Records what the download of [url] does now, as the sources are asked one after the other. */
    internal fun step(url: String, step: DownloadStep) {
        when (step) {
            is DownloadStep.InLine -> work(url, Work.InLine(step.providerId?.let(DownloadSources::nameOf)))
            DownloadStep.Offline -> work(url, Work.Offline)
            is DownloadStep.Asking -> work(url, Work.From(DownloadSources.nameOf(step.providerId), step.lossless))
            is DownloadStep.Waiting -> work(url, Work.Waiting(DownloadSources.nameOf(step.providerId), step.untilMs))
            is DownloadStep.Refused -> {
                val refusal = Refusal(SongSources.reason(step.error, step.providerId), step.error.tellsNoFile)
                refusals.merge(url, mapOf(step.providerId to refusal)) { known, new -> known + new }
                onMain { refused.intValue++ }
            }
        }
    }

    /** Records the [work] on [url]. The share that a source had sent before does not count for another one. */
    fun work(url: String, work: Work) = onMain {
        val state = rows[url] ?: return@onMain
        val current = state.value?.takeIf { it.phase == Phase.RUNNING } ?: return@onMain
        val kept = work == Work.Saving || work == Work.Sending
        state.value = current.copy(progress = if (kept) current.progress else -1f, work = work)
        waits(url, work as? Work.Idle)
        updateFraction()
        if (work.standsBack) queues.toList().forEach(Queue::goOn)
    }

    /** Marks [url] as being saved. */
    fun running(url: String) = onMain {
        if (refusals.remove(url) != null) refused.intValue++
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

    private fun waits(url: String, work: Work.Idle?) {
        if (waits.value[url] != work) waits.value = if (work == null) waits.value - url else waits.value + (url to work)
    }

    private fun set(url: String, row: Row) {
        waits(url, row.work as? Work.Idle)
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
        if (state.value === row) clear(url, state)
    }

    // Clears the mark of [url] and removes its entry. A row still holding [state] sees null.
    private fun clear(url: String, state: MutableState<Row?>) {
        if (state.value != null) state.value = null
        rows.remove(url, state)
        waits(url, null)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post { block() }
    }

    private companion object {
        const val DONE_KEEP_MS = 30_000L
        const val FAILED_KEEP_MS = 10L * 60L * 1000L
    }
}
