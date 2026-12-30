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

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.music.spotui.stream.Lang
import kotlinx.coroutines.launch

/**
 * The queue: the song before the current one, the current one (marked "Now playing" in the
 * accent colour with playing bars) and the songs after it, each with its cover. A tap plays the
 * row. The rows are read once when the screen opens, so later updates only move the "Now
 * playing" mark, which the car counts as a refresh of the same screen rather than a new one.
 */
@UnstableApi
class CarQueueScreen(carContext: CarContext, link: CarLink) : CarScreen(carContext, link) {

    private var rows: List<MediaItem>? = null
    private var currentId: String? = null
    private var attached: Player? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) {
                val now = player.currentMediaItem?.mediaId
                if (now != currentId) {
                    currentId = now
                    invalidate()
                }
            }
        }
    }

    private fun attach(player: Player?) {
        if (player == null || attached === player) return
        attached?.removeListener(listener)
        player.addListener(listener)
        attached = player
    }

    private fun detach() {
        attached?.removeListener(listener)
        attached = null
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                attach(link.connected())
            }

            override fun onStop(owner: LifecycleOwner) {
                detach()
            }
        })
        scope.launch {
            val browser = link.browser()
            if (browser == null) {
                rows = emptyList()
            } else {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) attach(browser)
                rows = snapshot(browser)
                currentId = browser.currentMediaItem?.mediaId
            }
            invalidate()
        }
    }

    /** The rows to show: one before the current song, then as many after it as the car allows. */
    private fun snapshot(player: Player): List<MediaItem> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val current = player.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1)
        val first = (current - 1).coerceAtLeast(0)
        val last = (first + listLimit() - 1).coerceAtMost(timeline.windowCount - 1)
        val window = Timeline.Window()
        return (first..last).map { timeline.getWindow(it, window).mediaItem }
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder()
            .setStartHeaderAction(Action.BACK)
            .setTitle(Lang.t("Queue"))
            .build()
        val shown = rows ?: return ListTemplate.Builder().setHeader(header).setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(Lang.t("Nothing is queued"))
        shown.forEach { item ->
            list.addItem(queueRow(item, item.mediaId == currentId))
        }
        return ListTemplate.Builder().setHeader(header).setSingleList(list.build()).build()
    }

    private fun queueRow(item: MediaItem, playing: Boolean): Row = row(item, highlight = playing) { playRow(item) }

    /** Plays the queue row [item] when the car's queue still holds it. */
    private fun playRow(item: MediaItem) {
        scope.launch {
            val browser = link.browser() ?: return@launch
            val timeline = browser.currentTimeline
            val window = Timeline.Window()
            val index = (0 until timeline.windowCount).firstOrNull { timeline.getWindow(it, window).mediaItem.mediaId == item.mediaId }
            if (index == null) {
                CarToast.makeText(carContext, Lang.t("That song left the queue"), CarToast.LENGTH_SHORT).show()
                return@launch
            }
            link.playQueueRow(index)
        }
    }
}
