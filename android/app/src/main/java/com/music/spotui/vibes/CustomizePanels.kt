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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.stream.ThemeStore
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The panels of the Customize editor, one for each [Part]. They hold pictures, words and switches
 * only: the app above shows what each choice does.
 */

/** Names of the ready-made Home glow colours, in the order of [HomeGlow.presets]. */
private val GLOW_NAMES = listOf(
    "Crimson", "Raspberry", "Berry", "Plum", "Violet", "Indigo", "Ocean", "Blue", "Teal",
    "Pine", "Moss", "Bronze", "Rust", "Brick", "Slate", "Graphite", "None",
)

/** Plain names of the bar materials, in the order of [Looks.MATERIALS]. */
private val MATERIAL_NAMES = listOf("Plain", "Solid", "Glass", "Tinted", "Outline")

/** The panel for one part of the app, with only the choices that change that part. */
@Composable
internal fun PartPanel(part: Part, editor: Editor) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    // The colours follow a colour that is still being picked as well.
    val palette = Appearance.palette()
    val look = remember(revision) { Appearance.look(context) }
    Column(Modifier.fillMaxSize()) {
        PanelHeader(Lang.t(part.title), onBack = { editor.back() })
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            when (part) {
                Part.DESIGNS -> {
                    Spacer(Modifier.height(10.dp))
                    DesignRow(editor, expanded = true)
                }
                Part.COLOURS -> ColourChoices(editor)
                Part.FONT -> FontChoices(editor)
                Part.SHAPES -> ShapeChoices(editor, palette, look)
                Part.DECOR -> DecorChoices(editor, palette)
                Part.LAYOUT -> LayoutChoices(editor, palette)
                Part.CHIPS -> ChipChoices(editor, palette)
                Part.BACKGROUND -> GlowChoices(editor, palette)
                Part.TABS -> TabChoices(editor, palette, look)
                Part.MINI -> MiniChoices(editor, palette, look)
                Part.LIBRARY_LAYOUT -> LibraryLayoutChoices(editor, palette)
                Part.LIBRARY_COVERS -> CoverShapes(editor, palette, "Shape", PageStyles.current.libraryCovers) { shape -> { it.copy(libraryCovers = shape) } }
                Part.LIBRARY_TOP -> LibraryTopChoices(editor, palette)
                Part.LIBRARY_BACKDROP -> LibraryBackdropChoices(editor, palette)
                Part.BACKDROP -> BackdropChoices(editor, palette)
                Part.COVER -> CoverChoices(editor, palette)
                Part.TITLE -> TitleChoices(editor)
                Part.LIKE -> LikeChoices(editor, palette)
                Part.SEEK -> SeekChoices(editor, palette)
                Part.BUTTONS -> ButtonChoices(editor, palette)
            }
        }
    }
}

/** Changes the styles of Your Library and Now Playing as one step of Undo. */
private fun Editor.pages(change: (PageStyle) -> PageStyle) = change { PageStyles.edit(context, change) }

/** Changes the effects as one step of Undo. */
private fun Editor.vibes(change: (VibeSettings) -> VibeSettings) = change { Vibes.edit(context, change) }

// ---------------------------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------------------------

/**
 * The Filter chips part: the looks of the All, Music, Podcasts, Audiobooks and Wrapped buttons at
 * the top of Home, each as a small picture of the real bar in the colours in use.
 */
@Composable
private fun ChipChoices(editor: Editor, palette: IntArray) {
    val chosen = Vibes.saved.chips
    val colors = com.music.spotui.home.ChipColors.of(palette)
    val demo = remember {
        com.music.spotui.home.filterChipItems(
            listOf(
                com.music.spotui.ui.screens.HomeFacet.ALL,
                com.music.spotui.ui.screens.HomeFacet.MUSIC,
                com.music.spotui.ui.screens.HomeFacet.PODCASTS,
                com.music.spotui.ui.screens.HomeFacet.WRAPPED,
            ),
        )
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChipStyle.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { style ->
                    ChipStyleTile(style, style == chosen, colors, demo, Modifier.weight(1f)) {
                        if (style != chosen) editor.vibes { it.copy(chips = style) }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** One chip style: a live picture of the bar and its name. */
@Composable
private fun ChipStyleTile(
    style: ChipStyle,
    selected: Boolean,
    colors: com.music.spotui.home.ChipColors,
    demo: List<com.music.spotui.home.FilterChipItem>,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.6f, stiffness = 900f), label = "Press")
    val ring by animateFloatAsState(if (selected) 1f else 0f, tween(180), label = "Ring")
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = Lang.t(style.label)
                this.selected = selected
                stateDescription = Lang.t(if (selected) "Selected" else "Not selected")
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(62.dp)
                .border(2.dp, Kit.Accent.copy(alpha = ring), RoundedCornerShape(16.dp))
                .padding(4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.background),
            contentAlignment = Alignment.CenterStart,
        ) {
            ScaledDown(0.74f, Modifier.fillMaxWidth()) {
                com.music.spotui.home.FilterChipBar(
                    items = demo,
                    selected = 1,
                    onSelect = {},
                    style = style,
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                    edgePadding = 10.dp,
                    enabled = false,
                )
            }
        }
        Row(Modifier.padding(start = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected) CheckDot(Modifier.padding(end = 5.dp), size = 14.dp)
            KitText(Lang.t(style.label), 13.sp, color = if (selected) Kit.Text else Kit.Muted, weight = FontWeight.SemiBold)
        }
    }
}

