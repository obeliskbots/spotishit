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
package com.music.spotui.stream

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.showDownloadSheet
import java.util.concurrent.Executors

/**
 * Downloads a list of songs (a playlist, Liked Songs or an album) and shows its progress in the
 * download sheet ([showDownloadSheet]).
 *
 * The list is saved a few songs at a time through [SongPlayer.downloadSong], which asks the
 * download order of the listener's quality tier. The batch keeps running when the sheet is
 * hidden; the list header and track rows follow it through [DownloadActivity]. Opening the sheet
 * again for the same list shows the batch that is running or last ran, and another list opens
 * its own batch even while an earlier one is still downloading.
 */
object DownloadPanel {

    /** Songs saved at the same time on an unmetered network, and on a metered one. */
    private const val PARALLEL_UNMETERED = 3
    private const val PARALLEL_METERED = 2
    private const val TAG = "SpotishitDownloads"

    private val scanner = Executors.newSingleThreadExecutor { r -> Thread(r, "Spotishit-download-scan").apply { isDaemon = true } }
    /**
     * The list downloads the sheet can show, oldest first: every batch that is still running, and
     * the batch opened last. Each list has its own batch, so opening the sheet for a second list
     * while the first one downloads shows the second list. Main thread only.
     */
    private val batches = ArrayList<DownloadBatch>()

    /**
     * Shows the sheet for [tracks]. [savedIds] are the songs the screen already knows are saved;
     * when null the batch checks the disk itself. For a list that can be kept downloaded, pass
     * [keepKind] ([KeptDownloads.PLAYLIST] with the playlist id, or [KeptDownloads.LIKED]); the
     * sheet then offers "Keep it downloaded", on unless the listener switched it off for this list
     * before. [title] names the list in the sheet; [keepName] is used when it is null.
     */
    @JvmStatic
    @JvmOverloads
    fun show(
        context: Context,
        tracks: List<SongsModel>,
        savedIds: Set<Int>?,
        keepKind: String? = null,
        keepId: String? = null,
        keepName: String? = null,
        keepCover: String? = null,
        title: String? = null,
    ) {
        val activity = activityOf(context) as? ComponentActivity ?: return
        if (activity.isFinishing || tracks.isEmpty()) return
        // The same list shows the batch that is running or last ran; another list gets its own.
        val batch = batches.lastOrNull { it.matches(tracks) }
            ?: DownloadBatch(activity.applicationContext, tracks).also { created ->
                // Batches that are not running and are not this list are no longer shown.
                batches.removeAll { !it.started || it.finished }
                batches += created
                if (savedIds == null) created.scan() else created.applySaved(savedIds)
            }
        if (keepKind != null && !keepId.isNullOrEmpty()) {
            if (batch.keepKind != keepKind || batch.keepId != keepId) {
                batch.keepWanted = KeptDownloads.isKept(batch.app, keepKind, keepId) ||
                    !KeptDownloads.declined(batch.app, keepKind, keepId)
            }
            batch.keepKind = keepKind
            batch.keepId = keepId
            batch.keepName = keepName.orEmpty()
            batch.keepCover = keepCover.orEmpty()
        }
        (title ?: keepName)?.takeIf { it.isNotBlank() }?.let { batch.title = it }
        if (batch.cover.isBlank()) {
            batch.cover = keepCover?.takeIf { it.isNotBlank() } ?: tracks.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty()
        }
        showDownloadSheet(activity, batch)
    }

    /** How many songs to save at once: three on Wi-Fi and other unmetered networks, else two. */
    internal fun parallelFor(app: Context): Int = try {
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivity != null && !connectivity.isActiveNetworkMetered) PARALLEL_UNMETERED else PARALLEL_METERED
    } catch (_: RuntimeException) {
        PARALLEL_METERED
    }

    internal fun runScan(task: Runnable) = scanner.execute(task)

    internal fun log(message: String, error: Throwable? = null) {
        if (error == null) Log.i(TAG, message) else Log.w(TAG, message, error)
    }

    private fun activityOf(context: Context): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }
}

/**
 * One list download: its songs, the state of each, and the queue that saves them. Every field
 * the sheet draws is Compose state, so the sheet redraws only what changed. All changes happen on
 * the main thread.
 */
internal class DownloadBatch(val app: Context, tracks: List<SongsModel>) {

