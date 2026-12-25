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

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppFont
import com.music.spotui.ui.theme.AppFonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The first panel of the Customize editor and the pieces every panel is built from.
 */

/**
 * The first panel: premade designs, colours and fonts, one tap each, then the parts of the page
 * above and of the whole app, and Start over.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StartPanel(editor: Editor) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 2.dp, bottom = 18.dp)) {
        Section(editor, "Designs", "See all", { editor.select(Part.DESIGNS) })
        DesignRow(editor, expanded = false)
        Section(editor, "Colours", "See all", { editor.select(Part.COLOURS) })
        val colours = rememberPalettes(context, editor.ui.revision, all = false)
        ChoiceRow(listOf(null) + colours.items, initial = colours.items.indexOfFirst { it.second == colours.current } + 1) { item ->
            if (item == null) {
                PickTile(selected = colours.own) { editor.select(Part.COLOURS) }
            } else {
                PaletteTile(Lang.t(item.first), item.second, item.second == colours.current) { editor.colours(item.first, item.second) }
            }
        }
        Section(editor, "Font", "See all", { editor.select(Part.FONT) })
        FontRow(editor, titles = false, expanded = false)
        Section(editor, editor.ui.page.title)
        PartChips(editor, editor.ui.page.parts)
        Section(editor, "Everywhere")
        PartChips(editor, listOf(Part.SHAPES, Part.DECOR))
        Spacer(Modifier.height(16.dp))
        KitGroup { DangerRow(Lang.t("Start over")) { editor.resetAll() } }
    }
}

/** The parts in [parts] as chips that open their panels. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartChips(editor: Editor, parts: List<Part>) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        parts.forEach { part -> PartChip(part) { editor.select(part) } }
    }
}

/** A part of the app as a pill with a small picture. */
@Composable
private fun PartChip(part: Part, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .height(40.dp)
            .graphicsLayer { val k = if (pressed) 0.95f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(50))
            .background(Kit.Raised)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 13.dp, end = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(16.dp)) { drawPartIcon(part) }
        KitText(Lang.t(part.title), 13.5.sp, weight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
    }
}

// ---------------------------------------------------------------------------------------------
// Designs
// ---------------------------------------------------------------------------------------------

/** The premade designs as small pictures of the app; with [expanded] all of them on several lines. */
@Composable
internal fun DesignRow(editor: Editor, expanded: Boolean) {
    val context = LocalContext.current
    val revision = editor.ui.revision
    val chosen = remember(revision) { Appearance.capture(context).let { now -> Design.ALL.indexOfFirst { it.inUse(now) } } }
    ChoiceRow(Design.ALL.indices.toList(), expanded = expanded, initial = chosen.coerceAtLeast(0), side = 78.dp) { i ->
        DesignTile(Design.ALL[i], i == chosen) { editor.design(Design.ALL[i]) }
    }
}

/** A design as a small phone: its glow, title font, covers, bars and falling effect. */
@Composable
private fun DesignTile(design: Design, selected: Boolean, onClick: () -> Unit) {
    val p = remember(design) { ThemeStore.palette(design.palette) }
    ChoiceTile(Lang.t(design.name), selected, onClick, width = 78.dp, height = 132.dp, corner = 14.dp, fill = Color(p[0])) {
        Canvas(Modifier.fillMaxSize()) { drawDesign(design, p) }
        if (design.vibes.falling || design.vibes.decor != Decor.NONE && design.vibes.decor != Decor.SEASONAL) {
            VibeScene(
                particles = design.vibes.particles,
                amount = 0.6f,
                decor = if (design.vibes.decor == Decor.SEASONAL) Decor.NONE else design.vibes.decor,
                playing = false,
                animate = selected,
                seed = design.name.hashCode().toLong(),
                accent = Color(p[6]),
                highlight = Color(p[8]),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            "Aa",
            color = Color(p[4]),
            fontSize = 15.sp,
            fontFamily = remember(design) { AppFonts.family(AppFonts.font(design.fonts.titles.ifEmpty { design.fonts.text })) },
            fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 5.dp),
        )
    }
}

