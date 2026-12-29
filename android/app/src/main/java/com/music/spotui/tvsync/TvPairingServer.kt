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

import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.LinkedBlockingQueue
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * TV-side pairing and live-push receiver.
 *
 * While Spotishit TV is running, this listener accepts:
 * 1. `POST /v1/pair/commit` while a pairing session is active — accepts an AES-256-GCM encrypted
 *    [PairCommitPayload] encrypted either with the QR pairing secret or the 6-digit code PBKDF2
 *    key, then invokes [TvSyncApplier] to configure the TV automatically.
 * 2. `POST /v1/push-sync` from an already-paired phone — authenticated with HMAC-SHA256 and
 *    encrypted with the persistent `pairKey`, so "Sync Now" on Mobile pushes changes to TV live.
 * 3. UDP `TV_DISCOVER` probes while pairing is active so Spotishit Mobile automatically lists this
 *    TV on the same Wi-Fi network.
 */
object TvPairingServer {

    private const val TAG = "TvPairingServer"
    const val DEFAULT_PORT = 47892
    private const val MAX_CODE_ATTEMPTS = 8

    data class ActivePairingSession(
        val code: String,
        val secretBytes: ByteArray,
        val secretBase64: String,
        val saltBytes: ByteArray,
        val saltBase64: String,
        val codeHash: String,
        val host: String,
        val port: Int,
        val qrUri: String,
        val tvName: String,
        val tvDeviceId: String,
        val createdAtMs: Long,
    )

    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // A request body is read before its sender is checked, so only so many are taken at once.
    private val workerPool = ThreadPoolExecutor(
        4, 4, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(16),
        { r -> Thread(r, "SpotishitTvPairWorker").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var discoverySocket: DatagramSocket? = null

    @Volatile
    private var boundPort: Int = 0

    private val failedCodeAttempts = AtomicInteger(0)

    private val _activeSession = MutableStateFlow<ActivePairingSession?>(null)

    /** Currently active QR/code pairing session, or null when not pairing. */
    val activeSession: StateFlow<ActivePairingSession?> = _activeSession.asStateFlow()

    /** Starts the TV receiver socket so paired phones can push updates at any time. */
    @Synchronized
    fun ensureStarted(context: Context): Int {
        appContext = context.applicationContext
        if (running.get() && boundPort > 0) return boundPort
        TvLanHttp.restorePeerClockOffset(context.applicationContext)
        val socket = runCatching { ServerSocket(DEFAULT_PORT) }.getOrNull()
            ?: runCatching { ServerSocket(0) }.getOrNull()
            ?: return 0
        serverSocket = socket
        boundPort = socket.localPort
        running.set(true)

        Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Throwable) {
                    if (!running.get()) break
                    continue
                }
                runCatching { workerPool.execute { handleClient(client) } }.onFailure {
                    runCatching { client.close() }
                }
            }
        }, "SpotishitTvPairAccept").apply { isDaemon = true }.start()

        startDiscoveryResponder()
        Log.i(TAG, "TV receiver listening on port $boundPort")
        return boundPort
    }

    /** Creates or refreshes a QR + 6-digit code pairing session and begins advertising on Wi-Fi. */
    @Synchronized
    fun startPairingSession(context: Context): ActivePairingSession? {
        val app = context.applicationContext
        val port = ensureStarted(app)
        if (port <= 0) return null
        val host = TvLanDiscovery.advertisedHost().orEmpty()
        val code = TvSyncCrypto.generatePairingCode()
        val secretBytes = TvSyncCrypto.randomBytes(24)
        val secretB64 = TvSyncCrypto.encodeBase64Url(secretBytes)
        val saltBytes = TvSyncCrypto.randomBytes(16)
        val saltB64 = TvSyncCrypto.encodeBase64Url(saltBytes)
        val codeHash = TvSyncCrypto.codeDiscoveryHash(code, saltBytes)
        val tvId = TvSyncStore.deviceId(app)
        val tvName = TvMode.deviceName(app)
        val qr = TvPairingUri(
            host = host.ifBlank { "127.0.0.1" },
            port = port,
            code = code,
            secretBase64 = secretB64,
            tvName = tvName,
            tvDeviceId = tvId,
        ).toUriString()

        failedCodeAttempts.set(0)
        val session = ActivePairingSession(
            code = code,
            secretBytes = secretBytes,
            secretBase64 = secretB64,
            saltBytes = saltBytes,
            saltBase64 = saltB64,
            codeHash = codeHash,
            host = host,
            port = port,
            qrUri = qr,
            tvName = tvName,
            tvDeviceId = tvId,
            createdAtMs = System.currentTimeMillis(),
        )
        _activeSession.value = session
        broadcastOfferOnce(session)
        return session
    }

    /** Ends the active QR/code pairing window (paired push-sync remains active). */
    fun endPairingSession() {
        _activeSession.value = null
    }

    /** Stops all TV sockets cleanly. */
    @Synchronized
    fun stop() {
        running.set(false)
        _activeSession.value = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        runCatching { discoverySocket?.close() }
        discoverySocket = null
    }

    private fun startDiscoveryResponder() {
        if (discoverySocket != null) return
        val udp = TvLanDiscovery.bindResponderSocket() ?: return
        discoverySocket = udp
        Thread({
            val buf = ByteArray(1024)
            while (running.get() && !udp.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    udp.receive(packet)
                    val msg = TvLanDiscovery.parseDiscoveryMessage(packet.data, packet.length) ?: continue
                    if (msg.optString("type") == "TV_DISCOVER") {
                        val session = _activeSession.value ?: continue
                        val ip = TvLanDiscovery.advertisedHost().orEmpty().ifBlank { session.host }
                        if (ip.isBlank()) continue
                        val reply = TvLanDiscovery.buildPairOfferPacket(
                            tvDeviceId = session.tvDeviceId,
                            tvName = session.tvName,
                            ip = ip,
                            port = session.port,
                            codeHash = session.codeHash,
                            saltBase64 = session.saltBase64,
                        )
                        udp.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                    }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "SpotishitTvUdpResponder").apply { isDaemon = true }.start()
    }

    private fun broadcastOfferOnce(session: ActivePairingSession) {
        if (session.host.isBlank()) return
        Thread({
            runCatching {
                val bytes = TvLanDiscovery.buildPairOfferPacket(
                    tvDeviceId = session.tvDeviceId,
                    tvName = session.tvName,
                    ip = session.host,
                    port = session.port,
                    codeHash = session.codeHash,
                    saltBase64 = session.saltBase64,
                )
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    for (addr in TvLanDiscovery.broadcastAddresses()) {
                        runCatching { sock.send(DatagramPacket(bytes, bytes.size, addr, TvLanDiscovery.DISCOVERY_PORT)) }
                    }
                }
            }
        }, "SpotishitTvOffer").apply { isDaemon = true }.start()
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 15_000
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())
                val req = TvLanHttp.readRequest(input) ?: return
                val remoteIp = sock.inetAddress?.hostAddress.orEmpty()
                when {
                    req.method == "GET" && req.path == "/v1/pair/info" -> handlePairInfo(output)
                    req.method == "POST" && req.path == "/v1/pair/commit" -> handlePairCommit(req, remoteIp, output)
                    req.method == "POST" && req.path == "/v1/push-sync" -> handlePushSync(req, remoteIp, output)
                    req.method == "GET" && req.path == "/v1/tv/ping" -> handleTvPing(req, output)
                    req.method == "GET" && req.path == "/v1/tv/time" -> handleTvTime(output)
                    req.method == "POST" && req.path == "/v1/remote" -> handleRemote(req, output)
                    else -> TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
                }
            }.onFailure { err ->
                Log.d(TAG, "Client handler error: ${err.message}")
            }
        }
    }

    /** Returns non-secret pairing salt & TV identity so manual IP + 6-digit code entry works even without UDP. */
    private fun handlePairInfo(output: BufferedOutputStream) {
        val session = _activeSession.value
        if (session == null) {
            TvLanHttp.writeResponse(output, 404, contentType = "application/json", body = """{"error":"no_session"}""".toByteArray())
            return
        }
        val body = JSONObject()
            .put("tvId", session.tvDeviceId)
            .put("tvName", session.tvName)
            .put("salt", session.saltBase64)
            .put("codeHash", session.codeHash)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = body)
    }

    @Synchronized
    private fun handlePairCommit(req: TvLanHttp.Request, remoteIp: String, output: BufferedOutputStream) {
        val context = appContext ?: return
        val session = _activeSession.value
        if (session == null) {
            TvLanHttp.writeResponse(output, 403, contentType = "application/json", body = """{"error":"pairing_closed"}""".toByteArray())
            return
        }
        val mode = req.header("x-spotishit-pair-mode")?.lowercase(java.util.Locale.ROOT) ?: "code"
        if (mode == "code" && failedCodeAttempts.get() >= MAX_CODE_ATTEMPTS) {
            TvLanHttp.writeResponse(output, 429, contentType = "application/json", body = """{"error":"too_many_attempts"}""".toByteArray())
            return
        }

        val decryptKey = when (mode) {
            "qr" -> TvSyncCrypto.deriveKeyFromSecret(session.secretBytes, "pair-commit")
            else -> TvSyncCrypto.deriveKeyFromCode(session.code, session.saltBytes)
        }

        val decrypted = runCatching { TvSyncCrypto.decryptAesGcm(decryptKey, req.body) }.getOrNull()
        if (decrypted == null) {
            if (mode == "code") failedCodeAttempts.incrementAndGet()
            TvLanHttp.writeResponse(output, 401, contentType = "application/json", body = """{"error":"invalid_code"}""".toByteArray())
            return
        }

        val commit = runCatching {
            TvSyncStore.json.decodeFromString<PairCommitPayload>(String(decrypted, StandardCharsets.UTF_8))
        }.getOrNull()
        val keySize = commit?.let {
            runCatching { TvSyncCrypto.decodeBase64Url(it.pairKeyBase64).size }.getOrNull()
        }
        if (commit == null || commit.pairId.isBlank() || commit.pairKeyBase64.isBlank() || keySize != 32) {
            TvLanHttp.writeResponse(output, 400, contentType = "application/json", body = """{"error":"bad_payload"}""".toByteArray())
            return
        }

        val effectivePhoneHost = commit.phoneHost.ifBlank { remoteIp }
        val pairedPhone = PairedPhone(
            pairId = commit.pairId,
            phoneDeviceId = commit.phoneDeviceId,
            phoneName = commit.phoneName.ifBlank { "Spotishit Mobile" },
            phoneHost = effectivePhoneHost,
            phonePort = commit.phonePort,
            pairKeyBase64 = commit.pairKeyBase64,
            pairedAtMs = System.currentTimeMillis(),
            streamDownloadsEnabled = commit.snapshot.streamDownloadsEnabled,
        )
        TvSyncStore.savePairedPhone(context, pairedPhone)
        if (_activeSession.value === session) _activeSession.value = null

        val responseJson = JSONObject()
            .put("ok", true)
            .put("tvDeviceId", session.tvDeviceId)
            .put("tvName", session.tvName)
            .put("tvPort", session.port)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = responseJson)

        val fixedSnapshot = commit.snapshot.copy(phoneHost = effectivePhoneHost)
        scope.launch {
            TvSyncApplier.apply(context, pairedPhone, fixedSnapshot)
        }
    }

    private fun handlePushSync(req: TvLanHttp.Request, remoteIp: String, output: BufferedOutputStream) {
        val context = appContext ?: return
        val phone = TvSyncStore.pairedPhone(context)
        if (phone == null) {
            TvLanHttp.writeResponse(output, 403, contentType = "application/json", body = """{"error":"unpaired"}""".toByteArray())
            return
        }
        val pairKey = verifyAuthorized(req, phone)
        if (pairKey == null) {
            TvLanHttp.writeResponse(output, 401, contentType = "application/json", body = """{"error":"unauthorized"}""".toByteArray())
            return
        }
        val snapshot = runCatching {
            val plain = TvSyncCrypto.decryptAesGcm(pairKey, req.body)
            TvSyncStore.json.decodeFromString<TvSyncSnapshot>(String(plain, StandardCharsets.UTF_8))
        }.getOrNull()
        if (snapshot == null) {
            TvLanHttp.writeResponse(output, 400, contentType = "application/json", body = """{"error":"bad_snapshot"}""".toByteArray())
            return
        }

        val updatedPhone = phone.copy(
            phoneHost = snapshot.phoneHost.ifBlank { remoteIp.ifBlank { phone.phoneHost } },
            phonePort = if (snapshot.phonePort in 1..65535) snapshot.phonePort else phone.phonePort,
        )
        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = """{"ok":true}""".toByteArray())
        scope.launch {
            TvSyncApplier.apply(context, updatedPhone, snapshot)
        }
    }

    private fun handleTvPing(req: TvLanHttp.Request, output: BufferedOutputStream) {
        val context = appContext ?: return
        val phone = TvSyncStore.pairedPhone(context)
        if (phone == null || verifyAuthorized(req, phone) == null) {
            TvLanHttp.writeResponse(output, 401, contentType = "application/json")
            return
        }
        val body = JSONObject()
            .put("ok", true)
            .put("tvName", TvMode.deviceName(context))
            .put("lastSyncRevision", phone.lastSyncRevision)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = body)
    }

    /**
     * Returns the TV's clock so the phone can sign requests in TV time. Many televisions keep a
     * clock that is minutes off, which would otherwise fail the signature freshness check.
     */
    private fun handleTvTime(output: BufferedOutputStream) {
        val body = JSONObject().put("now", System.currentTimeMillis()).toString().toByteArray(StandardCharsets.UTF_8)
        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = body)
    }

    /** Runs an encrypted remote-control command from the paired phone and returns the TV state. */
    private fun handleRemote(req: TvLanHttp.Request, output: BufferedOutputStream) {
        val context = appContext ?: return
        val phone = TvSyncStore.pairedPhone(context)
        val pairKey = phone?.let { verifyAuthorized(req, it) }
        if (pairKey == null) {
            TvLanHttp.writeResponse(output, 401, contentType = "application/json", body = """{"error":"unauthorized"}""".toByteArray())
            return
        }
        val command = runCatching {
            JSONObject(String(TvSyncCrypto.decryptAesGcm(pairKey, req.body), StandardCharsets.UTF_8))
        }.getOrNull()
        if (command == null) {
            TvLanHttp.writeResponse(output, 400, contentType = "application/json", body = """{"error":"bad_command"}""".toByteArray())
            return
        }
        TvSyncStore.phoneCommandArrived()
        val state = TvRemote.handle(context, command)
        val encrypted = TvSyncCrypto.encryptAesGcm(pairKey, state.toString().toByteArray(StandardCharsets.UTF_8))
        TvLanHttp.writeResponse(output, 200, contentType = "application/octet-stream", body = encrypted)
    }

    private fun verifyAuthorized(req: TvLanHttp.Request, phone: PairedPhone): ByteArray? {
        val pairId = req.header(TvLanHttp.HEADER_PAIR_ID) ?: return null
        val ts = req.header(TvLanHttp.HEADER_TIMESTAMP)?.toLongOrNull() ?: return null
        val auth = req.header(TvLanHttp.HEADER_AUTH) ?: return null
        if (!TvSyncCrypto.constantTimeEquals(phone.pairId, pairId)) return null
        val key = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull() ?: return null
        return if (TvSyncCrypto.verifyRequest(key, req.method, req.pathAndQuery, ts, auth)) key else null
    }
}
