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
import com.music.spotui.stream.Lang
import com.music.spotui.update.ShownError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mobile-side companion server and TV sync client.
 *
 * When Spotishit Mobile has paired with at least one Spotishit TV, this lightweight LAN server:
 * - Serves AES-256-GCM encrypted sync snapshots (`GET /v1/sync`) and Orpheon extension archives
 *   (`GET /v1/orpheon/<id>.zip`).
 * - Serves the phone's downloaded track catalog (`GET /v1/downloads/index`) and streams local
 *   downloaded audio files directly to the TV with HTTP byte-range seeking (`HEAD`/`GET /v1/downloads/file`).
 *   Complete copies in the phone's playback cache are listed and streamed the same way
 *   ([PhoneCacheCatalog]), so a track the phone has cached does not need another source on the TV.
 * - Responds to UDP `PHONE_WHOIS` probes with an HMAC-signed endpoint update whenever the phone's
 *   Wi-Fi IP address changes.
 *
 * Also implements pairing (`pairByQr`, `pairByCode`) and live push sync (`pushSyncToTv`) from
 * Spotishit Mobile to Spotishit TV.
 */
object PhoneCompanionServer {

    private const val TAG = "PhoneCompanionServer"
    const val DEFAULT_PORT = 47891
    private const val MAX_REQUEST_BODY_BYTES = 1024 * 1024

