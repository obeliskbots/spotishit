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
package com.music.spotui.cache

import com.music.spotui.cache.BackgroundBudget.Conditions
import com.music.spotui.cache.BackgroundBudget.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the background work policy for screen, network, battery and saver states. */
class BackgroundBudgetTest {

    private val idealWifi = Conditions(
        screenOn = true,
        unmetered = true,
        powerSave = false,
        dataSaver = false,
        charging = false,
        batteryPercent = 80,
    )

    @Test
    fun everythingRunsOnWifiWithScreenOnWhileCharging() {
        Work.values().forEach { assertTrue(it.name, BackgroundBudget.allows(idealWifi.copy(charging = true), it)) }
        // On the battery, whole favourites wait for a charger; everything else runs.
        assertFalse(BackgroundBudget.allows(idealWifi, Work.DEEP))
        Work.values().filter { it != Work.DEEP }.forEach { assertTrue(it.name, BackgroundBudget.allows(idealWifi, it)) }
        assertEquals(PlaybackCache.INTRO_WARM_BYTES, BackgroundBudget.introBytes(idealWifi, PlaybackCache.INTRO_WARM_BYTES))
        assertEquals(10, BackgroundBudget.visibleRows(idealWifi, 10))
    }

    @Test
    fun screenOffKeepsOnlyQueueWorkAndChargingDeepCache() {
        val off = idealWifi.copy(screenOn = false)
        assertTrue(BackgroundBudget.allows(off, Work.NEXT))
        assertTrue(BackgroundBudget.allows(off, Work.QUEUE))
        assertFalse(BackgroundBudget.allows(off, Work.VISIBLE))
        assertFalse(BackgroundBudget.allows(off, Work.CONTEXT))
        assertFalse(BackgroundBudget.allows(off, Work.PREDICT))
        assertFalse(BackgroundBudget.allows(off, Work.DEEP))
        assertTrue(BackgroundBudget.allows(off.copy(charging = true), Work.DEEP))
    }

    @Test
    fun lowEndScreenOffDefersDeepAndExtraQueueWhilePreservingNextAndRemoteViewer() {
        val lowEndOff = idealWifi.copy(screenOn = false, charging = true, lowEnd = true)
        assertTrue(BackgroundBudget.allows(lowEndOff, Work.NEXT))
        assertFalse(BackgroundBudget.allows(lowEndOff, Work.QUEUE))
        assertFalse(BackgroundBudget.allows(lowEndOff, Work.VISIBLE))
        assertFalse(BackgroundBudget.allows(lowEndOff, Work.CONTEXT))
        assertFalse(BackgroundBudget.allows(lowEndOff, Work.PREDICT))
        assertFalse(BackgroundBudget.allows(lowEndOff, Work.DEEP))

        val remoteViewerActive = lowEndOff.copy(screenOn = true)
        Work.values().forEach { assertTrue(it.name, BackgroundBudget.allows(remoteViewerActive, it)) }
    }

    @Test
    fun meteredNetworkShrinksIntrosAndRowsAndSkipsPredictions() {
        val cellular = idealWifi.copy(unmetered = false)
        assertTrue(BackgroundBudget.allows(cellular, Work.VISIBLE))
        assertFalse(BackgroundBudget.allows(cellular, Work.PREDICT))
        assertFalse(BackgroundBudget.allows(cellular, Work.DEEP))
        assertEquals(BackgroundBudget.METERED_INTRO_BYTES, BackgroundBudget.introBytes(cellular, PlaybackCache.INTRO_WARM_BYTES))
        assertEquals(BackgroundBudget.METERED_VISIBLE_ROWS, BackgroundBudget.visibleRows(cellular, 24))
        assertEquals(2, BackgroundBudget.visibleRows(cellular, 2))
    }

    @Test
    fun lowEndPhonesPredictOnlyOnACharger() {
        val lowEnd = idealWifi.copy(lowEnd = true)
        assertFalse(BackgroundBudget.allows(lowEnd, Work.PREDICT))
        assertTrue(BackgroundBudget.allows(lowEnd.copy(charging = true), Work.PREDICT))
        assertTrue(BackgroundBudget.allows(lowEnd, Work.VISIBLE))
    }

    @Test
    fun meteredIntroIsStillLongEnoughForAnInstantStart() {
        assertTrue(BackgroundBudget.METERED_INTRO_BYTES >= PlaybackCache.INSTANT_START_BYTES)
    }

    @Test
    fun batterySaverKeepsABoundedForegroundWarmup() {
        val saver = idealWifi.copy(powerSave = true)
        assertTrue(BackgroundBudget.allows(saver, Work.VISIBLE))
        assertTrue(BackgroundBudget.allows(saver, Work.CONTEXT))
        assertFalse(BackgroundBudget.allows(saver, Work.PREDICT))
        assertFalse(BackgroundBudget.allows(saver, Work.DEEP))
        assertEquals(8, BackgroundBudget.visibleRows(saver, 24))
        assertFalse(BackgroundBudget.allows(saver.copy(screenOn = false), Work.VISIBLE))
    }

    @Test
    fun dataSaverAndLowBatteryStopSpeculativeWork() {
        val lowBattery = idealWifi.copy(batteryPercent = 15)
        val dataSaver = idealWifi.copy(unmetered = false, dataSaver = true)
        listOf(lowBattery, dataSaver).forEach { state ->
            assertTrue(BackgroundBudget.allows(state, Work.NEXT))
            assertFalse(state.toString(), BackgroundBudget.allows(state, Work.VISIBLE))
            assertFalse(state.toString(), BackgroundBudget.allows(state, Work.CONTEXT))
        }
        assertTrue(BackgroundBudget.allows(lowBattery, Work.QUEUE))
        assertFalse("songs after the next one cost data", BackgroundBudget.allows(dataSaver, Work.QUEUE))
        val chargingLow = idealWifi.copy(batteryPercent = 15, charging = true)
        assertTrue(BackgroundBudget.allows(chargingLow, Work.VISIBLE))
    }
}
