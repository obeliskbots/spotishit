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
package com.music.spotui.plugin.host.bundle

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Declarative Home card or link declared inside a manifest `ui.blocks.home` array.
 */
data class BundleUiHomeCard(
    val type: String,
    val title: String,
    val subtitle: String = "",
    val image: String? = null,
    val openUri: String? = null,
)

/**
 * Declarative UI look rules declared under `"ui"` in a `.sxt` bundle manifest.
 * Applied strictly by the host shell without executing extension code.
 */
data class BundleUiStyle(
    val accentHex: String? = null,
    val backgroundHex: String? = null,
    val surfaceHex: String? = null,
    val hide: List<String> = emptyList(),
    val navOrder: List<String> = emptyList(),
    val textScale: Float? = null,
    val homeCards: List<BundleUiHomeCard> = emptyList(),
) {
    /** Validates color syntax, tab permutation, hide limits, text scale bounds, and card URIs. */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (accentHex == null && backgroundHex == null && surfaceHex == null &&
            hide.isEmpty() && navOrder.isEmpty() && textScale == null && homeCards.isEmpty()
        ) {
            errors += "ui declares no visual changes"
        }
        checkHex("accent", accentHex)?.let { errors += it }
        checkHex("background", backgroundHex)?.let { errors += it }
        checkHex("surface", surfaceHex)?.let { errors += it }
        if (hide.size > 20) {
            errors += "ui.hide accepts at most 20 parts"
        }
        if (navOrder.isNotEmpty()) {
            val expected = setOf("home", "search", "library")
            if (navOrder.size != 3 || navOrder.toSet() != expected) {
                errors += "ui.order.nav must contain each of home, search, library once"
            }
        }
        if (textScale != null && (textScale < MIN_TEXT_SCALE || textScale > MAX_TEXT_SCALE)) {
            errors += "ui.styles.text.scale must be between $MIN_TEXT_SCALE and $MAX_TEXT_SCALE"
        }
        for (card in homeCards) {
            if (card.title.isBlank()) {
                errors += "ui.blocks.home card missing title"
            }
            val open = card.openUri
            if (!open.isNullOrBlank() && !SAFE_OPEN_URI.matches(open)) {
                errors += "ui.blocks.home unsafe open URI '$open'"
            }
        }
        return errors
    }

    fun toJson(): JSONObject = JSONObject().apply {
        val colors = JSONObject().apply {
            accentHex?.let { put("accent", it) }
            backgroundHex?.let { put("background", it) }
            surfaceHex?.let { put("surface", it) }
        }
        if (colors.length() > 0) put("colors", colors)
        if (hide.isNotEmpty()) put("hide", JSONArray(hide))
        if (navOrder.isNotEmpty()) put("order", JSONObject().put("nav", JSONArray(navOrder)))
        if (textScale != null) put("styles", JSONObject().put("text", JSONObject().put("scale", textScale.toDouble())))
        if (homeCards.isNotEmpty()) {
            val arr = JSONArray()
            for (card in homeCards) {
                arr.put(
                    JSONObject().apply {
                        put("type", card.type)
                        put("title", card.title)
                        if (card.subtitle.isNotBlank()) put("subtitle", card.subtitle)
                        if (!card.image.isNullOrBlank()) put("image", card.image)
                        if (!card.openUri.isNullOrBlank()) put("open", card.openUri)
                    },
                )
            }
            put("blocks", JSONObject().put("home", arr))
        }
    }

    companion object {
        const val MIN_TEXT_SCALE: Float = 0.85f
        const val MAX_TEXT_SCALE: Float = 1.30f
        const val MAX_BACKGROUND_LUMINANCE: Double = 0.20
        private val HEX_REGEX = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")
        private val SAFE_OPEN_URI = Regex("^spotify:(track|album|playlist|artist):[A-Za-z0-9]{1,40}$")

        fun parseArgb(hex: String?): Int? {
            if (hex == null || !HEX_REGEX.matches(hex.trim())) return null
            val clean = hex.trim().substring(1)
            val value = clean.toLong(16)
            return if (clean.length == 6) (value or 0xFF000000L).toInt() else value.toInt()
        }

        fun relativeLuminance(argb: Int): Double {
            fun ch(shift: Int): Double {
                val c = ((argb ushr shift) and 0xFF) / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
        }

        private fun checkHex(field: String, raw: String?): String? {
            if (raw == null) return null
            return if (parseArgb(raw) == null) "ui.colors.$field invalid color '$raw'" else null
        }

        fun parse(obj: JSONObject?): BundleUiStyle? {
            if (obj == null) return null
            val colors = obj.optJSONObject("colors")
            val accent = colors?.optString("accent")?.trim()?.takeIf { it.isNotEmpty() }
            val background = colors?.optString("background")?.trim()?.takeIf { it.isNotEmpty() }
            val surface = colors?.optString("surface")?.trim()?.takeIf { it.isNotEmpty() }

            val hideArr = obj.optJSONArray("hide")
            val hide = mutableListOf<String>()
            if (hideArr != null) {
                for (i in 0 until hideArr.length()) {
                    val token = hideArr.optString(i).trim().lowercase(Locale.ROOT)
                    if (token.isNotEmpty()) hide += token
                }
            }

            val navArr = obj.optJSONObject("order")?.optJSONArray("nav")
            val navOrder = mutableListOf<String>()
            if (navArr != null) {
                for (i in 0 until navArr.length()) {
                    val tab = navArr.optString(i).trim().lowercase(Locale.ROOT)
                    if (tab.isNotEmpty()) navOrder += tab
                }
            }

            val textObj = obj.optJSONObject("styles")?.optJSONObject("text")
            val scale = if (textObj != null && textObj.has("scale")) {
                textObj.optDouble("scale", Double.NaN).takeIf { !it.isNaN() }?.toFloat()
            } else {
                null
            }

            val homeArr = obj.optJSONObject("blocks")?.optJSONArray("home")
            val homeCards = mutableListOf<BundleUiHomeCard>()
            if (homeArr != null) {
                for (i in 0 until homeArr.length()) {
                    val item = homeArr.optJSONObject(i) ?: continue
                    homeCards += BundleUiHomeCard(
                        type = item.optString("type", "card").trim().lowercase(Locale.ROOT),
                        title = item.optString("title").trim(),
                        subtitle = item.optString("subtitle").trim(),
                        image = item.optString("image").trim().takeIf { it.isNotEmpty() },
                        openUri = item.optString("open").trim().takeIf { it.isNotEmpty() },
                    )
                }
            }

            return BundleUiStyle(
                accentHex = accent,
                backgroundHex = background,
                surfaceHex = surface,
                hide = hide,
                navOrder = navOrder,
                textScale = scale,
                homeCards = homeCards,
            )
        }
    }
}

/**
 * Declarative block-surface metadata declared under `"blocks"` in a manifest.
 */
data class BundleBlocksSpec(
    val homeSectionTitle: String? = null,
    val songMenuLabel: String? = null,
    val trackInfoLabel: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        homeSectionTitle?.let { put("homeSectionTitle", it) }
        songMenuLabel?.let { put("songMenuLabel", it) }
        trackInfoLabel?.let { put("trackInfoLabel", it) }
    }

    companion object {
        fun parse(obj: JSONObject?): BundleBlocksSpec? {
            if (obj == null) return null
            val homeTitle = obj.optString("homeSectionTitle").trim().takeIf { it.isNotEmpty() }
            val menuLabel = obj.optString("songMenuLabel").trim().takeIf { it.isNotEmpty() }
            val trackInfo = obj.optString("trackInfoLabel").trim().takeIf { it.isNotEmpty() }
            if (homeTitle == null && menuLabel == null && trackInfo == null) return null
            return BundleBlocksSpec(
                homeSectionTitle = homeTitle,
                songMenuLabel = menuLabel,
                trackInfoLabel = trackInfo,
            )
        }
    }
}
