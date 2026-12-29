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

package com.music.spotui.lyrics.studio

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.music.spotui.stream.Lang
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.lyrics.LyricsSurface
import com.music.spotui.lyrics.SpicyArt
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.ui.components.PartialComposeView
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.awaitTextFrame
import com.music.spotui.ui.components.awaitVisible
import com.music.spotui.ui.theme.tightened
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * What the timing of the shown lyrics is based on: the listener's offset for this song, the
 * automatic check against the recording's own timing, and how the playing recording's length
 * compares with the catalog version. Filled from the "timingInfo" entry that [SpicyLyrics]
 * adds to the lyrics it hands over.
 */
data class StudioTiming(
    val trackOffsetMs: Int = 0,
    val autoApplied: Boolean = false,
    val autoOffsetMs: Long = 0,
    val autoReference: String = "",
    val autoChecked: Boolean = false,
    val recording: String = "",
    val recordingDeltaMs: Long = 0,
    val recordingShiftMs: Long = 0,
    val source: String = "",
    /** The page the lyrics came from, shown as a link under the last line when the source has one. */
    val sourceUrl: String = "",
)

/** Everything the lyrics studio draws, as Compose state, updated by [StudioLyricsView]. */
class StudioUiState {
    var pendingScroll by mutableStateOf<Double?>(null)
    var anchorRow: IntArray? = null
    var reportScroll: (String, Int, Int, Double, Boolean) -> Unit = { _, _, _, _, _ -> }
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var trackId by mutableStateOf("")
    var lines by mutableStateOf<List<StudioLine>>(emptyList())
    var loading by mutableStateOf(true)
    var status by mutableStateOf("")
    var config by mutableStateOf(StudioConfig())
    /**
     * The latest playback reading. It is replaced several times a second, so the screen reads it
     * only outside composition (the clock) and reads [isPlaying] instead.
     */
    var reading by mutableStateOf(StudioClockReading(0, Double.NaN, 0, false))
    /** Whether music is playing; changes only when playback starts or stops. */
    var isPlaying by mutableStateOf(false)
    var durationMs by mutableLongStateOf(0L)
    var active by mutableStateOf(false)
    /** Whether the settings sheet or the menu of a line is open; the host reads it. */
    var menuOpen = false
    var cover by mutableStateOf<ImageBitmap?>(null)
    /** The small pre-blurred copy of the cover, for the blurred cover background and lyric cards. */
    var blurred by mutableStateOf<ImageBitmap?>(null)
    /** A light, readable colour taken from the cover, for the cover colour highlight. */
    var accent by mutableStateOf<Color?>(null)
    var timing by mutableStateOf(StudioTiming())
    /** Where the shown translation comes from, or what is happening to it; empty when off. */
    var translationNote by mutableStateOf("")
    var note by mutableStateOf("")
    var noteSerial by mutableStateOf(0)
    /**
     * The state of the lyrics database connection, shown only on the database page of the
     * lyrics settings. It never raises the note pill, so lookups stay silent while listening.
     */
    var catalogNote by mutableStateOf("")
    /**
     * The space the system's navigation buttons take at the left, right and bottom edges, in
     * pixels; zeros with gesture navigation. The full-screen controls stay clear of it.
     */
    var buttons by mutableStateOf(NavigationButtons.NONE)
}

/** Reads where the lyrics came from and how their timing was adjusted. */
internal fun studioTimingFrom(data: JSONObject?): StudioTiming {
    val info = data?.optJSONObject("timingInfo")
        ?: return StudioTiming(source = data?.optString("source").orEmpty(), sourceUrl = data?.optString("sourceUrl").orEmpty())
    return StudioTiming(
        trackOffsetMs = info.optInt("trackOffsetMs"),
        autoApplied = info.optBoolean("autoApplied"),
        autoOffsetMs = info.optLong("autoOffsetMs"),
        autoReference = info.optString("autoReference"),
        autoChecked = info.optBoolean("autoChecked"),
        recording = info.optString("recording"),
        recordingDeltaMs = info.optLong("recordingDeltaMs"),
        recordingShiftMs = info.optLong("recordingShiftMs"),
        source = data.optString("source"),
        sourceUrl = data.optString("sourceUrl"),
    )
}

/** The space system navigation buttons take on the screen's edges, in pixels. */
data class NavigationButtons(val left: Int, val right: Int, val bottom: Int) {
    companion object {
        val NONE = NavigationButtons(0, 0, 0)
    }
}

/**
 * The lyrics studio: a Compose renderer with word sweep, lift and glow, pause dots, backing
 * vocals and duet lanes, plus (full screen) a header, transport and a per-song timing panel.
 * Hosted by [SpicyLyrics] through [LyricsSurface], like the Canvas renderer.
 */
