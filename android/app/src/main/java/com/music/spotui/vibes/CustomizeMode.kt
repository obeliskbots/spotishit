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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.nowplaying.NowPlayingPane

/** The parts of the app the Customize editor can change, each with the name its panel shows. */
internal enum class Part(val title: String) {
    DESIGNS("Designs"),
    COLOURS("Colours"),
    FONT("Font"),
    SHAPES("Shapes"),
    DECOR("Effects"),
    LAYOUT("Home layout"),
    CHIPS("Filter chips"),
    BACKGROUND("Glow"),
    TABS("Tab bar"),
    MINI("Now Playing bar"),
    LIBRARY_LAYOUT("Layout"),
    LIBRARY_COVERS("Covers"),
    LIBRARY_TOP("Title and chips"),
    LIBRARY_BACKDROP("Background"),
    BACKDROP("Background"),
    COVER("Cover"),
    TITLE("Song title"),
    LIKE("Like button"),
    SEEK("Seek bar"),
    BUTTONS("Buttons"),
}

/** The screens the editor edits on, each with the parts that can be tapped there. */
internal enum class EditorPage(val title: String, val route: String, val parts: List<Part>) {
    HOME(
        "Home", Routes.Home.route,
        listOf(Part.LAYOUT, Part.CHIPS, Part.BACKGROUND, Part.MINI, Part.TABS),
    ),
    LIBRARY(
        "Library", Routes.Library.route,
        listOf(Part.LIBRARY_LAYOUT, Part.LIBRARY_COVERS, Part.LIBRARY_TOP, Part.LIBRARY_BACKDROP, Part.MINI, Part.TABS),
    ),
    PLAYING(
        "Now Playing", Routes.Player.route,
        listOf(Part.COVER, Part.BACKDROP, Part.TITLE, Part.SEEK, Part.BUTTONS, Part.LIKE),
    );

    /** The parts with a place on this page: its own ones and the effects along its top. */
    val placed: List<Part> = parts + Part.DECOR

    companion object {
        /** Parts that belong to the whole app and can be edited on any page. */
        val EVERYWHERE = listOf(Part.DESIGNS, Part.COLOURS, Part.FONT, Part.SHAPES, Part.DECOR)
    }
}

/**
 * Whether the Customize editor is open, and what the app's screens tell it. While the editor is
 * open the app itself is shown smaller above the editor's panel, so what is edited is always the
 * real app. Screens mark their parts with [customizePart]; outside the editor that does nothing.
 */
object CustomizeMode {
    /** The editor's state while it is open, or null. Kept here, so it outlives the activity. */
    internal var ui by mutableStateOf<EditorUi?>(null)

    /** True while the editor is open. */
    val open: Boolean get() = ui != null

    /** The size at which the app is shown now, 1 being full size. Read when a list is flung (see [StageFlingBehavior]). */
    @Volatile
    var scale = 1f
        internal set

    /** Where each part is on the screen, in pixels of the app's own window. */
    internal val regions = mutableStateMapOf<Part, Rect>()

    /** Counts demonstrations of a song change, which the Now Playing cover plays without changing the song. */
    var skipDemo by mutableIntStateOf(0)
        internal set

    /** Counts demonstrations of the like animation, played without liking the song. */
    var likeDemo by mutableIntStateOf(0)
        internal set

    /** Whether the cover is shown as playing or paused in the editor, or null to follow the player. */
    var playingDemo by mutableStateOf<Boolean?>(null)
        internal set

    /** Counts demonstrations of the Library entrance animation. */
    var enterDemo by mutableIntStateOf(0)
        internal set

    /** [playing], unless the editor is showing how the cover looks while playing or paused. */
    fun showsPlaying(playing: Boolean): Boolean = if (ui == null) playing else playingDemo ?: playing
}

/** Tells the Customize editor where [part] is while the editor is open; does nothing otherwise. */
internal fun Modifier.customizePart(part: Part): Modifier =
    if (CustomizeMode.open) this then PartElement(part) else this

private data class PartElement(val part: Part) : ModifierNodeElement<PartNode>() {
    override fun create() = PartNode(part)

    override fun update(node: PartNode) {
        node.part = part
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "customizePart"
    }
}

private class PartNode(var part: Part) : Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val box = coordinates.boundsInRoot()
        if (box.isEmpty) {
            if (owners[part] === this) CustomizeMode.regions.remove(part)
            return
        }
        owners[part] = this
        if (CustomizeMode.regions[part] != box) CustomizeMode.regions[part] = box
    }

    override fun onDetach() {
        if (owners[part] === this) {
            owners.remove(part)
            CustomizeMode.regions.remove(part)
        }
    }

    private companion object {
        /** The element that reported each part last, so a screen that leaves does not clear its successor's place. */
        val owners = HashMap<Part, PartNode>()
    }
}

/**
 * Moves the app to the screen the editor is on. The editor keeps one entry of its own on top of
 * the back stack; closing it goes back to where the listener was, or, when the new look is kept,
 * to the edited screen as an ordinary one.
 */
@Composable
internal fun CustomizeNavigation(nav: NavHostController) {
    val ui = CustomizeMode.ui
    LaunchedEffect(ui, ui?.page) {
        if (ui == null) return@LaunchedEffect
        val current = nav.currentDestination?.route
        if (!ui.entered) {
            ui.entered = true
            nav.navigate(ui.page.route)
        } else if (current != ui.page.route) {
            nav.navigate(ui.page.route) {
                if (current != null) popUpTo(current) { inclusive = true }
            }
        }
    }
    LaunchedEffect(ui, ui?.closing) {
        if (ui == null || !ui.entered) return@LaunchedEffect
        when (ui.closing) {
            Closing.NO -> Unit
            Closing.BACK -> nav.popBackStack()
            Closing.STAY -> {
                val start = nav.graph.findStartDestination().id
                nav.navigate(if (ui.page == EditorPage.LIBRARY) Routes.Library.route else Routes.Home.route) {
                    popUpTo(start) { inclusive = ui.page != EditorPage.LIBRARY }
                    launchSingleTop = true
                }
                if (ui.page == EditorPage.PLAYING) NowPlayingPane.show(nav)
            }
        }
    }
}
