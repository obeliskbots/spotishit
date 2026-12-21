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

package com.music.spotui.ui.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.music.spotui.MainActivity
import com.music.spotui.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the home screen widgets and keeps their stored state current.
 *
 * PlaybackService reports track, play-state, queue and artwork changes through [update], the
 * Library reports its shortcuts through [WidgetState.saveLibrary] and the Home feed through
 * [WidgetFeed.homeLoaded]. Each change redraws the widgets from the stored state on a background
 * thread. Each widget is drawn with the layout that suits its current size (see
 * [WidgetLayoutRules]) and its style (see [WidgetConfig]).
 *
 * While music plays, the screen is on and Spotishit's own screen is not in front, the progress bars
 * move with small partial updates that carry no images; nothing moves while the screen is off,
 * playback is paused or the app covers the launcher.
 */
object SpotishitWidgets {
    /**
     * Session command sent by the play button of widgets drawn by earlier versions. PlaybackService
     * toggles playback when it receives it, from a controller of its own package only.
     */
    const val TOGGLE_COMMAND = "com.music.spotui.widget.TOGGLE"

    /** Broadcast that redraws the widgets when the greeting or the part of the day changes. */
    internal const val ACTION_REFRESH = "com.music.spotui.widget.REFRESH"

    private const val TAG = "SpotishitWidgets"

    /**
     * Longest time a new track waits for its cover before the widget is drawn without it. Covers
     * the app has shown are usually on disk already and arrive well within it.
     */
    private const val ART_WAIT_MS = 300L

    /** Waits before each new attempt to load the current track's cover after a failure. */
    private val ART_RETRY_MS = longArrayOf(2_000L, 6_000L, 15_000L, 40_000L)

    /** How often the ticker compares the widgets with the live state while nothing else needs it. */
    private const val WATCH_MS = 1_500L

    /** How often the ticker compares the widgets with the live state while playback is paused. */
    private const val PAUSED_WATCH_MS = 5_000L

    /** How far back [smoothPosition] looks, how far it may run ahead of a reading, and the drop that restarts it. */
    /** The share of the strip's text width that one lyric part may measure in this process. */
    private const val STRIP_LYRIC_FIT = 0.86f

    private const val CLOCK_WINDOW_MS = 2_000L
    private const val CLOCK_STEP_MS = 350L
    private const val CLOCK_JUMP_MS = 400L

    /** A cover that failed to download is not tried again for this long. */
    private const val RETRY_FETCH_MS = 10L * 60L * 1000L

    /** Hours at which the greeting or the part of the day changes. */
    private val BOUNDARY_HOURS = intArrayOf(4, 5, 8, 12, 17, 21, 22)

    private val BG = intArrayOf(R.drawable.wgt_bg_r0, R.drawable.wgt_bg_r1, R.drawable.wgt_bg_r2, R.drawable.wgt_bg_r3, R.drawable.wgt_bg_r4)
    private val GRAD = intArrayOf(R.drawable.wgt_grad_r0, R.drawable.wgt_grad_r1, R.drawable.wgt_grad_r2, R.drawable.wgt_grad_r3, R.drawable.wgt_grad_r4)
    private val RADII = intArrayOf(0, 8, 16, 24, 32)

    private class Row(val root: Int, val art: Int, val title: Int, val sub: Int, val go: Int)
    private class Pill(val root: Int, val bg: Int, val art: Int, val name: Int)
    private class Tile(val root: Int, val art: Int, val name: Int)
    private class Shelf(val root: Int, val label: Int, val tiles: List<Tile>)

    private val ROWS = listOf(
        Row(R.id.wgt_row0, R.id.wgt_row0_art, R.id.wgt_row0_title, R.id.wgt_row0_sub, R.id.wgt_row0_go),
        Row(R.id.wgt_row1, R.id.wgt_row1_art, R.id.wgt_row1_title, R.id.wgt_row1_sub, R.id.wgt_row1_go),
        Row(R.id.wgt_row2, R.id.wgt_row2_art, R.id.wgt_row2_title, R.id.wgt_row2_sub, R.id.wgt_row2_go),
        Row(R.id.wgt_row3, R.id.wgt_row3_art, R.id.wgt_row3_title, R.id.wgt_row3_sub, R.id.wgt_row3_go),
        Row(R.id.wgt_row4, R.id.wgt_row4_art, R.id.wgt_row4_title, R.id.wgt_row4_sub, R.id.wgt_row4_go),
        Row(R.id.wgt_row5, R.id.wgt_row5_art, R.id.wgt_row5_title, R.id.wgt_row5_sub, R.id.wgt_row5_go),
    )
    private val PILL_ROWS = intArrayOf(R.id.wgt_pills_row0, R.id.wgt_pills_row1, R.id.wgt_pills_row2)
    private val PILLS = listOf(
        Pill(R.id.wgt_pill0, R.id.wgt_pill0_bg, R.id.wgt_pill0_art, R.id.wgt_pill0_name),
        Pill(R.id.wgt_pill1, R.id.wgt_pill1_bg, R.id.wgt_pill1_art, R.id.wgt_pill1_name),
        Pill(R.id.wgt_pill2, R.id.wgt_pill2_bg, R.id.wgt_pill2_art, R.id.wgt_pill2_name),
        Pill(R.id.wgt_pill3, R.id.wgt_pill3_bg, R.id.wgt_pill3_art, R.id.wgt_pill3_name),
        Pill(R.id.wgt_pill4, R.id.wgt_pill4_bg, R.id.wgt_pill4_art, R.id.wgt_pill4_name),
        Pill(R.id.wgt_pill5, R.id.wgt_pill5_bg, R.id.wgt_pill5_art, R.id.wgt_pill5_name),
    )
    private val SHELVES = listOf(
        Shelf(
            R.id.wgt_secA, R.id.wgt_secA_label,
            listOf(
                Tile(R.id.wgt_secA_t0, R.id.wgt_secA_t0_art, R.id.wgt_secA_t0_name),
                Tile(R.id.wgt_secA_t1, R.id.wgt_secA_t1_art, R.id.wgt_secA_t1_name),
                Tile(R.id.wgt_secA_t2, R.id.wgt_secA_t2_art, R.id.wgt_secA_t2_name),
                Tile(R.id.wgt_secA_t3, R.id.wgt_secA_t3_art, R.id.wgt_secA_t3_name),
                Tile(R.id.wgt_secA_t4, R.id.wgt_secA_t4_art, R.id.wgt_secA_t4_name),
                Tile(R.id.wgt_secA_t5, R.id.wgt_secA_t5_art, R.id.wgt_secA_t5_name),
            ),
        ),
        Shelf(
            R.id.wgt_secB, R.id.wgt_secB_label,
            listOf(
                Tile(R.id.wgt_secB_t0, R.id.wgt_secB_t0_art, R.id.wgt_secB_t0_name),
                Tile(R.id.wgt_secB_t1, R.id.wgt_secB_t1_art, R.id.wgt_secB_t1_name),
                Tile(R.id.wgt_secB_t2, R.id.wgt_secB_t2_art, R.id.wgt_secB_t2_name),
                Tile(R.id.wgt_secB_t3, R.id.wgt_secB_t3_art, R.id.wgt_secB_t3_name),
                Tile(R.id.wgt_secB_t4, R.id.wgt_secB_t4_art, R.id.wgt_secB_t4_name),
                Tile(R.id.wgt_secB_t5, R.id.wgt_secB_t5_art, R.id.wgt_secB_t5_name),
            ),
        ),
    )

    /** The three widget providers and the kind each one draws. */
    private val PROVIDERS: List<Pair<Class<out AppWidgetProvider>, WidgetKind>> = listOf(
        CompactWidget::class.java to WidgetKind.PLAYER,
        LibraryWidget::class.java to WidgetKind.FOR_YOU,
        CoverWidget::class.java to WidgetKind.COVER,
    )

    /**
     * True while PlaybackService is alive in this process. A force-stop kills the process without
     * running onDestroy, so a stored "playing" flag is shown only when this flag is set.
     */
    @Volatile
    private var serviceAlive = false

    /** Draws widgets, loads images and reads the history files, one job at a time. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { job ->
        Thread(job, "spotishit-widgets").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val main = Handler(Looper.getMainLooper())
    private val renderQueued = AtomicBoolean(false)
    private val fetching = ConcurrentHashMap.newKeySet<String>()
    private val failedFetches = ConcurrentHashMap<String, Long>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var themeLoaded = false

    /** Playback position as last read on the main thread, and when it was read. */
    @Volatile
    private var positionMs = 0L

    @Volatile
    private var durationMs = 0L

    @Volatile
    private var positionAt = 0L

    /** [positionAt] in [SystemClock.uptimeMillis] time, which the main thread's handler uses. */
    private var positionUptime = 0L

    /** The position the player last reported, before [smoothPosition]; for the timing trace. */
    private var reportedMs = 0L

    /**
     * What each placed widget was last drawn with, for the progress and lyrics updates. [lyrics]
     * is [LYRICS_NONE], [LYRICS_LINE] (the one-row player: one line, long lines split into parts
     * [lyricWidthPx] wide at [lyricTextPx]) or [LYRICS_BLOCK] (the current line with the next one
     * below). [page], [key] and [sung] record what the lyrics pages show now, so an update only
     * sends a change and a new line animates in on the other page.
     */
    private class Drawn(
        val layoutId: Int,
        val progress: Boolean,
        val times: Boolean,
        val lyrics: Int,
        val lit: Int,
        val dim: Int,
        val lyricWidthPx: Float,
        val lyricTextPx: Float,
    ) {
        var page = 0
        var key = ""
        var sung = Int.MIN_VALUE
        private var partsOf = -1
        private val parts = HashMap<Int, List<WidgetLyrics.Part>>()
        private val paint by lazy {
            android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = lyricTextPx
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }
        }

        /** The parts of line [index] that fit this widget's lyrics line. */
        fun parts(index: Int, line: WidgetLyrics.Line): List<WidgetLyrics.Part> {
            val generation = WidgetLyrics.generation
            if (partsOf != generation) {
                parts.clear()
                partsOf = generation
            }
            return parts.getOrPut(index) { WidgetLyrics.split(line) { paint.measureText(it) <= lyricWidthPx } }
        }

