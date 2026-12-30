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
package com.music.spotui.orpheon

import android.content.Context

/**
 * Enablement and settings values for installed Orpheon extensions.
 *
 * Values are stored per extension id and setting key in a private preference file. Secret
 * settings (an addon URL or an account token, for example) are kept there as plain strings and
 * are never written to logs or sent anywhere by the host.
 */
class OrpheonSettingsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("orpheon_extensions", Context.MODE_PRIVATE)

    /** True unless the user turned the extension off. */
    fun isEnabled(id: String): Boolean = prefs.getBoolean(key(id, "enabled"), true)

    fun setEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean(key(id, "enabled"), enabled).apply()
    }

    /** The stored value of [setting] for [id], or its declared default. */
    fun valueFor(id: String, setting: OrpheonSetting): Any? = when (setting.type) {
        "toggle" -> prefs.getBoolean(key(id, setting.key), setting.default as? Boolean ?: false)
        "number" -> {
            val stored = prefs.getString(key(id, setting.key), null)
            val number = stored?.toDoubleOrNull() ?: (setting.default as? Number)?.toDouble()
            number ?: 0
        }
        else -> prefs.getString(key(id, setting.key), null) ?: (setting.default as? String) ?: ""
    }

    fun setValue(id: String, setting: OrpheonSetting, value: Any?) {
        val editor = prefs.edit()
        when (setting.type) {
            "toggle" -> editor.putBoolean(key(id, setting.key), value as? Boolean ?: false)
            "number" -> editor.putString(key(id, setting.key), (value as? Number)?.toString() ?: "0")
            else -> editor.putString(key(id, setting.key), value?.toString() ?: "")
        }
        editor.apply()
    }

    /** True when every secret setting the extension declares has a value. */
    fun configured(id: String, manifest: OrpheonManifest): Boolean =
        manifest.settings.filter { it.type == "secret" }.all { setting ->
            (valueFor(id, setting) as? String).orEmpty().isNotBlank()
        }

    /** Removes everything stored for the extension, its saved keys included. */
    fun clear(id: String) {
        val prefix = key(id, "")
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun key(id: String, name: String): String = "$id:$name"
}
