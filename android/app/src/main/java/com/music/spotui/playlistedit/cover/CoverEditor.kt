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

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import com.music.spotui.ui.window.insideWindow
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A design and the pictures it uses, kept so the editor can reopen where the listener left it. */
class CoverSession(val design: CoverDesign, val assets: Map<String, Bitmap>)

/** What the editor's Save returns: the JPEG to upload, a preview bitmap and the session behind it. */
class CoverResult(val jpeg: ByteArray, val preview: Bitmap, val session: CoverSession)

/** The tools on the editor's bottom bar. */
internal enum class CoverTool(val label: String) {
    LABELS("Labels"),
    TEXT("Text"),
    IMAGE("Image"),
    BACKGROUND("Background"),
    STICKERS("Stickers"),
}

/** A text or label layer open in the typing overlay. [base] is the design before the edit began. */
internal data class TextEdit(val id: Long, val base: CoverDesign)

/** The tool that adds and edits layers like [layer]. */
internal fun toolOf(layer: CoverLayer): CoverTool = when (layer) {
    is TextLayer -> CoverTool.TEXT
    is ImageLayer -> CoverTool.IMAGE
    is StickerLayer -> CoverTool.STICKERS
    is LabelLayer -> CoverTool.LABELS
}

/**
 * Everything the cover editor shows: the design, the selected layer, the open tool and the undo
 * history. Changes made through [change] are one undo step each; gestures and typing show their
 * progress through [preview] and become one step when they end through [commit].
 */
@Stable
internal class CoverEditorState(start: CoverDesign, assets: Map<String, Bitmap>) {
    private val initial = start
    private val history = CoverHistory<CoverDesign>()
    private var steps by mutableIntStateOf(0)

    /** The design on the cover. */
    var design by mutableStateOf(start)
        private set

    /** The pictures the design's image layers use, by asset name. */
    val assets = mutableStateMapOf<String, Bitmap>().apply { putAll(assets) }

    /** The selected layer's id, or null. */
    var selectedId by mutableStateOf<Long?>(null)

    /** The tool whose panel is open, or null. */
    var tool by mutableStateOf<CoverTool?>(null)

    /** The layer being typed, or null. */
    var textEdit by mutableStateOf<TextEdit?>(null)

    /** Whether the vertical centre guide is shown. */
    var guideX by mutableStateOf(false)

    /** Whether the horizontal centre guide is shown. */
    var guideY by mutableStateOf(false)

    /** The angle shown while a layer is turned, or null. */
    var angle by mutableStateOf<Float?>(null)

    /** The style used for labels added from the Labels tool. */
    var labelStyle by mutableStateOf(LabelStyle.PILL)

    val canUndo: Boolean get() = steps >= 0 && history.canUndo
    val canRedo: Boolean get() = steps >= 0 && history.canRedo

    /** Whether the design differs from the one the editor opened with. */
    val changed: Boolean get() = design != initial

    /** The selected layer, or null. */
    val selected: CoverLayer? get() = design.layer(selectedId)

    /** Applies [block] to the design as one undo step. */
    fun change(block: (CoverDesign) -> CoverDesign) {
        val before = design
        val after = block(before)
        if (after == before) return
        history.record(before)
        steps++
        design = after
    }

    /** Shows [next] without recording a step, for changes still in progress. */
    fun preview(next: CoverDesign) {
        design = next
    }

    /** Records one step from [base] to the current design, if they differ. */
    fun commit(base: CoverDesign) {
        if (design == base) return
        history.record(base)
        steps++
    }

    fun undo() {
        history.undo(design)?.let {
            design = it
            steps++
            settle()
        }
    }

    fun redo() {
        history.redo(design)?.let {
            design = it
            steps++
            settle()
        }
    }

    private fun settle() {
        textEdit = null
        if (design.layer(selectedId) == null) selectedId = null
    }

    /** Selects the layer [id] and opens its tool. */
    fun select(id: Long?) {
        selectedId = id
        design.layer(id)?.let { tool = toolOf(it) }
    }

    /** Adds [layer] on top as one step and selects it. */
    fun add(layer: CoverLayer) {
        change { it.add(layer) }
        select(layer.id)
    }

    /** Replaces the layer of the same id as one step. */
    fun update(layer: CoverLayer) = change { it.replace(layer) }

    /**
     * Adds [layer] and opens the typing overlay for it. The addition and the typing become one undo
     * step when the overlay closes, and a layer left without text is removed again.
     */
    fun addTyped(layer: CoverLayer) {
        val base = design
        preview(design.add(layer))
        select(layer.id)
        textEdit = TextEdit(layer.id, base)
    }

