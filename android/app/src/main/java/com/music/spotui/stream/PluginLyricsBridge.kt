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
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.dispatch.ResolvedLyrics
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bridges Spotishit's [LyricsProviders] / `SpicyData` loader to enabled `CAP_LYRICS` plugins
 * via [PluginHost.dispatcher.fetchLyrics], then to Orpheon extensions with `lyrics.provide`.
 */
object PluginLyricsBridge {

    private const val LYRICS_TIMEOUT_MS = 8_000L

    @JvmStatic
    fun hasEnabledLyricsProvider(): Boolean {
        if (com.music.spotui.orpheon.OrpheonLyrics.hasProvider()) return true
        val host = SpotishitPlugins.host ?: return false
        return host.registry.getOrderedProviders(
            capability = ProviderCapability.LYRICS,
        ).isNotEmpty()
    }

    /**
     * Adds the Latin-script reading from a romanizing Orpheon extension to [data]; returns the
     * changed copy, or null when there is none.
     */
    @JvmStatic
    fun romanize(data: JSONObject?, spotifyTrackId: String?, title: String?, artist: String?, album: String?, durationMs: Long): JSONObject? =
        if (com.music.spotui.orpheon.OrpheonLyrics.hasRomanizer()) {
            runCatching { com.music.spotui.orpheon.OrpheonLyrics.romanize(data, spotifyTrackId, title, artist, album, durationMs) }.getOrNull()
        } else {
            null
        }

    @JvmStatic
    fun fetchLyricsJson(
        spotifyTrackId: String?,
        title: String?,
        artist: String?,
        album: String?,
        durationMs: Long,
    ): JSONObject? = fetchLyricsJson(spotifyTrackId, title, artist, album, durationMs, true, null)

    /**
     * Asks the enabled lyrics providers for the track and returns the first answer as lyrics JSON,
     * or null. With [startExtensions] false an extension is asked only while its process is
     * already running, and the ids of the extensions left out are added to [omitted]. The calling
     * thread waits up to [LYRICS_TIMEOUT_MS]; the host ends each call into an extension at its
     * own lyrics deadline.
     */
    @JvmStatic
    fun fetchLyricsJson(
        spotifyTrackId: String?,
        title: String?,
        artist: String?,
        album: String?,
        durationMs: Long,
        startExtensions: Boolean,
        omitted: MutableList<String>?,
    ): JSONObject? {
        val host = SpotishitPlugins.host
        val providers = host?.registry?.getOrderedProviders(capability = ProviderCapability.LYRICS).orEmpty()
        if (host != null && providers.isNotEmpty()) {
            fetchWith(host.dispatcher, spotifyTrackId, title, artist, album, durationMs, startExtensions, omitted)
                ?.let { return it }
        }
        // Orpheon extensions run inside the app, so they are asked in the background too.
        return runCatching {
            com.music.spotui.orpheon.OrpheonLyrics.fetch(spotifyTrackId, title, artist, album, durationMs)
        }.getOrNull()
    }

    /** [fetchLyricsJson] with the dispatcher and the wait passed in, so tests can use their own. */
    internal fun fetchWith(
        dispatcher: PluginDispatcher,
        spotifyTrackId: String?,
        title: String?,
        artist: String?,
        album: String?,
        durationMs: Long,
        startExtensions: Boolean,
        omitted: MutableList<String>?,
        timeoutMs: Long = LYRICS_TIMEOUT_MS,
    ): JSONObject? {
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

        // Each answer is converted as it arrives; one that cannot be read lets the dispatcher ask
        // the next provider instead of ending the step.
        var converted: JSONObject? = null
        val resolved = runCatching {
            runBlocking {
                withTimeoutOrNull(timeoutMs) {
                    dispatcher.fetchLyrics(query, startStopped = startExtensions, omitted = omitted) { payload ->
                        converted = convert(payload)
                        converted != null
                    }
                }
            }
        }.getOrNull() ?: return null

        return if (resolved is PluginHostResult.Success) converted else null
    }

    /** The lyrics of one provider answer as Spotishit lyrics JSON, or null when they cannot be read. */
    private fun convert(payload: ResolvedLyrics): JSONObject? {
        val content = payload.resolvedContent?.takeIf { it.isNotBlank() } ?: return null
        val label = payload.result.providerLabel?.takeIf { it.isNotBlank() } ?: payload.providerId
        return convertContentToJson(
            content = content,
            format = payload.result.format,
            syncType = payload.result.syncType,
            providerLabel = label,
        )?.put(LyricsSwitches.EXTENSION, payload.providerId)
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
