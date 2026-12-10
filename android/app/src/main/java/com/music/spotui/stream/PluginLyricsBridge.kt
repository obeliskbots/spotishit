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

import com.music.spotui.lyrics.TtmlLyrics
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.LyricsQuery
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bridges Spotishit's [LyricsProviders] / `SpicyData` loader to enabled `CAP_LYRICS` plugins
 * via [PluginHost.dispatcher.fetchLyrics].
 */
object PluginLyricsBridge {

    private const val LYRICS_TIMEOUT_MS = 8_000L

    @JvmStatic
    fun hasEnabledLyricsProvider(): Boolean {
        val host = SpotishitPlugins.host ?: return false
        return host.registry.getOrderedProviders(
            capability = ProviderCapability.LYRICS,
        ).isNotEmpty()
    }

    @JvmStatic
    fun fetchLyricsJson(
        spotifyTrackId: String?,
        title: String?,
        artist: String?,
        album: String?,
        durationMs: Long,
    ): JSONObject? {
        val host = SpotishitPlugins.host ?: return null
        val providers = host.registry.getOrderedProviders(capability = ProviderCapability.LYRICS)
        if (providers.isEmpty()) return null
        val cleanId = spotifyTrackId?.trim().orEmpty()
        val uri = if (cleanId.isNotEmpty()) "spotify:track:$cleanId" else title.orEmpty()
        if (uri.isBlank() && title.isNullOrBlank()) return null

        val track = TrackDescriptor(
            spotishitTrackId = uri,
            spotifyTrackId = cleanId.takeIf { it.isNotEmpty() },
            title = title.orEmpty(),
            artists = listOfNotNull(artist?.takeIf { it.isNotBlank() }),
            album = album?.takeIf { it.isNotBlank() },
            durationMs = durationMs.coerceAtLeast(0L),
            uri = cleanId.takeIf { it.isNotEmpty() }?.let { "spotify:track:$it" },
        )
        val query = LyricsQuery(track = track, preferSynced = true)

        val resolved = runCatching {
            runBlocking {
                withTimeoutOrNull(LYRICS_TIMEOUT_MS) {
                    host.dispatcher.fetchLyrics(query)
                }
            }
        }.getOrNull() ?: return null

        if (resolved !is PluginHostResult.Success) return null
        val payload = resolved.value
        val content = payload.resolvedContent?.takeIf { it.isNotBlank() } ?: return null
        val label = payload.result.providerLabel?.takeIf { it.isNotBlank() } ?: payload.providerId

        return convertContentToJson(
            content = content,
            format = payload.result.format,
            syncType = payload.result.syncType,
            providerLabel = label,
        )
    }

    internal fun convertContentToJson(
        content: String,
        format: String?,
        syncType: Int,
        providerLabel: String,
    ): JSONObject? {
        return runCatching {
            val trimmed = content.trim()
            if (trimmed.isEmpty()) return null
            if (format.equals("TTML", ignoreCase = true) || trimmed.startsWith("<")) {
                val data = TtmlLyrics.parse(trimmed).data
                data.put("source", providerLabel)
                    .put("provider", providerLabel)
                    .put("exactMatch", true)
            } else if (syncType >= PluginContract.LyricsSyncType.LINE || format.equals("LRC", ignoreCase = true)) {
                TtmlLyrics.parseLrc(trimmed, providerLabel)?.put("exactMatch", true)
            } else {
                val lines = JSONArray()
                for (rawLine in trimmed.split(Regex("\\r?\\n"))) {
                    val clean = rawLine.trim()
                    if (clean.isNotEmpty()) {
                        lines.put(
                            JSONObject()
                                .put("text", clean)
                                .put("roman", clean)
                                .put("start", -1)
                                .put("end", -1)
                                .put("words", JSONArray()),
                        )
                    }
                }
                if (lines.length() == 0) return null
                JSONObject()
                    .put("mode", "Static")
                    .put("source", providerLabel)
                    .put("provider", providerLabel)
                    .put("exactMatch", false)
                    .put("lines", lines)
            }
        }.getOrNull()
    }
}
