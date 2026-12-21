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

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.Row
import androidx.car.app.model.RowSection
import androidx.car.app.model.Section
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.music.spotui.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The base of the templated car screens: a coroutine scope that ends with the screen, the
 * [CarLink] to the playback session, and the builders that turn the library tree's media items
 * (see [CarTree]) into rows, grid tiles and sections.
 */
@UnstableApi
abstract class CarScreen(carContext: CarContext, protected val link: CarLink) : Screen(carContext) {

    /** Runs on the main thread and is cancelled when the screen is destroyed. */
    protected val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    /** True when the host supports API level [level] of the car templates. */
    protected fun api(level: Int): Boolean = carContext.carAppApiLevel >= level

    /** How many rows or tiles of [type] the host shows (see ConstraintManager). */
    protected fun limit(type: Int, fallback: Int): Int = runCatching {
        carContext.getCarService(ConstraintManager::class.java).getContentLimit(type)
    }.getOrDefault(fallback).coerceAtLeast(1)

    /** The list row limit. */
    protected fun listLimit(): Int = limit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST, 6)

    /** The grid tile limit. */
    protected fun gridLimit(): Int = limit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID, 6)

    /**
     * Plays [item] and shows the player. The screens above the root are closed first, so the
     * player always sits one step above the tabs and the car's limit on screens is not reached.
     */
    protected fun play(item: MediaItem) {
        // Runs in the session's scope: showing the player closes this screen, which would cancel
        // a start that is still waiting for the session connection.
        link.scope.launch { link.play(item) }
        CarPlayerScreen.show(carContext, link)
    }

    /** Opens the folder or track list [item]. */
    protected fun open(item: MediaItem) {
        screenManager.push(CarListScreen(carContext, link, item))
    }

    /** What a tap on [item] does: a folder opens, anything else plays. */
    protected fun tap(item: MediaItem) {
        if (item.mediaMetadata.isBrowsable == true) open(item) else play(item)
    }

    /**
     * A list row for [item]: cover, title and subtitle; folders show an arrow. [highlight] marks
     * the playing row; [onClick] replaces the usual tap (open a folder, play anything else).
     */
    protected fun row(item: MediaItem, highlight: Boolean = false, onClick: (() -> Unit)? = null): Row {
        val meta = item.mediaMetadata
        val builder = Row.Builder()
            .setTitle(title(item))
            .setImage(CarStyle.cover(carContext, item, fallbackIcon(item)), Row.IMAGE_TYPE_LARGE)
            .setOnClickListener { if (onClick != null) onClick() else tap(item) }
        val subtitle = subtitle(item)
        if (highlight) {
            builder.addText(colored(if (subtitle.isBlank()) "Now playing" else "Now playing · $subtitle", CarStyle.accent(carContext)))
            if (api(8)) builder.setEndImage(CarStyle.tinted(carContext, R.drawable.car_now_playing, CarStyle.accent(carContext)))
        } else if (subtitle.isNotBlank()) {
            builder.addText(subtitle)
        }
        if (meta.isBrowsable == true) builder.setBrowsable(true)
        return builder.build()
    }

    /** A grid tile for [item]: cover, title and subtitle. */
    protected fun tile(item: MediaItem): GridItem {
        val builder = GridItem.Builder()
            .setTitle(title(item))
            .setImage(CarStyle.cover(carContext, item, fallbackIcon(item)))
            .setOnClickListener { tap(item) }
        val subtitle = subtitle(item)
        if (subtitle.isNotBlank()) builder.setText(subtitle)
        return builder.build()
    }

    /**
     * Sections for [items]: consecutive items under the same heading (the tree's group title)
     * form one section. Folders become a grid (round for artists) and songs a list.
     */
    protected fun sections(items: List<MediaItem>, fallbackTitle: String? = null): List<Section<*>> {
        val out = ArrayList<Section<*>>()
        var start = 0
        while (start < items.size) {
            val group = groupOf(items[start])
            var end = start + 1
            while (end < items.size && groupOf(items[end]) == group) end++
            val slice = items.subList(start, end)
            val title = group ?: fallbackTitle
            val folders = slice.filter { it.mediaMetadata.isBrowsable == true }
            // Shortcuts drawn with the app's icons (New episodes, Liked Songs) read best as rows.
            val shortcuts = group == null && slice.all { it.mediaMetadata.artworkUri?.scheme == "android.resource" }
            if (!shortcuts && folders.size >= slice.size / 2 + 1) {
                val grid = GridSection.Builder()
                    .setItemSize(GridSection.ITEM_SIZE_MEDIUM)
                    .setItems(slice.map { tile(it) })
                if (slice.all { it.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_ARTIST }) {
                    grid.setItemImageShape(GridSection.ITEM_IMAGE_SHAPE_CIRCLE)
                }
                if (!title.isNullOrBlank()) grid.setTitle(title)
                out += grid.build()
            } else {
                val rows = RowSection.Builder().setItems(slice.map { row(it) })
                if (!title.isNullOrBlank()) rows.setTitle(title)
                out += rows.build()
            }
            start = end
        }
        return out
    }

    /** The heading the tree put [item] under, or null. */
    protected fun groupOf(item: MediaItem): String? =
        item.mediaMetadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)

    protected fun title(item: MediaItem): String =
        item.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: "Untitled"

    protected fun subtitle(item: MediaItem): String {
        val meta = item.mediaMetadata
        return (meta.subtitle ?: meta.artist ?: "").toString()
    }

    /** The icon drawn when [item] has no cover. */
    private fun fallbackIcon(item: MediaItem): Int = when (item.mediaMetadata.mediaType) {
        MediaMetadata.MEDIA_TYPE_ARTIST -> R.drawable.car_artists
        MediaMetadata.MEDIA_TYPE_ALBUM -> R.drawable.car_albums
        MediaMetadata.MEDIA_TYPE_PODCAST, MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE -> R.drawable.car_tab_podcasts
        MediaMetadata.MEDIA_TYPE_PLAYLIST -> R.drawable.car_playlists
        else -> if (item.mediaMetadata.isBrowsable == true) R.drawable.car_playlists else R.drawable.car_play
    }

    /** [text] drawn in [color]. */
    protected fun colored(text: String, color: CarColor): CharSequence =
        SpannableString(text).apply { setSpan(ForegroundCarColorSpan.create(color), 0, text.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) }

    /** The header button that opens the player. */
    protected fun playerAction(): Action =
        Action.Builder()
            .setIcon(CarStyle.icon(carContext, R.drawable.car_play))
            .setOnClickListener { CarPlayerScreen.show(carContext, link) }
            .build()
}