        /** Takes over what the lyrics pages show from the widget's previous drawing with the same layout. */
        fun continueFrom(previous: Drawn?) {
            if (previous == null || previous.layoutId != layoutId || previous.lyrics != lyrics) return
            page = previous.page
            key = previous.key
        }
    }

    private const val LYRICS_NONE = 0
    private const val LYRICS_LINE = 1
    private const val LYRICS_BLOCK = 2

    /** [Drawn.key] while the lyrics are hidden. */
    private const val HIDDEN = "hidden"

    private val drawn = ConcurrentHashMap<Int, Drawn>()

    /**
     * The playback state as the app shows it, read on the main thread: whether it plays (the app's
     * own play state, or the AI DJ talking), the song, and the DJ's state and words.
     */
    private class Live(val playing: Boolean, val songId: Int, val djActive: Boolean, val djTalking: Boolean, val caption: String) {
        val signature: String get() = "$playing|$songId|$djActive|$djTalking|$caption"
    }

    @Volatile
    private var live: Live? = null

    /** The [Live.signature] the widgets were last drawn with, and when; the ticker compares it with the live state. */
    @Volatile
    private var drawnSignature = ""

    @Volatile
    private var renderedAt = 0L

    /** Downloads covers, so that a slow download never holds up a redraw. */
    private val artWorker: ExecutorService = Executors.newSingleThreadExecutor { job ->
        Thread(job, "spotishit-widget-art").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    private var tickerRunning = false
    private var screenReceiver: BroadcastReceiver? = null
    private var likedListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // ---------------------------------------------------------------------------------------
    // State reported by playback
    // ---------------------------------------------------------------------------------------

    /**
     * Records the playback state reported by PlaybackService and redraws the widgets. A snapshot
     * without a title only clears the playing flag, so the last track stays on the widgets.
     * Called on the main thread.
     */
    internal fun update(context: Context, snapshot: WidgetSnapshot) {
        val app = context.applicationContext
        attach(app)
        serviceAlive = true
        val prefs = WidgetState.prefs(app)
        val hasTrack = snapshot.title.isNotBlank()
        val artChanged = hasTrack && prefs.getString(WidgetState.KEY_ART_URL, "") != snapshot.art
        val editor = prefs.edit()
            .putBoolean(WidgetState.KEY_PLAYING, hasTrack && snapshot.playing)
            .putBoolean(WidgetState.KEY_PREPARING, snapshot.preparing)
        if (hasTrack) {
            editor
                .putString(WidgetState.KEY_TITLE, snapshot.title)
                .putString(WidgetState.KEY_ARTIST, snapshot.artist)
                .putString(WidgetState.KEY_ART_URL, snapshot.art)
                .putBoolean(WidgetState.KEY_PREVIOUS, snapshot.hasPrevious)
                .putBoolean(WidgetState.KEY_LIKED, snapshot.liked)
                .putBoolean(WidgetState.KEY_SHUFFLE, snapshot.shuffle)
                .putString(WidgetState.KEY_REPEAT, snapshot.repeat)
                .putString(WidgetState.KEY_TRACK_ID, snapshot.trackId)
                .putInt(KEY_SONG_ID, snapshot.songId)
                .putString(WidgetState.KEY_NEXT, WidgetState.encode(snapshot.next).toString())
        }
        if (artChanged) {
            editor.putString(WidgetState.KEY_ART_FILE, "")
            if (snapshot.art.isBlank()) {
                editor
                    .putInt(WidgetState.KEY_TOP, WidgetRules.DEFAULT_TOP)
                    .putInt(WidgetState.KEY_BOTTOM, WidgetRules.DEFAULT_BOTTOM)
                    .putInt(WidgetState.KEY_ACCENT, 0)
            }
        }
        editor.apply()
        capturePosition()
        ensureLyrics(app)
        if (artChanged && snapshot.art.isNotBlank()) {
            loadTrackArt(app)
            requestRender(app, ART_WAIT_MS)
        } else {
            requestRender(app)
        }
        updateTicker(app)
    }

    /**
     * Called when the media session's player starts or stops playing. The widgets show the app's
     * own play state, which the service updates right after this call, so the state is read on the
     * next turn of the main thread. A restored session starts asynchronously, so this is also how
     * the widgets learn that it plays.
     */
    @Suppress("UNUSED_PARAMETER")
    fun playingChanged(context: Context, playing: Boolean) {
        val app = context.applicationContext
        attach(app)
        serviceAlive = true
        main.post {
            capturePosition()
            WidgetState.prefs(app).edit()
                .putBoolean(WidgetState.KEY_PLAYING, live?.playing ?: playing)
                .putLong(WidgetState.KEY_POSITION, positionMs)
                .putLong(WidgetState.KEY_DURATION, durationMs)
                .apply()
            ensureLyrics(app)
            requestRender(app)
            updateTicker(app)
        }
    }

    /** The AI DJ started, stopped, began or ended a talk, or changed what it says. Main thread. */
    private fun djChanged(app: Context) {
        if (!serviceAlive) return
        capturePosition()
        requestRender(app)
        updateTicker(app)
    }

    /**
     * Loads the current track's synced lyrics when a placed widget shows them. Needs the track
     * length, so it is called again by the ticker until the player knows it. Main thread only.
     */
    private fun ensureLyrics(app: Context) {
        if (durationMs <= 0L) return
        val prefs = WidgetState.prefs(app)
        val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
        if (title.isBlank()) return
        val trackId = prefs.getString(WidgetState.KEY_TRACK_ID, "").orEmpty()
        val artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty()
        // The ticker calls this many times a second while lyrics move; ask only once per track.
        val ask = "$trackId|$title|$artist"
        if (ask == lyricsAsked) return
        val manager = AppWidgetManager.getInstance(app)
        val wanted = placed(app, manager).any { (id, _) -> WidgetConfig.load(app, id).lyrics }
        if (!wanted) return
        lyricsAsked = ask
        WidgetLyrics.want(app, trackId, title, artist, durationMs) { requestRender(app) }
    }

    /** The track whose lyrics were last asked for. Main thread only. */
    private var lyricsAsked = ""

    /**
     * Better lyrics were stored for the playing track. Asks again, keeping the lines shown, only
     * when a placed widget still shows lyrics and the track the widget shows is the one already
     * loaded. Returns whether it asked. Main thread only.
     */
    fun lyricsStored(context: Context): Boolean {
        val app = context.applicationContext
        if (durationMs <= 0L) return false
        val prefs = WidgetState.prefs(app)
        val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
        if (title.isBlank()) return false
        val trackId = prefs.getString(WidgetState.KEY_TRACK_ID, "").orEmpty()
        val artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty()
        val manager = AppWidgetManager.getInstance(app)
        if (placed(app, manager).none { (id, _) -> WidgetConfig.load(app, id).lyrics }) return false
        return WidgetLyrics.reload(app, trackId, title, artist, durationMs) { requestRender(app) }
    }

    /** Records that playback has stopped, for example when PlaybackService shuts down, and redraws the widgets. */
    fun playbackStopped(context: Context) {
        val app = context.applicationContext
        capturePosition()
        serviceAlive = false
        WidgetState.prefs(app).edit()
            .putBoolean(WidgetState.KEY_PLAYING, false)
            .putBoolean(WidgetState.KEY_PREPARING, false)
            .putLong(WidgetState.KEY_POSITION, positionMs)
            .putLong(WidgetState.KEY_DURATION, durationMs)
            .apply()
        stopTicker()
        requestRender(app)
    }

    /** The suggestions or Library shortcuts changed; redraws and loads any new covers. */
    internal fun feedChanged(context: Context) = requestRender(context.applicationContext)

    /** The widget style changed in Settings or for one widget; redraws every widget. */
    internal fun styleChanged(context: Context) {
        WidgetArt.clearMemory()
        main.post { lyricsAsked = "" }
        val app = context.applicationContext
        requestRender(app)
        main.post { updateTicker(app) }
    }

    /**
     * Brings everything up to date: works out the picks when they are stale, redraws, loads the
     * covers and schedules the next greeting change. Called when the launcher asks for an update,
     * after a reboot and at the greeting changes. [done] runs on the worker afterwards.
     */
    internal fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        attach(app)
        worker.execute {
            try {
                if (hasWidgets(app)) {
                    if (WidgetFeed.picksStale(app)) WidgetFeed.refreshPicks(app)
                    val prefs = WidgetState.prefs(app)
                    val url = prefs.getString(WidgetState.KEY_ART_URL, "").orEmpty()
                    if (url.isNotBlank() && prefs.getString(WidgetState.KEY_ART_FILE, "").isNullOrBlank()) {
                        storeTrackArt(app, url)
                    }
                    renderAllNow(app)
                    scheduleRefresh(app)
                    pruneImages(app)
                }
            } catch (error: Exception) {
                Log.w(TAG, "The widgets could not be refreshed", error)
            } finally {
                done()
            }
        }
    }

    /** Draws one widget, for example after the launcher resized it. */
    internal fun render(context: Context, widgetId: Int) {
        val app = context.applicationContext
        attach(app)
        worker.execute {
            val manager = AppWidgetManager.getInstance(app)
            val kind = kindOf(manager, widgetId) ?: return@execute
            val generation = Api.HomeCache.generation()
            val model = loadModel(app)
            val wanted = LinkedHashSet<String>()
            // A draw that spans an account change is replaced by a full redraw.
            if (!draw(app, manager, widgetId, kind, model, wanted, generation)) {
                requestRender(app)
                return@execute
            }
            fetchCovers(app, wanted)
            main.post { updateTicker(app) }
        }
    }

    /** Forgets the removed widgets. */
    internal fun removed(context: Context, widgetIds: IntArray) {
        widgetIds.forEach { drawn.remove(it) }
        WidgetConfig.forget(context.applicationContext, widgetIds)
    }

    /** True when at least one Spotishit widget is on a home screen. */
    fun hasWidgets(context: Context): Boolean = placed(context, AppWidgetManager.getInstance(context)).isNotEmpty()

    /** The placed widgets, with their kinds. */
    internal fun placed(context: Context, manager: AppWidgetManager): List<Pair<Int, WidgetKind>> =
        PROVIDERS.flatMap { (provider, kind) ->
            runCatching { manager.getAppWidgetIds(ComponentName(context, provider)).toList() }
                .getOrDefault(emptyList())
                .map { it to kind }
        }

    /** The kind and current size in dp of a placed widget, or null when it is not one of ours. */
    internal fun describe(context: Context, widgetId: Int): Triple<WidgetKind, Int, Int>? {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        val kind = kindOf(manager, widgetId) ?: return null
        val (width, height) = size(app, manager, widgetId, kind)
        return Triple(kind, width, height)
    }

    /**
     * RemoteViews for a widget of [kind] at [widthDp] by [heightDp] with [style], drawn from the
     * current state. Used by the live previews in Settings.
     */
    internal fun preview(context: Context, kind: WidgetKind, widthDp: Int, heightDp: Int, style: WidgetStyle): RemoteViews {
        val app = context.applicationContext
        attach(app)
        val wanted = LinkedHashSet<String>()
        val views = build(app, kind, widthDp, heightDp, style, loadModel(app), wanted, null)
        fetchCovers(app, wanted)
        return views
    }

    /**
     * The colours the styles draw from and the current track's stored cover, for the Look cards
     * in the widget studio.
     */
    internal fun studioSources(context: Context): Pair<ColorSources, File?> {
        val app = context.applicationContext
        attach(app)
        val prefs = WidgetState.prefs(app)
        val art = prefs.getString(WidgetState.KEY_ART_FILE, "").orEmpty().takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
        return sources(app, prefs) to art
    }

    // ---------------------------------------------------------------------------------------
    // Drawing
    // ---------------------------------------------------------------------------------------

    private fun attach(app: Context) {
        if (appContext == null) appContext = app
        if (likedListener == null && Looper.myLooper() == Looper.getMainLooper()) {
            watchLikes(app)
            runCatching { DjWidgetBridge.watch { djChanged(app) } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) watchFront(app)
    }

    /** Registered by [watchFront]; null until then. Main thread only. */
    private var frontWatcher: android.app.Application.ActivityLifecycleCallbacks? = null

    /**
     * Restarts the ticker as soon as one of the app's screens stops and the app is no longer in
     * front, so the widgets show the current progress and lyrics right away although the ticker
     * runs at the slower paused rate while the app is in front. Main thread only.
     */
    private fun watchFront(app: Context) {
        if (frontWatcher != null) return
        val application = app.applicationContext as? android.app.Application ?: return
        val watcher = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(activity: android.app.Activity) {
                // Posted, so every screen's own stop handling has reported the app hidden first.
                main.post {
                    if (tickerRunning && !SpicyPerformance.inFront()) {
                        main.removeCallbacks(tick)
                        // The progress moves on the first tick, also with the battery saving live setting.
                        tickSecond = -1L
                        tickDueAt = 0L
                        main.post(tick)
                    }
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(watcher)
        frontWatcher = watcher
    }

    /** Queues one redraw of every widget, [delayMs] from now; queued redraws are combined. */
    private fun requestRender(app: Context, delayMs: Long = 0L) {
        if (delayMs > 0L) {
            main.postDelayed({ requestRender(app) }, delayMs)
            return
        }
        if (!renderQueued.compareAndSet(false, true)) return
        worker.execute {
            renderQueued.set(false)
            renderAllNow(app)
        }
    }

    /** Redraws every placed widget. Runs on the worker. */
    private fun renderAllNow(app: Context) {
        val manager = AppWidgetManager.getInstance(app)
        val widgets = placed(app, manager)
        if (widgets.isEmpty()) {
            drawn.clear()
            main.post { stopTicker() }
            return
        }
        val now = live
        // The account generation the rows are read under. A render that spans an account change
        // is dropped before it reaches the launcher and drawn again, so the rows of two accounts
        // are never sent together.
        val generation = Api.HomeCache.generation()
        val model = loadModel(app)
        val wanted = LinkedHashSet<String>()
        // Only the processed bitmaps of this drawing stay in memory once every widget is drawn.
        WidgetArt.beginDrawing()
        for ((id, kind) in widgets) {
            if (!draw(app, manager, id, kind, model, wanted, generation)) {
                WidgetArt.endDrawing(complete = false)
                Log.i(TAG, "Widget render dropped after an account change; drawing again")
                requestRender(app)
                return
            }
        }
        WidgetArt.endDrawing(complete = true)
        // While Spotishit's own screen is in front the launcher is covered, and the next drawing
        // usually follows a track change that needs new covers anyway, so none are kept. A later
        // drawing makes them again from the stored cover files.
        if (SpicyPerformance.inFront()) WidgetArt.clearMemory()
        drawnSignature = now?.signature.orEmpty()
        renderedAt = SystemClock.elapsedRealtime()
        fetchCovers(app, wanted)
        main.post { updateTicker(app) }
    }

    /**
     * Builds and sends widget [id]. Returns false, without sending, when the account changed
     * since [generation] was read, because the views may then hold rows of both accounts.
     */
    private fun draw(app: Context, manager: AppWidgetManager, id: Int, kind: WidgetKind, model: Model, wanted: MutableSet<String>, generation: Long): Boolean {
        try {
            val (width, height) = size(app, manager, id, kind)
            val views = build(app, kind, width, height, WidgetConfig.load(app, id), model, wanted, id)
            if (!renderStillCurrent(generation)) return false
            manager.updateAppWidget(id, views)
        } catch (error: Exception) {
            Log.w(TAG, "Widget $id could not be drawn", error)
        }
        return true
    }

    /** True while no account change happened since [generation] was read from the account data. */
    internal fun renderStillCurrent(generation: Long): Boolean = Api.HomeCache.generation() == generation

    private fun kindOf(manager: AppWidgetManager, widgetId: Int): WidgetKind? {
        val provider = runCatching { manager.getAppWidgetInfo(widgetId)?.provider?.className }.getOrNull() ?: return null
        return PROVIDERS.firstOrNull { it.first.name == provider }?.second
    }

    /** The size a widget is shown at, in dp. */
    private fun size(app: Context, manager: AppWidgetManager, id: Int, kind: WidgetKind): Pair<Int, Int> {
        val options = manager.getAppWidgetOptions(id)
        val portrait = app.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val (fallbackW, fallbackH) = when (kind) {
            WidgetKind.PLAYER -> 250 to 72
            WidgetKind.FOR_YOU -> 250 to 300
            WidgetKind.COVER -> 150 to 150
        }
        // One UI also reports "hsResizeRatio": it lays the widget out at the reported size and then
        // scales the finished view down on screen, so the reported size is the one to plan for.
        return WidgetLayoutRules.currentSize(
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            portrait,
            fallbackW,
            fallbackH,
        )
    }

    /** Everything the widgets draw, read once per redraw. */
    private class Model(
        val hasTrack: Boolean,
        val title: String,
        val artist: String,
        val artFile: File?,
        val playing: Boolean,
        val preparing: Boolean,
        val hasPrevious: Boolean,
        val liked: Boolean,
        val shuffle: Boolean,
        val repeat: String,
        val trackId: String,
        val next: List<WidgetShortcut>,
        val position: Long,
        val duration: Long,
        val djActive: Boolean,
        val djTalking: Boolean,
        val djCaption: String,
        val signedIn: Boolean,
        val sources: ColorSources,
        val jump: List<WidgetShortcut>,
        val picks: WidgetSection?,
        val hour: Int,
    )

    private fun loadModel(app: Context): Model {
        val prefs = WidgetState.prefs(app)
        val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
        val artPath = prefs.getString(WidgetState.KEY_ART_FILE, "").orEmpty()
        val alive = serviceAlive
        val now = live
        val playing = alive && (now?.playing ?: prefs.getBoolean(WidgetState.KEY_PLAYING, false))
        val duration = if (alive) durationMs else prefs.getLong(WidgetState.KEY_DURATION, 0L)
        var position = if (alive) positionMs else prefs.getLong(WidgetState.KEY_POSITION, 0L)
        if (playing && positionAt > 0L) position += SystemClock.elapsedRealtime() - positionAt
        if (duration > 0L) position = position.coerceIn(0L, duration)
        return Model(
            hasTrack = title.isNotBlank(),
            title = title,
            artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty(),
            artFile = artPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile },
            playing = playing,
            preparing = alive && prefs.getBoolean(WidgetState.KEY_PREPARING, false),
            hasPrevious = prefs.getBoolean(WidgetState.KEY_PREVIOUS, false),
            liked = prefs.getBoolean(WidgetState.KEY_LIKED, false),
            shuffle = prefs.getBoolean(WidgetState.KEY_SHUFFLE, false),
            repeat = prefs.getString(WidgetState.KEY_REPEAT, "OFF").orEmpty(),
            trackId = prefs.getString(WidgetState.KEY_TRACK_ID, "").orEmpty(),
            next = WidgetState.next(app),
            position = position,
            duration = duration,
            djActive = alive && (now?.djActive ?: runCatching { DjWidgetBridge.active() }.getOrDefault(false)),
            djTalking = alive && now?.djTalking == true,
            djCaption = now?.caption.orEmpty(),
            signedIn = runCatching { SpotifySession.spDc(app).isNotBlank() }.getOrDefault(true),
            sources = sources(app, prefs),
            jump = WidgetFeed.jump(app),
            picks = WidgetFeed.picks(app),
            hour = WidgetFeed.hour(),
        )
    }

    /** The colours the styles draw from: the cover, the app theme and the wallpaper. */
    private fun sources(app: Context, prefs: SharedPreferences): ColorSources {
        if (!themeLoaded) {
            runCatching { ThemeStore.init(app) }
            themeLoaded = true
        }
        val defaults = ThemeStore.DEFAULT
        val night = (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        var neutral: Int? = null
        var accent: Int? = null
        var deep: Int? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                neutral = app.getColor(if (night) android.R.color.system_neutral2_800 else android.R.color.system_neutral2_50)
                accent = app.getColor(if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
                deep = app.getColor(if (night) android.R.color.system_accent1_900 else android.R.color.system_accent1_100)
            }
        }
        return ColorSources(
            albumTop = prefs.getInt(WidgetState.KEY_TOP, WidgetRules.DEFAULT_TOP),
            albumBottom = prefs.getInt(WidgetState.KEY_BOTTOM, WidgetRules.DEFAULT_BOTTOM),
            albumAccent = prefs.getInt(WidgetState.KEY_ACCENT, 0).takeIf { it != 0 },
            appSurface = ThemeStore.map(defaults[1]),
            appBackground = ThemeStore.map(defaults[0]),
            appAccent = ThemeStore.map(defaults[6]),
            systemNeutral = neutral,
            systemAccent = accent,
            systemDeep = deep,
            night = night,
            wallpaper = wallpaperColor(app),
        )
    }

    /** The wallpaper's main colour, read at most once a minute; null when it cannot be read. */
    @Volatile
    private var wallpaperRead = 0L

    @Volatile
    private var wallpaperCached: Int? = null

    private fun wallpaperColor(app: Context): Int? {
        val now = SystemClock.elapsedRealtime()
        if (wallpaperRead != 0L && now - wallpaperRead < 60_000L) return wallpaperCached
        wallpaperRead = now
        wallpaperCached = runCatching {
            WallpaperManager.getInstance(app).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb()
        }.getOrNull()
        return wallpaperCached
    }

    private fun layoutRes(layout: WidgetLayout): Int = when (layout) {
        WidgetLayout.STRIP -> R.layout.widget_player_strip
        WidgetLayout.CARD -> R.layout.widget_player_card
        WidgetLayout.FULL -> R.layout.widget_player_full
        WidgetLayout.FULL_ART -> R.layout.widget_player_full_art
        WidgetLayout.COVER_SMALL -> R.layout.widget_cover_small
        WidgetLayout.COVER -> R.layout.widget_cover
        WidgetLayout.FOR_YOU -> R.layout.widget_foryou
        WidgetLayout.DJ -> R.layout.widget_player_dj
        WidgetLayout.DJ_TALL -> R.layout.widget_player_dj_tall
    }

    private fun build(
        app: Context,
        kind: WidgetKind,
        widthDp: Int,
        heightDp: Int,
        style: WidgetStyle,
        model: Model,
        wanted: MutableSet<String>,
        widgetId: Int?,
    ): RemoteViews {
        var layout = WidgetLayoutRules.layout(kind, widthDp, heightDp)
        // While the AI DJ talks, the player and the cover widget give it the whole widget.
        val talking = model.djTalking && model.hasTrack && style.dj
        if (talking && (kind == WidgetKind.PLAYER || (kind == WidgetKind.COVER && layout == WidgetLayout.COVER))) {
            WidgetLayoutRules.talk(widthDp, heightDp)?.let { layout = it }
        }
        // A song without synced lyrics gets the cover beside the title instead of an empty lyrics area.
        val trackShown = model.hasTrack && (model.playing || style.resume)
        if (layout == WidgetLayout.FULL && trackShown && !(style.lyrics && WidgetLyrics.ready()) &&
            widthDp >= WidgetLayoutRules.FULL_ART_MIN_WIDTH
        ) {
            layout = WidgetLayout.FULL_ART
        }
        val layoutId = layoutRes(layout)
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "draw id=$widgetId kind=$kind size=${widthDp}x$heightDp layout=$layout")
        val views = RemoteViews(app.packageName, layoutId)
        val colors = WidgetPalette.resolve(style, model.sources)
        val bind = Bind(app, views, style, colors, model, wanted, widthDp, heightDp, widgetId == null)
        bind.background(layout)
        when (layout) {
            WidgetLayout.STRIP -> bind.strip()
            WidgetLayout.CARD -> bind.card()
            WidgetLayout.FULL -> bind.full()
            WidgetLayout.FULL_ART -> bind.fullArt()
            WidgetLayout.COVER -> bind.cover(small = false)
            WidgetLayout.COVER_SMALL -> bind.cover(small = true)
            WidgetLayout.FOR_YOU -> bind.forYou()
            WidgetLayout.DJ -> bind.talk(tall = false)
            WidgetLayout.DJ_TALL -> bind.talk(tall = true)
        }
        val entry = Drawn(
            layoutId,
            bind.progressShown,
            bind.timesShown,
            bind.lyrics,
            bind.lyricLit,
            bind.lyricDim,
            bind.lyricWidthPx,
            bind.lyricTextPx,
        )
        if (widgetId != null) entry.continueFrom(drawn[widgetId])
        if (entry.lyrics != LYRICS_NONE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setColorStateList(R.id.wgt_lyric_dots, "setIndeterminateTintList", ColorStateList.valueOf(bind.lyricLit))
            }
            if (entry.lyrics == LYRICS_BLOCK) {
                views.setTextColor(R.id.wgt_lyric_a_next, bind.lyricNext)
                views.setTextColor(R.id.wgt_lyric_b_next, bind.lyricNext)
                views.setTextColor(R.id.wgt_lyric_d_next, bind.lyricDim)
            }
            showLyrics(views, entry, lyricFrame(app, entry, model.position), full = true)
        }
        if (widgetId != null) drawn[widgetId] = entry
        return views
    }

    /** The lyrics frame for [entry] at [positionMs] of the track. */
    private fun lyricFrame(app: Context, entry: Drawn, positionMs: Long): WidgetLyrics.Frame? {
        val lines = WidgetLyrics.current()
        val position = positionMs - WidgetLyrics.offset(app)
        return if (entry.lyrics == LYRICS_LINE) {
            WidgetLyrics.frame(lines, position) { index, line -> entry.parts(index, line) }
        } else {
            WidgetLyrics.frame(lines, position)
        }
    }

    /**
     * Writes [frame] into the lyrics pages of [views] and records it in [entry]. A new line or
     * part goes onto the hidden page, which the flipper then shows at once while the old page
     * drifts out; a newly sung word only recolours the shown page. With [full] everything is
     * written, for a complete redraw. Returns false when nothing changed.
     */
    private fun showLyrics(views: RemoteViews, entry: Drawn, frame: WidgetLyrics.Frame?, full: Boolean): Boolean {
        val line = entry.lyrics == LYRICS_LINE
        val hide = frame == null || (line && frame.key == WidgetLyrics.END)
        if (hide) {
            if (!full && entry.key == HIDDEN) return false
            entry.key = HIDDEN
            views.setViewVisibility(R.id.wgt_lyric_flip, View.GONE)
            if (line) views.setViewVisibility(R.id.wgt_subtitle, View.VISIBLE)
            return true
        }
        frame!!
        if (full || entry.key == HIDDEN) {
            views.setViewVisibility(R.id.wgt_lyric_flip, View.VISIBLE)
            if (line) views.setViewVisibility(R.id.wgt_subtitle, View.GONE)
        }
        if (frame.pause) {
            if (!full && entry.page == 2 && entry.key == frame.key) return false
            entry.key = frame.key
            entry.page = 2
            entry.sung = Int.MIN_VALUE
            // The larger forms show the line that comes next below the dots.
            if (!line) views.setTextViewText(R.id.wgt_lyric_d_next, frame.next.orEmpty())
            showPage(views, 2)
            return true
        }
        val same = frame.key == entry.key && entry.page != 2
        if (same && !full) {
            if (frame.sung == entry.sung) return false
            entry.sung = frame.sung
            views.setTextViewText(lyricText(entry.page), WidgetLyrics.styled(frame.text, frame.sung, entry.lit, entry.dim))
            return true
        }
        val target = if (same) entry.page else if (entry.page == 0) 1 else 0
        views.setTextViewText(lyricText(target), WidgetLyrics.styled(frame.text, frame.sung, entry.lit, entry.dim))
        if (!line) views.setTextViewText(if (target == 0) R.id.wgt_lyric_a_next else R.id.wgt_lyric_b_next, frame.next.orEmpty())
        showPage(views, target)
        entry.page = target
        entry.key = frame.key
        entry.sung = frame.sung
        return true
    }

    private fun lyricText(page: Int): Int = if (page == 0) R.id.wgt_lyric_a else R.id.wgt_lyric_b

    /**
     * Shows lyrics page [page] (0 and 1 hold lines, 2 holds the pause dots). The flipper has only
     * an out animation: the home screen applies this action again with every later update, and
     * showing the page that is already shown then changes nothing, so lines do not jump. An
     * earlier build used a layout transition, which slid the whole widget on One UI and drew the
     * old and new lines over each other.
     */
    private fun showPage(views: RemoteViews, page: Int) {
        views.setDisplayedChild(R.id.wgt_lyric_flip, page)
    }

    /** Binds one widget's views. Holds the style, colours and size the helpers need. */
    private class Bind(
        val app: Context,
        val views: RemoteViews,
        val style: WidgetStyle,
        val colors: WidgetColors,
        val model: Model,
        val wanted: MutableSet<String>,
        val width: Int,
        val height: Int,
        val preview: Boolean,
    ) {
        val density = app.resources.displayMetrics.density
        val scale = WidgetConfig.textScale(style.text)
        val radiusDp = cornerDp(app, style)

        /** True when the current track is shown: while playing, or paused when Resume is on. */
        val showTrack = model.hasTrack && (model.playing || style.resume)

        var progressShown = false
        var timesShown = false

        /** True when this track's synced lyrics are loaded and the style shows them. */
        val lyricsOn = style.lyrics && showTrack && WidgetLyrics.ready()

        /**
         * How this widget shows the lyrics (see [Drawn.lyrics]): the colour of sung words, of words
         * still to come and of the next line, and for the one-line form its width and text size in px.
         */
        var lyrics = LYRICS_NONE
        var lyricLit = colors.text
        var lyricDim = WidgetRules.withAlpha(colors.text, 0x80)
        var lyricNext = WidgetRules.withAlpha(colors.text, 0x66)
        var lyricWidthPx = 0f
        var lyricTextPx = 0f

        /** The colour of the light around the artwork. */
        val glowColor: Int = style.accent.takeIf { it != 0 } ?: WidgetPalette.vivid(model.sources.albumAccent)

        fun px(dp: Number): Int = (dp.toFloat() * density).roundToInt()

        fun tr(text: String): String = runCatching { Lang.view(text) }.getOrDefault(text)

        fun caps(text: String): String = tr(text).uppercase(Locale.getDefault())

        fun visible(id: Int, show: Boolean, gone: Boolean = true) =
            views.setViewVisibility(id, if (show) View.VISIBLE else if (gone) View.GONE else View.INVISIBLE)

        fun text(id: Int, value: CharSequence, color: Int, sizeSp: Float) {
            views.setTextViewText(id, value)
            views.setTextColor(id, color)
            views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sizeSp * scale)
        }

        fun icon(id: Int, res: Int, color: Int, alpha: Int = 255, description: String? = null) {
            views.setImageViewResource(id, res)
            views.setInt(id, "setColorFilter", color)
            views.setInt(id, "setImageAlpha", alpha)
            description?.let { views.setContentDescription(id, tr(it)) }
        }

        fun click(id: Int, intent: PendingIntent?) {
            if (intent != null) views.setOnClickPendingIntent(id, intent)
        }

        fun open(kind: String, id: String = "", name: String = "", artist: String = ""): PendingIntent = openApp(app, kind, id, name, artist)

        fun command(args: Bundle, key: String): PendingIntent = WidgetCommands.pending(app, args, key, serviceAlive)

        /** The corner radius of covers of [sizeDp], in dp, for the chosen corner style. */
        fun artRadius(sizeDp: Float): Float {
            val fraction = when (style.corners) {
                WidgetConfig.CORNERS_SQUARE -> 0.03f
                WidgetConfig.CORNERS_SMALL -> 0.08f
                WidgetConfig.CORNERS_LARGE -> 0.22f
                else -> 0.14f
            }
            return sizeDp * fraction
        }

        /** A cover bitmap for [url], or a placeholder while it is downloaded. */
        fun cover(url: String, sizeDp: Float, radiusDp: Float = artRadius(sizeDp), leftOnly: Boolean = false, liked: Boolean = false): Bitmap {
            val sizePx = px(sizeDp).coerceAtMost(WidgetArt.TILE_PX)
            val radiusPx = radiusDp * density * (sizePx / (sizeDp * density))
            if (liked) return WidgetArt.likedTile(app, sizePx, radiusPx, leftOnly)
            val file = WidgetArt.cached(app, url, WidgetArt.TILE_PX)
            val bitmap = WidgetArt.rounded(file, sizePx, radiusPx, leftOnly)
            if (bitmap != null) return bitmap
            if (url.isNotBlank()) wanted += url
            return WidgetArt.placeholder(app, sizePx, radiusPx, WidgetRules.withAlpha(colors.chip, 0x33), colors.secondary, leftOnly)
        }

        /**
         * The current track's cover at [sizeDp] in the style's shape (rounded, circle, square or
         * a record), with the glow around it when [glow] allows; a placeholder while it loads.
         */
        fun trackCover(sizeDp: Float, maxPx: Int = WidgetArt.TRACK_PX, glow: Boolean = true): Bitmap {
            val sizePx = px(sizeDp).coerceAtMost(maxPx)
            val radiusPx = artRadius(sizeDp) * density * (sizePx / (sizeDp * density))
            val file = model.artFile
            val art = when (style.art) {
                WidgetConfig.ART_VINYL -> WidgetArt.vinyl(file, sizePx)
                WidgetConfig.ART_CIRCLE -> WidgetArt.rounded(file, sizePx, sizePx / 2f)
                WidgetConfig.ART_SQUARE -> WidgetArt.rounded(file, sizePx, sizePx * 0.03f)
                else -> WidgetArt.rounded(file, sizePx, radiusPx)
            } ?: return WidgetArt.placeholder(app, sizePx, radiusPx, WidgetRules.withAlpha(colors.chip, 0x33), colors.secondary)
            if (!glow || !style.glow || file == null) return art
            val round = style.art == WidgetConfig.ART_CIRCLE || style.art == WidgetConfig.ART_VINYL
            return WidgetArt.glow(art, glowColor, round, file.path + "|" + style.art)
        }

        /**
         * The AI DJ button ([R.id.wgt_dj_box]): the DJ ring on a dark disc, with a turning red
         * light around it while the DJ plays and dimmed while it does not. Tapping it starts a mix
         * for this time of day, or stops the DJ.
         */
        fun djRing(show: Boolean, sizeDp: Float) {
            visible(R.id.wgt_dj_box, show)
            if (!show) return
            val active = model.djActive
            views.setImageViewBitmap(R.id.wgt_dj_btn, DjWidgetBridge.badge(px(sizeDp).coerceAtMost(200), active, false))
            visible(R.id.wgt_dj_halo, active)
            views.setContentDescription(R.id.wgt_dj_box, tr(if (active) "Stop the DJ" else "Start the DJ"))
            click(R.id.wgt_dj_box, djTap())
        }

        /**
         * The synced lyrics block in [R.id.wgt_lyric_flip] when the song has them: the current line
         * with its words lit as they are sung and the next line below. The ticker keeps it moving.
         * Returns true when shown.
         */
        fun lyricsBlock(fits: Boolean, lit: Int = colors.text): Boolean {
            val show = fits && lyricsOn
            visible(R.id.wgt_lyric_flip, show)
            if (!show) return false
            lyrics = LYRICS_BLOCK
            lyricLit = lit
            lyricDim = WidgetRules.withAlpha(lit, 0x80)
            lyricNext = WidgetRules.withAlpha(lit, 0x66)
            return true
        }

        fun item(shortcut: WidgetShortcut, sizeDp: Float, radiusDp: Float = artRadius(sizeDp), leftOnly: Boolean = false): Bitmap =
            cover(shortcut.cover, sizeDp, radiusDp, leftOnly, liked = shortcut.kind == WidgetLinks.KIND_LIKED)

        /** The tap of a suggestion: songs play from [list], other items play or open per the style. */
        fun itemTap(item: WidgetShortcut, index: Int, list: List<WidgetShortcut>, key: String): PendingIntent = when {
            item.kind == WidgetLinks.KIND_TRACK -> {
                val tracks = list.filter { it.kind == WidgetLinks.KIND_TRACK }
                command(
                    WidgetCommands.args(
                        WidgetCommands.PLAY_TRACKS,
                        WidgetCommands.EXTRA_IDS to tracks.map { it.id }.toTypedArray(),
                        WidgetCommands.EXTRA_INDEX to tracks.indexOf(item).coerceAtLeast(0),
                    ),
                    "$key:$index",
                )
            }
            style.tilePlays -> command(
                WidgetCommands.args(
                    WidgetCommands.PLAY_ITEM,
                    WidgetCommands.EXTRA_KIND to item.kind,
                    WidgetCommands.EXTRA_ID to item.id,
                    WidgetCommands.EXTRA_NAME to item.name,
                    WidgetCommands.EXTRA_ARTIST to item.artist,
                ),
                "${item.kind}:${item.id}:${item.name}",
            )
            else -> open(item.kind, item.id, item.name, item.artist)
        }

        fun djTap(): PendingIntent = command(
            WidgetCommands.args(WidgetCommands.DJ, WidgetCommands.EXTRA_PRESET to DjWidgetBridge.presetForNow(System.currentTimeMillis())),
            "dj",
        )

        fun greeting(): String = tr(WidgetLayoutRules.greeting(model.hour))

        /** The three background layers and the corner clipping. */
        fun background(layout: WidgetLayout) {
            val index = RADII.indices.minByOrNull { abs(RADII[it] - radiusDp) } ?: 3
            views.setImageViewResource(R.id.wgt_bg, BG[index])
            views.setInt(R.id.wgt_bg, "setColorFilter", colors.fill)
            views.setInt(R.id.wgt_bg, "setImageAlpha", colors.fillAlpha)
            visible(R.id.wgt_bg, colors.fillAlpha > 0)
            views.setImageViewResource(R.id.wgt_bg_grad, GRAD[index])
            views.setInt(R.id.wgt_bg_grad, "setColorFilter", colors.gradient)
            views.setInt(R.id.wgt_bg_grad, "setImageAlpha", colors.gradientAlpha)
            visible(R.id.wgt_bg_grad, colors.gradientAlpha > 0)
            val coverLayout = layout == WidgetLayout.COVER || layout == WidgetLayout.COVER_SMALL
            val art = if (colors.artwork && !coverLayout && showTrack) {
                val w = 120
                val h = max(8, (w * height / width.coerceAtLeast(1).toFloat()).roundToInt())
                WidgetArt.blurred(model.artFile, w, h, radiusDp * (w / width.coerceAtLeast(1).toFloat()))
            } else {
                null
            }
            if (art != null) views.setImageViewBitmap(R.id.wgt_bg_art, art)
            visible(R.id.wgt_bg_art, art != null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setViewOutlinePreferredRadius(R.id.wgt_root, radiusDp.toFloat(), TypedValue.COMPLEX_UNIT_DIP)
            }
        }

        /** The play button: the accent circle, play or pause, and the spinner while preparing. */
        fun playButton(intent: PendingIntent, accent: Int = colors.accent, onAccent: Int = colors.onAccent) {
            views.setInt(R.id.wgt_play_bg, "setColorFilter", accent)
            val playing = showTrack && model.playing
            icon(R.id.wgt_play_icon, if (playing) R.drawable.wgt_ic_pause else R.drawable.wgt_ic_play, onAccent)
            val preparing = showTrack && model.preparing && model.playing
            visible(R.id.wgt_play_spin, preparing)
            visible(R.id.wgt_play_icon, !preparing, gone = false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setColorStateList(R.id.wgt_play_spin, "setIndeterminateTintList", ColorStateList.valueOf(onAccent))
            }
            views.setContentDescription(R.id.wgt_play, tr(if (playing) "Pause" else "Play"))
            click(R.id.wgt_play, intent)
        }

        fun toggleTap(): PendingIntent = command(WidgetCommands.args(WidgetCommands.TOGGLE), "toggle")

        fun transport(prevId: Int = R.id.wgt_prev, nextId: Int = R.id.wgt_next, color: Int = colors.icon) {
            icon(prevId, R.drawable.wgt_ic_prev, color, if (model.hasPrevious) 255 else 110, "Previous")
            icon(nextId, R.drawable.wgt_ic_next, color, 255, "Next")
            click(prevId, command(WidgetCommands.args(WidgetCommands.PREVIOUS), "previous"))
            click(nextId, command(WidgetCommands.args(WidgetCommands.NEXT), "next"))
        }

        fun like(show: Boolean, color: Int = colors.icon) {
            visible(R.id.wgt_like, show)
            if (!show) return
            val liked = model.liked
            icon(
                R.id.wgt_like,
                if (liked) R.drawable.wgt_ic_heart_filled else R.drawable.wgt_ic_heart,
                if (liked) colors.accent.takeIf { it != colors.text && it != colors.onAccent } ?: color else color,
                if (liked) 255 else 220,
                if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
            )
            click(R.id.wgt_like, command(WidgetCommands.args(WidgetCommands.LIKE), "like"))
        }

        fun modes(show: Boolean, color: Int = colors.icon) {
            visible(R.id.wgt_shuffle, show)
            visible(R.id.wgt_repeat, show)
            if (!show) return
            val on = activeColor(color)
            icon(R.id.wgt_shuffle, R.drawable.wgt_ic_shuffle, if (model.shuffle) on else color, if (model.shuffle) 255 else 150, if (model.shuffle) "Shuffle on" else "Shuffle")
            click(R.id.wgt_shuffle, command(WidgetCommands.args(WidgetCommands.SHUFFLE), "shuffle"))
            when (model.repeat) {
                "LIST" -> icon(R.id.wgt_repeat, R.drawable.wgt_ic_repeat, on, 255, "Repeat list")
                "ONCE" -> icon(R.id.wgt_repeat, R.drawable.wgt_ic_repeat_one, on, 255, "Repeat once")
                "ON" -> icon(R.id.wgt_repeat, R.drawable.wgt_ic_repeat_track, on, 255, "Repeat track")
                else -> icon(R.id.wgt_repeat, R.drawable.wgt_ic_repeat, color, 150, "Repeat off")
            }
            click(R.id.wgt_repeat, command(WidgetCommands.args(WidgetCommands.REPEAT), "repeat"))
        }

        /** The accent when it stands out from the icon colour, else the icon colour. */
        fun activeColor(color: Int): Int = colors.accent.takeIf { it != colors.text } ?: color

        fun shuffleOnly(show: Boolean, color: Int) {
            visible(R.id.wgt_shuffle, show)
            if (!show) return
            icon(R.id.wgt_shuffle, R.drawable.wgt_ic_shuffle, if (model.shuffle) activeColor(color) else color, if (model.shuffle) 255 else 150, "Shuffle")
            click(R.id.wgt_shuffle, command(WidgetCommands.args(WidgetCommands.SHUFFLE), "shuffle"))
        }

        fun appButton(show: Boolean, color: Int = colors.icon) {
            visible(R.id.wgt_app, show)
            if (!show) return
            icon(R.id.wgt_app, R.drawable.wgt_ic_note, color, 200, "Open Spotishit")
            click(R.id.wgt_app, open(WidgetLinks.KIND_HOME))
        }

        /** The progress bars and, when [times] is set, the elapsed and total time. */
        fun progress(show: Boolean, rowId: Int?, times: Boolean, textColor: Int = colors.secondary) {
            val visible = show && model.duration > 0L
            rowId?.let { visible(it, visible) }
            visible(R.id.wgt_progress_l, visible && colors.lightProgress)
            visible(R.id.wgt_progress_d, visible && !colors.lightProgress)
            if (!visible) return
            progressShown = true
            val value = WidgetLayoutRules.progress(model.position, model.duration)
            views.setProgressBar(R.id.wgt_progress_l, 1000, value, false)
            views.setProgressBar(R.id.wgt_progress_d, 1000, value, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && colors.accent != colors.text && colors.accent != colors.onAccent) {
                val tint = ColorStateList.valueOf(colors.accent)
                views.setColorStateList(R.id.wgt_progress_l, "setProgressTintList", tint)
                views.setColorStateList(R.id.wgt_progress_d, "setProgressTintList", tint)
            }
            if (times) {
                timesShown = true
                text(R.id.wgt_elapsed, WidgetLayoutRules.time(model.position), textColor, 10f)
                text(R.id.wgt_duration, WidgetLayoutRules.time(model.duration), textColor, 10f)
            }
        }

        /** The headline that stands in for the track when nothing is shown: the picks or a jump-back-in item. */
        class Feature(val title: String, val subtitle: String, val cover: WidgetShortcut?, val tap: PendingIntent)

        fun feature(): Feature {
            val picks = model.picks?.takeIf { style.picks }
            if (picks != null) {
                return Feature(
                    tr(picks.title),
                    picks.items.take(3).joinToString(" · ") { it.name },
                    picks.items.first(),
                    itemTap(picks.items.first(), 0, picks.items, "feature"),
                )
            }
            val jump = if (style.jump) model.jump else emptyList()
            val item = jump.firstOrNull { it.kind != WidgetLinks.KIND_LIKED } ?: jump.firstOrNull()
            if (item != null) {
                return Feature(item.name, tr("Jump back in"), item, itemTap(item, 0, jump, "feature"))
            }
            val line = if (model.signedIn) "Tap play to start listening" else "Open Spotishit to sign in"
            return Feature(tr("Start listening"), tr(line), null, if (model.signedIn && style.dj) djTap() else open(WidgetLinks.KIND_HOME))
        }

        // -----------------------------------------------------------------------------------
        // Layouts
        // -----------------------------------------------------------------------------------

        /**
         * One row: the cover with the DJ ring on its corner, the title, the lyrics (long lines in
         * parts that fit, each animating in as it is sung) or the artist, the progress and the
         * buttons that fit. While the DJ talks the cover becomes the lit DJ ring and the second
         * line shows what it says.
         */
        fun strip() {
            val artDp = WidgetLayoutRules.stripArt(height).toFloat()
            val talking = showTrack && model.djTalking && style.dj
            val buttons = WidgetLayoutRules.stripButtons(width, style.like && showTrack && !talking, style.app, height)
            visible(R.id.wgt_lyric_flip, false)
            visible(R.id.wgt_subtitle, true)
            if (showTrack) {
                text(R.id.wgt_title, model.title, colors.text, 14f)
                if (talking) {
                    text(R.id.wgt_subtitle, model.djCaption.ifBlank { tr("AI DJ") }, colors.text, 12f)
                    views.setImageViewBitmap(R.id.wgt_art, DjWidgetBridge.badge(px(artDp).coerceAtMost(220), true, false))
                } else {
                    text(R.id.wgt_subtitle, model.artist, colors.secondary, 12f)
                    views.setImageViewBitmap(R.id.wgt_art, trackCover(artDp, glow = false))
                    if (lyricsOn && model.playing) {
                        lyrics = LYRICS_LINE
                        lyricLit = colors.text
                        lyricDim = WidgetRules.withAlpha(colors.text, 0x80)
                        lyricTextPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, app.resources.displayMetrics)
                        // The launcher can draw the line in a wider face than this process measures
                        // (the Pixel launcher drew parts about 10 % wider), so parts keep a margin.
                        lyricWidthPx = (WidgetLayoutRules.stripText(width, height, buttons) - 8) * density * STRIP_LYRIC_FIT
                    }
                }
                visible(R.id.wgt_art_halo, talking)
                visible(R.id.wgt_prev, buttons.previous)
                visible(R.id.wgt_next, buttons.next)
                transport()
                if (talking) click(R.id.wgt_next, command(WidgetCommands.args(WidgetCommands.DJ_SKIP), "dj_skip"))
                like(buttons.like)
                djRing(style.dj && !talking, 26f)
                playButton(toggleTap())
                click(R.id.wgt_body, open(WidgetLinks.KIND_PLAYER))
            } else {
                val feature = feature()
                text(R.id.wgt_title, greeting(), colors.text, 14f)
                text(R.id.wgt_subtitle, feature.title, colors.secondary, 12f)
                views.setImageViewBitmap(R.id.wgt_art, feature.cover?.let { item(it, artDp) } ?: WidgetArt.placeholder(app, px(artDp), px(artRadius(artDp)).toFloat(), WidgetRules.withAlpha(colors.chip, 0x33), colors.secondary))
                visible(R.id.wgt_art_halo, false)
                visible(R.id.wgt_prev, false)
                visible(R.id.wgt_next, false)
                visible(R.id.wgt_like, false)
                djRing(style.dj, 26f)
                playButton(feature.tap)
                click(R.id.wgt_body, open(WidgetLinks.KIND_HOME))
            }
            appButton(buttons.app)
            progress(style.progress && showTrack && !talking, R.id.wgt_progress_row, times = false)
        }

        /**
         * Two rows: the cover as tall as the widget beside a column with the title, the DJ ring
         * and the like button, the synced lyrics filling the middle, the progress and the buttons.
         */
        fun card() {
            val plan = WidgetLayoutRules.card(width, height, style.modes, style.dj)
            val artDp = WidgetLayoutRules.cardArt(width, height).coerceAtLeast(40).toFloat()
            visible(R.id.wgt_art, plan.art)
            if (plan.art) views.setInt(R.id.wgt_art, "setMaxWidth", px(artDp))
            if (showTrack) {
                val lyricsShown = lyricsBlock(true)
                visible(R.id.wgt_eyebrow, !lyricsShown && height >= WidgetLayoutRules.CARD_EYEBROW_HEIGHT)
                text(R.id.wgt_eyebrow, eyebrow(), colors.secondary, 10f)
                text(R.id.wgt_title, model.title, colors.text, 15f)
                text(R.id.wgt_subtitle, model.artist, colors.secondary, 12f)
                if (plan.art) views.setImageViewBitmap(R.id.wgt_art, trackCover(artDp))
                like(style.like)
                visible(R.id.wgt_prev, true)
                visible(R.id.wgt_next, true)
                transport()
                modes(plan.modes)
                djRing(plan.dj, 30f)
                playButton(toggleTap())
                progress(style.progress, R.id.wgt_progress_row, times = true)
                click(R.id.wgt_body, open(WidgetLinks.KIND_PLAYER))
            } else {
                val feature = feature()
                visible(R.id.wgt_eyebrow, height >= WidgetLayoutRules.CARD_EYEBROW_HEIGHT)
                text(R.id.wgt_eyebrow, greeting().uppercase(Locale.getDefault()), colors.secondary, 10f)
                text(R.id.wgt_title, feature.title, colors.text, 15f)
                text(R.id.wgt_subtitle, feature.subtitle, colors.secondary, 12f)
                if (plan.art) {
                    views.setImageViewBitmap(R.id.wgt_art, feature.cover?.let { item(it, artDp) } ?: trackCover(artDp))
                }
                like(false)
                visible(R.id.wgt_prev, false)
                visible(R.id.wgt_next, false)
                modes(false)
                djRing(plan.dj, 30f)
                playButton(feature.tap)
                progress(false, R.id.wgt_progress_row, times = false)
                click(R.id.wgt_body, open(WidgetLinks.KIND_HOME))
            }
            appButton(style.app)
        }

        fun eyebrow(): String = when {
            model.djActive && model.playing -> caps("DJ") + " · " + caps("Now playing")
            model.playing -> caps("Now playing")
            else -> caps("Continue listening")
        }

        /**
         * Three rows and taller: the track in a header with the DJ ring and the like button, then
         * large synced lyrics, or the large cover when the song has none, what plays next when the
         * widget is tall enough, the progress and a full row of buttons.
         */
        fun full() {
            val plan = WidgetLayoutRules.full(width, style.modes, style.dj)
            val rows = WidgetLayoutRules.listRows(height)
            visible(R.id.wgt_eyebrow, false)
            val heroHeight = (height - 168 - (if (rows > 0) 22 + rows * WidgetLayoutRules.LIST_ROW else 0)).coerceAtLeast(60)
            val heroDp = min(width - 30, heroHeight).toFloat()
            if (showTrack) {
                val lyricsShown = lyricsBlock(true)
                text(R.id.wgt_title, model.title, colors.text, 17f)
                text(R.id.wgt_subtitle, model.artist, colors.secondary, 13f)
                // Narrow widgets leave the small header cover out so the title keeps a readable width.
                val headerArt = lyricsShown && width >= WidgetLayoutRules.FULL_HEADER_ART_WIDTH
                visible(R.id.wgt_art, headerArt)
                visible(R.id.wgt_hero_art, !lyricsShown)
                if (headerArt) {
                    views.setImageViewBitmap(R.id.wgt_art, trackCover(50f, glow = false))
                } else if (!lyricsShown) {
                    views.setImageViewBitmap(R.id.wgt_hero_art, trackCover(heroDp))
                }
                like(style.like && width >= WidgetLayoutRules.FULL_HEADER_LIKE_WIDTH)
                visible(R.id.wgt_prev, true)
                visible(R.id.wgt_next, true)
                transport()
                modes(plan.modes)
                djRing(plan.dj, 34f)
                playButton(toggleTap())
                progress(style.progress, R.id.wgt_progress_row, times = true)
                click(R.id.wgt_body, open(WidgetLinks.KIND_PLAYER))
            } else {
                val feature = feature()
                text(R.id.wgt_title, greeting(), colors.text, 17f)
                text(R.id.wgt_subtitle, feature.title, colors.secondary, 13f)
                visible(R.id.wgt_art, false)
                visible(R.id.wgt_hero_art, true)
                visible(R.id.wgt_lyric_flip, false)
                views.setImageViewBitmap(R.id.wgt_hero_art, feature.cover?.let { item(it, heroDp) } ?: trackCover(heroDp))
                like(false)
                visible(R.id.wgt_prev, false)
                visible(R.id.wgt_next, false)
                modes(false)
                djRing(plan.dj, 34f)
                playButton(feature.tap)
                progress(false, R.id.wgt_progress_row, times = false)
                click(R.id.wgt_body, open(WidgetLinks.KIND_HOME))
            }
            appButton(style.app)
            list(rows)
        }

        /**
         * Three rows and taller for a song without synced lyrics: the cover as large as the space
         * above the buttons allows on the left, and beside it the track in large type under the DJ
         * ring and the like button, with what plays next below when no list rows fit.
         */
        fun fullArt() {
            val plan = WidgetLayoutRules.full(width, style.modes, style.dj)
            val rows = WidgetLayoutRules.listRows(height)
            val artDp = WidgetLayoutRules.fullArtCover(width, height, rows)
            // The text column spans the cover's height, which is centred in the space above the buttons.
            val inset = px(WidgetLayoutRules.fullArtInset(height, rows, artDp))
            views.setViewPadding(R.id.wgt_side_col, 0, inset, 0, inset)
            val label = when {
                model.djActive && model.playing -> caps("AI DJ")
                model.playing -> caps("Now playing")
                else -> caps("Paused")
            }
            text(R.id.wgt_eyebrow, label, colors.secondary, 10f)
            text(R.id.wgt_title, model.title, colors.text, 30f)
            text(R.id.wgt_subtitle, model.artist, colors.secondary, 15f)
            views.setInt(R.id.wgt_art, "setMaxWidth", px(artDp))
            views.setInt(R.id.wgt_art, "setMaxHeight", px(artDp))
            // No glow here: the cover fills its box, so its edges line up with the text beside it.
            views.setImageViewBitmap(R.id.wgt_art, trackCover(artDp.toFloat(), glow = false))
            val next = model.next.firstOrNull()
            val sideNext = rows == 0 && style.upNext && next != null
            visible(R.id.wgt_side_next, sideNext)
            if (sideNext && next != null) {
                text(R.id.wgt_side_next_sub, caps("Up next"), colors.secondary, 10f)
                text(R.id.wgt_side_next_title, next.name, colors.text, 13f)
                views.setImageViewBitmap(R.id.wgt_side_next_art, item(next, 34f))
                click(R.id.wgt_side_next, command(WidgetCommands.args(WidgetCommands.SKIP_TO, WidgetCommands.EXTRA_ID to next.id), "skip:${next.id}"))
            }
            like(style.like)
            visible(R.id.wgt_prev, true)
            visible(R.id.wgt_next, true)
            transport()
            modes(plan.modes)
            djRing(plan.dj, 32f)
            playButton(toggleTap())
            progress(style.progress, R.id.wgt_progress_row, times = true)
            click(R.id.wgt_body, open(WidgetLinks.KIND_PLAYER))
            appButton(style.app)
            list(rows)
        }

        /**
         * The list rows of the tall layouts: what plays next while playing, otherwise places to
         * jump back into and the picks. [rows] is how many fit.
         */
        fun list(rows: Int) {
            val upNext = showTrack && model.playing && style.upNext && model.next.isNotEmpty()
            val label: String
            val items: List<WidgetShortcut>
            if (upNext) {
                label = caps("Up next")
                items = model.next
            } else {
                val jump = if (style.jump) model.jump else emptyList()
                val picks = if (style.picks) model.picks?.items.orEmpty() else emptyList()
                items = if (jump.size >= rows || picks.isEmpty()) jump + picks else jump.take(max(2, rows - 2)) + picks
                label = when {
                    jump.isNotEmpty() -> caps("Jump back in")
                    picks.isNotEmpty() -> caps(model.picks?.title ?: "Picked for you")
                    else -> ""
                }
            }
            visible(R.id.wgt_list_label, rows > 0 && items.isNotEmpty())
            if (rows > 0 && items.isNotEmpty()) text(R.id.wgt_list_label, label, colors.secondary, 12f)
            ROWS.forEachIndexed { index, row ->
                val entry = items.getOrNull(index)
                visible(row.root, index < rows && entry != null)
                if (index >= rows || entry == null) return@forEachIndexed
                text(row.title, entry.name, colors.text, 13f)
                text(row.sub, subtitle(entry), colors.secondary, 11f)
                views.setImageViewBitmap(row.art, item(entry, 38f))
                if (upNext) {
                    icon(row.go, R.drawable.wgt_ic_play, colors.secondary, 200, "Play")
                    click(row.root, command(WidgetCommands.args(WidgetCommands.SKIP_TO, WidgetCommands.EXTRA_ID to entry.id), "skip:${entry.id}"))
                } else {
                    val plays = entry.kind == WidgetLinks.KIND_TRACK || style.tilePlays
                    icon(row.go, if (plays) R.drawable.wgt_ic_play else R.drawable.wgt_ic_next, colors.secondary, 200, if (plays) "Play" else "Open")
                    click(row.root, itemTap(entry, index, items, "row"))
                }
            }
        }

        /**
         * The whole widget while the AI DJ talks: a red glow, the lit DJ ring with turning lights
         * and rings spreading from it, what the DJ says, the song it introduces, and previous,
         * play and a skip button that ends the talk. [tall] stacks them; otherwise the ring sits
         * beside the words.
         */
        fun talk(tall: Boolean) {
            visible(R.id.wgt_bg_art, false)
            views.setInt(R.id.wgt_bg, "setColorFilter", 0xff0e0507.toInt())
            views.setInt(R.id.wgt_bg, "setImageAlpha", 255)
            visible(R.id.wgt_bg, true)
            views.setInt(R.id.wgt_bg_grad, "setColorFilter", 0xff3a0b13.toInt())
            views.setInt(R.id.wgt_bg_grad, "setImageAlpha", 255)
            visible(R.id.wgt_bg_grad, true)
            val white = 0xffffffff.toInt()
            text(R.id.wgt_eyebrow, caps("AI DJ"), 0xffff7a85.toInt(), 11f)
            val ringDp = if (tall) min(width - 32, ((height - 150) * 0.9f).roundToInt()) else min(height - 16, (width * 0.42f).roundToInt())
            views.setImageViewBitmap(R.id.wgt_dj_btn, DjWidgetBridge.badge(px(ringDp.coerceAtLeast(40)).coerceAtMost(420), true, false))
            views.setTextViewText(R.id.wgt_dj_caption, model.djCaption.ifBlank { "…" })
            views.setTextColor(R.id.wgt_dj_caption, white)
            text(R.id.wgt_subtitle, listOf(model.title, model.artist).filter { it.isNotBlank() }.joinToString(" · "), 0xb3ffffff.toInt(), 12f)
            transport(color = white)
            click(R.id.wgt_next, command(WidgetCommands.args(WidgetCommands.DJ_SKIP), "dj_skip"))
            views.setContentDescription(R.id.wgt_next, tr("Skip the DJ"))
            playButton(toggleTap(), white, 0xff14080a.toInt())
            click(R.id.wgt_dj_stage, djTap())
            views.setContentDescription(R.id.wgt_dj_stage, tr("Stop the DJ"))
            click(R.id.wgt_body, open(WidgetLinks.KIND_PLAYER))
        }

        /** The second line of a list row. */
        fun subtitle(item: WidgetShortcut): String = when (item.kind) {
            WidgetLinks.KIND_TRACK -> item.artist
            WidgetLinks.KIND_LIKED -> tr("Playlist")
            WidgetLinks.KIND_ALBUM -> listOf(tr("Album"), item.artist).filter { it.isNotBlank() }.joinToString(" · ")
            WidgetLinks.KIND_ARTIST -> tr("Artist")
            else -> listOf(tr("Playlist"), item.artist).filter { it.isNotBlank() }.joinToString(" · ")
        }

        fun cover(small: Boolean) {
            val feature = if (showTrack) null else feature()
            val white = 0xfff5f5f7.toInt()
            val dim = 0xd8f5f5f7.toInt()
            // The cover fills the widget, cropped to its shape and darkened behind the text.
            val sourceFile = if (showTrack) model.artFile else feature?.cover?.cover?.let { WidgetArt.cached(app, it, WidgetArt.TILE_PX) }
            if (!showTrack && feature?.cover != null && sourceFile == null && feature.cover.cover.isNotBlank()) wanted += feature.cover.cover
            val longest = max(width, height) * density
            val factor = min(1f, 520f / longest.coerceAtLeast(1f))
            val poster = WidgetArt.poster(
                sourceFile,
                (width * density * factor).roundToInt().coerceAtLeast(1),
                (height * density * factor).roundToInt().coerceAtLeast(1),
                radiusDp * density * factor,
                darken = true,
            )
            if (poster != null) views.setImageViewBitmap(R.id.wgt_cover, poster)
            visible(R.id.wgt_cover, poster != null)
            visible(R.id.wgt_scrim, false)
            visible(R.id.wgt_scrim_top, false)
            val text = if (poster != null) white else colors.text
            val secondary = if (poster != null) dim else colors.secondary
            val accent = if (poster != null) white else colors.accent
            val onAccent = if (poster != null) 0xff121214.toInt() else colors.onAccent
            val title = if (showTrack) model.title else feature!!.title
            val subtitle = if (showTrack) model.artist else feature!!.subtitle
            if (small) {
                text(R.id.wgt_title, title, text, 13f)
                text(R.id.wgt_subtitle, subtitle, secondary, 11f)
                visible(R.id.wgt_subtitle, height >= 110)
                djRing(style.dj && width >= 110, 34f)
                appButton(style.app && width >= 130, text)
            } else {
                text(R.id.wgt_eyebrow, if (showTrack) eyebrow() else greeting().uppercase(Locale.getDefault()), secondary, 10f)
                visible(R.id.wgt_hero, lyricsBlock(height >= WidgetLayoutRules.COVER_LYRIC_HEIGHT, text))
                text(R.id.wgt_title, title, text, 18f)
                text(R.id.wgt_subtitle, subtitle, secondary, 13f)
                djRing(style.dj, 34f)
                appButton(style.app, text)
                val extras = width >= WidgetLayoutRules.COVER_EXTRAS_WIDTH && showTrack
                like(style.like && extras, text)
                shuffleOnly(style.modes && extras, text)
                visible(R.id.wgt_prev, showTrack)
                visible(R.id.wgt_next, showTrack)
                // Narrow cover widgets give the skip buttons less padding so their icons stay legible.
                if (width < WidgetLayoutRules.COVER_SMALL_SIDE) {
                    val pad = px(6f)
                    views.setViewPadding(R.id.wgt_prev, pad, pad, pad, pad)
                    views.setViewPadding(R.id.wgt_next, pad, pad, pad, pad)
                }
                if (showTrack) transport(color = text)
                progress(style.progress && showTrack && height >= WidgetLayoutRules.COVER_PROGRESS_HEIGHT, R.id.wgt_progress_row, times = true, textColor = secondary)
            }
            playButton(if (showTrack) toggleTap() else feature!!.tap, accent, onAccent)
            click(R.id.wgt_body, open(if (showTrack) WidgetLinks.KIND_PLAYER else WidgetLinks.KIND_HOME))
        }

        fun forYou() {
            val shelves = WidgetFeed.sections(app, style)
            val pills = if (style.jump) model.jump else emptyList()
            val plan = WidgetLayoutRules.forYou(width, height, showTrack, pills.size, shelves.size)

            visible(R.id.wgt_header, plan.header)
            if (plan.header) {
                text(R.id.wgt_greet, greeting(), colors.text, 17f)
                text(R.id.wgt_greet_sub, tr(WidgetFeed.greetingLine(model.djActive)), colors.secondary, 11f)
                djRing(style.dj, 34f)
                icon(R.id.wgt_search, R.drawable.wgt_ic_search, colors.icon, 220, "Search")
                click(R.id.wgt_search, open(WidgetLinks.KIND_SEARCH))
                appButton(style.app)
            }

            visible(R.id.wgt_np, plan.nowPlaying)
            if (plan.nowPlaying) {
                views.setInt(R.id.wgt_np_bg, "setColorFilter", colors.chip)
                views.setInt(R.id.wgt_np_bg, "setImageAlpha", max(colors.chipAlpha, 0x22))
                text(R.id.wgt_title, model.title, colors.text, 13f)
                text(R.id.wgt_subtitle, if (model.playing) model.artist else tr("Continue listening") + " · " + model.artist, colors.secondary, 11f)
                views.setImageViewBitmap(R.id.wgt_art, trackCover(44f))
                transport()
                playButton(toggleTap())
                progress(style.progress, null, times = false)
                click(R.id.wgt_np_body, open(WidgetLinks.KIND_PLAYER))
            } else {
                visible(R.id.wgt_progress_l, false)
                visible(R.id.wgt_progress_d, false)
            }

            // Jump back in: two pills per row.
            val message = when {
                plan.pillRows > 0 -> null
                plan.coverRows > 0 || plan.nowPlaying -> null
                !model.signedIn -> "Sign in to Spotishit to see your music here"
                else -> "Play some music and your picks show up here"
            }
            visible(R.id.wgt_pills, plan.pillRows > 0 || message != null)
            if (plan.pillRows > 0 || message != null) {
                text(R.id.wgt_pills_label, tr(message ?: "Jump back in"), if (message != null) colors.secondary else colors.text, 13f)
            }
            PILL_ROWS.forEachIndexed { row, id -> visible(id, row < plan.pillRows) }
            PILLS.forEachIndexed { index, pill ->
                val row = index / 2
                if (row >= plan.pillRows) return@forEachIndexed
                val entry = pills.getOrNull(index)
                visible(pill.root, entry != null, gone = false)
                if (entry == null) return@forEachIndexed
                views.setInt(pill.bg, "setColorFilter", colors.chip)
                views.setInt(pill.bg, "setImageAlpha", max(colors.chipAlpha, 0x22))
                views.setImageViewBitmap(pill.art, item(entry, 46f, 12f, leftOnly = true))
                text(pill.name, if (entry.kind == WidgetLinks.KIND_LIKED) tr(entry.name) else entry.name, colors.text, 12f)
                click(pill.root, itemTap(entry, index, pills, "pill"))
            }

            // Cover rows: the picks, Made For You and the Library, in that order.
            val coverDp = WidgetLayoutRules.coverSize(width).toFloat()
            SHELVES.forEachIndexed { index, shelf ->
                val section = shelves.getOrNull(index)
                val show = index < plan.coverRows && section != null
                visible(shelf.root, show)
                if (!show || section == null) return@forEachIndexed
                text(shelf.label, tr(section.title), colors.text, 13f)
                shelf.tiles.forEachIndexed { slot, tile ->
                    if (slot >= plan.coversPerRow) {
                        visible(tile.root, false)
                        return@forEachIndexed
                    }
                    val entry = section.items.getOrNull(slot)
                    visible(tile.root, entry != null, gone = false)
                    if (entry == null) return@forEachIndexed
                    views.setImageViewBitmap(tile.art, item(entry, coverDp))
                    text(tile.name, if (entry.kind == WidgetLinks.KIND_LIKED) tr(entry.name) else entry.name, colors.secondary, 11f)
                    click(tile.root, itemTap(entry, slot, section.items, section.key))
                }
            }
            click(R.id.wgt_body, open(WidgetLinks.KIND_HOME))
        }
    }

    /** The background corner radius in dp for [style]; Automatic follows the system on Android 12 and later. */
    private fun cornerDp(context: Context, style: WidgetStyle): Int = when (style.corners) {
        WidgetConfig.CORNERS_SQUARE -> 0
        WidgetConfig.CORNERS_SMALL -> 8
        WidgetConfig.CORNERS_MEDIUM -> 16
        WidgetConfig.CORNERS_LARGE -> 32
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val px = context.resources.getDimension(android.R.dimen.system_app_widget_background_radius)
                (px / context.resources.displayMetrics.density).roundToInt().coerceIn(0, 40)
            }.getOrDefault(24)
        } else {
            24
        }
    }

    /**
     * A tap intent that starts MainActivity with the destination in its extras. Each destination gets
     * its own action, so the launcher keeps one pending intent per tile.
     */
    private fun openApp(
        context: Context,
        kind: String,
        id: String = "",
        name: String = "",
        artist: String = "",
    ): PendingIntent {
        val action = "com.music.spotui.widget.OPEN:$kind:$id:$name"
        val intent = Intent(context, MainActivity::class.java)
            .setAction(action)
            .putExtra(WidgetLinks.EXTRA_KIND, kind)
            .putExtra(WidgetLinks.EXTRA_ID, id)
            .putExtra(WidgetLinks.EXTRA_NAME, name)
            .putExtra(WidgetLinks.EXTRA_ARTIST, artist)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Images
    // ---------------------------------------------------------------------------------------

    /**
     * Loads the current track's cover and its colours on the art thread, then redraws. When the
     * cover cannot be loaded, it is tried again after each of [ART_RETRY_MS] while the same track
     * is current, as the lock screen does.
     */
    private fun loadTrackArt(app: Context, attempt: Int = 0) {
        artWorker.execute {
            val url = WidgetState.prefs(app).getString(WidgetState.KEY_ART_URL, "").orEmpty()
            if (url.isBlank()) return@execute
            if (storeTrackArt(app, url)) {
                requestRender(app)
                return@execute
            }
            val wait = ART_RETRY_MS.getOrNull(attempt) ?: return@execute
            main.postDelayed({
                val prefs = WidgetState.prefs(app)
                if (prefs.getString(WidgetState.KEY_ART_URL, "") == url &&
                    prefs.getString(WidgetState.KEY_ART_FILE, "").isNullOrBlank()
                ) {
                    loadTrackArt(app, attempt + 1)
                }
            }, wait)
        }
    }

    /** Stores the cover file and colours for [url] when it is still the current track. Not on the main thread. */
    private fun storeTrackArt(app: Context, url: String): Boolean {
        val file = WidgetArt.fetch(app, url, WidgetArt.TRACK_PX) ?: return false
        val colors = WidgetArt.colors(file)
        val prefs = WidgetState.prefs(app)
        if (prefs.getString(WidgetState.KEY_ART_URL, "") != url) return false
        prefs.edit().apply {
            putString(WidgetState.KEY_ART_FILE, file.path)
            if (colors != null) {
                putInt(WidgetState.KEY_TOP, colors.top)
                putInt(WidgetState.KEY_BOTTOM, colors.bottom)
                putInt(WidgetState.KEY_ACCENT, colors.accent)
            }
        }.commit()
        return true
    }

    /** Downloads the suggestion covers that a redraw found missing on the art thread, then redraws once. */
    private fun fetchCovers(app: Context, urls: Collection<String>) {
        val now = SystemClock.elapsedRealtime()
        val todo = urls.filter { url ->
            val failed = failedFetches[url]
            (failed == null || now - failed > RETRY_FETCH_MS) && fetching.add(url)
        }
        if (todo.isEmpty()) return
        artWorker.execute {
            var loaded = false
            for (url in todo) {
                if (WidgetArt.fetch(app, url, WidgetArt.TILE_PX) != null) {
                    loaded = true
                } else {
                    failedFetches[url] = SystemClock.elapsedRealtime()
                }
                fetching.remove(url)
            }
            if (loaded) requestRender(app)
        }
    }

    /** Deletes stored covers that nothing shows any more. */
    private fun pruneImages(app: Context) {
        val keep = HashSet<File>()
        val prefs = WidgetState.prefs(app)
        prefs.getString(WidgetState.KEY_ART_FILE, "")?.takeIf { it.isNotBlank() }?.let { keep += File(it) }
        val items = WidgetFeed.jump(app) + WidgetState.next(app) + WidgetState.picks(app).second +
            WidgetState.homeSections(app).flatMap { it.second } + WidgetState.shortcuts(app)
        items.forEach { if (it.cover.isNotBlank()) keep += WidgetArt.file(app, it.cover, WidgetArt.TILE_PX) }
        WidgetArt.prune(app, keep)
    }

    // ---------------------------------------------------------------------------------------
    // Live progress, lyrics and the state check
    // ---------------------------------------------------------------------------------------

    /**
     * Reads the playback position and the live state ([Live]). Main thread only, because the
     * player and the app's playback state live there.
     */
    private fun capturePosition() {
        if (Looper.myLooper() != Looper.getMainLooper() || !serviceAlive) return
        runCatching {
            val state = SongPlayer.currentState()
            val now = SystemClock.uptimeMillis()
            val reported = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
            val playing = state?.playingState?.value == true
            reportedMs = reported
            positionMs = smoothPosition(reported, now, playing, state?.songId?.value ?: 0, SongPlayer.getPlaybackSpeed())
            durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
            positionAt = SystemClock.elapsedRealtime()
            positionUptime = now
        }
        runCatching {
            val state = SongPlayer.currentState() ?: return@runCatching
            val talking = DjWidgetBridge.talking()
            live = Live(
                playing = state.playingState.value || talking,
                songId = state.songId.value,
                djActive = DjWidgetBridge.active(),
                djTalking = talking,
                caption = if (talking) DjWidgetBridge.caption() else "",
            )
        }
    }

    /** Recent readings for [smoothPosition]: when each was read and its position minus speed × time. */
    private val clockSamples = ArrayDeque<Pair<Long, Double>>()
    private var clockSong = Int.MIN_VALUE
    private var clockSpeed = 1f

    /**
     * The playback position at [now] ([SystemClock.uptimeMillis]) from the player's [reported]
     * position. With hardware offload the S25 reports the position in steps of about 240 ms, so a
     * reading can be up to one step old, which made lyric lines land early or late by different
     * amounts. A reading is never ahead of the true position at the moment it is read, so the
     * largest of (reading - speed x time read) over the last two seconds, carried forward to [now],
     * is the closest estimate. It is kept within [CLOCK_STEP_MS] of the reading, and a reading
     * well behind it (a seek back or a stall), a new song, a new speed or a pause starts over.
     */
    private fun smoothPosition(reported: Long, now: Long, playing: Boolean, songId: Int, speed: Float): Long {
        if (!playing || songId != clockSong || abs(speed - clockSpeed) > 0.001f) {
            clockSamples.clear()
            clockSong = songId
            clockSpeed = speed
            if (!playing) return reported
        }
        val offset = reported - speed.toDouble() * now
        val best = clockSamples.maxOfOrNull { it.second }
        if (best != null && offset < best - CLOCK_JUMP_MS) clockSamples.clear()
        clockSamples.addLast(now to offset)
        while (clockSamples.size > 1 && now - clockSamples.first().first > CLOCK_WINDOW_MS) clockSamples.removeFirst()
        val estimate = (clockSamples.maxOf { it.second } + speed.toDouble() * now).toLong()
        return estimate.coerceIn(reported, reported + CLOCK_STEP_MS)
    }

    /**
     * Compares the widgets with the live state and redraws them when they differ, for example when
     * a skip, a player change or the DJ left them behind. When the song itself changed and no
     * snapshot reported it, the track is read from the app's playback state first.
     */
    private fun check(app: Context) {
        val now = live ?: return
        if (now.signature == drawnSignature) return
        if (renderQueued.get() || SystemClock.elapsedRealtime() - renderedAt < 700L) return
        val prefs = WidgetState.prefs(app)
        if (now.songId != prefs.getInt(KEY_SONG_ID, Int.MIN_VALUE)) {
            pull(app)
        } else {
            prefs.edit().putBoolean(WidgetState.KEY_PLAYING, now.playing).apply()
            requestRender(app)
        }
    }

    /** Reads the current track from the app's playback state and records it like a snapshot. Main thread. */
    private fun pull(app: Context) {
        val state = SongPlayer.currentState() ?: return
        val queue = state.queue.value
        val index = state.songIndex.value
        val songId = state.songId.value
        val prefs = WidgetState.prefs(app)
        val liked = runCatching {
            app.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE).contains(songId.toString())
        }.getOrDefault(false)
        update(
            app,
            WidgetSnapshot(
                title = state.title.value,
                artist = state.singer.value,
                playing = live?.playing ?: state.playingState.value,
                hasPrevious = index > 0,
                art = state.coverUri.value,
                trackId = queue.firstOrNull { it.id == songId }?.spotifyTrackId.orEmpty(),
                songId = songId,
                liked = liked,
                shuffle = prefs.getBoolean(WidgetState.KEY_SHUFFLE, false),
                repeat = state.trackRepeat.value.name,
                preparing = state.preparingState.value,
                next = WidgetUpNext.rows(queue, index),
            ),
        )
    }

    /** The second of the track the progress bars were last moved to. */
    private var tickSecond = -1L

    /** When the next tick is due, in [SystemClock.uptimeMillis] time; 0 when none is planned. */
    private var tickDueAt = 0L

    /**
     * Runs on the main thread while the screen is on, the service runs and widgets are placed.
     * While music plays it moves the progress bars each second and the lyrics exactly when the
     * next word, part or line starts; at any time it checks the widgets against the live state.
     */
    private val tick = object : Runnable {
        override fun run() {
            val app = appContext ?: return
            if (!tickerRunning) return
            capturePosition()
            ensureLyrics(app)
            check(app)
            val playing = live?.playing ?: WidgetState.prefs(app).getBoolean(WidgetState.KEY_PLAYING, false)
            if (tickDueAt > 0L && Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "tick late=${SystemClock.uptimeMillis() - tickDueAt} position=$positionMs reported=$reportedMs")
            }
            // While paused nothing moves, and play, pause, snapshot and DJ changes restart the
            // ticker at once, so the comparison with the live state runs less often. While
            // Spotishit's own screen is in front, the launcher and its widgets are covered, so no
            // progress or lyric moves are sent and the comparison runs at the paused rate too;
            // when the app is hidden the ticker restarts at once (see watchFront).
            val inFront = SpicyPerformance.inFront()
            val limit = if (playing && !inFront) WATCH_MS else PAUSED_WATCH_MS
            var wait = limit
            if (playing && !inFront) wait = min(wait, sendMoves(app))
            // Planned against the time the position was read, so the work of this tick does not
            // push the next change later.
            val now = SystemClock.uptimeMillis()
            val base = if (now - positionUptime in 0L..200L) positionUptime else now
            tickDueAt = maxOf(now + 10L, base + wait.coerceIn(20L, limit))
            main.postAtTime(this, tickDueAt)
        }
    }

    /** Sends the progress and lyrics changes as small partial updates; returns the wait until the next change. */
    private fun sendMoves(app: Context): Long {
        val manager = AppWidgetManager.getInstance(app)
        val liveSetting = WidgetConfig.live(app)
        val second = positionMs / 1000L
        val moveProgress = liveSetting != WidgetConfig.LIVE_OFF && second != tickSecond &&
            (liveSetting != WidgetConfig.LIVE_SAVER || second % 5L == 0L || tickSecond < 0L)
        if (moveProgress) tickSecond = second
        val value = WidgetLayoutRules.progress(positionMs, durationMs)
        val elapsed = WidgetLayoutRules.time(positionMs)
        val total = WidgetLayoutRules.time(durationMs)
        var wait = Long.MAX_VALUE
        var progressShown = false
        for ((id, entry) in drawn) {
            var views: RemoteViews? = null
            if (entry.progress) {
                progressShown = true
                if (moveProgress) {
                    views = RemoteViews(app.packageName, entry.layoutId)
                    views.setProgressBar(R.id.wgt_progress_l, 1000, value, false)
                    views.setProgressBar(R.id.wgt_progress_d, 1000, value, false)
                    if (entry.times) {
                        views.setTextViewText(R.id.wgt_elapsed, elapsed)
                        views.setTextViewText(R.id.wgt_duration, total)
                    }
                }
            }
            if (entry.lyrics != LYRICS_NONE) {
                val frame = lyricFrame(app, entry, positionMs)
                frame?.let { wait = min(wait, it.waitMs) }
                val target = views ?: RemoteViews(app.packageName, entry.layoutId)
                val shownKey = entry.key
                if (showLyrics(target, entry, frame, full = false)) {
                    views = target
                    // Timing trace, enabled with: adb shell setprop log.tag.SpotishitWidgets DEBUG
                    if (entry.key != shownKey && Log.isLoggable(TAG, Log.DEBUG)) {
                        Log.d(TAG, "lyric key=${entry.key} position=$positionMs start=${frame?.startMs}")
                    }
                }
            }
            views?.let { runCatching { manager.partiallyUpdateAppWidget(id, it) } }
        }
        // Line the progress updates up with the second boundaries of the track, so the time ticks evenly.
        if (progressShown && liveSetting != WidgetConfig.LIVE_OFF) wait = min(wait, 1000L - (positionMs % 1000L) + 30L)
        return if (wait == Long.MAX_VALUE) WATCH_MS else wait
    }

    /**
     * Starts or stops the ticker for the current state: it runs while the service runs, the screen
     * is on and widgets are placed. Main thread only.
     */
    private fun updateTicker(app: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { updateTicker(app) }
            return
        }
        attach(app)
        if (serviceAlive && drawn.isNotEmpty()) watchScreen(app)
        val interactive = runCatching { app.getSystemService(PowerManager::class.java).isInteractive }.getOrDefault(true)
        val wanted = serviceAlive && interactive && drawn.isNotEmpty()
        if (wanted) {
            // A change of state needs the next frame at once, not after the current wait.
            if (!tickerRunning) tickSecond = -1L
            tickerRunning = true
            main.removeCallbacks(tick)
            tickDueAt = 0L
            main.post(tick)
        } else if (tickerRunning) {
            stopTicker()
        }
    }

    private fun stopTicker() {
        tickerRunning = false
        main.removeCallbacks(tick)
    }

    /** Stops the updates while the screen is off and redraws when it turns on. */
    private fun watchScreen(app: Context) {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    stopTicker()
                } else {
                    capturePosition()
                    requestRender(app)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        }
    }

    /** Redraws when the current track is liked or unliked anywhere in the app. Main thread only. */
    private fun watchLikes(app: Context) {
        val prefs = app.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { liked, key ->
            val state = WidgetState.prefs(app)
            val current = state.getInt(KEY_SONG_ID, Int.MIN_VALUE)
            if (key == null || key == current.toString()) {
                state.edit().putBoolean(WidgetState.KEY_LIKED, liked.contains(current.toString())).apply()
                requestRender(app)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        likedListener = listener
    }

    /** Asks for a redraw at the next change of the greeting or the part of the day, without waking the device. */
    private fun scheduleRefresh(app: Context) {
        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)
        val next = BOUNDARY_HOURS.firstOrNull { it > hour }
        val at = (now.clone() as Calendar).apply {
            if (next == null) {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, BOUNDARY_HOURS.first())
            } else {
                set(Calendar.HOUR_OF_DAY, next)
            }
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 5)
            set(Calendar.MILLISECOND, 0)
        }
        val intent = Intent(app, WidgetActionReceiver::class.java).setAction(ACTION_REFRESH)
        val pending = PendingIntent.getBroadcast(app, ACTION_REFRESH.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            app.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, at.timeInMillis, pending)
        }.onFailure { Log.w(TAG, "The widget refresh could not be scheduled", it) }
    }

    /** Song id of the current track, used to follow its like state. */
    private const val KEY_SONG_ID = "songId"
}
