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
import android.view.ViewGroup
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
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import com.music.spotui.update.AppNotice
import com.music.spotui.update.LocalNoticePill
import com.music.spotui.update.NoticePill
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

/** The space between a sheet and each side of the window, which is written while the sheet is laid out. */
private class SpaceBesideSheet : WindowInsets {
    var px by mutableIntStateOf(0)

    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int = px
    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int = px
    override fun getTop(density: Density): Int = 0
    override fun getBottom(density: Density): Int = 0
}
private val PositionalThreshold = 56.dp

// A sheet with a low opening height appears in place: it fades in while it rises a short way, and
// leaves faster than a full sheet, as measured on the official app's save sheet.
private val PeekRise = 26.dp
private val PeekOpenSpec: AnimationSpec<Float> = tween(durationMillis = 420, easing = CubicBezierEasing(0.1f, 0.8f, 0.2f, 1f))
private val PeekFadeSpec: AnimationSpec<Float> = tween(durationMillis = 300, easing = LinearEasing)
private val PeekCloseSpec: AnimationSpec<Float> = tween(durationMillis = 150, easing = CubicBezierEasing(0.3f, 0f, 0.9f, 0.4f))
private val RaiseSpec: AnimationSpec<Float> = tween(durationMillis = 260, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
private val VelocityThreshold = 125.dp

// The space between a notice and the sheet or bar beneath it, as on the pages.
private val NoticeGap = 8.dp

// Material 3's predictive Back motion for sheets (ModalBottomSheet.kt and PredictiveBack.kt): the
// sheet shrinks by up to 48 dp in width and 24 dp in height while a Back gesture is in progress.
private val PredictiveBackMaxScaleX = 48.dp
private val PredictiveBackMaxScaleY = 24.dp
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

/** Where an [InWindowBottomSheet] comes to rest: away, at its low opening height, or fully open. */
internal enum class SheetPlace { HIDDEN, PARTIAL, EXPANDED }

/**
 * A low opening height for a sheet, and control over the sheet from its content.
 *
 * The sheet opens showing [heightPx] pixels and follows the finger up to its full height; [raised]
 * is how far it has been raised. It appears in place, or slides up from the bottom edge as a full
 * sheet does when [slidesIn] is set. The content is laid out at its full size once, so pulling the
 * sheet only moves it. A height of zero, or one the full sheet does not exceed, opens the sheet
 * fully.
 */
@Stable
class SheetPeek(internal val slidesIn: Boolean = false) {
    internal var motion by mutableStateOf<SheetMotion?>(null)
    internal var move: ((SheetPlace) -> Unit)? = null

    /** The part of the sheet that shows when it opens, in pixels, or zero to open fully. */
    var heightPx by mutableFloatStateOf(0f)

    /**
     * How far the sheet is raised, from 0 at its opening height to 1 when fully open. Read it while
     * laying out or drawing, because it changes on every frame of a pull.
     */
    val raised: Float
        get() {
            val at = motion ?: return if (heightPx > 0f) 0f else 1f
            return at.raisedFraction()
        }

    /**
     * How far the open sheet is below its full height, in pixels. A bar at the foot of the content
     * is moved up by it to stay on the screen. Read it while drawing, like [raised].
     */
    val loweredPx: Float get() = motion?.lowered() ?: 0f

    /**
     * Slides the sheet away and then runs its dismissal. [otherwise] runs instead when the sheet is
     * Material's, which has a window of its own and does not follow this control.
     */
    fun close(otherwise: () -> Unit) {
        move?.invoke(SheetPlace.HIDDEN) ?: otherwise()
    }

    /** Raises the sheet to its full height. */
    fun raise() {
        move?.invoke(SheetPlace.EXPANDED)
    }
}

/**
 * Position of an [InWindowBottomSheet]: its offset from the top of the screen area and the two
 * resting places, open ([expandedAt]) and dismissed ([hiddenAt]).
 */
internal class SheetMotion {
    var offset by mutableFloatStateOf(Float.NaN)
    var hiddenAt by mutableFloatStateOf(Float.NaN)
    var expandedAt by mutableFloatStateOf(Float.NaN)

    /** The low opening place of a sheet with a [SheetPeek], or NaN when it has none. */
    var partialAt by mutableFloatStateOf(Float.NaN)

    /** Whether an open sheet rests fully raised rather than at its low opening place. */
    var raised by mutableStateOf(false)

    /** Where the sheet rests while it is open. */
    val openAt: Float get() = if (partialAt.isNaN() || raised) expandedAt else partialAt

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

    /** Whether the screen beneath is dimmed: while the sheet is open or would stay open if let go. */
    val dims: Boolean get() = animationTarget ?: (place(0f) != SheetPlace.HIDDEN)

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

    /**
     * The resting place a release at [velocity] leads to. A sheet without a low opening place
     * follows [target]. With one, a fling moves the sheet to the next place in its direction, and
     * a slow release changes place once the sheet has moved more than the threshold.
     */
    fun place(velocity: Float): SheetPlace {
        if (partialAt.isNaN()) return if (target(velocity)) SheetPlace.EXPANDED else SheetPlace.HIDDEN
        if (offset.isNaN()) return if (shown) SheetPlace.PARTIAL else SheetPlace.HIDDEN
        return when {
            velocity <= -velocityThresholdPx -> if (offset <= partialAt) SheetPlace.EXPANDED else SheetPlace.PARTIAL
            velocity >= velocityThresholdPx -> if (offset < partialAt) SheetPlace.PARTIAL else SheetPlace.HIDDEN
            raised && offset <= expandedAt + thresholdPx -> SheetPlace.EXPANDED
            !raised && offset < partialAt - thresholdPx -> SheetPlace.EXPANDED
            offset <= partialAt + thresholdPx -> SheetPlace.PARTIAL
            else -> SheetPlace.HIDDEN
        }
    }

    /** How far the sheet is raised above its low opening place, from 0 to 1. */
    fun raisedFraction(): Float {
        val low = partialAt
        if (low.isNaN()) return 1f
        if (offset.isNaN() || low <= expandedAt) return 0f
        return ((low - offset) / (low - expandedAt)).coerceIn(0f, 1f)
    }

    /** How far the sheet is below its full height, and no more than at its low opening place. */
    fun lowered(): Float {
        val low = partialAt
        if (low.isNaN() || offset.isNaN()) return 0f
        return (offset - expandedAt).coerceIn(0f, low - expandedAt)
    }

    /** Records new resting places after a layout pass and keeps an idle sheet on its own place. */
    fun updateAnchors(hidden: Float, expanded: Float, partial: Float = Float.NaN) {
        val same = hidden == hiddenAt && expanded == expandedAt &&
            (partial == partialAt || partial.isNaN() && partialAt.isNaN())
        if (same) return
        hiddenAt = hidden
        expandedAt = expanded
        partialAt = partial
        if (offset.isNaN()) {
            offset = hidden
        } else if (animationTarget == null) {
            offset = if (shown) openAt else hidden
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

    /** Whether a sheet is drawn above the Search overlay, which covers the App shell's own view. */
    internal val aboveSearch: Boolean get() = hosted.any { it.aboveSearch }

    /** The colour of the sheet that lies on top, or null while none is open. */
    val topColor: Color? get() = hosted.lastOrNull()?.containerColor?.takeIf { it != Color.Unspecified }

    /** Whether any in-window sheet is open. */
    val open: Boolean get() = stack.isNotEmpty()

    internal fun isTop(token: SheetToken): Boolean = stack.lastOrNull() === token
}

/** The sheet cover of the App shell, or null where screens are not drawn in the shell. */
val LocalSheetCover = staticCompositionLocalOf<SheetCover?> { null }

/** A sheet opened through [AppModalBottomSheet] and drawn by [InWindowSheetHost]. */
internal class HostedSheet(val id: Long, val aboveSearch: Boolean) {
    var peek by mutableStateOf<SheetPeek?>(null)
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

/** True inside a sheet drawn above the Search overlay, so a sheet it opens is drawn there too. */
private val LocalAboveSearch = staticCompositionLocalOf { false }

/**
 * Draws the sheets opened while the Search overlay is on screen. The overlay is a view placed over
 * the App shell's composition, so a sheet drawn in the shell would be hidden behind it, with only
 * the strip over the Now Playing bar showing. These sheets are drawn in a view of their own above
 * the overlay, which exists only while such a sheet is open. A sheet keeps its place until it
 * closes, also when the overlay goes away first.
 */
@Composable
fun SheetsAboveSearch(cover: SheetCover) {
    if (!cover.aboveSearch) return
    val shell = LocalView.current
    val parent = rememberCompositionContext()
    DisposableEffect(cover, shell) {
        val frame = shell.rootView.findViewById<ViewGroup>(android.R.id.content)
        val layer = ComposeView(shell.context)
        layer.setParentCompositionContext(parent)
        layer.setContent {
            // The sheet's content reads the locals of the screen that opened it. The ones tied to
            // the view that owns focus and input come from this layer instead.
            val focus = LocalFocusManager.current
            val input = LocalInputModeManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            InWindowSheetHost(cover, aboveSearch = true) { sheet ->
                CompositionLocalProvider(
                    LocalFocusManager provides focus,
                    LocalInputModeManager provides input,
                    LocalSoftwareKeyboardController provides keyboard,
                    LocalAboveSearch provides true,
                    content = sheet,
                )
            }
        }
        frame?.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        onDispose { frame?.removeView(layer) }
    }
}

/**
 * Draws the sheets that screens opened through [AppModalBottomSheet]. The App shell places it after
 * the screens and the content-wide hosts, so the sheets cover them. [aboveSearch] selects the
 * sheets drawn above the Search overlay ([SheetsAboveSearch]), and [wrap] surrounds each sheet.
 */
@Composable
fun InWindowSheetHost(
    cover: SheetCover,
    aboveSearch: Boolean = false,
    wrap: @Composable (sheet: @Composable () -> Unit) -> Unit = { it() },
) {
    for (sheet in cover.hosted) {
        if (sheet.aboveSearch != aboveSearch) continue
        key(sheet.id) {
            val locals = sheet.locals
            if (locals != null) CompositionLocalProvider(locals) { wrap {
                InWindowBottomSheet(
                    onDismissRequest = sheet.onDismissRequest,
                    containerColor = sheet.containerColor,
                    contentColor = sheet.contentColor,
                    shape = sheet.shape ?: BottomSheetDefaults.ExpandedShape,
                    scrimColor = sheet.scrimColor,
                    dragHandle = sheet.dragHandle,
                    peek = sheet.peek,
                    content = sheet.content,
                )
            } }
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
 * Material's sheet; both open fully, as with skipPartiallyExpanded. [peek] gives the in-window
 * sheet a low opening height; Material's sheet ignores it.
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
    peek: SheetPeek? = null,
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
        ) {
            DialogNavigationButtonsOver(containerColor)
            content()
        }
        return
    }
    val nested = LocalAboveSearch.current
    val sheet = remember { HostedSheet(nextHostedSheetId++, nested || com.music.spotui.play.SearchOverlay.isOpen()) }
    val locals = currentCompositionLocalContext
    SideEffect {
        sheet.locals = locals
        sheet.onDismissRequest = onDismissRequest
        sheet.containerColor = containerColor
        sheet.contentColor = contentColor
        sheet.shape = shape
        sheet.scrimColor = scrimColor
        sheet.dragHandle = dragHandle
        sheet.peek = peek
        sheet.content = content
    }
    DisposableEffect(cover, sheet) {
        cover.hosted.add(sheet)
        onDispose { cover.hosted.remove(sheet) }
    }
}

/**
 * For a sheet or page with a text field at its foot: the window reports the keyboard as an inset while this
 * is on screen. The in-window sheet already makes room for that inset, and the window would
 * otherwise also slide up to the focused field, which lifts the sheet twice.
 */
@Composable
fun SheetKeyboardInset() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
        val before = window?.attributes?.softInputMode ?: 0
        @Suppress("DEPRECATION")
        window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window?.setSoftInputMode(before) }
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
    peek: SheetPeek? = null,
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
    // The fade of a sheet that appears at its low opening height; 1 for every other sheet.
    val appear = remember { Animatable(if (peek != null && peek.heightPx > 0f && !peek.slidesIn) 0f else 1f) }
    val risePx = with(density) { PeekRise.toPx() }
    if (peek != null) peek.motion = motion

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

    fun animateTo(open: Boolean, raise: Boolean = motion.raised) {
        motion.job?.cancel()
        val generation = ++motion.generation
        motion.animationTarget = open
        motion.job = scope.launch {
            val low = !motion.partialAt.isNaN()
            if (open) motion.raised = raise && low
            if (open && low && !motion.shown && appear.value < 1f) {
                // The sheet appears just beneath its place and rises into it.
                motion.offset = motion.partialAt + risePx
                scope.launch { appear.animateTo(1f, PeekFadeSpec) }
                // A finger can take hold of the sheet while it is still rising.
                motion.shown = true
            }
            val from = motion.offset
            val to = if (open) motion.openAt else motion.hiddenAt
            if (!from.isNaN() && !to.isNaN() && from != to) {
                val slides = !low || peek?.slidesIn == true
                val spec = when {
                    !open -> if (slides) SheetCloseSpec else PeekCloseSpec
                    slides && (!low || !motion.shown) -> SheetOpenSpec
                    appear.value < 1f -> PeekOpenSpec
                    else -> RaiseSpec
                }
                animate(from, to, animationSpec = spec) { value, _ -> motion.offset = value }
            }
            // The resting places can move during the animation (for example when the keyboard
            // opens), so the sheet ends on the current one.
            motion.offset = if (open) motion.openAt else motion.hiddenAt
            motion.shown = open
            if (generation == motion.generation) motion.animationTarget = null
            if (!open) dismiss()
        }
    }

    fun moveTo(place: SheetPlace) = animateTo(place != SheetPlace.HIDDEN, raise = place == SheetPlace.EXPANDED)

    fun settle(velocity: Float) = moveTo(motion.place(velocity))

    if (peek != null) SideEffect { peek.move = { place -> if (!motion.closing) moveTo(place) } }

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
                if (motion.partialAt.isNaN()) {
                    animateTo(target)
                } else {
                    // A list that reaches its top while flung down leaves a raised sheet in place.
                    if (motion.offset == motion.openAt) return Velocity.Zero
                    settle(available.y)
                }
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
            // This block's own job is already cancelled here, so an animation run in it would stop
            // at once and leave the sheet shrunk. The sheet's scope is still running.
            scope.launch { backProgress.animateTo(0f) }
            throw e
        }
    }

    val covered = cover != null && !cover.isTop(token)
    val dragState = rememberDraggableState { delta -> motion.dispatch(delta) }
    val paneTitle = stringResource(androidx.compose.material3.R.string.m3c_bottom_sheet_pane_title)
    val closeLabel = stringResource(androidx.compose.material3.R.string.m3c_bottom_sheet_dismiss_description)
    // A sheet at its low place has no field in use. A keyboard still on screen belongs to the page
    // beneath and is on its way out, so the sheet takes its place over it at once.
    val keepsClear = peek == null || motion.raised
    val beside = remember { SpaceBesideSheet() }
    val contentInsets = if (keepsClear) WindowInsets.safeDrawing else WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Box(
        Modifier
            .fillMaxSize()
            .then(if (keepsClear) Modifier.imePadding() else Modifier)
            // A sheet with another sheet above it is covered like the screens beneath.
            .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
            .focusProperties { onEnter = { if (cover != null && !cover.isTop(token)) cancelFocusChange() } }
            .focusGroup(),
    ) {
        val scrimAlpha by animateFloatAsState(if (motion.dims) 1f else 0f, ScrimSpec, label = "sheet-scrim")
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
                .layout { measurable, constraints ->
                    beside.px = ((constraints.maxWidth - SheetMaxWidth.roundToPx()) / 2).coerceAtLeast(0)
                    val sheet = measurable.measure(constraints)
                    layout(sheet.width, sheet.height) { sheet.place(0, 0) }
                }
                .widthIn(max = SheetMaxWidth)
                .fillMaxWidth()
                .semantics { this.paneTitle = paneTitle }
                .nestedScroll(connection)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val full = constraints.maxHeight.toFloat()
                    val open = max(0f, full - placeable.height)
                    val low = full - (peek?.heightPx ?: 0f)
                    motion.updateAnchors(full, open, if (low < full && low > open + 1f) low else Float.NaN)
                    layout(placeable.width, placeable.height) {
                        val y = motion.offset.takeUnless { it.isNaN() } ?: full
                        placeable.place(0, y.roundToInt())
                    }
                }
                .graphicsLayer {
                    alpha = appear.value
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
            // The sheet's content stays clear of the navigation bar and of side bars or cutouts as
            // far as they reach into the sheet; the scrim still covers the whole window.
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(contentInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal).exclude(beside))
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
        if (cover != null) SheetNotice(motion, shown = cover.isTop(token) && !motion.closing)
    }
}

