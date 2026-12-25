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

import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.DownloadBatch.Status

/** How far a song of the download sheet is, which its row shows and the filters go by. */
internal enum class SongStage { NOT_SAVED, QUEUED, RUNNING, WAITING, FAILED, SAVED }

/** What the sheet of a list download counts. A song that waits for a lossless copy is [saved] already. */
internal data class DownloadTotals(
    val total: Int = 0,
    val saved: Int = 0,
    val running: Int = 0,
    val waiting: Int = 0,
    val failed: Int = 0,
    val notSaved: Int = 0,
    val stopped: Int = 0,
    /** The source that all songs on their way wait for, when no other one is at work. */
    val resting: DownloadBoard.Work.Waiting? = null,
) {
    /** Songs that a tap on the main button still has to get. */
    val left: Int get() = total - saved - failed
}

/** The songs of the list that the sheet shows. */
internal enum class DownloadFilter(val label: String) {
    ALL("All"),
    DOWNLOADING("Downloading"),
    WAITING("Waiting"),
    FAILED("Failed"),
    LOSSLESS("Lossless"),
    LOSSY("Lossy");

    /** Whether a song at [stage] whose file came from [source] is among them. */
    fun takes(stage: SongStage, source: DownloadSources.Source?): Boolean = when (this) {
        ALL -> true
        DOWNLOADING -> stage == SongStage.RUNNING
        WAITING -> stage == SongStage.WAITING || stage == SongStage.QUEUED
        FAILED -> stage == SongStage.FAILED
        LOSSLESS -> stage == SongStage.SAVED && source?.trueLossless == true
        LOSSY -> stage == SongStage.SAVED && source?.trueLossless == false
    }
}

/** How far [item] is. A song that has its turn, but for which nothing is sent at the moment, is waiting. */
internal fun DownloadBatch.stageOf(item: DownloadBatch.Item): SongStage = when (item.status) {
    Status.RUNNING -> if (place.board.idle(item.url) != null) SongStage.WAITING else SongStage.RUNNING
    Status.QUEUED -> if (started) SongStage.QUEUED else SongStage.NOT_SAVED
    Status.CANCELLED, Status.REMOVED -> SongStage.NOT_SAVED
    Status.FAILED -> if (item.waitingRetry) SongStage.WAITING else SongStage.FAILED
    Status.DONE, Status.SKIPPED -> SongStage.SAVED
}

/** Counts the songs of the list. */
internal fun DownloadBatch.totals(): DownloadTotals {
    var saved = 0
    var stopped = 0
    val stages = IntArray(SongStage.entries.size)
    var resting: DownloadBoard.Work.Waiting? = null
    for (item in items) {
        if (item.saved) saved++
        if (item.status == Status.CANCELLED) stopped++
        val stage = stageOf(item)
        stages[stage.ordinal]++
        if (stage != SongStage.WAITING) continue
        val rest = place.board.waiting(item.url) ?: continue
        if (resting == null || rest.untilMs < resting.untilMs) resting = rest
    }
    val running = stages[SongStage.RUNNING.ordinal]
    return DownloadTotals(
        total = items.size,
        saved = saved,
        running = running,
        waiting = stages[SongStage.WAITING.ordinal] + stages[SongStage.QUEUED.ordinal],
        failed = stages[SongStage.FAILED.ordinal],
        notSaved = stages[SongStage.NOT_SAVED.ordinal],
        stopped = stopped,
        resting = resting.takeIf { running == 0 },
    )
}

/** How many of [all] songs are [done], which changes only when one begins or ends, and those on their way. */
internal class DownloadParts(val all: Int, val done: Int, val running: List<DownloadBatch.Item>)

internal fun DownloadBatch.parts(): DownloadParts {
    // During a search for lossless copies the share is that of its songs.
    val copies = upgradeItems
    val songs = copies.ifEmpty { items }
    val (running, others) = songs.partition { it.status == Status.RUNNING }
    return DownloadParts(songs.size, others.count { if (copies.isEmpty()) it.saved else !it.upgrading }, running)
}

/** The share of the list that is saved, with what has arrived of the songs on their way. */
internal fun DownloadBatch.share(parts: DownloadParts = parts()): Float {
    val arrived = parts.running.fold(0f) { sum, item -> sum + (place.board.row(item.url).value?.progress ?: 0f).coerceAtLeast(0f) }
    return if (parts.all == 0) 0f else (parts.done + arrived) / parts.all
}