/**
 * Lays [content] out as if this element were 1 / [scale] times as wide, then draws it scaled down
 * to fit, so a small tile can show a full-size piece of the interface.
 */
@Composable
private fun ScaledDown(scale: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val wide = if (constraints.hasBoundedWidth) (constraints.maxWidth / scale).roundToInt() else Constraints.Infinity
        val placeable = measurables.first().measure(Constraints(maxWidth = wide))
        layout((placeable.width * scale).roundToInt(), (placeable.height * scale).roundToInt()) {
            placeable.placeWithLayer(0, 0) {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }
}

/** The glow at the top of Home and Your Library: ready-made colours and a strip for any other. */
@Composable
private fun GlowChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val glow = remember(revision) { Appearance.glow(context) }
    val presets = remember { HomeGlow.presets().toList() }
    val own = glow !in presets
    val items: List<Int> = (if (own) listOf(glow) else emptyList()) + HomeGlow.DARK + presets.filter { it != HomeGlow.DARK }
    var hue by remember(revision) { mutableStateOf(if (glow == HomeGlow.DARK) null else ThemeStore.hsv(glow)[0]) }
    Section(editor, "Glow")
    ChoiceRow(items, initial = items.indexOf(glow).coerceAtLeast(0)) { value ->
        val index = presets.indexOf(value)
        val name = if (index >= 0) GLOW_NAMES.getOrElse(index) { "Colour" } else "Yours"
        ChoiceTile(Lang.t(name), value == glow, onClick = { editor.change { HomeGlow.set(context, value) } }, width = 64.dp, height = 64.dp, circle = true) {
            GlowSwatch(value, palette)
        }
    }
    Spacer(Modifier.height(14.dp))
    var before by remember { mutableStateOf<AppearanceSnapshot?>(null) }
    HueStrip(
        hue,
        onMove = {
            if (before == null) before = Appearance.capture(context)
            hue = it
            HomeGlow.set(context, Appearance.glowForHue(it))
        },
        onDone = {
            before?.let { editor.record(it) }
            before = null
        },
    )
}

/** A strip of glow colours with a round handle at [hue], or none while there is no glow. */
@Composable
private fun HueStrip(hue: Float?, onMove: (Float) -> Unit, onDone: () -> Unit) {
    val rainbow = remember { (0..12).map { Color(Appearance.glowForHue(it * 30f % 360f)) } }
    Canvas(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(44.dp)
            .semantics { contentDescription = Lang.t("Glow") }
            .touches({ x, _ -> onMove(x * 359.9f) }, onDone),
    ) {
        val line = 24.dp.toPx()
        val y = size.height / 2
        drawRoundRect(Brush.horizontalGradient(rainbow), Offset(0f, y - line / 2), Size(size.width, line), CornerRadius(line / 2))
        if (hue != null) {
            val r = 16.dp.toPx()
            val at = Offset((hue / 360f * size.width).coerceIn(r, size.width - r), y)
            drawCircle(Color.White, r, at)
            drawCircle(Color(Appearance.glowForHue(hue)), r - 4.dp.toPx(), at)
        }
    }
}

/** A glow colour as it shows at the top of a page, over the page colour. */
@Composable
private fun GlowSwatch(value: Int, palette: IntArray) {
    Canvas(Modifier.fillMaxSize()) {
        val bg = Color(palette[0])
        if (value == HomeGlow.DARK) {
            drawRect(bg)
            drawLine(Kit.Muted, Offset(size.width * 0.3f, size.height * 0.7f), Offset(size.width * 0.7f, size.height * 0.3f), 2.dp.toPx(), StrokeCap.Round)
        } else {
            val stops = HomeGlow.stopColors(value, palette[0])
            drawRect(Brush.verticalGradient(0f to Color(stops[0]), 0.45f to Color(stops[1]), 1f to bg))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The whole app: shapes and effects
// ---------------------------------------------------------------------------------------------

@Composable
private fun ShapeChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val classic = look.classic()
    val corners = if (classic) 1f else look.f(Looks.CORNERS)
    val nearest = Appearance.CORNERS.indices.minByOrNull { abs(Appearance.CORNERS[it] - corners) } ?: 1
    Section(editor, "Corners")
    ChoiceRow(Appearance.CORNERS.indices.toList()) { i ->
        ChoiceTile(Lang.t(Appearance.CORNER_NAMES[i]), i == nearest, onClick = {
            editor.change { Appearance.editLook(context) { it.set(Looks.CORNERS, Appearance.CORNERS[i]) } }
        }, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize().padding(10.dp)) { drawCornerSample(Appearance.CORNERS[i], palette) }
        }
    }
    Section(editor, "Cards")
    val surfaces = if (classic) 0 else look.i(Looks.SURFACES)
    ChoiceRow(listOf(0, 1, 2)) { kind ->
        ChoiceTile(Lang.t(listOf("Solid", "Glass", "Outline")[kind]), kind == surfaces, onClick = {
            editor.change { Appearance.editLook(context) { it.set(Looks.SURFACES, kind.toFloat()) } }
        }, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) { drawSurfaceSample(kind, palette, corners) }
        }
    }
    Fold(editor, "fine-shape", "Fine-tune") {
        FineTune(editor, look, Looks.SHAPE, skip = setOf(Looks.SURFACES, Looks.FONT))
    }
    Fold(editor, "fine-glass", "Glass") { FineTune(editor, look, Looks.GLASS) }
}

