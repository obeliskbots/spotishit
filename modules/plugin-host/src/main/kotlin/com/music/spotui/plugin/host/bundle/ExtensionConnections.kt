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

import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * The connections of the requests that the host sends for extensions, and the client that makes them.
 *
 * Extensions have a pool of their own. Android's HTTP client keeps five unused connections for a
 * whole process, and one song can need six: its servers pushed each other out, so that the next song
 * connected to every one of them again, 150 to 250 ms each. As that client does, this one speaks
 * HTTP/1.1, keeps a connection for five minutes, takes the addresses of a server in the system's order
 * and uses the ciphers and certificates of the system.
 *
 * The end of a kept connection, by the server or by the host, is traffic of its own, for which a
 * mobile radio wakes up. The host app closes the unused ones earlier ([closeIdle]) while nobody uses
 * the app.
 */
object ExtensionConnections {
    /** Room for the servers of two sources that are asked for the same song. */
    private const val KEPT_CONNECTIONS = 12
    private const val KEPT_MINUTES = 5L
    private const val KEPT_SESSIONS = 40

    /** Called when a request of an extension has ended, on the thread that read its answer. */
    @Volatile
    var onRequestEnded: () -> Unit = {}

    private val pool = ConnectionPool(KEPT_CONNECTIONS, KEPT_MINUTES, TimeUnit.MINUTES)

    private val listener = object : EventListener() {
        override fun connectionReleased(call: Call, connection: Connection) = onRequestEnded()
    }

    internal val client: OkHttpClient by lazy {
        val trusted = systemCertificates()
        OkHttpClient.Builder()
            .connectionPool(pool)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionSpecs(listOf(systemCiphers(), ConnectionSpec.CLEARTEXT))
            .sslSocketFactory(rememberingSessions(trusted), trusted)
            .fastFallback(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .eventListener(listener)
            .build()
    }

    /** Closes the kept connections that no request uses. Writes to the network. */
    fun closeIdle() = pool.evictAll()

    private fun systemCiphers(): ConnectionSpec =
        ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS).allEnabledCipherSuites().allEnabledTlsVersions().build()

    /** The check of certificates that Android uses for the app, with the app's network security configuration. */
    private fun systemCertificates(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

    /**
     * Android's sockets with room for [KEPT_SESSIONS] TLS sessions. A new connection to a server whose
     * session is kept skips the certificates and their check. Android's own factory keeps ten, and a
     * server may leave several with each connection, so the servers of one song pushed each other out.
     */
    private fun rememberingSessions(trusted: X509TrustManager): SSLSocketFactory = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(trusted), null)
        clientSessionContext.sessionCacheSize = KEPT_SESSIONS
    }.socketFactory
}