private fun DrawScope.drawDesign(design: Design, p: IntArray) {
    val w = size.width
    val look = design.look
    val corners = if (look.classic()) 1f else look.f(Looks.CORNERS)
    val background = Color(p[0])
    if (design.glow != HomeGlow.DARK) {
        val stops = HomeGlow.stopColors(design.glow, p[0])
        drawRect(Brush.verticalGradient(0f to Color(stops[0]), 0.3f to Color(stops[1]), 0.72f to background))
    }
    // A chosen chip and two others.
    val chip = w * 0.085f
    for (i in 0 until 3) {
        drawRoundRect(if (i == 0) Color(p[6]) else Color(p[2]), Offset(w * (0.09f + i * 0.27f), w * 0.36f), Size(w * 0.22f, chip), CornerRadius(chip / 2))
    }
    // Four covers in the design's shape.
    val covers = listOf(lerp(Color(p[6]), Color(p[8]), 0.15f), lerp(Color(p[6]), Color(p[8]), 0.75f), Color(p[8]), lerp(Color(p[6]), background, 0.45f))
    val side = w * 0.37f
    val outline = design.pages.libraryCovers.sample(7f * corners).createOutline(Size(side, side), layoutDirection, this)
    covers.forEachIndexed { i, colour ->
        translate(w * (0.09f + (i % 2) * 0.45f), w * (0.53f + (i / 2) * 0.44f)) { drawOutline(outline, Brush.verticalGradient(listOf(colour, lerp(colour, Color.Black, 0.35f)), endY = side)) }
    }
    drawBars(look, p, nav = true, mini = true, song = SampleSong, page = false)
}

// ---------------------------------------------------------------------------------------------
// Fonts
// ---------------------------------------------------------------------------------------------

/**
 * The fonts as "Aa" tiles, ending in a tile that adds a font file. With [titles] the row sets the
 * font of headings, and starts with one that follows the text.
 */
