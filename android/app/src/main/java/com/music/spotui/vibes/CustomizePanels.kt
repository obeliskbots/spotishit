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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.stream.ThemeFiles
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppSans
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Names of the ready-made Home glow colours, in the order of [HomeGlow.presets]. */
private val GLOW_NAMES = listOf(
    "Crimson", "Raspberry", "Berry", "Plum", "Violet", "Indigo", "Ocean", "Blue", "Teal",
    "Pine", "Moss", "Bronze", "Rust", "Brick", "Slate", "Graphite", "None",
)

/** Plain names of the bar materials, in the order of [Looks.MATERIALS]. */
private val MATERIAL_NAMES = listOf("Plain", "Solid", "Glass", "Tinted", "Outline")

/** The colours of a palette string in [ThemeStore] format, or null. */
internal fun paletteInts(palette: String?): IntArray? = try {
    palette?.let { ThemeStore.palette(it) }
} catch (_: Throwable) {
    null
}

// ---------------------------------------------------------------------------------------------
// Welcome: colours first
// ---------------------------------------------------------------------------------------------

/**
 * The panel shown while no part is chosen. It greets the listener with the colours, the quickest
 * change that makes the app their own, then points to the preview, where every part can be
 * tapped. The parts are also listed as chips for anyone who prefers a list.
 */
@Composable
internal fun WelcomePanel(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val currentName = remember(revision) { ThemeStore.currentName(context) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
            KitText(Lang.t("Pick your colours"), 20.sp, weight = FontWeight.Bold)
            KitText(
                Lang.t("One tap colours the whole app. Then tap any part of the preview to change it."),
                13.sp,
                color = Kit.Muted,
                maxLines = 3,
            )
        }
        PaletteRow(editor, "welcome-colours")
        SectionHeader(Lang.t("Or slide to make your own"))
        HueStrip(editor, palette, own = currentName == Appearance.OWN_COLOURS)
        Spacer(Modifier.height(18.dp))
        TapCard(editor)
        Spacer(Modifier.height(14.dp))
        KitGroup {
            LinkRow(Lang.t("Start over"), Lang.t("Midnight Iris and the standard look")) { editor.resetAll() }
        }
    }
}

/**
 * The card that tells new listeners the preview can be tapped: the same glowing dot the preview
 * shows on every part, a short line, and the parts of the shown preview as chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TapCard(editor: Editor) {
    val tab = editor.ui.tab
    val parts = (if (tab == 0) HOME_PARTS else PLAYER_PARTS).filter { it != Part.COLOURS }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Kit.Raised)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(Modifier.size(36.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                KitText(Lang.t("Now tap the preview"), 15.5.sp, weight = FontWeight.Bold)
                KitText(
                    Lang.t(
                        if (tab == 0) "Tap a glowing dot or any part, like the background, the tab bar or the mini player."
                        else "Tap a glowing dot or any part, like the cover, the seek bar or the play button.",
                    ),
                    12.5.sp,
                    color = Kit.Muted,
                    maxLines = 3,
                    lineHeight = 16.sp,
                )
            }
        }
        KitText(Lang.t("Or pick a part here"), 12.sp, color = Kit.Muted, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            parts.forEach { part -> PartChip(part, Kit.Line) { editor.select(part) } }
            OtherPreviewChip(tab) { editor.setTab(1 - tab) }
        }
    }
}

/** A chip that switches to the other preview, so its parts can be changed too. */
@Composable
private fun OtherPreviewChip(tab: Int, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .height(38.dp)
            .graphicsLayer { alpha = if (pressed) 0.6f else 1f }
            .clip(RoundedCornerShape(50))
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitText(Lang.t(if (tab == 0) "Now Playing parts" else "Home parts"), 13.5.sp, color = Kit.Accent, weight = FontWeight.SemiBold)
        Canvas(Modifier.padding(start = 4.dp).size(11.dp)) { drawChevron(Kit.Accent, right = true) }
    }
}

/** The dot the preview shows on each part that can be tapped, with its ring growing and fading. */
@Composable
internal fun PulsingDot(modifier: Modifier) {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val wave = if (active) {
        rememberInfiniteTransition(label = "Dot").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
            label = "Wave",
        )
    } else null
    Canvas(modifier.graphicsLayer()) {
        val r = size.minDimension / 2
        val w = wave?.value
        if (w != null) {
            drawCircle(Kit.Accent.copy(alpha = 0.45f * (1f - w)), r * (0.35f + 0.65f * w))
        }
        drawCircle(Color.Black.copy(alpha = 0.35f), r * 0.34f)
        drawCircle(Color.White, r * 0.24f)
    }
}

/** A part of the screen as a pill with a small picture, for the list on the welcome panel. */
@Composable
private fun PartChip(part: Part, background: Color = Kit.Raised, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .height(38.dp)
            .graphicsLayer { val k = if (pressed) 0.95f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(16.dp)) { drawPartIcon(part) }
        KitText(Lang.t(part.title), 13.5.sp, weight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
    }
}

// ---------------------------------------------------------------------------------------------
// One part
// ---------------------------------------------------------------------------------------------

/** The top of a part's panel: a back button, the part's name and what it is. */
@Composable
internal fun PanelHeader(title: String, blurb: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 16.dp, top = 12.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (pressed) Kit.Line else Kit.Raised)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onBack)
                .semantics { contentDescription = Lang.t("Back") },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) { drawChevron(Kit.Text, right = false) }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            KitText(title, 18.sp, weight = FontWeight.Bold)
            KitText(blurb, 12.5.sp, color = Kit.Muted, maxLines = 2, lineHeight = 16.sp)
        }
    }
}

/** The panel for one part of the screen, with only the choices that change that part. */
@Composable
internal fun PartPanel(part: Part, editor: Editor, palette: IntArray, look: Looks.Look, glow: Int) {
    Column(Modifier.fillMaxSize()) {
        PanelHeader(Lang.t(part.title), Lang.t(part.blurb), onBack = { editor.back() })
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            when (part) {
                Part.BACKGROUND -> BackgroundChoices(editor, palette, glow)
                Part.COLOURS -> ColourChoices(editor, palette)
                Part.SHAPES -> ShapeChoices(editor, palette, look)
                Part.MINI -> MiniChoices(editor, palette, look)
                Part.TABS -> TabChoices(editor, palette, look)
                Part.DECOR -> DecorChoices(editor, palette)
                Part.COVER -> CoverChoices(editor)
                Part.LIKE -> LikeChoices(editor)
                Part.SEEK -> SeekChoices(editor, palette)
                Part.BUTTONS -> ButtonChoices(editor, palette)
                Part.LAYOUT -> LayoutChoices(editor)
                Part.CHIPS -> ChipChoices(editor, palette)
            }
        }
    }
}

/**
 * The Home layout part: the same editor as Customize Home on the Home screen. Each change goes
 * through [Editor.change], so Undo and Cancel put the old arrangement back.
 */