@Composable
private fun DecorChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val s = Vibes.saved
    val decorAll = editor.ui.expanded["decor"] == true
    val decors = if (decorAll) Decor.entries.toList() else Appearance.FEATURED_DECOR.let { if (s.decor in it) it else listOf(s.decor) + it }
    Section(editor, "Hanging", if (decorAll) "Show less" else "See all", { editor.ui.expanded["decor"] = !decorAll })
    ChoiceRow(decors, expanded = decorAll, initial = decors.indexOf(s.decor).coerceAtLeast(0), side = 76.dp) { d ->
        EffectTile(Lang.t(d.label), d == s.decor, palette, decor = d, particles = null) { editor.change { Vibes.setDecor(context, d) } }
    }
    val fallAll = editor.ui.expanded["fall"] == true
    val falls = if (fallAll) Particles.entries.toList() else Appearance.FEATURED_PARTICLES.let { if (s.particles in it) it else listOf(s.particles) + it }
    Section(editor, "Falling", if (fallAll) "Show less" else "See all", { editor.ui.expanded["fall"] = !fallAll })
    ChoiceRow(falls, expanded = fallAll, initial = falls.indexOf(s.particles).coerceAtLeast(0), side = 76.dp) { p ->
        EffectTile(Lang.t(p.label), p == s.particles, palette, decor = null, particles = p) { editor.change { Vibes.setParticles(context, p) } }
    }
    if (s.particles != Particles.OFF) {
        Section(editor, "Amount")
        Pick(Amount.entries, s.amount, { it.label }) { v -> editor.vibes { it.copy(amount = v) } }
    }
    // The place holds for what hangs as well, so a choice made with a falling effect can still be changed without one.
    if (s.particles != Particles.OFF || s.where != Where.EVERYWHERE) {
        Section(editor, "Show on")
        Pick(Where.entries, s.where, { it.label }) { v -> editor.vibes { it.copy(where = v) } }
    }
}

/**
 * A decoration or falling effect drawn as it shows in the app. Falling effects move, because a
 * still frame of them shows little; hanging decorations move only on the chosen tile.
 */
@Composable
private fun EffectTile(label: String, selected: Boolean, palette: IntArray, decor: Decor?, particles: Particles?, onClick: () -> Unit) {
    ChoiceTile(label, selected, onClick, width = 76.dp, height = 76.dp, fill = Color(palette[0])) {
        val holiday = Vibes.holiday()
        val shownDecor = when (decor) {
            null -> Decor.NONE
            Decor.SEASONAL -> holiday?.decor ?: Decor.NONE
            else -> decor
        }
        val shownParticles = when (particles) {
            null -> Particles.OFF
            Particles.SEASONAL -> holiday?.particles ?: Particles.OFF
            else -> particles
        }
        val seasonalWaiting = (decor == Decor.SEASONAL || particles == Particles.SEASONAL) && holiday == null
        when {
            seasonalWaiting -> Canvas(Modifier.size(26.dp)) { drawCalendar(Kit.Muted) }
            shownDecor == Decor.NONE && shownParticles == Particles.OFF -> Canvas(Modifier.size(26.dp)) { drawNone(Kit.Muted) }
            else -> VibeScene(
                particles = shownParticles,
                // The number follows the area, which would leave a tile nearly empty.
                amount = 3.2f,
                decor = shownDecor,
                playing = true,
                animate = selected || shownParticles != Particles.OFF,
                seed = label.hashCode().toLong(),
                accent = Color(palette[6]),
                highlight = Color(palette[8]),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The bars
// ---------------------------------------------------------------------------------------------

/** One setting of the interface style as pictures of the bars. */
@Composable
private fun BarSamples(
    editor: Editor,
    palette: IntArray,
    look: Looks.Look,
    key: Int,
    names: List<String>,
    selected: Int,
    mini: Boolean = false,
    zoom: Boolean = false,
) {
    val context = LocalContext.current
    val song = rememberSongColour()
    ChoiceRow(names.indices.toList(), initial = selected) { v ->
        val sample = remember(look, v) { look.copy("").set(key, v.toFloat()) }
        ChoiceTile(
            Lang.t(names[v]),
            v == selected,
            onClick = { editor.change { Appearance.editLook(context) { it.set(key, v.toFloat()) } } },
            width = 80.dp,
            height = 80.dp,
            fill = Color(palette[0]),
        ) {
            Canvas(Modifier.fillMaxSize()) { drawBars(sample, palette, nav = true, mini = mini, zoom = zoom, song = song) }
        }
    }
}

/** The colour of the song that is playing, or a sample colour while nothing is. */
@Composable
private fun rememberSongColour(): Color =
    rememberCoverColour(com.music.spotui.di.SongPlayer.currentState()?.coverUri?.value, SampleSong)

/**
 * The ready-made bars and, after them, styles saved in the style editor of earlier versions. A tap
 * sets the tab bar and the Now Playing bar; corners, cards, colours and fonts stay as they are.
 */
@Composable
private fun BarStyles(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val saved = remember(editor.ui.revision) { (0 until Looks.saved(context).length()).mapNotNull { Looks.savedAt(context, it) } }
    val styles: List<Looks.Look> = remember(saved) { Looks.PRESETS.indices.map { Looks.preset(it) } + saved }
    val chosen = styles.indexOfFirst { Appearance.hasBars(look, it) }
    val song = rememberSongColour()
    Section(editor, "Bar styles")
    ChoiceRow(styles.indices.toList(), initial = chosen.coerceAtLeast(0)) { i ->
        val sample = remember(styles, i, look) { Appearance.withBars(look, styles[i]) }
        val name = if (i < Looks.PRESETS.size) Lang.t(Looks.PRESETS[i]) else styles[i].name.ifBlank { Lang.t("Saved") }
        ChoiceTile(name, i == chosen, onClick = { editor.change { Appearance.applyBars(context, styles[i]) } }, width = 80.dp, height = 80.dp, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) { drawBars(sample, palette, nav = true, mini = true, song = song) }
        }
    }
}

@Composable
private fun MiniChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val classic = look.classic()
    Section(editor, "Song colour")
    BarSamples(editor, palette, look, Looks.MINI_COLOUR, Looks.KEYS[Looks.MINI_COLOUR].options.toList(), look.i(Looks.MINI_COLOUR), mini = true)
    Section(editor, "Shape")
    BarSamples(editor, palette, look, Looks.MINI_SHAPE, listOf("Card", "Pill", "Docked"), if (classic) Looks.CARD else look.i(Looks.MINI_SHAPE), mini = true)
    Section(editor, "Look")
    BarSamples(editor, palette, look, Looks.MINI_MATERIAL, MATERIAL_NAMES, if (classic) Looks.CLEAR else look.i(Looks.MINI_MATERIAL), mini = true)
    BarStyles(editor, palette, look)
    Section(editor, "Snow on top")
    Pick(SnowCap.entries, Vibes.saved.snow, { it.label }) { v -> editor.change { Vibes.setSnow(context, v) } }
    Fold(editor, "fine-mini", "Fine-tune") {
        FineTune(editor, look, Looks.MINI, skip = setOf(Looks.MINI_SHAPE, Looks.MINI_MATERIAL, Looks.MINI_SWEEP, Looks.MINI_COLOUR))
    }
}

@Composable
private fun TabChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val classic = look.classic()
    BarStyles(editor, palette, look)
    Section(editor, "Shape")
    BarSamples(editor, palette, look, Looks.NAV_LAYOUT, listOf("Docked", "Floating", "Split"), if (classic) Looks.DOCKED else look.i(Looks.NAV_LAYOUT))
    Section(editor, "Look")
    BarSamples(editor, palette, look, Looks.NAV_MATERIAL, MATERIAL_NAMES, if (classic) Looks.CLEAR else look.i(Looks.NAV_MATERIAL))
    Section(editor, "Current tab")
    BarSamples(editor, palette, look, Looks.NAV_INDICATOR, Looks.KEYS[Looks.NAV_INDICATOR].options.toList(), if (classic) Looks.NONE else look.i(Looks.NAV_INDICATOR), zoom = true)
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Bouncy tabs"), null, Vibes.saved.tabBounce) { on -> editor.vibes { it.copy(tabBounce = on) } }
    }
    Fold(editor, "fine-tabs", "Fine-tune") {
        FineTune(editor, look, Looks.NAV, skip = setOf(Looks.NAV_LAYOUT, Looks.NAV_MATERIAL, Looks.NAV_INDICATOR))
    }
}

