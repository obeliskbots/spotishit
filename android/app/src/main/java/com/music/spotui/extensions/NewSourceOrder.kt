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
package com.music.spotui.extensions

import android.util.Log
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderOrderingStore

/** Where a newly installed extension goes in the play and download orders the listener has saved. */
internal class NewSourceOrder(private val preferences: ExtensionPreferences) {

    fun place(orders: ProviderOrderingStore, installed: InstalledBundle) {
        val id = installed.manifest.id
        if (id == ProviderDefaults.JIOSAAVN_ID) placeInSavedOrders(orders, id)
        if (id == ProviderDefaults.SPOTIFLAC_ID && "download" in installed.manifest.capabilities) {
            placeFirstForLosslessDownloads(orders, id)
        }
    }

    /**
     * Puts a newly installed [id] after Direct and before YouTube in every saved play and download
     * order that does not list it yet. Orders that already list it, or from which the listener
     * removed it, keep the listener's arrangement. An order holds any number of sources.
     */
    private fun placeInSavedOrders(orders: ProviderOrderingStore, id: String) {
        for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
            val changed = orders.placeNewProvider(
                capability = capability,
                providerId = id,
                after = ProviderDefaults.DIRECT_ID,
                before = ProviderDefaults.YOUTUBE_ID,
                qualityTiers = PROVIDER_QUALITY_TIERS,
            )
            if (changed > 0) Log.i(TAG, "Placed $id in $changed saved ${capability.name} orders")
        }
    }

    /**
     * Puts [id] first in the download order of the lossless, Hi-Res and Atmos tiers, once, when a
     * version that saves downloads is installed: it saves the lossless FLAC file, which is what a
     * listener who chose a lossless download quality asks for. The rest of each order is kept, and
     * the listener can move it afterwards; it is not moved again.
     */
    private fun placeFirstForLosslessDownloads(orders: ProviderOrderingStore, id: String) {
        if (preferences.wasPlacedFirst(id)) return
        val tiers = listOf(PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIRES, PluginContract.Quality.ATMOS)
        for (tier in tiers) {
            // A source the listener took out of this order stays where it is.
            if (id in orders.getLeftOut(ProviderCapability.DOWNLOAD, tier)) continue
            val order = orders.getPreferredOrder(ProviderCapability.DOWNLOAD, tier).orEmpty()
            orders.setProviderOrder(ProviderCapability.DOWNLOAD, listOf(id) + order.filter { it != id }, tier)
        }
        preferences.notePlacedFirst(id)
        Log.i(TAG, "Placed $id first in the lossless download orders")
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
    }
}
