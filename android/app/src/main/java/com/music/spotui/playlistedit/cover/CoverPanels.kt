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

package com.music.spotui.playlistedit.cover

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.delay

/** Identifies the panel for a selected layer, so switching layers animates between panels. */
private data class LayerKey(val id: Long)

/** The hint shown when no tool is open and nothing is selected. */
private object HintKey

/**
 * The area between the cover and the toolbar: the selected layer's options, the open tool's
 * choices, or a short hint.
 */
@Composable
internal fun ToolPanel(
    state: CoverEditorState,
    renderer: CoverRenderer,
    palette: List<Int>,
    artwork: List<String>,
    loadingArt: String?,
    onPickPhoto: (Long?) -> Unit,
    onArtwork: (String) -> Unit,
) {
    val selected = state.selected
    val key: Any = when {
        selected != null -> LayerKey(selected.id)
        state.tool != null && state.tool != CoverTool.TEXT -> state.tool!!
        else -> HintKey
    }
    val colors = remember(palette) { (CoverPresets.SWATCHES + palette).distinct() }
    AnimatedContent(
        targetState = key,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
        label = "cover-panel",
        modifier = Modifier.fillMaxSize(),
    ) { panel ->
        when (panel) {
            is LayerKey -> when (val layer = state.design.layer(panel.id)) {
                is TextLayer -> TextPanel(state, renderer, layer, colors)
                is ImageLayer -> PicturePanel(state, renderer, layer, onPickPhoto)
                is StickerLayer -> StickerOptions(state, renderer, layer, colors)
                is LabelLayer -> LabelOptions(state, renderer, layer, colors)
                null -> Box(Modifier.fillMaxSize())
            }
            CoverTool.BACKGROUND -> BackgroundPanel(state, renderer, palette)
            CoverTool.IMAGE -> ImagePanel(artwork, loadingArt, onPickPhoto, onArtwork)
            CoverTool.STICKERS -> StickerPanel(state, renderer)
            CoverTool.LABELS -> LabelPanel(state, renderer)
            else -> HintPanel()
        }
    }
}

// ── Shared pieces ────────────────────────────────────────────────────

@Composable
private fun PanelColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 2.dp, bottom = 12.dp),
        content = content,
    )
}

@Composable
private fun Heading(text: String) {
    Text(
        Lang.t(text),
        color = ZiroTextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 8.dp),
    )
}

@Composable
private fun ChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun Chip(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) ZiroTextPrimary else ZiroSurfaceRaised)
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(start = if (icon != null) 12.dp else 15.dp, end = 15.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = if (selected) AppBackground else ZiroTextPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = if (selected) AppBackground else ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun ColorRow(colors: List<Int>, selected: Int?, onPick: (Int) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(colors) { c ->
            val on = c == selected
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(c))
                    .border(if (on) 2.5.dp else 1.dp, if (on) ZiroTextPrimary else Color.White.copy(alpha = 0.2f), CircleShape)
                    .clickable { onPick(c) },
                contentAlignment = Alignment.Center,
            ) {
                if (on) Icon(Icons.Filled.Check, contentDescription = null, tint = Color(CoverColor.readableOn(c)), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        Lang.t(text),
        color = ZiroTextSecondary,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp),
    )
}