// ---------------------------------------------------------------------------------------------
// Your Library
// ---------------------------------------------------------------------------------------------

@Composable
private fun LibraryLayoutChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val s = PageStyles.current
    val grid = PageStyles.grid
    Spacer(Modifier.height(12.dp))
    Pick(listOf(false, true), grid, { if (it) "Grid" else "List" }) { v -> editor.change { PageStyles.setGrid(context, v) } }
    // Only the choices of the view that shows are listed, since the others would change nothing above.
    if (grid) {
        Section(editor, "In a row")
        Pick(PageStyle.COLUMNS.toList(), s.columns, { "$it" }) { v -> editor.pages { it.copy(columns = v) } }
    } else {
        Section(editor, "Rows")
        val corner = Appearance.look(context).let { if (it.classic()) 1f else it.f(Looks.CORNERS) }
        ChoiceRow(LibraryRows.entries, initial = s.rows.ordinal) { rows ->
            ChoiceTile(Lang.t(rows.label), rows == s.rows, onClick = { editor.pages { it.copy(rows = rows) } }, width = 92.dp, height = 78.dp, fill = Color(palette[0])) {
                Canvas(Modifier.fillMaxSize()) { drawRowSample(rows, s.libraryCovers, palette, corner) }
            }
        }
    }
    Section(editor, "When it opens")
    WordChips(LibraryEnter.entries, s.enter, { Lang.t(it.label) }) { v ->
        editor.pages { it.copy(enter = v) }
        CustomizeMode.enterDemo++
    }
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Pinned shelf"), null, s.shelf) { on -> editor.pages { it.copy(shelf = on) } }
        if (grid) {
            RowDivider()
            SwitchRow(Lang.t("Names"), null, s.names) { on -> editor.pages { it.copy(names = on) } }
        }
        RowDivider()
        SwitchRow(Lang.t("Details"), null, s.details) { on -> editor.pages { it.copy(details = on) } }
    }
}