@Composable
private fun LayoutChoices(editor: Editor) {
    val context = androidx.compose.ui.platform.LocalContext.current
    com.music.spotui.home.HomeModules.init(context)
    val arrangement by com.music.spotui.home.HomeModules.state.collectAsState()
    com.music.spotui.home.HomeLayoutEditor(
        arrangement = arrangement,
        onChange = { next -> editor.change { com.music.spotui.home.HomeModules.save(context, next) } },
    )
}

/**
 * The Filter chips part: the looks of the All, Music, Podcasts, Audiobooks and Wrapped buttons at
 * the top of Home. Each style is shown as a small picture of the real bar in the colours being
 * edited. Picking one moves the preview's chosen chip on by one, so the style's motion shows at
 * once; the chips on the preview can also be tapped.
 */
@Composable
private fun ChipChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chosen = Vibes.saved.chips
    val colors = com.music.spotui.home.ChipColors.of(palette)
    val count = remember { previewFacets().size }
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
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChipStyle.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { style ->
                    ChipStyleTile(style, style == chosen, colors, demo, Modifier.weight(1f)) {
                        if (style != chosen) {
                            editor.change { Vibes.edit(context) { it.copy(chips = style) } }
                            // The chosen chip moves on once the new style is drawn, so its
                            // selection motion plays on the preview.
                            scope.launch {
                                delay(160)
                                editor.ui.chipPick = (editor.ui.chipPick + 1) % count.coerceAtLeast(1)
                            }
                        }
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

/** The header of a row that can show every choice; the action toggles "See all". */
@Composable
private fun ExpandableHeader(editor: Editor, key: String, title: String) {
    val all = editor.ui.expanded[key] == true
    SectionHeader(title, Lang.t(if (all) "Show less" else "See all")) { editor.ui.expanded[key] = !all }
}

@Composable
private fun BackgroundChoices(editor: Editor, palette: IntArray, glow: Int) {
    val context = LocalContext.current
    val presets = remember { HomeGlow.presets().toList() }
    val all = editor.ui.expanded["glow"] == true
    val own = glow !in presets
    val shown = if (all) presets else presets.take(Appearance.FEATURED_GLOWS - 1) + HomeGlow.DARK
    val items: List<Int> = (if (own) listOf(glow) else emptyList()) + shown
    ExpandableHeader(editor, "glow", Lang.t("Glow colour"))
    ChoiceRow(items, expanded = all, initial = items.indexOf(glow).coerceAtLeast(0)) { value ->
        val index = presets.indexOf(value)
        val name = if (index >= 0) GLOW_NAMES.getOrElse(index) { "Colour" } else "Yours"
        ChoiceTile(Lang.t(name), value == glow, onClick = { editor.change { HomeGlow.set(context, value) } }, width = 64.dp, height = 64.dp, circle = true) {
            GlowSwatch(value, palette)
        }
    }
    SectionHeader(Lang.t("Your own glow"))
    RainbowStrip(
        hue = editor.ui.draftGlowHue ?: if (own && glow != HomeGlow.DARK) ThemeStore.hsv(glow)[0] else null,
        swatch = { Appearance.glowForHue(it) },
        description = Lang.t("Glow colour slider"),
        onMove = { editor.ui.draftGlowHue = it; editor.ui.draftGlow = Appearance.glowForHue(it) },
        onDone = {
            val h = editor.ui.draftGlowHue
            editor.ui.draftGlowHue = null
            editor.ui.draftGlow = null
            if (h != null) editor.change { HomeGlow.set(context, Appearance.glowForHue(h)) }
        },
    )
    Note(Lang.t("Shows at the top of Home and Your Library. None keeps the page plain."))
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

/**
 * The colours as a row of swatches: the colours in use first when they are not in the row, then
 * Midnight Iris, OG Spotify and the other ready-made colours, then colours the listener saved
 * with the colour editor of earlier versions. OG Spotify also brings the plain classic look.
 */
@Composable
private fun PaletteRow(editor: Editor, expandKey: String) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val current = remember(revision) { ThemeStore.current(context) }
    val currentName = remember(revision) { ThemeStore.currentName(context) }
    val saved = remember(revision) { savedColours(context) }
    val all = editor.ui.expanded[expandKey] == true
    val names = if (all) Appearance.FEATURED_COLOURS + ThemeStore.NAMES.filter { it !in Appearance.FEATURED_COLOURS } else Appearance.FEATURED_COLOURS
    val items: List<Pair<String, String>> = buildList {
        val ready = names.mapNotNull { name -> ThemeStore.paletteNamed(name)?.let { name to it } }
        val known = ThemeStore.PALETTES.contains(current) || saved.any { it.second == current }
        if (!known || ready.none { it.second == current } && saved.none { it.second == current }) add(currentName to current)
        addAll(ready)
        addAll(saved)
    }
    ExpandableHeader(editor, expandKey, Lang.t("Ready-made"))
    ChoiceRow(items, expanded = all, initial = items.indexOfFirst { it.second == current }.coerceAtLeast(0)) { (name, value) ->
        PaletteTile(Lang.t(name), paletteInts(value), value == current) {
            when {
                // OG Spotify also brings the classic look, so a second tap puts that back too.
                name == ThemeStore.OG_SPOTIFY -> editor.ogSpotify()
                value != current -> editor.colours(name, value)
            }
        }
    }
}

/** Colours saved with the colour editor of earlier versions, as names and palettes. */
private fun savedColours(context: Context): List<Pair<String, String>> {
    val list = ThemeStore.saved(context)
    return (0 until list.length()).mapNotNull { i ->
        val item = list.optJSONObject(i) ?: return@mapNotNull null
        val colours = item.optString("colors").takeIf { paletteInts(it) != null } ?: return@mapNotNull null
        item.optString("name").ifBlank { "Saved" } to colours
    }
}

@Composable
private fun ColourChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val currentName = remember(revision) { ThemeStore.currentName(context) }
    val amoled = remember(revision) { ThemeStore.amoled(context) }
    PaletteRow(editor, "colours")
    SectionHeader(Lang.t("Your own colour"))
    HueStrip(editor, palette, own = currentName == Appearance.OWN_COLOURS)
    Note(Lang.t("Slide to pick one colour. The other colours are made to match it."))
    Spacer(Modifier.height(10.dp))
    KitGroup {
        SwitchRow(
            Lang.t("Pure black background"),
            Lang.t("Dark backgrounds turn fully black, which saves battery on OLED screens."),
            amoled,
        ) { on -> editor.change { ThemeStore.amoled(context, on) } }
    }
    ExpandableSection(editor, "roles", Lang.t("Change one colour")) { RoleColours(editor, palette) }
    ExpandableSection(editor, "colour-files", Lang.t("Share and import")) { ColourSharing(editor) }
}

/**
 * Every colour of the theme in a list, with what it colours. Tapping one opens sliders for its
 * hue, strength and brightness; the preview follows the sliders and lifting a finger applies the
 * change as the listener's own colours.
 */
@Composable
private fun RoleColours(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    var open by remember { mutableIntStateOf(-1) }
    KitGroup {
        ThemeStore.ROLES.forEachIndexed { i, role ->
            if (i > 0) RowDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                        open = if (open == i) -1 else i
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Kit.Line).padding(1.dp).clip(CircleShape).background(Color(palette[i])))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    KitText(Lang.t(role), 14.5.sp)
                    KitText(Lang.t(ThemeStore.USES[i]), 12.sp, color = Kit.Muted, maxLines = 2, lineHeight = 15.sp)
                }
                Canvas(Modifier.size(12.dp).graphicsLayer { rotationZ = if (open == i) 90f else 0f }) { drawChevron(Kit.Muted, right = true) }
            }
            if (open == i) {
                val hsv = ThemeStore.hsv(palette[i])
                fun preview(h: Float, sat: Float, v: Float) {
                    val next = palette.copyOf()
                    next[i] = ThemeStore.color(h, sat, v)
                    editor.ui.draftPalette = next
                }
                fun commit() {
                    val next = editor.ui.draftPalette ?: return
                    editor.ui.draftPalette = null
                    // The colours shown include black mode; the saved colours are the plain ones.
                    val plain = ThemeStore.palette(ThemeStore.current(context))
                    plain[i] = next[i]
                    editor.colours(Appearance.OWN_COLOURS, ThemeStore.encode(plain))
                }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    KitSlider(Lang.t("Colour"), hsv[0] / 360f, { "${Math.round(it * 360)}°" }, { preview(it * 360f, hsv[1], hsv[2]) }, ::commit)
                    KitSlider(Lang.t("Strength"), hsv[1], { "${Math.round(it * 100)}%" }, { preview(hsv[0], it, hsv[2]) }, ::commit)
                    KitSlider(Lang.t("Brightness"), hsv[2], { "${Math.round(it * 100)}%" }, { preview(hsv[0], hsv[1], it) }, ::commit)
                }
            }
        }
    }
}

