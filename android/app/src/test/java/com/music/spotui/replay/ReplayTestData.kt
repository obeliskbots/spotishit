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
package com.music.spotui.replay

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.stats.RankedEntry
import com.music.spotui.replay.stats.RankedSong
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.replay.stats.ReplaySummary

/** A small listening history for tests of the Replay pages. */
internal fun replaySummary(genres: List<RankedEntry> = emptyList()): ReplaySummary = ReplaySummary(
    period = ReplayPeriod.THIS_YEAR,
    label = "2026",
    totalMs = 90_000_000,
    totalPlays = 400,
    songs = (1..5).map { RankedSong(Song("song$it", "Song number $it", "Artist $it", null), 3_600_000L / it, 40 / it) },
    artists = (1..5).map { replayEntry("Artist $it", it) },
    albums = (1..5).map { replayEntry("Album $it", it) },
    genres = genres,
    hourOfDay = List(24) { it.toLong() },
    busiestDay = "2026-03-04",
    busiestDayMs = 7_200_000,
    distinctSongs = 120,
    distinctArtists = 45,
    distinctAlbums = 60,
    since = "2026-01",
)

/** The artist, album or genre [name] at place [rank] of a chart. */
internal fun replayEntry(name: String, rank: Int) = RankedEntry(name, "Artist $rank", null, null, 3_600_000L / rank, 40 / rank)

/** Unit tests have no resources of the app: [texts] are the ones a test needs, other texts and pictures are empty. */
internal class GivenTexts(base: Context, private val texts: Map<Int, String> = emptyMap()) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val resources = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getText(id: Int): CharSequence = texts[id].orEmpty()
        override fun getQuantityText(id: Int, quantity: Int): CharSequence = texts[id].orEmpty()
        override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
            outValue.string = "$id.png"
        }
        override fun getDrawable(id: Int, theme: Theme?): Drawable = BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
    }

    override fun getResources(): Resources = resources
}
