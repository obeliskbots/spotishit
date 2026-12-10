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

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor

/**
 * Snapshot of current network, power, and data-saving conditions used to gate speculative
 * prefetching and provide runtime hints to plugins.
 */
data class DeviceConditions(
    val isConnected: Boolean = true,
    val networkType: Int = PluginContract.NetworkType.WIFI,
    val isMetered: Boolean = false,
    val isDataSaverActive: Boolean = false,
    val isBatterySaverActive: Boolean = false,
    val isScreenInteractive: Boolean = true,
    val allowMeteredPrefetch: Boolean = false,
    val allowBatterySaverPrefetch: Boolean = false,
    val preloadEnabled: Boolean = true,
) {
    /**
     * Returns `true` when speculative background prefetching is permitted under current device
     * constraints. Battery Saver, Data Saver, offline state, and metered networks (unless
     * explicitly allowed) suppress speculative prefetch work.
     */
    fun canDispatchPrefetch(urgent: Boolean): Boolean {
        if (!isConnected || !preloadEnabled) return false
        if (isBatterySaverActive && !allowBatterySaverPrefetch) return false
        if (isDataSaverActive) return false
        if (isMetered && !allowMeteredPrefetch) return false
        if (!urgent && !isScreenInteractive) return false
        return true
    }

    /**
     * Populates a host configuration [Bundle] passed to `ISpotishitPlugin.initialize`.
     */
    fun writeHostConfigExtras(target: Bundle): Bundle {
        target.putInt(PluginContract.ExtraKeys.HOST_ALLOWED_NETWORK_TYPE, networkType)
        target.putBoolean(EXTRA_IS_METERED, isMetered)
        target.putBoolean(EXTRA_DATA_SAVER_ACTIVE, isDataSaverActive)
        target.putBoolean(EXTRA_BATTERY_SAVER_ACTIVE, isBatterySaverActive)
        target.putBoolean(EXTRA_SCREEN_INTERACTIVE, isScreenInteractive)
        target.putBoolean(PluginContract.ExtraKeys.HOST_PRELOAD_ENABLED, preloadEnabled)
        target.putBoolean(PluginContract.ExtraKeys.HOST_ALLOW_METERED_PREFETCH, allowMeteredPrefetch)
        target.putBoolean(PluginContract.ExtraKeys.HOST_ALLOW_BATTERY_SAVER_PREFETCH, allowBatterySaverPrefetch)
        return target
    }

    /**
     * Returns a copy of [track] enriched with current [networkType] and condition hint extras
     * without mutating the caller's original [Bundle].
     */
    fun applyHintsTo(track: TrackDescriptor): TrackDescriptor {
        val mergedExtras = writeHostConfigExtras(Bundle(track.extras))
        val resolvedNetworkType = if (track.networkType == PluginContract.NetworkType.UNKNOWN) {
            networkType
        } else {
            track.networkType
        }
        return track.copy(
            networkType = resolvedNetworkType,
            extras = mergedExtras,
        )
    }

    companion object {
        const val EXTRA_IS_METERED: String = "spotishit.host.is_metered"
        const val EXTRA_DATA_SAVER_ACTIVE: String = "spotishit.host.data_saver_active"
        const val EXTRA_BATTERY_SAVER_ACTIVE: String = "spotishit.host.battery_saver_active"
        const val EXTRA_SCREEN_INTERACTIVE: String = "spotishit.host.screen_interactive"
    }
}