/** Copying the colours as a code or saving them to a file, and opening colours from either. */
@Composable
private fun ColourSharing(editor: Editor) {
    val context = LocalContext.current
    val ui = editor.ui
    val receiver = remember(editor) {
        object : ThemeFiles.Receiver {
            override fun opened(name: String?, colors: IntArray?) {
                if (colors == null) return
                editor.colours(name ?: "Imported theme", ThemeStore.encode(colors))
            }

            override fun notice(text: String?) {
                if (!text.isNullOrBlank()) ui.notice = Lang.t(text)
            }
        }
    }
    // The file screen keeps only a weak reference to its receiver, so the editor holds it.
    ui.fileReceiver = receiver
    val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    KitGroup {
        LinkRow(Lang.t("Copy a colour code"), Lang.t("Paste it in a message so a friend can use your colours")) {
            val code = ThemeStore.share(ThemeStore.currentName(context), ThemeStore.palette(ThemeStore.current(context)))
            clipboard.setPrimaryClip(ClipData.newPlainText("Spotishit colours", code))
            ui.notice = Lang.t("Colour code copied")
        }
        RowDivider()
        LinkRow(Lang.t("Use a copied colour code"), Lang.t("Reads the code from the clipboard")) {
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val name = arrayOf("")
            val colours = try { ThemeStore.fromFile(text, name) } catch (_: Exception) { null }
            if (colours == null) ui.notice = Lang.t("The clipboard has no colour code")
            else editor.colours(name[0].ifBlank { "Imported theme" }, ThemeStore.encode(colours))
        }
        RowDivider()
        LinkRow(Lang.t("Save as a file")) {
            ThemeFiles.save(context, ThemeStore.currentName(context), ThemeStore.palette(ThemeStore.current(context)), receiver)
        }
        RowDivider()
        LinkRow(Lang.t("Open a colours file")) { ThemeFiles.open(context, receiver) }
    }
}

/** A colour theme as a round swatch: background, accent and highlight. */
@Composable
private fun PaletteTile(name: String, colors: IntArray?, selected: Boolean, onClick: () -> Unit) {
    ChoiceTile(name, selected, onClick, width = 64.dp, height = 64.dp, circle = true) {
        Canvas(Modifier.fillMaxSize()) {
            val c = colors ?: ThemeStore.DEFAULT
            drawRect(Color(c[0]))
            drawArc(Color(c[6]), 0f, 180f, useCenter = true)
            drawCircle(Color(c[8]), size.minDimension * 0.15f, Offset(size.width * 0.5f, size.height * 0.3f))
        }
    }
}

/**
 * A rainbow strip to pick one colour. While a finger moves on it the preview shows the colours
 * that would be made; lifting the finger applies them.
 */
@Composable
private fun HueStrip(editor: Editor, palette: IntArray, own: Boolean) {
    val context = LocalContext.current
    val ui = editor.ui
    RainbowStrip(
        hue = ui.draftHue ?: ThemeStore.hsv(palette[6])[0],
        swatch = { Appearance.seedForHue(it) },
        description = Lang.t("Colour slider"),
        filled = own || ui.draftHue != null,
        onMove = { h ->
            ui.draftHue = h
            ui.draftPalette = Appearance.shown(context, Appearance.grow(Appearance.seedForHue(h)))
        },
        onDone = {
            val h = ui.draftHue
            ui.draftHue = null
            ui.draftPalette = null
            if (h != null) editor.colours(Appearance.OWN_COLOURS, Appearance.grow(Appearance.seedForHue(h)))
        },
    )
}

/**
 * A rainbow strip with a round handle. [hue] places the handle (none while null); [swatch] gives
 * the colour shown in the handle for a hue. [onMove] follows the finger and [onDone] runs when it
 * lifts.
 */
@Composable
private fun RainbowStrip(
    hue: Float?,
    swatch: (Float) -> Int,
    description: String,
    filled: Boolean = true,
    onMove: (Float) -> Unit,
    onDone: () -> Unit,
) {
    val rainbow = remember { (0..12).map { Color(swatch(it * 30f)) } }
    // The gesture handlers outlive this composition, so they call the latest callbacks.
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(44.dp)) {
        val density = LocalDensity.current
        val widthPx = constraints.maxWidth.toFloat()
        val thumb = 34.dp
        fun hueAt(x: Float) = (x / widthPx).coerceIn(0f, 1f) * 360f
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(widthPx) { detectTapGestures { move(hueAt(it.x)); done() } }
                .pointerInput(widthPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { move(hueAt(it.x)) },
                        onDragEnd = { done() },
                        onDragCancel = { done() },
                    ) { change, _ ->
                        change.consume()
                        move(hueAt(change.position.x))
                    }
                }
                .semantics { contentDescription = description },
        ) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(26.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(rainbow)),
            )
            if (hue != null) {
                val x = with(density) { (hue / 360f * widthPx).toDp() } - thumb / 2
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = x)
                        .size(thumb)
                        .shadow(4.dp, CircleShape)
                        .clip(CircleShape)
                        .background(Color.White)
                        .padding(if (filled) 4.dp else 9.dp)
                        .clip(CircleShape)
                        .background(Color(swatch(hue))),
                )
            }
        }
    }
}

