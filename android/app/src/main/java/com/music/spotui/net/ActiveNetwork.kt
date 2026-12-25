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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.music.spotui.threads.Workers
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The capabilities of the network Spotishit's connections use, as Android reports them, with one
 * correction.
 *
 * A VPN stays connected when the Wi-Fi or mobile network that carried it is gone, for example in
 * airplane mode, and Android goes on reporting it as a validated internet connection. The only
 * sign is that such a VPN names no other transport than its own. Some VPN apps do reach the
 * internet in that state, over a link that Android does not list as a network (a USB cable, or
 * Wi-Fi Direct to another phone), so one small request decides: without an answer within
 * [ANSWER_WAIT_MS] the device counts as offline, and an answer that arrives later still counts.
 */
object ActiveNetwork {
    private const val ANSWER_WAIT_MS = 2_000L

    /** How old a missing answer has to be before a read asks again. */
    private const val ASK_AGAIN_MS = 15_000L

    private const val ADDRESS = "https://api.spotify.com/"

    private val main = Handler(Looper.getMainLooper())
    private val worker = Workers.pool("Spotishit-vpn-check", 2)
    private val listeners = CopyOnWriteArrayList<Runnable>()

    /** The VPN the answer below belongs to, or null while the active network names a transport of its own. */
    private var asked: Network? = null

    /** Whether [asked] reaches the internet, or null while that is not known yet. */
    @Volatile
    private var answer: Boolean? = null
    private var askedAt = 0L

    /** Counts the requests, so a result that belongs to an earlier state is dropped. */
    private var request = 0

    /** Sends the request; replaced by tests. */
    internal var reaches: (Network) -> Boolean = ::answers

    /** The active network's capabilities, or null when nothing can be reached over it. */
    @JvmStatic
    fun capabilities(manager: ConnectivityManager): NetworkCapabilities? {
        val network = manager.activeNetwork ?: return null
        val capabilities = manager.getNetworkCapabilities(network) ?: return null
        if (!isVpnAlone(capabilities)) {
            forget()
            return capabilities
        }
        return if (mayReach(network)) capabilities else null
    }

    /** True for a VPN that no Wi-Fi, mobile or other network carries. */
    @JvmStatic
    fun isVpnAlone(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            CARRIERS.none(capabilities::hasTransport)

    /**
     * True when the only connection is a VPN over which nothing answered. Requests sent into it
     * would wait for their full timeout, so the shared clients fail them at once, as they fail by
     * themselves on a device without any network. Cheap; read on any thread.
     */
    @JvmStatic
    fun isSilent(): Boolean {
        if (answer != false) return false
        val network = synchronized(this) { asked } ?: return false
        return !mayReach(network)
    }

    /** Like [isSilent], but waits for the answer when the VPN was asked only just now. */
    suspend fun awaitSilent(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        runCatching { capabilities(manager) }
        withTimeoutOrNull(ANSWER_WAIT_MS) { while (isWaiting()) delay(50L) }
        return isSilent()
    }

    @Synchronized
    private fun isWaiting(): Boolean = asked != null && answer == null

    /** Runs [listener] on the main thread whenever a request has settled what [capabilities] returns. */
    @JvmStatic
    fun addListener(listener: Runnable) {
        listeners.addIfAbsent(listener)
    }

    @Synchronized
    private fun forget() {
        asked = null
        answer = null
    }

    @Synchronized
    private fun mayReach(network: Network): Boolean {
        val now = SystemClock.elapsedRealtime()
        val again = network == asked && answer == false && now - askedAt >= ASK_AGAIN_MS
        // In Offline mode nothing is sent, and every caller already counts the device as offline.
        if ((network != asked || again) && !DataMode.offlineNow()) {
            if (network != asked) answer = null
            asked = network
            askedAt = now
            val id = ++request
            val send = reaches
            worker.execute {
                val reached = runCatching { send(network) }.getOrDefault(false)
                main.post { settle(id, reached) }
            }
            main.postDelayed({ if (unknown(id)) settle(id, false) }, ANSWER_WAIT_MS)
        }
        return answer != false
    }

    @Synchronized
    private fun unknown(id: Int): Boolean = id == request && asked != null && answer == null

    private fun settle(id: Int, reached: Boolean) {
        synchronized(this) {
            if (id != request || asked == null || answer == reached) return
            answer = reached
        }
        listeners.forEach { runCatching { it.run() } }
    }

    /** Whether any reply arrives over [network]; its content does not matter. */
    private fun answers(network: Network): Boolean {
        val connection = network.openConnection(URL(ADDRESS)) as HttpURLConnection
        return try {
            connection.requestMethod = "HEAD"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.responseCode > 0
        } finally {
            connection.disconnect()
        }
    }

    /** The transports of a network that can carry a VPN. */
    private val CARRIERS = intArrayOf(
        NetworkCapabilities.TRANSPORT_CELLULAR,
        NetworkCapabilities.TRANSPORT_WIFI,
        NetworkCapabilities.TRANSPORT_BLUETOOTH,
        NetworkCapabilities.TRANSPORT_ETHERNET,
        NetworkCapabilities.TRANSPORT_WIFI_AWARE,
        NetworkCapabilities.TRANSPORT_LOWPAN,
    ) + if (android.os.Build.VERSION.SDK_INT >= 31) intArrayOf(NetworkCapabilities.TRANSPORT_USB) else intArrayOf()
}
