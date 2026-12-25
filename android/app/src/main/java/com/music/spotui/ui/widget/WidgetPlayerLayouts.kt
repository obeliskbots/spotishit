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

import android.util.TypedValue
import com.music.spotui.R
import com.music.spotui.dj.DjWidgetBridge
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The layouts of the player widget, from one row to the tall forms, and of the talking AI DJ.

/** The share of the strip's text width that one lyric part may measure in this process. */
private const val STRIP_LYRIC_FIT = 0.86f

private class Row(val root: Int, val art: Int, val title: Int, val sub: Int, val go: Int)

private val ROWS = listOf(
    Row(R.id.wgt_row0, R.id.wgt_row0_art, R.id.wgt_row0_title, R.id.wgt_row0_sub, R.id.wgt_row0_go),
    Row(R.id.wgt_row1, R.id.wgt_row1_art, R.id.wgt_row1_title, R.id.wgt_row1_sub, R.id.wgt_row1_go),
    Row(R.id.wgt_row2, R.id.wgt_row2_art, R.id.wgt_row2_title, R.id.wgt_row2_sub, R.id.wgt_row2_go),
    Row(R.id.wgt_row3, R.id.wgt_row3_art, R.id.wgt_row3_title, R.id.wgt_row3_sub, R.id.wgt_row3_go),
    Row(R.id.wgt_row4, R.id.wgt_row4_art, R.id.wgt_row4_title, R.id.wgt_row4_sub, R.id.wgt_row4_go),
    Row(R.id.wgt_row5, R.id.wgt_row5_art, R.id.wgt_row5_title, R.id.wgt_row5_sub, R.id.wgt_row5_go),
)

/**
 * One row: the cover with the DJ ring on its corner, the title, the lyrics (long lines in
 * parts that fit, each animating in as it is sung) or the artist, the progress and the
 * buttons that fit. While the DJ talks the cover becomes the lit DJ ring and the second
 * line shows what it says.
 */
internal fun WidgetBinder.strip() {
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
                lyrics = WidgetLyricsPages.LYRICS_LINE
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
internal fun WidgetBinder.card() {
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

internal fun WidgetBinder.eyebrow(): String = when {
    model.djActive && model.playing -> caps("DJ") + " · " + caps("Now playing")
    model.playing -> caps("Now playing")
    else -> caps("Continue listening")
}

/**
 * Three rows and taller: the track in a header with the DJ ring and the like button, then
 * large synced lyrics, or the large cover when the song has none, what plays next when the
 * widget is tall enough, the progress and a full row of buttons.
 */
internal fun WidgetBinder.full() {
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
internal fun WidgetBinder.fullArt() {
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
private fun WidgetBinder.list(rows: Int) {
    val upNext = showTrack && model.playing && style.upNext && model.next.isNotEmpty()
    val label: String
    val items: List<WidgetShortcut>
    if (rows <= 0) {
        label = ""
        items = emptyList()
    } else if (upNext) {
        label = caps("Up next")
        items = model.next
    } else {
        val jump = jump()
        val picks = picks()?.items.orEmpty()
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

/** The second line of a list row. */
private fun WidgetBinder.subtitle(item: WidgetShortcut): String = when (item.kind) {
    WidgetLinks.KIND_TRACK -> item.artist
    WidgetLinks.KIND_LIKED -> tr("Playlist")
    WidgetLinks.KIND_ALBUM -> listOf(tr("Album"), item.artist).filter { it.isNotBlank() }.joinToString(" · ")
    WidgetLinks.KIND_ARTIST -> tr("Artist")
    else -> listOf(tr("Playlist"), item.artist).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * The whole widget while the AI DJ talks: a red glow, the lit DJ ring with turning lights
 * and rings spreading from it, what the DJ says, the song it introduces, and previous,
 * play and a skip button that ends the talk. [tall] stacks them; otherwise the ring sits
 * beside the words.
 */
internal fun WidgetBinder.talk(tall: Boolean) {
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
