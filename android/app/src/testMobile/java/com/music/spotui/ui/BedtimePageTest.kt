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
package com.music.spotui.ui

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.music.spotui.bedtime.Bedtime
import com.music.spotui.bedtime.BedtimePlan
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.ui.bedtime.BedtimeDial
import com.music.spotui.ui.bedtime.BedtimeScreen
import com.music.spotui.ui.bedtime.BedtimeSetup
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bedtime with its dial in the windows of phones, with large text and in Arabic. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class BedtimePageTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    @Before
    fun prepare() {
        // What Google Play services look for in the manifest, which unit tests do not have.
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData =
            Bundle().apply { putInt("com.google.android.gms.version", 12_451_000) }
    }

    @After
    fun reset() {
        app.getSharedPreferences(Bedtime.PREFS, 0).edit().clear().commit()
        Bedtime.resetForTest()
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun everyControlIsReached() {
        val windows = listOf(
            PhoneWindow(411, 830), PhoneWindow(360, 640, 1.3f, buttons = 48), PhoneWindow(320, 568, 2f, buttons = 48),
            PhoneWindow(300, 520, 2f, buttons = 48), PhoneWindow(360, 400), PhoneWindow(640, 360, buttons = 48), PhoneWindow(830, 411, 1.3f),
        )
        val faults = windows.flatMap { window ->
            val page = window.open({ BedtimeScreen {} }) { window.faults(controls(), listOf("Back", "Bedtime", "Wake up", "Turn on"), least = 20f) }
            val first = window.open({ BedtimeSetup {} }) { window.faults(controls(), listOf("Bedtime", "Wake up", "Turn on", "Not now"), least = 20f) }
            page.map { "page, $window: $it" } + first.map { "first start, $window: $it" }
        }
            // The times on the dial are drawn smaller than they are measured; the next test looks at them.
            .filterNot { "cut off" in it && ("Bedtime" in it || "Wake up" in it) }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun theTimesLieInsideTheRing() {
        val faults = ArrayList<String>()
        for (language in listOf("en", "de", "ar")) SourceLanguageTables.inLanguage(app, language) {
            for (size in listOf(196, 240, 300)) for (text in listOf(1f, 1.3f, 2f)) {
                var height = 0
                val times = dial(size, text) { height = picture().height; controls().filter { it.name == Lang.t("Bedtime") || it.name == Lang.t("Wake up") } }
                assertEquals(2, times.size)
                val middle = Offset(200f, height / 2f)
                val ring = size * 0.105f
                val hours = size / 2f - ring * 2.45f - 11f * text / 2f
                for (time in times) with(time.seen) {
                    val far = maxOf(hypot(left - middle.x, top - middle.y), hypot(right - middle.x, bottom - middle.y))
                    if (far > size / 2f - ring) faults += "$language $size $text: ${time.name} lies on the ring"
                    if (maxOf(abs(top - middle.y), abs(bottom - middle.y)) > hours) faults += "$language $size $text: ${time.name} lies on the hours"
                }
            }
        }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun theDialIsNoMirrorOfItself() {
        val ltr = dial(200, 1f) { picture() }
        val rtl = dial(200, 1f, rightToLeft = true) { picture() }
        // Its middle holds the times, whose icons change sides.
        val different = (0 until 400 * ltr.height).count { i ->
            val x = i % 400
            val y = i / 400
            val a = ltr.getPixel(x, y)
            val b = rtl.getPixel(x, y)
            hypot(x - 200f, y - ltr.height / 2f) > 78f && (0..16 step 8).any { abs((a shr it and 255) - (b shr it and 255)) > 64 }
        }
        assertEquals(0, different)
    }

    private fun <T> dial(size: Int, text: Float, rightToLeft: Boolean = false, use: ShownPage.() -> T): T =
        PhoneWindow(400, 400, text, status = 0, rightToLeft = rightToLeft).open({
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BedtimeDial(BedtimePlan(on = true), size.dp, {}) }
        }, use)
}
