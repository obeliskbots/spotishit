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

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import com.music.spotui.MainActivity
import com.music.spotui.R
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.stream.Looks
import com.music.spotui.stream.Lang
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Draws the home screen widgets and keeps their stored state current.
 *
 * PlaybackService reports track, play-state and artwork changes through [update], and the Library
 * reports its shortcuts through [WidgetState.saveLibrary]. Each change redraws the widgets from
 * the stored state. Nothing polls and nothing is scheduled on a timer.
 */
object SpotishitWidgets {
    /**
     * Session command that the widget's play button sends. PlaybackService toggles playback when it
     * receives it, from a controller of its own package only.
     */
    const val TOGGLE_COMMAND = "com.music.spotui.widget.TOGGLE"

    private const val TAG = "SpotishitWidgets"

    /** Edge length of the cover kept for the current track; the widget shows it at 40 dp. */
    private const val ARTWORK_PX = 128

    /** Edge length of each library shortcut cover; the grid shows them at 44 dp. */
    private const val COVER_PX = 96

    /** Pixels per dp for the background bitmap. The bitmap is stretched to the widget, so this only sets its sharpness. */
    private const val PX_PER_DP = 1.25f
    private const val MIN_BACKGROUND_WIDTH_PX = 160
    private const val MAX_BACKGROUND_WIDTH_PX = 360
    private const val MIN_BACKGROUND_HEIGHT_PX = 48
    private const val MAX_BACKGROUND_HEIGHT_PX = 260

    /** Opacity of the tint at its top and bottom edges, matching the mini player's translucent ambience. */
    private const val TINT_ALPHA_TOP = 0xE0
    private const val TINT_ALPHA_BOTTOM = 0xD1

    /** Alpha of the previous button when there is no earlier track. */
    private const val DIMMED_ALPHA = 90

    /** Alpha of the divider line in the player-with-shortcuts widget. */
    private const val DIVIDER_ALPHA = 0x55

    /** Size used when the launcher reports no width. */
    private const val DEFAULT_WIDTH_DP = 250
    private const val DEFAULT_COMPACT_HEIGHT_DP = 58
    private const val DEFAULT_LARGE_HEIGHT_DP = 132

    /** One tile of the shortcut grid: its container, cover and name views. */
    private class Tile(val container: Int, val cover: Int, val name: Int)

    private val tiles = listOf(
        Tile(R.id.tile0, R.id.cover0, R.id.name0),
        Tile(R.id.tile1, R.id.cover1, R.id.name1),
        Tile(R.id.tile2, R.id.cover2, R.id.name2),
        Tile(R.id.tile3, R.id.cover3, R.id.name3),
        Tile(R.id.tile4, R.id.cover4, R.id.name4),
        Tile(R.id.tile5, R.id.cover5, R.id.name5),
        Tile(R.id.tile6, R.id.cover6, R.id.name6),
        Tile(R.id.tile7, R.id.cover7, R.id.name7),
    )

    /**
     * True while PlaybackService is alive in this process. A force-stop kills the process without
     * running onDestroy, so a stored "playing" flag is shown only when this flag is set.
     */
    @Volatile
    private var serviceAlive = false

    /** Runs artwork downloads and image writes off the main thread. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * Records the playback state reported by PlaybackService and redraws the widgets. A snapshot
     * without a title only clears the playing flag, so the last track stays on the widgets.
     */
    internal fun update(context: Context, snapshot: WidgetSnapshot) {
        val app = context.applicationContext
        serviceAlive = true
        val prefs = WidgetState.prefs(app)
        val hasTrack = snapshot.title.isNotBlank()
        val artChanged = hasTrack && prefs.getString(WidgetState.KEY_ART_URL, "") != snapshot.art
        val editor = prefs.edit().putBoolean(WidgetState.KEY_PLAYING, hasTrack && snapshot.playing)
        if (hasTrack) {
            editor
                .putString(WidgetState.KEY_TITLE, snapshot.title)
                .putString(WidgetState.KEY_ARTIST, snapshot.artist)
                .putString(WidgetState.KEY_ART_URL, snapshot.art)
                .putBoolean(WidgetState.KEY_PREVIOUS, snapshot.hasPrevious)
        }
        if (artChanged && snapshot.art.isBlank()) {
            editor
                .putString(WidgetState.KEY_ART_FILE, "")
                .putInt(WidgetState.KEY_TOP, WidgetRules.DEFAULT_TOP)
                .putInt(WidgetState.KEY_BOTTOM, WidgetRules.DEFAULT_BOTTOM)
        }
        editor.apply()
        if (artChanged && snapshot.art.isNotBlank()) {
            loadCurrentArtwork(app)
        }
        renderAll(app)
    }

