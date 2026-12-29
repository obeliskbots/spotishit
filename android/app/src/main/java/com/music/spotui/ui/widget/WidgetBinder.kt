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
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.music.spotui.R
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.stream.Lang
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The backgrounds and gradients of the widgets, one for each corner radius of [RADII] in dp. */
private val BG = intArrayOf(R.drawable.wgt_bg_r0, R.drawable.wgt_bg_r1, R.drawable.wgt_bg_r2, R.drawable.wgt_bg_r3, R.drawable.wgt_bg_r4)
private val GRAD = intArrayOf(R.drawable.wgt_grad_r0, R.drawable.wgt_grad_r1, R.drawable.wgt_grad_r2, R.drawable.wgt_grad_r3, R.drawable.wgt_grad_r4)
private val RADII = intArrayOf(0, 8, 16, 24, 32)

/**
 * Fills the views of one widget. Holds the style, colours and size, and the parts the layouts share:
 * covers, buttons, progress and what a tap does. The layouts are in `WidgetPlayerLayouts.kt`,
 * `WidgetCoverLayout.kt` and `WidgetForYouLayout.kt`.
 */
internal class WidgetBinder(
    val app: Context,
    val views: RemoteViews,
    val style: WidgetStyle,
    val colors: WidgetColors,
    val model: WidgetModel,
    val wanted: MutableSet<String>,
    val width: Int,
    val height: Int,
    val preview: Boolean,
) {
    val density = app.resources.displayMetrics.density
    val scale = WidgetConfig.textScale(style.text)
    val radiusDp = WidgetConfig.cornerDp(app, style)

    /** True when the current track is shown: while playing, or paused when Resume is on. */
    val showTrack = model.hasTrack && (model.playing || style.resume)

    var progressShown = false
    var timesShown = false

    /** What this widget shows that changes with the time of day (see [WidgetClock]). */
    var clock = 0

    /** True when this track's synced lyrics are loaded and the style shows them. */
    val lyricsOn = style.lyrics && showTrack && WidgetLyrics.ready()

    /**
     * How this widget shows the lyrics (see [DrawnWidget.lyrics]): the colour of sung words, of words
     * still to come and of the next line, and for the one-line form its width and text size in px.
     */
    var lyrics = WidgetLyricsPages.LYRICS_NONE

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

    fun open(kind: String, id: String = "", name: String = "", artist: String = ""): PendingIntent = WidgetLinks.open(app, kind, id, name, artist)
    fun command(args: Bundle, key: String): PendingIntent = WidgetCommands.pending(app, args, key, WidgetPlayback.serviceAlive)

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
        return WidgetArt.glow(art, glowColor, round, file.path + "|" + style.art + "|" + radiusPx.toInt())
    }

    /**
     * The AI DJ button ([R.id.wgt_dj_box]): the DJ ring on a dark disc, with a turning red
     * light around it while the DJ plays, which rests while the DJ is paused, and dimmed while it
     * is off. Tapping it starts a mix for this time of day, or stops the DJ.
     */
    fun djRing(show: Boolean, sizeDp: Float) {
        visible(R.id.wgt_dj_box, show)
        if (!show) return
        val active = model.djActive
        views.setImageViewBitmap(R.id.wgt_dj_btn, DjWidgetBridge.badge(px(sizeDp).coerceAtMost(200), active, false))
        visible(R.id.wgt_dj_halo, active)
        views.setBoolean(R.id.wgt_dj_halo, "setIndeterminate", model.playing)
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
        lyrics = WidgetLyricsPages.LYRICS_BLOCK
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
                // With the song and the whole row list in the key: two widgets with different rows
                // would otherwise share one action, and a tap would play the row the other one drew last.
                "$key:$index:${item.id}:${tracks.joinToString(",") { it.id }.hashCode()}",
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
            "${item.kind}:${item.id}:${item.name}:${item.artist}",
        )
        else -> open(item.kind, item.id, item.name, item.artist)
    }

    fun djTap(): PendingIntent = command(WidgetCommands.args(WidgetCommands.DJ), "dj")

    fun greeting(): String {
        clock = clock or WidgetClock.GREETING
        return tr(WidgetLayoutRules.greeting(model.hour))
    }

    /** The picks for this part of the day, when the style shows them. */
    fun picks(): WidgetSection? {
        if (!style.picks) return null
        clock = clock or WidgetClock.DAY_PART
        return model.picks
    }

    /** The items to jump back into, when the style shows them; the Home feed supplies the first of them. */
    fun jump(): List<WidgetShortcut> {
        if (!style.jump) return emptyList()
        clock = clock or WidgetClock.HOME
        return model.jump
    }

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
            val size = WidgetLayoutRules.timeSp(app.resources.configuration.fontScale * scale)
            text(R.id.wgt_elapsed, WidgetLayoutRules.time(model.position), textColor, size)
            text(R.id.wgt_duration, WidgetLayoutRules.time(model.duration), textColor, size)
        }
    }

    /** The headline that stands in for the track when nothing is shown: the picks or a jump-back-in item. */
    class Feature(val title: String, val subtitle: String, val cover: WidgetShortcut?, val tap: PendingIntent)

    fun feature(): Feature {
        val picks = picks()
        if (picks != null) {
            return Feature(
                tr(picks.title),
                picks.items.take(3).joinToString(" · ") { it.name },
                picks.items.first(),
                itemTap(picks.items.first(), 0, picks.items, "feature"),
            )
        }
        val jump = jump()
        val item = jump.firstOrNull { it.kind != WidgetLinks.KIND_LIKED } ?: jump.firstOrNull()
        if (item != null) {
            return Feature(item.name, tr("Jump back in"), item, itemTap(item, 0, jump, "feature"))
        }
        val line = if (model.signedIn) "Tap play to start listening" else "Open Spotishit to sign in"
        return Feature(tr("Start listening"), tr(line), null, if (model.signedIn && style.dj) djTap() else open(WidgetLinks.KIND_HOME))
    }
}
