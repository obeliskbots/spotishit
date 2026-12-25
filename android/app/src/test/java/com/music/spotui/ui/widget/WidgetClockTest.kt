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
package com.music.spotui.ui.widget

import android.app.AlarmManager
import android.app.Application
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Widgets are drawn again at an hour of the day only when something they show changes then. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetClockTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @After
    fun forget() = WidgetState.prefs(app).edit().clear().commit().let { }

    @Test
    fun eachPartHasItsOwnHours() {
        assertEquals(emptyList<Int>(), WidgetClock.hours(0))
        assertEquals(listOf(5, 12, 17, 22), WidgetClock.hours(WidgetClock.GREETING))
        assertEquals(listOf(4, 8, 12, 17, 21), WidgetClock.hours(WidgetClock.DAY_PART))
        assertEquals(listOf(4, 5, 8, 12, 17, 21, 22), WidgetClock.hours(WidgetClock.HOME))
        assertEquals(listOf(4, 5, 8, 12, 17, 21, 22), WidgetClock.hours(WidgetClock.PHONE_LOOK))
    }

    @Test
    fun theNextChangeIsLaterTodayOrTomorrow() {
        fun at(day: Int, hour: Int, second: Int = 0) = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, day, hour, 0, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(at(24, 17, 5), WidgetClock.next(WidgetClock.GREETING, at(24, 12, 5)))
        assertEquals(at(25, 5, 5), WidgetClock.next(WidgetClock.GREETING, at(24, 23)))
        assertEquals(0L, WidgetClock.next(0, at(24, 12)))
    }

    @Test
    fun onlyThePhonesOwnColoursFollowThePhone() {
        val sources = ColorSources(0xff802020.toInt(), 0xff200808.toInt(), 0xffff4050.toInt(), 0xff181818.toInt(), 0xff000000.toInt(), 0xffff3b4a.toInt())
        assertFalse(WidgetPalette.followsPhone(WidgetStyle(opacity = 100), sources))
        assertFalse(WidgetPalette.followsPhone(WidgetStyle(theme = WidgetConfig.THEME_ARTWORK), sources))
        assertTrue(WidgetPalette.followsPhone(WidgetStyle(theme = WidgetConfig.THEME_SYSTEM), sources))
        assertTrue(WidgetPalette.followsPhone(WidgetStyle(theme = WidgetConfig.THEME_CLEAR, opacity = 10), sources))
    }

    @Test
    fun aRedrawIsPlannedOnlyForWhatChanges() {
        WidgetRefreshPlan.plan(app, WidgetClock.GREETING)
        assertEquals("the greeting changes", 1, alarms.size)
        assertEquals("it changes on time while the phone is awake", 15 * 60_000L, alarms.single().windowLengthMs)
        assertFalse("the Home feed is not shown", WidgetRefreshPlan.showsHome(app))

        WidgetRefreshPlan.plan(app, 0)
        assertEquals("a song does not change with the hour", 0, alarms.size)

        WidgetRefreshPlan.plan(app, WidgetClock.HOME)
        assertEquals(1, alarms.size)
        assertTrue(WidgetRefreshPlan.showsHome(app))
    }
}
