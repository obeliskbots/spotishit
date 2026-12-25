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
package com.music.spotui.stream

import com.music.spotui.lyrics.SpicyData
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugins.SpotishitPlugins
import org.json.JSONObject

/**
 * Makes the switches of the lyrics sources and of lyrics extensions take effect at once, also for
 * the song that plays and for lyrics that were looked up ahead or saved.
 */
object LyricsSwitches {
    /** The entry of saved lyrics that names the extension they came from. */
    const val EXTENSION = "extensionId"

    /** Has the shown lyrics and all remembered ones looked up again after a source was switched on or off. */
    @JvmStatic
    fun changed() {
        LyricsProviders.forget()
        SpicyData.retry()
    }

    /** Like [changed], for the extension [id]; one that offers no lyrics changes nothing. */
    fun extensionChanged(id: String) {
        val offersLyrics = if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            OrpheonRuntime.packageForId(id)?.manifest?.hasAction("lyrics.provide") == true
        } else {
            val capabilities = SpotishitPlugins.host?.catalog?.findById(id)?.capabilities ?: 0
            capabilities and ProviderCapability.LYRICS.contractFlag != 0
        }
        if (offersLyrics) changed()
    }

    /** Whether the source that [data] came from is still switched on. Sources without a switch always are. */
    @JvmStatic
    fun allowed(data: JSONObject?): Boolean {
        if (data == null) return true
        val extension = data.optString(EXTENSION)
        if (extension.isNotEmpty()) return !extensionOff(extension)
        val source = LyricsMoreSources.sourceOf(data.optString("source")) ?: return true
        return LyricsMoreSources.enabled(source)
    }

    /** An extension that is not known, for example while extensions are still being read, is not off. */
    private fun extensionOff(id: String): Boolean {
        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) return !OrpheonRuntime.isEnabled(id)
        val host = SpotishitPlugins.host ?: return false
        val plugin = host.catalog.findById(id) ?: return false
        return host.trustStore.approvalStateFor(plugin) == PluginApprovalState.APPROVED_DISABLED
    }
}