    private val running = AtomicBoolean(false)
    // A request body is read before its sender is checked, so only so many are taken at once.
    private val workerPool = ThreadPoolExecutor(
        16, 16, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(32),
        { r -> Thread(r, "SpotishitPhoneLanWorker").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var discoverySocket: DatagramSocket? = null

    @Volatile
    var boundPort: Int = 0
        private set

    fun isRunning(): Boolean = running.get() && boundPort > 0

    /** Starts the companion LAN server on Mobile if not already listening. */
    @Synchronized
    fun ensureStarted(context: Context): Int {
        appContext = context.applicationContext
        if (running.get() && boundPort > 0) return boundPort
        val socket = runCatching { ServerSocket(DEFAULT_PORT) }.getOrNull()
            ?: runCatching { ServerSocket(0) }.getOrNull()
            ?: return 0
        serverSocket = socket
        boundPort = socket.localPort
        running.set(true)

        Thread({
            // A closed socket belongs to an earlier start and never answers again.
            while (running.get() && !socket.isClosed) {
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
        }, "SpotishitPhoneLanAccept").apply { isDaemon = true }.start()

        startWhoisResponder()
        Log.i(TAG, "Phone companion server listening on port $boundPort")
        return boundPort
    }

    /** Starts the companion server automatically on Mobile startup if paired TVs exist. */
    fun startIfPaired(context: Context) {
        if (TvMode.isTv(context)) return
        val tvs = TvSyncStore.pairedTvs(context)
        if (tvs.isNotEmpty()) {
            ensureStarted(context)
        }
    }

    /** Stops the LAN server cleanly. */
    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        runCatching { discoverySocket?.close() }
        discoverySocket = null
    }

    /** Pairs this phone with a TV using a scanned `spotishit://tv-pair?...` QR payload. */
    suspend fun pairByQr(context: Context, qr: TvPairingUri): Result<PairedTv> = withContext(Dispatchers.IO) {
        val secretBytes = runCatching { TvSyncCrypto.decodeBase64Url(qr.secretBase64) }.getOrNull()
            ?: return@withContext Result.failure(ShownError(Lang.t("That code didn't work")))
        val transportKey = TvSyncCrypto.deriveKeyFromSecret(secretBytes, "pair-commit")
        performPairCommit(
            context = context,
            tvHost = qr.host,
            tvPort = qr.port,
            tvNameFallback = qr.tvName,
            tvIdFallback = qr.tvDeviceId,
            pairMode = "qr",
            transportKey = transportKey,
        )
    }

    /**
     * Pairs this phone with a TV using the 6-digit code shown on screen. Uses a discovered TV when
     * provided, or discovers matching TVs on Wi-Fi, or connects to an explicit [manualHost]:[manualPort].
     */
    suspend fun pairByCode(
        context: Context,
        code: String,
        targetTv: DiscoveredTv? = null,
        manualHost: String? = null,
        manualPort: Int = TvPairingServer.DEFAULT_PORT,
    ): Result<PairedTv> = withContext(Dispatchers.IO) {
        val cleanCode = TvSyncCrypto.normalizeCode(code)
        if (cleanCode.length != 6) {
            return@withContext Result.failure(ShownError(Lang.t("That code didn't work")))
        }

        val resolved: DiscoveredTv = targetTv ?: if (!manualHost.isNullOrBlank()) {
            val infoResp = runCatching {
                TvLanHttp.execute(
                    host = manualHost.trim(),
                    port = manualPort,
                    method = "GET",
                    pathAndQuery = "/v1/pair/info",
                    connectTimeoutMs = 2_500,
                    readTimeoutMs = 4_000,
                )
            }.getOrNull()
            // Another device at this address can answer as well, with a page instead of these fields.
            val obj = infoResp?.takeIf { it.isSuccessful }?.let { answer ->
                runCatching { JSONObject(String(answer.body, StandardCharsets.UTF_8)) }.getOrNull()
            }
            if (obj == null) {
                return@withContext Result.failure(
                    ShownError(Lang.format("Couldn't reach {}", manualHost.trim())),
                )
            }
            DiscoveredTv(
                tvDeviceId = obj.optString("tvId"),
                tvName = obj.optString("tvName", "Spotishit TV"),
                host = manualHost.trim(),
                port = manualPort,
                codeHash = obj.optString("codeHash"),
                saltBase64 = obj.optString("salt"),
                lastSeenMs = System.currentTimeMillis(),
            )
        } else {
            val found = TvLanDiscovery.discoverPairingTvs(context, timeoutMs = 2_000L)
            found.firstOrNull { tv ->
                val salt = runCatching { TvSyncCrypto.decodeBase64Url(tv.saltBase64) }.getOrNull()
                    ?: return@firstOrNull false
                TvSyncCrypto.codeDiscoveryHash(cleanCode, salt) == tv.codeHash
            } ?: return@withContext Result.failure(
                ShownError(
                    if (found.isEmpty()) {
                        Lang.t("No Spotishit TV found on this Wi-Fi network. Scan the QR code or enter the TV's IP.")
                    } else {
                        Lang.t("That 6-digit code didn't match any TV on Wi-Fi. Check the code and try again.")
                    },
                ),
            )
        }

        val salt = runCatching { TvSyncCrypto.decodeBase64Url(resolved.saltBase64) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("TV pairing salt was missing."))
        val transportKey = TvSyncCrypto.deriveKeyFromCode(cleanCode, salt)

        performPairCommit(
            context = context,
            tvHost = resolved.host,
            tvPort = resolved.port,
            tvNameFallback = resolved.tvName,
            tvIdFallback = resolved.tvDeviceId,
            pairMode = "code",
            transportKey = transportKey,
        )
    }

    /** Pushes a fresh encrypted [TvSyncSnapshot] from Mobile to an already-paired [tv]. */
    suspend fun pushSyncToTv(context: Context, tv: PairedTv): Result<Unit> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val port = ensureStarted(app)
        val phoneHost = TvLanDiscovery.advertisedHost().orEmpty()
        if (runCatching { TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64) }.isFailure) {
            return@withContext Result.failure(ShownError(Lang.format("Pair {} again", tv.label)))
        }
        val snapshot = TvSyncSnapshotBuilder.build(
            context = app,
            phoneHost = phoneHost,
            phonePort = port,
            bumpRevision = true,
        )
        val jsonBytes = TvSyncStore.json.encodeToString(snapshot).toByteArray(StandardCharsets.UTF_8)
        val resp = runCatching {
            TvRemoteClient.post(tv, "/v1/push-sync", connectTimeoutMs = 3_000, readTimeoutMs = 15_000) { jsonBytes }
        }.getOrElse { err ->
            return@withContext Result.failure(
                ShownError(Lang.format("Couldn't reach {}", tv.label), err),
            )
        }
        if (!resp.isSuccessful) {
            return@withContext Result.failure(
                if (resp.statusCode == 401 || resp.statusCode == 403) {
                    ShownError(Lang.format("Pair {} again", tv.label))
                } else {
                    IllegalStateException("HTTP ${resp.statusCode}")
                },
            )
        }
        TvSyncStore.upsertPairedTv(app, tv.copy(lastSyncMs = System.currentTimeMillis()))
        TvCompanionService.syncServiceState(app)
        Result.success(Unit)
    }

