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

package com.music.spotui.vibes

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import java.io.File
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The names of the pages at the top of the Customize editor. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class PageNamesTest {
    private val english = EditorPage.entries.map { it.title }

    @Test
    fun theNamesAreWholeInLargeText() {
        assertEquals(emptyList<String>(), listOf(1f, 1.3f, 2f).flatMap { cut(english, it) })
    }

    @Test
    fun theNamesAreWholeInEveryLanguage() {
        val tables = File("src/main/assets/lang").listFiles { file -> file.extension == "json" }!!
        val names = tables.map { file ->
            val table = JSONObject(file.readText())
            english.map { table.getString(it) }
        }
        assertEquals(21, names.size)
        assertEquals(emptyList<String>(), names.flatMap { cut(it, 1f) })
        // The room on a screen of 320 dp.
        assertEquals(emptyList<String>(), listOf(1f, 1.3f, 2f).flatMap { scale -> names.flatMap { cut(it, scale, width = 194.dp) } })
    }

    /** The names that do not fit in the space between the buttons of the bar. */
    private fun cut(names: List<String>, fontScale: Float, width: Dp = 255.dp): List<String> {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, fontScale)) {
                Box { PageNames(names, selected = 0, onSelect = {}, modifier = Modifier.width(width)) }
            }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val found = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }.filter { SemanticsActions.GetTextLayoutResult in it.config }.map { node ->
            mutableListOf<TextLayoutResult>().also { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(it) }.single()
        }
        assertEquals(names, found.map { it.layoutInput.text.text })
        controller.pause().stop().destroy()
        return found.filter { it.multiParagraph.maxIntrinsicWidth > it.layoutInput.constraints.maxWidth }.map { "${it.layoutInput.text} at $fontScale" }
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
