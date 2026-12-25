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
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.lyrics.studio.StudioLyricsView
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest.PictureActivity
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/** The lyrics style can be changed from the lyrics settings of both styles. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsStyleChoiceTest {
    private lateinit var controller: ActivityController<PictureActivity>
    private lateinit var lyrics: View

    @Before
    fun holdFrames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        runLeftoverComposeWork()
        SpicyPerformance.foreground(true)
        controller = Robolectric.buildActivity(PictureActivity::class.java).setup()
    }

    @After
    fun leave() {
        controller.pause().stop().destroy()
        SpicyPerformance.foreground(false)
        // The check of an idle player runs every two seconds, and ends when no lyrics are open.
        passFrames(3_000)
    }

    @Test
    fun classicLeadsBackToStudio() {
        openLyrics("classic")
        shown().filterIsInstance<SpicyNativeLyricsView>().single().openSettings()

        choose("Studio")

        assertEquals("studio", chosenStyle())
        assertEquals(1, shown().count { it is StudioLyricsView })
        assertEquals(0, shown().count { it is SpicyNativeLyricsView })
    }

    @Test
    fun studioLeadsToClassic() {
        openLyrics("studio")
        press(controller.get().window.decorView, "Lyrics settings")

        choose("Classic")

        assertEquals("classic", chosenStyle())
        assertEquals(1, shown().count { it is SpicyNativeLyricsView })
        assertEquals(0, shown().count { it is StudioLyricsView })
    }

    private fun openLyrics(style: String) {
        settings().edit().putString("spicy_lyrics_style", style).commit()
        lyrics = SpicyLyrics.build(controller.get(), false, null, "", "", "")
        controller.get().setContent { AndroidView({ lyrics }, Modifier.fillMaxSize()) }
        passFrames(100)
        // The windows of these tests never tell their views that they are visible.
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(lyrics, "mAttachInfo"), "mWindowVisibility", View.VISIBLE)
        lyrics.dispatchWindowVisibilityChanged(View.VISIBLE)
        passFrames(1_000)
    }

    /** Presses [style] in the open sheet and closes the sheet. */
    private fun choose(style: String) {
        passFrames(1_000)
        val sheet = ShadowDialog.getLatestDialog() as ComponentDialog
        press(checkNotNull(sheet.window).decorView, style)
        passFrames(500)
        sheet.onBackPressedDispatcher.onBackPressed()
        passFrames(2_000)
    }

    /** Presses the control of [window] with this text or name. */
    private fun press(window: View, name: String) {
        val nodes = views(window).filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }
        val node = nodes.first { node ->
            SemanticsActions.OnClick in node.config &&
                (node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } ||
                    name in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
        }
        checkNotNull(node.config[SemanticsActions.OnClick].action).invoke()
    }

    private fun settings() = controller.get().getSharedPreferences("settings_prefs", 0)

    private fun chosenStyle() = settings().getString("spicy_lyrics_style", "")

    private fun shown(): List<View> = views(controller.get().window.decorView)

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun passFrames(ms: Long) = repeat((ms / FRAME_MS).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
