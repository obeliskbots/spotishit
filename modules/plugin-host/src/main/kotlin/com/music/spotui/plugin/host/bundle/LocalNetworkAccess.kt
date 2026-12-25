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
package com.music.spotui.plugin.host.bundle

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import okhttp3.Dns

/**
 * The listener's choice whether extensions may reach devices on the local network: always, only
 * while a VPN is connected (a home network reached from outside), or never.
 *
 * The rule covers the requests the host sends for an extension and the stream addresses an extension
 * returns. A server the listener added for an extension ([ListenerSites]) was chosen by hand and
 * stays reachable in every mode.
 */
object LocalNetworkAccess {
    enum class Mode { OFF, VPN, ON }

    /** What an extension is told when a request is not sent. */
    const val REFUSED = "Extensions may not use the local network now"

    private const val PREFS = "spotishit_extension_network"
    private const val KEY = "local"

    @Volatile
    private var dns: Dns? = null

    fun mode(context: Context): Mode {
        val stored = prefs(context).getString(KEY, null)
        return Mode.entries.firstOrNull { it.name == stored } ?: Mode.ON
    }

    fun setMode(context: Context, mode: Mode) {
        prefs(context).edit().putString(KEY, mode.name).apply()
    }

    /** Whether extensions may reach the local network now. */
    fun allowed(context: Context): Boolean = when (mode(context)) {
        Mode.ON -> true
        Mode.VPN -> vpnConnected(context)
        Mode.OFF -> false
    }

    /**
     * True when [host] is on the local network and extensions may not reach that now. A name is
     * looked up for this, so call it on a worker thread. While access is allowed nothing is looked up.
     */
    fun refuses(context: Context, host: String): Boolean = !allowed(context) && isLocalHost(host)

    /**
     * The name lookup for clients that send an extension's requests. It gives no local addresses
     * while extensions may not reach them, so the address that is checked is the one that is used.
     * [names] finds the addresses; every client gets the lookup of the first call.
     */
    fun dns(context: Context, names: Dns): Dns = dns ?: synchronized(this) {
        dns ?: context.applicationContext.let { app ->
            Dns { host -> filter(host, names.lookup(host), allowed(app)) }
        }.also { dns = it }
    }

    internal fun filter(host: String, addresses: List<InetAddress>, localAllowed: Boolean): List<InetAddress> {
        if (localAllowed) return addresses
        return addresses.filterNot(::isLocal).ifEmpty { throw UnknownHostException("$REFUSED ($host)") }
    }

    private fun isLocalHost(host: String): Boolean {
        val name = host.trim('[', ']').lowercase(Locale.ROOT).trimEnd('.')
        if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local")) return true
        if (name.isEmpty()) return false
        // A name that cannot be found is left to the request itself, which reports it.
        return runCatching { InetAddress.getAllByName(name).any(::isLocal) }.getOrDefault(false)
    }

    /**
     * True for this device and for addresses that are not on the internet: private, link-local and
     * shared address space (100.64.0.0/10, which VPNs between own devices use). The test range
     * 198.18.0.0/15 is not local, because VPN apps give ordinary websites addresses from it.
     */
    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val bytes = address.address
        val first = bytes[0].toInt() and 0xff
        return if (address is Inet4Address) first == 100 && (bytes[1].toInt() and 0xc0) == 0x40 else (first and 0xfe) == 0xfc
    }

    private fun vpnConnected(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
