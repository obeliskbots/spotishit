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
package com.music.spotui.plugin.host.conditions

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.music.spotui.plugin.api.PluginContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

/**
 * Provides reactive [DeviceConditions] state without background polling.
 */
interface DeviceConditionsProvider : Closeable {
    /** Current device network and power conditions. */
    val conditions: StateFlow<DeviceConditions>

    /** Returns the latest synchronous snapshot, refreshing on demand if needed. */
    fun current(): DeviceConditions

    /** Starts listening to OS condition callbacks if supported. */
    fun start() {}

    /** Stops listening to OS condition callbacks and releases platform receivers. */
    override fun close() {}
}

/**
 * Event-driven [DeviceConditionsProvider] backed by [ConnectivityManager.NetworkCallback]
 * and system power/data-saver broadcasts. Performs no periodic polling.
 */
class AndroidDeviceConditionsProvider(
    context: Context,
    allowMeteredPrefetch: Boolean = false,
    allowBatterySaverPrefetch: Boolean = false,
    preloadEnabled: Boolean = true,
) : DeviceConditionsProvider {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val lock = Any()
    private var started = false
    @Volatile private var prefetchSettings = Triple(preloadEnabled, allowMeteredPrefetch, allowBatterySaverPrefetch)
    private val _conditions = MutableStateFlow(readSnapshot())

    override val conditions: StateFlow<DeviceConditions> = _conditions.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refresh()
        }
    }

    override fun current(): DeviceConditions {
        val snapshot = readSnapshot()
        _conditions.value = snapshot
        return snapshot
    }

    override fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            refresh()
            try {
                connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            } catch (_: SecurityException) {
                // Host manifest may omit ACCESS_NETWORK_STATE in constrained test environments.
            } catch (_: RuntimeException) {
            }

            val filter = IntentFilter().apply {
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            ContextCompat.registerReceiver(
                appContext,
                systemReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!started) return
            started = false
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: RuntimeException) {
            }
            try {
                appContext.unregisterReceiver(systemReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    /** Updates the user's prefetch controls and publishes the current effective conditions. */
    fun updatePrefetchSettings(enabled: Boolean, allowMetered: Boolean, allowBatterySaver: Boolean) {
        prefetchSettings = Triple(enabled, allowMetered, allowBatterySaver)
        refresh()
    }

    private fun refresh() {
        _conditions.value = readSnapshot()
    }

    private fun readSnapshot(): DeviceConditions {
        val cm = connectivityManager
        val pm = powerManager

        var isConnected = false
        var networkType = PluginContract.NetworkType.UNKNOWN
        var isMetered = false
        var dataSaver = false

        if (cm != null) {
            try {
                val activeNetwork = cm.activeNetwork
                val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
                if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    isConnected = true
                    networkType = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                            PluginContract.NetworkType.WIFI
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                            PluginContract.NetworkType.CELLULAR
                        else -> PluginContract.NetworkType.UNKNOWN
                    }
                    isMetered = cm.isActiveNetworkMetered
                }
                dataSaver =
                    cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            } catch (_: SecurityException) {
                isConnected = true
            }
        } else {
            isConnected = true
        }

        val batterySaver = pm?.isPowerSaveMode == true
        val screenInteractive = pm?.isInteractive ?: true

        val (preloadEnabled, allowMeteredPrefetch, allowBatterySaverPrefetch) = prefetchSettings
        return DeviceConditions(
            isConnected = isConnected,
            networkType = networkType,
            isMetered = isMetered,
            isDataSaverActive = dataSaver,
            isBatterySaverActive = batterySaver,
            isScreenInteractive = screenInteractive,
            allowMeteredPrefetch = allowMeteredPrefetch,
            allowBatterySaverPrefetch = allowBatterySaverPrefetch,
            preloadEnabled = preloadEnabled,
        )
    }
}
