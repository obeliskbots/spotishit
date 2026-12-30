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

import kotlinx.coroutines.CancellationException
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.additions.Additions
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Outcome of one pass over the kept lists. */
data class KeptSyncReport(
    val lists: Int,
    val added: Int,
    val failed: Int,
    val waiting: Int,
    val stopped: Boolean,
)

/**
 * Keeps the lists in [KeptDownloads] up to date: it reads each list, finds the songs that are not
 * saved on the phone and downloads them through the regular download path, a few at a time.
 *
 * It runs from a periodic job about every six hours, from "Sync now" in Settings, and when a kept
 * list is opened. Background passes need a usable connection and, unless the listener allowed
 * mobile data, an unmetered one. Songs on a card that is out are not downloaded a second time.
 */
object KeptDownloadSync {

    private const val TAG = "KeptDownloads"
    private const val JOB_ID = 0x5E1EA6

    /** Songs downloaded by one background pass; later passes continue with the rest. */
    const val SONGS_PER_RUN = 40

    /** Songs queued when a kept list is opened. */
    private const val SONGS_ON_OPEN = 50

    /** Shortest time between two downloads started by opening the same list. */
    private val OPEN_GAP_MS = TimeUnit.MINUTES.toMillis(10)

    private const val SCHEDULE_PREFS = "spotishit_kept_downloads_job"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val openedAt = ConcurrentHashMap<String, Long>()

    /** True while a pass runs. */
    @Volatile
    @JvmStatic
    var syncing: Boolean = false
        private set

    /** Callback for [syncNow], called on the main thread. */
    fun interface Done {
        fun done(report: KeptSyncReport)
    }