    private fun performPairCommit(
        context: Context,
        tvHost: String,
        tvPort: Int,
        tvNameFallback: String,
        tvIdFallback: String,
        pairMode: String,
        transportKey: ByteArray,
    ): Result<PairedTv> {
        val app = context.applicationContext
        val phonePort = ensureStarted(app)
        val phoneHost = TvLanDiscovery.advertisedHost().orEmpty()
        val pairId = UUID.randomUUID().toString()
        val pairKeyBytes = TvSyncCrypto.randomBytes(32)
        val pairKeyB64 = TvSyncCrypto.encodeBase64Url(pairKeyBytes)

        val snapshot = TvSyncSnapshotBuilder.build(
            context = app,
            phoneHost = phoneHost,
            phonePort = phonePort,
            bumpRevision = true,
        )
        val commit = PairCommitPayload(
            pairId = pairId,
            phoneDeviceId = TvSyncStore.deviceId(app),
            phoneName = TvMode.deviceName(),
            phoneHost = phoneHost,
            phonePort = phonePort,
            pairKeyBase64 = pairKeyB64,
            snapshot = snapshot,
        )
        val plain = TvSyncStore.json.encodeToString(commit).toByteArray(StandardCharsets.UTF_8)
        val encrypted = TvSyncCrypto.encryptAesGcm(transportKey, plain)

        val resp = runCatching {
            TvLanHttp.execute(
                host = tvHost,
                port = tvPort,
                method = "POST",
                pathAndQuery = "/v1/pair/commit",
                headers = mapOf(
                    "Content-Type" to "application/octet-stream",
                    "X-Spotishit-Pair-Mode" to pairMode,
                ),
                body = encrypted,
                connectTimeoutMs = 3_500,
                readTimeoutMs = 15_000,
            )
        }.getOrElse { err ->
            return Result.failure(ShownError(Lang.format("Couldn't reach {}", tvNameFallback.ifBlank { tvHost }), err))
        }

        // 403 and 404: the TV has closed the page that showed the code.
        if (resp.statusCode == 401 || resp.statusCode == 403 || resp.statusCode == 404) {
            return Result.failure(ShownError(Lang.t("That code didn't work")))
        }
        if (resp.statusCode == 429) {
            return Result.failure(ShownError(Lang.t("Too many tries. Show a new code on your TV.")))
        }
        if (!resp.isSuccessful) {
            return Result.failure(IllegalStateException("TV refused pairing (HTTP ${resp.statusCode})."))
        }

        val reply = runCatching { JSONObject(String(resp.body, StandardCharsets.UTF_8)) }.getOrNull()
        val paired = PairedTv(
            pairId = pairId,
            tvDeviceId = reply?.optString("tvDeviceId").orEmpty().ifBlank { tvIdFallback },
            tvName = reply?.optString("tvName").orEmpty().ifBlank { tvNameFallback },
            tvHost = tvHost,
            tvPort = reply?.optInt("tvPort", tvPort)?.takeIf { it in 1..65535 } ?: tvPort,
            pairKeyBase64 = pairKeyB64,
            pairedAtMs = System.currentTimeMillis(),
            lastSyncMs = System.currentTimeMillis(),
        )
        TvSyncStore.upsertPairedTv(app, paired)
        TvCompanionService.syncServiceState(app)
        return Result.success(paired)
    }

    private fun startWhoisResponder() {
        if (discoverySocket != null) return
        val udp = TvLanDiscovery.bindResponderSocket()
        if (udp == null) {
            scheduleWhoisRetry()
            return
        }
        discoverySocket = udp
        Thread({
            val buf = ByteArray(1024)
            while (running.get() && !udp.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    udp.receive(packet)
                    val app = appContext ?: continue
                    val msg = TvLanDiscovery.parseDiscoveryMessage(packet.data, packet.length) ?: continue
                    if (msg.optString("type") != "PHONE_WHOIS") continue
                    val pairId = msg.optString("pairId").trim()
                    val nonce = msg.optString("nonce").trim()
                    if (pairId.isEmpty() || nonce.isEmpty()) continue
                    val tv = TvSyncStore.findPairedTvByPairId(app, pairId) ?: continue
                    val key = runCatching { TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64) }.getOrNull() ?: continue
                    val ip = TvLanDiscovery.advertisedHost().orEmpty()
                    if (ip.isBlank() || boundPort <= 0) continue
                    val reply = TvLanDiscovery.buildPhoneHerePacket(pairId, key, ip, boundPort, nonce)
                    udp.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
            discoverySocket = null
            if (running.get()) scheduleWhoisRetry()
        }, "SpotishitPhoneUdpResponder").apply { isDaemon = true }.start()
    }