    /** Where a song of the batch is. SKIPPED songs were saved before the batch started. */
    enum class Status { QUEUED, RUNNING, DONE, SKIPPED, FAILED, CANCELLED }

    /**
     * One song of the batch. [upgrading] marks a saved song that is queued or running for a
     * lossless copy (see [upgrade]); it stays saved throughout. [note] explains the outcome of
     * such a request when no lossless copy was found.
     */
    inner class Item(val song: SongsModel) {
        val url: String = song.url
        var status by mutableStateOf(Status.QUEUED)
        var error by mutableStateOf<String?>(null)
        var upgrading by mutableStateOf(false)
        var note by mutableStateOf<String?>(null)
        /** Automatic retries made for this song since the listener last started the download. */
        var autoTries = 0
        /** Identifies the pending automatic retry, so a stopped or restarted song ignores an old one. */
        var retryToken = 0

        /** True while the song waits for its automatic retry (see [scheduleRetry]). */
        val waitingRetry: Boolean get() = status == Status.FAILED && error == RETRY_NOTE
    }

    private val main = Handler(Looper.getMainLooper())
    private val tracks: List<SongsModel> = tracks.toList()
    val items: List<Item>
    /** The addresses of every song in the batch, shared with the marks on list rows. */
    val urls: Set<String>

    var scanned by mutableStateOf(false)
    var scanFailed by mutableStateOf(false)
    var started by mutableStateOf(false)
    var cancelled by mutableStateOf(false)
    /** True while saved songs of the list are being removed. */
    var removing by mutableStateOf(false)
    /** Songs being saved right now. */
    var flying by mutableIntStateOf(0)
        private set
    private var next = 0
    private var parallel = 2
    /** Set once the list header was told about this batch, so later changes keep it current. */
    private var published = false
    /** Failed songs waiting for their automatic retry (see [scheduleRetry]). */
    var retrying by mutableIntStateOf(0)
        private set
    /** Set once the batch asked for lossless copies on its own after a run (see [maybeAutoUpgrade]). */
    private var autoUpgraded = false

    /** The list's name and cover for the sheet header. */
    var title by mutableStateOf("")
    var cover by mutableStateOf("")

    /** The list this batch downloads when it can be kept downloaded; null otherwise. */
    var keepKind: String? = null
    var keepId: String? = null
    var keepName: String = ""
    var keepCover: String = ""
    /** The state of the "Keep it downloaded" switch. */
    var keepWanted by mutableStateOf(false)

    /**
     * The first source in the Downloads order that delivers lossless audio, by name, or null when
     * the download quality is not lossless or no such source is installed (see [checkQuality]).
     */
    var losslessSource by mutableStateOf<String?>(null)
        private set
    /** Addresses of the saved songs whose files hold compressed (lossy) audio. */
    var lossy by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Addresses already asked for a lossless copy by this batch, so they are not offered again. */
    private var upgradeTried by mutableStateOf<Set<String>>(emptySet())
    /** The songs of the last lossless copy run, and how many of them got one. */
    var upgradeItems by mutableStateOf<List<Item>>(emptyList())
        private set
    var upgradedCount by mutableIntStateOf(0)
        private set

    init {
        val seen = LinkedHashSet<String>()
        items = tracks.filter { it.url.isNotBlank() && seen.add(it.url) }.map { Item(it) }
        urls = seen
    }

    fun matches(offered: List<SongsModel>): Boolean =
        tracks.size == offered.size && tracks.indices.all { tracks[it].url == offered[it].url }

    /** Checks which songs are already saved, on a background thread. */
    fun scan() {
        scanFailed = false
        DownloadPanel.runScan {
            try {
                val saved = downloadedTrackIds(app, tracks)
                main.post { applySaved(saved) }
            } catch (error: RuntimeException) {
                DownloadPanel.log("Unable to check saved tracks", error)
                main.post { scanFailed = true }
            }
        }
    }

    fun applySaved(saved: Set<Int>) {
        for (item in items) if (item.song.id in saved && item.status == Status.QUEUED) item.status = Status.SKIPPED
        scanned = true
        publish()
        checkQuality()
    }

