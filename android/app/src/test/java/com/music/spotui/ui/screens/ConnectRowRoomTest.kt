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

package com.music.spotui.ui.screens

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.SoundFx
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.PageRendererGoneTest
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The row under the playback buttons: a long device name must leave room for the queue button at its end. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-mdpi")
class ConnectRowRoomTest {
    @Suppress("UNCHECKED_CAST")
    private val output = TvCast::class.java.getDeclaredField("_activeName").apply { isAccessible = true }.get(TvCast) as MutableStateFlow<String?>

    @After
    fun forget() = show(null)

    /** Names the TV that plays, and waits until the row is told. */
    private fun show(name: String?) = runBlocking {
        output.value = name
        withTimeout(5_000) { TvCast.activeName.first { it == name } }
        Unit
    }

    @Test
    fun theQueueButtonIsWholeInEveryWindow() {
        show("Television in the living room")
        val missing = listOf(300, 320, 340, 360, 411).flatMap { width ->
            listOf(1f, 1.3f, 2f).mapNotNull { scale ->
                val queue = queueWidth(width, scale)
                if (queue < 20f) "$width dp, text $scale: $queue" else null
            }
        }
        assertEquals(emptyList<String>(), missing)
    }

    /** Without the device and Share, which the layout of Now Playing can hide, the queue button stays at the end of the row. */
    @Test
    fun theQueueButtonStaysWhenShareAndDevicesAreHidden() {
        val app = RuntimeEnvironment.getApplication()
        val layout = app.getSharedPreferences("spotishit_now", 0)
        // The layout is read with the context that the sound settings keep; an earlier test may have left its own.
        val kept = SoundFx::class.java.getDeclaredField("app").apply { isAccessible = true }
        val before = kept.get(null)
        kept.set(null, app)
        layout.edit().putString("hidden", "[\"share\"]").commit()
        try {
            val row = shown(360, 1f) { "Queue" in it || "Share" in it || "Device" in it }
            assertEquals(listOf("Queue"), row.map { it.first })
            assertEquals("its place", 335f, row.single().second.right, 0.5f)
        } finally {
            layout.edit().clear().commit()
            kept.set(null, before)
        }
    }

    /** The visible width of the queue button in a window of [width] dp. */
    private fun queueWidth(width: Int, fontScale: Float): Float =
        shown(width, fontScale) { it == "Queue" }.singleOrNull()?.second?.let { minOf(it.right, width.toFloat()) - it.left } ?: 0f

    /** The buttons of the row whose name is [wanted], with their places, in a window of [width] dp. */
    private fun shown(width: Int, fontScale: Float, wanted: (String) -> Boolean): List<Pair<String, Rect>> {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        val song = SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:1")
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box { Box(Modifier.width(width.dp)) { PlayerConnectRow(NavController(controller.get()), controller.get(), song) } }
            }
        }
        controller.get().setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val buttons = roots(view).flatMap { tree(it.semanticsOwner.unmergedRootSemanticsNode) }.flatMap { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.filter(wanted).map { it to node.boundsInRoot }
        }
        controller.pause().stop().destroy()
        return buttons
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
