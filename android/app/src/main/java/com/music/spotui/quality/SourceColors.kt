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
package com.music.spotui.quality

import android.content.Context
import com.music.spotui.extensions.ExtensionListing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.pow

/**
 * The colour of each playback source in Now Playing's quality badge. Spotify, downloaded and
 * cached songs are Spotify green; an extension uses the colour the listener picked on its store
 * page, else its brand colour, else [EXTENSION_DEFAULT].
 *
 * The app shell feeds [updateInstalled] with the store's installed extensions, so a source the
 * player names (an extension's display name) can be matched to its extension.
 */
object SourceColors {
    const val SPOTIFY_GREEN = 0xFF1ED760L
    const val EXTENSION_DEFAULT = 0xFF8AB4FFL
    private const val BUILT_IN_LOSSLESS = 0xFFFFC862L
    private const val WEB_VIEW = 0xFFFF9F1CL
    private const val OTHER = 0xFFB3B3B3L

    /** The colours offered on an extension's store page, after its own default. */
    val PALETTE: List<Long> = listOf(
        SPOTIFY_GREEN, 0xFF2DD4BFL, 0xFF8AB4FFL, 0xFFA78BFAL, 0xFFF472B6L,
        0xFFFF6B6BL, 0xFFFF9F43L, 0xFFFFD43BL, 0xFFFFFFFFL,
    )

    private const val PREFS = "source_colors"

    /** One installed extension as the badge needs it. */
    data class Source(val id: String, val brand: Long?)

    private val chosenNow = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val sourcesNow = MutableStateFlow<Map<String, Source>>(emptyMap())
    @Volatile private var loaded = false

    /** The colours the listener picked, by extension id. */
    val chosen: StateFlow<Map<String, Long>> = chosenNow.asStateFlow()

    /** Installed extensions by lower-case display name. */
    val sources: StateFlow<Map<String, Source>> = sourcesNow.asStateFlow()

    /** Reads the picked colours once. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, 0)
        chosenNow.value = prefs.all.mapNotNull { (key, value) -> (value as? Long)?.let { key to it } }.toMap()
        loaded = true
    }

    /** Stores [color] for extension [id]; null returns it to the extension's default. */
    fun set(context: Context, id: String, color: Long?) {
        load(context)
        val editor = context.applicationContext.getSharedPreferences(PREFS, 0).edit()
        chosenNow.value = if (color == null) {
            editor.remove(id)
            chosenNow.value - id
        } else {
            editor.putLong(id, color)
            chosenNow.value + (id to color)
        }
        editor.apply()
    }

    /** Records the installed extensions, so the badge can match a source name to one. */
    fun updateInstalled(installed: List<ExtensionListing>) {
        val next = installed.associate { it.name.trim().lowercase(Locale.ROOT) to Source(it.id, it.brandColor) }
        if (next != sourcesNow.value) sourcesNow.value = next
    }

    /** The colour an extension has when the listener has not picked one. */
    fun defaultFor(brand: Long?): Long = brand?.let(::readable) ?: EXTENSION_DEFAULT

    /** The colour for extension [id] with brand colour [brand]. */
    fun forExtension(id: String, brand: Long?, chosen: Map<String, Long>): Long = chosen[id] ?: defaultFor(brand)

    /**
     * The colour for the source the player names ([label], as `NbStream.label` gives it), with
     * the picked colours [chosen] and the installed extensions [sources]. A [saved] song has the
     * colour of downloads when its source has none of its own.
     */
    fun forSource(label: String, chosen: Map<String, Long>, sources: Map<String, Source>, saved: Boolean = false): Long {
        val name = label.trim()
        sources[name.lowercase(Locale.ROOT)]?.let { return forExtension(it.id, it.brand, chosen) }
        return when {
            name == "Spotify" || name == "Spotify web" || name == "Firefox" -> SPOTIFY_GREEN
            name == "Downloaded" || name == "Cached" || name == "Local" -> SPOTIFY_GREEN
            name.startsWith("Lossless") -> BUILT_IN_LOSSLESS
            name == "WebView" -> WEB_VIEW
            else -> if (saved) SPOTIFY_GREEN else OTHER
        }
    }

    /**
     * Lightens a dark brand colour until it reads on the dark player background: colours whose
     * relative luminance is under 0.25 are mixed with white.
     */
    internal fun readable(argb: Long): Long {
        val r = (argb shr 16 and 0xFF) / 255.0
        val g = (argb shr 8 and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val luminance = 0.2126 * light(r) + 0.7152 * light(g) + 0.0722 * light(b)
        if (luminance >= 0.25) return argb or 0xFF000000L
        val mix = ((0.25 - luminance) / 0.25 * 0.6).coerceIn(0.0, 0.6)
        fun channel(c: Double) = ((c + (1 - c) * mix) * 255).toInt().coerceIn(0, 255).toLong()
        return 0xFF000000L or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    /** The amount of light that a colour channel of [value] gives off, both from 0 to 1 (sRGB). */
    private fun light(value: Double): Double =
        if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
}