@Composable
private fun HintPanel() {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(Lang.t("Make it yours"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            Lang.t("Add text, pictures, stickers and labels with the tools below. Drag a layer to move it, pinch or use its corner handle to resize and turn it, and tap selected text to change it."),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
    }
}

// ── Background ───────────────────────────────────────────────────────

@Composable
private fun BackgroundPanel(state: CoverEditorState, renderer: CoverRenderer, palette: List<Int>) {
    val bg = state.design.background
    val pick: (CoverBackground) -> Unit = { next -> state.change { it.withBackground(next.copy(grain = bg.grain)) } }
    PanelColumn {
        if (palette.isNotEmpty()) {
            Heading("From this playlist")
            val fromArt = remember(palette) {
                CoverColor.backgroundsFrom(palette) + palette.map { CoverBackground(BackgroundKind.SOLID, listOf(it)) }
            }
            BackgroundRow(renderer, fromArt, bg, round = false, onPick = pick)
        }
        Heading("Gradients")
        BackgroundRow(renderer, CoverPresets.GRADIENTS, bg, round = false, onPick = pick)
        Heading("Colours")
        val solids = remember { CoverPresets.SOLIDS.map { CoverBackground(BackgroundKind.SOLID, listOf(it)) } }
        BackgroundRow(renderer, solids, bg, round = true, onPick = pick)
        Heading("Style")
        ChipRow {
            val shown = if (bg.colors.size <= 1) BackgroundKind.SOLID else bg.kind
            BackgroundKind.entries.forEach { kind ->
                Chip(Lang.t(kind.label), shown == kind) {
                    state.change { it.withBackground(CoverColor.restyle(bg, kind)) }
                }
            }
            if (shown == BackgroundKind.LINEAR) {
                Chip(Lang.t("Turn"), false, CoverIcons.Turn) {
                    state.change { it.copy(background = bg.copy(angle = (bg.angle + 45f) % 360f)) }
                }
            }
            Chip(Lang.t("Grain"), bg.grain) { state.change { it.copy(background = bg.copy(grain = !bg.grain)) } }
        }
    }
}

@Composable
private fun BackgroundRow(
    renderer: CoverRenderer,
    items: List<CoverBackground>,
    current: CoverBackground,
    round: Boolean,
    onPick: (CoverBackground) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(items) { item ->
            val on = item.copy(grain = current.grain) == current
            val shape = if (round) CircleShape else RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .size(if (round) 40.dp else 54.dp)
                    .clip(shape)
                    .clickable { onPick(item) }
                    .border(if (on) 2.5.dp else 1.dp, if (on) ZiroTextPrimary else Color.White.copy(alpha = 0.12f), shape),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas { renderer.drawBackground(it.nativeCanvas, size.width, item) }
                }
            }
        }
    }
}

