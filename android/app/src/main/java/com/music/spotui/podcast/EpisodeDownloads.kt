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

package com.music.spotui.podcast

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.commitDownloadPrivate
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Saves podcast episodes on the phone. [SongPlayer.downloadSong] hands every episode to [start], so
 * an episode has the same button, progress and entry on the Downloads page as a song.
 *
 * What is saved is the audio file the publisher offers for the episode ([Podcasts.audioUrl]: the
 * address in the catalog or in the show's public feed). An episode without one cannot be saved.
 *
 * An episode is often an hour long or more, so a download that was begun stays in a small record
 * beside its partial file (`no_backup/episodes`) until it is complete or called off. It goes on
 * where it stopped after a lost connection, and at the next start of the app or by
 * [EpisodeDownloadJob] when the app was closed. A download begun on Wi-Fi goes on over mobile data
 * only when "Only on Wi-Fi" is off or the listener asks for the episode again.
 */
object EpisodeDownloads {
    private const val TAG = "EpisodeDownloads"
    internal const val JOB_ID = 0x5E1EAB
    private const val FOLDER = "episodes"

    /** The [DownloadSources] id of a file from the catalog's address, and of one from the show's feed. */
    const val SOURCE = "podcast"
    const val FEED_SOURCE = "podcast.feed"

    /** Episodes saved at the same time. */
    private const val AT_ONCE = 2

    /** Waits before the next attempt after a broken connection; the count begins anew when data arrived. */
    private val RETRY_MS = longArrayOf(1_500L, 4_000L, 10_000L, 20_000L, 40_000L)

    private const val PAUSE_STEP_MS = 200L

    /** Times a file is begun anew because the host served another version of it. */
    private const val MAX_RESTARTS = 3

    /** Why a download that is not finished does not run now. */
    enum class Waits { CONNECTION, WIFI }

    private enum class Outcome { SAVED, WAITS_CONNECTION, WAITS_WIFI, NO_FILE, FULL, FAILED, CALLED_OFF }

    /** One download that is not finished: the episode and what is needed to go on with it. */
    private class Pending(val song: SongsModel, val since: Long) {
        @Volatile var address = ""

        /** The address after redirects, asked first when the file is continued. */
        @Volatile var served = ""
        @Volatile var format = ""
        @Volatile var fromFeed = false

        /** Whether the listener asked for it on a metered connection, or asked again on one. */
        @Volatile var metered = false

        @Volatile var transfer: EpisodeTransfer? = null
        @Volatile var calledOff = false
        @Volatile var running = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(AT_ONCE)
    private val pending = ConcurrentHashMap<String, Pending>()

    /** Episodes the app continues by itself, as opposed to ones the listener just asked for. */
    private val continued: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val runningCount = MutableStateFlow(0)

    /** The work that runs or ran last for each episode; see [inTurn]. */
    private val jobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var recordsRead = false

    @Volatile
    private var appContext: Context? = null

    private val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** The address and format of an episode's file; replaced by tests. */
    internal var source: suspend (Context, String, Boolean) -> Pair<String, String>? =
        { context, id, refresh -> Podcasts.audioUrl(context, id, refresh) }

    /** Whether an episode is known to have no file of its publisher; replaced by tests. */
    internal var noFile: (String) -> Boolean = { Podcasts.withoutFile(it) }

    /** Whether the phone has no connection; replaced by tests. */
    internal var offline: (Context) -> Boolean = { NetworkNotice.isOffline(it) || com.music.spotui.net.DataMode.offlineNow() }

    /** Whether the connection costs data; replaced by tests. */
    internal var onMetered: (Context) -> Boolean = { context ->
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    }

    /** Whether [url] names a podcast episode. */
    @JvmStatic
    fun isEpisode(url: String?): Boolean = EpisodeNow.episodeId(url) != null

    /** The folder of the saved episodes, the partial files and the records of unfinished downloads. */
    internal fun folder(context: Context) = File(context.noBackupFilesDir, FOLDER)

    private fun partOf(context: Context, id: String) = File(folder(context), "$id.part")

    private fun recordOf(context: Context, id: String) = File(folder(context), "$id.json")

    /**
     * Saves the episode [song] and calls [done] once on the main thread. A download that has to
     * wait for a connection reports false and goes on by itself later. Main thread only; called by
     * [SongPlayer.downloadSong].
     */
    internal fun start(context: Context, song: SongsModel, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        appContext = app
        val id = EpisodeNow.episodeId(song.url) ?: return done(false)
        val byItself = continued.remove(id)
        val released = java.util.concurrent.atomic.AtomicBoolean()
        fun releaseCount() {
            if (released.compareAndSet(false, true)) runningCount.update { it - 1 }
        }
        val delivered = java.util.concurrent.atomic.AtomicBoolean()
        fun deliver(saved: Boolean) {
            if (delivered.compareAndSet(false, true)) done(saved)
        }
        runningCount.update { it + 1 }
        val startedJob = inTurn(id) {
            val entry = pending.computeIfAbsent(id) { read(app, id) ?: Pending(song, System.currentTimeMillis()) }
            try {
            entry.calledOff = false
            entry.running = true
            if (!byItself && onMetered(app)) entry.metered = true
            write(app, id, entry)
            schedule(app)
            var outcome = runCatching { slots.withPermit { save(app, id, entry) } }
                .onFailure { Log.w(TAG, "$id not saved: ${it.message}") }
                .getOrDefault(Outcome.FAILED)
            if (entry.calledOff && outcome == Outcome.SAVED) {
                // Cancel won the race with the commit: remove the file and its index row.
                removeDownload(app, entry.song.id.toString())
                outcome = Outcome.CALLED_OFF
            }
            entry.running = false
            entry.transfer = null
            val waits = outcome == Outcome.WAITS_CONNECTION || outcome == Outcome.WAITS_WIFI
            if (!waits) {
                pending.remove(id, entry)
                forgetRecord(app, id)
                if (outcome != Outcome.SAVED) partOf(app, id).delete()
            }
            schedule(app)
            Log.i(TAG, "$id: $outcome")
            withContext(Dispatchers.Main) {
                report(outcome, quiet = byItself)
                deliver(outcome == Outcome.SAVED)
                if (waits) DownloadActivity.queued(listOf(song.url))
            }
            } finally {
                entry.running = false
                entry.transfer = null
                try { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { deliver(false) } }
                finally { releaseCount() }
            }
        }
        startedJob.invokeOnCompletion {
            // A cancelled job may never enter its block, including while waiting on its predecessor.
            releaseCount()
            if (!delivered.get()) android.os.Handler(android.os.Looper.getMainLooper()).post { deliver(false) }
        }
    }

    /** Runs [work] for the episode [id] after what was begun for it before has ended, so two runs never share a file. */
    @Synchronized private fun inTurn(id: String, work: suspend () -> Unit): Job {
        val earlier = jobs[id]
        val job = scope.launch {
            earlier?.join()
            work()
        }
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id, job) }
    return job
    }

    /** Waits [ms], or until the download of [entry] is called off. */
    private suspend fun pause(entry: Pending, ms: Long) {
        var left = ms
        while (left > 0L && !entry.calledOff) {
            delay(minOf(left, PAUSE_STEP_MS))
            left -= PAUSE_STEP_MS
        }
    }

    /** Leaves the reason of a download that did not finish for its row, and says why it failed unless [quiet]. */
    private fun report(outcome: Outcome, quiet: Boolean) {
        val text = when (outcome) {
            Outcome.SAVED, Outcome.CALLED_OFF -> return
            Outcome.WAITS_CONNECTION -> "Waiting for a connection"
            Outcome.WAITS_WIFI -> "Waiting for Wi-Fi"
            Outcome.NO_FILE -> "This episode can't be downloaded"
            Outcome.FULL -> "Not enough storage"
            Outcome.FAILED -> "Download failed"
        }
        SongPlayer.lastDownloadError = Lang.t(text)
        if (quiet) return
        val waits = outcome == Outcome.WAITS_CONNECTION || outcome == Outcome.WAITS_WIFI
        if (!waits) AppNotice.warning(Lang.t(text))
    }

    private suspend fun save(app: Context, id: String, entry: Pending): Outcome {
        val part = partOf(app, id)
        var tries = 0
        var restarts = 0
        var refreshed = false
        var begun = false
        while (true) {
            if (entry.calledOff) return Outcome.CALLED_OFF
            waitsFor(app, entry)?.let { waits ->
                // A short gap in a running download, such as a change of network, is waited for
                // here; otherwise this run ends, and the download goes on when a connection is back.
                if (!begun || tries >= RETRY_MS.size) return if (waits == Waits.WIFI) Outcome.WAITS_WIFI else Outcome.WAITS_CONNECTION
                pause(entry, RETRY_MS[tries++])
                continue
            }
            if (entry.address.isEmpty()) {
                val found = source(app, id, refreshed)
                if (found == null) {
                    if (noFile(id)) return Outcome.NO_FILE
                    if (tries >= RETRY_MS.size) return if (offline(app)) Outcome.WAITS_CONNECTION else Outcome.FAILED
                    pause(entry, RETRY_MS[tries++])
                    continue
                }
                entry.address = found.first
                entry.format = found.second
                entry.fromFeed = Podcasts.audioFromFeed(id)
                write(app, id, entry)
            }
            val before = part.length()
            val transfer = EpisodeTransfer(client, part, SongPlayer.STREAM_USER_AGENT)
            entry.transfer = transfer
            if (entry.calledOff) return Outcome.CALLED_OFF
            begun = true
            var percent = -1L
            val end = transfer.attempt(entry.served.ifEmpty { entry.address }) { saved, total ->
                if (entry.served != transfer.servedFrom) {
                    entry.served = transfer.servedFrom
                    write(app, id, entry)
                }
                val now = if (total > 0L) saved * 100L / total else -1L
                if (now != percent) {
                    percent = now
                    SongPlayer.updateDownloadProgress(entry.song.url, saved, total)
                }
            }
            if (entry.calledOff) return Outcome.CALLED_OFF
            when (end) {
                EpisodeTransfer.End.DONE -> return if (keep(app, id, entry, part, transfer.contentType)) Outcome.SAVED else Outcome.FAILED
                EpisodeTransfer.End.FULL -> return Outcome.FULL
                EpisodeTransfer.End.RESTART -> {
                    if (++restarts > MAX_RESTARTS) return Outcome.FAILED
                    entry.served = ""
                }
                EpisodeTransfer.End.GONE -> when {
                    // The address behind the redirects expires at many hosts; the episode's own one does not.
                    entry.served.isNotEmpty() -> entry.served = ""
                    !refreshed -> {
                        refreshed = true
                        entry.address = ""
                    }
                    else -> return Outcome.NO_FILE
                }
                EpisodeTransfer.End.BROKEN -> {
                    if (part.length() > before) tries = 0
                    if (tries >= RETRY_MS.size) return Outcome.WAITS_CONNECTION
                    pause(entry, RETRY_MS[tries++])
                }
            }
        }
    }

    /** What [entry] has to wait for before it may use the connection, or null when it may. */
    private fun waitsFor(app: Context, entry: Pending): Waits? = when {
        offline(app) -> Waits.CONNECTION
        !entry.metered && KeptDownloads.wifiOnly(app) && onMetered(app) -> Waits.WIFI
        else -> null
    }

    /** Puts the complete file in place and into the list of downloads. */
    private fun keep(app: Context, id: String, entry: Pending, part: File, contentType: String): Boolean {
        if (entry.calledOff) return false
        val extension = extensionOf(entry.format, contentType, entry.address)
        val file = commitDownloadPrivate(app, entry.song, part, File(folder(app), "$id.$extension")) ?: return false
        if (entry.calledOff) {
            file.delete()
            return false
        }
        DownloadSources.record(
            app,
            entry.song.url,
            DownloadSources.Source(
                providerId = if (entry.fromFeed) FEED_SOURCE else SOURCE,
                name = "Podcast",
                codec = if (extension == "m4a") "aac" else extension,
                container = extension,
                bitDepth = 0,
                sampleRateHz = 0,
                kbps = entry.format.substringAfter('_', "").toIntOrNull() ?: 0,
                lossless = false,
                savedAt = System.currentTimeMillis(),
            ),
        )
        Log.i(TAG, "$id saved as ${file.name}, ${file.length()} bytes")
        return true
    }

    /** The file name extension for the format the catalog names, else the host's content type, else the address. */
    internal fun extensionOf(format: String, contentType: String, address: String): String {
        val codec = format.substringBefore('_').lowercase(Locale.ROOT)
        val path = address.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            contentType == "audio/mpeg" || contentType == "audio/mp3" -> "mp3"
            contentType == "audio/mp4" || contentType == "audio/x-m4a" || contentType == "audio/m4a" || contentType == "video/mp4" -> "m4a"
            contentType == "audio/aac" || contentType == "audio/aacp" -> "aac"
            contentType == "audio/ogg" || contentType == "application/ogg" -> "ogg"
            contentType == "audio/opus" -> "opus"
            codec == "mp4" || codec == "aac" || path.endsWith(".m4a") || path.endsWith(".mp4") -> "m4a"
            codec == "ogg" || path.endsWith(".ogg") -> "ogg"
            path.endsWith(".opus") -> "opus"
            else -> "mp3"
        }
    }

    /** The episodes whose download waits for a connection, for the Downloads page. */
    fun waiting(): List<SongsModel> = pending.values.filter { !it.running }.sortedBy { it.since }.map { it.song }

    /** Whether the download of [url] is not finished: it runs, or it waits for a connection. */
    fun isPending(url: String): Boolean = EpisodeNow.episodeId(url)?.let { pending.containsKey(it) } == true

    /**
     * Calls the download of [url] off and removes what was saved of it. Main thread only.
     */
    @JvmStatic
    fun cancel(url: String) {
        val id = EpisodeNow.episodeId(url) ?: return
        SongPlayer.downloadCalledOff(url)
        // Without a context no download was begun or found in this run of the app.
        val app = appContext ?: return
        val entry = pending.remove(id)
        entry?.calledOff = true
        entry?.transfer?.cancel()
        if (entry?.running == true) {
            // It removes its file when it ends, which can be long after this while it waits for
            // its turn. Its record goes now, so the next start of the app does not go on with it.
            forgetRecord(app, id)
            return
        }
        inTurn(id) {
            forgetRecord(app, id)
            partOf(app, id).delete()
            schedule(app)
        }
    }

    /**
     * Shows the downloads an earlier run of the app left unfinished as waiting and goes on with
     * those that may use the connection. Does nothing when there are none.
     */
    @JvmStatic
    fun resume(context: Context) {
        val app = context.applicationContext
        scope.launch { resumeNow(app) }
    }

    /** [resume], ending when every download that could go on was started. */
    private suspend fun resumeNow(app: Context) {
        appContext = app
        readRecords(app)
        val idle = pending.entries.filter { !it.value.running }.sortedBy { it.value.since }
        if (idle.isEmpty()) return schedule(app)
        withContext(Dispatchers.Main) {
            for ((id, entry) in idle) {
                if (entry.running || pending[id] !== entry || id in continued) continue
                DownloadActivity.queued(listOf(entry.song.url))
                if (waitsFor(app, entry) != null) continue
                continued += id
                runningCount.update { it + 1 }
                val answered = java.util.concurrent.atomic.AtomicBoolean()
                fun release() {
                    if (answered.compareAndSet(false, true)) {
                        continued -= id
                        runningCount.update { it - 1 }
                    }
                }
                try { SongPlayer.downloadSong(entry.song, app, false) { release() } }
                catch (error: Throwable) { release(); throw error }
            }
        }
        schedule(app)
    }

    /** Goes on with what is unfinished and waits until nothing runs any more; for [EpisodeDownloadJob]. */
    internal suspend fun finishAll(context: Context): Boolean {
        val app = context.applicationContext
        resumeNow(app)
        runningCount.first { it == 0 }
        return pending.isEmpty()
    }

    private fun readRecords(app: Context) {
        if (recordsRead) return
        synchronized(this) {
            if (recordsRead) return
            folder(app).listFiles()?.forEach { file ->
                val id = file.name.substringBeforeLast('.')
                when (file.extension) {
                    "json" -> read(app, id)?.let { entry ->
                        // A file that was put in place just before the app was closed is complete.
                        if (savedPlaybackPath(app, entry.song, entry.song.url) != null) {
                            forgetRecord(app, id)
                            partOf(app, id).delete()
                        } else {
                            pending.putIfAbsent(id, entry)
                        }
                    }
                    "part" -> if (!recordOf(app, id).exists() && !pending.containsKey(id)) file.delete()
                    // A record whose writing was cut off.
                    "new" -> file.delete()
                }
            }
            recordsRead = true
        }
    }

    private fun read(app: Context, id: String): Pending? = runCatching {
        val file = recordOf(app, id)
        if (!file.isFile) return null
        val o = JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8))
        val song = SongsModel(
            id = o.getInt("id"),
            title = o.getString("title"),
            album = o.optString("album"),
            singer = o.optString("singer"),
            coverUri = o.optString("cover"),
            url = o.getString("url"),
            explicit = o.optBoolean("explicit"),
            durationMs = o.optInt("duration"),
        )
        Pending(song, o.optLong("since")).apply {
            address = o.optString("address")
            served = o.optString("served")
            format = o.optString("format")
            fromFeed = o.optBoolean("feed")
            metered = o.optBoolean("metered")
        }
    }.onFailure { Log.w(TAG, "record of $id not read: ${it.javaClass.simpleName}") }.getOrNull()

    @Synchronized
    private fun forgetRecord(app: Context, id: String) = AtomicFile(recordOf(app, id)).delete()

    @Synchronized
    private fun write(app: Context, id: String, entry: Pending) {
        if (entry.calledOff) return
        val song = entry.song
        val text = JSONObject()
            .put("id", song.id).put("title", song.title).put("album", song.album).put("singer", song.singer)
            .put("cover", song.coverUri).put("url", song.url).put("explicit", song.explicit).put("duration", song.durationMs)
            .put("since", entry.since).put("address", entry.address).put("served", entry.served)
            .put("format", entry.format).put("feed", entry.fromFeed).put("metered", entry.metered)
            .toString()
        folder(app).mkdirs()
        val file = AtomicFile(recordOf(app, id))
        runCatching {
            val out = file.startWrite()
            runCatching {
                out.write(text.toByteArray(Charsets.UTF_8))
                file.finishWrite(out)
            }.onFailure {
                file.failWrite(out)
                throw it
            }
        }.onFailure { Log.w(TAG, "record of $id not written: ${it.javaClass.simpleName}") }
    }

    /**
     * Asks Android to run [EpisodeDownloadJob] while something is unfinished, so a download goes on
     * with the app in the background, after it was closed and when a connection is back.
     */
    @Suppress("DEPRECATION")
    private var retrySchedule: Job? = null
    private fun schedulingMarker(app: Context) = java.io.File(app.noBackupFilesDir, "episode-schedule-pending")

    fun recoverSchedule(context: Context) {
        val app = context.applicationContext
        scope.launch {
            appContext = app
            readRecords(app)
            if (pending.isNotEmpty() || schedulingMarker(app).exists()) schedule(app)
        }
    }
    @Synchronized private fun schedule(app: Context, attempt: Int = 0) {
        val marker = schedulingMarker(app)
        try {
            if (pending.isNotEmpty() && !marker.exists()) {
                runCatching { com.music.spotui.data.AtomicFiles.writeText(marker, "pending") }
            }
            scheduleChecked(app)
            if (marker.exists()) marker.delete()
            retrySchedule?.cancel()
            retrySchedule = null
        } catch (error: Exception) {
            Log.w(TAG, "not scheduled: ${error.message}")
            if (attempt < 5 && (attempt != 0 || retrySchedule?.isActive != true)) {
                retrySchedule = scope.launch {
                    delay(1000L shl attempt)
                    schedule(app, attempt + 1)
                }
            }
        }
    }

    private fun scheduleChecked(app: Context) {
        val scheduler = checkNotNull(app.getSystemService(JobScheduler::class.java))
        val entries = pending.values.toList()
        if (entries.isEmpty()) {
            scheduler.cancel(JOB_ID)
            return
        }
        val network = if (entries.any { it.metered } || !KeptDownloads.wifiOnly(app)) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED
        if (scheduler.getPendingJob(JOB_ID)?.networkType == network) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, EpisodeDownloadJob::class.java))
            .setRequiredNetworkType(network)
            .setBackoffCriteria(TimeUnit.SECONDS.toMillis(30), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "Job rejected" }
    }

    /** Forgets everything read so far, as a new start of the app does. For tests. */
    internal fun forgetForTests() {
        pending.values.forEach { it.calledOff = true; it.transfer?.cancel() }
        pending.clear()
        continued.clear()
        recordsRead = false
    }
}

/** Goes on with the episode downloads that are not finished; see [EpisodeDownloads]. */
class EpisodeDownloadJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    private var owner: JobParameters? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work?.cancel()
        owner = params
        work = scope.launch {
            val finished = runCatching { EpisodeDownloads.finishAll(this@EpisodeDownloadJob) }.getOrDefault(false)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (owner === params) {
                    owner = null
                    work = null
                    jobFinished(params, !finished)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (owner?.jobId == params.jobId) {
            owner = null
            work?.cancel()
            work = null
        }
        return true
    }

    override fun onDestroy() {
        owner = null
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}
