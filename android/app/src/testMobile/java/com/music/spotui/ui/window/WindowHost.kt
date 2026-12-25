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

package com.music.spotui.ui.window

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import java.time.Duration
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Shows a composable in a window of a given size, where 1 dp is 1 pixel, and tells where its parts are. */
internal class WindowHost(widthDp: Int, heightDp: Int, content: @Composable WindowHost.() -> Unit) {
    private val places = mutableMapOf<String, Rect>()

    val activity: PageRendererGoneTest.PictureActivity
    val view: ComposeView

    init {
        runLeftoverComposeWork()
        val orientation = if (widthDp > heightDp) "land" else "port"
        RuntimeEnvironment.setQualifiers("w${widthDp}dp-h${heightDp}dp-$orientation-mdpi")
        activity = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup().get()
        view = ComposeView(activity)
        view.setContent { content() }
        activity.setContentView(view)
        settle()
    }

    /**
     * Lets animations and effects finish. Compose lays out changed parts when the window is drawn,
     * which does not happen in unit tests, so each step asks for a layout.
     */
    fun settle() = repeat(12) {
        view.getChildAt(0)?.requestLayout()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    /** Remembers the place of an element under [name]. */
    fun Modifier.named(name: String): Modifier = onGloballyPositioned { places[name] = it.boundsInRoot() }

    /** The place of the text [shown]. */
    fun text(shown: String): Rect =
        nodes().first { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == shown } }.boundsInRoot

    /** Taps the element described as [label]. */
    fun tap(label: String) {
        val node = nodes().first { label in it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }
        checkNotNull(node.config[SemanticsActions.OnClick].action).invoke()
        settle()
    }

    /** Every element that a screen reader finds. */
    fun nodes(): List<SemanticsNode> = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)

    operator fun get(name: String): Rect = checkNotNull(places[name]) { "$name was not laid out" }
}
