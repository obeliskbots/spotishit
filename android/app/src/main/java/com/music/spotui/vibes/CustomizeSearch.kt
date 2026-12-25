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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.MontserratSans

/*
 * The search of the Customize editor: a small icon in the top bar that opens into a field. A
 * result opens the panel it names and shows the place in it.
 */

/** Something the editor can change, as the search finds it. */
internal class CustomizeEntry(
    /** The heading or setting in English, which is also the key of its translation. */
    val title: String,
    val part: Part,
    /** The heading the panel scrolls to, or null for the panel as a whole. */
    val heading: String? = null,
    /** The fold of the panel that holds the heading, as ([Fold]'s key, its title). */
    val fold: Pair<String, String>? = null,
    /** Other words people may look for, and the names of the choices. */
    val words: String = "",
)

/** Finds the editor's settings by name. */
internal object CustomizeSearch {
    /** Everything that can be found, in the order an empty search lists it. */
    val entries: List<CustomizeEntry> by lazy { build() }

    private fun build(): List<CustomizeEntry> = buildList {
        fun names(vararg lists: List<String>) = lists.joinToString(" ") { it.joinToString(" ") }
        fun part(part: Part, words: String = "") = add(CustomizeEntry(part.title, part, words = words))
        part(Part.DESIGNS, "design premade ready made theme preset look " + names(Design.ALL.map { it.name }))
        part(Part.COLOURS, "color colour palette theme accent hex code picker background dark light black white amoled cover share copy import " + names(com.music.spotui.stream.ThemeStore.NAMES.toList()))
        part(Part.FONT, "fonts typeface letters text titles size bigger smaller add file ttf otf " + names(AppFonts.BUILT_IN.map { it.name }))
        part(Part.SHAPES, "corner rounded sharp cards glass outline")
        part(Part.DECOR, "decorations falling hanging flowers garden snow particles " + names(Decor.entries.map { it.label }, Particles.entries.map { it.label }))
        // Parts of one page.
        part(Part.LAYOUT, "home order reorder hide " + names(com.music.spotui.home.HomeModules.PRESETS.map { it.name }))
        part(Part.CHIPS, "filter all music podcasts wrapped " + names(ChipStyle.entries.map { it.label }))
        part(Part.BACKGROUND, "home glow gradient colour color")
        part(Part.TABS, "navigation bottom bar menu")
        part(Part.MINI, "mini player bar")
        add(CustomizeEntry("Library layout", Part.LIBRARY_LAYOUT, words = "grid list columns " + names(LibraryRows.entries.map { it.label })))
        add(CustomizeEntry("Library covers", Part.LIBRARY_COVERS, words = "shape artwork " + names(CoverShape.entries.map { it.label })))
        add(CustomizeEntry("Library title and chips", Part.LIBRARY_TOP, words = "heading filter " + names(LibraryTitle.entries.map { it.label }, LibraryChips.entries.map { it.label })))
        add(CustomizeEntry("Library background", Part.LIBRARY_BACKDROP, words = "glow blur " + names(LibraryBackdrop.entries.map { it.label })))
        add(CustomizeEntry("Now Playing background", Part.BACKDROP, words = "backdrop blur player " + names(PlayerBackdrop.entries.map { it.label })))
        add(CustomizeEntry("Now Playing cover", Part.COVER, words = "artwork album art vinyl record"))
        part(Part.TITLE, "name artist centre center size")
        part(Part.LIKE, "heart plus save burst animation " + names(LikeEffect.entries.map { it.label }))
        part(Part.SEEK, "progress slider timeline scrubber")
        part(Part.BUTTONS, "play pause skip controls")
        // Headings inside the panels.
        fun at(part: Part, title: String, words: String = "", heading: String = title, fold: Pair<String, String>? = null) = add(CustomizeEntry(title, part, heading, fold, words))
        at(Part.COLOURS, "Ready-made", "themes palettes")
        at(Part.COLOURS, "Pure black", "amoled oled dark", heading = "Ready-made")
        at(Part.COLOURS, "Share", "copy paste code file import export")
        at(Part.FONT, "Titles", "heading font")
        at(Part.FONT, "Text size", "bigger smaller larger", heading = "Size")
        at(Part.SHAPES, "Corners", names(Appearance.CORNER_NAMES))
        at(Part.SHAPES, "Cards", "solid glass outline")
        at(Part.DECOR, "Hanging", names(Decor.entries.map { it.label }))
        at(Part.DECOR, "Falling", names(Particles.entries.map { it.label }))
        at(Part.LAYOUT, "Pinned playlists", "shortcuts tiles pills liked songs " + names(ShortcutStyle.entries.map { it.label }))
        at(Part.LAYOUT, "Home covers", "size big small " + names(CoverShape.entries.map { it.label }), heading = "Covers")
        at(Part.LAYOUT, "Blocks", "order reorder hide sections " + names(com.music.spotui.home.HomeModules.Module.entries.map { it.title }))
        at(Part.TABS, "Bar styles", names(Looks.PRESETS.toList()))
        at(Part.TABS, "Current tab", names(Looks.KEYS[Looks.NAV_INDICATOR].options.toList()))
        at(Part.MINI, "Song colour", "color cover glow tint " + names(Looks.KEYS[Looks.MINI_COLOUR].options.toList()))
        at(Part.MINI, "Snow on top", "christmas winter")
        at(Part.LIBRARY_LAYOUT, "Rows", names(LibraryRows.entries.map { it.label }))
        at(Part.LIBRARY_LAYOUT, "When it opens", "animation entrance " + names(LibraryEnter.entries.map { it.label }))
        at(Part.LIBRARY_LAYOUT, "Pinned shelf", "pins", heading = "When it opens")
        at(Part.LIBRARY_TOP, "Library title", names(LibraryTitle.entries.map { it.label }), heading = "Title")
        at(Part.LIBRARY_TOP, "Library chips", names(LibraryChips.entries.map { it.label }), heading = "Chips")
        at(Part.COVER, "While it plays", "motion animation vinyl " + names(Art.entries.map { it.label }))
        at(Part.COVER, "Song change", "skip animation " + names(Skip.entries.map { it.label }))
        at(Part.COVER, "Cover shape", names(CoverShape.entries.map { it.label }), heading = "Shape")
        at(Part.COVER, "Cover size", names(CoverSize.entries.map { it.label }), heading = "Size")
        at(Part.SEEK, "Winamp skins", "skin winamp", heading = "seek-skins/Winamp skins", fold = "seek-skins" to "Winamp skins")
        at(Part.SEEK, "Seek bar styles", names((0 until SeekStudio.presetCount()).map { SeekStudio.presetName(it) }), heading = "Style")
        at(Part.BUTTONS, "Play button", names(ButtonStyle.entries.map { it.label }))
        at(Part.BUTTONS, "Play and pause", "animation " + names(Glyph.entries.map { it.label }))
        at(Part.BUTTONS, "Tap feel", names(Press.entries.map { it.label }))
        at(Part.BUTTONS, "Vibrate on taps", "haptics vibration", heading = "Tap feel")
        // The fine settings of the interface style.
        val folds = mapOf(
            Looks.NAV to (Part.TABS to ("fine-tabs" to "Fine-tune")),
            Looks.MINI to (Part.MINI to ("fine-mini" to "Fine-tune")),
            Looks.SHAPE to (Part.SHAPES to ("fine-shape" to "Fine-tune")),
            Looks.GLASS to (Part.SHAPES to ("fine-glass" to "Glass")),
        )
        // Settings shown as pictures above the folds are listed already.
        val shown = setOf(
            Looks.NAV_LAYOUT, Looks.NAV_MATERIAL, Looks.NAV_INDICATOR, Looks.MINI_SHAPE, Looks.MINI_MATERIAL, Looks.MINI_SWEEP,
            Looks.MINI_COLOUR, Looks.SURFACES, Looks.FONT,
        )
        Looks.KEYS.forEachIndexed { index, key ->
            if (index in shown || key.id in Looks.HIDDEN_KEYS) return@forEachIndexed
            val (part, fold) = folds[key.section] ?: return@forEachIndexed
            add(CustomizeEntry(key.label, part, key.label, fold, key.options?.joinToString(" ").orEmpty()))
        }
    }

