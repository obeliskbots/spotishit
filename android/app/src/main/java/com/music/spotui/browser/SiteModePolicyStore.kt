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

package com.music.spotui.browser

import android.content.Context
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores the global, per-origin and per-session page modes.
 *
 * Persistent values live in the `spotui_site_modes` preferences. Origins set
 * during an incognito session stay in memory and are discarded with it.
 */
internal class SiteModePolicyStore private constructor(
    private val persistence: Persistence,
) {
    private val incognitoOverrides = ConcurrentHashMap<String, SiteMode>()

    /** Mode used when neither the tab nor the origin has an override. */
    var globalDefault: SiteMode
        get() = persistence.getString(KEY_GLOBAL_MODE)
            ?.let(::toSiteModeOrNull)
            ?: SiteMode.MOBILE
        set(value) {
            persistence.putString(KEY_GLOBAL_MODE, value.name)
        }

    /** Requested desktop-plus viewport, clamped to the supported range. */
    var desktopPlusWidthCssPx: Int
        get() = (persistence.getInt(KEY_DESKTOP_PLUS_WIDTH)
            ?: DesktopPlusPolicy.DEFAULT_WIDTH_CSS_PX)
            .coerceIn(DesktopPlusPolicy.MIN_WIDTH_CSS_PX, DesktopPlusPolicy.MAX_WIDTH_CSS_PX)
        set(value) {
            persistence.putInt(
                KEY_DESKTOP_PLUS_WIDTH,
                value.coerceIn(
                    DesktopPlusPolicy.MIN_WIDTH_CSS_PX,
                    DesktopPlusPolicy.MAX_WIDTH_CSS_PX,
                ),
            )
        }

    /**
     * Stores [mode] for [urlOrOrigin], or removes the override for
     * [SiteMode.INHERIT]. Returns false when the address has no usable origin.
     */
    fun setPerSiteMode(urlOrOrigin: String, mode: SiteMode, incognito: Boolean): Boolean {
        val origin = canonicalOrigin(urlOrOrigin) ?: return false
        if (incognito) {
            if (mode == SiteMode.INHERIT) {
                incognitoOverrides.remove(origin)
            } else {
                incognitoOverrides[origin] = mode
            }
            return true
        }
        val key = siteKey(origin)
        if (mode == SiteMode.INHERIT) {
            persistence.remove(key)
        } else {
            persistence.putString(key, mode.name)
        }
        return true
    }

    /** Returns the mode stored for [urlOrOrigin], or [SiteMode.INHERIT]. */
    fun getPerSiteMode(urlOrOrigin: String, incognito: Boolean): SiteMode {
        val origin = canonicalOrigin(urlOrOrigin) ?: return SiteMode.INHERIT
        if (incognito) {
            return incognitoOverrides[origin] ?: SiteMode.INHERIT
        }
        return persistence.getString(siteKey(origin))
            ?.let(::toSiteModeOrNull)
            ?: SiteMode.INHERIT
    }

    /** Resolves the page mode and width for [urlOrOrigin]. */
    fun resolve(
        urlOrOrigin: String,
        incognito: Boolean,
        managedTabMode: SiteMode = SiteMode.INHERIT,
    ): DesktopPlusPolicy = DesktopPlusPolicy(
        mode = SiteModePolicyResolver.resolve(
            managedTabMode = managedTabMode,
            perSiteMode = getPerSiteMode(urlOrOrigin, incognito),
            globalMode = globalDefault,
        ),
        widthCssPx = desktopPlusWidthCssPx,
    )

    /** Drops the page modes that were set during the incognito session. */
    fun clearIncognitoSession() {
        incognitoOverrides.clear()
    }

    /** Storage used by the policy store. */
    interface Persistence {
        /** Returns the stored string, or null. */
        fun getString(key: String): String?

        /** Stores a string. */
        fun putString(key: String, value: String)

        /** Returns the stored integer, or null. */
        fun getInt(key: String): Int?

        /** Stores an integer. */
        fun putInt(key: String, value: Int)

        /** Removes a stored value. */
        fun remove(key: String)
    }

    companion object {
        private const val PREFERENCES_NAME = "spotui_site_modes"
        private const val KEY_GLOBAL_MODE = "global_mode"
        private const val KEY_DESKTOP_PLUS_WIDTH = "desktop_plus_width_css_px"
        private const val SITE_PREFIX = "site_mode:"

        /** Creates a store backed by the application preferences. */
        fun from(context: Context): SiteModePolicyStore {
            val preferences = context.applicationContext
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            return SiteModePolicyStore(object : Persistence {
                override fun getString(key: String): String? =
                    preferences.getString(key, null)

                override fun putString(key: String, value: String) {
                    preferences.edit().putString(key, value).apply()
                }

                override fun getInt(key: String): Int? =
                    if (preferences.contains(key)) {
                        preferences.getInt(key, DesktopPlusPolicy.DEFAULT_WIDTH_CSS_PX)
                    } else {
                        null
                    }

                override fun putInt(key: String, value: Int) {
                    preferences.edit().putInt(key, value).apply()
                }

                override fun remove(key: String) {
                    preferences.edit().remove(key).apply()
                }
            })
        }

        /** Creates a store over caller-supplied storage. */
        fun forTesting(persistence: Persistence): SiteModePolicyStore =
            SiteModePolicyStore(persistence)

        /**
         * Returns `scheme://host[:port]` for an HTTP or HTTPS address, or null
         * when the address has no usable origin.
         */
        fun canonicalOrigin(urlOrOrigin: String): String? = runCatching {
            val uri = URI(urlOrOrigin.trim())
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host?.lowercase(Locale.ROOT)
            if ((scheme != "http" && scheme != "https") || host.isNullOrBlank()) {
                return@runCatching null
            }
            val port = uri.port.takeIf { candidate ->
                candidate >= 0 &&
                    !(scheme == "http" && candidate == 80) &&
                    !(scheme == "https" && candidate == 443)
            }
            buildString {
                append(scheme)
                append("://")
                append(host)
                if (port != null) {
                    append(':')
                    append(port)
                }
            }
        }.getOrNull()

        private fun siteKey(origin: String): String = SITE_PREFIX + origin

        private fun toSiteModeOrNull(value: String): SiteMode? =
            SiteMode.entries.firstOrNull { it.name == value }
    }
}