/** Two entries of the list in one of the row styles. */
private fun DrawScope.drawRowSample(rows: LibraryRows, covers: CoverShape, p: IntArray, corners: Float) {
    val w = size.width
    val h = size.height
    val count = when (rows) { LibraryRows.COMPACT -> 4; LibraryRows.LARGE -> 2; else -> 3 }
    val pad = h * 0.1f
    val gap = if (rows == LibraryRows.COMPACT) h * 0.05f else h * 0.07f
    val rowH = (h - pad * 2 - gap * (count - 1)) / count
    val tones = listOf(lerp(Color(p[6]), Color(p[8]), 0.1f), Color(p[8]), lerp(Color(p[6]), Color(p[8]), 0.5f), Color(p[6]))
    for (i in 0 until count) {
        val top = pad + i * (rowH + gap)
        val left = w * 0.08f
        val card = Size(w - left * 2, rowH)
        val r = CornerRadius(rowH * 0.24f * corners.coerceAtMost(1.8f))
        val inside = if (rows == LibraryRows.CARDS || rows == LibraryRows.COLOUR || rows == LibraryRows.OUTLINE) rowH * 0.14f else 0f
        when (rows) {
            LibraryRows.CARDS -> drawRoundRect(Color(p[2]), Offset(left, top), card, r)
            LibraryRows.COLOUR -> drawRoundRect(Brush.horizontalGradient(listOf(lerp(tones[i], Color.Black, 0.35f), lerp(tones[i], Color(p[0]), 0.7f)), startX = left, endX = w - left), Offset(left, top), card, r)
            LibraryRows.OUTLINE -> drawRoundRect(Color(p[4]).copy(alpha = 0.4f), Offset(left, top), card, r, style = Stroke(1.dp.toPx()))
            else -> Unit
        }
        val side = rowH - inside * 2
        val outline = covers.sample(3f * corners).createOutline(Size(side, side), layoutDirection, this)
        translate(left + inside, top + inside) { drawOutline(outline, tones[i]) }
        val textLeft = left + inside + side + w * 0.06f
        val line = minOf(rowH * 0.2f, h * 0.075f)
        drawRoundRect(Color(p[4]).copy(alpha = 0.9f), Offset(textLeft, top + rowH * 0.26f), Size(w * (0.34f - i * 0.04f), line), CornerRadius(line))
        drawRoundRect(Color(p[5]).copy(alpha = 0.7f), Offset(textLeft, top + rowH * 0.26f + line * 1.8f), Size(w * 0.22f, line * 0.8f), CornerRadius(line))
    }
}

/** The shapes covers can be cut to, each drawn as a cover. */
@Composable
internal fun CoverShapes(editor: Editor, palette: IntArray, title: String, chosen: CoverShape, change: (CoverShape) -> (PageStyle) -> PageStyle) {
    val context = LocalContext.current
    val corners = Appearance.look(context).let { if (it.classic()) 1f else it.f(Looks.CORNERS) }
    Section(editor, title)
    ChoiceRow(CoverShape.entries, expanded = editor.ui.part == Part.LIBRARY_COVERS, initial = chosen.ordinal) { shape ->
        ChoiceTile(Lang.t(shape.label), shape == chosen, onClick = { editor.pages(change(shape)) }, fill = Color(palette[0])) {
            Canvas(Modifier.size(44.dp)) {
                drawOutline(shape.sample(7f * corners).createOutline(size, layoutDirection, this), Brush.linearGradient(listOf(Color(palette[6]), Color(palette[8]))))
            }
        }
    }
}

@Composable
private fun LibraryTopChoices(editor: Editor, palette: IntArray) {
    val s = PageStyles.current
    Section(editor, "Title")
    ChoiceRow(LibraryTitle.entries, initial = s.libraryTitle.ordinal) { t ->
        ChoiceTile(Lang.t(t.label), t == s.libraryTitle, onClick = { editor.pages { it.copy(libraryTitle = t) } }, width = 100.dp, height = 58.dp, fill = Color(palette[0])) {
            com.music.spotui.ui.screens.LibraryTitleText(
                t, Lang.t("Library"), size = when (t) { LibraryTitle.LARGE -> 21.sp; LibraryTitle.SMALL -> 12.sp; else -> 16.sp },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp), align = TextAlign.Center,
            )
        }
    }
    Section(editor, "Chips")
    ChoiceRow(LibraryChips.entries, initial = s.libraryChips.ordinal) { c ->
        ChoiceTile(Lang.t(c.label), c == s.libraryChips, onClick = { editor.pages { it.copy(libraryChips = c) } }, width = 124.dp, height = 58.dp, fill = Color(palette[0])) {
            ScaledDown(0.68f) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.music.spotui.ui.screens.LibraryChipFace(Lang.t("Playlists"), selected = true, style = c)
                    com.music.spotui.ui.screens.LibraryChipFace(Lang.t("Albums"), selected = false, style = c)
                }
            }
        }
    }
}

@Composable
private fun LibraryBackdropChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val s = PageStyles.current
    val glow = remember(editor.ui.revision) { Appearance.glow(context) }
    val song = rememberSongColour()
    Section(editor, "Background")
    ChoiceRow(LibraryBackdrop.entries, initial = s.libraryBackdrop.ordinal) { b ->
        ChoiceTile(Lang.t(b.label), b == s.libraryBackdrop, onClick = { editor.pages { it.copy(libraryBackdrop = b) } }, height = 96.dp, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) {
                when (b) {
                    LibraryBackdrop.GLOW -> if (glow != HomeGlow.DARK) {
                        val stops = HomeGlow.stopColors(glow, palette[0])
                        drawRect(Brush.verticalGradient(0f to Color(stops[0]), 0.35f to Color(stops[1]), 0.8f to Color(palette[0])))
                    }
                    LibraryBackdrop.COVERS -> drawBlurSample(listOf(songLightSample(song), Color(palette[8]), Color(palette[6])), Color(palette[0]))
                    LibraryBackdrop.COLOUR -> drawRect(Brush.verticalGradient(listOf(lerp(song, Color.Black, 0.1f), Color(palette[0]))))
                    LibraryBackdrop.PLAIN -> Unit
                }
            }
        }
    }
    if (s.libraryBackdrop == LibraryBackdrop.GLOW) GlowChoices(editor, palette)
}