class StudioLyricsView(
    context: Context,
    private val inline: Boolean,
    private val bridge: SpicyLyrics.Bridge,
) : FrameLayout(context), LyricsSurface {
    private val state = StudioUiState()
    private var data: JSONObject? = null
    private var seekCount = 0L
    private var lastPosition = 0L
    private var lastSampledAt = 0L
    private var lastPlaying = false
    private var lastCover: String? = null

    /** The decoded cover this view shows, which keeps the shared copy in [lastDecoded] alive. */
    private var decoded: DecodedCover? = null

    /** The artwork cache's blurred bitmap behind [StudioUiState.blurred]. */
    private var blurredSource: android.graphics.Bitmap? = null

    init {
        state.reportScroll = { id, row, offset, top, manual -> bridge.saveStudioRow(id, row, offset, top, manual) }
        val compose = PartialComposeView(context) {
            StudioScreen(state, inline, BridgeActions(bridge, state))
        }
        compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        addView(compose, LayoutParams(-1, -1))
    }

    override fun view(): View = this

    override fun showsSettings(): Boolean = state.menuOpen

    /**
     * On the small card, a press that starts on the full-screen button belongs to that button:
     * the Now Playing list that holds the card is asked not to turn it into a scroll, so a small
     * finger movement during the tap no longer cancels it.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (inline && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN &&
            InlineButtonArea.contains(ev.x, ev.y, width.toFloat(), height.toFloat(), resources.displayMetrics.density)
        ) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun setActive(active: Boolean) {
        state.active = active
    }

    override fun setNavigationButtons(left: Int, right: Int, bottom: Int): Boolean {
        if (inline) return false
        state.buttons = NavigationButtons(left, right, bottom)
        return true
    }

    override fun setLyrics(title: String?, artist: String?, id: String?, data: JSONObject?, isLoading: Boolean, status: String?) {
        state.title = title.orEmpty()
        state.artist = artist.orEmpty()
        val track = id.orEmpty()
        if (track != state.trackId) {
            state.pendingScroll = null
            state.trackId = track
            seekCount++
            // A view that is not active (for example the inline card under full-screen lyrics) may
            // not receive the new song's cover until it is active again, so the previous song's
            // cover, background and highlight colour are dropped rather than shown with new lyrics.
            if (!state.active) {
                lastCover = null
                decoded = null
                state.cover = null
                state.blurred = null
                blurredSource = null
                state.accent = null
            }
        }
        this.data = data
        state.loading = isLoading && data == null
        state.status = status.orEmpty()
        state.timing = studioTimingFrom(data)
        state.translationNote = com.music.spotui.lyrics.LyricsTranslator.note(data?.optJSONObject("translationInfo"))
        rebuild()
    }

    private fun rebuild() {
        val config = state.config
        var lines = parseStudioLines(data, config.romanized)
        if (config.letterCase != StudioPrefs.CASE_AS_WRITTEN) lines = lines.map { it.withCase(config.letterCase) }
        if (config.backing) lines = lines.withBackgroundVocals()
        if (config.dots && lines.any { it.timeMs > 0 }) lines = lines.withInstrumentalGaps()
        state.lines = lines
    }

    override fun configure(json: JSONObject?) {
        if (json == null) return
        val before = state.config
        val next = studioConfigFrom(json)
        if (next == before) return
        state.config = next
        if (before.romanized != next.romanized || before.backing != next.backing || before.dots != next.dots ||
            before.letterCase != next.letterCase
        ) rebuild()
        if (before.offsetMs != next.offsetMs) seekCount++
    }

    override fun setCatalogConnectionState(note: String?, connected: Boolean) {
        if (note.isNullOrEmpty()) return
        state.catalogNote = note
    }

    /**
     * Shows the cover of the playing song. The artwork is decoded and its highlight colour worked
     * out on a background thread; a failed decode clears [lastCover] so the next call tries again.
     */
    override fun setCover(entry: SpicyArt.Entry?) {
        if (entry == null || entry.address == lastCover) return
        val bytes = entry.bytes() ?: return
        val address = entry.address
        lastCover = address
        val blurred = entry.blurred
        // The inline and full screen views of the same song share one decoded cover. A view that
        // was released while the other one covered it shows the cover again at once, without a
        // second decode and without fading in from an empty square.
        lastDecoded?.get()?.takeIf { it.address == address }?.let { shared ->
            show(shared, blurred)
            return
        }
        COVER_WORK.execute {
            val bitmap = runCatching {
                val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }.getOrNull()
            val accent = bitmap?.let { coverAccent(it) }
            post {
                if (lastCover != address) return@post
                if (bitmap == null) {
                    lastCover = null
                    return@post
                }
                val fresh = DecodedCover(address, bitmap.asImageBitmap(), accent?.let { Color(it) })
                lastDecoded = java.lang.ref.WeakReference(fresh)
                show(fresh, blurred)
            }
        }
    }

    /** Shows [cover] with the small blurred copy from the artwork cache. */
    private fun show(cover: DecodedCover, blurred: android.graphics.Bitmap?) {
        decoded = cover
        state.cover = cover.image
        val usable = blurred?.takeUnless { it.isRecycled }
        // The same artwork entry gives the same small copy; wrapping it again would restart the
        // background cross-fade between two identical pictures.
        if (usable == null || usable !== blurredSource) {
            blurredSource = usable
            state.blurred = usable?.asImageBitmap()
        }
        state.accent = cover.accent
    }

    override fun setPlayback(
        positionMs: Long, durationMs: Long, playing: Boolean, hasClockPlaying: Boolean, clockPlaying: Boolean,
        speed: Float, currentTrackId: String?, sampledAt: Long, hostUptime: Long,
    ) {
        val current = currentTrackId.orEmpty()
        // While the player still plays another track (the start of a crossfade, or a skip in
        // progress), the lyrics hold at their start instead of following the old track's clock.
        val matches = current.isEmpty() || state.trackId.isEmpty() || current == state.trackId
        val running = (if (hasClockPlaying) clockPlaying else playing) && matches
        val position = if (matches) positionMs else 0L
        if (lastPlaying && running) {
            val expected = lastPosition + ((sampledAt - lastSampledAt) * speed).toLong()
            if (abs(position - expected) > 1_500) seekCount++
        } else if (abs(position - lastPosition) > 1_500) {
            seekCount++
        }
        lastPosition = position
        lastSampledAt = sampledAt
        lastPlaying = running
        state.durationMs = durationMs
        val offset = state.config.offsetMs
        state.reading = StudioClockReading(
            positionMs = position - offset,
            sampledAtMs = sampledAt.toDouble(),
            discontinuity = (seekCount shl 32) or (offset.toLong() and 0xFFFF_FFFFL),
            isPlaying = running,
        )
        state.isPlaying = running
    }

    override fun restoreScroll(top: Double) {
        state.anchorRow = bridge.studioRow(state.trackId)
        if (top.isFinite()) state.pendingScroll = top.coerceIn(0.0, Int.MAX_VALUE.toDouble())
    }

    /**
     * Called a few seconds after this view stopped being shown. While the window stays visible,
     * for example when the full-screen lyrics cover the inline card, the decoded cover (about
     * 0.4 MB) is kept, so the card shows it in the first frame after it is uncovered. When the
     * window is hidden or the view has left it, the cover is dropped and decoded again on return.
     * The cover address is forgotten in both cases, so the next [setCover] call is not skipped.
     */
    override fun releaseTransientMemory() {
        lastCover = null
        if (isAttachedToWindow && windowVisibility == View.VISIBLE) return
        state.cover = null
        state.blurred = null
        blurredSource = null
        decoded = null
    }

    /** A cover decoded for one song, with its highlight colour. */
    private class DecodedCover(val address: String, val image: ImageBitmap, val accent: Color?)

    private companion object {
        /** One worker for cover decoding, which stops when idle. */
        val COVER_WORK = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue())

        /**
         * The cover decoded last, held weakly: it stays available while a view shows it, and is
         * collected once no view does.
         */
        var lastDecoded: java.lang.ref.WeakReference<DecodedCover>? = null
    }
}

