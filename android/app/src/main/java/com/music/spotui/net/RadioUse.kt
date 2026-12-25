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

package com.music.spotui.net

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.metrolist.innertube.InnerTube
import com.metrolist.spotify.Spotify
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.plugin.host.bundle.ExtensionConnections
import com.music.spotui.threads.Workers
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener

/**
 * Keeps the network use of the app together while nobody looks at it.
 *
 * A mobile radio stays awake for about ten seconds after the last byte, however small that was.
 * Music that plays with the display off needs the network for a few seconds per song. Two things
 * woke the radio in between, and this class moves both next to those seconds:
 *
 *  - The end of connections nobody used any more. A server closes them after one or two minutes
 *    and the app after five, one by one. They are closed [QUIET_MS] after the last request.
 *  - Lookups nobody waits for ([awake]).
 *
 * While the app is shown, or a car shows it, connections stay open, so the next page opens faster.
 */
object RadioUse {
    private const val TAG = "SpotishitRadio"

    /** Requests that follow each other within this time share their connections. */
    internal const val QUIET_MS = 4_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** Closes the connections, one task at a time. */
    internal val worker by lazy { Workers.single("IdleConnections") }

    /** True while [check] is planned. */
    internal val planned = AtomicBoolean()

    @Volatile
    private var lastUse = -QUIET_MS

    /** Emits with each request that ended, and when the app is shown. */
    private val uses = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Whether a car shows the app, set by the playback service. */
    @Volatile
    var inCar = false

    /** Closes the connections that nothing uses; replaced in tests. */
    internal var closeUnused: () -> Unit = {
        SharedHttp.base.connectionPool.evictAll()
        Spotify.closeIdleConnections()
        InnerTube.connections.evictAll()
        ExtensionConnections.closeIdle()
    }

    /** Reports each answer that was read to its end. */
    internal val listener = object : EventListener() {
        override fun connectionReleased(call: Call, connection: Connection) = used()
    }

    /** Follows the requests that the host sends for extensions. */
    fun install() {
        ExtensionConnections.onRequestEnded = ::used
    }

    /** A request has ended. Any thread. */
    fun used() {
        lastUse = SystemClock.uptimeMillis()
        uses.tryEmit(Unit)
        if (!inUse() && planned.compareAndSet(false, true)) main.postDelayed(check, QUIET_MS)
    }

    /** The app was opened, which lets waiting lookups go on, or was left with open connections. */
    @JvmStatic
    fun visibilityChanged() = used()

    /** Returns at once while the app is shown or the network was just used, and otherwise after the next request. */
    suspend fun awake() {
        if (!inUse() && SystemClock.uptimeMillis() - lastUse >= QUIET_MS) uses.first()
    }

    private fun inUse(): Boolean = inCar || SpicyPerformance.analyze()

    private val check: Runnable = object : Runnable {
        override fun run() {
            planned.set(false)
            if (inUse()) return
            val quiet = SystemClock.uptimeMillis() - lastUse
            if (quiet < QUIET_MS) {
                if (planned.compareAndSet(false, true)) main.postDelayed(this, QUIET_MS - quiet)
            } else {
                val close = closeUnused
                worker.execute { runCatching(close).onFailure { Log.w(TAG, "connections stayed open: ${it.message}") } }
            }
        }
    }
}
