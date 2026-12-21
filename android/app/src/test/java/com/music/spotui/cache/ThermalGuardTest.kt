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

import android.os.PowerManager
import com.music.spotui.cache.BackgroundBudget.Conditions
import com.music.spotui.cache.BackgroundBudget.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks how the thermal status maps to heat levels and what each level lets run. */
class ThermalGuardTest {

    private val cool = Conditions(
        screenOn = true,
        unmetered = true,
        powerSave = false,
        dataSaver = false,
        charging = false,
        batteryPercent = 80,
    )

    @Test
    fun statusMapsToLevels() {
        assertEquals(ThermalGuard.NONE, ThermalGuard.level(PowerManager.THERMAL_STATUS_NONE, true))
        assertEquals(ThermalGuard.NONE, ThermalGuard.level(PowerManager.THERMAL_STATUS_LIGHT, true))
        assertEquals(ThermalGuard.WARM, ThermalGuard.level(PowerManager.THERMAL_STATUS_MODERATE, true))
        assertEquals(ThermalGuard.HOT, ThermalGuard.level(PowerManager.THERMAL_STATUS_SEVERE, true))
        assertEquals(ThermalGuard.CRITICAL, ThermalGuard.level(PowerManager.THERMAL_STATUS_CRITICAL, true))
        assertEquals(ThermalGuard.CRITICAL, ThermalGuard.level(PowerManager.THERMAL_STATUS_SHUTDOWN, true))
    }

    @Test
    fun switchedOffIgnoresHeat() {
        assertEquals(ThermalGuard.NONE, ThermalGuard.level(PowerManager.THERMAL_STATUS_CRITICAL, false))
    }

    @Test
    fun warmPhoneStopsSpeculativeWorkOnly() {
        val warm = cool.copy(heat = ThermalGuard.WARM)
        assertTrue(warm.saving)
        assertTrue(BackgroundBudget.allows(warm, Work.NEXT))
        assertTrue(BackgroundBudget.allows(warm, Work.QUEUE))
        assertTrue(BackgroundBudget.allows(warm, Work.VISIBLE))
        assertTrue(BackgroundBudget.allows(warm, Work.CONTEXT))
        assertFalse(BackgroundBudget.allows(warm, Work.PREDICT))
        assertFalse(BackgroundBudget.allows(warm, Work.DEEP))
        assertEquals(8, BackgroundBudget.visibleRows(warm, 20))
    }

    @Test
    fun hotPhoneAlsoStopsScreenRows() {
        val hot = cool.copy(heat = ThermalGuard.HOT)
        assertTrue(BackgroundBudget.allows(hot, Work.NEXT))
        assertTrue(BackgroundBudget.allows(hot, Work.QUEUE))
        assertFalse(BackgroundBudget.allows(hot, Work.VISIBLE))
        assertFalse(BackgroundBudget.allows(hot, Work.CONTEXT))
    }

    @Test
    fun criticalKeepsOnlyTheNextSong() {
        val critical = cool.copy(heat = ThermalGuard.CRITICAL)
        assertTrue(BackgroundBudget.allows(critical, Work.NEXT))
        Work.values().filter { it != Work.NEXT }.forEach { assertFalse(it.name, BackgroundBudget.allows(critical, it)) }
    }

    @Test
    fun coolPhoneIsUnchanged() {
        Work.values().forEach { assertTrue(it.name, BackgroundBudget.allows(cool.copy(charging = true), it)) }
        assertFalse(cool.saving)
    }

    @Test
    fun noticeOnlyWhenBecomingWarmAndNotTooOften() {
        val gap = 30 * 60_000L
        assertTrue(ThermalGuard.shouldNotify(ThermalGuard.NONE, ThermalGuard.WARM, gap, 0L))
        assertFalse(ThermalGuard.shouldNotify(ThermalGuard.WARM, ThermalGuard.HOT, gap, 0L))
        assertFalse(ThermalGuard.shouldNotify(ThermalGuard.HOT, ThermalGuard.NONE, gap, 0L))
        assertFalse(ThermalGuard.shouldNotify(ThermalGuard.NONE, ThermalGuard.WARM, gap - 1, 0L))
    }
}
