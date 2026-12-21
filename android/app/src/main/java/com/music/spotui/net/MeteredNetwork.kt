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

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.concurrent.atomic.AtomicLong

/**
 * Whether the active network is metered, as [ConnectivityManager.isActiveNetworkMetered] reports
 * it, without a call into the system on every read.
 *
 * The answer is kept until the default network changes: a default-network callback clears it on
 * each change, and the next read asks the system once and keeps that answer. Paths that run every
 * second during playback (the streaming quality, for example) therefore cost a field read.
 */
object MeteredNetwork {
    /** The kept answer, or null when the next read asks the system. */
    @Volatile
    private var cached: Boolean? = null

    /** Counts network changes, so an answer read across a change is not kept. */
    private val changes = AtomicLong(0L)

    @Volatile
    private var watching = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = changed()
    }

    private fun changed() {
        changes.incrementAndGet()
        cached = null
    }

    /** True when the active network is metered; false when it is not or cannot be read. */
    @JvmStatic
    fun isMetered(context: Context): Boolean {
        cached?.let { return it }
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        watch(manager)
        val seen = changes.get()
        val metered = runCatching { manager.isActiveNetworkMetered }.getOrDefault(false)
        // Kept only while the callback is registered and no change came during the read.
        if (watching && changes.get() == seen) cached = metered
        return metered
    }

    private fun watch(manager: ConnectivityManager) {
        if (watching) return
        synchronized(this) {
            if (watching) return
            watching = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        }
    }
}
