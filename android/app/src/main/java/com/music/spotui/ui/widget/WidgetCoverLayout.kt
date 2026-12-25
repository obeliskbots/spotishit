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

import com.music.spotui.R
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The cover widget: the cover fills it, with the text and the buttons on top. */
internal fun WidgetBinder.cover(small: Boolean) {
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
