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
package com.music.spotui.plugins

import android.content.Context
import com.music.spotui.di.SongPlayer
import com.music.spotui.drive.DriveCopies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Knows whether the playing song comes from a copy: a file on the phone or one in Google Drive. The
 * extension that played the songs before it is then not needed for the next skip, and its process
 * ends as soon as that of any other idle extension ([SpotishitPlugins.idleWindowMs]).
 */
internal object CopyPlays {
    /** The time after which it is known where a song that began comes from. */
    private const val SETTLED_MS = 20_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var look: Job? = null
    private val version = java.util.concurrent.atomic.AtomicLong()

    /** When the playing song began, on the clock of `System.nanoTime`, or null while a source plays it. */
    @Volatile
    var sinceMs: Long? = null
        private set

    /** Another song began to play. */
    fun songBegan(context: Context) {
        val app = context.applicationContext
        val beganMs = System.nanoTime() / 1_000_000L
        val mine = version.incrementAndGet()
        sinceMs = null
        look?.cancel()
        look = scope.launch {
            delay(SETTLED_MS)
            val (source, key) = withContext(Dispatchers.Main) { SongPlayer.currentSource to SongPlayer.playingCacheKey }
            if (mine != version.get()) return@launch
            if (source !in ON_THE_PHONE && (key == null || DriveCopies.under(app, key) == null)) return@launch
            if (mine != version.get()) return@launch
            sinceMs = beganMs
            SpotishitPlugins.refreshIdleWindows()
        }
    }

    /** What the player calls the source of a download and of the phone's own music ([SongPlayer.currentSource]). */
    private val ON_THE_PHONE = setOf("Downloaded", "Local")
}
