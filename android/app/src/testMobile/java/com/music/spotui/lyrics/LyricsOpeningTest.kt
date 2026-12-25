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
package com.music.spotui.lyrics

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.music.spotui.lyrics.studio.StudioLyricsView
import com.music.spotui.lyrics.studio.StudioUiState
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest.PictureActivity
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers

/** What the full-screen lyrics show when they are opened from the card in Now Playing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsOpeningTest {
    private lateinit var controller: ActivityController<PictureActivity>
    private lateinit var page: FrameLayout

    @Before
    fun openPage() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        runLeftoverComposeWork()
        SpicyPerformance.foreground(true)
        SpicyData.sources = OneExtension()
        controller = Robolectric.buildActivity(PictureActivity::class.java).setup()
        page = FrameLayout(controller.get())
        controller.get().setContentView(page)
    }

    @After
    fun closePage() {
        controller.pause().stop().destroy()
        SpicyData.sources = LyricsSources()
        SpicyPerformance.foreground(false)
        // The check of an idle player runs every two seconds, and ends when no lyrics are open.
        passFrames(3_000)
    }

    @Test
    fun theLyricsOfTheCardAreShownAtOnce() {
        val card = open(inline = true)
        waitFor { state(card).lines.isNotEmpty() }

        val fullScreen = open(inline = false)

        assertFalse("The place of the lyrics is empty", state(fullScreen).loading)
        assertEquals(listOf("First line"), state(fullScreen).lines.map { it.text })
    }

    private fun open(inline: Boolean): View =
        SpicyLyrics.build(controller.get(), inline, null, "Song", "Artist", "Album").also(page::addView)

    private fun state(lyrics: View): StudioUiState {
        val studio = (0 until (lyrics as ViewGroup).childCount).map(lyrics::getChildAt).filterIsInstance<StudioLyricsView>().single()
        return ReflectionHelpers.getField(studio, "state")
    }

    /** Lets the lookup answer, which runs on a worker, for at most 10 s. */
    private fun waitFor(answered: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!answered()) {
            check(System.nanoTime() < end) { "The lookup has not answered" }
            passFrames(FRAME_MS)
            Thread.sleep(5)
        }
    }

    private fun passFrames(ms: Long) = repeat((ms / FRAME_MS).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
    }

    /** One lyrics extension that knows every song; nothing else answers. */
    private class OneExtension : LyricsSources() {
        override fun online(context: Context) = true
        override fun front() = true
        override fun clientKey(context: Context) = ""
        override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? = null
        override fun spotify(context: Context, spotifyId: String): JSONObject? = null
        override fun lrclib(title: String, artist: String, album: String, duration: Long): JSONObject? = null
        override fun surfaces(context: Context, spotifyId: String, title: String, artist: String) = Unit
        override fun hasExtensions() = true
        override fun extensions(
            spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>,
        ): JSONObject = JSONObject()
            .put("mode", "Line")
            .put("lines", JSONArray().put(JSONObject().put("text", "First line").put("start", 1_000).put("end", 3_000)))
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
