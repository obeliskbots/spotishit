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

@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)

package com.music.spotui.ui.components

import android.view.View
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The sheet opens on a short decelerating curve and leaves on a shorter accelerating one, with
// the scrim fading over about the same time, measured frame by frame from the official app's
// option sheets (most of the travel lands in the first 100 ms). Material 3's sheet takes 300 ms.
private val SheetOpenSpec: AnimationSpec<Float> = tween(durationMillis = 210, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f))
private val SheetCloseSpec: AnimationSpec<Float> = tween(durationMillis = 170, easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f))
private val ScrimSpec: AnimationSpec<Float> = tween(durationMillis = 190, easing = LinearEasing)
private val SheetMaxWidth = 640.dp
private val PositionalThreshold = 56.dp
private val VelocityThreshold = 125.dp

// Material 3's predictive Back motion for sheets (ModalBottomSheet.kt and PredictiveBack.kt): the
// sheet shrinks by up to 48 dp in width and 24 dp in height while a Back gesture is in progress.
private val PredictiveBackMaxScaleX = 48.dp
private val PredictiveBackMaxScaleY = 24.dp
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

/**
 * Position of an [InWindowBottomSheet]: its offset from the top of the screen area and the two
 * resting places, open ([expandedAt]) and dismissed ([hiddenAt]).
 */
internal class SheetMotion {
    var offset by mutableFloatStateOf(Float.NaN)
    var hiddenAt by mutableFloatStateOf(Float.NaN)
    var expandedAt by mutableFloatStateOf(Float.NaN)

    /** Whether the sheet last came to rest open. */
    var shown by mutableStateOf(false)

    /** Where the running animation is heading (true for open), or null while none runs. */
    var animationTarget by mutableStateOf<Boolean?>(null)

    var thresholdPx = 0f
    var velocityThresholdPx = 0f
    var job: Job? = null
    var generation = 0

    /** Whether the sheet is sliding away after a dismissal (scrim tap, Back, release or a call). */
    val closing: Boolean get() = animationTarget == false

    /** Moves the sheet by [delta] pixels within its resting places and returns the distance moved. */
    fun dispatch(delta: Float): Float {
        if (offset.isNaN() || hiddenAt.isNaN()) return 0f
        val next = (offset + delta).coerceIn(expandedAt, hiddenAt)
        val moved = next - offset
        offset = next
        return moved
    }

    /**
     * The resting place a release at [velocity] (pixels per second, positive downwards) leads to,
     * true for open. It follows Material's rule for two anchors: a fling faster than 125 dp/s goes
     * in its direction, otherwise the sheet changes place once it has moved more than 56 dp.
     */
    fun target(velocity: Float): Boolean {
        if (offset.isNaN() || hiddenAt.isNaN()) return shown
        val current = if (shown) expandedAt else hiddenAt
        if (offset == current) return shown
        return if (current < offset) {
            // Moved down from its resting place.
            if (velocity >= velocityThresholdPx) false else if (offset < current + thresholdPx) shown else false
        } else {
            // Moved up from its resting place.
            if (velocity <= -velocityThresholdPx) true else if (offset > current - thresholdPx) shown else true
        }
    }

    /**
     * The resting place the end of a nested list fling leads to, or null when the fling must not
     * move the sheet: while the sheet slides away after a dismissal, a fling that the list started
     * earlier and finishes now must not bring the sheet back.
     */
    fun flingTarget(velocity: Float): Boolean? = if (closing) null else target(velocity)

    /** Records new resting places after a layout pass and keeps an idle sheet on its own place. */
    fun updateAnchors(hidden: Float, expanded: Float) {
        if (hidden == hiddenAt && expanded == expandedAt) return
        hiddenAt = hidden
        expandedAt = expanded
        if (offset.isNaN()) {
            offset = hidden
        } else if (animationTarget == null) {
            offset = if (shown) expanded else hidden
        }
    }
}

/** One open [InWindowBottomSheet] in a [SheetCover]'s stack. */
internal class SheetToken {
    /** Requests focus inside the sheet. */
    val focus = FocusRequester()

