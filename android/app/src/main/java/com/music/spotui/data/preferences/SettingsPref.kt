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

package com.music.spotui.data.preferences

import android.content.Context
import android.net.ConnectivityManager
import com.metrolist.music.constants.AudioQuality
import com.music.spotui.di.SpotifyWebPlayer

/**
 * Audio quality tiers offered in the playback settings. Each tier selects a format
 * selector ([AudioQuality]) and states whether a lossless source is attempted first.
 */
enum class StreamQuality(
    val label: String,
    val detail: String,
    val audioQuality: AudioQuality,
    val lossless: Boolean,
) {
    LOW("Low", "Data saver — smallest size", AudioQuality.LOW, false),
    NORMAL("Normal", "Balanced for the network", AudioQuality.AUTO, false),
    HIGH("High", "Best compressed quality", AudioQuality.HIGH, false),
    LOSSLESS("Lossless", "FLAC when available, else High", AudioQuality.HIGH, true),
}

/*
 * Preference storage for playback and library settings. The file name (`settings_prefs`)
 * and every key below are part of the stored user data and must not change.
 */
private const val PREF = "settings_prefs"
private const val KEY_WIFI_Q = "stream_quality_wifi"
private const val KEY_CELL_Q = "stream_quality_cellular"
private const val KEY_DL_Q = "download_quality"
private const val KEY_PRELOAD = "preload_enabled"
private const val KEY_CROSSFADE_MS = "crossfade_duration_ms"
private const val KEY_CROSSFADE_DJ = "crossfade_dj_mode"
private const val KEY_WEB_PLAYBACK = "web_playback_enabled"
private const val KEY_SPOTIFY_PLAYBACK_CACHE = "spotify_playback_cache_enabled"
private const val KEY_AUTO_DOWNLOAD_AFTER_PLAY = "auto_download_after_play_enabled"
private const val KEY_LOSSLESS_STREAMING = "lossless_streaming_enabled"
private const val KEY_YOUTUBE_AUDIO = "youtube_audio_enabled"
private const val KEY_VIDEO_FALLBACK = "video_fallback_enabled"
private const val KEY_LIBRARY_GRID = "library_grid_view"
private const val KEY_LIBRARY_SORT = "library_sort_order"
private const val KEY_LIBRARY_CUSTOM_ORDER = "library_custom_order"
private const val KEY_LIBRARY_PLAYLIST_FILTER = "library_playlist_filter_active"
private const val KEY_YT_COOKIE = "youtube_cookie"

/** Shortest crossfade overlap; zero disables crossfade. */
const val CROSSFADE_MIN_MS = 0

/** Longest crossfade overlap accepted by the setting and by the web player. */
const val CROSSFADE_MAX_MS = 12000

/** Overlap offered by the settings UI when the user first enables crossfade. */
const val CROSSFADE_DEFAULT_MS = 6000

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

private fun readQ(c: Context, key: String, def: StreamQuality): StreamQuality = runCatching {
    StreamQuality.valueOf(prefs(c).getString(key, def.name)!!)
}.getOrDefault(def)

private fun writeQ(c: Context, key: String, q: StreamQuality) {
    prefs(c).edit().putString(key, q.name).apply()
}

fun getWifiQuality(c: Context): StreamQuality = readQ(c, KEY_WIFI_Q, StreamQuality.HIGH)

fun setWifiQuality(c: Context, q: StreamQuality) = writeQ(c, KEY_WIFI_Q, q)

fun getCellularQuality(c: Context): StreamQuality = readQ(c, KEY_CELL_Q, StreamQuality.HIGH)

fun setCellularQuality(c: Context, q: StreamQuality) = writeQ(c, KEY_CELL_Q, q)

fun getDownloadQuality(c: Context): StreamQuality = readQ(c, KEY_DL_Q, StreamQuality.LOSSLESS)

fun setDownloadQuality(c: Context, q: StreamQuality) = writeQ(c, KEY_DL_Q, q)

/** Library layout: false = rows (default), true = three-column grid. */
fun isLibraryGridView(c: Context): Boolean = prefs(c).getBoolean(KEY_LIBRARY_GRID, false)

fun setLibraryGridView(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_LIBRARY_GRID, v).apply()

/** Library sort order token; `RECENTS` until the user picks another order. */
fun getLibrarySortOrder(c: Context): String = prefs(c).getString(KEY_LIBRARY_SORT, "RECENTS") ?: "RECENTS"

fun setLibrarySortOrder(c: Context, value: String) =
    prefs(c).edit().putString(KEY_LIBRARY_SORT, value).apply()

/** Stable item keys in the listener's saved custom Library order. */
fun getLibraryCustomOrder(c: Context): List<String> =
    prefs(c).getString(KEY_LIBRARY_CUSTOM_ORDER, "").orEmpty().lineSequence()
        .filter(String::isNotBlank).distinct().toList()