@Composable
internal fun FontRow(editor: Editor, titles: Boolean, expanded: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { AppFonts.unpackAll(context) } }
    val choice = AppFonts.choice
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val font = withContext(Dispatchers.IO) { AppFonts.add(context, uri) }
            if (font == null) {
                editor.ui.notice = Lang.t("Not a font file")
            } else {
                editor.change { AppFonts.save(context, if (titles) AppFonts.choice.copy(titles = font.id) else AppFonts.choice.copy(text = font.id)) }
            }
        }
    }
    val fonts: List<AppFont> = AppFonts.added.reversed() + AppFonts.BUILT_IN
    // The first entry of the headings row is "same as the text", and the last of each row adds a font.
    val items: List<String> = (if (titles) listOf(SAME) else emptyList()) + fonts.map { it.id } + ADD
    val chosen = if (titles) choice.titles.ifEmpty { SAME } else choice.text
    ChoiceRow(items, expanded = expanded, initial = items.indexOf(chosen).coerceAtLeast(0)) { id ->
        when (id) {
            ADD -> ChoiceTile(Lang.t("Add"), false, onClick = {
                runCatching { picker.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream", "application/vnd.ms-opentype")) }
                    .onFailure { editor.ui.notice = Lang.t("Could not open the file picker") }
            }, height = 62.dp) { Canvas(Modifier.size(22.dp)) { drawPlus(Kit.Text) } }
            else -> {
                val font = AppFonts.font(if (id == SAME) choice.text else id)
                val family = remember(font.id) { AppFonts.family(font) }
                ChoiceTile(if (id == SAME) Lang.t("Same") else font.name, id == chosen, onClick = {
                    editor.change {
                        AppFonts.save(context, if (titles) AppFonts.choice.copy(titles = if (id == SAME) "" else id) else AppFonts.choice.copy(text = id))
                    }
                }, height = 62.dp) {
                    Text("Aa", color = if (id == SAME) Kit.Muted else Kit.Text, fontSize = (24f * font.fit).sp, fontFamily = family, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private const val SAME = "="
private const val ADD = "+"

/** The Font panel: text, titles and size. */
@Composable
internal fun FontChoices(editor: Editor) {
    val context = LocalContext.current
    val choice = AppFonts.choice
    Section(editor, "Text")
    FontRow(editor, titles = false, expanded = false)
    Section(editor, "Titles")
    FontRow(editor, titles = true, expanded = false)
    Section(editor, "Size")
    val span = AppFonts.LARGEST - AppFonts.SMALLEST
    var dragging by remember { mutableStateOf<Float?>(null) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        KitText("A", 13.sp, color = Kit.Muted, weight = FontWeight.Bold)
        Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            KitSliderTrack(
                fraction = dragging ?: ((choice.size - AppFonts.SMALLEST) / span),
                height = 40.dp,
                label = Lang.t("Size"),
                stateText = "${Math.round(choice.size * 100)}%",
                onFraction = { dragging = it },
                onFinish = {
                    val at = dragging
                    dragging = null
                    // The phone's own size is easy to hit again.
                    if (at != null) editor.change {
                        val size = AppFonts.SMALLEST + at * span
                        AppFonts.save(context, choice.copy(size = if (kotlin.math.abs(size - 1f) < 0.025f) 1f else size))
                    }
                },
            )
        }
        KitText("A", 22.sp, weight = FontWeight.Bold)
    }
    val added = listOf(choice.text, choice.titles).map { AppFonts.font(it) }.filter { it.added }.distinct()
    if (added.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        KitGroup {
            added.forEachIndexed { i, font ->
                if (i > 0) RowDivider()
                DangerRow(Lang.format("Remove {}", font.name)) {
                    editor.forget(font)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pieces shared by the panels
// ---------------------------------------------------------------------------------------------

/**
 * A heading above a row of choices, named by its English [title]. A search result for the heading
 * scrolls it into view and lights it for a moment.
 */
@Composable
internal fun Section(editor: Editor, title: String, action: String? = null, onAction: () -> Unit = {}) {
    Box(Modifier.revealed(editor, title)) {
        SectionHeader(Lang.t(title), action?.let { Lang.t(it) }, onAction)
    }
}

/** Scrolls this element into view and lights it when a search result asks for [title]. */
@Composable
internal fun Modifier.revealed(editor: Editor, title: String): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var lit by remember { mutableStateOf(false) }
    val glow by animateFloatAsState(if (lit) 1f else 0f, tween(if (lit) 160 else 600), label = "Reveal")
    LaunchedEffect(editor.ui.reveal) {
        if (editor.ui.reveal != title) return@LaunchedEffect
        delay(280)
        // Room for the choices under the heading as well.
        requester.bringIntoView(Rect(0f, 0f, 1f, REVEAL_PX))
        lit = true
        delay(900)
        lit = false
        if (editor.ui.reveal == title) editor.ui.reveal = null
    }
    return this
        .bringIntoViewRequester(requester)
        .drawBehind { if (glow > 0f) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Kit.Accent.copy(alpha = 0.28f * glow)))) }
}

private const val REVEAL_PX = 520f

/** A heading that shows and hides [content] below it, for settings most people never need. */
@Composable
internal fun Fold(editor: Editor, key: String, title: String, content: @Composable () -> Unit) {
    val open = editor.ui.expanded[key] == true
    val turn by animateFloatAsState(if (open) 90f else 0f, tween(180), label = "Fold")
    Row(
        Modifier
            .revealed(editor, "$key/$title")
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                editor.ui.expanded[key] = !open
            }
            .padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitText(Lang.t(title), 15.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        Canvas(Modifier.size(13.dp).graphicsLayer { rotationZ = if (rtl) -turn else turn }) { drawChevron(Kit.Muted, right = true) }
    }
    if (open) content()
}

/** The top of a part's panel: a back button and the part's name. */
@Composable
internal fun PanelHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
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
        KitText(title, 18.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 12.dp))
    }
}

/** Colours saved with the colour editor of earlier versions, as names and palettes. */
internal fun savedColours(context: Context): List<Pair<String, String>> {
    val list = ThemeStore.saved(context)
    return (0 until list.length()).mapNotNull { i ->
        val item = list.optJSONObject(i) ?: return@mapNotNull null
        val colours = item.optString("colors").takeIf { runCatching { ThemeStore.palette(it) }.isSuccess } ?: return@mapNotNull null
        item.optString("name").ifBlank { "Saved" } to colours
    }
}