    internal fun loadCurrentArtwork(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        if (manager.getAppWidgetIds(ComponentName(app, CompactWidget::class.java)).isEmpty() &&
            manager.getAppWidgetIds(ComponentName(app, LibraryWidget::class.java)).isEmpty()) return
        worker.execute {
            val prefs = WidgetState.prefs(app)
            val url = prefs.getString(WidgetState.KEY_ART_URL, "").orEmpty()
            if (url.isBlank()) return@execute
            val file = File(widgetDir(app), "art_${url.hashCode()}.png")
            if (prefs.getString(WidgetState.KEY_ART_FILE, "") != file.path || !file.isFile) {
                loadArtwork(app, url)
            }
        }
    }

    /**
     * Records the play state reported by the media session's player and redraws the widgets. A
     * restored session starts asynchronously, so the player listener is the source that reports it.
     */
    fun playingChanged(context: Context, playing: Boolean) {
        val app = context.applicationContext
        serviceAlive = true
        WidgetState.prefs(app).edit().putBoolean(WidgetState.KEY_PLAYING, playing).apply()
        renderAll(app)
    }

    /** Records that playback has stopped, for example when PlaybackService shuts down, and redraws the widgets. */
    fun playbackStopped(context: Context) {
        serviceAlive = false
        val app = context.applicationContext
        WidgetState.prefs(app).edit().putBoolean(WidgetState.KEY_PLAYING, false).apply()
        renderAll(app)
    }

    /**
     * Downloads the cover for [url] at widget size, stores the tint extracted from it and redraws.
     * The result is discarded when another track has started in the meantime.
     */
    private fun loadArtwork(context: Context, url: String) {
        runCatching {
            val bitmap = Glide.with(context).asBitmap().load(url).submit(ARTWORK_PX, ARTWORK_PX).get()
            val file = File(widgetDir(context), "art_${url.hashCode()}.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            widgetDir(context).listFiles { entry -> entry.name.startsWith("art_") && entry != file }
                ?.forEach { it.delete() }
            val palette = Palette.from(bitmap).generate()
            val (top, bottom) = WidgetRules.ambience(palette.darkVibrantSwatch?.rgb, palette.mutedSwatch?.rgb)
            val prefs = WidgetState.prefs(context)
            if (prefs.getString(WidgetState.KEY_ART_URL, "") == url) {
                prefs.edit()
                    .putString(WidgetState.KEY_ART_FILE, file.path)
                    .putInt(WidgetState.KEY_TOP, top)
                    .putInt(WidgetState.KEY_BOTTOM, bottom)
                    .apply()
                renderAll(context)
            }
        }.onFailure { Log.w(TAG, "The widget artwork could not be loaded", it) }
    }

    /**
     * Caches the covers of the given shortcuts at tile size, deletes covers that are no longer
     * listed, and redraws the widgets once the covers are ready.
     */
    internal fun loadShortcutArt(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        val widgetIds = manager.getAppWidgetIds(ComponentName(app, LibraryWidget::class.java))
        if (widgetIds.isEmpty()) return
        worker.execute {
            val items = WidgetState.shortcuts(app)
            val count = manager.getAppWidgetIds(ComponentName(app, LibraryWidget::class.java))
                .maxOfOrNull { id ->
                    val height = manager.getAppWidgetOptions(id)
                        .getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, DEFAULT_LARGE_HEIGHT_DP)
                    WidgetRules.tileCount(height)
                } ?: return@execute
            val keep = items.filter { it.cover.isNotBlank() }.mapTo(hashSetOf()) { coverFile(app, it.cover) }
            widgetDir(app).listFiles { entry -> entry.name.startsWith("shortcut_") && entry !in keep }
                ?.forEach { it.delete() }
            WidgetRules.tiles(items, count).filter { it.kind != WidgetLinks.KIND_LIKED && it.cover.isNotBlank() }.forEach { item ->
                val file = coverFile(app, item.cover)
                if (!file.exists()) {
                    runCatching {
                        val image = Glide.with(app).asBitmap().load(item.cover).submit(COVER_PX, COVER_PX).get()
                        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }.onFailure { Log.w(TAG, "A shortcut cover could not be loaded", it) }
                }
            }
            renderAll(app)
        }
    }

