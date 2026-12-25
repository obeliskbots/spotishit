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

package com.music.spotui.connect

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.CastChannel
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Connect sheet: one list of outputs, named without explanations and short enough to fit the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ConnectSheetTest {
    private val devices = listOf(
        ConnectDevice("a", "Laptop", "Computer"),
        ConnectDevice("b", "Living Room", "CastVideo"),
        ConnectDevice("c", "Kitchen", "Speaker"),
        ConnectDevice("d", "Locked", "Speaker", restricted = true),
        ConnectDevice("e", "Bedroom", "Speaker"),
    )

    @Test
    fun theSheetNamesTheOutputsAndNothingElse() = show(devices) { sheet, nodes ->
        val texts = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        assertEquals(listOf("Connect", "This phone", "Laptop", "Living Room", "Kitchen", "Locked", "Bedroom"), texts)
        // Half of the screen holds this phone and five other outputs, so nothing has to be scrolled.
        assertTrue("height ${sheet.height}", sheet.height <= 891 * 2.625f / 2)
    }

    @Test
    fun anOutputThatTakesNoCommandsCannotBeChosen() = show(devices) { _, nodes ->
        fun row(name: String) = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("$name, Spotify Connect") }
        assertTrue(SemanticsProperties.Disabled in row("Locked").config)
        assertTrue(SemanticsProperties.Disabled !in row("Kitchen").config)
        assertTrue(SemanticsActions.OnClick in row("Kitchen").config)
    }

    @Test
    fun withoutOtherOutputsTheSheetSaysSo() = show(emptyList()) { _, nodes ->
        assertTrue(nodes.any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "No other devices found" } })
    }

    @Test
    fun aSpeakerIsListedOnceUnderItsRoute() {
        val activity = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val picker = ConnectPicker(activity.get()) {}
        val speaker = CastDevice("1", "Kitchen", "Nest Mini", "192.168.1.20", CastChannel.DEFAULT_PORT, video = false)
        val choices = picker.choices(listOf(speaker, speaker))
        assertEquals(listOf("Kitchen" to OutputRoute.CAST), choices.map { it.name to it.route })
        activity.pause().stop().destroy()
    }

    @Test
    fun aSpeakersAddressMayNameAPort() {
        assertEquals(SpeakerAddress("192.168.1.20", CastChannel.DEFAULT_PORT), SpeakerAddress.read(" 192.168.1.20 "))
        assertEquals(SpeakerAddress("kitchen.local", 9000), SpeakerAddress.read("kitchen.local:9000"))
        for (wrong in listOf("", ":8009", "kitchen:", "kitchen:0", "kitchen:70000", "a b", "fe80::1")) assertNull(wrong, SpeakerAddress.read(wrong))
    }

    private fun show(devices: List<ConnectDevice>, check: (View, List<SemanticsNode>) -> Unit) {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val picker = ConnectPicker(controller.get()) {}
        picker.show(devices)
        val view = ComposeView(controller.get())
        view.setContent { Column { ConnectSheetContent(picker) } }
        controller.get().setContentView(
            view,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        check(view, roots(view).flatMap { root -> tree(root.semanticsOwner.unmergedRootSemanticsNode) })
        controller.pause().stop().destroy()
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
