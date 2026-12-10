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
package com.music.spotui.plugin.host.binding

import com.music.spotui.plugin.api.v1.IConnectPlugin
import com.music.spotui.plugin.api.v1.IDownloadProvider
import com.music.spotui.plugin.api.v1.ILyricsProvider
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin

/**
 * Active bound session for an approved plugin, holding its verified [PluginInfo] and
 * capability-filtered sub-interface binders.
 */
class BoundPluginSession internal constructor(
    val discovered: DiscoveredPlugin,
    val pluginInfo: PluginInfo,
    val initialStatus: PluginStatus,
    val approvedCapabilities: Int,
    internal val handle: ServiceBindingHandle,
    val root: ISpotishitPlugin,
    val mediaSource: IMediaSourcePlugin?,
    val downloadProvider: IDownloadProvider?,
    val lyricsProvider: ILyricsProvider?,
    val connectPlugin: IConnectPlugin?,
    val settingsProvider: IPluginSettingsProvider?,
) {
    /** Returns `true` when [capabilityFlag] is both approved and reported by the bound plugin. */
    fun hasEffectiveCapability(capabilityFlag: Int): Boolean =
        (approvedCapabilities and pluginInfo.capabilities and capabilityFlag) != 0
}

/**
 * Connection lifecycle state exposed per plugin by [PluginBindingManager].
 */
enum class PluginConnectionState {
    /** Not currently bound (default lazy state). */
    IDLE,

    /** Service bind and initialization handshake in progress. */
    BINDING,

    /** Bound, initialized, and ready for IPC calls. */
    CONNECTED,

    /** Handshake failed or timed out; awaiting explicit retry or backoff window. */
    DEGRADED,

    /** Remote process died; scheduled or eligible for backoff reconnect. */
    RECONNECTING,
}