@Composable
private fun ShapeChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val classic = look.classic()
    val corners = if (classic) 1f else look.f(Looks.CORNERS)
    val nearest = Appearance.CORNERS.indices.minByOrNull { abs(Appearance.CORNERS[it] - corners) } ?: 1
    SectionHeader(Lang.t("Corners"))
    ChoiceRow(Appearance.CORNERS.indices.toList()) { i ->
        ChoiceTile(Lang.t(Appearance.CORNER_NAMES[i]), i == nearest, onClick = {
            editor.change { Appearance.editLook(context) { it.set(Looks.CORNERS, Appearance.CORNERS[i]) } }
        }, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize().padding(10.dp)) { drawCornerSample(Appearance.CORNERS[i], palette) }
        }
    }
    SectionHeader(Lang.t("Cards"))
    val surfaces = if (classic) 0 else look.i(Looks.SURFACES)
    ChoiceRow(listOf(0, 1, 2)) { kind ->
        ChoiceTile(Lang.t(listOf("Solid", "Glass", "Outline")[kind]), kind == surfaces, onClick = {
            editor.change { Appearance.editLook(context) { it.set(Looks.SURFACES, kind.toFloat()) } }
        }, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) { drawSurfaceSample(kind, palette, corners) }
        }
    }
    SectionHeader(Lang.t("Font"))
    val font = if (classic) 0 else look.i(Looks.FONT)
    ChoiceRow(Looks.FONTS.indices.toList()) { f ->
        val family = remember(f) { if (f == 0) AppSans else LookUi.typeface(context, f)?.let { FontFamily(it) } ?: AppSans }
        ChoiceTile(Lang.t(Looks.FONTS[f]), f == font, onClick = {
            editor.change { Appearance.editLook(context) { it.set(Looks.FONT, f.toFloat()) } }
        }) {
            Text("Aa", color = Kit.Text, fontSize = 24.sp, fontFamily = family, fontWeight = FontWeight.Bold)
        }
    }
    ExpandableSection(editor, "fine-shape", Lang.t("Fine-tune")) {
        FineTune(editor, look, Looks.SHAPE, skip = setOf(Looks.SURFACES, Looks.FONT))
    }
    ExpandableSection(editor, "fine-glass", Lang.t("Glass")) {
        Note(Lang.t("For bars and cards made of glass."))
        FineTune(editor, look, Looks.GLASS)
    }
}

/** A heading that shows and hides [content] below it, for settings most people never need. */
@Composable
private fun ExpandableSection(editor: Editor, key: String, title: String, content: @Composable () -> Unit) {
    val open = editor.ui.expanded[key] == true
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                editor.ui.expanded[key] = !open
            }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitText(title, 15.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        KitText(Lang.t(if (open) "Hide" else "Show"), 13.sp, color = Kit.Accent, weight = FontWeight.Medium)
    }
    if (open) content()
}

/**
 * Every style setting of one [section] of [Looks.KEYS], apart from those in [skip] that the panel
 * already shows as pictures: a slider for a range, word chips for a choice. A slider shows its
 * value while it moves and applies it when the finger lifts.
 */