    /**
     * The entries that match [query]: every word of it starts a word of the entry's name, in
     * English or as [translate] gives it, or of its other words. Matches in the name come first. An empty query
     * lists the parts.
     */
    fun find(query: String, translate: (String) -> String = { it }): List<CustomizeEntry> {
        val asked = split(query)
        if (asked.isEmpty()) return entries.filter { it.heading == null }
        return entries.mapNotNull { entry ->
            val name = split(entry.title) + split(translate(entry.title)) + split(translate(entry.part.title))
            val all = name + split(entry.words)
            when {
                asked.all { word -> name.any { it.startsWith(word) } } -> entry to 0
                asked.all { word -> all.any { it.startsWith(word) } } -> entry to 1
                else -> null
            }
        }.sortedBy { it.second }.map { it.first }.distinctBy { it.part to it.title }
    }

    private fun split(text: String): List<String> = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
}

/** The search field that takes the place of the pages in the top bar. */
@Composable
internal fun SearchField(ui: EditorUi) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun close() {
        manager.clearFocus()
        ui.searching = false
        ui.query = ""
    }
    Row(Modifier.fillMaxSize().padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(12.dp)).background(Kit.Raised).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(17.dp)) { drawSearch(Kit.Muted) }
            Box(Modifier.weight(1f).padding(start = 9.dp), contentAlignment = Alignment.CenterStart) {
                if (ui.query.isEmpty()) KitText(Lang.t("Search"), 15.5.sp, color = Kit.Faint)
                BasicTextField(
                    value = ui.query,
                    onValueChange = { ui.query = it.take(60) },
                    singleLine = true,
                    textStyle = TextStyle(color = Kit.Text, fontSize = 15.5.sp, fontFamily = MontserratSans, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(Kit.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().roomForKeyboard().focusRequester(focus).semantics { contentDescription = Lang.t("Search") },
                )
            }
        }
        IconButton(Lang.t("Close"), ::close) { drawCross(Kit.Text) }
    }
}

