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
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.DownloadPlace
import com.music.spotui.downloads.KeptDownloadSync
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.PhonePlace
import com.music.spotui.downloads.showDownloadSheet
import com.music.spotui.threads.Workers
import com.music.spotui.update.AppNotice

/**
 * Downloads a list of songs (a playlist, Liked Songs or an album) and shows its progress in the
 * download sheet ([showDownloadSheet]).
 *
 * The list is saved a few songs at a time to its [DownloadPlace], which is the phone or Google Drive;
 * both ask the download order of the listener's quality tier. The batch keeps running when the sheet
 * is hidden; the list header and track rows follow it through [DownloadPlace.board]. Opening the sheet
 * again for the same list shows the batch that is running or last ran, and another list opens
 * its own batch even while an earlier one is still downloading.
 */
object DownloadPanel {

    private const val TAG = "SpotishitDownloads"

    private val scanner = Workers.single("Spotishit-download-scan")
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
     * before. [title] names the list in the sheet; [keepName] is used when it is null. A list that is
     * still being read is not [whole]; the page passes on the rest with [follow].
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
        whole: Boolean = true,
    ) = show(PhonePlace, context, tracks, savedIds, keepKind, keepId, keepName, keepCover, title, whole)

    /** The same for songs that go to [place]. */
    internal fun show(
        place: DownloadPlace,
        context: Context,
        tracks: List<SongsModel>,
        savedIds: Set<Int>? = null,
        keepKind: String? = null,
        keepId: String? = null,
        keepName: String? = null,
        keepCover: String? = null,
        title: String? = null,
        whole: Boolean = true,
    ) {
        val activity = activityOf(context) as? ComponentActivity ?: return
        if (activity.isFinishing || tracks.isEmpty()) return
        // The same list shows the batch that is running or last ran; another list gets its own.
        val batch = batches.lastOrNull { it.place == place && it.matches(tracks) }?.also { it.lookAgain() }
            ?: DownloadBatch(activity.applicationContext, place, tracks).also { created ->
                // Batches that are not running and are not this list are no longer shown.
                batches.removeAll { !it.started || it.finished }
                batches += created
                if (savedIds == null) created.scan() else created.applySaved(savedIds)
            }
        if (keepKind != null && !keepId.isNullOrEmpty()) {
            if (batch.keepKind != keepKind || batch.keepId != keepId) {
                batch.keepWanted = place.lists.isKept(batch.app, keepKind, keepId) ||
                    !place.lists.declined(batch.app, keepKind, keepId)
            }
            batch.keepKind = keepKind
            batch.keepId = keepId
            batch.keepName = keepName.orEmpty()
            batch.keepCover = keepCover.orEmpty()
        }
        batch.growing = !whole
        (title ?: keepName)?.takeIf { it.isNotBlank() }?.let { batch.title = it }
        if (batch.cover.isBlank()) {
            batch.cover = keepCover?.takeIf { it.isNotBlank() } ?: tracks.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty()
        }
        showDownloadSheet(batch)
    }

    /** The running list with which the song [url] is on its way to the place of [board], or null. */
    internal fun runningList(board: DownloadBoard, url: String): DownloadBatch? =
        batches.lastOrNull { it.place.board === board && it.active && url in it.urls }

    /** Shows the sheet of [batch] again. */
    internal fun reopen(context: Context, batch: DownloadBatch) {
        val activity = activityOf(context) as? ComponentActivity ?: return
        if (!activity.isFinishing) showDownloadSheet(batch)
    }

    /**
     * Adds the songs of the list [kind] and [id] that came after its sheet was opened. [songs] are the
     * rows that its page has now, and more of them follow unless they are [whole].
     */
    fun follow(kind: String, id: String, songs: List<SongsModel>, whole: Boolean) {
        for (batch in batches) if (batch.growing && batch.keepKind == kind && batch.keepId == id) batch.follow(songs, whole)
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
 * One list download: its songs, the state of each, and the queue that saves them one after the
 * other. Every field the sheet draws is Compose state, so the sheet redraws only what changed. All
 * changes happen on the main thread.
 */
internal class DownloadBatch(val app: Context, val place: DownloadPlace, tracks: List<SongsModel>) : DownloadBoard.Queue {

    /** Where a song of the batch is. SKIPPED songs were saved before the batch started, and REMOVED ones were taken out since. */
    enum class Status { QUEUED, RUNNING, DONE, SKIPPED, FAILED, CANCELLED, REMOVED }

    /** The source that the listener wants a song from; null stands for the usual order. */
    class Choice(val providerId: String?)

    /**
     * One song of the batch. [upgrading] marks a saved song that is queued or running for another
     * file (see [upgrade] and [from]); it stays saved throughout. [note] explains the outcome of
     * such a request when the song kept its file.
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

        /** The source that the listener picked last. */
        var picked: Choice? = null

        /** The source that is asked as soon as the running request has ended. */
        var next: Choice? = null
        /** Set when the listener stopped the song, which then shows no failure. */
        var stopped by mutableStateOf(false)
        /** True while the saved song is being removed (see [remove]). */
        var removing by mutableStateOf(false)

        /** Whether the song is saved, whatever is done for it at the moment. */
        val saved: Boolean get() = upgrading || status == Status.DONE || status == Status.SKIPPED

        /** True while the song waits for its automatic retry (see [scheduleRetry]). */
        val waitingRetry: Boolean get() = status == Status.FAILED && error == RETRY_NOTE

        /** Why the last try failed, for the time until the next one, or null when that tells no more than [error]. */
        var reason by mutableStateOf<String?>(null)
    }

    private val main = Handler(Looper.getMainLooper())
    private var tracks: List<SongsModel> = tracks.toList()
    var items by mutableStateOf<List<Item>>(emptyList())
        private set
    /** The addresses of every song in the batch, shared with the marks on list rows. */
    var urls: Set<String>
        private set
    /** Whether the list was still being read when the sheet was opened, so that [follow] adds the rest. */
    var growing = false

    var scanned by mutableStateOf(false)
    var scanFailed by mutableStateOf(false)
    var started by mutableStateOf(false)
    var cancelled by mutableStateOf(false)
    /** True while saved songs of the list are being removed. */
    var removing by mutableStateOf(false)
    /** Songs on their way: the one that is saved now, and those that wait for their source. */
    var flying by mutableIntStateOf(0)
        private set
    private var next = 0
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
        place.board.attach(this)
    }

    fun matches(offered: List<SongsModel>): Boolean =
        tracks.size == offered.size && tracks.indices.all { tracks[it].url == offered[it].url }

    /**
     * Takes in those of the [offered] songs that are not in the batch yet. A download that was started
     * goes on with them, and one that was stopped keeps them for Resume.
     */
    fun follow(offered: List<SongsModel>, whole: Boolean) {
        growing = !whole
        val fitting = offered.filter(place::hasPlace)
        val more = fitting.filter { it.url.isNotBlank() && it.url !in urls }.distinctBy { it.url }
        if (more.isEmpty()) return
        tracks = fitting
        urls = urls + more.map { it.url }
        DownloadPanel.runScan {
            val saved = runCatching { place.saved(app, more) }.getOrDefault(emptySet())
            main.post {
                val added = more.map { Item(it) }
                for (item in added) {
                    if (item.song.id in saved) item.status = Status.SKIPPED else if (cancelled) item.status = Status.CANCELLED
                }
                items = items + added
                if (started && !cancelled) {
                    place.board.queued(added.filter { it.status == Status.QUEUED }.map { it.url })
                    pump()
                }
                publish()
                checkQuality()
            }
        }
    }

    /** Checks which songs are already saved, on a background thread. */
    fun scan() {
        scanFailed = false
        DownloadPanel.runScan {
            try {
                val saved = place.saved(app, tracks)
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
     * Looks again which songs are there when nothing is under way: some may have been removed since,
     * for example on the Downloads page, and others saved on their own.
     */
    fun lookAgain() {
        if (!scanned || active || removing) return
        DownloadPanel.runScan {
            val saved = runCatching { place.saved(app, tracks) }.getOrNull() ?: return@runScan
            main.post {
                if (active || removing) return@post
                val (kept, others) = items.partition { it.status == Status.DONE || it.status == Status.SKIPPED }
                val gone = kept.filter { it.song.id !in saved }
                val came = others.filter { it.song.id in saved }
                if (gone.isEmpty() && came.isEmpty()) return@post
                for (item in came) {
                    item.status = Status.SKIPPED
                    item.error = null
                }
                if (gone.isNotEmpty()) {
                    for (item in gone) item.status = Status.QUEUED
                    started = false
                    cancelled = false
                    upgradeItems = emptyList()
                }
                publish()
                checkQuality()
            }
        }
    }

    /**
     * Finds, on a background thread, which saved songs hold lossy audio and whether a source in
     * the Downloads order can deliver lossless audio.
     */
    fun checkQuality() {
        val saved = items.filter { it.status == Status.DONE || it.status == Status.SKIPPED }.map { it.song }
        DownloadPanel.runScan {
            val source = runCatching { place.losslessSource(app) }.getOrNull()
            val found = if (source == null) emptySet() else runCatching { place.compressed(app, saved) }.getOrDefault(emptySet())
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
     * source that was busy or waiting during the run may have the song now; one that said that it
     * has no such file is not asked again. A song with no lossless copy keeps its saved file.
     */
    private fun maybeAutoUpgrade() {
        if (autoUpgraded || !started || cancelled || !finished || losslessSource == null) return
        upgradeTried = upgradeTried + items.filter { it.status == Status.DONE && place.board.allRefused(it.url) }.map { it.url }
        if (upgradeOffer == 0) return
        autoUpgraded = true
        DownloadPanel.log("asking for lossless copies of $upgradeOffer song(s) saved in a compressed format")
        upgrade()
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
        place.board.queued(targets.map { it.url })
        pump()
        publish()
    }

    fun count(status: Status): Int = items.count { it.status == status }

    /** Songs on the phone; a song waiting for a lossless copy is still saved. */
    val savedCount: Int get() = items.count { it.saved }

    /** True when nothing is queued, running or waiting for an automatic retry. */
    val finished: Boolean get() = scanned && flying == 0 && retrying == 0 && items.none { it.status == Status.QUEUED }

    /** True while songs are queued, being saved or waiting for an automatic retry. */
    val active: Boolean get() = flying > 0 ||
        (!cancelled && started && (retrying > 0 || items.any { it.status == Status.QUEUED }))

    /** True from the listener's Stop until the last song on its way has ended. */
    val stopping: Boolean get() = items.any { it.status == Status.RUNNING && it.stopped }

    /** Starts saving the songs that are not saved yet. */
    fun start() {
        if (!scanned || started) return
        upgradeItems = emptyList()
        for (item in items) {
            item.autoTries = 0
            if (item.status == Status.CANCELLED || item.status == Status.REMOVED) item.status = Status.QUEUED
        }
        started = true
        cancelled = false
        autoUpgraded = false
        resumeKept()
        next = 0
        applyKeep()
        place.chosenToo(app, items.filter { it.status == Status.SKIPPED }.map { it.song })
        place.board.queued(urlsWith(Status.QUEUED))
        pump()
        publish()
    }

    /**
     * Stops the batch at once: songs being saved are stopped and end as not saved, queued songs
     * and songs waiting for an automatic retry are left for Resume, and a kept list's automatic
     * downloads pause until the listener resumes this download. Before the list was started only the
     * songs that the listener picked are on their way, and only they are stopped.
     */
    fun stop() {
        if (!started) {
            val picked = items.filter { it.status == Status.RUNNING }
            for (item in picked) {
                item.stopped = true
                item.next = null
            }
            place.cancel(picked.map { it.url })
            return
        }
        cancelled = true
        val kept = ArrayList<String>()
        val inFlight = ArrayList<String>()
        for (item in items) {
            if (item.status == Status.RUNNING) {
                item.stopped = true
                item.next = null
                inFlight += item.url
            }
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
        place.board.unqueued(urlsWith(Status.CANCELLED) + kept)
        val kind = keepKind
        val id = keepId
        if (kind != null && id != null && place.lists.isKept(app, kind, id)) {
            place.lists.setPaused(app, kind, id, true)
        }
        // Downloads already in progress are stopped too; each ends through [finish].
        place.cancel(inFlight + urlsWith(Status.CANCELLED))
        publish()
    }

    /** Lets a kept list download on its own again after the listener restarted its download. */
    private fun resumeKept() {
        val kind = keepKind ?: return
        val id = keepId ?: return
        place.lists.setPaused(app, kind, id, false)
    }

    /** Continues a stopped batch; with [retryFailures] failed songs are tried again too. */
    fun resume(retryFailures: Boolean) {
        if (flying > 0) return
        for (item in items) {
            if (item.status == Status.CANCELLED || item.status == Status.REMOVED || (retryFailures && item.status == Status.FAILED)) {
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
        place.board.queued(urlsWith(Status.QUEUED))
        pump()
        publish()
    }

    /** Tries one failed song again. One that the listener picked from a list that was not started comes alone. */
    fun retry(item: Item) {
        if (item.status != Status.FAILED) return
        if (!started) return from(item, item.picked?.providerId)
        if (item.waitingRetry) retrying = (retrying - 1).coerceAtLeast(0)
        item.retryToken++
        item.status = Status.QUEUED
        item.error = null
        item.autoTries = 0
        started = true
        cancelled = false
        resumeKept()
        next = 0
        place.board.queued(listOf(item.url))
        pump()
        publish()
    }

    /**
     * Gets the song of [item] from the source [providerId], or in the usual order when it is null, at
     * once and whatever became of it before. A song that is on its way changes to that source, and one
     * that is saved keeps its file until the new one is there.
     */
    fun from(item: Item, providerId: String?) {
        if (removing || item.removing) return
        item.picked = Choice(providerId)
        if (item.status == Status.RUNNING) {
            item.next = item.picked
            place.cancel(listOf(item.url))
            return
        }
        if (item.waitingRetry) retrying = (retrying - 1).coerceAtLeast(0)
        item.retryToken++
        item.upgrading = item.saved
        item.status = Status.RUNNING
        item.error = null
        item.note = null
        item.stopped = false
        // A song that the listener wants from a certain source is not replaced by itself afterwards.
        if (providerId != null) upgradeTried = upgradeTried + item.url
        flying++
        place.saveFrom(app, item.song, providerId) { saved -> main.post { finishFrom(item, saved) } }
        publish()
    }

    /** Ends the request of a song from a source that the listener chose. */
    private fun finishFrom(item: Item, saved: Boolean) {
        if (item.status != Status.RUNNING) return
        flying--
        val before = item.upgrading
        item.upgrading = false
        val stopped = item.stopped || item.next != null
        when {
            saved -> {
                item.status = Status.DONE
                lossy = lossy - item.url
            }
            before -> {
                item.status = Status.SKIPPED
                item.note = if (stopped) null else place.failure(item.url)
            }
            stopped -> item.status = if (started) Status.CANCELLED else Status.QUEUED
            else -> {
                item.status = Status.FAILED
                item.error = place.failure(item.url)
            }
        }
        if (!saved && (stopped || before)) place.board.forget(item.url)
        if (changeSource(item)) return
        pump()
        publish()
        if (flying == 0) checkQuality()
    }

    /** Asks the source that the listener chose while the request of [item] was running. False without one. */
    private fun changeSource(item: Item): Boolean {
        val choice = item.next ?: return false
        item.next = null
        from(item, choice.providerId)
        return true
    }

    /** Saves the "Keep it downloaded" choice for this batch's list. */
    fun applyKeep() {
        val kind = keepKind ?: return
        val id = keepId ?: return
        if (keepWanted) place.lists.keep(app, kind, id, keepName, keepCover)
        else place.lists.decline(app, kind, id)
    }

    /**
     * Removes the saved song of [item], and a better copy of it that is on its way. It comes back when
     * the listener downloads it again. [context] is the screen, on which Android asks about a file
     * that the app may not remove by itself.
     */
    fun remove(item: Item, context: Context) {
        if (removing || item.removing || !item.saved) return
        item.removing = true
        place.remove(context, listOf(item.song)) { removed ->
            item.removing = false
            if (removed == 0) return@remove lookAgain()
            // A request for a better copy was called off with the file; its end finds the song gone.
            if (item.status == Status.RUNNING) flying--
            item.next = null
            item.upgrading = false
            item.note = null
            item.status = Status.REMOVED
            lossy = lossy - item.url
            upgradeItems = upgradeItems - item
            place.board.forget(item.url)
            pump()
            publish()
            if (finished) checkQuality()
        }
    }

    /**
     * Removes the saved songs of the list. Keeping the list downloaded is switched off first, so the
     * songs do not download again on their own. Those that another kept list has too stay. [context] is the screen, on which Android asks about
     * files that the app may not remove by itself. [done] gets the number of songs removed.
     */
    fun removeSaved(context: Context, done: (Int) -> Unit = {}) {
        if (removing || flying > 0) return
        val songs = items.filter { it.status == Status.DONE || it.status == Status.SKIPPED }.map { it.song }
        if (songs.isEmpty()) return
        removing = true
        val kind = keepKind
        val id = keepId
        if (kind != null && id != null) {
            place.lists.forget(app, kind, id)
            keepWanted = false
        }
        DownloadPanel.runScan {
            val kept = runCatching { KeptDownloadSync.knownSongs(app, place.lists.all(app)) }.getOrDefault(emptySet())
            val own = songs.filter { it.url !in kept }
            main.post {
                if (own.isEmpty()) {
                    AppNotice.success(Lang.t("Kept for another playlist"))
                    afterRemoval(0, done)
                } else {
                    place.remove(context, own) { removed -> afterRemoval(removed, done) }
                }
            }
        }
    }

    /** Marks the songs that are gone as not saved and checks the disk again. */
    private fun afterRemoval(removed: Int, done: (Int) -> Unit) {
        DownloadPanel.runScan {
            val saved = runCatching { place.saved(app, tracks) }.getOrDefault(emptySet())
            main.post {
                for (item in items) {
                    val gone = (item.status == Status.DONE || item.status == Status.SKIPPED) && item.song.id !in saved
                    // The list begins anew, also for the songs that were stopped or taken out before.
                    if (gone || item.status == Status.CANCELLED || item.status == Status.REMOVED) item.status = Status.QUEUED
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

    /**
     * Begins with the next songs while there is a place for them ([DownloadPlace.songsAtOnce]). A song
     * that waits for its source lets the following ones go ahead, up to [MOST_ON_THE_WAY] of them.
     */
    private fun pump() {
        // Before the list is started only the songs that the listener picked are fetched.
        while (started && !cancelled && flying < MOST_ON_THE_WAY && atWork < place.songsAtOnce) {
            while (next < items.size && items[next].status != Status.QUEUED) next++
            // At the end [next] stays where the songs that [follow] adds begin.
            begin(items.getOrNull(next) ?: return)
        }
    }

    /** How many songs are on their way without waiting for a source. */
    private val atWork: Int
        get() = if (flying == 0) 0 else items.count { it.status == Status.RUNNING && !place.board.standsBack(it.url) }

    private fun begin(item: Item) {
        item.status = Status.RUNNING
        item.stopped = false
        flying++
        if (item.upgrading) {
            place.upgrade(app, item.song) { upgraded, note ->
                main.post { finishUpgrade(item, upgraded, note) }
            }
        } else {
            place.save(app, item.song) { saved ->
                main.post { finish(item, saved) }
            }
        }
    }

    override fun goOn() {
        pump()
        publish()
    }

    private fun finish(item: Item, saved: Boolean) {
        if (item.status != Status.RUNNING) return
        flying--
        when {
            saved -> item.status = Status.DONE
            cancelled || item.stopped || item.next != null -> {
                // Stopped by the listener: the song waits for Resume and its row shows no failure.
                item.status = Status.CANCELLED
                item.error = null
                place.board.forget(item.url)
            }
            // Another list fetches the song: this one waits for that, which is no failed try.
            place.onItsWay(item.url) -> {
                item.reason = null
                askLater(item, RETRY_DELAYS_MS[0])
            }
            item.autoTries < RETRY_DELAYS_MS.size && place.worthAnotherTry(app, item.url) -> scheduleRetry(item)
            else -> {
                item.status = Status.FAILED
                item.error = place.failure(item.url)
            }
        }
        if (changeSource(item)) return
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
        item.reason = place.failure(item.url)?.takeIf { it !in UNTELLING }
        DownloadPanel.log("'${item.song.title}' not saved (${place.failure(item.url)}); try ${item.autoTries} in ${wait / 1000} s")
        askLater(item, wait)
    }

    /** Has [item] wait for [wait] ms and then asks for its song again. */
    private fun askLater(item: Item, wait: Long) {
        item.status = Status.FAILED
        item.error = RETRY_NOTE
        val token = ++item.retryToken
        retrying++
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
            place.board.queued(listOf(item.url))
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
            item.note = if (cancelled || item.stopped || item.next != null) null else note ?: "No lossless copy found"
            // A source that needs its sign-in renewed did not answer for the song; after the
            // listener signs in again the song is offered once more.
            if (note != null) upgradeTried = upgradeTried - item.url
        }
        if (changeSource(item)) return
        pump()
        publish()
    }

    /**
     * Publishes the batch totals to the board, which draws the list's download button and
     * the marks on its rows while the sheet is hidden.
     */
    private companion object {
        /** The most songs on their way at once, nearly all of which wait for their source. */
        const val MOST_ON_THE_WAY = 100

        /** Waits before each automatic retry of a failed song: about half an hour in all. */
        val RETRY_DELAYS_MS = longArrayOf(15_000L, 45_000L, 120_000L, 300_000L, 600_000L, 600_000L)

        /** The note a song shows while it waits for its automatic retry. */
        const val RETRY_NOTE = "Trying again soon"

        /** The reasons that say no more than [RETRY_NOTE]. */
        val UNTELLING = listOf(DownloadRules.Failure.OTHER, DownloadRules.Failure.UNAVAILABLE).map(DownloadRules::message)
    }

    private fun publish() {
        if (!started && !published) return
        published = true
        place.board.batchChanged(urls, items.size, savedCount, count(Status.FAILED), active)
    }
}
