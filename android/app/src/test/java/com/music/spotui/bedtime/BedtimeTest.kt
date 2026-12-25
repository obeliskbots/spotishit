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

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.os.Looper
import com.music.spotui.drive.DriveStore
import java.time.Duration
import java.time.LocalTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The bedtime as it is stored, and the job it plans. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class BedtimeTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val jobs get() = context.getSystemService(JobScheduler::class.java).allPendingJobs

    @Before
    @After
    fun clear() {
        context.getSharedPreferences(Bedtime.PREFS, 0).edit().clear().commit()
        Bedtime.resetForTest()
        DriveStore.resetForTest()
    }

    private fun rest() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    /** A night that begins in three hours and lasts six. */
    private fun later(): BedtimePlan {
        val now = LocalTime.now()
        return BedtimePlan(on = true).startingAt((now.hour + 3) * 60).endingAt((now.hour + 9) * 60)
    }

    @Test
    fun aBedtimeIsReadAsItWasStored() {
        val plan = BedtimePlan(on = true, from = 60, to = 500, playlists = false, catchup = true)
        Bedtime.set(context, plan)
        Bedtime.resetForTest()
        assertEquals(plan, Bedtime.now(context))
    }

    @Test
    fun nothingIsPlannedWithoutABedtime() {
        BedtimeJobs.schedule(context)
        assertEquals(emptyList<JobInfo>(), jobs)
    }

    @Test
    fun theNightIsPlannedOnceTheDialRests() {
        for (minute in 0 until 60 step 5) Bedtime.set(context, later().run { startingAt(from + minute) })
        assertEquals(0, jobs.size)
        rest()
        val job = jobs.single()
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertTrue(job.isPersisted && job.isRequireBatteryNotLow)
        assertTrue("${job.minLatencyMillis}", job.minLatencyMillis in 2 * HOUR..4 * HOUR)
        Bedtime.set(context, Bedtime.now(context).copy(on = false))
        rest()
        assertEquals(0, jobs.size)
    }

    @Test
    fun aLowBatteryWaitsForAChargerUntilTheNightEnds() {
        val minute = LocalTime.now().hour * 60
        Bedtime.set(context, BedtimePlan(on = true).startingAt(minute - 60).endingAt(minute + 180))
        rest()
        assertFalse(jobs.single().isRequireCharging)
        BedtimeJobs.waitForCharger(context)
        val job = jobs.single()
        assertTrue(job.isRequireCharging)
        assertEquals(0L, job.minLatencyMillis)
        assertTrue("${job.maxExecutionDelayMillis}", job.maxExecutionDelayMillis in 2 * HOUR..3 * HOUR)
    }

    @Test
    fun theNextWorkKnowsHowOftenSpotifyWasBusy() {
        val minute = LocalTime.now().hour * 60
        Bedtime.set(context, BedtimePlan(on = true).startingAt(minute - 60).endingAt(minute + 480))
        BedtimeJobs.next(context, unfinished = true, tries = 3)
        assertEquals(3, jobs.single().extras.getInt("tries"))
        assertEquals(2 * HOUR, jobs.single().minLatencyMillis)
        BedtimeJobs.next(context, unfinished = true)
        assertEquals(0, jobs.single().extras.getInt("tries"))
        assertEquals(HOUR / 2, jobs.single().minLatencyMillis)
    }

    @Test
    fun playsWaitForTheNightOnlyWithTheirSwitchOn() {
        val oldest = System.currentTimeMillis() - HOUR
        Bedtime.set(context, later())
        assertTrue(Bedtime.holdsPlaysBack(context, oldest))
        Bedtime.set(context, later().copy(catchup = false))
        assertFalse(Bedtime.holdsPlaysBack(context, oldest))
        val minute = LocalTime.now().hour * 60
        Bedtime.set(context, BedtimePlan(on = true).startingAt(minute - 60).endingAt(minute + 180))
        assertFalse(Bedtime.holdsPlaysBack(context, oldest))
    }

    @Test
    fun playsThatANightLeftBehindWaitForNoOther() {
        Bedtime.set(context, later())
        assertTrue(Bedtime.holdsPlaysBack(context, System.currentTimeMillis() - 23 * HOUR))
        assertFalse(Bedtime.holdsPlaysBack(context, System.currentTimeMillis() - 25 * HOUR))
        assertFalse("noted with a later date", Bedtime.holdsPlaysBack(context, System.currentTimeMillis() + 1000 * HOUR))
    }

    @Test
    fun theFirstStartAsksOnceAndOnlyWhenThereIsWork() {
        assertFalse(Bedtime.introDue(context))
        DriveStore.update(context) { it.copy(connected = true) }
        assertEquals(!com.music.spotui.BuildConfig.IS_TV, Bedtime.introDue(context))
        Bedtime.markAsked(context)
        assertFalse(Bedtime.introDue(context))
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