    private fun scheduleWhoisRetry() {
        Thread({
            try {
                Thread.sleep(5_000L)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (running.get() && discoverySocket == null) startWhoisResponder()
        }, "SpotishitPhoneWhoisRetry").apply { isDaemon = true }.start()
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 20_000
                sock.tcpNoDelay = true
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())
                // A TV only sends the phone short reports.
                val req = TvLanHttp.readRequest(input, MAX_REQUEST_BODY_BYTES) ?: return
                val app = appContext ?: return
                val auth = verifyRequest(app, req)
                if (auth == null) {
                    TvLanHttp.writeResponse(output, 403, contentType = "text/plain", body = "Unauthorized".toByteArray())
                    return
                }
                val (tv, pairKey) = auth
                if (!TvSyncCrypto.isTimely(req.header(TvLanHttp.HEADER_TIMESTAMP)?.toLongOrNull() ?: 0L)) {
                    val time = TvLanHttp.timeHeaders(pairKey, req.pathAndQuery)
                    TvLanHttp.writeResponse(output, 403, contentType = "text/plain", extraHeaders = time, headOnly = req.method == "HEAD")
                    return
                }

                when {
                    req.path == "/v1/ping" -> {
                        val body = JSONObject()
                            .put("ok", true)
                            .put("phoneName", TvMode.deviceName())
                            .put("revision", TvSyncStore.currentSyncRevision(app))
                            .put("streamDownloads", TvSyncStore.mobileSyncOptions(app).streamDownloadsToTv)
                            .toString()
                            .toByteArray(StandardCharsets.UTF_8)
                        TvLanHttp.writeResponse(output, 200, contentType = "application/json", body = body, headOnly = req.method == "HEAD")
                    }

                    req.path == "/v1/sync" -> {
                        val ip = TvLanDiscovery.advertisedHost().orEmpty()
                        val snapshot = TvSyncSnapshotBuilder.build(app, ip, boundPort, bumpRevision = false)
                        val plain = TvSyncStore.json.encodeToString(snapshot).toByteArray(StandardCharsets.UTF_8)
                        val enc = TvSyncCrypto.encryptAesGcm(pairKey, plain)
                        TvLanHttp.writeResponse(output, 200, contentType = "application/octet-stream", body = enc, headOnly = req.method == "HEAD")
                    }

                    req.path.startsWith("/v1/orpheon/") && req.path.endsWith(".zip") -> {
                        val id = req.path.removePrefix("/v1/orpheon/").removeSuffix(".zip")
                        val zipBytes = TvSyncSnapshotBuilder.zipOrpheonExtension(app, id)
                        if (zipBytes == null) {
                            TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
                        } else {
                            val enc = TvSyncCrypto.encryptAesGcm(pairKey, zipBytes)
                            TvLanHttp.writeResponse(output, 200, contentType = "application/octet-stream", body = enc, headOnly = req.method == "HEAD")
                        }
                    }

                    req.path == "/v1/tv/event" && req.method == "POST" -> {
                        // The TV reports its playback (see TvPhoneLink); the phone follows it.
                        val plain = runCatching { TvSyncCrypto.decryptAesGcm(pairKey, req.body) }.getOrNull()
                        val event = plain?.let { runCatching { JSONObject(String(it, StandardCharsets.UTF_8)) }.getOrNull() }
                        if (event == null) {
                            TvLanHttp.writeResponse(output, 400, contentType = "text/plain")
                            return
                        }
                        TvCast.onTvEvent(app, tv, event.optString("event"), event.optJSONObject("state") ?: JSONObject())
                        TvLanHttp.writeResponse(output, 200, contentType = "text/plain", body = "ok".toByteArray())
                    }

                    req.path == "/v1/downloads/index" -> {
                        val options = TvSyncStore.mobileSyncOptions(app)
                        val list = if (options.streamDownloadsToTv) {
                            // Saved downloads first, then complete playback-cache copies of other tracks.
                            val downloads = TvSyncSnapshotBuilder.collectDownloads(app)
                            val savedIds = downloads.mapNotNull { it.spotifyTrackId.takeIf(String::isNotBlank) }.toHashSet()
                            downloads + PhoneCacheCatalog.entries(app).filter { it.spotifyTrackId !in savedIds }
                        } else {
                            emptyList()
                        }
                        val plain = TvSyncStore.json.encodeToString(list).toByteArray(StandardCharsets.UTF_8)
                        val enc = TvSyncCrypto.encryptAesGcm(pairKey, plain)
                        TvLanHttp.writeResponse(output, 200, contentType = "application/octet-stream", body = enc, headOnly = req.method == "HEAD")
                    }

                    req.path == "/v1/cache/hint" && req.method == "POST" -> {
                        // The TV reports what it shows or plays next; the phone caches those
                        // songs ahead, as it does for its own screens (see PhoneCacheHints).
                        val plain = runCatching { TvSyncCrypto.decryptAesGcm(pairKey, req.body) }.getOrNull()
                        val hint = plain?.let { runCatching { JSONObject(String(it, StandardCharsets.UTF_8)) }.getOrNull() }
                        if (hint == null) {
                            TvLanHttp.writeResponse(output, 400, contentType = "text/plain")
                            return
                        }
                        PhoneCacheHints.apply(app, hint)
                        TvLanHttp.writeResponse(output, 200, contentType = "text/plain", body = "ok".toByteArray())
                    }

                    req.path == "/v1/stream/relay" -> {
                        // A track the phone has neither saved nor cached: the phone resolves it
                        // with its own sources and streams it to the TV (see PhoneStreamRelay).
                        if (!TvSyncStore.mobileSyncOptions(app).streamDownloadsToTv) {
                            TvLanHttp.writeResponse(output, 403, contentType = "text/plain", body = "Streaming to the TV is off".toByteArray())
                            return
                        }
                        sock.soTimeout = 60_000
                        PhoneStreamRelay.serve(app, req.query, req.header("range"), req.method == "HEAD", output, tv.tvName)
                    }

                    req.path == "/v1/downloads/file" -> {
                        if (!TvSyncStore.mobileSyncOptions(app).streamDownloadsToTv) {
                            TvLanHttp.writeResponse(output, 403, contentType = "text/plain", body = "Download streaming disabled".toByteArray())
                            return
                        }
                        val spotifyId = req.query["spotifyId"].orEmpty()
                        val url = req.query["url"].orEmpty()
                        val title = req.query["title"].orEmpty()
                        val artist = req.query["artist"].orEmpty()
                        val headOnly = req.method == "HEAD"
                        val served = TvSyncSnapshotBuilder.serveDownload(
                            app, spotifyId, url, title, artist, output, req.header("range"), headOnly,
                        ) { mapOf(TvLanHttp.HEADER_QUALITY to it.qualityLabel, TvLanHttp.HEADER_MIME to it.mimeType) }
                        if (served != null) {
                            Log.i(TAG, "Served '${served.title}' (${served.ext}, ${served.bytes} B) to ${tv.tvName}")
                            return
                        }
                        val copy = PhoneCacheCatalog.find(app, spotifyId)
                        if (copy == null) {
                            TvLanHttp.writeResponse(output, 404, contentType = "text/plain", body = "Track not downloaded".toByteArray())
                            return
                        }
                        Log.i(TAG, "Serving cached copy of ${copy.entry.spotifyTrackId} (${copy.entry.qualityLabel}, ${copy.entry.bytes} B) to ${tv.tvName}")
                        PhoneCacheCatalog.serve(app, copy, output, req.header("range"), headOnly)
                    }

                    else -> TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
                }
            }.onFailure { err ->
                Log.d(TAG, "Companion server client ended: ${err.message}")
            }
        }
    }

    /** The paired TV that signed [req], or null. Whether the time it names is recent is a question of its own. */
    private fun verifyRequest(context: Context, req: TvLanHttp.Request): Pair<PairedTv, ByteArray>? {
        val pairId = req.header(TvLanHttp.HEADER_PAIR_ID) ?: return null
        val ts = req.header(TvLanHttp.HEADER_TIMESTAMP)?.toLongOrNull() ?: return null
        val auth = req.header(TvLanHttp.HEADER_AUTH) ?: return null
        val tv = TvSyncStore.findPairedTvByPairId(context, pairId) ?: return null
        val key = runCatching { TvSyncCrypto.decodeBase64Url(tv.pairKeyBase64) }.getOrNull() ?: return null
        if (!TvSyncCrypto.verifyRequest(key, req.method, req.pathAndQuery, ts, auth, nowSec = ts)) return null
        return tv to key
    }
}
