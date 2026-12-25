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

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.graphics.Bitmap
import android.os.Looper
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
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
import org.robolectric.shadows.ShadowSystemClock

/** The cover of a song is stored for the widgets only when one is placed or shown in Settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetCoverDemandTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val manager: AppWidgetManager get() = AppWidgetManager.getInstance(app)
    private val real = WidgetArt.loader
    private val loaded = CopyOnWriteArrayList<String>()

    @Before
    fun covers() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        WidgetArt.loader = { _, url, px ->
            loaded += url
            Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        }
    }

    @After
    fun restore() {
        WidgetArt.loader = real
        SpotishitWidgets.removed(app, intArrayOf(7))
    }

    /** Places a widget as the launcher does, with the update that follows. */
    private fun place(provider: Class<*>) {
        shadowOf(manager).addBoundWidget(7, AppWidgetProviderInfo().apply { this.provider = ComponentName(app, provider) })
        SpotishitWidgets.render(app, 7)
    }

    private fun play(cover: String) {
        SpotishitWidgets.update(app, WidgetSnapshot(title = cover, artist = "Artist", playing = true, hasPrevious = false, art = cover, songId = 7))
        settle()
    }

    /** Lets the threads of the widgets finish what the main thread gave them, and the other way round. */
    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10L)
    }

    @Test
    fun withoutAWidgetNoCoverIsMade() {
        play("https://example.org/a")
        play("https://example.org/b")
        assertEquals(emptyList<String>(), loaded)
        assertTrue(WidgetCovers.lacksTrackArt(app))
    }

    @Test
    fun aPreviewInSettingsShowsTheCover() {
        play("https://example.org/preview")
        WidgetCovers.awaitTrackArt(app)
        settle()
        assertEquals(listOf("https://example.org/preview"), loaded)
        assertFalse(WidgetCovers.lacksTrackArt(app))
        WidgetCovers.awaitTrackArt(app)
        assertEquals("stored now", 1, loaded.size)
    }

    @Test
    fun aWidgetGetsTheCoverOfTheSongThatWasAlreadyPlaying() {
        play("https://example.org/playing")
        place(CompactWidget::class.java)
        settle()
        assertEquals(listOf("https://example.org/playing"), loaded)
        play("https://example.org/next")
        assertEquals("and that of the next song", "https://example.org/next", loaded.last())
    }

    @Test
    fun aPlacedWidgetIsSeenAtOnceAlthoughTheListIsKept() {
        assertEquals(0, SpotishitWidgets.placed(app, manager).size)
        place(CoverWidget::class.java)
        assertEquals(1, SpotishitWidgets.placed(app, manager).size)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertEquals("Android is asked again after a moment", 1, SpotishitWidgets.placed(app, manager).size)
    }
}
