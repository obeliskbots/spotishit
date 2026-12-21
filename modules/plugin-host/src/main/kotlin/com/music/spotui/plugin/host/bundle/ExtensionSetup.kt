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
 * What the listener has to do outside Spotishit before an extension can serve audio, declared by
 * the extension (manifest or catalog key `setup`), for example creating an account with the
 * service or requesting an API key.
 *
 * ```json
 * "setup": {
 *   "kind": "apiKey",
 *   "summary": "Needs an API key",
 *   "steps": ["Open @example_bot on Telegram", "Send /newkey", "Paste the key in this extension's settings"],
 *   "url": "https://t.me/example_bot",
 *   "urlLabel": "Open @example_bot",
 *   "readyKey": "api_key"
 * }
 * ```
 *
 * The host shows the summary and steps on the extension's page and when the listener turns on a
 * quality that depends on the extension. The extension still reports whether it is ready through
 * `PluginStatus.authenticated`; [readyKey] lets the host tell without starting the extension.
 */
data class ExtensionSetup(
    val kind: Kind,
    /** One short line, for example "Needs an API key". */
    val summary: String,
    /** Short steps in the order the listener follows them. */
    val steps: List<String> = emptyList(),
    /** HTTPS page where the account or key is obtained. */
    val url: String? = null,
    /** Label of the button that opens [url]. */
    val urlLabel: String? = null,
    /**
     * Key in the extension's own storage whose non-blank value means the setup is done (for
     * example the saved API key or session). Null when only the extension's status can tell.
     */
    val readyKey: String? = null,
) {
    /** What kind of setup is needed. */
    enum class Kind(val token: String) {
        /** An account with the service, signed in from the extension's page. */
        ACCOUNT("account"),
        /** A key or token the listener requests and pastes into the extension's settings. */
        API_KEY("apiKey"),
        /** Anything else the steps describe. */
        OTHER("other");

        companion object {
            fun fromToken(raw: String?): Kind? {
                val token = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
                return entries.firstOrNull { it.token.lowercase(Locale.ROOT) == token }
                    ?: if (token == "api_key" || token == "key") API_KEY else null
            }
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind.token)
        put("summary", summary)
        if (steps.isNotEmpty()) put("steps", JSONArray(steps))
        url?.let { put("url", it) }
        urlLabel?.let { put("urlLabel", it) }
        readyKey?.let { put("readyKey", it) }
    }

    companion object {
        private const val MAX_STEPS = 6
        private const val MAX_TEXT = 200

        /**
         * Reads a `setup` object. Returns null when [obj] is null, the kind is unknown or the
         * summary is empty. A link that is not HTTPS is dropped, and texts are shortened.
         */
        fun parse(obj: JSONObject?): ExtensionSetup? {
            if (obj == null) return null
            val kind = Kind.fromToken(obj.optString("kind")) ?: return null
            val summary = obj.optString("summary").trim().take(MAX_TEXT)
            if (summary.isEmpty()) return null
            val steps = buildList {
                val array: JSONArray? = obj.optJSONArray("steps")
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val step = array.optString(i).trim().take(MAX_TEXT)
                        if (step.isNotEmpty()) add(step)
                        if (size == MAX_STEPS) break
                    }
                }
            }
            val url = obj.optString("url").trim().takeIf { it.startsWith("https://") }
            return ExtensionSetup(
                kind = kind,
                summary = summary,
                steps = steps,
                url = url,
                urlLabel = obj.optString("urlLabel").trim().take(60).takeIf { url != null && it.isNotEmpty() },
                readyKey = obj.optString("readyKey").trim().take(128).takeIf { it.isNotEmpty() },
            )
        }
    }
}
