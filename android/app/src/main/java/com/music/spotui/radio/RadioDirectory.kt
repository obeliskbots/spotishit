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
package com.music.spotui.radio

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.RadioSection
import com.music.spotui.plugin.api.v1.RadioStation
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugins.SpotishitPlugins
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live radio from extensions that declare the "radio" capability (plugin API 1.5).
 *
 * A station plays as a queue entry whose address is `radio:<extension id>/<station id>`.
 * [com.music.spotui.di.SongPlayer] asks the extension for the station's current stream address
 * right before playing it, through [resolve]. Stations the listener played are kept on this
 * device ([recent]) so the Radio page can offer them again without asking the extension.
 */
object RadioDirectory {
    private const val TAG = "SpotishitRadio"
    const val PREFIX = "radio:"
    private const val PREFS = "spotishit_radio"
    private const val KEY_RECENT = "recent"
    private const val RECENT_LIMIT = 12
    private const val ON_AIR_LIMIT = 120

    /** An installed, enabled extension that offers radio. */
    data class Source(val pluginId: String, val name: String)

    /** A remembered station and the extension it came from. */
    data class Remembered(val pluginId: String, val station: RadioStation)

    /** Stations seen in this process, so Now Playing and the queue can name them. */
    private val known = ConcurrentHashMap<String, RadioStation>()

    /** The radio extensions that are enabled and approved for the radio capability. */
    @JvmStatic
    fun sources(): List<Source> {
        val host = SpotishitPlugins.host ?: return emptyList()
        return host.catalog.plugins.value.filter { plugin ->
            (plugin.capabilities and PluginContract.Capability.CAP_RADIO) != 0 &&
                host.trustStore.isPluginEnabled(plugin) &&
                (host.trustStore.approvedCapabilitiesFor(plugin) and PluginContract.Capability.CAP_RADIO) != 0
        }
            // An extension installed both as a bundle and as an app is discovered twice; it is
            // asked once.
            .distinctBy { it.pluginId }
            .map { Source(it.pluginId, it.displayName.ifBlank { it.pluginId }) }
    }

    /** True when at least one radio extension can be asked. */
    @JvmStatic
    fun available(): Boolean = sources().isNotEmpty()

    /** The queue address of [stationId] from [pluginId]. */
    @JvmStatic
    fun queryOf(pluginId: String, stationId: String): String = "$PREFIX$pluginId/$stationId"

    /** True for a radio queue address. */
    @JvmStatic
    fun isRadio(query: String?): Boolean = query?.startsWith(PREFIX) == true

    /** The extension and station id of a radio queue address, or null for anything else. */
    fun parse(query: String?): Pair<String, String>? {
        if (!isRadio(query)) return null
        val rest = query!!.removePrefix(PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash == rest.length - 1) return null
        return rest.substring(0, slash) to rest.substring(slash + 1)
    }

    /** The queue entry for [station]. Its id stays the same for the same station. */
    fun songOf(pluginId: String, station: RadioStation): SongsModel {
        val query = queryOf(pluginId, station.id)
        known[query] = station
        return SongsModel(
            id = query.hashCode() and 0x7fffffff,
            title = station.name.ifBlank { "Radio" },
            album = "Live radio",
            singer = subtitle(station),
            coverUri = station.artworkUrl,
            url = query,
        )
    }

    /**
     * The programme title a station sends with its stream ([raw], the ICY "StreamTitle"), cleaned
     * for display, or null when it names nothing useful: blank, only separators, a web address,
     * or the station's own [stationName].
     */
    fun onAir(raw: String?, stationName: String): String? {
        val text = raw.orEmpty().replace(Regex("\\s+"), " ").trim().trim('-', ' ', '|').trim()
        if (text.isEmpty() || text.contains("://")) return null
        if (text.equals(stationName.trim(), ignoreCase = true)) return null
        return if (text.length > ON_AIR_LIMIT) text.take(ON_AIR_LIMIT - 1).trimEnd() + "…" else text
    }

    /** The line under a station's name: its genres, else its country, else "Live radio". */
    fun subtitle(station: RadioStation): String {
        val detail = station.detail.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString(", ")
        val country = countryName(station.countryCode)
        return when {
            detail.isNotEmpty() && country.isNotEmpty() -> "$country · $detail"
            detail.isNotEmpty() -> detail
            country.isNotEmpty() -> country
            else -> "Live radio"
        }
    }

    /**
     * The quality the station lists, for example "128 kbps", else its codec. Now Playing puts the
     * codec it reads from the stream in front of it, so the codec is named only when no bit rate is
     * listed.
     */
    fun qualityLabel(station: RadioStation): String {
        if (station.bitrateKbps > 0) return "${station.bitrateKbps} kbps"
        return station.codec.trim()
            .takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
            ?.uppercase(Locale.ROOT)
            .orEmpty()
    }