    /** Redraws every placed compact and library widget from the stored state. */
    internal fun renderAll(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        manager.getAppWidgetIds(ComponentName(app, CompactWidget::class.java))
            .forEach { render(app, manager, it, large = false) }
        manager.getAppWidgetIds(ComponentName(app, LibraryWidget::class.java))
            .forEach { render(app, manager, it, large = true) }
    }

    /**
     * Builds the RemoteViews for one widget instance and sends them to the launcher. [large] selects
     * the player with shortcuts; otherwise the compact player is drawn.
     */
    internal fun render(context: Context, manager: AppWidgetManager, widgetId: Int, large: Boolean) {
        val prefs = WidgetState.prefs(context)
        val options = manager.getAppWidgetOptions(widgetId)
        val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, DEFAULT_WIDTH_DP)
        val heightDp = options.getInt(
            AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
            if (large) DEFAULT_LARGE_HEIGHT_DP else DEFAULT_COMPACT_HEIGHT_DP,
        )
        val top = prefs.getInt(WidgetState.KEY_TOP, WidgetRules.DEFAULT_TOP)
        val bottom = prefs.getInt(WidgetState.KEY_BOTTOM, WidgetRules.DEFAULT_BOTTOM)
        val foreground = WidgetRules.foreground(top, bottom)
        val scale = Looks.active(context).f(Looks.CORNERS)
        val signedIn = SpotifySession.spDc(context).isNotBlank()
        val title = prefs.getString(WidgetState.KEY_TITLE, "").orEmpty()
        val live = signedIn && title.isNotBlank()

        val views = RemoteViews(
            context.packageName,
            if (large) R.layout.widget_library else R.layout.widget_compact,
        )
        val (width, height) = backgroundSize(widthDp, heightDp)
        val corner = WidgetRules.backgroundCornerPx(width, height, heightDp)
        views.setImageViewBitmap(R.id.widget_background, background(top, bottom, width, height, corner))

        val headline = when {
            !signedIn -> "Sign in to listen"
            title.isBlank() -> "Start listening"
            else -> title
        }
        views.setTextViewText(R.id.widget_title, Lang.view(headline))
        views.setTextViewText(R.id.widget_artist, if (live) prefs.getString(WidgetState.KEY_ARTIST, "").orEmpty() else "")
        views.setTextColor(R.id.widget_title, foreground)
        views.setTextColor(R.id.widget_artist, foreground)

        val art = if (live) artwork(prefs, scale) else null
        if (art != null) {
            views.setImageViewBitmap(R.id.widget_art, art)
        } else {
            views.setImageViewResource(R.id.widget_art, R.mipmap.ic_launcher)
        }

        views.setOnClickPendingIntent(
            R.id.widget_player,
            openApp(context, if (live) WidgetLinks.KIND_PLAYER else WidgetLinks.KIND_HOME),
        )
        views.setOnClickPendingIntent(R.id.widget_app, openApp(context, WidgetLinks.KIND_HOME))

        val buttons = listOf(
            R.id.widget_prev to WidgetControl.ACTION_PREVIOUS,
            R.id.widget_play to WidgetControl.ACTION_PLAY_PAUSE,
            R.id.widget_next to WidgetControl.ACTION_NEXT,
        )
        for ((view, action) in buttons) {
            // Without a live session the buttons open the app, which shows the signed-out or empty state.
            views.setOnClickPendingIntent(view, if (live) control(context, action) else openApp(context, WidgetLinks.KIND_HOME))
            views.setInt(view, "setColorFilter", foreground)
        }
        val playing = live && serviceAlive && prefs.getBoolean(WidgetState.KEY_PLAYING, false)
        views.setImageViewResource(
            R.id.widget_play,
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
        )
        val previous = live && prefs.getBoolean(WidgetState.KEY_PREVIOUS, false)
        views.setInt(R.id.widget_prev, "setImageAlpha", if (previous) 255 else DIMMED_ALPHA)

