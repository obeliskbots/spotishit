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

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.Collections

/**
 * Local-network UDP discovery helpers for Spotishit Mobile and Spotishit TV.
 *
 * Supports two lightweight broadcast exchanges on UDP port [DISCOVERY_PORT]:
 * 1. Pairing discovery: Mobile broadcasts `TV_DISCOVER` and any TV displaying the pairing screen
 *    answers with `TV_PAIR_OFFER` carrying its name, LAN address, pairing port, and salted hash of
 *    the active 6-digit code (never the plaintext code).
 * 2. Phone endpoint refresh: A paired TV broadcasts `PHONE_WHOIS` with its `pairId` and the paired
 *    phone answers with an HMAC-signed `PHONE_HERE` packet carrying its current IP and port.
 */
object TvLanDiscovery {

    private const val TAG = "TvLanDiscovery"
    const val DISCOVERY_PORT = 47890
    private const val MAGIC = "SPOTISHIT_TV_V1"

    /**
     * Address this device advertises to its peer in QR codes and discovery replies. Normally the
     * LAN address; when the `debug.spotishit.lanhost` system property is set (development only,
     * for example an emulator reached through a port forward on the host computer) that value
     * is used instead.
     */
    fun advertisedHost(): String? {
        val override = runCatching {
            val props = Class.forName("android.os.SystemProperties")
            props.getMethod("get", String::class.java, String::class.java)
                .invoke(null, "debug.spotishit.lanhost", "") as String
        }.getOrDefault("").trim()
        return override.ifBlank { localIpv4Address() }
    }