/** Soft patches of [colours], as a blurred cover looks, fading into [background] at the bottom. */
private fun DrawScope.drawBlurSample(colours: List<Color>, background: Color) {
    drawRect(lerp(colours[0], Color.Black, 0.45f))
    val spots = listOf(Offset(0.2f, 0.18f), Offset(0.85f, 0.3f), Offset(0.4f, 0.6f))
    spots.forEachIndexed { i, at ->
        val centre = Offset(at.x * size.width, at.y * size.height)
        val r = size.maxDimension * 0.55f
        drawCircle(Brush.radialGradient(listOf(colours[i % colours.size].copy(alpha = 0.75f), Color.Transparent), centre, r), r, centre)
    }
    drawRect(Brush.verticalGradient(0.35f to Color.Transparent, 1f to background.copy(alpha = 0.92f)))
}

private fun songLightSample(song: Color): Color = com.music.spotui.ui.components.songLight(song)

// ---------------------------------------------------------------------------------------------
// Now Playing
// ---------------------------------------------------------------------------------------------

@Composable
private fun BackdropChoices(editor: Editor, palette: IntArray) {
    val s = PageStyles.current
    val song = rememberSongColour()
    Spacer(Modifier.height(12.dp))
    ChoiceRow(PlayerBackdrop.entries, expanded = true, side = 76.dp) { b ->
        ChoiceTile(Lang.t(b.label), b == s.playerBackdrop, onClick = { editor.pages { it.copy(playerBackdrop = b) } }, width = 76.dp, height = 104.dp, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) {
                val page = Color(palette[0])
                val light = songLightSample(song)
                when (b) {
                    PlayerBackdrop.LIVING -> drawBlurSample(listOf(light, lerp(light, Color(palette[8]), 0.6f), song), lerp(song, Color.Black, 0.5f))
                    PlayerBackdrop.BLUR -> drawBlurSample(listOf(song, light, lerp(song, Color.Black, 0.4f)), page)
                    else -> drawPlayerBackdrop(b, song, Color(palette[6]), page)
                }
                val side = size.width * 0.56f
                drawRoundRect(light, Offset((size.width - side) / 2, size.height * 0.2f), Size(side, side), CornerRadius(4.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.85f), Offset((size.width - side) / 2, size.height * 0.74f), Size(side * 0.7f, 3.dp.toPx()), CornerRadius(3.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.45f), Offset((size.width - side) / 2, size.height * 0.82f), Size(side, 2.dp.toPx()), CornerRadius(3.dp.toPx()))
            }
        }
    }
}

@Composable
private fun CoverChoices(editor: Editor, palette: IntArray) {
    val v = Vibes.saved
    val s = PageStyles.current
    Section(editor, "While it plays")
    WordChips(Art.entries, v.art, { Lang.t(it.label) }) { a ->
        editor.vibes { it.copy(art = a) }
        CustomizeMode.playingDemo = true
    }
    Section(editor, "Song change")
    WordChips(Skip.entries, v.skip, { Lang.t(it.label) }) { k ->
        editor.vibes { it.copy(skip = k) }
        CustomizeMode.skipDemo++
    }
    // A record is always round.
    if (v.art != Art.VINYL) CoverShapes(editor, palette, "Shape", s.playerCover) { shape -> { it.copy(playerCover = shape) } }
    Section(editor, "Size")
    Pick(CoverSize.entries, s.coverSize, { it.label }) { size -> editor.pages { it.copy(coverSize = size) } }
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Shadow"), null, s.coverShadow) { on -> editor.pages { it.copy(coverShadow = on) } }
        RowDivider()
        SwitchRow(Lang.t("Shrink when paused"), null, v.shrink) { on ->
            editor.vibes { it.copy(shrink = on) }
            CustomizeMode.playingDemo = !on
        }
    }
}

@Composable
private fun TitleChoices(editor: Editor) {
    val s = PageStyles.current
    Section(editor, "Size")
    Pick(TitleSize.entries, s.titleSize, { it.label }) { size -> editor.pages { it.copy(titleSize = size) } }
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Centred"), null, s.titleCentred) { on -> editor.pages { it.copy(titleCentred = on) } }
        RowDivider()
        LinkRow(Lang.t("Font")) { editor.select(Part.FONT) }
    }
}

@Composable
private fun LikeChoices(editor: Editor, palette: IntArray) {
    val s = Vibes.saved
    Section(editor, "When you like a song")
    ChoiceRow(listOf<LikeEffect?>(null) + LikeEffect.entries, initial = if (s.likeBurst) s.likeEffect.ordinal + 1 else 0) { effect ->
        val on = if (effect == null) !s.likeBurst else s.likeBurst && s.likeEffect == effect
        ChoiceTile(Lang.t(effect?.label ?: "Off"), on, onClick = {
            editor.vibes { if (effect == null) it.copy(likeBurst = false) else it.copy(likeBurst = true, likeEffect = effect) }
            if (effect != null) CustomizeMode.likeDemo++
        }, fill = Color(palette[0])) {
            if (effect == null) {
                Canvas(Modifier.size(26.dp)) { drawNone(Kit.Muted) }
            } else {
                Canvas(Modifier.fillMaxSize()) { drawLikeEffect(effect, 0.42f, Color(palette[6]), Color(palette[8]), size.center, size.minDimension * 0.42f) }
            }
        }
    }
}

