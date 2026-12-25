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

package com.music.spotui.auto

import androidx.annotation.OptIn
import androidx.car.app.CarContext
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.RowSection
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Template
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.music.spotui.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.notification.BrowserLists
import kotlinx.coroutines.launch

/**
 * A folder or track list opened from the tabs: a playlist, album, artist page, show, or one of
 * the library's lists. Songs are listed with their covers, the playing song is marked in the
 * accent colour, and a list that can be shuffled gets a round Shuffle button in the accent
 * colour. Artist pages show their radio row, popular songs and a grid of albums.
 */
@UnstableApi
class CarListScreen(
    carContext: CarContext,
    link: CarLink,
    private val folder: MediaItem,
) : CarScreen(carContext, link) {

    private var items: List<MediaItem>? = null

    init {
        scope.launch {
            items = link.children(folder.mediaId)
            invalidate()
        }
    }

    @OptIn(markerClass = [ExperimentalCarApi::class])
    override fun onGetTemplate(): Template {
        val header = Header.Builder()
            .setStartHeaderAction(Action.BACK)
            .setTitle(title(folder))
        val template = SectionedItemTemplate.Builder()
        val loaded = items
        if (loaded == null) return template.setHeader(header.build()).setLoading(true).build()

        val shuffle = loaded.firstOrNull { CarIds.parseShuffle(it.mediaId) != null }
        val all = loaded.filter { it !== shuffle }
        val content = all.take(MAX_ITEMS)
        if (api(9)) songCount(all, content)?.let { header.setSubtitle(it) }
        template.setHeader(header.build())

        val playing = SongPlayer.currentState()?.songId?.value
        val tracks = content.all { it.mediaMetadata.isBrowsable != true }
        if (tracks) {
            // A plain track list (or an empty folder): one list, the playing song marked.
            val rows = RowSection.Builder()
            content.forEach { item ->
                val songId = BrowserLists.parse(item.mediaId)?.songId
                rows.addItem(row(item, highlight = songId != null && songId == playing))
            }
            rows.setNoItemsMessage(Lang.t("Nothing here yet"))
            template.addSection(rows.build())
        } else {
            sections(content).forEach { template.addSection(it) }
        }
        if (shuffle != null) {
            template.addAction(
                Action.Builder()
                    .setIcon(CarStyle.icon(carContext, R.drawable.car_shuffle))
                    .setBackgroundColor(CarStyle.accent(carContext))
                    .setOnClickListener { play(shuffle) }
                    .build(),
            )
        }
        return template.build()
    }

    /**
     * The header subtitle: the number of songs in the whole list, and how many of them are shown when the list is
     * longer than [MAX_ITEMS] (Shuffle and the queue still use the whole list).
     */
    private fun songCount(all: List<MediaItem>, shown: List<MediaItem>): String? {
        fun songs(items: List<MediaItem>) = items.count { it.mediaMetadata.isPlayable == true && !CarIds.isAction(it.mediaId) }
        val total = songs(all)
        if (total == 0) return null
        val visible = songs(shown)
        val totalText = if (total == 1) Lang.t("1 song") else Lang.format("{} songs", "%,d".format(total))
        return if (visible < total) Lang.format("First {} of {}", visible, totalText) else totalText
    }

    private companion object {
        /** Rows sent to the car at most; the car itself shows fewer while driving. */
        const val MAX_ITEMS = 100
    }
}
