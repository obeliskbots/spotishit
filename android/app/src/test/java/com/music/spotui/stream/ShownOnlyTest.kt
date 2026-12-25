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
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.music.spotui.downloads.KeptDownloads
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Parts of the screen that follow something: they do so only while they are shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShownOnlyTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val opened = ArrayList<String>()

    private val host = object : SoundSettings.Host {
        override fun open(title: String, parent: String?, build: Runnable) {
            opened += title
            content.removeAllViews()
            build.run()
        }

        override fun content() = content
    }

    @After
    fun clear() {
        TestLanguage.reset(activity)
        activity.getSharedPreferences("spotishit_kept_downloads", 0).edit().clear().commit()
    }

    @Test
    fun aCardRestsWhileItsWindowIsHidden() {
        SoundFx.init(activity)
        var looks = 0
        val card = object : GlassCard(activity) {
            override fun sync() {
                looks++
            }
        }
        activity.setContentView(card)
        fun after(seconds: Long): Int {
            looks = 0
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
            return looks
        }
        card.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertEquals(5, after(5))
        card.dispatchWindowVisibilityChanged(View.GONE)
        assertEquals(0, after(60))
        card.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertTrue("it does not follow the song again", looks >= 1)
        assertEquals(5, after(5))
    }

    @Test
    fun theEndOfASyncLeavesTheNextPageOpen() {
        activity.setContentView(ScrollView(activity).apply { addView(content) })
        KeptDownloadsSettings.page(activity, host, "Data and storage")
        KeptDownloadsSettings.redrawShown()
        assertEquals(listOf("Downloaded playlists", "Downloaded playlists"), opened)
        host.open("Sound", null) { content.addView(TextView(activity)) }
        KeptDownloadsSettings.redrawShown()
        assertEquals("Sound", opened.last())
    }

    @Test
    fun aPlaylistKeepsItsName() {
        TestLanguage.use(activity, "de", mapOf("Home" to "Startseite"))
        activity.setContentView(ScrollView(activity).apply { addView(content) })
        // The list is stored before the next check is planned, which needs the app's own process.
        runCatching { KeptDownloads.keep(activity, KeptDownloads.PLAYLIST, "p1", "Home", "") }
        KeptDownloadsSettings.page(activity, host, "Data and storage")
        val texts = texts(content)
        assertTrue("$texts", "Home" in texts)
        assertTrue("$texts", "Startseite" !in texts)
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }
}
