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
import com.music.spotui.auto.CarDevice
import java.util.concurrent.atomic.AtomicLong

/**
 * Whether the active network is metered, as [ConnectivityManager.isActiveNetworkMetered] reports
 * it, and whether it is a mobile network, without a call into the system on every read.
 *
 * The answers are kept until the default network changes: a default-network callback clears them on
 * each change, and the next read asks the system once and keeps that answer. Paths that run every
 * second during playback (the streaming quality, for example), or once for each source when a song
 * is started, therefore cost a field read.
 */
object MeteredNetwork {
    private val metered = Answer { context, manager -> manager.isActiveNetworkMetered || builtIn(context, manager) }
    private val mobile = Answer { context, manager ->
        manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
            builtIn(context, manager)
    }
    private val ofCar = Answer(::builtIn)

    /** Without Wi-Fi a car is on its own connection, also when it calls that an Ethernet network without limits. */
    private fun builtIn(context: Context, manager: ConnectivityManager): Boolean =
        CarDevice.isCar(context) &&
            manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == false

    /** Counts network changes, so an answer read across a change is not kept. */
    private val changes = AtomicLong(0L)

    @Volatile
    private var watching = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = changed()

        // Android tells an app whose use of the network it holds back that there is no active network.
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = changed()
    }

    private fun changed() {
        changes.incrementAndGet()
        metered.kept = null
        mobile.kept = null
        ofCar.kept = null
    }

    /** True when the active network is metered; false when it is not or cannot be read. */
    @JvmStatic
    fun isMetered(context: Context): Boolean = metered.of(context)

    /** True when the active network is a mobile one; false when it is not or cannot be read. */
    @JvmStatic
    fun isMobile(context: Context): Boolean = mobile.of(context)

    /** True in a car on the mobile connection it has built in; false elsewhere. */
    @JvmStatic
    fun isBuiltIn(context: Context): Boolean = ofCar.of(context)

    /** One answer of the system about the active network, which [ask] reads. */
    private class Answer(private val ask: (Context, ConnectivityManager) -> Boolean) {
        /** The kept answer, or null when the next read asks the system. */
        @Volatile
        var kept: Boolean? = null

        fun of(context: Context): Boolean {
            kept?.let { return it }
            val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
            watch(manager)
            val seen = changes.get()
            val answer = runCatching { ask(context, manager) }.getOrDefault(false)
            // Kept only while the callback is registered and no change came during the read.
            if (watching && changes.get() == seen) kept = answer
            return answer
        }
    }

    private fun watch(manager: ConnectivityManager) {
        if (watching) return
        synchronized(this) {
            if (watching) return
            watching = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        }
    }
}
