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

package com.music.spotui.ui.widget

import android.app.WallpaperManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import com.music.spotui.stream.ThemeStore

/** Reads the colours the styles draw from: the cover, the app theme and the wallpaper. */
internal object WidgetColorSources {
    @Volatile
    private var themeLoaded = false

    /** The colours the styles draw from: the cover, the app theme and the wallpaper. */
    fun read(app: Context, prefs: SharedPreferences): ColorSources {
        if (!themeLoaded) {
            runCatching { ThemeStore.init(app) }.onSuccess { themeLoaded = true }
        }
        val defaults = ThemeStore.DEFAULT
        val night = (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        var neutral: Int? = null
        var accent: Int? = null
        var deep: Int? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                neutral = app.getColor(if (night) android.R.color.system_neutral2_800 else android.R.color.system_neutral2_50)
                accent = app.getColor(if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
                deep = app.getColor(if (night) android.R.color.system_accent1_900 else android.R.color.system_accent1_100)
            }
        }
        return ColorSources(
            albumTop = prefs.getInt(WidgetState.KEY_TOP, WidgetRules.DEFAULT_TOP),
            albumBottom = prefs.getInt(WidgetState.KEY_BOTTOM, WidgetRules.DEFAULT_BOTTOM),
            albumAccent = prefs.getInt(WidgetState.KEY_ACCENT, 0).takeIf { it != 0 },
            appSurface = ThemeStore.map(defaults[1]),
            appBackground = ThemeStore.map(defaults[0]),
            appAccent = ThemeStore.map(defaults[6]),
            systemNeutral = neutral,
            systemAccent = accent,
            systemDeep = deep,
            night = night,
            wallpaper = wallpaperColor(app),
        )
    }

    /** The wallpaper's main colour, read at most once a minute; null when it cannot be read, as before Android 8.1. */
    @Volatile
    private var wallpaperRead = 0L

    @Volatile
    private var wallpaperCached: Int? = null

    private fun wallpaperColor(app: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        val now = SystemClock.elapsedRealtime()
        if (wallpaperRead != 0L && now - wallpaperRead < 60_000L) return wallpaperCached
        wallpaperRead = now
        wallpaperCached = runCatching {
            WallpaperManager.getInstance(app).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb()
        }.getOrNull()
        return wallpaperCached
    }
}
