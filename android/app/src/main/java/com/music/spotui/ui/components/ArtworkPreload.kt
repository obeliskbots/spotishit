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

package com.music.spotui.ui.components

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.stream.PlaybackArtwork
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Reads the covers of the rows just past the edge of a scrolling list into memory before those
 * rows are shown, so a cover that is already on disk is drawn in the row's first frame instead of
 * appearing a moment later.
 *
 * Each read builds the same request as the row's own image ([ResilientArtworkImage] for a compact
 * cover): the same address, size and decoding options, so the image loader keeps the result under
 * the key the row asks for. Reads use only the disk cache and run at low priority, after the
 * covers of the rows on screen; a cover that is not on disk is left for the row to load as before.
 * At most [aheadFor] reads are held at a time: each new read replaces the oldest, which cancels
 * it if it has not run yet and otherwise returns its image to the image loader's memory cache.
 */
internal object ArtworkPreload {
    /** Rows read ahead of the viewport: fewer on low-end phones, which have less memory. */
    fun aheadFor(lowEnd: Boolean): Int = if (lowEnd) 4 else 8

    /**
     * Indexes to read ahead of a viewport that shows [first] to [last] of [total] items, nearest
     * first. Moving forward gives the items after [last]; moving back gives the items before
     * [first]. An empty or invalid viewport gives nothing.
     */
    fun window(first: Int, last: Int, total: Int, forward: Boolean, ahead: Int): List<Int> {
        if (total <= 0 || ahead <= 0 || first < 0 || last < first) return emptyList()
        return if (forward) {
            val start = last + 1
            val end = minOf(total - 1, last + ahead)
            if (start > end) emptyList() else (start..end).toList()
        } else {
            val end = first - 1
            val start = maxOf(0, first - ahead)
            if (start > end) emptyList() else (end downTo start).toList()
        }
    }

    /**
     * Direction of the next read-ahead: forward when the first visible item moved forward, back
     * when it moved back, and unchanged when it stayed. The first measurement reads forward.
     */
    fun forward(previousFirst: Int?, first: Int, wasForward: Boolean): Boolean = when {
        previousFirst == null -> true
        first > previousFirst -> true
        first < previousFirst -> false
        else -> wasForward
    }

    /** Holds the reads of one list; created per list and cleared when the list leaves. */
    class Reader(context: Context, private val capacity: Int) {
        private val manager: RequestManager = Glide.with(context)
        private val targets = ArrayList<Slot>(capacity)
        private var next = 0

        /** Addresses read recently, so a viewport that moves back and forth does not repeat them. */
        private val recent = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > RECENT
        }

        /** Starts reading [url]'s compact cover at [widthPx] x [heightPx]. Call on the main thread. */
        fun read(url: String?, widthPx: Int, heightPx: Int) {
            val clean = url?.trim().orEmpty()
            if (clean.isEmpty() || widthPx <= 0 || heightPx <= 0) return
            val key = "$widthPx x $heightPx $clean"
            if (recent.put(key, Unit) != null) return
            val request = compactRequest(manager, clean) ?: return
            val slot = slot(widthPx, heightPx)
            runCatching { request.into(slot) }
        }

        /** Cancels every read that has not run and lets go of the images that were read. */
        fun clear() {
            targets.forEach { slot -> runCatching { manager.clear(slot) } }
            targets.clear()
            recent.clear()
            next = 0
        }

        private fun slot(widthPx: Int, heightPx: Int): Slot {
            if (targets.size < capacity) return Slot(widthPx, heightPx).also { targets.add(it) }
            val index = next
            next = (next + 1) % capacity
            val old = targets[index]
            if (old.widthPx == widthPx && old.heightPx == heightPx) return old
            runCatching { manager.clear(old) }
            return Slot(widthPx, heightPx).also { targets[index] = it }
        }
    }

    /**
     * The request [ResilientArtworkImage] makes for a compact cover, read only from the disk cache
     * and at low priority. The image surface loads the model through the request manager, applies
     * its crop scale, and then the row's own changes; this repeats them in that order. Neither the
     * priority nor the cache-only flag is part of the image loader's memory key.
     */
    @Suppress("UNCHECKED_CAST")
    private fun compactRequest(manager: RequestManager, url: String): RequestBuilder<Drawable>? = runCatching {
        val model = PlaybackArtwork.model(url, null)
        val loaded = manager.load(model).optionalCenterCrop()
        val lean = LeanArtwork.apply(loaded)
        // A cover kept as a local file is cheap to read, so only network covers are limited to
        // the disk cache.
        (PlaybackArtwork.configureForCompose(lean) as RequestBuilder<Drawable>)
            .onlyRetrieveFromCache(model !is java.io.File)
            .priority(Priority.LOW)
    }.getOrNull()

    /** A fixed-size target that keeps nothing; the image loader holds the image while it is set. */
    private class Slot(val widthPx: Int, val heightPx: Int) : CustomTarget<Drawable>(widthPx, heightPx) {
        override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) = Unit
        override fun onLoadCleared(placeholder: Drawable?) = Unit
    }

    private const val RECENT = 256
}