    /** Whether keyboard focus was moved into this sheet when it opened. */
    var tookFocus = false

    /** Whether focus beneath the sheet was cleared when it opened, to be given back on close. */
    var clearedBelow = false
}

/**
 * The number of in-window sheets open in the process, for code outside Compose that has to know
 * whether a sheet covers the app's window. A Material sheet has a window of its own and takes
 * window focus; an in-window sheet does neither, so for example notices and surfaces drawn above
 * the window check this instead. Main thread only.
 */
object InWindowSheets {
    private var count = 0
    private val listeners = ArrayList<Runnable>()

    /** Whether at least one in-window sheet is open. */
    @JvmStatic
    val isOpen: Boolean get() = count > 0

    /** Adds [listener], which runs on the main thread whenever [isOpen] changes. */
    @JvmStatic
    fun addListener(listener: Runnable) {
        if (listener !in listeners) listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Runnable) {
        listeners.remove(listener)
    }

    internal fun opened() {
        count++
        if (count == 1) notifyListeners()
    }

    internal fun closed() {
        if (count == 0) return
        count--
        if (count == 0) notifyListeners()
    }

    private fun notifyListeners() {
        for (listener in listeners.toTypedArray()) listener.run()
    }
}

/**
 * The open in-window sheets of one activity window and the content they cover.
 *
 * The App shell keeps one and provides it as [LocalSheetCover]. It hides the covered content from
 * accessibility services and keyboard focus while a sheet is open ([CoveredBySheets]), and draws
 * the sheets that screens open through [AppModalBottomSheet] above every screen
 * ([InWindowSheetHost]), as the separate window of Material's sheet did.
 */
class SheetCover {
    internal val stack = mutableStateListOf<SheetToken>()
    internal val hosted = mutableStateListOf<HostedSheet>()
    internal val coveredFocus = FocusRequester()

    /** The view of the composition that draws the hosted sheets. */
    internal var hostView: View? = null

    /** Whether any in-window sheet is open. */
    val open: Boolean get() = stack.isNotEmpty()

    internal fun isTop(token: SheetToken): Boolean = stack.lastOrNull() === token
}

/** The sheet cover of the App shell, or null where screens are not drawn in the shell. */
val LocalSheetCover = staticCompositionLocalOf<SheetCover?> { null }

/** A sheet opened through [AppModalBottomSheet] and drawn by [InWindowSheetHost]. */
internal class HostedSheet(val id: Long) {
    var locals by mutableStateOf<CompositionLocalContext?>(null)
    var onDismissRequest by mutableStateOf<() -> Unit>({})
    var containerColor by mutableStateOf(Color.Unspecified)
    var contentColor by mutableStateOf(Color.Unspecified)
    var shape by mutableStateOf<Shape?>(null)
    var scrimColor by mutableStateOf(Color.Unspecified)
    var dragHandle by mutableStateOf<(@Composable () -> Unit)?>(null)
    var content by mutableStateOf<@Composable ColumnScope.() -> Unit>({})
}

private var nextHostedSheetId = 0L

/**
 * The content beneath the in-window sheets. While a sheet is open it is left out of the
 * accessibility tree and keyboard focus cannot enter it; when the last sheet closes after keyboard
 * focus moved into it, focus returns to the element that had it.
 */
@Composable
fun CoveredBySheets(cover: SheetCover, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val covered = cover.open
    Box(
        modifier
            .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
            .focusRequester(cover.coveredFocus)
            .focusProperties { onEnter = { if (cover.open) cancelFocusChange() } }
            .focusGroup(),
        content = content,
    )
}

/**
 * Draws the sheets that screens opened through [AppModalBottomSheet]. The App shell places it after
 * the screens and the content-wide hosts, so the sheets cover them.
 */