    /** Adds an empty text layer in a free spot and opens the typing overlay for it. */
    fun addText() {
        val readable = CoverColor.readableOn(CoverColor.average(design.background))
        val (x, y) = design.freeSpot(CoverPresets.TEXT_SPOTS)
        addTyped(TextLayer(id = design.nextId(), transform = LayerTransform(x, y), text = "", color = readable, size = 0.085f, width = 0.8f))
    }

    /** Opens the typing overlay for the text or label layer [id]. */
    fun editText(id: Long) {
        val layer = design.layer(id)
        if (layer is TextLayer || layer is LabelLayer) textEdit = TextEdit(id, design)
    }

    /**
     * Closes the typing overlay. A layer left without text is removed; [fit] may shrink a text
     * layer whose words no longer fit its width.
     */
    fun finishText(fit: (TextLayer) -> TextLayer = { it }) {
        val edit = textEdit ?: return
        when (val layer = design.layer(edit.id)) {
            is TextLayer -> if (layer.text.isBlank()) dropTyped(edit.id) else preview(design.replace(fit(layer.copy(text = layer.text.trimEnd()))))
            is LabelLayer -> if (layer.text.isBlank()) dropTyped(edit.id) else preview(design.replace(layer.copy(text = layer.text.trim())))
            else -> Unit
        }
        commit(edit.base)
        textEdit = null
    }

    private fun dropTyped(id: Long) {
        preview(design.remove(id))
        if (selectedId == id) selectedId = null
    }

    /** Removes the selected layer as one step. */
    fun deleteSelected() {
        val id = selectedId ?: return
        change { it.remove(id) }
        selectedId = null
    }

    /** Copies the selected layer as one step and selects the copy. */
    fun duplicateSelected() {
        val id = selectedId ?: return
        val (next, newId) = design.duplicate(id) ?: return
        change { next }
        selectedId = newId
    }
}

/**
 * The full-screen cover art editor. [title] is the playlist's name, used as the starting text;
 * [coverUrl] and [artwork] are the playlist's current cover and its songs' artwork, offered as
 * colours and pictures. [resume] reopens an earlier design. Save renders the cover at the upload
 * size and passes it to [onSave], which returns whether the editor may close.
 */