/**
 * A light colour from the cover that reads well on the dark lyrics background: the vibrant
 * swatch where the cover has one, raised to a high lightness. Grey covers give a light grey.
 */
internal fun coverAccent(bitmap: Bitmap): Int? = runCatching {
    val palette = Palette.from(bitmap).maximumColorCount(16).generate()
    val swatch = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.mutedSwatch ?: palette.dominantSwatch
        ?: return@runCatching null
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(swatch.rgb, hsl)
    if (hsl[1] > 0.12f) hsl[1] = hsl[1].coerceIn(0.45f, 0.92f)
    hsl[2] = hsl[2].coerceIn(0.7f, 0.84f)
    ColorUtils.HSLToColor(hsl)
}.getOrNull()

/** What the studio asks of its host. */
internal interface StudioActions {
    fun seek(ms: Long)
    fun action(name: String)
    fun setTiming(track: String, ms: Int)
    /** Saves one lyrics preference and updates the view. */
    fun saveSetting(key: String, value: Any)
    fun importTtml()
    fun removeTtml()
    /** The TTML import state as JSON: imported, busy and a message. */
    fun ttmlStatus(): String
    fun setCatalogKey(key: String)
    fun openCatalogDashboard()
    /** Shows a short message at the top of the lyrics. */
    fun note(message: String)
    /** Applies a Quick look from [StudioPrefs.LOOKS]. */
    fun applyLook(index: Int)
    /** Returns every Studio option to its default. */
    fun resetLook()
}

private fun nowMs(frameNanos: Long): Double {
    val system = System.nanoTime()
    val base = if (abs(system - frameNanos) < 250_000_000L) frameNanos else system
    return (base + (SystemClock.elapsedRealtimeNanos() - system)) / 1_000_000.0
}

@Composable
private fun rememberLyricsClock(state: StudioUiState): LyricsClock {
    val track = state.trackId
    val clock = remember(track) { LyricsClock(Snapshot.withoutReadObservation { state.reading.positionMs }) }
    val engine = remember(track) { StudioLyricClock(clock.positionMs) }
    val running = state.isPlaying && state.active
    LaunchedEffect(engine, state.active) {
        snapshotFlow { state.reading }.collect { reading ->
            engine.observe(reading, SystemClock.elapsedRealtimeNanos() / 1_000_000.0, state.active)?.let { clock.moveTo(it) }
        }
    }
    LaunchedEffect(engine, running) {
        if (!running) return@LaunchedEffect
        engine.restart()
        var drawnAt = 0L
        var moving = true
        // One callback object for every frame, instead of a new one per frame.
        val onFrame: (Long) -> Unit = { frame ->
            moving = clock.moveTo(engine.frame(nowMs(frame), state.reading))
            drawnAt = frame
        }
        while (true) {
            if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) {
                awaitVisible()
                engine.restart()
                continue
            }
            // Between two lines, and in lyrics that are lit line by line, nothing moves for a while.
            if (moving) awaitTextFrame(drawnAt, onFrame) else awaitFrameStep(onFrame = onFrame)
        }
    }
    return clock
}

/** How long the transport stays on screen after a touch when it hides while music plays. */
private const val CONTROLS_HIDE_MS = 3_500L

/** Whether the transport is showing, for the setting that hides it while music plays. */
private class ControlsVisibility {
    var visible by mutableStateOf(true)
    var touchedAt by mutableLongStateOf(0L)

    fun touch() {
        touchedAt = SystemClock.uptimeMillis()
        visible = true
    }
}

@Composable
private fun rememberControlsVisibility(autoHide: Boolean, playing: Boolean, held: Boolean): ControlsVisibility {
    val controls = remember { ControlsVisibility() }
    LaunchedEffect(autoHide, playing, held, controls.touchedAt) {
        controls.visible = true
        if (!autoHide || !playing || held) return@LaunchedEffect
        delay(CONTROLS_HIDE_MS)
        controls.visible = false
    }
    return controls
}

/**
 * Calls [onTouch] for every finger that goes down, and leaves the touch to the content. Only a tap
 * at a height for which [reserved] was true when the finger went down is kept from the content.
 */
