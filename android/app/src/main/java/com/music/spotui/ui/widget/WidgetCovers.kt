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

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.music.spotui.threads.Workers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Loads the covers the widgets show, away from their drawing, and removes the ones nothing shows. */
internal object WidgetCovers {
    /** Waits before each new attempt to load the current track's cover after a failure. */
    private val ART_RETRY_MS = longArrayOf(2_000L, 6_000L, 15_000L, 40_000L)

    /** A cover that failed to download is not tried again for this long. */
    private const val RETRY_FETCH_MS = 10L * 60L * 1000L

    private val main = Handler(Looper.getMainLooper())

    /** Downloads covers, so that a slow download never holds up a redraw. */
    private val artWorker: ExecutorService = Workers.single("spotishit-widget-art", Thread.NORM_PRIORITY - 1)

    private val fetching = ConcurrentHashMap.newKeySet<String>()
    private val failedFetches = ConcurrentHashMap<String, Long>()

    /**
     * Loads the current track's cover and its colours on the art thread, then redraws. When the
     * cover cannot be loaded, it is tried again after each of [ART_RETRY_MS] while the same track
     * is current, as the lock screen does. Without a placed widget nothing is loaded; a widget that
     * is placed later and the previews in Settings load the cover themselves.
     */
    fun loadTrackArt(app: Context, attempt: Int = 0) {
        artWorker.execute {
            if (!SpotishitWidgets.hasWidgets(app)) return@execute
            val url = WidgetState.prefs(app).getString(WidgetState.KEY_ART_URL, "").orEmpty()
            if (url.isBlank()) return@execute
            if (storeTrackArt(app, url)) {
                SpotishitWidgets.requestRender(app)
                return@execute
            }
            val wait = ART_RETRY_MS.getOrNull(attempt) ?: return@execute
            main.postDelayed({
                val prefs = WidgetState.prefs(app)
                if (prefs.getString(WidgetState.KEY_ART_URL, "") == url &&
                    prefs.getString(WidgetState.KEY_ART_FILE, "").isNullOrBlank()
                ) {
                    loadTrackArt(app, attempt + 1)
                }
            }, wait)
        }
    }

    /** Whether the current track has a cover that is not stored. */
    fun lacksTrackArt(app: Context): Boolean {
        val prefs = WidgetState.prefs(app)
        return !prefs.getString(WidgetState.KEY_ART_URL, "").isNullOrBlank() && prefs.getString(WidgetState.KEY_ART_FILE, "").isNullOrBlank()
    }

    /**
     * Has the current track's cover stored when no widget asked for it yet, and waits a moment for
     * it. Not on the main thread.
     */
    fun awaitTrackArt(app: Context) {
        if (!lacksTrackArt(app)) return
        val url = WidgetState.prefs(app).getString(WidgetState.KEY_ART_URL, "").orEmpty()
        runCatching { artWorker.submit { storeTrackArt(app, url) }.get(SpotishitWidgets.ART_WAIT_MS, TimeUnit.MILLISECONDS) }
    }

    /** Stores the cover file and colours for [url] when it is still the current track. Not on the main thread. */
    fun storeTrackArt(app: Context, url: String): Boolean {
        val file = WidgetArt.fetch(app, url, WidgetArt.TRACK_PX) ?: return false
        val colors = WidgetArt.colors(file)
        val prefs = WidgetState.prefs(app)
        if (prefs.getString(WidgetState.KEY_ART_URL, "") != url) return false
        prefs.edit().apply {
            putString(WidgetState.KEY_ART_FILE, file.path)
            if (colors != null) {
                putInt(WidgetState.KEY_TOP, colors.top)
                putInt(WidgetState.KEY_BOTTOM, colors.bottom)
                putInt(WidgetState.KEY_ACCENT, colors.accent)
            }
        }.commit()
        return true
    }

    /** Downloads the suggestion covers that a redraw found missing on the art thread, then redraws once. */
    fun fetchCovers(app: Context, urls: Collection<String>) {
        val now = SystemClock.elapsedRealtime()
        val todo = urls.filter { url ->
            val failed = failedFetches[url]
            (failed == null || now - failed > RETRY_FETCH_MS) && fetching.add(url)
        }
        if (todo.isEmpty()) return
        artWorker.execute {
            var loaded = false
            for (url in todo) {
                try {
                    if (WidgetArt.fetch(app, url, WidgetArt.TILE_PX) != null) {
                        loaded = true
                    } else {
                        failedFetches[url] = SystemClock.elapsedRealtime()
                    }
                } catch (error: Exception) {
                    failedFetches[url] = SystemClock.elapsedRealtime()
                } finally {
                    fetching.remove(url)
                }
            }
            if (loaded) SpotishitWidgets.requestRender(app)
        }
    }

    /** Deletes stored covers that nothing shows any more. */
    fun pruneImages(app: Context) {
        val keep = HashSet<File>()
        val prefs = WidgetState.prefs(app)
        prefs.getString(WidgetState.KEY_ART_FILE, "")?.takeIf { it.isNotBlank() }?.let { keep += File(it) }
        val items = WidgetFeed.jump(app) + WidgetState.next(app) + WidgetState.picks(app).second +
            WidgetState.homeSections(app).flatMap { it.second } + WidgetState.shortcuts(app)
        items.forEach { if (it.cover.isNotBlank()) keep += WidgetArt.file(app, it.cover, WidgetArt.TILE_PX) }
        WidgetArt.prune(app, keep)
    }
}
