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
package com.music.spotui.stream

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The scale under the speed slider names the places at which the slider really stands. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w384dp-h800dp-mdpi")
class SpeedPageScaleTest {
    @Test
    fun normalSpeedIsNamedWhereTheSliderStands() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        SpeedPage.open(activity, object : SoundSettings.Host {
            override fun open(title: String, parent: String, build: Runnable) = build.run()
            override fun content() = column
        })
        activity.setContentView(column)
        column.measure(MeasureSpec.makeMeasureSpec(384, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        column.layout(0, 0, 384, column.measuredHeight)

        val slider = views(column).filterIsInstance<SeekBar>().first()
        val label = views(column).filterIsInstance<TextView>().first { it.text.toString() == "1×" }
        val track = slider.width - slider.paddingLeft - slider.paddingRight
        val normal = (1f - 0.5f) / (2f - 0.5f)
        val thumb = column.leftOf(slider) + slider.paddingLeft + track * normal
        assertEquals(thumb, column.leftOf(label) + label.width / 2f, 8f)
    }

    private fun ViewGroup.leftOf(view: View): Int = Rect().also { offsetDescendantRectToMyCoords(view, it) }.left

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }
}
