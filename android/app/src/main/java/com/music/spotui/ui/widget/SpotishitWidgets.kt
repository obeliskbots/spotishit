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

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import com.music.spotui.R
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.threads.Workers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Draws the home screen widgets and keeps their stored state current.
 *
 * PlaybackService reports track, play-state, queue and artwork changes through [update], the
 * Library reports its shortcuts through [WidgetState.saveLibrary] and the Home feed through
 * [WidgetFeed.homeLoaded]. Each change redraws the widgets from the stored state on a background
 * thread. Each widget is drawn with the layout that suits its current size (see
 * [WidgetLayoutRules]) and its style (see [WidgetConfig]); [WidgetBinder] fills its views.
 *
 * While music plays, the screen is on and Spotishit's own screen is not in front, the progress bars
 * move with small partial updates that carry no images (see [WidgetTicker]); nothing moves while
 * the screen is off, playback is paused or the app covers the launcher.
 */
object SpotishitWidgets {
    /**
     * Session command sent by the play button of widgets drawn by earlier versions. PlaybackService
     * toggles playback when it receives it, from a controller of its own package only.
     */
    const val TOGGLE_COMMAND = "com.music.spotui.widget.TOGGLE"

    private const val TAG = "SpotishitWidgets"

    /**
     * Longest time a new track waits for its cover before the widget is drawn without it. Covers
     * the app has shown are usually on disk already and arrive well within it.
     */
    const val ART_WAIT_MS = 300L

    /** How long the list of placed widgets is kept: a change of song asks for it several times. */
    private const val PLACED_MS = 1_000L

    /** The three widget providers and the kind each one draws. */
    private val PROVIDERS: List<Pair<Class<out AppWidgetProvider>, WidgetKind>> = listOf(
        CompactWidget::class.java to WidgetKind.PLAYER,
        LibraryWidget::class.java to WidgetKind.FOR_YOU,
        CoverWidget::class.java to WidgetKind.COVER,
    )

    /** Draws widgets, loads images and reads the history files, one job at a time. */
    private val worker: ExecutorService = Workers.single("spotishit-widgets", Thread.NORM_PRIORITY - 1)

    private val main = Handler(Looper.getMainLooper())
    private val renderQueued = AtomicBoolean(false)

    @Volatile
    internal var appContext: Context? = null
        private set

    internal val drawn = ConcurrentHashMap<Int, DrawnWidget>()

    /** The [WidgetPlayback.Live.signature] the widgets were last drawn with, and when; the ticker compares it with the live state. */
    @Volatile
    private var drawnSignature = ""

