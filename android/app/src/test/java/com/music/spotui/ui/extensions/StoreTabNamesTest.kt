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

package com.music.spotui.ui.extensions

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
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

/** The names of the tabs at the bottom of the extension store. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class StoreTabNamesTest {
    @Test
    fun aNameIsWholeInTheLargestTextSize() {
        for (fontScale in listOf(1f, 1.3f, 2f, 2.4f)) {
            val names = names(fontScale)
            assertEquals(StoreTab.entries.map { it.label }, names.map { it.layoutInput.text.text })
            val cut = names.filter { it.multiParagraph.maxIntrinsicWidth > it.layoutInput.constraints.maxWidth }.map { it.layoutInput.text.text }
            assertEquals("cut off at $fontScale", emptyList<String>(), cut)
            if (fontScale == 1f) assertEquals("no name is smaller than the others", 1, names.map { it.size.height }.toSet().size)
        }
    }

    /** The first extension a listener installs is counted as one. */
    @Test
    fun oneExtensionIsNotNamedInThePlural() {
        assertEquals(listOf("0 extensions on this phone", "1 extension on this phone", "2 extensions on this phone"), (0..2).map(::installedCount))
    }

    private fun names(fontScale: Float): List<TextLayoutResult> {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, fontScale)) {
                StoreBottomBar(StoreTab.Discover, badge = false) {}
            }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val found = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }.filter { SemanticsActions.GetTextLayoutResult in it.config }.map { node ->
            mutableListOf<TextLayoutResult>().also { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(it) }.single()
        }
        assertTrue("the bar is drawn", found.isNotEmpty())
        controller.pause().stop().destroy()
        return found
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