@Composable
fun CoverEditor(
    title: String,
    coverUrl: String,
    artwork: List<String>,
    resume: CoverSession?,
    onCancel: () -> Unit,
    onSave: suspend (CoverResult) -> Boolean,
) {
    // The design being edited is kept in memory only.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "cover designer")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val renderer = remember { CoverRenderer(context) }
    val state = remember {
        CoverEditorState(resume?.design ?: renderer.fitTitles(CoverPresets.starter(title)), resume?.assets.orEmpty())
    }
    var palette by remember { mutableStateOf<List<Int>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var loadingArt by remember { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf<Long?>(null) }
    var photoCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        palette = CoverArt.colors(context, listOf(coverUrl) + artwork)
    }

    fun place(bitmap: Bitmap, key: String) {
        state.assets[key] = bitmap
        val aspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        val target = replacing?.let { state.design.layer(it) as? ImageLayer }
        replacing = null
        if (target != null) {
            state.update(target.copy(asset = key, aspect = aspect))
        } else {
            state.add(ImageLayer(id = state.design.nextId(), asset = key, aspect = aspect))
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            replacing = null
            return@rememberLauncherForActivityResult
        }
        loadingArt = PHOTO_LOADING
        scope.launch {
            val bitmap = CoverArt.photo(context, uri)
            loadingArt = null
            if (bitmap == null) {
                replacing = null
                AppNotice.error(Lang.t("Couldn't read that picture"))
            } else {
                photoCount++
                place(bitmap, "photo-$photoCount-${System.nanoTime()}")
            }
        }
    }

    fun pickPhoto(replace: Long? = null) {
        replacing = replace
        runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { AppNotice.error(Lang.t("No photo picker available")) }
    }

    fun addArtwork(url: String) {
        if (loadingArt != null) return
        loadingArt = url
        scope.launch {
            val key = "art-${url.hashCode()}"
            val bitmap = state.assets[key] ?: CoverArt.remote(context, url)
            loadingArt = null
            if (bitmap == null) AppNotice.error(Lang.t("Couldn't load that artwork")) else place(bitmap, key)
        }
    }

    fun back() {
        when {
            saving -> Unit
            state.textEdit != null -> state.finishText(renderer::shrinkToFit)
            state.changed -> confirmDiscard = true
            else -> onCancel()
        }
    }

    fun save() {
        if (saving) return
        state.finishText(renderer::shrinkToFit)
        saving = true
        val design = state.design
        val assets = state.assets.toMap()
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    // The export draws with its own renderer, so the screen's caches are not shared across threads.
                    val bitmap = CoverRenderer(context).render(design, assets, PlaylistEditLogic.COVER_SIZE)
                    CoverResult(PlaylistEdit.encodeCover(bitmap), bitmap, CoverSession(design, assets))
                }.getOrNull()
            }
            if (result == null) {
                saving = false
                AppNotice.error(Lang.t("Couldn't make the cover"))
                return@launch
            }
            val closed = onSave(result)
            if (!closed) saving = false
        }
    }

    Dialog(
        onDismissRequest = { back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        CoverWindow()
        CoversWindowsBelow()
        Box(Modifier.fillMaxSize().background(AppBackground)) {
            Column(Modifier.fillMaxSize().insideWindow().statusBarsPadding().navigationBarsPadding()) {
                TopBar(saving = saving, onCancel = { back() }, onSave = { save() })
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val side = min(maxWidth - 32.dp, maxHeight - ACTION_ROW - MIN_PANEL).coerceAtLeast(180.dp)
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(4.dp))
                        CoverCanvas(state, renderer, side)
                        ActionRow(state)
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            ToolPanel(
                                state = state,
                                renderer = renderer,
                                palette = palette,
                                artwork = (listOf(coverUrl) + artwork).filter { it.isNotBlank() }.distinct().take(12),
                                loadingArt = loadingArt,
                                onPickPhoto = { pickPhoto(it) },
                                onArtwork = { addArtwork(it) },
                            )
                        }
                    }
                }
                ToolBar(state)
            }
            if (state.textEdit != null) TextOverlay(state, renderer, palette)
            if (saving) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable(interactionSource = null, indication = null) {},
                )
            }
        }
        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                containerColor = ZiroSurfaceRaised,
                title = {
                    Text(
                        Lang.t(if (resume == null) "Discard this cover?" else "Discard your changes?"),
                        color = ZiroTextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    // A design opened again keeps the version saved before; only the new changes go.
                    Text(
                        Lang.t(if (resume == null) "The design you made will be lost." else "The cover keeps the design you saved before."),
                        color = ZiroTextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDiscard = false
                        onCancel()
                    }) { Text(Lang.t("Discard"), color = ZiroRed, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDiscard = false }) {
                        Text(Lang.t("Keep editing"), color = ZiroTextPrimary)
                    }
                },
            )
        }
    }
}

/** The marker for a photo being decoded, shown on the Choose photo button. */
internal const val PHOTO_LOADING = "photo"

private val ACTION_ROW = 52.dp
private val MIN_PANEL = 156.dp

/** Makes the editor's dialog window fill the screen without a dim, resizing for the keyboard. */
@Composable
private fun CoverWindow() {
    DialogNavigationButtonsOver(AppBackground)
    val view = LocalView.current
    LaunchedEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.let { window ->
            window.setDimAmount(0f)
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }
}

