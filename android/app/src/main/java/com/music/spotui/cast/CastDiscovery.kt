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

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A Cast speaker or display found on the local network or added by its address. */
data class CastDevice(
    val id: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int,
    val video: Boolean,
    val manual: Boolean = false,
) {
    /** The id of this device as a Connect output. */
    val outputId: String get() = SpeakerCast.OUTPUT_PREFIX + id
}

/**
 * Finds Cast devices on the local network through multicast DNS (`_googlecast._tcp`), using the
 * system's network service discovery. Discovery runs only while a screen that lists speakers is
 * open ([start] and [stop] are counted), and devices seen in the last ten minutes stay listed.
 * Devices added by address are kept in preferences and always listed.
 */
object CastDiscovery {

    private const val TAG = "CastDiscovery"
    private const val SEARCH_WINDOW_MS = 8_000L
    private const val SERVICE_TYPE = "_googlecast._tcp"
    private const val KEEP_MS = 10L * 60_000L

    // A device that was switched off can be named from the system's memory and then never answers.
    private const val RESOLVE_LIMIT_MS = 5_000L
    private const val PREFS = "spotishit_cast"
    private const val KEY_MANUAL = "manual"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val found = LinkedHashMap<String, Pair<CastDevice, Long>>()
    private val serviceIds = HashMap<String, String>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving: NsdManager.ResolveListener? = null
    private var users = 0
    private var manager: NsdManager? = null
    private var discovering: NsdManager.DiscoveryListener? = null
    private var appContext: Context? = null

    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())

    /** The devices to offer, found and added by address, sorted by name. */
    val devices: StateFlow<List<CastDevice>> = _devices

    private val _searching = MutableStateFlow(false)

    /** Whether discovery is running. */
    val searching: StateFlow<Boolean> = _searching

    /** Starts discovery for one more screen. Call [stop] when that screen closes. */
    fun start(context: Context) {
        main.post {
            appContext = context.applicationContext
            users++
            publish()
            if (discovering == null) begin()
        }
    }

    /** Stops discovery when no screen needs it any more. */
    fun stop() {
        main.post {
            users = (users - 1).coerceAtLeast(0)
            if (users == 0) end()
        }
    }

    /** The device with [id], from the last search or the saved addresses. */
    fun find(id: String): CastDevice? = _devices.value.firstOrNull { it.id == id }

    /** Saves a device the listener added by its address and lists it. */
    fun addManual(context: Context, name: String, host: String, port: Int = CastChannel.DEFAULT_PORT): CastDevice {
        val device = manualDevice(name, host, port)
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = manualDevices(context).filter { it.id != device.id } + device
        prefs.edit().putString(KEY_MANUAL, encodeManual(list)).apply()
        appContext = context.applicationContext
        main.post { publish() }
        return device
    }

    /** Removes a device added by address. */
    fun removeManual(context: Context, id: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_MANUAL, encodeManual(manualDevices(context).filter { it.id != id })).apply()
        main.post { publish() }
    }

    /** The devices added by address. */
    fun manualDevices(context: Context): List<CastDevice> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MANUAL, null)
        return decodeManual(raw)
    }

    private fun begin() {
        val app = appContext ?: return
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        manager = nsd
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                main.post {
                    _searching.value = true
                    // Discovery keeps listening while the picker is open, but speakers on the network
                    // answer within a few seconds; after that the picker says that none were found.
                    main.postDelayed({ if (discovering === this) _searching.value = false }, SEARCH_WINDOW_MS)
                }
            }
            override fun onDiscoveryStopped(serviceType: String) { main.post { _searching.value = false } }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery failed to start: $errorCode")
                main.post { if (discovering === this) discovering = null; _searching.value = false }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    resolveQueue.add(info)
                    resolveNext()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    val id = serviceIds.remove(info.serviceName) ?: return@post
                    found.remove(id)
                    publish()
                }
            }
        }
        discovering = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                Log.w(TAG, "discovery unavailable: ${it.message}")
                discovering = null
            }
    }

    private fun end() {
        val listener = discovering ?: return
        discovering = null
        resolveQueue.clear()
        runCatching { manager?.stopServiceDiscovery(listener) }
        _searching.value = false
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving != null) return
        val info = resolveQueue.pollFirst() ?: return
        val nsd = manager ?: return
        val callback = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post {
                    if (resolving === this) resolving = null
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        main.postDelayed({ if (discovering != null) { resolveQueue.add(info); resolveNext() } }, 300L)
                    } else {
                        resolveNext()
                    }
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = hostOf(serviceInfo)
                val attributes = runCatching { serviceInfo.attributes }.getOrNull().orEmpty()
                    .mapValues { (_, v) -> v?.let { String(it, StandardCharsets.UTF_8) }.orEmpty() }
                val device = host?.let { deviceFrom(serviceInfo.serviceName, it, serviceInfo.port, attributes) }
                main.post {
                    if (resolving === this) resolving = null
                    if (device != null) {
                        serviceIds[serviceInfo.serviceName] = device.id
                        found[device.id] = device to SystemClock.elapsedRealtime()
                        publish()
                    }
                    resolveNext()
                }
            }
        }
        resolving = callback
        main.postDelayed({
            if (resolving === callback) {
                resolving = null
                if (Build.VERSION.SDK_INT >= 34) runCatching { nsd.stopServiceResolution(callback) }
                resolveNext()
            }
        }, RESOLVE_LIMIT_MS)
        runCatching { nsd.resolveService(info, callback) }.onFailure {
            resolving = null
            main.post { resolveNext() }
        }
    }

    @Suppress("DEPRECATION")
    private fun hostOf(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= 34) {
            val addresses = info.hostAddresses
            (addresses.firstOrNull { it is java.net.Inet4Address } ?: addresses.firstOrNull())?.hostAddress?.let { return it }
        }
        return info.host?.hostAddress
    }

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        found.entries.removeAll { now - it.value.second > KEEP_MS }
        val app = appContext
        val manual = if (app != null) manualDevices(app) else emptyList()
        val seen = found.values.map { it.first }
        val merged = (seen + manual.filter { m -> seen.none { it.host == m.host && it.port == m.port } })
            .sortedBy { it.name.lowercase() }
        _devices.value = merged
    }

    /**
     * A device from one resolved service: the TXT record's `id`, `fn` (friendly name), `md`
     * (model) and `ca` (capability bits, where 1 means video output). Returns null without a host.
     */
    internal fun deviceFrom(serviceName: String, host: String, port: Int, attributes: Map<String, String>): CastDevice? {
        if (host.isBlank()) return null
        val id = attributes["id"]?.takeIf { it.isNotBlank() } ?: serviceName
        val model = attributes["md"].orEmpty()
        val name = attributes["fn"]?.takeIf { it.isNotBlank() }
            ?: model.takeIf { it.isNotBlank() }
            ?: serviceName.substringBeforeLast('-').ifBlank { serviceName }
        val caps = attributes["ca"]?.toIntOrNull() ?: 0
        return CastDevice(
            id = id,
            name = name,
            model = model,
            host = host,
            port = if (port > 0) port else CastChannel.DEFAULT_PORT,
            video = caps and 1 != 0,
        )
    }

    internal fun manualDevice(name: String, host: String, port: Int): CastDevice {
        val cleanHost = host.trim()
        return CastDevice(
            id = "manual-$cleanHost:$port",
            name = name.trim().ifBlank { cleanHost },
            model = "",
            host = cleanHost,
            port = port,
            video = false,
            manual = true,
        )
    }

    internal fun encodeManual(list: List<CastDevice>): String {
        val array = JSONArray()
        for (d in list) array.put(JSONObject().put("name", d.name).put("host", d.host).put("port", d.port))
        return array.toString()
    }

    internal fun decodeManual(raw: String?): List<CastDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val host = o.optString("host")
            if (host.isBlank()) null else manualDevice(o.optString("name"), host, o.optInt("port", CastChannel.DEFAULT_PORT))
        }
    }
}
