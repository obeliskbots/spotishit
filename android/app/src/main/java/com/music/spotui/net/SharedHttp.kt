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

import com.metrolist.http.SystemOrder
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * The app's shared OkHttp client. Every app-level client is this client or one made from it
 * with [OkHttpClient.newBuilder], which changes timeouts, redirects or proxies but keeps one
 * connection pool and one dispatcher, so idle connections and worker threads are not held once
 * per feature. The client has OkHttp's defaults (redirects followed, 10 s timeouts).
 *
 * While the listener has chosen Offline mode ([DataMode.OFFLINE]) the client fails requests to
 * internet hosts at once with an [java.io.IOException]; requests to this phone and to the local
 * network (a home server, a device on the same Wi-Fi) still go out. The same holds while the only
 * connection is a VPN that reaches nothing ([ActiveNetwork.isSilent]).
 */
object SharedHttp {
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder().dns(SystemOrder).addInterceptor(offlineGate).eventListener(RadioUse.listener).build()
    }

    /** False while requests to internet hosts are failed at once. */
    @JvmStatic
    fun internetAllowed(): Boolean = !DataMode.offlineNow() && !ActiveNetwork.isSilent()

    /** Fails internet requests while Offline mode is on or nothing can be reached. */
    val offlineGate = Interceptor { chain ->
        val host = chain.request().url.host
        if (!internetAllowed() && !localHost(host)) throw java.io.IOException("Offline")
        chain.proceed(chain.request())
    }

    /** True for this phone and for private local network addresses and `.local` names. */
    internal fun localHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h == "::1") return true
        if (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return h.contains(':')
        val parts = h.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 127 || octets[0] == 10 ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 169 && octets[1] == 254)
    }
}