@Composable
private fun TopBar(saving: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(enabled = !saving, onClick = onCancel) {
            Text(Lang.t("Cancel"), color = ZiroTextPrimary, fontSize = 16.sp)
        }
        Text(
            Lang.t("Cover art"),
            color = ZiroTextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.heightIn(min = 40.dp).width(76.dp), contentAlignment = Alignment.Center) {
            if (saving) {
                CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            } else {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ZiroTextPrimary)
                        .clickable(onClick = onSave)
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    Text(Lang.t("Save"), color = AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * The cover itself, with the selection frame, its corner handle and the centre guides. Touches
 * select, move, pinch and turn layers; a tap on the selected text opens it for typing.
 */
@Composable
private fun CoverCanvas(state: CoverEditorState, renderer: CoverRenderer, side: Dp) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val sidePx = with(density) { side.toPx() }
    val minTouch = with(density) { 44.dp.toPx() } / sidePx
    val snapDistance = with(density) { 9.dp.toPx() } / sidePx
    val framePad = with(density) { 7.dp.toPx() } / sidePx
    val handleReach = with(density) { 26.dp.toPx() }
    val handleMargin = with(density) { 13.dp.toPx() } / sidePx

    Box(
        Modifier
            .size(side)
            .pointerInput(sidePx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (state.textEdit != null) return@awaitEachGesture
                    val start = down.position
                    val fx = start.x / sidePx
                    val fy = start.y / sidePx
                    val base = state.design
                    val selected = state.selected

                    // A touch on the corner handle scales and turns the selected layer around its centre.
                    if (selected != null) {
                        val (w, h) = renderer.size(selected)
                        val (hx, hy) = CoverMath.handlePoint(selected.transform, w, h, framePad, handleMargin)
                        if (hypot(hx * sidePx - start.x, hy * sidePx - start.y) <= handleReach) {
                            val from = selected.transform
                            var moved = false
                            var wasSnapped = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val pos = change.position
                                if (!moved && (pos - start).getDistance() > touchSlop / 2f) moved = true
                                if (moved) {
                                    val raw = CoverMath.handle(from, fx, fy, pos.x / sidePx, pos.y / sidePx)
                                    val snap = CoverMath.snap(raw, threshold = -1f)
                                    val layer = state.design.layer(selected.id) ?: break
                                    state.preview(state.design.replace(layer.moved(snap.transform)))
                                    state.angle = snap.transform.rotation
                                    if (snap.angle && !wasSnapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    wasSnapped = snap.angle
                                    change.consume()
                                }
                            }
                            state.angle = null
                            if (moved) state.commit(base)
                            return@awaitEachGesture
                        }
                    }

                    val hit = CoverMath.topmost(state.design.layers, renderer::size, fx, fy, minTouch)
                    val target = hit ?: selected?.id
                    var raw = state.design.layer(target)?.transform
                    var dragging = false
                    var twoFingers = false
                    var zoomTotal = 1f
                    var turnTotal = 0f
                    var panTotal = Offset.Zero
                    var snappedX = false
                    var snappedY = false
                    var snappedAngle = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) break
                        if (event.changes.count { it.pressed } > 1) twoFingers = true
                        val zoom = event.calculateZoom()
                        val turn = event.calculateRotation()
                        val pan = event.calculatePan()
                        if (!dragging) {
                            zoomTotal *= zoom
                            turnTotal += turn
                            panTotal += pan
                            val span = event.calculateCentroidSize(useCurrent = false)
                            val zoomMotion = abs(1 - zoomTotal) * span
                            val turnMotion = abs(turnTotal * PI.toFloat() * span / 180f)
                            if (zoomMotion > touchSlop || turnMotion > touchSlop || panTotal.getDistance() > touchSlop) {
                                dragging = true
                                if (target != null && target != state.selectedId) state.select(target)
                            }
                        }
                        val current = raw
                        if (dragging && target != null && current != null) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid != Offset.Unspecified) {
                                val next = CoverMath.gesture(current, centroid.x / sidePx, centroid.y / sidePx, pan.x / sidePx, pan.y / sidePx, zoom, turn)
                                raw = next
                                val snap = CoverMath.snap(next, snapDistance, if (twoFingers) CoverMath.ANGLE_SNAP else 0f)
                                val layer = state.design.layer(target) ?: break
                                state.preview(state.design.replace(layer.moved(snap.transform)))
                                val newlySnapped = (snap.centreX && !snappedX) || (snap.centreY && !snappedY) ||
                                    (twoFingers && snap.angle && !snappedAngle && abs(snap.transform.rotation) < 0.01f)
                                if (newlySnapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                snappedX = snap.centreX
                                snappedY = snap.centreY
                                snappedAngle = snap.angle
                                state.guideX = snap.centreX
                                state.guideY = snap.centreY
                                state.angle = if (twoFingers) snap.transform.rotation else null
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    state.guideX = false
                    state.guideY = false
                    state.angle = null
                    if (dragging) {
                        if (target != null) state.commit(base)
                    } else {
                        when {
                            hit == null -> state.selectedId = null
                            hit == state.selectedId -> state.editText(hit)
                            else -> state.select(hit)
                        }
                    }
                }
            },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .shadow(16.dp, RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp)),
        ) {
            val design = state.design
            val assets = state.assets
            drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, design, assets) }
        }
        // The frame is cut at the cover's edge, so it never covers the buttons below the cover.
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val px = size.width
            val halo = Color.Black.copy(alpha = 0.32f)
            if (state.guideX) {
                drawLine(halo, Offset(px / 2f, 0f), Offset(px / 2f, px), 3.dp.toPx())
                drawLine(GuideColor, Offset(px / 2f, 0f), Offset(px / 2f, px), 1.5.dp.toPx())
            }
            if (state.guideY) {
                drawLine(halo, Offset(0f, px / 2f), Offset(px, px / 2f), 3.dp.toPx())
                drawLine(GuideColor, Offset(0f, px / 2f), Offset(px, px / 2f), 1.5.dp.toPx())
            }
            val layer = state.selected ?: return@Canvas
            if (state.textEdit != null) return@Canvas
            val (w, h) = renderer.size(layer)
            val t = layer.transform
            val pad = framePad * px
            val fw = w * t.scale * px + 2 * pad
            val fh = h * t.scale * px + 2 * pad
            val centre = Offset(t.x * px, t.y * px)
            rotate(t.rotation, pivot = centre) {
                val topLeft = Offset(centre.x - fw / 2f, centre.y - fh / 2f)
                val corner = CornerRadius(6.dp.toPx())
                drawRoundRect(halo, topLeft, Size(fw, fh), corner, style = Stroke(3.dp.toPx()))
                drawRoundRect(
                    Color.White,
                    topLeft,
                    Size(fw, fh),
                    corner,
                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 4.dp.toPx()))),
                )
            }
            // The handle sits on a corner that is inside the cover, as the touch handling expects.
            val (hx, hy) = CoverMath.handlePoint(t, w, h, framePad, handleMargin)
            val handle = Offset(hx * px, hy * px)
            drawCircle(Color.Black.copy(alpha = 0.3f), 12.5.dp.toPx(), handle + Offset(0f, 1.dp.toPx()))
            drawCircle(Color.White, 11.dp.toPx(), handle)
            // A small turning arrow inside the handle.
            val r = 5.dp.toPx()
            val glyph = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
            drawArc(AppBackground, -60f, 270f, false, handle - Offset(r, r), Size(2 * r, 2 * r), style = glyph)
            withTransform({ rotate(-60f, handle) }) {
                val tip = handle + Offset(r, 0f)
                drawLine(AppBackground, tip, tip + Offset(-2.6.dp.toPx(), -2.4.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(AppBackground, tip, tip + Offset(2.4.dp.toPx(), -2.2.dp.toPx()), 1.6.dp.toPx(), StrokeCap.Round)
            }
        }
        val angle = state.angle
        AnimatedVisibility(
            visible = angle != null,
            enter = fadeIn() + scaleIn(initialScale = 0.9f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        ) {
            Text(
                "${(angle ?: 0f).roundToInt()}°",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

private val GuideColor = Color(0xFFFFFFFF)

/** Undo and redo, and the actions for the selected layer: order, duplicate and delete. */
@Composable
private fun ActionRow(state: CoverEditorState) {
    Row(
        Modifier.fillMaxWidth().height(ACTION_ROW).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionButton(CoverIcons.Undo, Lang.t("Undo"), enabled = state.canUndo) { state.undo() }
        ActionButton(CoverIcons.Redo, Lang.t("Redo"), enabled = state.canRedo) { state.redo() }
        Spacer(Modifier.weight(1f))
        AnimatedVisibility(visible = state.selected != null && state.textEdit == null, enter = fadeIn(), exit = fadeOut()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ActionButton(CoverIcons.Back, Lang.t("Send to back")) {
                    state.selectedId?.let { id -> state.change { it.toBack(id) } }
                }
                ActionButton(CoverIcons.Front, Lang.t("Bring to front")) {
                    state.selectedId?.let { id -> state.change { it.toFront(id) } }
                }
                ActionButton(CoverIcons.Duplicate, Lang.t("Duplicate")) { state.duplicateSelected() }
                ActionButton(CoverIcons.Delete, Lang.t("Delete")) { state.deleteSelected() }
            }
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) ZiroTextPrimary else ZiroTextSecondary.copy(alpha = 0.35f),
            modifier = Modifier.size(22.dp),
        )
    }
}

/** The five tools along the bottom. Text adds a text layer at once; the others open their panel. */
@Composable
private fun ToolBar(state: CoverEditorState) {
    val active = state.selected?.let { toolOf(it) } ?: state.tool
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.18f))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverTool.entries.forEach { tool ->
            val on = tool == active
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        if (state.textEdit != null) return@clickable
                        when {
                            tool == CoverTool.TEXT -> {
                                state.tool = CoverTool.TEXT
                                state.addText()
                            }
                            on && state.selectedId == null -> state.tool = null
                            else -> {
                                state.selectedId = null
                                state.tool = tool
                            }
                        }
                    }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(width = 48.dp, height = 30.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (on) ZiroTextPrimary.copy(alpha = 0.16f) else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        toolIcon(tool),
                        contentDescription = null,
                        tint = if (on) ZiroTextPrimary else ZiroTextSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    Lang.t(tool.label),
                    color = if (on) ZiroTextPrimary else ZiroTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

internal fun toolIcon(tool: CoverTool): ImageVector = when (tool) {
    CoverTool.LABELS -> CoverIcons.Label
    CoverTool.TEXT -> CoverIcons.Text
    CoverTool.IMAGE -> CoverIcons.Image
    CoverTool.BACKGROUND -> CoverIcons.Background
    CoverTool.STICKERS -> CoverIcons.Sticker
}