@Composable
private fun FineTune(editor: Editor, look: Looks.Look, section: String, skip: Set<Int> = emptySet()) {
    val context = LocalContext.current
    Looks.KEYS.forEachIndexed { index, key ->
        // Settings the style editor never showed, such as the mini player's side gap, which follows the tab bar.
        if (key.section != section || index in skip || key.id in Looks.HIDDEN_KEYS) return@forEachIndexed
        val value = look.f(index)
        if (key.kind == Looks.CHOICE) {
            SectionHeader(Lang.t(key.label))
            WordChips(key.options.indices.toList(), Math.round(value), { Lang.t(key.options[it]) }) { v ->
                editor.change { Appearance.editLook(context) { it.set(index, v.toFloat()) } }
            }
            if (key.hint.isNotEmpty()) Note(Lang.t(key.hint))
        } else {
            val span = key.max - key.min
            Column(Modifier.padding(horizontal = 16.dp)) {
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

@Composable
private fun LookBarSampleRow(
    editor: Editor,
    palette: IntArray,
    look: Looks.Look,
    key: Int,
    values: List<Int>,
    labels: (Int) -> String,
    selected: Int,
    initial: Int = 0,
    mini: Boolean = false,
    zoom: Boolean = false,
) {
    val context = LocalContext.current
    ChoiceRow(values, initial = initial) { v ->
        val sample = remember(look, v) { look.copy("").set(key, v.toFloat()) }
        ChoiceTile(
            labels(v),
            v == selected,
            onClick = { editor.change { Appearance.editLook(context) { it.set(key, v.toFloat()) } } },
            width = 80.dp,
            height = 80.dp,
            fill = Color(palette[0]),
        ) {
            Canvas(Modifier.fillMaxSize()) { drawBars(sample, palette, nav = true, mini = mini, zoom = zoom) }
        }
    }
}

@Composable
private fun MiniChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val classic = look.classic()
    SectionHeader(Lang.t("Shape"))
    LookBarSampleRow(editor, palette, look, Looks.MINI_SHAPE, listOf(Looks.CARD, Looks.PILL, Looks.DOCK), { Lang.t(listOf("Card", "Pill", "Docked")[it]) }, if (classic) Looks.CARD else look.i(Looks.MINI_SHAPE), mini = true)
    SectionHeader(Lang.t("Look"))
    val material = if (classic) Looks.CLEAR else look.i(Looks.MINI_MATERIAL)
    LookBarSampleRow(editor, palette, look, Looks.MINI_MATERIAL, MATERIAL_NAMES.indices.toList(), { Lang.t(MATERIAL_NAMES[it]) }, material, initial = material, mini = true)
    Spacer(Modifier.height(10.dp))
    SectionHeader(Lang.t("Snow on top"))
    WordChips(SnowCap.entries, Vibes.saved.snow, { Lang.t(it.label) }) { v -> editor.change { Vibes.setSnow(context, v) } }
    ExpandableSection(editor, "fine-mini", Lang.t("Fine-tune")) {
        FineTune(editor, look, Looks.MINI, skip = setOf(Looks.MINI_SHAPE, Looks.MINI_MATERIAL, Looks.MINI_SWEEP))
    }
}

@Composable
private fun TabChoices(editor: Editor, palette: IntArray, look: Looks.Look) {
    val context = LocalContext.current
    val classic = look.classic()
    val preset = Looks.presetIndex(look)
    // Styles saved in the style editor of earlier versions follow the ready-made ones.
    val saved = remember(editor.ui.revision) {
        (0 until Looks.saved(context).length()).mapNotNull { Looks.savedAt(context, it) }
    }
    val styles: List<Looks.Look> = remember(saved) { Looks.PRESETS.indices.map { Looks.preset(it) } + saved }
    val chosen = if (preset >= 0) preset else saved.indexOfFirst { it.same(look) }.let { if (it >= 0) Looks.PRESETS.size + it else -1 }
    SectionHeader(Lang.t("Ready-made styles"))
    ChoiceRow(styles.indices.toList(), initial = chosen.coerceAtLeast(0)) { i ->
        val sample = styles[i]
        val name = if (i < Looks.PRESETS.size) Lang.t(Looks.PRESETS[i]) else sample.name.ifBlank { Lang.t("Saved") }
        ChoiceTile(name, i == chosen, onClick = {
            editor.change {
                if (i < Looks.PRESETS.size) {
                    Appearance.applyStyle(context, i)
                } else if (Looks.save(context, Looks.sane(sample.copy(sample.name)))) {
                    LookUi.init(context)
                }
            }
        }, width = 80.dp, height = 80.dp, fill = Color(palette[0])) {
            Canvas(Modifier.fillMaxSize()) { drawBars(sample, palette, nav = true, mini = true) }
        }
    }
    Note(Lang.t("A ready-made style also sets the mini player, corners and font."))
    SectionHeader(Lang.t("Shape"))
    LookBarSampleRow(editor, palette, look, Looks.NAV_LAYOUT, listOf(Looks.DOCKED, Looks.FLOATING, Looks.SPLIT), { Lang.t(listOf("Docked", "Floating", "Split")[it]) }, if (classic) Looks.DOCKED else look.i(Looks.NAV_LAYOUT))
    SectionHeader(Lang.t("Look"))
    val material = if (classic) Looks.CLEAR else look.i(Looks.NAV_MATERIAL)
    LookBarSampleRow(editor, palette, look, Looks.NAV_MATERIAL, MATERIAL_NAMES.indices.toList(), { Lang.t(MATERIAL_NAMES[it]) }, material, initial = material)
    SectionHeader(Lang.t("Current tab"))
    val indicator = if (classic) Looks.NONE else look.i(Looks.NAV_INDICATOR)
    val markers = Looks.KEYS[Looks.NAV_INDICATOR].options
    LookBarSampleRow(editor, palette, look, Looks.NAV_INDICATOR, markers.indices.toList(), { Lang.t(markers[it]) }, indicator, initial = indicator, zoom = true)
    Spacer(Modifier.height(10.dp))
    KitGroup {
        SwitchRow(Lang.t("Bouncy tabs"), Lang.t("Tab icons hop when you switch tabs."), Vibes.saved.tabBounce) { on ->
            editor.change { Vibes.edit(context) { it.copy(tabBounce = on) } }
        }
    }
    ExpandableSection(editor, "fine-tabs", Lang.t("Fine-tune")) {
        FineTune(editor, look, Looks.NAV, skip = setOf(Looks.NAV_LAYOUT, Looks.NAV_MATERIAL, Looks.NAV_INDICATOR))
    }
}

@Composable
private fun DecorChoices(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    val s = Vibes.saved
    val decorAll = editor.ui.expanded["decor"] == true
    val decors = if (decorAll) Decor.entries.toList() else Appearance.FEATURED_DECOR.let { if (s.decor in it) it else listOf(s.decor) + it }
    ExpandableHeader(editor, "decor", Lang.t("Hanging along the top"))
    ChoiceRow(decors, expanded = decorAll, initial = decors.indexOf(s.decor).coerceAtLeast(0)) { d ->
        EffectTile(Lang.t(d.label), d == s.decor, palette, decor = d, particles = null) { editor.change { Vibes.setDecor(context, d) } }
    }
    if (s.decor == Decor.SEASONAL || s.particles == Particles.SEASONAL) {
        val today = Vibes.holidayName()
        Note(
            if (today != null) Lang.t("Seasonal follows the holidays. Today: ") + Lang.t(today)
            else Lang.t("Seasonal follows the holidays, like fairy lights in December and pumpkins at Halloween, and shows nothing on other days."),
        )
    }
    val fallAll = editor.ui.expanded["fall"] == true
    val falls = if (fallAll) Particles.entries.toList() else Appearance.FEATURED_PARTICLES.let { if (s.particles in it) it else listOf(s.particles) + it }
    ExpandableHeader(editor, "fall", Lang.t("Falling across the screen"))
    ChoiceRow(falls, expanded = fallAll, initial = falls.indexOf(s.particles).coerceAtLeast(0)) { p ->
        EffectTile(Lang.t(p.label), p == s.particles, palette, decor = null, particles = p) { editor.change { Vibes.setParticles(context, p) } }
    }
    if (s.particles != Particles.OFF) {
        SectionHeader(Lang.t("How much"))
        Segmented(
            Amount.entries.map { Lang.t(it.label) },
            s.amount.ordinal,
            { i -> editor.change { Vibes.edit(context) { it.copy(amount = Amount.entries[i]) } } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            track = Kit.Raised,
        )
        SectionHeader(Lang.t("Show on"))
        Segmented(
            Where.entries.map { Lang.t(it.label) },
            s.where.ordinal,
            { i -> editor.change { Vibes.edit(context) { it.copy(where = Where.entries[i]) } } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            track = Kit.Raised,
        )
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
                amount = 1.2f,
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

@Composable
private fun CoverChoices(editor: Editor) {
    val context = LocalContext.current
    val s = Vibes.saved
    SectionHeader(Lang.t("While the music plays"))
    WordChips(Art.entries, s.art, { Lang.t(it.label) }) { v ->
        editor.change { Vibes.edit(context) { it.copy(art = v) } }
        editor.ui.playing = true
    }
    SectionHeader(Lang.t("When the song changes"))
    WordChips(Skip.entries, s.skip, { Lang.t(it.label) }) { v ->
        editor.change { Vibes.edit(context) { it.copy(skip = v) } }
        editor.ui.skipPreview(1)
    }
    Spacer(Modifier.height(10.dp))
    KitGroup {
        SwitchRow(Lang.t("Shrink when paused"), Lang.t("The cover steps back while the music is paused."), s.shrink) { on ->
            editor.change { Vibes.edit(context) { it.copy(shrink = on) } }
            if (on) editor.ui.playing = false
        }
    }
    Note(Lang.t("Tap the cover in the preview to see the song change."))
}

@Composable
private fun LikeChoices(editor: Editor) {
    val context = LocalContext.current
    val s = Vibes.saved
    Spacer(Modifier.height(8.dp))
    KitGroup {
        SwitchRow(Lang.t("Hearts when you like a song"), Lang.t("Little hearts burst from the like button."), s.likeBurst) { on ->
            editor.change { Vibes.edit(context) { it.copy(likeBurst = on) } }
        }
    }
    Note(Lang.t("Tap the like button in the preview to try it."))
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
    SectionHeader(Lang.t("Style"))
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
            androidx.compose.runtime.key(i, if (i < 0) revision else 0) {
                AndroidView(
                    factory = { if (i >= SAVED) SeekStudio.savedView(it, i - SAVED) else SeekStudio.styleView(it, i) },
                    modifier = Modifier.fillMaxWidth().height(30.dp),
                )
            }
        }
    }
    ExpandableSection(editor, "fine-seek", Lang.t("Fine-tune")) { SeekFineTune(editor, palette) }
    ExpandableSection(editor, "seek-skins", Lang.t("Winamp skins")) { SeekSkins(editor) }
}

/** Where saved seek bar styles start in the style row's numbering. */
private const val SAVED = 1000

/** Each setting of the seek bar style. A change makes it the listener's own style. */
@Composable
private fun SeekFineTune(editor: Editor, palette: IntArray) {
    val context = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val revision = editor.ui.revision
    fun set(key: Int, value: Int) = editor.change { SeekStudio.set(context, key, value) }
    if (SeekStudio.skin()) Note(Lang.t("A skin draws its own seek bar. Changing a setting here goes back to a plain style."))
    SectionHeader(Lang.t("Shape"))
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
    SectionHeader(Lang.t("Handle"))
    val handles = remember { SeekStudio.handles().toList() }
    WordChips(handles.indices.toList(), SeekStudio.value(SeekStudio.HANDLE), { Lang.t(handles[it]) }) { set(SeekStudio.HANDLE, it) }
    if (SeekStudio.value(SeekStudio.HANDLE) != SeekStudio.NO_HANDLE) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            SeekSlider(Lang.t("Handle size"), SeekStudio.SIZE, 6, 24, " dp") { set(SeekStudio.SIZE, it) }
        }
    }
    val colours = remember { SeekStudio.colours().toList() }
    SectionHeader(Lang.t("Played colour"))
    ColourDots(colours.indices.toList(), SeekStudio.value(SeekStudio.COLOR), palette, { colours[it] }, { SeekStudio.colour(it, palette[6]) }) {
        set(SeekStudio.COLOR, it)
    }
    SectionHeader(Lang.t("Fades into"))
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
    Note(Lang.t("Classic Winamp skins (.wsz files) can draw the seek bar. Only the position bar is used."))
    KitGroup {
        LinkRow(Lang.t("Find skins"), Lang.t("The Winamp Skin Museum")) { SeekStudio.browseSkins(context) }
        RowDivider()
        LinkRow(Lang.t("Use a skin file"), Lang.t("Choose a .wsz file")) {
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
    val context = LocalContext.current
    val s = Vibes.saved
    SectionHeader(Lang.t("Play button"))
    ChoiceRow(ButtonStyle.entries.toList(), initial = s.button.ordinal) { style ->
        ChoiceTile(Lang.t(style.label), style == s.button, onClick = { editor.change { Vibes.edit(context) { it.copy(button = style) } } },
            width = 80.dp, height = 72.dp, fill = Color(palette[0])) {
            val path = remember { Path() }
            Canvas(Modifier.size(44.dp)) {
                val bg = Color(palette[0])
                val accent = Color(palette[6])
                val highlight = Color(palette[8])
                val faces = FaceColors(coverColor(0, palette), accent, highlight, Color(palette[4]), bg)
                drawFace(style, faces, 0.6f, 0.8f)
                val glyph = if (style == ButtonStyle.MINIMAL) Color(palette[4]) else glyphColor(style, faces)
                inset(size.width * (if (style == ButtonStyle.MINIMAL) 0.18f else 0.29f)) { drawPlayPause(0f, glyph, path) }
            }
        }
    }
    SectionHeader(Lang.t("Play and pause animation"))
    WordChips(Glyph.entries, s.glyph, { Lang.t(it.label) }) { v ->
        editor.change { Vibes.edit(context) { it.copy(glyph = v) } }
        editor.ui.playing = !editor.ui.playing
    }
    SectionHeader(Lang.t("Tap feel"))
    WordChips(Press.entries, s.press, { Lang.t(it.label) }) { v -> editor.change { Vibes.edit(context) { it.copy(press = v) } } }
    Spacer(Modifier.height(10.dp))
    KitGroup {
        SwitchRow(Lang.t("Vibrate on taps"), Lang.t("A light tick when you press player buttons."), s.haptics) { on ->
            editor.change { Vibes.edit(context) { it.copy(haptics = on) } }
        }
    }
    Note(Lang.t("Tap the buttons in the preview to try them."))
}

// ---------------------------------------------------------------------------------------------
// Small drawings
// ---------------------------------------------------------------------------------------------

/**
 * A small picture of the bottom of a screen in [look]: a few tiles, the mini player and the tab
 * bar, so every bar choice shows what it would look like.
 */
internal fun DrawScope.drawBars(look: Looks.Look, p: IntArray, nav: Boolean, mini: Boolean, zoom: Boolean = false) {
    val l = Looks.sane(look)
    val classic = l.classic()
    val w = size.width
    val h = size.height
    val u = w / 100f * (if (zoom) 1.35f else 1f)
    val bg = Color(p[0])
    val raised = Color(p[2])
    val text = Color(p[4])
    val text2 = Color(p[5])
    val accent = Color(p[6])
    val highlight = Color(p[8])
    val corners = if (classic) 1f else l.f(Looks.CORNERS)
    drawRect(bg)
    // Something colourful behind the bars, so glass has something to show.
    drawCircle(Brush.radialGradient(listOf(lerp(accent, highlight, 0.5f).copy(alpha = 0.55f), Color.Transparent), center = Offset(w * 0.3f, h * 0.78f), radius = w * 0.45f), w * 0.45f, Offset(w * 0.3f, h * 0.78f))
    if (!zoom) {
        for (row in 0 until 3) for (col in 0 until 2) {
            drawRoundRect(raised, Offset(u * (8 + col * 44), u * (8 + row * 14)), Size(u * 40, u * 10), CornerRadius(u * 1.6f * corners))
        }
    }
    val layout = if (classic) Looks.DOCKED else l.i(Looks.NAV_LAYOUT)
    val navMaterial = if (classic) Looks.CLEAR else l.i(Looks.NAV_MATERIAL)
    val docked = layout == Looks.DOCKED
    val split = layout == Looks.SPLIT
    val navH = u * 17
    val side = if (docked) 0f else u * 7
    val navTop = h - navH - (if (docked) 0f else u * (4 + l.f(Looks.NAV_LIFT) * 0.2f))
    val orb = if (split) navH else 0f
    val navRect = Rect(side, navTop, w - side - (if (split) orb + u * 3 else 0f), navTop + navH)
    val navRadius = if (docked) 0f else navH / 2 * (if (classic) 1f else l.f(Looks.NAV_ROUND))
    val miniShape = if (classic) Looks.CARD else l.i(Looks.MINI_SHAPE)
    val miniH = u * 14
    val miniTop = navTop - miniH - (if (miniShape == Looks.DOCK && docked) 0f else u * 2.5f)
    if (navMaterial == Looks.CLEAR || !nav) {
        drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.92f)), startY = miniTop - u * 10, endY = h), Offset(0f, miniTop - u * 10), Size(w, h - miniTop + u * 10))
    }
    if (mini) {
        val material = if (classic) Looks.CLEAR else l.i(Looks.MINI_MATERIAL)
        val miniSide = when {
            miniShape == Looks.DOCK -> 0f
            docked -> u * 4
            else -> side
        }
        val rect = Rect(miniSide, miniTop, w - miniSide, miniTop + miniH)
        val radius = when (miniShape) {
            Looks.PILL -> miniH / 2
            Looks.DOCK -> 0f
            else -> min(miniH / 2, u * 2.4f * corners)
        }
        if (material == Looks.CLEAR) {
            drawRoundRect(raised, rect.topLeft, rect.size, CornerRadius(radius))
            drawRoundRect(Brush.horizontalGradient(listOf(bg.copy(alpha = 0.6f), Color(0xFF7A2A4A).copy(alpha = 0.55f), bg.copy(alpha = 0.6f)), startX = rect.left, endX = rect.right), rect.topLeft, rect.size, CornerRadius(radius))
        } else {
            drawMaterial(rect, radius, material, p, u)
        }
        val art = miniH - u * 4.4f
        val artLeft = rect.left + (if (miniShape == Looks.PILL) u * 3f else u * 2.2f)
        drawRoundRect(lerp(accent, highlight, 0.5f), Offset(artLeft, rect.top + u * 2.2f), Size(art, art), CornerRadius(if (miniShape == Looks.PILL) art / 2 else u * 1.2f * corners))
        drawRoundRect(text.copy(alpha = 0.85f), Offset(artLeft + art + u * 3, rect.top + u * 3.8f), Size(u * 30, u * 2.2f), CornerRadius(u))
        drawRoundRect(text2.copy(alpha = 0.7f), Offset(artLeft + art + u * 3, rect.top + u * 8f), Size(u * 20, u * 2f), CornerRadius(u))
        val px = rect.right - u * 9
        val py = rect.center.y
        drawPath(Path().apply { moveTo(px, py - u * 2.6f); lineTo(px + u * 4.4f, py); lineTo(px, py + u * 2.6f); close() }, text)
    }
    if (nav) {
        drawMaterial(navRect, navRadius, navMaterial, p, u)
        if (split) drawMaterial(Rect(w - side - orb, navTop, w - side, navTop + navH), orb / 2, navMaterial, p, u)
        val count = if (split) 2 else 3
        val indicator = if (classic) Looks.NONE else l.i(Looks.NAV_INDICATOR)
        val onAccent = !classic && l.i(Looks.NAV_COLOR) == 3 && indicator == Looks.CAPSULE
        val cy = navTop + navH / 2
        for (i in 0 until count + (if (split) 1 else 0)) {
            val cx = if (split && i == count) w - side - orb / 2 else navRect.left + navRect.width * (i + 0.5f) / count
            if (i == 0) {
                when (indicator) {
                    Looks.CAPSULE -> drawRoundRect(if (onAccent) accent else accent.copy(alpha = 0.28f), Offset(cx - u * 8, cy - u * 5), Size(u * 16, u * 10), CornerRadius(u * 5))
                    Looks.DOT -> drawCircle(accent, u * 1.2f, Offset(cx, cy + u * 5.4f))
                    Looks.LINE -> drawRoundRect(accent, Offset(cx - u * 5, navTop + u * 1.2f), Size(u * 10, u * 1.4f), CornerRadius(u))
                    Looks.GLOW -> drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.55f), Color.Transparent), center = Offset(cx, cy), radius = u * 10), u * 10, Offset(cx, cy))
                }
            }
            val color = when {
                i != 0 -> text2
                onAccent -> bg
                else -> text
            }
            drawCircle(color, u * 2.4f, Offset(cx, cy - (if (indicator == Looks.DOT && i == 0) u * 0.8f else 0f)))
        }
    }
}

