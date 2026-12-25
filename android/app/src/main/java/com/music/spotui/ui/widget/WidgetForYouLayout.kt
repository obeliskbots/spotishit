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
import kotlin.math.max

private class Pill(val root: Int, val bg: Int, val art: Int, val name: Int)
private class Tile(val root: Int, val art: Int, val name: Int)
private class Shelf(val root: Int, val label: Int, val tiles: List<Tile>)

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

/** The For you widget: the greeting, the song, places to jump back into and rows of covers. */
internal fun WidgetBinder.forYou() {
    val shelves = WidgetFeed.sections(app, style)
    // This widget is made of rows of the Home feed and picks, so it follows both.
    clock = clock or WidgetClock.DAY_PART or WidgetClock.HOME
    val pills = jump()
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