/**
 * Reads the compact covers of the rows just past the edge of [state]'s viewport into memory.
 * [coverAt] gives the cover address of a list index, or null for a row without one; [size] is the
 * size of the row's square cover, which must match the cover's layout size exactly.
 */
@Composable
fun PreloadListArtwork(state: LazyListState, size: Dp, coverAt: (Int) -> String?) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val latestCover by rememberUpdatedState(coverAt)
    val reader = remember(context) {
        ArtworkPreload.Reader(context, ArtworkPreload.aheadFor(BackgroundBudget.lowEndDevice(context)))
    }
    DisposableEffect(reader) { onDispose { reader.clear() } }
    LaunchedEffect(state, reader, sizePx) {
        var previousFirst: Int? = null
        var forward = true
        snapshotFlow {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            Triple(visible.firstOrNull()?.index ?: -1, visible.lastOrNull()?.index ?: -1, info.totalItemsCount)
        }.distinctUntilChanged().collect { (first, last, total) ->
            if (first < 0) return@collect
            forward = ArtworkPreload.forward(previousFirst, first, forward)
            previousFirst = first
            val ahead = ArtworkPreload.aheadFor(BackgroundBudget.lowEndDevice(context))
            ArtworkPreload.window(first, last, total, forward, ahead).forEach { index ->
                reader.read(latestCover(index), sizePx, sizePx)
            }
        }
    }
}

/**
 * Reads the covers of the items just past the edge of [state]'s viewport into memory. With
 * [size], every cover is a square of that size. Without it, each cover fills the width of its
 * grid cell as a square, and its size is taken from a visible item with a cover in the same
 * column, so it matches the cover's layout size. [coverAt] gives the cover address of a grid
 * index, or null for an item without one, such as a header.
 */
@Composable
fun PreloadGridArtwork(state: LazyGridState, size: Dp? = null, coverAt: (Int) -> String?) {
    val context = LocalContext.current
    val fixedPx = size?.let { with(LocalDensity.current) { it.roundToPx() } }
    val latestCover by rememberUpdatedState(coverAt)
    val reader = remember(context) {
        ArtworkPreload.Reader(context, ArtworkPreload.aheadFor(BackgroundBudget.lowEndDevice(context)))
    }
    DisposableEffect(reader) { onDispose { reader.clear() } }
    LaunchedEffect(state, reader, fixedPx) {
        var previousFirst: Int? = null
        var forward = true
        snapshotFlow {
            val visible = state.layoutInfo.visibleItemsInfo
            Triple(visible.firstOrNull()?.index ?: -1, visible.lastOrNull()?.index ?: -1, state.layoutInfo.totalItemsCount)
        }.distinctUntilChanged().collect { (first, last, total) ->
            if (first < 0) return@collect
            forward = ArtworkPreload.forward(previousFirst, first, forward)
            previousFirst = first
            val visible = state.layoutInfo.visibleItemsInfo
            val withCover = visible.filter { latestCover(it.index) != null }
            val columns = withCover.maxOfOrNull { it.column + 1 } ?: return@collect
            val ahead = ArtworkPreload.aheadFor(BackgroundBudget.lowEndDevice(context)) * columns
            val window = ArtworkPreload.window(first, last, total, forward, ahead)
            if (fixedPx != null) {
                window.forEach { index -> reader.read(latestCover(index), fixedPx, fixedPx) }
                return@collect
            }
            val widths = HashMap<Int, Int>()
            withCover.forEach { item -> if (item.size.width > 0) widths.putIfAbsent(item.column, item.size.width) }
            val reference = withCover.last()
            window.forEach { index ->
                val column = Math.floorMod(reference.column + (index - reference.index), columns)
                val width = widths[column] ?: return@forEach
                reader.read(latestCover(index), width, width)
            }
        }
    }
}
