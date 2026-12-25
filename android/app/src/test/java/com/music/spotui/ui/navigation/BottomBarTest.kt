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

package com.music.spotui.ui.navigation

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.material3.NavigationBar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.ui.PageRendererGoneTest
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The tabs of the bottom bar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class BottomBarTest {

    /** The floating bar of a new install has a place of its own; this is about the plain bar. */
    @Before
    fun useThePlainBar() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(Looks.save(context, Looks.Look("Classic")))
        LookUi.init(context)
    }

    @Test
    fun iconAndNameStandInTheMiddleOfTheBar() {
        for (barDp in listOf(56, 68)) for (density in listOf(2.625f, 3f)) for (fontScale in listOf(1f, 1.3f)) {
            show(barDp, Density(density, fontScale)) { nodes ->
                val icon = nodes.first { "Liked" in it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }
                val name = nodes.first { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "Liked" } }
                val above = icon.positionInRoot.y + ICON_EDGE_DP * density
                val below = barDp * density - (name.positionInRoot.y + name.textLayout().firstBaseline)
                assertEquals("bar $barDp dp, density $density, font scale $fontScale", above, below, density)
            }
        }
    }

    private fun show(barDp: Int, density: Density, check: (List<SemanticsNode>) -> Unit) {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                Column {
                    NavigationBar(Modifier.height(barDp.dp), windowInsets = WindowInsets(0, 0, 0, 0)) {
                        NavigationItems(rememberNavController(), listOf(Routes.Home, Routes.Liked, Routes.Library), current = null)
                    }
                }
            }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        check(roots(view).flatMap { root -> tree(root.semanticsOwner.unmergedRootSemanticsNode) })
        controller.pause().stop().destroy()
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        checkNotNull(config[SemanticsActions.GetTextLayoutResult].action).invoke(results)
        return results.single()
    }

    private companion object {
        /** The empty edge of a tab's icon above what is drawn. */
        const val ICON_EDGE_DP = 1.5f
    }
}
