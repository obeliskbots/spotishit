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

package com.music.spotui.tvsync

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import com.music.spotui.BuildConfig

/**
 * Determines whether the running build or device should present the Android TV interface.
 *
 * The dedicated `tv` product flavor always enables TV mode so it works reliably on smart TVs,
 * Fire TV devices, and generic AOSP TV boxes even when `FEATURE_LEANBACK` is omitted. The
 * `mobile` flavor also activates TV mode automatically if installed on a television device.
 */
object TvMode {

    /** True when the TV interface should be used. */
    @JvmStatic
    fun isTv(context: Context): Boolean {
        if (BuildConfig.IS_TV) return true
        return isTelevisionDevice(context)
    }

    /** True when Android reports a television UI mode or Leanback system feature. */
    @JvmStatic
    fun isTelevisionDevice(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        val pm = context.packageManager
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            pm.hasSystemFeature("amazon.hardware.fire_tv")
    }

    /**
     * Human-readable name for the local device shown during phone-to-TV pairing. The name the
     * user gave the device in Android settings is used when there is one; otherwise the maker and
     * model, with build-system model codes (emulators) replaced by a plain "Android TV" or
     * "Android phone".
     */
    @JvmStatic
    @JvmOverloads
    fun deviceName(context: Context? = null): String {
        val userName = context?.let {
            runCatching { android.provider.Settings.Global.getString(it.contentResolver, "device_name") }.getOrNull()
        }?.trim().orEmpty()
        if (userName.isNotEmpty() && !isBuildCode(userName)) return userName.take(40)
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val combined = when {
            model.isEmpty() || isBuildCode(model) -> genericName()
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
        return combined.replaceFirstChar { it.uppercaseChar() }.take(40)
    }

    /**
     * A stored device name as it should be shown: names recorded by older builds that carry a
     * build-system model code (for example "Google sdk_google_atv64_x86_64") read "Android TV".
     */
    @JvmStatic
    fun friendlyName(raw: String?, television: Boolean = true): String {
        val name = raw?.trim().orEmpty()
        if (name.isEmpty()) return if (television) "Spotishit TV" else "Phone"
        val words = name.split(' ')
        return if (words.any { isBuildCode(it) }) (if (television) "Android TV" else "Android phone") else name
    }

    private fun isBuildCode(value: String): Boolean {
        val lower = value.lowercase(java.util.Locale.ROOT)
        return lower.startsWith("sdk_") || lower.startsWith("gphone") || lower.contains("_x86") ||
            lower.contains("_arm64") || lower.contains("emulator")
    }

    private fun genericName(): String = if (BuildConfig.IS_TV) "Android TV" else "Android phone"
}