/** Fills a bar of [rect] in one of the materials of [Looks.MATERIALS]. */
private fun DrawScope.drawMaterial(rect: Rect, radius: Float, material: Int, p: IntArray, u: Float) {
    val corner = CornerRadius(radius)
    when (material) {
        Looks.SOLID -> drawRoundRect(Color(p[1]), rect.topLeft, rect.size, corner)
        Looks.GLASSY -> {
            drawRoundRect(Color.White.copy(alpha = 0.14f), rect.topLeft, rect.size, corner)
            drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.Transparent), startY = rect.top, endY = rect.center.y), rect.topLeft, rect.size, corner)
            drawRoundRect(Color.White.copy(alpha = 0.42f), rect.topLeft, rect.size, corner, style = Stroke(width = u * 0.7f))
        }
        Looks.TINTED -> drawRoundRect(lerp(Color(p[2]), Color(p[6]), 0.28f), rect.topLeft, rect.size, corner)
        Looks.OUTLINE -> {
            drawRoundRect(Color(p[0]), rect.topLeft, rect.size, corner)
            drawRoundRect(Color(p[4]).copy(alpha = 0.45f), rect.topLeft, rect.size, corner, style = Stroke(width = u * 0.8f))
        }
        else -> Unit
    }
}

/** Two cards and a cover with corners scaled by [scale]. */
private fun DrawScope.drawCornerSample(scale: Float, p: IntArray) {
    val w = size.width
    val r = CornerRadius(w * 0.09f * scale)
    drawRoundRect(Color(p[2]), Offset.Zero, Size(w, w * 0.42f), r)
    drawRoundRect(lerp(Color(p[6]), Color(p[8]), 0.4f), Offset(0f, w * 0.54f), Size(w * 0.42f, w * 0.42f), r)
    drawRoundRect(Color(p[2]), Offset(w * 0.54f, w * 0.54f), Size(w * 0.46f, w * 0.42f), r)
}

