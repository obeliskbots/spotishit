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
package com.music.spotui.ui.plugins

import com.music.spotui.plugin.api.PluginContract

/**
 * Human-readable description of a capability bit declared by a plugin.
 *
 * [titleKey] and [detailKey] are English keys passed to `Lang`.
 */
data class PluginCapabilityDescription(
    val flag: Int,
    val titleKey: String,
    val detailKey: String,
)

/**
 * Capability labels used by every Plugins screen.
 */
object PluginCapabilityCatalog {
    /** All capability bits in display order. */
    val all: List<PluginCapabilityDescription> = listOf(
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_MEDIA_MATCH,
            "Finds tracks",
            "Matches a Spotishit track to the plugin's catalog.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_MEDIA_STREAM,
            "Plays audio",
            "Provides audio streams for playback.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PREFETCH,
            "Prepares upcoming tracks",
            "Fetches audio or metadata ahead of playback.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_DOWNLOAD,
            "Downloads music",
            "Saves tracks for offline listening.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_LYRICS,
            "Provides lyrics",
            "Supplies lyrics for the current track.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_CONNECT_DEVICES,
            "Remote playback devices",
            "Lists and controls playback on other devices.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PLAYBACK_OBSERVER,
            "Observes playback",
            "Receives changes to the current track and playback state.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_REMOTE_CONTROL,
            "Controls playback",
            "Can play, pause, seek and skip.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_SETTINGS_SCHEMA,
            "Declares settings",
            "Provides settings that Spotishit renders on the plugin's detail screen.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_SETTINGS_ACTIVITY,
            "Opens its settings screen",
            "Provides its own settings activity.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_AUTH_ACTIVITY,
            "Opens a sign-in screen",
            "Provides an activity for signing in or managing an account.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_PICKER_ACTIVITY,
            "Chooses a source",
            "Offers an alternative source for a track.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_RADIO,
            "Live radio",
            "Lists radio stations; Spotishit plays their live streams from the stations' own servers.",
        ),
        PluginCapabilityDescription(
            PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            "Runs inside Spotishit",
            "Requests in-process execution with access to Spotishit data and network.",
        ),
    )

    /** Returns the descriptions for every bit set in [mask], in catalog order. */
    fun forMask(mask: Int): List<PluginCapabilityDescription> =
        all.filter { (mask and it.flag) != 0 }

    /** Returns every known capability flag; used to reject unknown manifest bits from a grant. */
    val knownMask: Int = all.fold(0) { result, item -> result or item.flag }
}