/** Saves a custom order, or restores Recents when the order is cleared. */
fun setLibraryCustomOrder(c: Context, order: List<String>) {
    val edit = prefs(c).edit()
    if (order.isEmpty()) {
        edit.remove(KEY_LIBRARY_CUSTOM_ORDER).putString(KEY_LIBRARY_SORT, "RECENTS")
    } else {
        edit.putString(KEY_LIBRARY_CUSTOM_ORDER, order.joinToString("\n"))
            .putString(KEY_LIBRARY_SORT, "CUSTOM")
    }
    edit.apply()
}

/** Whether the library shows only playlists. */
fun isLibraryPlaylistFilterActive(c: Context): Boolean =
    prefs(c).getBoolean(KEY_LIBRARY_PLAYLIST_FILTER, false)

fun setLibraryPlaylistFilterActive(c: Context, active: Boolean) =
    prefs(c).edit().putBoolean(KEY_LIBRARY_PLAYLIST_FILTER, active).apply()

fun isPreloadEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_PRELOAD, true)

fun setPreloadEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_PRELOAD, v).apply()

/**
 * YouTube account cookie captured by the in-app sign-in page. The InnerTube client uses it
 * for videos that require a signed-in viewer; empty when the user has not signed in.
 */
fun getYoutubeCookie(c: Context): String = prefs(c).getString(KEY_YT_COOKIE, "") ?: ""

fun setYoutubeCookie(c: Context, v: String) = prefs(c).edit().putString(KEY_YT_COOKIE, v).apply()

fun isYoutubeLoggedIn(c: Context): Boolean = getYoutubeCookie(c).contains("SAPISID")

/** Playback through the web player instead of the native pipeline. Defaults to on. */
fun isWebPlaybackEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_WEB_PLAYBACK, true)

fun setWebPlaybackEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_WEB_PLAYBACK, v).apply()

/** Reuse the media cache of the protected playback path. Defaults to on. */
fun isSpotifyPlaybackCacheEnabled(c: Context): Boolean =
    prefs(c).getBoolean(KEY_SPOTIFY_PLAYBACK_CACHE, true)

fun setSpotifyPlaybackCacheEnabled(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_SPOTIFY_PLAYBACK_CACHE, v).apply()

/** Save a track once it has been played. Defaults to off. */
fun isAutoDownloadAfterPlayEnabled(c: Context): Boolean =
    prefs(c).getBoolean(KEY_AUTO_DOWNLOAD_AFTER_PLAY, false)

fun setAutoDownloadAfterPlayEnabled(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_AUTO_DOWNLOAD_AFTER_PLAY, v).apply()

/** Prefer lossless sources for streaming. Defaults to off. */
fun isLosslessStreamingEnabled(c: Context): Boolean =
    prefs(c).getBoolean(KEY_LOSSLESS_STREAMING, false)

fun setLosslessStreamingEnabled(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_LOSSLESS_STREAMING, v).apply()

/** Include YouTube as an audio source. Defaults to off. */
fun isYoutubeAudioEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_YOUTUBE_AUDIO, false)

fun setYoutubeAudioEnabled(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_YOUTUBE_AUDIO, v).apply()

fun isVideoFallbackEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_VIDEO_FALLBACK, true)

fun setVideoFallbackEnabled(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_VIDEO_FALLBACK, v).apply()

/**
 * Crossfade overlap in milliseconds (0 = off). When positive, the end of each track is
 * blended into the start of the next over this window.
 */
fun getCrossfadeMs(c: Context): Int = prefs(c).getInt(KEY_CROSSFADE_MS, 0)

/**
 * Stores the overlap, clamped to [CROSSFADE_MIN_MS]..[CROSSFADE_MAX_MS]. The web player
 * receives the requested value unchanged.
 */
fun setCrossfadeMs(c: Context, ms: Int) {
    prefs(c).edit().putInt(KEY_CROSSFADE_MS, ms.coerceIn(CROSSFADE_MIN_MS, CROSSFADE_MAX_MS)).apply()
    SpotifyWebPlayer.setCrossfadeDurationMs(ms)
}

fun isCrossfadeEnabled(c: Context): Boolean = getCrossfadeMs(c) > 0

/** DJ-style mixing: low-pass the outgoing track and high-pass the incoming one during the blend. */
fun isCrossfadeDjMode(c: Context): Boolean = prefs(c).getBoolean(KEY_CROSSFADE_DJ, false)

fun setCrossfadeDjMode(c: Context, v: Boolean) =
    prefs(c).edit().putBoolean(KEY_CROSSFADE_DJ, v).apply()

/**
 * The quality to use on the active network: the cellular setting on a metered connection
 * (mobile data or a metered hotspot), the Wi-Fi setting otherwise.
 */
fun currentStreamingQuality(c: Context): StreamQuality {
    val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    return if (cm.isActiveNetworkMetered) getCellularQuality(c) else getWifiQuality(c)
}