@Composable
private fun SeekChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val inUse = remember(revision) { SeekStudio.presetInUse() }
    val savedInUse = remember(revision) { SeekStudio.savedInUse(context) }
    val savedCount = remember(revision) { SeekStudio.savedCount(context) }
    // Ready-made styles are numbered from 0 and saved styles from SAVED; -1 is the listener's own.
    val items: List<Int> = buildList {
        if (inUse < 0 && savedInUse < 0) add(-1)
        addAll(0 until SeekStudio.presetCount())
        addAll((0 until savedCount).map { SAVED + it })
    }
    val chosen = when {
        inUse >= 0 -> inUse
        savedInUse >= 0 -> SAVED + savedInUse
        else -> -1
    }
    Section(editor, "Style")
    ChoiceRow(items, initial = items.indexOf(chosen).coerceAtLeast(0)) { i ->
        val name = when {
            i < 0 -> if (SeekStudio.skin()) SeekStudio.styleName() else Lang.t("Yours")
            i >= SAVED -> SeekStudio.savedName(context, i - SAVED)
            else -> Lang.t(SeekStudio.presetName(i))
        }
        ChoiceTile(name, i == chosen, onClick = {
            when {
                i >= SAVED -> editor.change { SeekStudio.applySaved(context, i - SAVED) }
                i >= 0 -> editor.change { SeekStudio.applyPreset(context, i) }
            }
        }, width = 120.dp, height = 58.dp, fill = Color(palette[1])) {
            // The samples take the accent colour when they are made, so they are made again with new colours.
            key(i, palette[6], if (i < 0) revision else 0) {
                AndroidView(
                    factory = { if (i >= SAVED) SeekStudio.savedView(it, i - SAVED) else SeekStudio.styleView(it, i) },
                    modifier = Modifier.fillMaxWidth().height(30.dp),
                )
            }
        }
    }
    Fold(editor, "fine-seek", "Fine-tune") { SeekFineTune(editor, palette) }
    Fold(editor, "seek-skins", "Winamp skins") { SeekSkins(editor) }
}

/** Where saved seek bar styles start in the style row's numbering. */
private const val SAVED = 1000

/** Each setting of the seek bar style. A change makes it the listener's own style. */
@Composable
private fun SeekFineTune(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val revision = editor.ui.revision
    fun set(key: Int, value: Int) = editor.change { SeekStudio.set(context, key, value) }
    Section(editor, "Shape")
    val modes = remember { SeekStudio.modes().toList() }
    WordChips(modes.indices.toList(), SeekStudio.value(SeekStudio.MODE), { Lang.t(modes[it]) }) { set(SeekStudio.MODE, it) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        SeekSlider(Lang.t("Thickness"), SeekStudio.HEIGHT, 2, 22, " dp") { set(SeekStudio.HEIGHT, it) }
        if (SeekStudio.value(SeekStudio.MODE) != SeekStudio.LINE) {
            SeekSlider(Lang.t("Number of marks"), SeekStudio.DENSITY, 10, 64, "") { set(SeekStudio.DENSITY, it) }
        }
        SeekSlider(Lang.t("Unplayed part"), SeekStudio.OPACITY, 15, 85, "%") { set(SeekStudio.OPACITY, it) }
    }
    Spacer(Modifier.height(8.dp))
    KitGroup {
        SwitchRow(Lang.t("Dot at the end"), null, SeekStudio.value(SeekStudio.END_DOT) != 0) { on -> set(SeekStudio.END_DOT, if (on) 1 else 0) }
    }
    Section(editor, "Handle")
    val handles = remember { SeekStudio.handles().toList() }
    WordChips(handles.indices.toList(), SeekStudio.value(SeekStudio.HANDLE), { Lang.t(handles[it]) }) { set(SeekStudio.HANDLE, it) }
    if (SeekStudio.value(SeekStudio.HANDLE) != SeekStudio.NO_HANDLE) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            SeekSlider(Lang.t("Handle size"), SeekStudio.SIZE, 6, 24, " dp") { set(SeekStudio.SIZE, it) }
        }
    }
    val colours = remember { SeekStudio.colours().toList() }
    Section(editor, "Played colour")
    ColourDots(colours.indices.toList(), SeekStudio.value(SeekStudio.COLOR), palette, { colours[it] }, { SeekStudio.colour(it, palette[6]) }) {
        set(SeekStudio.COLOR, it)
    }
    Section(editor, "Fades into")
    // 0 keeps one colour; 1 and up fade into colour (value - 1).
    ColourDots(
        (0..colours.size).toList(),
        SeekStudio.value(SeekStudio.END_COLOR),
        palette,
        { if (it == 0) "None" else colours[it - 1] },
        { if (it == 0) 0 else SeekStudio.colour(it - 1, palette[6]) },
    ) { set(SeekStudio.END_COLOR, it) }
}

/** A slider for whole-number seek bar setting [key] from [min] to [max]. */
@Composable
private fun SeekSlider(label: String, key: Int, min: Int, max: Int, unit: String, onDone: (Int) -> Unit) {
    val span = (max - min).toFloat()
    KitSlider(
        label,
        (SeekStudio.value(key) - min) / span,
        { "${Math.round(min + it * span)}$unit" },
        onMove = { },
        onFinished = { onDone(Math.round(min + it * span)) },
    )
}

/** Colour choices as round dots with names; a colour of 0 is drawn as a crossed-out circle. */
@Composable
private fun ColourDots(values: List<Int>, selected: Int, palette: IntArray, name: (Int) -> String, colour: (Int) -> Int, onPick: (Int) -> Unit) {
    ChoiceRow(values, initial = values.indexOf(selected).coerceAtLeast(0)) { v ->
        val c = colour(v)
        ChoiceTile(Lang.t(name(v)), v == selected, onClick = { onPick(v) }, width = 56.dp, height = 56.dp, circle = true, fill = Color(palette[1])) {
            Canvas(Modifier.fillMaxSize().padding(14.dp)) {
                if (c == 0) drawNone(Kit.Muted) else drawCircle(Color(c))
            }
        }
    }
}