    /**
     * Finds, on a background thread, which saved songs hold lossy audio and whether a source in
     * the Downloads order can deliver lossless audio. Songs saved by a source with a record use
     * the record; other files are judged by their format.
     */
    fun checkQuality() {
        val saved = items.filter { it.status == Status.DONE || it.status == Status.SKIPPED }.map { it.song }
        DownloadPanel.runScan {
            val source = runCatching { PluginRoutes.losslessDownloadSource(app) }.getOrNull()
            val found = if (source == null) emptySet() else runCatching { lossyOf(saved) }.getOrDefault(emptySet())
            main.post {
                losslessSource = source
                lossy = found
                maybeAutoUpgrade()
            }
        }
    }

    /**
     * After a run that saved songs, asks once for lossless copies of the saved songs that hold
     * compressed audio, when a source in the Downloads order delivers lossless audio. A lossless
     * source that was busy or waiting during the run may have the song now; a song with no
     * lossless copy keeps its saved file.
     */
    private fun maybeAutoUpgrade() {
        if (autoUpgraded || !started || cancelled || !finished || losslessSource == null) return
        if (upgradeOffer == 0) return
        autoUpgraded = true
        DownloadPanel.log("asking for lossless copies of $upgradeOffer song(s) saved in a compressed format")
        upgrade()
    }

    private fun lossyOf(songs: List<SongsModel>): Set<String> {
        val records = DownloadSources.all(app)
        val out = HashSet<String>()
        for (song in songs) {
            val lossless = records[song.url]?.lossless ?: run {
                val path = com.music.spotui.data.preferences.downloadedPathForQuery(app, song.url)
                    ?: DownloadRecognition.recognizedPath(app, song, null, false)
                DownloadSources.formatOfFile(path)?.second
            } ?: continue
            if (!lossless) out += song.url
        }
        return out
    }

    /** Saved lossy songs that a lossless copy run would ask for. */
    val upgradeOffer: Int
        get() = items.count {
            (it.status == Status.DONE || it.status == Status.SKIPPED) && it.url in lossy && it.url !in upgradeTried
        }

    /**
     * Asks for lossless copies of the saved songs that hold lossy audio. Each song keeps its file
     * until a lossless one replaces it, so a song with no lossless copy simply stays as it was.
     * Runs only when the batch has nothing else to download.
     */
    fun upgrade() {
        if (active || removing || losslessSource == null) return
        if (items.any { it.status == Status.QUEUED || it.status == Status.CANCELLED }) return
        val targets = items.filter {
            (it.status == Status.DONE || it.status == Status.SKIPPED) && it.url in lossy && it.url !in upgradeTried
        }
        if (targets.isEmpty()) return
        for (item in targets) {
            item.upgrading = true
            item.note = null
            item.status = Status.QUEUED
        }
        upgradeTried = upgradeTried + targets.map { it.url }
        upgradeItems = targets
        upgradedCount = 0
        started = true
        cancelled = false
        next = 0
        parallel = DownloadPanel.parallelFor(app)
        DownloadActivity.queued(targets.map { it.url })
        pump()
        publish()
    }

    fun count(status: Status): Int = items.count { it.status == status }

    /** Songs on the phone; a song waiting for a lossless copy is still saved. */
    val savedCount: Int get() = items.count { it.status == Status.DONE || it.status == Status.SKIPPED || it.upgrading }

    /** True when nothing is queued, running or waiting for an automatic retry. */
    val finished: Boolean get() = scanned && flying == 0 && retrying == 0 && items.none { it.status == Status.QUEUED }

    /** True while songs are queued, being saved or waiting for an automatic retry. */
    val active: Boolean get() = flying > 0 ||
        (!cancelled && started && (retrying > 0 || items.any { it.status == Status.QUEUED }))

    /** Starts saving the songs that are not saved yet. */
    fun start() {
        if (!scanned || started) return
        upgradeItems = emptyList()
        for (item in items) {
            item.autoTries = 0
            if (item.status == Status.CANCELLED) item.status = Status.QUEUED
        }
        started = true
        cancelled = false
        autoUpgraded = false
        resumeKept()
        next = 0
        parallel = DownloadPanel.parallelFor(app)
        applyKeep()
        DownloadActivity.queued(urlsWith(Status.QUEUED))
        pump()
        publish()
    }