    /** Returns the device's primary non-loopback IPv4 address on Wi-Fi or Ethernet, if any. */
    fun localIpv4Address(): String? {
        var fallback: String? = null
        val interfaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }
            .getOrDefault(emptyList())
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            val name = iface.name.lowercase(java.util.Locale.ROOT)
            val preferred = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")
            for (addr in Collections.list(iface.inetAddresses)) {
                if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val ip = addr.hostAddress ?: continue
                if (addr.isSiteLocalAddress && preferred) return ip
                if (addr.isSiteLocalAddress && fallback == null) fallback = ip
            }
        }
        return fallback
    }

    /** Returns all broadcast addresses for active local IPv4 interfaces plus `255.255.255.255`. */
    fun broadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        val interfaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }
            .getOrDefault(emptyList())
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            for (ia in iface.interfaceAddresses) {
                val bcast = ia.broadcast
                if (bcast is Inet4Address) out += bcast
            }
        }
        runCatching { out += InetAddress.getByName("255.255.255.255") }
        return out.toList()
    }

    /**
     * Broadcasts a discovery probe from Mobile and collects all TVs currently advertising pairing
     * within [timeoutMs].
     */
    fun discoverPairingTvs(context: Context, timeoutMs: Long = 1_600L): List<DiscoveredTv> {
        val found = LinkedHashMap<String, DiscoveredTv>()
        val lock = acquireMulticastLock(context)
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 350
                val payload = JSONObject()
                    .put("magic", MAGIC)
                    .put("type", "TV_DISCOVER")
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
                for (addr in broadcastAddresses()) {
                    runCatching {
                        socket.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                    }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                        val obj = JSONObject(text)
                        if (obj.optString("magic") != MAGIC || obj.optString("type") != "TV_PAIR_OFFER") continue
                        val tvId = obj.optString("tvId").trim()
                        val host = obj.optString("ip").trim().ifEmpty { packet.address.hostAddress.orEmpty() }
                        val port = obj.optInt("port", 0)
                        if (tvId.isBlank() || host.isBlank() || port !in 1..65535) continue
                        found[tvId] = DiscoveredTv(
                            tvDeviceId = tvId,
                            tvName = obj.optString("name", "Spotishit TV").ifBlank { "Spotishit TV" },
                            host = host,
                            port = port,
                            codeHash = obj.optString("codeHash"),
                            saltBase64 = obj.optString("salt"),
                            lastSeenMs = System.currentTimeMillis(),
                        )
                    } catch (_: java.net.SocketTimeoutException) {
                        // Continue listening until deadline.
                    } catch (_: Throwable) {
                        // Ignore malformed packets from unrelated LAN services.
                    }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "TV discovery probe ended: ${e.message}")
        } finally {
            runCatching { lock?.release() }
        }
        return found.values.toList()
    }

    /**
     * Broadcasts a `PHONE_WHOIS` query from TV to locate a paired phone whose DHCP IP may have
     * changed, verifying the HMAC response with [pairKey].
     */
    fun locatePairedPhone(
        context: Context,
        pairId: String,
        pairKey: ByteArray,
        timeoutMs: Long = 1_200L,
    ): Pair<String, Int>? {
        val lock = acquireMulticastLock(context)
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 300
                val nonce = TvSyncCrypto.encodeBase64Url(TvSyncCrypto.randomBytes(8))
                val payload = JSONObject()
                    .put("magic", MAGIC)
                    .put("type", "PHONE_WHOIS")
                    .put("pairId", pairId)
                    .put("nonce", nonce)
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
                for (addr in broadcastAddresses()) {
                    runCatching {
                        socket.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                    }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val obj = JSONObject(String(packet.data, 0, packet.length, StandardCharsets.UTF_8))
                        if (obj.optString("magic") != MAGIC || obj.optString("type") != "PHONE_HERE") continue
                        if (obj.optString("pairId") != pairId) continue
                        val host = obj.optString("ip").trim().ifEmpty { packet.address.hostAddress.orEmpty() }
                        val port = obj.optInt("port", 0)
                        val mac = obj.optString("mac")
                        val expected = TvSyncCrypto.hmacSha256Hex(pairKey, "$pairId|$host|$port|$nonce")
                        if (port in 1..65535 && TvSyncCrypto.constantTimeEquals(expected, mac)) {
                            return host to port
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Retry until deadline.
                    } catch (_: Throwable) {
                        // Ignore unrelated packets.
                    }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Phone locate probe failed: ${e.message}")
        } finally {
            runCatching { lock?.release() }
        }
        return null
    }

    /**
     * Creates a reusable UDP socket bound to [DISCOVERY_PORT], or null if unavailable. Waiting on it
     * has no time limit, because closing it ends the wait: a paired phone listens day and night.
     */
    fun bindResponderSocket(): DatagramSocket? = runCatching {
        DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            bind(InetSocketAddress(DISCOVERY_PORT))
        }
    }.getOrNull()

    fun buildPairOfferPacket(
        tvDeviceId: String,
        tvName: String,
        ip: String,
        port: Int,
        codeHash: String,
        saltBase64: String,
    ): ByteArray = JSONObject()
        .put("magic", MAGIC)
        .put("type", "TV_PAIR_OFFER")
        .put("tvId", tvDeviceId)
        .put("name", tvName)
        .put("ip", ip)
        .put("port", port)
        .put("codeHash", codeHash)
        .put("salt", saltBase64)
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun buildPhoneHerePacket(
        pairId: String,
        pairKey: ByteArray,
        ip: String,
        port: Int,
        nonce: String,
    ): ByteArray = JSONObject()
        .put("magic", MAGIC)
        .put("type", "PHONE_HERE")
        .put("pairId", pairId)
        .put("ip", ip)
        .put("port", port)
        .put("mac", TvSyncCrypto.hmacSha256Hex(pairKey, "$pairId|$ip|$port|$nonce"))
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun parseDiscoveryMessage(data: ByteArray, length: Int): JSONObject? = runCatching {
        val obj = JSONObject(String(data, 0, length, StandardCharsets.UTF_8))
        if (obj.optString("magic") == MAGIC) obj else null
    }.getOrNull()

    private fun acquireMulticastLock(context: Context): WifiManager.MulticastLock? = runCatching {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wm?.createMulticastLock("spotishit_tv_discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()
}