/** Classic Winamp skins: where to find them and a button to use one. */
@Composable
private fun SeekSkins(editor: Editor) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        editor.ui.notice = Lang.t("Reading the skin…")
        SeekStudio.importSkin(context, uri) { apply, error ->
            if (apply != null) {
                editor.change { apply.run() }
                editor.ui.notice = Lang.t("Skin applied")
            } else {
                editor.ui.notice = Lang.t(error ?: "Could not read the skin")
            }
        }
    }
    KitGroup {
        LinkRow(Lang.t("Find skins")) { SeekStudio.browseSkins(context) }
        RowDivider()
        LinkRow(Lang.t("Use a skin file")) {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (_: Exception) {
                editor.ui.notice = Lang.t("Could not open the file picker")
            }
        }
    }
}

@Composable
private fun ButtonChoices(editor: Editor, palette: IntArray) {
    val s = Vibes.saved
    val song = rememberSongColour()
    Section(editor, "Play button")
    ChoiceRow(ButtonStyle.entries.toList(), initial = s.button.ordinal) { style ->
        ChoiceTile(Lang.t(style.label), style == s.button, onClick = { editor.vibes { it.copy(button = style) } },
            width = 80.dp, height = 72.dp, fill = Color(palette[0])) {
            val path = remember { Path() }
            Canvas(Modifier.size(44.dp)) {
                val faces = FaceColors(song, Color(palette[6]), Color(palette[8]), Color(palette[4]), Color(palette[0]))
                drawFace(style, faces, 0.6f, 0.8f)
                val glyph = if (style == ButtonStyle.MINIMAL) Color(palette[4]) else glyphColor(style, faces)
                inset(size.width * (if (style == ButtonStyle.MINIMAL) 0.18f else 0.29f)) { drawPlayPause(0f, glyph, path) }
            }
        }
    }
    Section(editor, "Play and pause")
    WordChips(Glyph.entries, s.glyph, { Lang.t(it.label) }) { v ->
        editor.vibes { it.copy(glyph = v) }
        CustomizeMode.playingDemo = !(CustomizeMode.playingDemo ?: false)
    }
    Section(editor, "Tap feel")
    WordChips(Press.entries, s.press, { Lang.t(it.label) }) { v -> editor.vibes { it.copy(press = v) } }
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Vibrate on taps"), null, s.haptics) { on -> editor.vibes { it.copy(haptics = on) } }
    }
}

// ---------------------------------------------------------------------------------------------
// Controls
// ---------------------------------------------------------------------------------------------

/** A few short choices side by side. */
@Composable
private fun <T> Pick(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Segmented(
        options.map { Lang.t(label(it)) },
        options.indexOf(selected).coerceAtLeast(0),
        { onPick(options[it]) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        height = 38.dp,
        track = Kit.Raised,
    )
}

/**
 * Every style setting of one [section] of [Looks.KEYS], apart from those in [skip] that the panel
 * already shows as pictures: a slider for a range, word chips for a choice. A slider applies its
 * value when the finger lifts.
 */
@Composable
private fun FineTune(editor: Editor, look: Looks.Look, section: String, skip: Set<Int> = emptySet()) {
    val context = LocalContext.current
    Looks.KEYS.forEachIndexed { index, key ->
        // Settings the style editor never showed, such as the mini player's side gap, which follows the tab bar.
        if (key.section != section || index in skip || key.id in Looks.HIDDEN_KEYS) return@forEachIndexed
        val value = look.f(index)
        if (key.kind == Looks.CHOICE) {
            Section(editor, key.label)
            WordChips(key.options.indices.toList(), Math.round(value), { Lang.t(key.options[it]) }) { v ->
                editor.change { Appearance.editLook(context) { it.set(index, v.toFloat()) } }
            }
        } else {
            val span = key.max - key.min
            Column(Modifier.revealed(editor, key.label).padding(horizontal = 16.dp)) {
                KitSlider(
                    Lang.t(key.label),
                    if (span > 0f) (value - key.min) / span else 0f,
                    { Lang.t(key.format(key.clamp(key.min + it * span))) },
                    onMove = { },
                    onFinished = { fraction ->
                        editor.change { Appearance.editLook(context) { it.set(index, key.min + fraction * span) } }
                    },
                )
            }
        }
    }
}

/**
 * A labelled slider from 0 to 1 in the editor's colours, with [format] showing the value. [onMove]
 * follows the finger; when it lifts, [onCommit] runs, then [onFinished] with the last value.
 */
@Composable
private fun KitSlider(
    label: String,
    value: Float,
    format: (Float) -> String,
    onMove: (Float) -> Unit,
    onCommit: () -> Unit = {},
    onFinished: (Float) -> Unit = {},
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: value
    // The gesture handlers outlive this composition, so they call the latest callbacks.
    val move by rememberUpdatedState(onMove)
    val commit by rememberUpdatedState(onCommit)
    val finished by rememberUpdatedState(onFinished)
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            KitText(label, 13.5.sp, modifier = Modifier.weight(1f))
            KitText(format(shown.coerceIn(0f, 1f)), 13.sp, color = Kit.Muted)
        }
        KitSliderTrack(
            fraction = shown,
            height = 36.dp,
            label = label,
            onFraction = { v -> dragging = v; move(v) },
            onFinish = {
                val last = dragging
                dragging = null
                commit()
                if (last != null) finished(last)
            },
        )
    }
}
