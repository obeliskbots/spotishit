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
package com.music.spotui.bedtime

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveTasks
import com.music.spotui.playcount.SpotifyCatchup
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Plans the work of the next night. [BedtimeJob] does it. */
internal object BedtimeJobs {
    private const val ID = 0x5E1EAA

    /** After this time work that could not be finished is tried again in the same night. */
    private val AGAIN = Duration.ofMinutes(30)

    /** The wait doubles with each try that sent no plays, this many times. */
    private const val DOUBLED = 2

    private const val REST_MS = 500L
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Plans the next night when none is planned; called when the app starts. */
    fun schedule(context: Context) {
        val plan = Bedtime.now(context)
        if (plan.on && scheduler(context)?.getPendingJob(ID) == null) plan(context, untilNight(plan, LocalTime.now()))
    }

    /** Applies a changed bedtime, once it rests: while the dial is turned it changes many times a second. */
    fun changed(context: Context) {
        val app = context.applicationContext
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ apply(app) }, REST_MS)
    }

    private fun apply(context: Context) {
        val plan = Bedtime.now(context)
        if (plan.on) plan(context, untilNight(plan, LocalTime.now())) else scheduler(context)?.cancel(ID)
    }

    /**
     * Plans what follows a night's work: the next night, or the rest of this one when something is
     * left. [tries] counts the tries of this night in a row that only waited for Spotify.
     */
    fun next(context: Context, unfinished: Boolean, tries: Int = 0) {
        val plan = Bedtime.now(context)
        if (plan.on) plan(context, wait(plan, LocalTime.now(), unfinished, tries), tries = tries)
    }

    /** The tries that [next] counted before the work [params] stands for. */
    fun tries(params: JobParameters): Int = params.extras.getInt(TRIES)

    /**
     * Goes on when a charger is connected, for a battery that is too low now and cannot rise without
     * one. When none comes until the night ends, the job runs once then and plans the next night.
     */
    fun waitForCharger(context: Context) {
        val plan = Bedtime.now(context)
        if (plan.on) plan(context, Duration.ZERO, chargerUntil = plan.untilEnd(LocalTime.now()))
    }

    /** The time until work begins: none in the night itself. */
    fun untilNight(plan: BedtimePlan, now: LocalTime): Duration = if (plan.holds(now)) Duration.ZERO else plan.untilStart(now)

    /**
     * The time until the next work after some was done [now]. While Spotify plays on another device,
     * which can last all night, it grows with each of the [tries]; the last one comes before the end.
     */
    fun wait(plan: BedtimePlan, now: LocalTime, unfinished: Boolean, tries: Int = 0): Duration {
        val left = if (unfinished && plan.holds(now)) plan.untilEnd(now) else Duration.ZERO
        if (left <= AGAIN) return plan.untilStart(now)
        val longer = AGAIN.multipliedBy(1L shl (tries - 1).coerceIn(0, DOUBLED))
        return minOf(longer, left - AGAIN).coerceAtLeast(AGAIN)
    }

    private fun plan(context: Context, wait: Duration, chargerUntil: Duration? = null, tries: Int = 0) {
        val job = JobInfo.Builder(ID, ComponentName(context, BedtimeJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setMinimumLatency(wait.toMillis())
            .setBackoffCriteria(Duration.ofMinutes(5).toMillis(), JobInfo.BACKOFF_POLICY_LINEAR)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putInt(TRIES, tries) })
            .apply { if (chargerUntil != null) setRequiresCharging(true).setOverrideDeadline(chargerUntil.toMillis()) }
            .build()
        runCatching { scheduler(context)?.schedule(job) }.onFailure { Log.w(TAG, "not planned: ${it.message}") }
    }

    private fun scheduler(context: Context): JobScheduler? = context.getSystemService(JobScheduler::class.java)

    private const val TRIES = "tries"
    const val TAG = "SpotishitBedtime"
}

/**
 * The work of the night, on a network that is not metered: Google Drive gets what is new and the
 * playlists that are played often, and Spotify Catchup sends its plays. Both run at the same time, so
 * that the phone is awake once.
 */
class BedtimeJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null
    private var owner: JobParameters? = null

    private fun endRun() {
        owner = null
        work?.cancel()
        work = null
    }

    override fun onNetworkChanged(params: JobParameters) {
        val active = owner ?: return
        if (active.jobId != params.jobId) return
        // Android selects another matching network. Do not duplicate work on a
        // usable handoff. Stop if connectivity no longer satisfies this job.
        val network = params.network
        val caps = network?.let {
            getSystemService(android.net.ConnectivityManager::class.java)?.getNetworkCapabilities(it)
        }
        if (caps == null || !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            endRun()
            jobFinished(active, true)
        }
    }

    override fun onDestroy() {
        endRun()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    override fun onStartJob(params: JobParameters): Boolean {
        endRun()
        owner = params
        work = scope.launch {
            var powered = true
            var left = Left.PLAYS
            try {
                val plan = Bedtime.now(this@BedtimeJob)
                val now = LocalTime.now()
                // The clock may have been changed since the night was planned.
                val isNight = plan.on && plan.holds(now)
                powered = !isNight || enoughPower()
                left = if (isNight && powered) withTimeoutOrNull(plan.untilEnd(now).toMillis()) { night(plan) } ?: Left.NOTHING else Left.NOTHING
                Log.i(BedtimeJobs.TAG, if (!powered) "waits for a charger" else if (left == Left.NOTHING) "nothing left" else "goes on later")
            } catch (stopped: kotlinx.coroutines.CancellationException) {
                throw stopped
            } catch (error: Throwable) {
                // An unexpected failure must still finish the job and plan the next try.
                left = Left.PLAYS
            } finally {
                withContext(Dispatchers.Main) {
                    if (owner !== params) return@withContext
                    owner = null
                    work = null
                    jobFinished(params, false)
                    if (powered) {
                        val tries = if (left == Left.PLAYS) BedtimeJobs.tries(params) + 1 else 0
                        BedtimeJobs.next(this@BedtimeJob, unfinished = left != Left.NOTHING, tries)
                    } else {
                        BedtimeJobs.waitForCharger(this@BedtimeJob)
                    }
                }
            }
        }
        return true
    }

    /** Android ends a job after some minutes; it then starts it again until the work is done. */
    override fun onStopJob(params: JobParameters): Boolean {
        if (owner?.jobId == params.jobId) endRun()
        return true
    }

    /** What a night's work left undone. */
    private enum class Left { NOTHING, PLAYS, SONGS }

    private suspend fun night(plan: BedtimePlan): Left = coroutineScope {
        val songs = async { !plan.playlists || !Drive.connected(this@BedtimeJob) || DriveTasks.night(this@BedtimeJob) }
        val plays = async { !plan.catchup || !Bedtime.catchupOffered(this@BedtimeJob) || SpotifyCatchup.sendAll(this@BedtimeJob) }
        val sent = plays.await()
        if (!songs.await()) Left.SONGS else if (!sent) Left.PLAYS else Left.NOTHING
    }

    /** Whether the phone charges or has enough battery left for the morning. */
    private fun enoughPower(): Boolean {
        val battery = getSystemService(BatteryManager::class.java) ?: return true
        return battery.isCharging || battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= ENOUGH_PERCENT
    }

    private companion object {
        const val ENOUGH_PERCENT = 40
    }
}