    /**
     * Schedules the periodic pass when there is something to keep, and cancels it otherwise. The
     * job needs an unmetered network unless the listener allowed mobile data.
     */
    @JvmStatic
    fun schedule(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val prefs = app.getSharedPreferences(SCHEDULE_PREFS, Context.MODE_PRIVATE)
        if (BuildConfig.IS_TV || !KeptDownloads.enabled(app) || KeptDownloads.all(app).isEmpty()) {
            scheduler.cancel(JOB_ID)
            prefs.edit().remove("network").apply()
            return
        }
        val network = if (KeptDownloads.wifiOnly(app)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        if (scheduler.getPendingJob(JOB_ID) != null && prefs.getInt("network", -1) == network) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, KeptDownloadJob::class.java))
            .setPeriodic(TimeUnit.HOURS.toMillis(6), TimeUnit.HOURS.toMillis(2))
            .setRequiredNetworkType(network)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
            .onSuccess { prefs.edit().putInt("network", network).apply() }
            .onFailure { Log.w(TAG, "not scheduled: ${it.message}") }
    }

    /**
     * Whether a pass may download now: the feature is on, the phone has a usable connection and,
     * when only Wi-Fi is allowed, the connection is not metered.
     */
    @JvmStatic
    fun allowedNow(context: Context): Boolean {
        val app = context.applicationContext
        if (!KeptDownloads.enabled(app)) return false
        val state = NetworkNoticeStore.state.value
        if (state.offline || state.state == NetworkState.OFFLINE) return false
        if (!KeptDownloads.wifiOnly(app)) return true
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
    }

    /** Runs a pass now, for "Sync now", and reports the result on the main thread. */
    @JvmStatic
    fun syncNow(context: Context, done: Done) {
        val app = context.applicationContext
        scope.launch {
            val report = sync(app, Int.MAX_VALUE)
            main.post { done.done(report) }
        }
    }

    /**
     * Brings every kept list up to date, downloading at most [budget] songs. One pass runs at a
     * time; a call made while another pass runs waits for it.
     */
    suspend fun sync(context: Context, budget: Int = SONGS_PER_RUN): KeptSyncReport = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        running.withLock {
            syncing = true
            KeptDownloads.changed()
            try {
                pass(app, budget)
            } finally {
                syncing = false
                KeptDownloads.changed()
            }
        }
    }

    private suspend fun pass(app: Context, budget: Int): KeptSyncReport {
        val lists = KeptDownloads.all(app)
        if (lists.isEmpty() || !allowedNow(app)) {
            return KeptSyncReport(lists.size, 0, 0, 0, stopped = lists.isNotEmpty())
        }
        val api = Api(app)
        var left = budget
        var added = 0
        var failed = 0
        var waiting = 0
        var stopped = false
        for (list in lists) {
            if (!allowedNow(app)) {
                stopped = true
                break
            }
            // The listener stopped this list's download; it waits until they resume it.
            if (KeptDownloads.paused(app, list.kind, list.id)) continue
            val songs = fetch(app, api, list)
            if (songs == null) {
                KeptDownloads.record(app, list.kind, list.id, list.total, list.saved, 0, "Couldn't read the list")
                continue
            }
            val saved = runCatching { downloadedTrackIds(app, songs) }.getOrDefault(emptySet())
            val missing = KeptDownloads.toDownload(app, songs, saved + DownloadFolder.outOfReach(app), Int.MAX_VALUE)
            val arrived = HashSet<String>()
            for (song in missing) {
                if (left <= 0 || !allowedNow(app) || KeptDownloads.paused(app, list.kind, list.id)) break
                left--
                when (download(app, song)) {
                    true -> arrived += song.url
                    false -> failed++
                    // Already being saved by another request (for example a playlist download
                    // started by the listener); it counts as waiting, not as a failure.
                    null -> Unit
                }
            }
            val addedHere = arrived.size
            added += addedHere
            // A song that the list holds twice was missing once and is saved in both places.
            val savedCount = songs.count { it.id in saved || it.url in arrived }
            waiting += (missing.size - addedHere).coerceAtLeast(0)
            KeptDownloads.record(app, list.kind, list.id, songs.size, savedCount, addedHere, null)
            Log.i(TAG, "${list.kind} ${list.name}: ${songs.size} songs, $savedCount saved, $addedHere new")
        }
        if (left <= 0 && waiting > 0) stopped = true
        return KeptSyncReport(lists.size, added, failed, waiting, stopped)
    }

    /**
     * Called when a list's rows and saved state are on screen. When the list is kept, songs that
     * are not saved yet are queued for download at once, at most once every ten minutes per list.
     */
    @JvmStatic
    fun onListShown(context: Context, kind: String, id: String, songs: List<SongsModel>, saved: Set<Int>?) {
        if (saved == null || songs.isEmpty() || id.isBlank()) return
        val app = context.applicationContext
        val key = "$kind:$id"
        val now = SystemClock.elapsedRealtime()
        val last = openedAt[key]
        if (last != null && now - last < OPEN_GAP_MS) return
        scope.launch {
            if (!KeptDownloads.isKept(app, kind, id) || KeptDownloads.paused(app, kind, id) || !allowedNow(app)) return@launch
            synchronized(openedAt) {
                val opened = openedAt[key]
                if (opened != null && now - opened < OPEN_GAP_MS) return@launch
                openedAt[key] = now
            }
            val missing = KeptDownloads.toDownload(app, songs, saved + DownloadFolder.outOfReach(app), SONGS_ON_OPEN)
            KeptDownloads.record(app, kind, id, songs.size, songs.count { it.id in saved }, 0, null)
            if (missing.isEmpty()) return@launch
            Log.i(TAG, "$kind $id opened: queueing ${missing.size} new songs")
            SongPlayer.downloadBatch(missing, app)
        }
    }

    /** The addresses of the songs of [lists] as this phone last saw them, without a request. Blocking. */
    internal fun knownSongs(app: Context, lists: List<KeptList>): Set<String> {
        val repository = AppRepository(Api(app))
        return lists.flatMapTo(HashSet()) { list ->
            val rows = if (list.kind == KeptDownloads.LIKED) repository.getCachedLikedSongs().orEmpty()
            else repository.joinAdditions(list.id, repository.getCachedPlaylistSongs(list.id))
            rows.map { it.url }
        }
    }

    /** The songs of [list] as Spotify has them now, or null when they could not be read. */
    internal suspend fun fetch(app: Context, api: Api, list: KeptList): List<SongsModel>? = withTimeoutOrNull(TimeUnit.MINUTES.toMillis(2)) {
        val flow = if (list.kind == KeptDownloads.LIKED) LikedAdditions.joined(app, api.getLikedSongs())
        else Additions.joined(app, list.id, api.getPlaylistSongs(list.id))
        var last: List<SongsModel>? = null
        try {
            flow.collect { response -> if (response is Response.Success) last = response.data }
            last
        } catch (stopped: CancellationException) {
            // The time limit ran out: a list read only in part must not count as the whole list.
            throw stopped
        } catch (error: Exception) {
            Log.w(TAG, "${list.name} not read: ${error.message}")
            null
        }
    }

    /**
     * Saves [song] and returns whether it was saved, or null when a download of it was already
     * running or queued, in which case no second request is made.
     */
    private suspend fun download(app: Context, song: SongsModel): Boolean? {
        val done = CompletableDeferred<Boolean>()
        return withContext(Dispatchers.Main) {
            if (SongPlayer.isDownloadPending(song.url)) return@withContext null
            SongPlayer.downloadSong(song, app, false) { ok -> done.complete(ok) }
            SongPlayer.awaitDownload(song.url, done)
        }
    }
}
