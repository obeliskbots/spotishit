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

package com.music.spotui.tvsync

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.cache.PredictiveCache
import org.json.JSONObject

/**
 * Phone side of the TV's cache hints (`POST /v1/cache/hint`). The paired TV reports the songs it
 * shows ("visible"), the list it opened ("context") and what it plays next ("queue", the playing
 * song first). They are passed to this phone's [PredictiveCache] as if they were the phone's own
 * screens and queue, so the phone caches their starts (and the next songs whole) and the TV can
 * start them at once through the relay. While hints keep arriving, screen-dependent cache work
 * runs even when the phone's own screen is off.
 */
object PhoneCacheHints {

    private const val TAG = "PhoneCacheHints"
    private const val VIEWER_WINDOW_MS = 3L * 60_000L

    /** Applies one hint from the TV. Runs on the companion server's client thread. */
    fun apply(context: Context, hint: JSONObject) {
        val app = context.applicationContext
        val songs = TvRemote.parseSongs(hint.optJSONArray("songs")).filter { it.spotifyTrackId.length == 22 }
        if (songs.isEmpty()) return
        BackgroundBudget.remoteViewerUntilMs = SystemClock.elapsedRealtime() + VIEWER_WINDOW_MS
        PredictiveCache.start(app)
        when (hint.optString("kind")) {
            "visible" -> PredictiveCache.onVisible(app, songs)
            "context" -> PredictiveCache.onContextOpened(app, "tv:" + hint.optString("contextId").ifBlank { "list" }, songs)
            "queue" -> PredictiveCache.onQueue(app, songs, songs.first().id)
            else -> return
        }
        Log.i(TAG, "cache hint ${hint.optString("kind")} with ${songs.size} song(s) from the TV")
    }
}