    /**
     * Stops the batch at once: songs being saved are stopped and end as not saved, queued songs
     * and songs waiting for an automatic retry are left for Resume, and a kept list's automatic
     * downloads pause until the listener resumes this download.
     */
    fun stop() {
        cancelled = true
        val kept = ArrayList<String>()
        val inFlight = ArrayList<String>()
        for (item in items) {
            if (item.status == Status.RUNNING) inFlight += item.url
            // A pending automatic retry no longer applies.
            item.retryToken++
            if (item.waitingRetry) {
                item.status = Status.CANCELLED
                item.error = null
                continue
            }
            if (item.status != Status.QUEUED) continue
            if (item.upgrading) {
                // A song waiting for a lossless copy keeps its saved file.
                item.upgrading = false
                item.status = Status.SKIPPED
                kept += item.url
            } else {
                item.status = Status.CANCELLED
            }
        }
        retrying = 0
        DownloadActivity.unqueued(urlsWith(Status.CANCELLED) + kept)
        val kind = keepKind
        val id = keepId
        if (kind != null && id != null && KeptDownloads.isKept(app, kind, id)) {
            KeptDownloads.setPaused(app, kind, id, true)
        }
        // Downloads already in progress are stopped too; each ends through [finish].
        SongPlayer.cancelDownloads(inFlight + urlsWith(Status.CANCELLED))
        publish()
    }

    /** Lets a kept list download on its own again after the listener restarted its download. */
    private fun resumeKept() {
        val kind = keepKind ?: return
        val id = keepId ?: return
        KeptDownloads.setPaused(app, kind, id, false)
    }

    /** Continues a stopped batch; with [retryFailures] failed songs are tried again too. */
    fun resume(retryFailures: Boolean) {
        if (flying > 0) return
        for (item in items) {
            if (item.status == Status.CANCELLED || (retryFailures && item.status == Status.FAILED)) {
                item.status = Status.QUEUED
                item.error = null
                item.autoTries = 0
            }
        }
        cancelled = false
        started = true
        autoUpgraded = false
        resumeKept()
        upgradeItems = emptyList()
        next = 0
        parallel = DownloadPanel.parallelFor(app)
        DownloadActivity.queued(urlsWith(Status.QUEUED))
        pump()
        publish()
    }

    /** Tries one failed song again. */
    fun retry(item: Item) {
        if (item.status != Status.FAILED) return
        if (item.waitingRetry) retrying = (retrying - 1).coerceAtLeast(0)
        item.retryToken++
        item.status = Status.QUEUED
        item.error = null
        item.autoTries = 0
        started = true
        cancelled = false
        resumeKept()
        next = 0
        DownloadActivity.queued(listOf(item.url))
        pump()
        publish()
    }

    /** Saves the "Keep it downloaded" choice for this batch's list. */
    fun applyKeep() {
        val kind = keepKind ?: return
        val id = keepId ?: return
        if (keepWanted) KeptDownloads.keep(app, kind, id, keepName, keepCover)
        else KeptDownloads.decline(app, kind, id)
    }

