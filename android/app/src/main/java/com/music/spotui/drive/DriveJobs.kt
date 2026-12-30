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
package com.music.spotui.drive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.util.Log
import com.music.spotui.cache.PredictiveCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.net.DataMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Schedules the work with Google Drive for moments when it costs little. [DriveJob] does it. */
internal object DriveJobs {
    const val BACKUP = 0x5E1EA8
    const val SONGS = 0x5E1EA9

    /** Songs wait this long, so that several are sent while the network is awake once. */
    private val SONGS_WAIT_MS = TimeUnit.MINUTES.toMillis(3)

    /** [SONGS_WAIT_MS] doubles with each look in a row that brought no song, this many times. */
    private const val DOUBLED = 8
    private const val TRIES = "tries"

    /** A song that was heard for this long counts as played, also when it was skipped then. */
    private const val HEARD_MS = 30_000L
    private val CHECK_MS = TimeUnit.MINUTES.toMillis(1)

    /** The jobs that run right now. */
    internal val running: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var checkedAt = 0L

    /** Saves the backup soon when something changed; called when the app leaves the screen. */
    fun appHidden(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!Drive.connected(app) || now - checkedAt < CHECK_MS) return
        checkedAt = now
        Drive.worker.execute {
            if (runCatching { DriveBackup.changed(app) }.getOrDefault(false)) schedule(app, BACKUP, JobInfo.NETWORK_TYPE_ANY, 0L)
        }
    }

    /**
     * Takes care that [song], which [provider] played until [heardMs], starts at once the next time
     * when it did not do so this time: it goes to Drive once a network allows it. The rest of a song
     * that was skipped after a while is fetched first.
     */
    fun songPlayed(context: Context, song: SongsModel, provider: String?, heardMs: Long) {
        val state = DriveStore.now(context)
        if (!state.connected || !state.keepsSongs && DriveLists.all(context).isEmpty()) return
        val app = context.applicationContext
        Drive.worker.execute {
            val heard = heardMs >= HEARD_MS
            if (heard && provider != null && state.keepsSongs) {
                DriveSongs.songPlayed(app, song, provider)
                DriveWishes.songPlayed(app, song, provider)
            }
            val unfinished = heard && DriveSongs.holdsPart(app, song, heardMs)
            if (unfinished) PredictiveCache.finish(song)
            val waits = !unfinished && DriveSongs.slowOneWaits(app)
            if (waits || unfinished || DriveWishes.anyToFetch(app) || DriveLists.all(app).isNotEmpty()) {
                songs(app, onMobileData(state), if (waits) 0L else SONGS_WAIT_MS)
            }
        }
    }

    /** Applies a changed choice: work that waits for another network starts over. */
    fun choicesChanged(context: Context) {
        scheduler(context)?.cancel(SONGS)
        val state = DriveStore.now(context)
        if (state.connected && state.keepsSongs) songs(context, onMobileData(state), 0L)
    }

    /** Looks for new songs in the lists that are kept in Drive, some time after one was added. */
    fun listsChanged(context: Context) {
        val state = DriveStore.now(context)
        if (state.connected && DriveLists.all(context).isNotEmpty()) songs(context, onMobileData(state), SONGS_WAIT_MS)
    }

    /**
     * Comes back for the songs whose sources take no requests at the moment, once the first pause has
     * ended. [tries] counts the looks in a row that brought no song: a source may refuse every request
     * for days, and the phone wakes for it less and less often. With [more] a song was noted while the
     * work ran, which did not take it up any more.
     */
    internal fun goOnLater(context: Context, tries: Int, more: Boolean = false) {
        val restMs = if (more) 0L else DriveWishes.restMs() ?: return
        val state = DriveStore.now(context)
        // The job that ends right now may still count as one that waits.
        if (state.connected && state.keepsSongs) songs(context, onMobileData(state), maxOf(restMs, SONGS_WAIT_MS shl tries.coerceIn(0, DOUBLED)), anew = true, tries)
    }

    /** The tries that [goOnLater] counted before the work [params] stands for. */
    internal fun tries(params: JobParameters): Int = params.extras.getInt(TRIES)

    /** Whether songs are sent over mobile data as well: the listener allows it and Data saver is off. */
    private fun onMobileData(state: DriveStore.State): Boolean = state.mobileData && DataMode.mode() != DataMode.SAVER

    fun cancel(context: Context) {
        scheduler(context)?.cancel(SONGS)
        scheduler(context)?.cancel(BACKUP)
    }

    private fun songs(context: Context, mobileData: Boolean, waitMs: Long, anew: Boolean = false, tries: Int = 0) =
        schedule(context, SONGS, if (mobileData) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED, waitMs, anew, tries)

    private fun schedule(context: Context, id: Int, network: Int, waitMs: Long, anew: Boolean = false, tries: Int = 0) {
        val scheduler = scheduler(context) ?: return
        // Work that runs takes up what is new by itself, and scheduling it again would end it. One
        // that waits is only replaced to begin sooner.
        val waits = !anew && waitMs > 0L && (scheduler.getPendingJob(id)?.minLatencyMillis ?: Long.MAX_VALUE) <= waitMs
        if (id in running || waits) return
        val job = JobInfo.Builder(id, ComponentName(context, DriveJob::class.java))
            .setRequiredNetworkType(network)
            .setRequiresBatteryNotLow(true)
            .setMinimumLatency(waitMs)
            .setBackoffCriteria(TimeUnit.MINUTES.toMillis(10), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putInt(TRIES, tries) })
            .build()
        runCatching { scheduler.schedule(job) }.onFailure { Log.w("SpotishitDrive", "not scheduled: ${it.message}") }
    }

    private fun scheduler(context: Context): JobScheduler? = context.getSystemService(JobScheduler::class.java)
}

/** Saves the backup or sends songs, as scheduled by [DriveJobs]. */
class DriveJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (!Drive.connected(this)) return false
        val work = scope.launch(start = CoroutineStart.LAZY) {
            var done = false
            var wished = emptySet<String>()
            try {
                wished = wishes()
                done = if (params.jobId == DriveJobs.BACKUP) DriveTasks.backup(this@DriveJob) else DriveTasks.songs(this@DriveJob)
            } finally {
                if (running.remove(params.jobId, coroutineContext.job)) {
                    DriveJobs.running -= params.jobId
                    jobFinished(params, !done)
                }
            }
            // Planned only once this job has ended: ending it would take the new plan with it.
            if (done && params.jobId == DriveJobs.SONGS) {
                val left = wishes()
                val more = DriveWishes.all(this@DriveJob).any { it.song.spotifyTrackId !in wished && !DriveWishes.rests(it.song) }
                val brought = wished.any { it !in left }
                DriveJobs.goOnLater(this@DriveJob, tries = if (brought || more) 0 else DriveJobs.tries(params) + 1, more)
            }
        }
        running[params.jobId] = work
        DriveJobs.running += params.jobId
        work.start()
        return true
    }

    private fun wishes(): Set<String> = DriveWishes.all(this).mapTo(HashSet()) { it.song.spotifyTrackId }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        DriveJobs.running -= params.jobId
        return true
    }
}