        if (large) {
            views.setInt(R.id.widget_divider, "setBackgroundColor", WidgetRules.withAlpha(foreground, DIVIDER_ALPHA))
            bindTiles(context, views, heightDp, foreground)
        }
        manager.updateAppWidget(widgetId, views)
    }

    /** Fills the shortcut grid: Liked Songs first, then the stored Library items, one row or two. */
    private fun bindTiles(context: Context, views: RemoteViews, heightDp: Int, foreground: Int) {
        val count = WidgetRules.tileCount(heightDp)
        val shortcuts = WidgetRules.tiles(WidgetState.shortcuts(context), count)
        // The second row is hidden when it is tall enough but there are no items for it, so an empty
        // row never pushes the first row's tiles away from the divider.
        val secondRow = count > WidgetRules.TILES_PER_ROW && shortcuts.size > WidgetRules.TILES_PER_ROW
        views.setViewVisibility(
            R.id.widget_tiles_second_row,
            if (secondRow) View.VISIBLE else View.GONE,
        )
        tiles.forEachIndexed { slot, tile ->
            val item = shortcuts.getOrNull(slot)
            if (item == null) {
                views.setViewVisibility(tile.container, View.GONE)
                return@forEachIndexed
            }
            views.setViewVisibility(tile.container, View.VISIBLE)
            views.setTextViewText(tile.name, Lang.view(item.name))
            views.setTextColor(tile.name, foreground)
            if (item.kind == WidgetLinks.KIND_LIKED) {
                views.setImageViewResource(tile.cover, R.drawable.widget_liked)
            } else {
                val cover = coverBitmap(context, item)
                if (cover != null) {
                    views.setImageViewBitmap(tile.cover, cover)
                } else {
                    views.setImageViewResource(tile.cover, R.drawable.widget_placeholder)
                }
            }
            views.setOnClickPendingIntent(
                tile.container,
                openApp(context, item.kind, item.id, item.name, item.artist),
            )
        }
    }

    /** Size of the background bitmap for a widget of the given dp size, clamped to keep RemoteViews small. */
    private fun backgroundSize(widthDp: Int, heightDp: Int): Pair<Int, Int> {
        val width = (widthDp * PX_PER_DP).toInt().coerceIn(MIN_BACKGROUND_WIDTH_PX, MAX_BACKGROUND_WIDTH_PX)
        val height = (heightDp * PX_PER_DP).toInt().coerceIn(MIN_BACKGROUND_HEIGHT_PX, MAX_BACKGROUND_HEIGHT_PX)
        return width to height
    }

    /** The translucent gradient tint with rounded corners, drawn at widget size. [corner] is in bitmap pixels. */
    private fun background(top: Int, bottom: Int, width: Int, height: Int, corner: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                WidgetRules.withAlpha(top, TINT_ALPHA_TOP),
                WidgetRules.withAlpha(bottom, TINT_ALPHA_BOTTOM),
                Shader.TileMode.CLAMP,
            )
        }
        Canvas(bitmap).drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), corner, corner, paint)
        return bitmap
    }

    /** The cover of the current track with rounded corners, or null when none has been loaded. */
    private fun artwork(prefs: SharedPreferences, scale: Float): Bitmap? {
        val path = prefs.getString(WidgetState.KEY_ART_FILE, "").orEmpty()
        if (path.isBlank()) return null
        return BitmapFactory.decodeFile(path)?.let { rounded(it, WidgetRules.cornerRadius(it.width.toFloat(), scale) / it.width) }
    }

    /** A library shortcut's cover with the fixed tile corners, or null when it has not been cached. */
    private fun coverBitmap(context: Context, item: WidgetShortcut): Bitmap? {
        if (item.cover.isBlank()) return null
        return BitmapFactory.decodeFile(coverFile(context, item.cover).path)?.let { rounded(it, WidgetRules.tileCornerFraction()) }
    }

    /**
     * Copies [source] onto a transparent bitmap of the same size, clipped to rounded corners.
     * [fraction] is the radius as a fraction of the shorter side, so it is density independent.
     */
    private fun rounded(source: Bitmap, fraction: Float): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val radius = min(source.width, source.height) * fraction
        Canvas(output).drawRoundRect(
            RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()),
            radius,
            radius,
            paint,
        )
        return output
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
        val action = "com.music.spotui.widget.OPEN:$kind:$id"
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

    /**
     * A tap intent that starts WidgetControl, a transparent activity that sends the media command. An
     * activity is used because a force-stopped app does not receive widget broadcasts.
     */
    private fun control(context: Context, action: String): PendingIntent {
        val intent = Intent(context, WidgetControl::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Folder for the widget's downscaled images, inside the app cache. */
    private fun widgetDir(context: Context): File =
        File(context.cacheDir, "widget").apply { mkdirs() }

    /** Cache file for a library shortcut's cover. */
    private fun coverFile(context: Context, url: String): File =
        File(widgetDir(context), "shortcut_${url.hashCode()}.png")
}