/** The results over the editor. A tap opens the panel and shows the setting in it. */
@Composable
internal fun SearchResults(editor: Editor, modifier: Modifier) {
    val ui = editor.ui
    val manager = LocalFocusManager.current
    val found = remember(ui.query) { CustomizeSearch.find(ui.query) { Lang.t(it) } }
    Box(modifier.background(Kit.Background)) {
        LazyColumn(Modifier.fillMaxSize().imePadding().navigationBarsPadding(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(found, key = { it.part.name + "/" + it.title }) { entry ->
                ResultRow(entry) {
                    manager.clearFocus()
                    ui.searching = false
                    ui.query = ""
                    entry.fold?.let { ui.expanded[it.first] = true }
                    editor.select(entry.part)
                    ui.reveal = entry.heading
                }
            }
        }
        if (found.isEmpty()) {
            Canvas(Modifier.align(Alignment.TopCenter).padding(top = 72.dp).size(34.dp)) { drawNone(Kit.Faint) }
        }
    }
}

@Composable
private fun ResultRow(entry: CustomizeEntry, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val title = Lang.t(entry.title)
    val under = Lang.t(entry.part.title)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (pressed) Kit.Group else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(20.dp)) { drawPartIcon(entry.part) }
        KitText(title, 15.5.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 16.dp, end = 10.dp))
        if (entry.heading != null) KitText(under, 12.5.sp, color = Kit.Faint, modifier = Modifier.padding(end = 8.dp))
        Canvas(Modifier.size(12.dp)) { drawChevron(Kit.Faint, right = true) }
    }
}