/** Two cards in one of the card styles: solid, glass or outline. */
private fun DrawScope.drawSurfaceSample(kind: Int, p: IntArray, corners: Float) {
    val w = size.width
    val h = size.height
    drawCircle(Brush.radialGradient(listOf(lerp(Color(p[6]), Color(p[8]), 0.5f).copy(alpha = 0.7f), Color.Transparent), center = Offset(w * 0.7f, h * 0.35f), radius = w * 0.5f), w * 0.5f, Offset(w * 0.7f, h * 0.35f))
    val r = CornerRadius(w * 0.07f * corners)
    for (k in 0 until 2) {
        val top = Offset(w * 0.14f, h * (0.18f + k * 0.36f))
        val sz = Size(w * 0.72f, h * 0.28f)
        when (kind) {
            0 -> drawRoundRect(Color(p[2]), top, sz, r)
            1 -> {
                drawRoundRect(Color.White.copy(alpha = 0.13f), top, sz, r)
                drawRoundRect(Color.White.copy(alpha = 0.38f), top, sz, r, style = Stroke(width = 1.dp.toPx()))
            }
            else -> drawRoundRect(Color(p[4]).copy(alpha = 0.55f), top, sz, r, style = Stroke(width = 1.2.dp.toPx()))
        }
    }
}