@Composable
fun InWindowSheetHost(cover: SheetCover) {
    for (sheet in cover.hosted) {
        key(sheet.id) {
            val locals = sheet.locals
            if (locals != null) CompositionLocalProvider(locals) {
                InWindowBottomSheet(
                    onDismissRequest = sheet.onDismissRequest,
                    containerColor = sheet.containerColor,
                    contentColor = sheet.contentColor,
                    shape = sheet.shape ?: BottomSheetDefaults.ExpandedShape,
                    scrimColor = sheet.scrimColor,
                    dragHandle = sheet.dragHandle,
                    content = sheet.content,
                )
            }
        }
    }
}

/**
 * A modal bottom sheet with the parameters of Material 3's ModalBottomSheet.
 *
 * Inside the App shell the sheet is drawn in the activity window by [InWindowSheetHost], above every
 * screen, with the caller's composition locals, so it needs no window of its own (a window costs a
 * full set of window buffers while it is open). Outside the shell, for example in a dialog window
 * or a separately hosted view, it is Material's ModalBottomSheet. [sheetState] is used only by
 * Material's sheet; both open fully, as with skipPartiallyExpanded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val cover = LocalSheetCover.current
    val view = LocalView.current
    if (cover == null || cover.hostView !== view) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            shape = shape,
            containerColor = containerColor,
            contentColor = contentColor,
            scrimColor = scrimColor,
            dragHandle = dragHandle,
            content = content,
        )
        return
    }
    val sheet = remember { HostedSheet(nextHostedSheetId++) }
    val locals = currentCompositionLocalContext
    SideEffect {
        sheet.locals = locals
        sheet.onDismissRequest = onDismissRequest
        sheet.containerColor = containerColor
        sheet.contentColor = contentColor
        sheet.shape = shape
        sheet.scrimColor = scrimColor
        sheet.dragHandle = dragHandle
        sheet.content = content
    }
    DisposableEffect(cover, sheet) {
        cover.hosted.add(sheet)
        onDispose { cover.hosted.remove(sheet) }
    }
}

/**
 * A modal bottom sheet drawn inside the activity window.
 *
 * It follows the layout and gestures of Material 3's ModalBottomSheet: a scrim that closes the
 * sheet when tapped, a sheet that slides up over about 200 ms with the standard drag handle,
 * dragging and list over-scroll that move the sheet, a release that settles it open or closes it,
 * Back to close it (with Material's predictive Back motion where the system sends gesture progress),
 * a pane title for accessibility services, and the content beneath kept out of reach of keyboard
 * focus and accessibility services while it is open ([CoveredBySheets]). Material's version shows
 * the same content in a separate full-screen window, which needs its own set of window buffers while
 * it is open; this sheet draws in the existing one.
 *
 * Callers place it last in a full-screen container so it covers the content beneath it.
 * [onDismissRequest] runs after a gesture or Back has slid the sheet away; a caller that closes the
 * sheet itself (for example from a button inside it) removes it at once, as with Material's sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InWindowBottomSheet(
    onDismissRequest: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    shape: Shape,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val motion = remember { SheetMotion() }
    motion.thresholdPx = with(density) { PositionalThreshold.toPx() }
    motion.velocityThresholdPx = with(density) { VelocityThreshold.toPx() }
    val dismiss by rememberUpdatedState(onDismissRequest)
    val cover = LocalSheetCover.current
    val token = remember { SheetToken() }
    val inputModes = LocalInputModeManager.current
    val focusManager = LocalFocusManager.current
    val backProgress = remember { Animatable(0f) }

    // The sheet holds its own state in memory only, so the activity is kept while it is open, as it
    // was while Material's sheet had its own window.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "sheet")

    DisposableEffect(cover, token) {
        cover?.stack?.add(token)
        InWindowSheets.opened()
        onDispose {
            InWindowSheets.closed()
            if (cover != null) {
                cover.stack.remove(token)
                if (token.tookFocus || token.clearedBelow) {
                    // Focus goes back to the sheet beneath, or to what the sheet covered. Only a
                    // sheet that took keyboard focus moves it to the first element beneath when the
                    // saved one is gone; after a touch-opened sheet nothing else gets focus.
                    val below = cover.stack.lastOrNull()?.focus ?: cover.coveredFocus
                    if (!below.restoreFocusedChild() && token.tookFocus) below.requestFocus(FocusDirection.Enter)
                }
            }
        }
    }

    fun animateTo(open: Boolean) {
        motion.job?.cancel()
        val generation = ++motion.generation
        motion.animationTarget = open
        motion.job = scope.launch {
            val from = motion.offset
            val to = if (open) motion.expandedAt else motion.hiddenAt
            if (!from.isNaN() && !to.isNaN() && from != to) {
                animate(from, to, animationSpec = if (open) SheetOpenSpec else SheetCloseSpec) { value, _ -> motion.offset = value }
            }
            // The resting places can move during the animation (for example when the keyboard
            // opens), so the sheet ends on the current one.
            motion.offset = if (open) motion.expandedAt else motion.hiddenAt
            motion.shown = open
            if (generation == motion.generation) motion.animationTarget = null
            if (!open) dismiss()
        }
    }

    fun settle(velocity: Float) = animateTo(motion.target(velocity))

    // Material's ConsumeSwipeWithinBottomSheetBoundsNestedScrollConnection: an upward scroll first
    // raises a lowered sheet, a downward scroll the list cannot use lowers the sheet, and a fling
    // settles it. Nothing moves the sheet while it slides away after a dismissal.
    val connection = remember(motion) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val delta = available.y
                return if (delta < 0 && source == NestedScrollSource.UserInput && !motion.closing) {
                    Offset(0f, motion.dispatch(delta))
                } else {
                    Offset.Zero
                }
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && !motion.closing) {
                    Offset(0f, motion.dispatch(available.y))
                } else {
                    Offset.Zero
                }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val toFling = available.y
                return if (toFling < 0 && !motion.closing && !motion.offset.isNaN() && motion.offset > motion.expandedAt) {
                    settle(toFling)
                    available
                } else {
                    Velocity.Zero
                }
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val target = motion.flingTarget(available.y) ?: return Velocity.Zero
                animateTo(target)
                return available
            }
        }
    }

    LaunchedEffect(motion) {
        snapshotFlow { motion.hiddenAt }.first { !it.isNaN() }
        animateTo(true)
        if (cover != null) {
            // Remember what had focus beneath, so closing can give it back.
            val index = cover.stack.indexOf(token)
            val below = if (index > 0) cover.stack[index - 1].focus else cover.coveredFocus
            val saved = below.saveFocusedChild()
            // Keyboard users get focus inside the sheet, as a new window would give it; touch
            // users see no focus highlight.
            if (inputModes.inputMode == InputMode.Keyboard) {
                token.tookFocus = token.focus.requestFocus(FocusDirection.Enter)
            }
            // Focus that stayed beneath (for example a text field with the keyboard open, or a
            // sheet with nothing focusable yet) is cleared, because the content beneath takes no
            // input while the sheet covers it, as with the separate window of Material's sheet.
            if (saved && !token.tookFocus) {
                focusManager.clearFocus(force = true)
                token.clearedBelow = true
            }
        }
    }

    // Back closes the sheet. With system gesture progress the sheet first shrinks as Material's
    // does, returns to its size when the gesture is cancelled, and slides away when it completes.
    // The top sheet keeps handling Back while it slides away, so a second quick Back does not
    // reach the sheet or the screen beneath; that press is consumed without effect.
    PredictiveBackHandler(enabled = cover == null || cover.isTop(token)) { progress ->
        if (motion.closing) {
            progress.collect { }
            return@PredictiveBackHandler
        }
        try {
            progress.collect { event -> backProgress.snapTo(PredictiveBackEasing.transform(event.progress)) }
            animateTo(false)
        } catch (e: CancellationException) {
            backProgress.animateTo(0f)
        }
    }

    val covered = cover != null && !cover.isTop(token)
    val dragState = rememberDraggableState { delta -> motion.dispatch(delta) }
    val paneTitle = stringResource(androidx.compose.material3.R.string.m3c_bottom_sheet_pane_title)
    val closeLabel = stringResource(androidx.compose.material3.R.string.m3c_bottom_sheet_dismiss_description)
    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            // A sheet with another sheet above it is covered like the screens beneath.
            .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
            .focusProperties { onEnter = { if (cover != null && !cover.isTop(token)) cancelFocusChange() } }
            .focusGroup(),
    ) {
        val scrimShown = motion.animationTarget ?: motion.target(0f)
        val scrimAlpha by animateFloatAsState(if (scrimShown) 1f else 0f, ScrimSpec, label = "sheet-scrim")
        // The scrim takes every touch, as the separate window of Material's sheet does, so nothing
        // beneath the sheet reacts while it is open.
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { if (!motion.closing) animateTo(false) } }
                .semantics {
                    contentDescription = closeLabel
                    onClick {
                        if (!motion.closing) animateTo(false)
                        true
                    }
                },
        ) {
            drawRect(color = scrimColor, alpha = scrimAlpha.coerceIn(0f, 1f))
        }
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = SheetMaxWidth)
                .fillMaxWidth()
                .semantics { this.paneTitle = paneTitle }
                .nestedScroll(connection)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val full = constraints.maxHeight.toFloat()
                    motion.updateAnchors(full, max(0f, full - placeable.height))
                    layout(placeable.width, placeable.height) {
                        val y = motion.offset.takeUnless { it.isNaN() } ?: full
                        placeable.place(0, y.roundToInt())
                    }
                }
                .graphicsLayer {
                    val progress = backProgress.value
                    if (progress > 0f && size.width > 0f && size.height > 0f) {
                        scaleX = predictiveBackScale(progress, PredictiveBackMaxScaleX.toPx(), size.width)
                        scaleY = predictiveBackScale(progress, PredictiveBackMaxScaleY.toPx(), size.height)
                        // The sheet shrinks towards the bottom edge of the screen. This layer is
                        // inside the placement above, so its origin is the sheet's top edge and the
                        // bottom of the screen lies (hidden place - offset) below it.
                        val offset = motion.offset.takeUnless { it.isNaN() } ?: motion.expandedAt
                        val bottom = if (motion.hiddenAt.isNaN() || offset.isNaN()) size.height else motion.hiddenAt - offset
                        transformOrigin = TransformOrigin(0.5f, bottom / size.height)
                    }
                }
                .draggable(
                    state = dragState,
                    orientation = Orientation.Vertical,
                    enabled = motion.shown,
                    startDragImmediately = motion.animationTarget != null,
                    onDragStarted = {
                        motion.job?.cancel()
                        motion.generation++
                        motion.animationTarget = null
                    },
                    onDragStopped = { velocity -> settle(velocity) },
                ),
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
        ) {
            // The sheet's content stays clear of the navigation bar and of side bars or cutouts in
            // landscape; the scrim still covers the whole window.
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .graphicsLayer {
                        // The content keeps its proportions while the sheet shrinks.
                        val progress = backProgress.value
                        if (progress > 0f && size.width > 0f && size.height > 0f) {
                            val sx = predictiveBackScale(progress, PredictiveBackMaxScaleX.toPx(), size.width)
                            val sy = predictiveBackScale(progress, PredictiveBackMaxScaleY.toPx(), size.height)
                            scaleY = if (sy != 0f) sx / sy else 1f
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                    }
                    .focusRequester(token.focus)
                    .focusGroup(),
            ) {
                if (dragHandle != null) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .semantics(mergeDescendants = true) {
                                dismiss {
                                    if (!motion.closing) animateTo(false)
                                    true
                                }
                            },
                    ) {
                        dragHandle()
                    }
                }
                content()
            }
        }
    }
}

/** Material's predictive Back scale: shrinks a side of [length] pixels by up to [maxDistance]. */
internal fun predictiveBackScale(progress: Float, maxDistance: Float, length: Float): Float =
    if (length <= 0f) 1f else 1f - lerp(0f, min(maxDistance, length), progress) / length