/**
 * Brief app messages while a sheet is in front. The pill sits above the sheet's top edge and moves
 * with it, so it covers none of the sheet's rows.
 */
@Composable
private fun SheetNotice(motion: SheetMotion, shown: Boolean) {
    val statusBar = WindowInsets.statusBars
    val navigationBar = WindowInsets.navigationBars
    NoticePill(
        LocalNoticePill.current.briefSpec.takeIf { shown },
        Modifier
            .layout { measurable, constraints ->
                val pill = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val bars = AppNotice.hostInsetPx.takeIf { it > 0 } ?: navigationBar.getBottom(this@layout)
                    val top = sheetNoticeTop(
                        sheetTop = motion.offset,
                        height = pill.height,
                        gap = NoticeGap.roundToPx(),
                        ceiling = statusBar.getTop(this@layout),
                        floor = constraints.maxHeight - bars,
                    )
                    pill.place((constraints.maxWidth - pill.width) / 2, top)
                }
            }
            .padding(horizontal = 16.dp),
    )
}

/**
 * The top of a notice of [height] pixels for a sheet whose top edge is at [sheetTop]: [gap] above
 * the sheet, closer when little room is left below [ceiling], and above [floor] (the bottom bars)
 * when the sheet reaches the top of the screen or lies lower than a page's notices do.
 */
internal fun sheetNoticeTop(sheetTop: Float, height: Int, gap: Int, ceiling: Int, floor: Int): Int {
    val onPage = floor - gap - height
    if (sheetTop.isNaN()) return onPage
    val room = sheetTop.roundToInt() - ceiling - height
    if (room < 0) return onPage
    return min(sheetTop.roundToInt() - height - min(gap, (room + 1) / 2), onPage)
}

/** Material's predictive Back scale: shrinks a side of [length] pixels by up to [maxDistance]. */
internal fun predictiveBackScale(progress: Float, maxDistance: Float, length: Float): Float =
    if (length <= 0f) 1f else 1f - lerp(0f, min(maxDistance, length), progress) / length