    private fun countryName(code: String): String {
        val value = code.trim()
        if (value.length != 2) return ""
        return runCatching { Locale("", value.uppercase(Locale.ROOT)).displayCountry }.getOrDefault("").takeIf { it != value.uppercase(Locale.ROOT) }.orEmpty()
    }

    /** The hints sent with every directory request: the listener's country, language and a limit. */
    private fun request(limit: Int, tag: String = ""): Bundle = Bundle().apply {
        putString(PluginContract.Radio.EXTRA_COUNTRY, Locale.getDefault().country)
        putString(PluginContract.Radio.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putInt(PluginContract.Radio.EXTRA_LIMIT, limit)
        if (tag.isNotBlank()) putString(PluginContract.Radio.EXTRA_TAG, tag)
    }

    /** The start page of [pluginId], or a failure message. */
    suspend fun home(pluginId: String): Result<List<RadioSection>> {
        val host = SpotishitPlugins.host ?: return Result.failure(IllegalStateException("Extensions are not ready"))
        return when (val result = host.dispatcher.radioHome(pluginId, request(30))) {
            is PluginHostResult.Success -> Result.success(result.value)
            is PluginHostResult.Failure -> Result.failure(IllegalStateException(result.error.toString()))
        }
    }

    /** Stations of [pluginId] matching [query], or carrying [tag] when the query is blank. */
    suspend fun search(pluginId: String, query: String, tag: String = ""): Result<List<RadioStation>> {
        val host = SpotishitPlugins.host ?: return Result.failure(IllegalStateException("Extensions are not ready"))
        return when (val result = host.dispatcher.searchRadio(pluginId, query, request(60, tag))) {
            is PluginHostResult.Success -> Result.success(result.value)
            is PluginHostResult.Failure -> Result.failure(IllegalStateException(result.error.toString()))
        }
    }

    /**
     * The station named by the radio queue address [query] with a current HTTPS stream address,
     * or null when the extension is missing or the station is gone. Remembers the station.
     */
    suspend fun resolve(context: Context, query: String): RadioStation? {
        val (pluginId, stationId) = parse(query) ?: return null
        val host = SpotishitPlugins.host ?: return null
        return when (val result = host.dispatcher.resolveRadioStation(pluginId, stationId)) {
            is PluginHostResult.Success -> {
                val station = result.value
                known[query] = station
                remember(context, pluginId, station)
                station
            }
            is PluginHostResult.Failure -> {
                Log.w(TAG, "station not playable: ${result.error.javaClass.simpleName}")
                null
            }
        }
    }

    /** Stations played on this device, newest first. */
    fun recent(context: Context): List<Remembered> {
        val raw = prefs(context).getString(KEY_RECENT, "[]").orEmpty()
        return decode(raw)
    }

    /** Clears the stations played on this device. */
    fun clearRecent(context: Context) {
        prefs(context).edit().remove(KEY_RECENT).apply()
    }

    /** Removes the station named by the radio queue address [query] from the recently played list. */
    fun forget(context: Context, query: String) {
        val (pluginId, stationId) = parse(query) ?: return
        val before = recent(context)
        val next = before.filterNot { it.pluginId == pluginId && it.station.id == stationId }
        if (next.size != before.size) prefs(context).edit().putString(KEY_RECENT, encode(next)).apply()
    }

    private fun remember(context: Context, pluginId: String, station: RadioStation) {
        val before = recent(context)
        val next = listOf(Remembered(pluginId, station.copy(streamUrl = ""))) +
            before.filterNot { it.pluginId == pluginId && it.station.id == station.id }
        prefs(context).edit().putString(KEY_RECENT, encode(next.take(RECENT_LIMIT))).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Stores remembered stations without their stream addresses, which are asked for again. */
    internal fun encode(items: List<Remembered>): String = JSONArray().apply {
        items.forEach { item ->
            put(
                JSONObject()
                    .put("plugin", item.pluginId)
                    .put("id", item.station.id)
                    .put("name", item.station.name)
                    .put("art", item.station.artworkUrl)
                    .put("detail", item.station.detail)
                    .put("country", item.station.countryCode)
                    .put("codec", item.station.codec)
                    .put("bitrate", item.station.bitrateKbps),
            )
        }
    }.toString()

    internal fun decode(raw: String): List<Remembered> = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val plugin = item.optString("plugin")
            val id = item.optString("id")
            if (plugin.isBlank() || id.isBlank()) return@mapNotNull null
            Remembered(
                plugin,
                RadioStation(
                    id = id,
                    name = item.optString("name"),
                    artworkUrl = item.optString("art"),
                    detail = item.optString("detail"),
                    countryCode = item.optString("country"),
                    codec = item.optString("codec"),
                    bitrateKbps = item.optInt("bitrate"),
                ),
            )
        }
    }.getOrDefault(emptyList())
}
