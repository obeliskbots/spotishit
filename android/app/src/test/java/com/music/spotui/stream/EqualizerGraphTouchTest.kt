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
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Touches on the curve of the Equalizer page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class EqualizerGraphTouchTest {
    private lateinit var activity: Activity
    private lateinit var content: LinearLayout

    private val graph: View get() = content.descendants().first { it is EqualizerGraph }
    private val master: Switch get() = content.descendants().filterIsInstance<Switch>().first()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(ScrollView(activity).apply { addView(content) })
        EqualizerPage.open(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) = build.run()
            override fun content() = content
        })
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the curve is laid out", graph.width > 0)
    }

    private fun touch(action: Int, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, graph.width / 2f, y, 0)
        graph.dispatchTouchEvent(event)
        event.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The swipe that goes Home starts on the curve and is then taken over by Android. */
    @Test
    fun aTouchThatAndroidTakesOverChangesNothing() {
        touch(MotionEvent.ACTION_DOWN, graph.height - 1f)
        touch(MotionEvent.ACTION_MOVE, graph.height - 2f)
        touch(MotionEvent.ACTION_CANCEL, graph.height - 2f)

        assertFalse("nothing is saved for this device", saved())
        assertFalse("the equalizer stays off", SavedEqualizers.profile(activity).on)
        assertFalse(master.isChecked)
        assertFalse("the sound is as before", SoundFx.config.eq)
    }

    @Test
    fun aBandThatIsDraggedIsSaved() {
        touch(MotionEvent.ACTION_DOWN, graph.height / 2f)
        touch(MotionEvent.ACTION_MOVE, graph.height - 2f)
        touch(MotionEvent.ACTION_UP, graph.height - 2f)

        val saved = SavedEqualizers.profile(activity)
        assertTrue(saved.on)
        assertEquals(1, saved.bands.count { it == -12f })
        assertTrue(master.isChecked)
    }

    @Test
    fun aTouchThatMovesNothingSavesNothing() {
        touch(MotionEvent.ACTION_DOWN, graph.height / 2f)
        touch(MotionEvent.ACTION_UP, graph.height / 2f)

        assertFalse(saved())
    }

    private fun saved() = SoundFx.prefs(activity).contains(SavedEqualizers.profileKey(activity))

    private fun ViewGroup.descendants(): Sequence<View> = sequence {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            yield(child)
            if (child is ViewGroup) yieldAll(child.descendants())
        }
    }
}