private fun Modifier.noticeTouches(onTouch: () -> Unit, reserved: (fromBottom: Float) -> Boolean): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        var kept: PointerInputChange? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.first()
            when (event.type) {
                PointerEventType.Press -> {
                    kept = change.takeIf { event.changes.size == 1 && reserved(size.height - it.position.y) }
                    onTouch()
                }
                PointerEventType.Release -> {
                    val down = kept ?: continue
                    if (change.id == down.id && (change.position - down.position).getDistance() <= viewConfiguration.touchSlop) change.consume()
                    kept = null
                }
            }
        }
    }
}

/**
 * Two-finger resizing of the lyrics. While two fingers are down their touches are taken from
 * the list, so it neither scrolls nor seeks; [onSize] previews each step of 5 % and [onDone]
 * receives the final size.
 */
private fun Modifier.pinchToResize(start: State<Int>, onSize: (Int) -> Unit, onDone: (Int) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var startSpan = 0f
        var base = 0
        var current = -1
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val down = event.changes.filter { it.pressed }
            if (down.isEmpty()) break
            if (down.size < 2) continue
            val span = (down[0].position - down[1].position).getDistance()
            if (startSpan <= 0f) {
                startSpan = span.coerceAtLeast(1f)
                base = start.value
            } else {
                val next = ((base * span / startSpan) / 5f).roundToInt() * 5
                val clamped = next.coerceIn(StudioPrefs.SIZE_RANGE)
                if (clamped != current) {
                    current = clamped
                    onSize(clamped)
                }
            }
            event.changes.forEach { it.consume() }
        }
        if (current > 0) onDone(current)
    }
}

/** The colour of the words being sung: a fixed colour, or the cover colour when one is known. */
internal fun studioHighlight(config: StudioConfig, accent: Color?): Color =
    if (config.highlight == StudioPrefs.HIGHLIGHT_COVER) accent ?: Color.White
    else Color(StudioPrefs.HIGHLIGHT_COLORS[config.highlight.coerceIn(0, StudioPrefs.HIGHLIGHT_COLORS.lastIndex)])

@Composable
private fun StudioScreen(state: StudioUiState, inline: Boolean, actions: StudioActions) {
    val clock = rememberLyricsClock(state)
    var sheetOpen by remember { mutableStateOf(false) }
    var menuLine by remember { mutableStateOf<StudioLine?>(null) }
    val menuOpen = sheetOpen || menuLine != null
    DisposableEffect(menuOpen) {
        state.menuOpen = menuOpen
        onDispose { state.menuOpen = false }
    }
    var pinchSize by remember { mutableStateOf<Int?>(null) }
    val config = state.config
    LaunchedEffect(config.sizePercent) { pinchSize = null }
    val shown = pinchSize?.let { config.copy(sizePercent = it) } ?: config
    val sizeNow = rememberUpdatedState(shown.sizePercent)
    val chrome = rememberLyricsFont()
    val lineFont = remember(chrome, config.font) { lyricFontFamily(config.font, chrome) }
    val highlight by animateColorAsState(studioHighlight(config, state.accent), tween(500), label = "lyricHighlight")
    val playing = state.isPlaying && state.active
    // The screen is kept on by the lyrics host (SpicyLyrics.applyAwake), for every renderer.
    val autoHide = !inline && config.controls == StudioPrefs.CONTROLS_AUTO
    val controls = rememberControlsVisibility(autoHide, playing, menuOpen)
    // While the controls show over the lines (auto-hiding controls), the lines fade out above
    // them instead of running under the seek line and buttons.
    val footerHeight = remember { mutableIntStateOf(0) }
    val footerShown = animateFloatAsState(if (autoHide && controls.visible) 1f else 0f, tween(300), label = "footerBand")
    val footerInset = with(LocalDensity.current) { FOOTER_FADE_OVERLAP.toPx() }
    val ownBackground = config.background != StudioPrefs.BACKGROUND_MOVING || config.darken > 0
    CompositionLocalProvider(LocalStudioFont provides chrome, LocalLyricLineFont provides lineFont) {
        Box(
            Modifier.fillMaxSize()
                .then(if (inline && ownBackground) Modifier.clip(RoundedCornerShape(25.dp)) else Modifier)
                // A tap where the hidden controls are brings them back; it does not play the line there.
                .then(if (autoHide) Modifier.noticeTouches(controls::touch) { footerShown.value == 0f && it <= footerHeight.intValue } else Modifier),
        ) {
            StudioBackground(state, config)
            // With button navigation the background reaches behind the buttons, while the lines
            // and controls stay beside them (left and right) and above them (the footer).
            val density = LocalDensity.current
            val buttons = state.buttons
            val sideStart = with(density) { buttons.left.toDp() }
            val sideEnd = with(density) { buttons.right.toDp() }
            val bottomButtons = with(density) { buttons.bottom.toDp() }
            Column(Modifier.fillMaxSize().padding(start = sideStart, end = sideEnd)) {
                Header(state, inline, config)
                Box(
                    Modifier.weight(1f).fillMaxWidth().then(
                        if (inline || !config.pinch) Modifier
                        else Modifier.pinchToResize(sizeNow, onSize = { pinchSize = it }, onDone = { actions.saveSetting("size", it) }),
                    ),
                ) {
                    StudioLyricsPanel(
                        restoreRow = state.anchorRow,
                restoreTop = state.pendingScroll,
                        restored = { state.pendingScroll = null },
                        saveScroll = state.reportScroll,
                        lines = state.lines,
                        trackKey = state.trackId,
                        clock = clock,
                        isPlaying = state.isPlaying,
                        active = state.active,
                        loading = state.loading,
                        config = shown,
                        inline = inline,
                        footer = if (inline || !config.credits) null else ({ Credits(state, onSettings = { sheetOpen = true }) }),
                        onSeekToLine = { actions.seek(it) },
                        modifier = Modifier.fillMaxSize(),
                        highlight = highlight,
                        onLineMenu = { menuLine = it },
                        clearBottom = { ((footerHeight.intValue - footerInset) * footerShown.value).coerceAtLeast(0f) },
                    )
                    if (state.lines.isEmpty() && !state.loading) EmptyState(state, inline, actions)
                    if (autoHide) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = controls.visible,
                            enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 4 },
                            exit = fadeOut(tween(320)) + slideOutVertically(tween(320)) { it / 4 },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            Footer(
                                state, clock, actions, bottomButtons, onSettings = { sheetOpen = true },
                                modifier = Modifier.onSizeChanged { footerHeight.intValue = it.height },
                            )
                        }
                    }
                    pinchSize?.let { SizeBadge(it, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)) }
                }
                if (inline) InlineFooter(actions) else if (!autoHide) Footer(state, clock, actions, bottomButtons, onSettings = { sheetOpen = true })
            }
            if (!sheetOpen) NotePill(state, Modifier.align(Alignment.TopCenter).padding(top = if (inline) 8.dp else 40.dp))
            menuLine?.let { line ->
                LineMenu(line, state, highlight, actions, onDismiss = { menuLine = null })
            }
            if (sheetOpen) LyricsSheet(state, clock, actions, onDismiss = { sheetOpen = false })
        }
    }
}