    /**
     * Removes the saved songs of the list from the phone. Keeping the list downloaded is switched
     * off first, so the songs do not download again on their own. [ask] shows the system request
     * for files the app may not remove by itself and reports whether the listener approved it.
     * [done] gets the number of songs removed.
     */
    fun removeSaved(ask: (android.content.IntentSender, (Boolean) -> Unit) -> Unit, done: (Int) -> Unit) {
        if (removing || flying > 0) return
        val songs = items.filter { it.status == Status.DONE || it.status == Status.SKIPPED }.map { it.song }
        if (songs.isEmpty()) return
        removing = true
        val kind = keepKind
        val id = keepId
        if (kind != null && id != null) {
            KeptDownloads.forget(app, kind, id)
            keepWanted = false
        }
        DownloadPanel.runScan {
            val outcome = runCatching { DownloadDeletion.delete(app, DownloadDeletion.targetsFor(app, songs)) }
                .onFailure { DownloadPanel.log("Removing downloads failed", it) }
                .getOrNull()
            main.post {
                if (outcome == null) {
                    removing = false
                    done(0)
                    return@post
                }
                val sender = outcome.approval
                if (sender == null) {
                    afterRemoval(outcome.removed, done)
                } else {
                    ask(sender) { approved ->
                        if (!approved) {
                            afterRemoval(outcome.removed, done)
                        } else {
                            DownloadPanel.runScan {
                                val more = DownloadDeletion.approved(app, outcome.waiting)
                                main.post { afterRemoval(outcome.removed + more, done) }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Marks the songs that are gone as not saved and checks the disk again. */
    private fun afterRemoval(removed: Int, done: (Int) -> Unit) {
        DownloadPanel.runScan {
            val saved = runCatching { downloadedTrackIds(app, tracks) }.getOrDefault(emptySet())
            main.post {
                for (item in items) {
                    if ((item.status == Status.DONE || item.status == Status.SKIPPED) && item.song.id !in saved) {
                        item.status = Status.QUEUED
                    }
                }
                started = false
                cancelled = false
                removing = false
                upgradeItems = emptyList()
                publish()
                checkQuality()
                done(removed)
            }
        }
    }

    private fun urlsWith(status: Status): List<String> = items.filter { it.status == status }.map { it.url }

    private fun pump() {
        while (!cancelled && flying < parallel && next < items.size) {
            val item = items[next++]
            if (item.status != Status.QUEUED) continue
            item.status = Status.RUNNING
            flying++
            if (item.upgrading) {
                SongPlayer.upgradeSong(item.song, app) { upgraded, note ->
                    main.post { finishUpgrade(item, upgraded, note) }
                }
            } else {
                SongPlayer.downloadSong(item.song, app, false) { saved ->
                    main.post { finish(item, saved) }
                }
            }
        }
    }

    private fun finish(item: Item, saved: Boolean) {
        if (item.status != Status.RUNNING) return
        flying--
        when {
            saved -> item.status = Status.DONE
            cancelled -> {
                // Stopped by the listener: the song waits for Resume and its row shows no failure.
                item.status = Status.CANCELLED
                item.error = null
                DownloadActivity.forget(item.url)
            }
            item.autoTries < RETRY_DELAYS_MS.size -> scheduleRetry(item)
            else -> {
                item.status = Status.FAILED
                item.error = SongPlayer.downloadFailure(item.url)
            }
        }
        pump()
        publish()
        if (finished) checkQuality()
    }

    /**
     * Tries a failed song again on its own after a pause that grows with each try
     * ([RETRY_DELAYS_MS]). A source that was busy, rate limited or waiting for a check often has
     * the song a little later, and the other sources in the Downloads order are asked again too,
     * so a Lossless download keeps trying for a lossless file. The song shows as waiting meanwhile.
     */
    private fun scheduleRetry(item: Item) {
        val wait = RETRY_DELAYS_MS[item.autoTries]
        item.autoTries++
        item.status = Status.FAILED
        item.error = RETRY_NOTE
        val token = ++item.retryToken
        retrying++
        DownloadPanel.log("'${item.song.title}' not saved (${SongPlayer.downloadFailure(item.url)}); try ${item.autoTries} in ${wait / 1000} s")
        main.postDelayed({
            if (item.retryToken != token || !item.waitingRetry) return@postDelayed
            retrying = (retrying - 1).coerceAtLeast(0)
            if (cancelled) {
                item.status = Status.CANCELLED
                item.error = null
                publish()
                return@postDelayed
            }
            item.status = Status.QUEUED
            item.error = null
            next = 0
            DownloadActivity.queued(listOf(item.url))
            pump()
            publish()
        }, wait)
    }

    /** Ends a lossless copy request: the song is saved either way, with a lossless file or its old one. */
    private fun finishUpgrade(item: Item, upgraded: Boolean, note: String?) {
        if (item.status != Status.RUNNING) return
        flying--
        item.upgrading = false
        if (upgraded) {
            item.status = Status.DONE
            upgradedCount++
            lossy = lossy - item.url
        } else {
            item.status = Status.SKIPPED
            // A request the listener stopped leaves the song as it was, with no note.
            item.note = if (cancelled) null else note ?: "No lossless copy found · kept the saved file"
            // A source that needs its sign-in renewed did not answer for the song; after the
            // listener signs in again the song is offered once more.
            if (note != null) upgradeTried = upgradeTried - item.url
        }
        pump()
        publish()
    }

    /**
     * Publishes the batch totals to [DownloadActivity], which draws the list's download button and
     * the marks on its rows while the sheet is hidden.
     */
    private companion object {
        /** Waits before each automatic retry of a failed song: about half an hour in all. */
        val RETRY_DELAYS_MS = longArrayOf(15_000L, 45_000L, 120_000L, 300_000L, 600_000L, 600_000L)

        /** The note a song shows while it waits for its automatic retry. */
        const val RETRY_NOTE = "Not found yet · trying the sources again soon"
    }

    private fun publish() {
        if (!started && !published) return
        published = true
        DownloadActivity.batchChanged(urls, items.size, savedCount, count(Status.FAILED), active)
    }
}