/** A small calendar, for seasonal choices outside the holidays. */
private fun DrawScope.drawCalendar(color: Color) {
    val stroke = Stroke(width = size.minDimension * 0.08f, cap = StrokeCap.Round)
    drawRoundRect(color, Offset(size.width * 0.1f, size.height * 0.18f), Size(size.width * 0.8f, size.height * 0.72f), CornerRadius(size.minDimension * 0.12f), style = stroke)
    drawLine(color, Offset(size.width * 0.1f, size.height * 0.4f), Offset(size.width * 0.9f, size.height * 0.4f), stroke.width)
    drawLine(color, Offset(size.width * 0.32f, size.height * 0.08f), Offset(size.width * 0.32f, size.height * 0.26f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(size.width * 0.68f, size.height * 0.08f), Offset(size.width * 0.68f, size.height * 0.26f), stroke.width, StrokeCap.Round)
}

/** A crossed-out circle, for None and Off. */
private fun DrawScope.drawNone(color: Color) {
    val stroke = size.minDimension * 0.09f
    drawCircle(color, size.minDimension * 0.45f, style = Stroke(width = stroke))
    drawLine(color, Offset(size.width * 0.2f, size.height * 0.8f), Offset(size.width * 0.8f, size.height * 0.2f), stroke, StrokeCap.Round)
}

/** A small white picture for each part, used on the part chips. */
private fun DrawScope.drawPartIcon(part: Part) {
    val w = size.width
    val white = Color.White
    val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
    when (part) {
        Part.BACKGROUND -> {
            drawCircle(white, w * 0.44f, style = stroke)
            drawArc(white, 180f, 180f, useCenter = true, topLeft = Offset(w * 0.06f, w * 0.06f), size = Size(w * 0.88f, w * 0.88f))
        }
        Part.COLOURS -> {
            drawCircle(Color(0xFFFF6B6B), w * 0.22f, Offset(w * 0.3f, w * 0.34f))
            drawCircle(Color(0xFF4ECDC4), w * 0.22f, Offset(w * 0.7f, w * 0.34f))
            drawCircle(Color(0xFFFFD166), w * 0.22f, Offset(w * 0.5f, w * 0.7f))
        }
        Part.SHAPES -> drawRoundRect(white, Offset(w * 0.1f, w * 0.1f), Size(w * 0.8f, w * 0.8f), CornerRadius(w * 0.28f), style = stroke)
        Part.MINI -> {
            drawRoundRect(white, Offset(w * 0.04f, w * 0.26f), Size(w * 0.92f, w * 0.48f), CornerRadius(w * 0.14f), style = stroke)
            drawRect(white, Offset(w * 0.18f, w * 0.38f), Size(w * 0.22f, w * 0.24f))
        }
        Part.TABS -> {
            drawLine(white, Offset(w * 0.04f, w * 0.3f), Offset(w * 0.96f, w * 0.3f), stroke.width, StrokeCap.Round)
            listOf(0.2f, 0.5f, 0.8f).forEach { drawCircle(white, w * 0.1f, Offset(w * it, w * 0.66f)) }
        }
        Part.DECOR -> {
            drawLine(white, Offset(0f, w * 0.18f), Offset(w, w * 0.18f), strokeWidth = w * 0.07f)
            listOf(0.2f, 0.5f, 0.8f).forEachIndexed { i, x ->
                val y = w * (if (i == 1) 0.62f else 0.52f)
                drawLine(white, Offset(w * x, w * 0.18f), Offset(w * x, y - w * 0.12f), strokeWidth = w * 0.06f)
                drawOval(white, Offset(w * x - w * 0.1f, y - w * 0.14f), Size(w * 0.2f, w * 0.3f))
            }
        }
        Part.COVER -> {
            drawCircle(white, w * 0.46f)
            drawCircle(Color.Black.copy(alpha = 0.6f), w * 0.12f)
        }
        Part.LIKE -> {
            val path = Path().apply {
                moveTo(w * 0.5f, w * 0.86f)
                cubicTo(w * -0.05f, w * 0.5f, w * 0.12f, w * 0.05f, w * 0.5f, w * 0.3f)
                cubicTo(w * 0.88f, w * 0.05f, w * 1.05f, w * 0.5f, w * 0.5f, w * 0.86f)
                close()
            }
            drawPath(path, white)
        }
        Part.SEEK -> {
            drawLine(white.copy(alpha = 0.5f), Offset(w * 0.04f, w * 0.5f), Offset(w * 0.96f, w * 0.5f), stroke.width, StrokeCap.Round)
            drawLine(white, Offset(w * 0.04f, w * 0.5f), Offset(w * 0.56f, w * 0.5f), stroke.width, StrokeCap.Round)
            drawCircle(white, w * 0.16f, Offset(w * 0.56f, w * 0.5f))
        }
        Part.LAYOUT -> {
            drawRoundRect(white, Offset(w * 0.06f, w * 0.08f), Size(w * 0.38f, w * 0.38f), CornerRadius(w * 0.08f))
            drawRoundRect(white, Offset(w * 0.56f, w * 0.08f), Size(w * 0.38f, w * 0.38f), CornerRadius(w * 0.08f), style = stroke)
            drawRoundRect(white, Offset(w * 0.06f, w * 0.56f), Size(w * 0.88f, w * 0.36f), CornerRadius(w * 0.08f))
        }
        Part.BUTTONS -> {
            drawCircle(white, w * 0.46f)
            drawPath(Path().apply { moveTo(w * 0.4f, w * 0.3f); lineTo(w * 0.72f, w * 0.5f); lineTo(w * 0.4f, w * 0.7f); close() }, Color.Black)
        }
        Part.CHIPS -> {
            // Two filter pills: the chosen one filled, the other outlined.
            drawRoundRect(white, Offset(0f, w * 0.3f), Size(w * 0.46f, w * 0.4f), CornerRadius(w * 0.2f))
            drawRoundRect(white, Offset(w * 0.56f, w * 0.3f), Size(w * 0.42f, w * 0.4f), CornerRadius(w * 0.2f), style = Stroke(width = w * 0.09f))
        }
    }
}