// ── Pictures ─────────────────────────────────────────────────────────

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ImagePanel(
    artwork: List<String>,
    loadingArt: String?,
    onPickPhoto: (Long?) -> Unit,
    onArtwork: (String) -> Unit,
) {
    PanelColumn {
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(50))
                .background(ZiroTextPrimary)
                .clickable(enabled = loadingArt == null) { onPickPhoto(null) },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loadingArt == PHOTO_LOADING) {
                CircularProgressIndicator(color = AppBackground, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            } else {
                Icon(Icons.Filled.Add, contentDescription = null, tint = AppBackground, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(Lang.t("Choose a photo"), color = AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (artwork.isNotEmpty()) {
            Heading("From this playlist")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(artwork) { url ->
                    Box(
                        Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ZiroSurfaceRaised)
                            .clickable(enabled = loadingArt == null) { onArtwork(url) },
                        contentAlignment = Alignment.Center,
                    ) {
                        GlideImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
                        if (loadingArt == url) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)))
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
        Note("Placed pictures can be cut to a circle, an arch, a heart and more, or stretched across the whole cover.")
    }
}

@Composable
private fun PicturePanel(state: CoverEditorState, renderer: CoverRenderer, layer: ImageLayer, onPickPhoto: (Long?) -> Unit) {
    PanelColumn {
        Heading("Shape")
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(ImageShape.entries) { shape ->
                val on = layer.shape == shape
                val tint = if (on) ZiroTextPrimary else ZiroTextSecondary
                Column(
                    Modifier
                        .width(66.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (on) ZiroTextPrimary.copy(alpha = 0.16f) else ZiroSurfaceRaised)
                        .clickable { state.update(layer.copy(shape = shape)) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Canvas(Modifier.size(30.dp)) {
                        drawIntoCanvas { renderer.drawImageShapeIcon(it.nativeCanvas, size.width, size.height, shape, tint.toArgb()) }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(Lang.t(shape.label), color = tint, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
        Heading("Finish")
        ChipRow {
            Chip(Lang.t("Outline"), layer.outline) { state.update(layer.copy(outline = !layer.outline)) }
            Chip(Lang.t("Shadow"), layer.shadow) { state.update(layer.copy(shadow = !layer.shadow)) }
            Chip(Lang.t("Fill the cover"), false, CoverIcons.Fill) {
                val (w, h) = renderer.size(layer)
                val filled = layer.moved(LayerTransform(0.5f, 0.5f, CoverMath.fillScale(w, h), 0f))
                state.change { it.replace(filled).toBack(layer.id) }
            }
            Chip(Lang.t("Replace"), false, CoverIcons.Image) { onPickPhoto(layer.id) }
        }
    }
}

// ── Stickers ─────────────────────────────────────────────────────────

@Composable
private fun StickerPanel(state: CoverEditorState, renderer: CoverRenderer) {
    var shapes by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        ChipRow(Modifier.padding(top = 8.dp)) {
            Chip(Lang.t("Emoji"), !shapes) { shapes = false }
            Chip(Lang.t("Shapes"), shapes) { shapes = true }
        }
        fun spot() = state.design.freeSpot(CoverPresets.STICKER_SPOTS).let { (x, y) -> LayerTransform(x, y) }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(54.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (!shapes) {
                items(CoverPresets.EMOJI) { emoji ->
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { state.add(StickerLayer(id = state.design.nextId(), transform = spot(), emoji = emoji, size = 0.2f)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 28.sp)
                    }
                }
            } else {
                items(StickerShape.entries) { shape ->
                    Box(
                        Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                val color = CoverColor.readableOn(CoverColor.average(state.design.background))
                                state.add(StickerLayer(id = state.design.nextId(), transform = spot(), shape = shape, color = color, size = 0.24f))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        ShapeIcon(renderer, shape, ZiroTextPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShapeIcon(renderer: CoverRenderer, shape: StickerShape, color: Color) {
    Canvas(Modifier.size(30.dp)) {
        drawIntoCanvas {
            val native = it.nativeCanvas
            native.save()
            native.translate(size.width / 2f, size.height / 2f)
            renderer.drawShape(native, size.width, shape, color.toArgb(), 1f)
            native.restore()
        }
    }
}

@Composable
private fun StickerOptions(state: CoverEditorState, renderer: CoverRenderer, layer: StickerLayer, colors: List<Int>) {
    PanelColumn {
        if (layer.isEmoji) {
            Heading("Swap emoji")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(CoverPresets.EMOJI) { emoji ->
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (emoji == layer.emoji) ZiroTextPrimary.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { state.update(layer.copy(emoji = emoji)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 24.sp)
                    }
                }
            }
        } else {
            Heading("Colour")
            ColorRow(colors, layer.color) { state.update(layer.copy(color = it)) }
            Heading("Swap shape")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(StickerShape.entries) { shape ->
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (shape == layer.shape) ZiroTextPrimary.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { state.update(layer.copy(shape = shape)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        ShapeIcon(renderer, shape, if (shape == layer.shape) ZiroTextPrimary else ZiroTextSecondary)
                    }
                }
            }
        }
        Note("Pinch, or drag the round handle at the corner, to resize and turn it.")
    }
}

// ── Labels ───────────────────────────────────────────────────────────

@Composable
private fun LabelPanel(state: CoverEditorState, renderer: CoverRenderer) {
    val style = state.labelStyle
    val bg = state.design.background
    val color = CoverColor.readableOn(CoverColor.average(bg))
    fun place(text: String): LabelLayer {
        val (x, y) = state.design.freeSpot(CoverPresets.LABEL_SPOTS)
        return LabelLayer(id = state.design.nextId(), transform = LayerTransform(x, y), text = text, style = style, color = color)
    }
    Column(Modifier.fillMaxSize()) {
        StyleRow(renderer, style, Modifier.padding(top = 8.dp)) { state.labelStyle = it }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(116.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "own") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, ZiroTextSecondary.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .clickable { state.addTyped(place("")) }
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    // Two short lines fit the narrow grid cell where one long line would be cut.
                    Text(
                        Lang.t("Write your own"),
                        color = ZiroTextPrimary,
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            items(CoverPresets.CAPTIONS, key = { it }) { caption ->
                val text = Lang.t(caption)
                val preview = LabelLayer(id = 0L, text = text, style = style, color = color)
                Box(
                    Modifier
                        .height(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { state.add(place(text)) },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawIntoCanvas {
                            renderer.drawBackground(it.nativeCanvas, size.width, bg)
                            renderer.drawFitted(it.nativeCanvas, size.width, size.height, preview, emptyMap(), fill = 0.56f)
                        }
                    }
                }
            }
        }
    }
}

/** The label styles, each shown as a small sample. */
@Composable
private fun StyleRow(renderer: CoverRenderer, selected: LabelStyle, modifier: Modifier = Modifier, onPick: (LabelStyle) -> Unit) {
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(LabelStyle.entries) { s ->
            val on = s == selected
            val sample = LabelLayer(id = 0L, text = Lang.t(s.label), style = s, color = CoverPresets.WHITE)
            Box(
                Modifier
                    .size(width = 96.dp, height = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) ZiroTextPrimary.copy(alpha = 0.16f) else ZiroSurfaceRaised)
                    .border(if (on) 2.dp else 0.dp, if (on) ZiroTextPrimary else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable { onPick(s) },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas { renderer.drawFitted(it.nativeCanvas, size.width, size.height, sample, emptyMap(), fill = 0.5f) }
                }
            }
        }
    }
}

@Composable
private fun LabelOptions(state: CoverEditorState, renderer: CoverRenderer, layer: LabelLayer, colors: List<Int>) {
    PanelColumn {
        ChipRow(Modifier.padding(top = 10.dp)) {
            Chip(Lang.t("Edit text"), false, Icons.Filled.Edit) { state.editText(layer.id) }
        }
        Heading("Style")
        StyleRow(renderer, layer.style) {
            state.labelStyle = it
            state.update(layer.copy(style = it))
        }
        Heading("Colour")
        ColorRow(colors, layer.color) { state.update(layer.copy(color = it)) }
    }
}

// ── Text ─────────────────────────────────────────────────────────────

private fun alignIcon(align: CoverAlign): ImageVector = when (align) {
    CoverAlign.LEFT -> CoverIcons.AlignLeft
    CoverAlign.CENTER -> CoverIcons.AlignCenter
    CoverAlign.RIGHT -> CoverIcons.AlignRight
}

private fun alignLabel(align: CoverAlign): String = when (align) {
    CoverAlign.LEFT -> "Left"
    CoverAlign.CENTER -> "Centre"
    CoverAlign.RIGHT -> "Right"
}

private fun nextAlign(align: CoverAlign): CoverAlign = CoverAlign.entries[(align.ordinal + 1) % CoverAlign.entries.size]

@Composable
private fun TextPanel(state: CoverEditorState, renderer: CoverRenderer, layer: TextLayer, colors: List<Int>) {
    PanelColumn {
        ChipRow(Modifier.padding(top = 10.dp)) {
            Chip(Lang.t("Edit text"), false, Icons.Filled.Edit) { state.editText(layer.id) }
            Chip(Lang.t(alignLabel(layer.align)), false, alignIcon(layer.align)) { state.update(layer.copy(align = nextAlign(layer.align))) }
            Chip(Lang.t("Shadow"), layer.shadow) { state.update(layer.copy(shadow = !layer.shadow)) }
            Chip(Lang.t("Box"), layer.boxed) { state.update(layer.copy(boxed = !layer.boxed)) }
        }
        Heading("Font")
        FontRow(renderer, layer.font) { font -> state.update(renderer.shrinkToFit(layer.copy(font = font))) }
        Heading("Colour")
        ColorRow(colors, layer.color) { state.update(layer.copy(color = it)) }
    }
}

@Composable
private fun FontRow(renderer: CoverRenderer, selected: CoverFont, onPick: (CoverFont) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(CoverFont.entries) { font ->
            val on = font == selected
            val family = remember(font) { FontFamily(renderer.typeface(font)) }
            Column(
                Modifier
                    .width(68.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) ZiroTextPrimary.copy(alpha = 0.16f).compositeOver(ZiroSurfaceRaised) else ZiroSurfaceRaised)
                    .border(if (on) 2.dp else 0.dp, if (on) ZiroTextPrimary else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable { onPick(font) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Aa", fontFamily = family, color = ZiroTextPrimary, fontSize = 20.sp, maxLines = 1)
                Text(Lang.t(font.label), color = ZiroTextSecondary, fontSize = 10.sp, maxLines = 1)
            }
        }
    }
}

/**
 * The typing overlay for a text or label layer: the text in its own font and colour over a dark
 * screen, with fonts and colours along the bottom. A tap outside the text, Done or Back closes it.
 */
@Composable
internal fun TextOverlay(state: CoverEditorState, renderer: CoverRenderer, palette: List<Int>) {
    val edit = state.textEdit ?: return
    val layer = state.design.layer(edit.id)
    if (layer !is TextLayer && layer !is LabelLayer) {
        LaunchedEffect(edit) { state.textEdit = null }
        return
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val start = when (layer) {
        is TextLayer -> layer.text
        is LabelLayer -> layer.text
        else -> ""
    }
    var value by remember(edit.id) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    val colors = remember(palette) { (CoverPresets.SWATCHES + palette).distinct() }
    LaunchedEffect(edit.id) {
        delay(60)
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }

    fun done() {
        keyboard?.hide()
        state.finishText(renderer::shrinkToFit)
    }

    fun set(update: (CoverLayer) -> CoverLayer) {
        val current = state.design.layer(edit.id) ?: return
        state.preview(state.design.replace(update(current)))
    }

    val textLayer = layer as? TextLayer
    val labelLayer = layer as? LabelLayer
    val color = textLayer?.color ?: labelLayer?.color ?: CoverPresets.WHITE
    val font = textLayer?.font ?: renderer.labelFont(labelLayer?.style ?: LabelStyle.PILL)
    val family = remember(font) { FontFamily(renderer.typeface(font)) }
    val boxed = textLayer?.boxed == true
    val darkInk = !boxed && CoverColor.luminance(color) < 0.1
    val shownColor = if (boxed) CoverColor.readableOn(color) else color

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.9f))
            .clickable(interactionSource = null, indication = null) { done() },
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (textLayer != null) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip(Lang.t(alignLabel(textLayer.align)), false, alignIcon(textLayer.align)) {
                            set { (it as TextLayer).copy(align = nextAlign(it.align)) }
                        }
                        Chip(Lang.t("Shadow"), textLayer.shadow) { set { (it as TextLayer).copy(shadow = !it.shadow) } }
                        Chip(Lang.t("Box"), textLayer.boxed) { set { (it as TextLayer).copy(boxed = !it.boxed) } }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ZiroTextPrimary)
                        .clickable { done() }
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Text(Lang.t("Done"), color = AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                val align = when (textLayer?.align) {
                    CoverAlign.LEFT -> TextAlign.Left
                    CoverAlign.RIGHT -> TextAlign.Right
                    else -> TextAlign.Center
                }
                BasicTextField(
                    value = value,
                    onValueChange = { next ->
                        val limit = if (labelLayer != null) 32 else 140
                        if (next.text.length <= limit) {
                            value = next
                            set { current ->
                                when (current) {
                                    is TextLayer -> current.copy(text = next.text)
                                    is LabelLayer -> current.copy(text = next.text.replace('\n', ' '))
                                    else -> current
                                }
                            }
                        }
                    },
                    singleLine = labelLayer != null,
                    cursorBrush = SolidColor(if (boxed || darkInk) Color(shownColor) else Color.White),
                    textStyle = TextStyle(
                        color = Color(shownColor),
                        fontFamily = family,
                        fontSize = if (labelLayer != null) 26.sp else 32.sp,
                        lineHeight = if (labelLayer != null) 32.sp else 38.sp,
                        textAlign = align,
                        shadow = if (textLayer?.shadow == true && !boxed) Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 4f), 10f) else null,
                    ),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = if (labelLayer != null) ImeAction.Done else ImeAction.Default,
                    ),
                    keyboardActions = KeyboardActions(onDone = { done() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    when {
                                        boxed -> Color(color)
                                        darkInk -> Color.White.copy(alpha = 0.86f)
                                        else -> Color.Transparent
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (value.text.isEmpty()) {
                                Text(
                                    Lang.t(if (labelLayer != null) "Write a label" else "Type something"),
                                    color = Color(shownColor).copy(alpha = 0.45f),
                                    fontFamily = family,
                                    fontSize = if (labelLayer != null) 26.sp else 32.sp,
                                    textAlign = align,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            inner()
                        }
                    },
                )
            }
            if (textLayer != null) {
                FontRow(renderer, textLayer.font) { picked -> set { (it as TextLayer).copy(font = picked) } }
                Spacer(Modifier.height(12.dp))
            }
            ColorRow(colors, color) { picked ->
                set { current ->
                    when (current) {
                        is TextLayer -> current.copy(color = picked)
                        is LabelLayer -> current.copy(color = picked)
                        else -> current
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