    @Volatile
    private var renderedAt = 0L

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
        WidgetPlayback.serviceAlive = true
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
                .putBoolean(WidgetState.KEY_SAVABLE, snapshot.savable)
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
        WidgetPlayback.capture()
        ensureLyrics(app)
        if (artChanged && snapshot.art.isNotBlank()) {
            WidgetCovers.loadTrackArt(app)
            requestRender(app, ART_WAIT_MS)
        } else {
            requestRender(app)
        }
        WidgetTicker.update(app)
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
        WidgetPlayback.serviceAlive = true
        main.post {
            WidgetPlayback.capture()
            WidgetState.prefs(app).edit()
                .putBoolean(WidgetState.KEY_PLAYING, WidgetPlayback.live?.playing ?: playing)
                .putLong(WidgetState.KEY_POSITION, WidgetPlayback.positionMs)
                .putLong(WidgetState.KEY_DURATION, WidgetPlayback.durationMs)
                .apply()
            ensureLyrics(app)
            requestRender(app)
            WidgetTicker.update(app)
        }
    }

    /** The AI DJ started, stopped, began or ended a talk, or changed what it says. Main thread. */
    private fun djChanged(app: Context) {
        if (!WidgetPlayback.serviceAlive) return
        WidgetPlayback.capture()
        requestRender(app)
        WidgetTicker.update(app)
    }

    /**
     * Loads the current track's synced lyrics when a placed widget shows them. Needs the track
     * length, so it is called again by the ticker until the player knows it. Main thread only.
     */
    internal fun ensureLyrics(app: Context) {
        if (WidgetPlayback.durationMs <= 0L) return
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
        WidgetLyrics.want(app, trackId, title, artist, WidgetPlayback.durationMs) { requestRender(app) }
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
        if (WidgetPlayback.durationMs <= 0L) return false
        val prefs = WidgetState.prefs(app)
        val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
        if (title.isBlank()) return false
        val trackId = prefs.getString(WidgetState.KEY_TRACK_ID, "").orEmpty()
        val artist = prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty()
        val manager = AppWidgetManager.getInstance(app)
        if (placed(app, manager).none { (id, _) -> WidgetConfig.load(app, id).lyrics }) return false
        return WidgetLyrics.reload(app, trackId, title, artist, WidgetPlayback.durationMs) { requestRender(app) }
    }

    /** Records that playback has stopped, for example when PlaybackService shuts down, and redraws the widgets. */
    fun playbackStopped(context: Context) {
        val app = context.applicationContext
        WidgetPlayback.capture()
        WidgetPlayback.serviceAlive = false
        WidgetState.prefs(app).edit()
            .putBoolean(WidgetState.KEY_PLAYING, false)
            .putBoolean(WidgetState.KEY_PREPARING, false)
            .putLong(WidgetState.KEY_POSITION, WidgetPlayback.positionMs)
            .putLong(WidgetState.KEY_DURATION, WidgetPlayback.durationMs)
            .apply()
        WidgetTicker.stop()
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
        main.post { WidgetTicker.update(app) }
    }

    /**
     * Brings everything up to date: works out the picks when they are stale, redraws, loads the
     * covers and schedules the next greeting change. Called when the launcher asks for an update,
     * after a reboot and at the greeting changes. [done] runs on the worker afterwards.
     */
    internal fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        attach(app)
        placedChanged()
        worker.execute {
            try {
                if (hasWidgets(app)) {
                    if (WidgetFeed.picksStale(app)) WidgetFeed.refreshPicks(app)
                    val prefs = WidgetState.prefs(app)
                    val url = prefs.getString(WidgetState.KEY_ART_URL, "").orEmpty()
                    if (url.isNotBlank() && prefs.getString(WidgetState.KEY_ART_FILE, "").isNullOrBlank()) {
                        WidgetCovers.storeTrackArt(app, url)
                    }
                    renderAllNow(app, renewed = true)
                    WidgetCovers.pruneImages(app)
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
        placedChanged()
        worker.execute {
            val manager = AppWidgetManager.getInstance(app)
            val kind = kindOf(manager, widgetId) ?: return@execute
            val generation = HomeCache.generation()
            val model = WidgetModel.load(app)
            val wanted = LinkedHashSet<String>()
            // A draw that spans an account change is replaced by a full redraw.
            if (!draw(app, manager, widgetId, kind, model, wanted, generation)) {
                requestRender(app)
                return@execute
            }
            // The cover of the current song was not stored while no widget was placed.
            if (WidgetCovers.lacksTrackArt(app)) WidgetCovers.loadTrackArt(app)
            WidgetCovers.fetchCovers(app, wanted)
            // The other widgets may not have been drawn by this process, so their parts stay noted.
            WidgetRefreshPlan.plan(app, WidgetRefreshPlan.clockShown(app) or (drawn[widgetId]?.clock ?: 0))
            main.post { WidgetTicker.update(app) }
        }
    }

    /** Forgets the removed widgets. */
    internal fun removed(context: Context, widgetIds: IntArray) {
        placedChanged()
        widgetIds.forEach { drawn.remove(it) }
        WidgetConfig.forget(context.applicationContext, widgetIds)
    }

    /** True when at least one Spotishit widget is on a home screen. */
    fun hasWidgets(context: Context): Boolean = placed(context, AppWidgetManager.getInstance(context)).isNotEmpty()

    /** The placed widgets as Android named them at [at]. */
    private class Placed(val widgets: List<Pair<Int, WidgetKind>>, val at: Long)

    @Volatile
    private var lastPlaced: Placed? = null

    /** Counts the reports of the launcher, so that an answer from before one of them is not kept. */
    private val placedChanges = AtomicInteger()

    /** The placed widgets, with their kinds. */
    internal fun placed(context: Context, manager: AppWidgetManager): List<Pair<Int, WidgetKind>> {
        val now = SystemClock.elapsedRealtime()
        lastPlaced?.let { if (now - it.at < PLACED_MS) return it.widgets }
        val changes = placedChanges.get()
        val widgets = PROVIDERS.flatMap { (provider, kind) ->
            runCatching { manager.getAppWidgetIds(ComponentName(context, provider)).toList() }
                .getOrDefault(emptyList())
                .map { it to kind }
        }
        val placed = Placed(widgets, now)
        lastPlaced = placed
        // A widget that was placed or removed meanwhile may be missing from the answer.
        if (placedChanges.get() != changes) lastPlaced = null
        return widgets
    }

    /** A widget was placed, removed or restored, so Android is asked again. */
    private fun placedChanged() {
        placedChanges.incrementAndGet()
        lastPlaced = null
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
     * current state. Used by the live previews in Settings, on a worker thread.
     */
    internal fun preview(context: Context, kind: WidgetKind, widthDp: Int, heightDp: Int, style: WidgetStyle): RemoteViews {
        val app = context.applicationContext
        attach(app)
        WidgetCovers.awaitTrackArt(app)
        val wanted = LinkedHashSet<String>()
        val views = build(app, kind, widthDp, heightDp, style, WidgetModel.load(app), wanted, null)
        WidgetCovers.fetchCovers(app, wanted)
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
        return WidgetColorSources.read(app, prefs) to art
    }

    // ---------------------------------------------------------------------------------------
    // Drawing
    // ---------------------------------------------------------------------------------------

    internal fun attach(app: Context) {
        if (appContext == null) appContext = app
        if (likedListener == null && Looper.myLooper() == Looper.getMainLooper()) {
            watchLikes(app)
            runCatching { DjWidgetBridge.watch { djChanged(app) } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) WidgetTicker.watchFront(app)
    }

    /** Queues one redraw of every widget, [delayMs] from now; queued redraws are combined. */
    internal fun requestRender(app: Context, delayMs: Long = 0L) {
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

    /** Redraws every placed widget. Runs on the worker. [renewed] is set for the redraw of [refresh]. */
    private fun renderAllNow(app: Context, renewed: Boolean = false) {
        val manager = AppWidgetManager.getInstance(app)
        val widgets = placed(app, manager)
        if (widgets.isEmpty()) {
            drawn.clear()
            main.post { WidgetTicker.stop() }
            return
        }
        val now = WidgetPlayback.live
        // The account generation the rows are read under. A render that spans an account change
        // is dropped before it reaches the launcher and drawn again, so the rows of two accounts
        // are never sent together.
        val generation = HomeCache.generation()
        val model = WidgetModel.load(app)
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
        WidgetCovers.fetchCovers(app, wanted)
        val shown = widgets.fold(0) { all, (id, _) -> all or (drawn[id]?.clock ?: 0) }
        WidgetRefreshPlan.plan(app, shown, renewed)
        // The picks were not shown at the last change of the part of the day, so they are worked out now.
        if (shown and WidgetClock.DAY_PART != 0 && WidgetFeed.picksOfOtherPart(app) && WidgetFeed.refreshPicks(app)) {
            requestRender(app)
        }
        main.post { WidgetTicker.update(app) }
    }

    /**
     * Builds and sends widget [id]. Returns false, without sending, when the account changed
     * since [generation] was read, because the views may then hold rows of both accounts.
     */
    private fun draw(app: Context, manager: AppWidgetManager, id: Int, kind: WidgetKind, model: WidgetModel, wanted: MutableSet<String>, generation: Long): Boolean {
        try {
            val (width, height) = size(app, manager, id, kind)
            val views = build(app, kind, width, height, WidgetConfig.load(app, id).forSong(model.savable), model, wanted, id)
            if (!renderStillCurrent(generation)) return false
            manager.updateAppWidget(id, views)
        } catch (error: Exception) {
            Log.w(TAG, "Widget $id could not be drawn", error)
        }
        return true
    }

    /** True while no account change happened since [generation] was read from the account data. */
    internal fun renderStillCurrent(generation: Long): Boolean = HomeCache.generation() == generation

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
        model: WidgetModel,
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
        val bind = WidgetBinder(app, views, style, colors, model, wanted, widthDp, heightDp, widgetId == null)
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
        val entry = DrawnWidget(
            layoutId,
            bind.progressShown,
            bind.timesShown,
            bind.lyrics,
            bind.lyricLit,
            bind.lyricDim,
            bind.lyricWidthPx,
            bind.lyricTextPx,
            bind.clock or if (WidgetPalette.followsPhone(style, model.sources)) WidgetClock.PHONE_LOOK else 0,
        )
        if (widgetId != null) entry.continueFrom(drawn[widgetId])
        if (entry.lyrics != WidgetLyricsPages.LYRICS_NONE) {
            WidgetLyricsPages.showDots(views, model.playing, ColorStateList.valueOf(bind.lyricLit))
            if (entry.lyrics == WidgetLyricsPages.LYRICS_BLOCK) {
                views.setTextColor(R.id.wgt_lyric_a_next, bind.lyricNext)
                views.setTextColor(R.id.wgt_lyric_b_next, bind.lyricNext)
                views.setTextColor(R.id.wgt_lyric_d_next, bind.lyricDim)
            }
            WidgetLyricsPages.show(views, entry, WidgetLyricsPages.frame(app, entry, model.position), full = true)
        }
        if (widgetId != null) drawn[widgetId] = entry
        return views
    }

    /**
     * Compares the widgets with the live state and redraws them when they differ, for example when
     * a skip, a player change or the DJ left them behind. When the song itself changed and no
     * snapshot reported it, the track is read from the app's playback state first.
     */
    internal fun check(app: Context) {
        val now = WidgetPlayback.live ?: return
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
            isSongLiked(app, songId.toString())
        }.getOrDefault(false)
        val song = queue.firstOrNull { it.id == songId }
        update(
            app,
            WidgetSnapshot(
                title = state.title.value,
                artist = state.singer.value,
                playing = WidgetPlayback.live?.playing ?: state.playingState.value,
                hasPrevious = index > 0,
                art = state.coverUri.value,
                trackId = song?.spotifyTrackId.orEmpty(),
                songId = songId,
                liked = liked,
                savable = com.music.spotui.ui.components.SaveSheet.canSave(song?.url),
                shuffle = prefs.getBoolean(WidgetState.KEY_SHUFFLE, false),
                repeat = state.trackRepeat.value.name,
                preparing = state.preparingState.value,
                next = WidgetUpNext.rows(queue, index),
            ),
        )
    }

    /** Redraws when the current track is liked or unliked anywhere in the app. Main thread only. */
    private fun watchLikes(app: Context) {
        val prefs = app.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> likeChanged(app, key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        likedListener = listener
    }

    /** Redraws when the song [songId], or with null any song, was liked or unliked and is the current track. */
    internal fun likeChanged(app: Context, songId: String?) {
        val state = WidgetState.prefs(app)
        val current = state.getInt(KEY_SONG_ID, Int.MIN_VALUE).toString()
        if (songId != null && songId != current) return
        state.edit().putBoolean(WidgetState.KEY_LIKED, isSongLiked(app, current)).apply()
        requestRender(app)
    }

    /** Song id of the current track, used to follow its like state. */
    private const val KEY_SONG_ID = "songId"
}
