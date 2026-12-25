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
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.GithubNudge
import com.music.spotui.ui.onboarding.Wordmark
import com.music.spotui.update.UpdateNotice
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** The cards and the name of the app on a phone whose language is written from right to left. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
class RightToLeftCardsTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().apply {
        applicationInfo.flags = applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    }

    @Test
    fun theNameOfTheAppIsNotTurnedAround() {
        // A test before this one can leave a composition whose work holds up this one's.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        runLeftoverComposeWork()
        val view = ComposeView(activity).apply {
            setContent {
                Column {
                    for (direction in LayoutDirection.entries) CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Wordmark(startDelayMs = 0) }
                    }
                }
            }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(WIDTH, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Each letter waits a little longer than the one before it, by the computer's clock and not by the test's.
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            Thread.sleep(100)
        }
        val picture = Bitmap.createBitmap(WIDTH, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val half = view.height / 2
        val (leftToRight, rightToLeft) = listOf(0, half).map { top -> drawn(picture, top until top + half) }
        assertTrue("something is drawn", leftToRight.size > 100)
        assertEquals("the letters stand in the same order", leftToRight, rightToLeft)
    }

    /** How much is drawn in each column of [rows], from the first letter to the last. */
    private fun drawn(picture: Bitmap, rows: IntRange): List<Int> =
        (0 until WIDTH).map { x -> rows.count { Color.alpha(picture.getPixel(x, it)) > 128 } }
            .dropWhile { it == 0 }.dropLastWhile { it == 0 }

    @Test
    fun theCardsStandTheOtherWayRound() {
        mirrored("update") { UpdateNotice.card(activity) }
        mirrored("GitHub") {
            val type = Class.forName(GithubNudge::class.java.name + "\$Card")
            val stage = ClassParameter.from(Int::class.java, 1)
            ReflectionHelpers.getField(ReflectionHelpers.callConstructor(type, ClassParameter.from(Context::class.java, activity), stage), "root")
        }
    }

    /** Checks that every text and row of the view stands as far from the right as it stood from the left. */
    private fun mirrored(name: String, make: () -> View) {
        val places = listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL).map { direction ->
            val view = make().apply { layoutDirection = direction }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(4_000, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, WIDTH, view.measuredHeight)
            ArrayList<Pair<String, Int>>().also { found -> collect(view, 0, 0, direction == View.LAYOUT_DIRECTION_RTL, found) }
        }
        assertTrue("$name is filled", places[0].size > 3)
        for ((one, other) in places[0].zip(places[1])) {
            assertTrue("$name: '${one.first}' starts at ${one.second} and ${other.second}", kotlin.math.abs(one.second - other.second) <= 1)
        }
    }

    /** The distance of each text from the side on which reading starts. */
    private fun collect(view: View, left: Int, top: Int, fromRight: Boolean, found: MutableList<Pair<String, Int>>) {
        val x = left + view.left
        if (view is TextView) found += view.text.toString().take(20) to if (fromRight) WIDTH - x - view.width else x
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), x, top, fromRight, found)
    }

    private companion object {
        const val WIDTH = 720
    }
}