/** What is drawn behind the lyrics when the listener picked something other than moving colours. */
@Composable
private fun StudioBackground(state: StudioUiState, config: StudioConfig) {
    when (config.background) {
        StudioPrefs.BACKGROUND_COVER -> {
            Box(Modifier.fillMaxSize().background(Color(0xFF120F17)))
            Crossfade(targetState = state.blurred, animationSpec = tween(600), label = "lyricsCoverBackground") { image ->
                if (image != null) {
                    Image(
                        image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                        colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.35f) }),
                    )
                }
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.5f)))))
        }
        StudioPrefs.BACKGROUND_DARK -> Box(Modifier.fillMaxSize().background(Color(0xFF121016)))
        StudioPrefs.BACKGROUND_BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
    }
    if (config.darken > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = config.darken / 100f)))
}

/** The text size while two fingers resize the lyrics. */
@Composable
private fun SizeBadge(size: Int, modifier: Modifier) {
    Text(
        "$size%",
        style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(13f), fontWeight = FontWeight.Bold),
        color = Color.White,
        modifier = modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/** Converts a size in dp to sp without the system font scale, as the classic screen sizes text in CSS pixels. */
@Composable
internal fun fixedSp(dp: Float): TextUnit = with(LocalDensity.current) { dp.dp.toSp() }

/**
 * The cover art square. The picture is drawn as soon as it is decoded, without a cross-fade: a
 * fade that started while the view was covered or off screen could stay close to transparent,
 * which left an empty square next to the title.
 */
@Composable
private fun CoverArt(cover: ImageBitmap?, size: Dp, radius: Dp, elevation: Dp) {
    Box(
        Modifier.size(size)
            .then(
                if (elevation > 0.dp) {
                    Modifier.shadow(
                        elevation,
                        RoundedCornerShape(radius),
                        ambientColor = Color.Black.copy(alpha = 0.27f),
                        spotColor = Color.Black.copy(alpha = 0.27f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(RoundedCornerShape(radius)).background(Color(0xFF282828)),
    ) {
        if (cover != null) Image(cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** The cover, title and artist at the top: full like the classic lyrics screen, compact, or hidden. */
@Composable
private fun Header(state: StudioUiState, inline: Boolean, config: StudioConfig) {
    val gutter = studioGutter(config.margin, inline)
    when (config.header) {
        StudioPrefs.HEADER_HIDDEN -> {
            Spacer(Modifier.height(if (inline) 10.dp else 30.dp))
            return
        }
        StudioPrefs.HEADER_COMPACT -> {
            CompactHeader(state, inline, gutter)
            return
        }
    }
    val width = LocalConfiguration.current.screenWidthDp.toFloat()
    val art = if (inline) 62f else (width * 0.25f).coerceIn(84f, 112f)
    val radius = if (inline) 13.dp else 19.dp
    val font = LocalStudioFont.current
    Row(
        Modifier.fillMaxWidth().padding(
            start = gutter, end = gutter,
            top = if (inline) 22.dp else 48.dp, bottom = if (inline) 18.dp else 24.dp,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(state.cover, art.dp, radius, 14.dp)
        Spacer(Modifier.width(if (inline) 15.dp else 20.dp))
        Column(Modifier.weight(1f)) {
            val titleSize = if (inline) 17f else (width * 0.055f).coerceIn(18f, 25f)
            Text(
                Lang.name(state.title),
                style = TextStyle(
                    fontFamily = font,
                    fontWeight = FontWeight.Bold,
                    fontSize = fixedSp(titleSize),
                    lineHeight = fixedSp(titleSize * 1.18f),
                    letterSpacing = tightened(fixedSp(-0.35f)),
                ),
                color = Color.White, maxLines = if (inline) 2 else 3, overflow = TextOverflow.Ellipsis,
            )
            Text(
                Lang.name(state.artist),
                style = TextStyle(
                    fontFamily = font,
                    fontSize = fixedSp(if (inline) 12f else 14f),
                    lineHeight = fixedSp(if (inline) 16.8f else 19.6f),
                ),
                color = Color.White.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = if (inline) 6.dp else 8.dp),
            )
        }
    }
}

/** A single row with a small cover, the title and the artist, leaving more room for the lyrics. */
@Composable
private fun CompactHeader(state: StudioUiState, inline: Boolean, gutter: Dp) {
    val font = LocalStudioFont.current
    Row(
        Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = if (inline) 16.dp else 36.dp, bottom = if (inline) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(state.cover, if (inline) 38.dp else 46.dp, 10.dp, 0.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                Lang.name(state.title),
                style = TextStyle(
                    fontFamily = font,
                    fontWeight = FontWeight.Bold,
                    fontSize = fixedSp(if (inline) 14f else 16f),
                    letterSpacing = tightened(fixedSp(-0.2f)),
                ),
                color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                Lang.name(state.artist),
                style = TextStyle(fontFamily = font, fontSize = fixedSp(12f)),
                color = Color.White.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Where the lyrics came from and how their timing was checked, under the last line. */
@Composable
private fun Credits(state: StudioUiState, onSettings: () -> Unit) {
    val timing = state.timing
    val font = LocalStudioFont.current
    val context = LocalContext.current
    val parts = ArrayList<String>()
    if (state.translationNote.isNotEmpty()) parts += state.translationNote
    timingNotes(timing).forEach { parts += it }
    val noteStyle = TextStyle(fontFamily = font, fontSize = fixedSp(12f), fontWeight = FontWeight.Bold)
    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp)) {
        if (timing.source.isNotEmpty()) {
            val link = timing.sourceUrl.takeIf { it.startsWith("https://") }
            Text(
                Lang.format("Lyrics from {}", timing.source),
                style = if (link == null) noteStyle else noteStyle.copy(textDecoration = TextDecoration.Underline),
                color = Color.White.copy(alpha = if (link == null) 0.5f else 0.62f),
                modifier = Modifier.padding(vertical = 2.dp).then(
                    if (link == null) Modifier else Modifier.clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    },
                ),
            )
        }
        parts.forEach {
            Text(it, style = noteStyle, color = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 2.dp))
        }
        Text(
            "Lyrics settings",
            style = TextStyle(fontFamily = font, fontSize = fixedSp(13f), fontWeight = FontWeight.Bold),
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.09f))
                .clickable(onClick = onSettings).padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Plain sentences describing the timing work done for the shown lyrics. */
internal fun timingNotes(timing: StudioTiming): List<String> {
    val notes = ArrayList<String>()
    when {
        timing.autoApplied -> notes += "Timing matched to ${timing.autoReference.ifEmpty { "the recording" }} (${seconds(timing.autoOffsetMs, signed = true)})"
        timing.autoChecked && timing.autoReference.isNotEmpty() -> notes += "Timing checked against ${timing.autoReference}"
    }
    when (timing.recording) {
        "aligned" -> notes += "Aligned to this recording (${seconds(timing.recordingShiftMs, signed = true)})"
        // Two complete sentences, so that each is found in the language tables.
        "differs" -> {
            val difference = seconds(abs(timing.recordingDeltaMs), signed = false)
            notes += if (timing.recordingDeltaMs > 0) {
                "This recording is $difference longer than the catalog version, so the timing may be off"
            } else {
                "This recording is $difference shorter than the catalog version, so the timing may be off"
            }
        }
    }
    if (timing.trackOffsetMs != 0) notes += "Your timing for this song: ${seconds(timing.trackOffsetMs.toLong(), signed = true)}"
    return notes
}

@Composable
private fun EmptyState(state: StudioUiState, inline: Boolean, actions: StudioActions) {
    val font = LocalStudioFont.current
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            state.status.ifEmpty { "No lyrics for this song yet" },
            style = TextStyle(fontFamily = font, fontSize = fixedSp(if (inline) 15f else 18f), fontWeight = FontWeight.Bold),
            color = Color.White.copy(alpha = 0.75f),
        )
        Text(
            "Try again",
            style = TextStyle(fontFamily = font, fontSize = fixedSp(13f), fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.padding(top = 14.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.16f))
                .clickable { actions.action("retry") }.padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun NotePill(state: StudioUiState, modifier: Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(state.noteSerial) {
        if (state.noteSerial == 0) return@LaunchedEffect
        shown = true
        delay(3_000)
        shown = false
    }
    AnimatedVisibility(visible = shown, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Text(
            state.note,
            style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(12f), fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

/** Icons of the classic lyrics screen, as 24-unit SVG paths. */
private object Glyphs {
    const val SETTINGS = "M4 7h16M4 17h16"
    const val PREVIOUS = "M5 5h2v14H5zM19 5v14L8 12z"
    const val NEXT = "M17 5h2v14h-2zM5 5v14l11-7z"
    const val PLAY = "M8 5v14l11-7z"
    const val PAUSE = "M6 5h4v14H6zm8 0h4v14h-4z"
    const val COLLAPSE = "M3 8h5V3m8 0v5h5M8 21v-5H3m18 0h-5v5"
    const val EXPAND = "M8 3H3v5m13-5h5v5M3 16v5h5m13-5v5h-5"
}

private val glyphCache = HashMap<String, Path>()

private fun glyph(d: String): Path = glyphCache.getOrPut(d) { com.music.spotui.ui.components.svgPathNodes(d).toPath() }

/** Draws a 24-unit glyph scaled to the canvas, filled or stroked 2 units wide with round ends. */
private fun DrawScope.drawGlyph(d: String, color: Color, fill: Boolean) {
    val unit = size.minDimension / 24f
    scale(unit, unit, pivot = Offset.Zero) {
        if (fill) drawPath(glyph(d), color)
        else drawPath(glyph(d), color, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun DrawScope.drawSettingsGlyph(color: Color) {
    drawGlyph(Glyphs.SETTINGS, color, fill = false)
    val unit = size.minDimension / 24f
    for ((x, y) in listOf(9f to 7f, 15f to 17f)) {
        drawCircle(Color.Transparent, radius = 3f * unit, center = Offset(x * unit, y * unit), blendMode = BlendMode.Clear)
        drawCircle(color, radius = 3f * unit, center = Offset(x * unit, y * unit), style = Stroke(2f * unit))
    }
}

@Composable
private fun GlyphButton(
    description: String,
    box: Dp,
    iconSize: Dp,
    alpha: Float = 1f,
    background: Color = Color.Transparent,
    touch: Dp = box,
    onClick: () -> Unit,
    icon: DrawScope.(Color) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.92f else 1f, tween(120), label = "glyphPress")
    // The tap area can be larger than the drawn circle ([touch] around [box]).
    Box(
        Modifier.size(maxOf(touch, box))
            .clickable(interactionSource = interaction, indication = null, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(box)
                .graphicsLayer {
                    scaleX = press
                    scaleY = press
                }
                .clip(CircleShape).background(background)
                .background(if (pressed) Color.White.copy(alpha = 0.08f) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            val layer = Modifier.size(iconSize).graphicsLayer {
                this.alpha = alpha
                compositingStrategy = CompositingStrategy.Offscreen
            }
            Canvas(layer) { icon(Color.White) }
        }
    }
}

/** How far into the top of the controls the lines may still fade (see [StudioScreen]). */
private val FOOTER_FADE_OVERLAP = 20.dp

/** Screens shorter than this (in dp) get the smaller full-screen transport. */
private const val COMPACT_FOOTER_HEIGHT_DP = 680

/** The seek line, times and transport of the classic lyrics screen. */
@Composable
private fun Footer(
    state: StudioUiState,
    clock: LyricsClock,
    actions: StudioActions,
    bottomButtons: Dp,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = state.durationMs
    // The line starts under the elapsed time, which is on the right in a right-to-left layout.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var dragging by remember(state.trackId) { mutableStateOf(false) }
    val dragFraction = remember(state.trackId) { mutableFloatStateOf(0f) }
    val currentSecond = rememberSongSecond(clock, state.config.offsetMs)
    // The seek line follows the song in steps too small to see, so it is redrawn a few times a
    // second instead of on every frame.
    val screenWidth = LocalWindowInfo.current.containerSize.width
    val seekPosition = rememberClockValue(clock, state.config.offsetMs, duration, screenWidth) { now ->
        seekLinePosition(now + state.config.offsetMs, duration, screenWidth)
    }
    val font = LocalStudioFont.current
    val timeStyle = TextStyle(fontFamily = font, fontSize = fixedSp(10f), fontFeatureSettings = "tnum")
    val gutter = studioGutter(state.config.margin, inline = false)
    // Short screens (480x800 phones and similar) get a smaller transport, so it covers fewer lines.
    val compact = LocalConfiguration.current.screenHeightDp < COMPACT_FOOTER_HEIGHT_DP
    val overLines = state.config.controls == StudioPrefs.CONTROLS_AUTO
    // Over the lyrics (when the controls hide while playing) the lines fade out above the
    // controls (StudioScreen), and a darker shade keeps the transport readable on any background.
    val shade = if (overLines) {
        Brush.verticalGradient(0f to Color.Transparent, 0.35f to Color(0x990B0910), 1f to Color(0xD90B0910))
    } else {
        Brush.verticalGradient(listOf(Color.Transparent, Color(0x50100D19)))
    }
    val playSize = if (compact) 56.dp else 64.dp
    val sideButton = if (compact) 40.dp else 44.dp
    val stepButton = if (compact) 42.dp else 45.dp
    Column(
        modifier.fillMaxWidth()
            .background(shade)
            .padding(
                start = gutter,
                end = gutter,
                top = if (overLines) (if (compact) 30.dp else 40.dp) else 20.dp,
                bottom = (if (compact) 14.dp else 24.dp) + bottomButtons,
            ),
    ) {
        Row(Modifier.fillMaxWidth()) {
            TimeLabel(currentSecond, state, dragging, dragFraction, timeStyle)
            Spacer(Modifier.weight(1f))
            Text(clockText(duration), style = timeStyle, color = Color.White.copy(alpha = 0.54f))
        }
        Canvas(
            Modifier.fillMaxWidth().height(25.dp)
                .semantics {
                    contentDescription = Lang.t("Playback position")
                    if (duration > 0) {
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            (currentSecond.longValue * 1000f).coerceAtMost(duration.toFloat()), 0f..duration.toFloat(),
                        )
                        setProgress { position ->
                            actions.seek(position.toLong() - state.config.offsetMs)
                            true
                        }
                    }
                }
                .pointerInput(state.trackId, duration, rtl) {
                    detectTapGestures { offset ->
                        val at = (offset.x / size.width).let { if (rtl) 1f - it else it }
                        if (duration > 0) actions.seek((at * duration).toLong() - state.config.offsetMs)
                    }
                }
                .pointerInput(state.trackId, duration, rtl) {
                    fun at(x: Float) = (x / size.width).coerceIn(0f, 1f).let { if (rtl) 1f - it else it }
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragFraction.floatValue = at(it.x)
                        },
                        onDragEnd = {
                            dragging = false
                            if (duration > 0) actions.seek((dragFraction.floatValue * duration).toLong() - state.config.offsetMs)
                        },
                        onDragCancel = { dragging = false },
                    ) { change, _ -> dragFraction.floatValue = at(change.position.x) }
                },
        ) {
            val unit = size.height / 25f
            val position = seekPosition.longValue
            val fraction = if (dragging) dragFraction.floatValue else if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            val y = size.height / 2f
            val start = 4f * unit
            val end = size.width - 4f * unit
            val from = if (rtl) end else start
            val x = if (rtl) end - (end - start) * fraction else start + (end - start) * fraction
            drawLine(Color.White.copy(alpha = 0.22f), Offset(start, y), Offset(end, y), 3f * unit, StrokeCap.Round)
            drawLine(Color.White.copy(alpha = 0.93f), Offset(from, y), Offset(x, y), 3f * unit, StrokeCap.Round)
            drawCircle(Color.White, radius = (if (dragging) 6f else 4f) * unit, center = Offset(x, y))
        }
        Row(Modifier.fillMaxWidth().padding(top = if (compact) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton("Lyrics settings", sideButton, 24.dp, alpha = 0.65f, onClick = onSettings) { drawSettingsGlyph(it) }
            Spacer(Modifier.weight(1f))
            GlyphButton("Previous track", stepButton, 24.dp, onClick = { actions.action("previous") }) { drawGlyph(Glyphs.PREVIOUS, it, fill = true) }
            Spacer(Modifier.width(12.dp))
            val playing = state.isPlaying
            Box(
                Modifier.size(playSize).shadow(
                    16.dp,
                    CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.13f),
                    spotColor = Color.Black.copy(alpha = 0.13f),
                )
                    .clip(CircleShape).background(Color.White.copy(alpha = 0.93f))
                    .clickable(onClickLabel = if (playing) "Pause" else "Play") { actions.action("play") }
                    .semantics { contentDescription = if (playing) "Pause" else "Play" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(if (compact) 24.dp else 28.dp)) {
                    drawGlyph(if (playing) Glyphs.PAUSE else Glyphs.PLAY, Color(0xFF2C1826), fill = true)
                }
            }
            Spacer(Modifier.width(12.dp))
            GlyphButton("Next track", stepButton, 24.dp, onClick = { actions.action("next") }) { drawGlyph(Glyphs.NEXT, it, fill = true) }
            Spacer(Modifier.weight(1f))
            GlyphButton("Return to player", sideButton, 24.dp, alpha = 0.65f, onClick = { actions.action("fullscreen") }) {
                drawGlyph(Glyphs.COLLAPSE, it, fill = false)
            }
        }
    }
}

/**
 * The small card's only control: open the lyrics full screen. The round button is drawn at
 * 36 dp, inside a 48 dp area that takes the tap, so a tap just beside the circle still counts.
 */
@Composable
private fun InlineFooter(actions: StudioActions) {
    Row(
        Modifier.fillMaxWidth().padding(
            start = 8.dp, end = InlineButtonArea.END_DP.dp - 6.dp, top = 0.dp, bottom = InlineButtonArea.BOTTOM_DP.dp - 6.dp,
        ),
        horizontalArrangement = Arrangement.End,
    ) {
        GlyphButton(
            "Open full screen lyrics", 36.dp, 24.dp, background = Color.White.copy(alpha = 0.08f),
            touch = 48.dp, onClick = { actions.action("expand") },
        ) {
            drawGlyph(Glyphs.EXPAND, it, fill = false)
        }
    }
}

/**
 * Where the small card's full-screen button sits, measured from the card's bottom-right corner,
 * and the area around it in which a press is kept for the button.
 */
internal object InlineButtonArea {
    /** Space between the button's circle and the card's right edge, in dp. */
    const val END_DP = 14f
    /** Space between the button's circle and the card's bottom edge, in dp. */
    const val BOTTOM_DP = 12f
    /** Size of the corner square in which a press is kept for the button, in dp. */
    const val CLAIM_DP = 72f

    /** True when ([x], [y]) in a card of [width] by [height] pixels lies in the button's corner. */
    fun contains(x: Float, y: Float, width: Float, height: Float, density: Float): Boolean {
        if (width <= 0f || height <= 0f) return false
        val claim = CLAIM_DP * density
        return x >= width - claim && x <= width && y >= height - claim && y <= height
    }
}

/** The second of the song that is playing, for a position shown [offsetMs] earlier. */
@Composable
private fun rememberSongSecond(clock: LyricsClock, offsetMs: Int): LongState =
    rememberClockValue(clock, offsetMs) { (it + offsetMs).coerceAtLeast(0L) / 1000L }

/**
 * [positionMs] rounded down to a step that moves the handle of a seek line by at most half a pixel,
 * for a song of [durationMs] and a line no wider than [widthPx].
 */
internal fun seekLinePosition(positionMs: Long, durationMs: Long, widthPx: Int): Long {
    val step = durationMs / (widthPx.coerceAtLeast(1) * 2L)
    return if (step <= 1L) positionMs else Math.floorDiv(positionMs, step) * step
}

@Composable
private fun TimeLabel(second: LongState, state: StudioUiState, dragging: Boolean, fraction: FloatState, style: TextStyle) {
    val shown = if (dragging) (fraction.floatValue * state.durationMs).toLong() / 1000L else second.longValue
    Text(clockText(shown * 1000L), style = style, color = Color.White.copy(alpha = 0.54f))
}

internal fun clockText(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
}

internal fun seconds(ms: Long, signed: Boolean): String {
    val value = String.format(Locale.ROOT, "%.1f s", abs(ms) / 1000f)
    if (!signed) return value
    return when {
        ms > 0 -> "$value later"
        ms < 0 -> "$value earlier"
        else -> "on time"
    }
}
