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
package com.music.spotui.cast

import com.music.spotui.threads.Workers
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

/**
 * One connection to a Cast receiver on the local network.
 *
 * The connection opens a virtual connection to the receiver platform (`receiver-0`), answers its
 * heartbeat pings, sends a ping of its own every few seconds and closes itself when the receiver
 * stays silent. Requests carry a request id and [request] waits for the answer with the same id.
 * Every message from the receiver is also passed to [listener] on the reader thread.
 */
class CastChannel(
    private val host: String,
    private val port: Int,
    private val listener: Listener,
    private val connector: (String, Int) -> Socket = ::tlsSocket,
) {

    /** Receives the receiver's messages and the end of the connection. */
    interface Listener {
        /** Called on the reader thread for every text message. */
        fun onMessage(frame: CastFrame, json: JSONObject)

        /** Called once when the connection ends, with the cause when it was not closed on purpose. */
        fun onClosed(error: Throwable?)
    }

    private val requestIds = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
    private val closed = AtomicBoolean(false)
    private val writeLock = Any()
    private val connected = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var lastHeardMs = 0L
    private var timer: ScheduledExecutorService? = null

    /** A new request id, for messages whose answer arrives through [Listener.onMessage]. */
    fun nextRequestId(): Int = requestIds.getAndIncrement()

    /** Whether the connection is open. */
    val isOpen: Boolean get() = socket != null && !closed.get()

    /** Connects and opens the virtual connection to the receiver platform. Blocks; call off the main thread. */
    fun open() {
        try {
            val s = connector(host, port)
            s.soTimeout = 0
            s.tcpNoDelay = true
            socket = s
            output = s.getOutputStream()
            lastHeardMs = awakeMs()
            val input = DataInputStream(BufferedInputStream(s.getInputStream()))
            // Sent before anything can be answered: the receiver ignores a sender it has no connection to.
            connectTo(CastMessages.RECEIVER_ID)
            // Before the reader, whose end stops the timer: a receiver may close the connection at once.
            timer = Workers.timer("Spotishit-cast-heartbeat").also { t ->
                t.scheduleWithFixedDelay({ heartbeat() }, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS)
            }
            Thread({ readLoop(input) }, "Spotishit-cast-read").apply { isDaemon = true }.start()
        } catch (error: Throwable) {
            shutdown(error)
            throw error
        }
    }

    /** Opens a virtual connection to [destination] (the receiver platform or an app's transport). */
    fun connectTo(destination: String) {
        if (!connected.add(destination)) return
        send(CastMessages.NS_CONNECTION, destination, CastMessages.connect())
    }

    /** Sends [json] without waiting for an answer. */
    fun send(namespace: String, destination: String, json: JSONObject) {
        val out = output ?: throw IllegalStateException("Cast channel is not open")
        val frame = CastFrame(CastMessages.SENDER_ID, destination, namespace, json.toString())
        try {
            synchronized(writeLock) { CastWire.write(out, frame) }
        } catch (error: Exception) {
            shutdown(error)
            throw error
        }
    }

    /**
     * Sends [json] with a new request id and waits up to [timeoutMs] for the answer with that id.
     * Returns null when no answer came in time or the connection ended.
     */
    fun request(namespace: String, destination: String, json: JSONObject, timeoutMs: Long = REQUEST_TIMEOUT_MS): JSONObject? {
        val id = requestIds.getAndIncrement()
        val answer = CompletableFuture<JSONObject>()
        pending[id] = answer
        return try {
            send(namespace, destination, json.put("requestId", id))
            answer.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } finally {
            pending.remove(id)
        }
    }

    /** Closes the virtual connections and the socket. [Listener.onClosed] is called with null. */
    fun close() {
        if (closed.get()) return
        runCatching {
            for (destination in connected.toList()) {
                send(CastMessages.NS_CONNECTION, destination, CastMessages.close())
            }
        }
        shutdown(null)
    }

    /**
     * A clock that stands still while the phone sleeps and that no change of the time moves. By the time
     * of day, a sleep or a corrected clock would look like a receiver that stopped answering.
     */
    private fun awakeMs(): Long = System.nanoTime() / 1_000_000L

    private fun heartbeat() {
        if (closed.get()) return
        if (awakeMs() - lastHeardMs > SILENCE_LIMIT_MS) {
            shutdown(java.io.IOException("The receiver stopped answering"))
            return
        }
        runCatching { send(CastMessages.NS_HEARTBEAT, CastMessages.RECEIVER_ID, CastMessages.ping()) }
    }

    private fun readLoop(input: DataInputStream) {
        try {
            while (!closed.get()) {
                val frame = CastWire.read(input)
                lastHeardMs = awakeMs()
                val json = runCatching { JSONObject(frame.payload) }.getOrNull() ?: continue
                if (frame.namespace == CastMessages.NS_HEARTBEAT) {
                    if (json.optString("type") == "PING") {
                        runCatching { send(CastMessages.NS_HEARTBEAT, frame.source, CastMessages.pong()) }
                    }
                    continue
                }
                if (frame.namespace == CastMessages.NS_CONNECTION && json.optString("type") == "CLOSE") {
                    // The receiver closed a virtual connection, for example when its app stopped.
                    connected.remove(frame.source)
                }
                val id = json.optInt("requestId", 0)
                // The listener sees every answer before the request that waits for it resumes,
                // so state updated from the listener is current when the request returns.
                runCatching { listener.onMessage(frame, json) }
                if (id != 0) pending.remove(id)?.complete(json)
            }
        } catch (error: Exception) {
            shutdown(if (closed.get()) null else error)
        }
    }

    private fun shutdown(error: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        timer?.shutdownNow()
        timer = null
        runCatching { socket?.close() }
        socket = null
        output = null
        for (future in pending.values) future.cancel(false)
        pending.clear()
        runCatching { listener.onClosed(error) }
    }

    companion object {
        /** The port of the Cast receiver channel. */
        const val DEFAULT_PORT = 8009

        private const val HEARTBEAT_MS = 5_000L
        private const val SILENCE_LIMIT_MS = 20_000L
        private const val REQUEST_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 6_000

        /**
         * Opens a TLS connection to a receiver. Cast receivers present a device certificate issued
         * by the device maker rather than by a public certificate authority, so the certificate
         * chain is not checked; the connection is encrypted on the local network and goes to the
         * device the listener picked.
         */
        fun tlsSocket(host: String, port: Int): Socket {
            val trustDevice = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf<TrustManager>(trustDevice), SecureRandom())
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                val tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                tls.soTimeout = CONNECT_TIMEOUT_MS
                tls.startHandshake()
                return tls
            } catch (error: Exception) {
                plain.close()
                throw error
            }
        }
    }
}
