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

package com.music.spotui.lyrics.studio

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.Lang
import com.music.spotui.stream.TestLanguage
import com.music.spotui.ui.PageRendererGoneTest.PictureActivity
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Lyrics are shown as they are written, also where a line equals one of the app's own words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsAsWrittenTest {
    @After
    fun english() = TestLanguage.reset(RuntimeEnvironment.getApplication())

    @Test
    fun aLineThatEqualsAWordOfTheAppIsNotTranslated() {
        TestLanguage.use(RuntimeEnvironment.getApplication(), "pt-BR", mapOf("Back" to "Voltar", "Hide" to "Ocultar"))
        // A line without times, a line with a time for each word, and a translation below each.
        val timed = StudioLine(0, "Back", listOf(StudioWord(0, 900, "Back")), translation = "Hide")
        assertEquals(listOf("Back", "Hide"), textsOf(StudioLine(0, "Back", translation = "Hide")))
        assertEquals(listOf("Back", "Hide"), textsOf(timed))
    }

    /** The different texts on screen for [line], as the text layer of Compose shows them. */
    private fun textsOf(line: StudioLine): List<String> {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent {
            StudioLyricsPanel(
                lines = listOf(line), trackKey = "song", clock = LyricsClock(0), isPlaying = false, active = true,
                loading = false, config = StudioConfig(translate = true), inline = false, footer = null, onSeekToLine = {},
            )
        }
        controller.get().setContentView(view)
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val texts = roots(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { Lang.t(it.text) }
        controller.pause().stop().destroy()
        return texts.distinct()
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())
}
