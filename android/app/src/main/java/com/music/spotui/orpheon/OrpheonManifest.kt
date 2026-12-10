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

import org.json.JSONArray
import org.json.JSONObject

/**
 * One action declared by an Orpheon extension. `why` is the author's reason shown to the user
 * before installing; `hosts` is present for the network action only.
 */
data class OrpheonAction(
    val name: String,
    val why: String,
    val hosts: List<String> = emptyList(),
)

/** One option on an extension's settings page. */
data class OrpheonSetting(
    val key: String,
    val type: String,
    val label: String,
    val description: String = "",
    val default: Any? = null,
    val options: List<String> = emptyList(),
    val section: String? = null,
    val role: String? = null,
    val perNetwork: Boolean = false,
)

/**
 * Parsed `manifest.json` of an Orpheon extension. The package format is documented in the
 * Orpheon project (`docs/extensions/API.md`); this model keeps the fields Spotishit uses.
 */
data class OrpheonManifest(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String,
    val main: String,
    val actions: List<OrpheonAction>,
    val settings: List<OrpheonSetting>,
    val homepage: String?,
    val icon: String?,
    val minAppVersion: String?,
) {

    /** True when the manifest declares [action]. */
    fun hasAction(action: String): Boolean = actions.any { it.name == action }

    /** The declared action, or null. */
    fun action(action: String): OrpheonAction? = actions.firstOrNull { it.name == action }

    /** Hosts the network action allows, in manifest order. */
    val networkHosts: List<String>
        get() = action("network")?.hosts.orEmpty()

    /**
     * True when [host] is covered by the network action. `*` covers every host for HTTPS;
     * `*.example.com` covers the domain and its subdomains; any other entry is an exact name.
     * Plain HTTP is allowed only for an entry that names the host exactly, as in Orpheon.
     */
    fun hostAllowed(host: String, exactOnly: Boolean = false): Boolean {
        val name = host.lowercase()
        if (name.isBlank()) return false
        return networkHosts.any { raw ->
            val entry = raw.lowercase()
            when {
                entry == "*" -> !exactOnly
                entry.startsWith("*.") -> {
                    if (exactOnly) return@any false
                    val domain = entry.removePrefix("*.")
                    name == domain || name.endsWith(".$domain")
                }
                else -> name == entry
            }
        }
    }

    /** The action that unlocks [hook], or null for hooks that need no action. */
    fun actionForHook(hook: String): String? = when (hook) {
        "lyrics" -> "lyrics.provide"
        "lyrics-romanize" -> "lyrics.romanize"
        "audio-source" -> "audio.source"
        "download-source" -> "download.source"
        "trackinfo" -> "trackinfo.provide"
        "home" -> "home.sections"
        "search" -> "search.provide"
        "menu" -> "menu.items"
        "player" -> "player.buttons"
        "page", "message" -> "webview.page"
        else -> null
    }

    companion object {
        private val ID_PATTERN = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")

        /** Parses a manifest, or returns null when a required field is missing or malformed. */
        fun parse(text: String): OrpheonManifest? {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val id = json.optString("id").trim()
            if (!ID_PATTERN.matches(id)) return null
            val name = json.optString("name").trim().ifBlank { id }
            val version = json.optString("version").trim().ifBlank { "1.0.0" }
            val main = json.optString("main", "main.js").trim().ifBlank { "main.js" }
            if (main.contains('/') || main.contains('\\')) return null
            val actions = parseActions(json)
            if (actions.isEmpty()) return null
            return OrpheonManifest(
                id = id,
                name = name.take(40),
                version = version.take(20),
                versionCode = json.optInt("versionCode", 1).coerceAtLeast(1),
                author = json.optString("author").trim().take(60),
                description = json.optString("description").trim().take(500),
                main = main,
                actions = actions,
                settings = parseSettings(json),
                homepage = json.optString("homepage").takeIf { it.isNotBlank() },
                icon = json.optString("icon").takeIf { it.isNotBlank() },
                minAppVersion = json.optString("minAppVersion").takeIf { it.isNotBlank() },
            )
        }

        private fun parseActions(json: JSONObject): List<OrpheonAction> {
            val out = mutableListOf<OrpheonAction>()
            val declared = json.optJSONArray("actions")
            if (declared != null) {
                for (index in 0 until declared.length()) {
                    val item = declared.optJSONObject(index) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isBlank() || out.any { it.name == name }) continue
                    val hosts = mutableListOf<String>()
                    item.optJSONArray("hosts")?.let { array ->
                        for (hostIndex in 0 until array.length()) {
                            val host = array.optString(hostIndex).trim().lowercase()
                            if (host.isNotBlank()) hosts += host
                        }
                    }
                    out += OrpheonAction(name, item.optString("why").trim(), hosts)
                }
            }
            if (out.isNotEmpty()) return out
            // Manifests written before the action catalogue used `provides` and `permissions`.
            val legacy = linkedSetOf<String>()
            json.optJSONArray("provides")?.let { array ->
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotBlank()) legacy += value
                }
            }
            json.optJSONArray("permissions")?.let { array ->
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotBlank()) legacy += value
                }
            }
            for (value in legacy) {
                val action = when (value) {
                    "lyrics" -> "lyrics.provide"
                    "lyrics-romanize" -> "lyrics.romanize"
                    "audio-source" -> "audio.source"
                    "download-source" -> "download.source"
                    "trackinfo" -> "trackinfo.provide"
                    "home" -> "home.sections"
                    "search" -> "search.provide"
                    "menu" -> "menu.items"
                    "player" -> "player.buttons"
                    "page", "webview" -> "webview.page"
                    "network" -> "network"
                    "storage" -> "storage"
                    "notify" -> "notify"
                    "player.read", "playback.events" -> "playback.events"
                    "player.control", "playback.control" -> "playback.control"
                    "settings", "settings.page" -> "settings.page"
                    else -> null
                } ?: continue
                if (out.none { it.name == action }) {
                    out += OrpheonAction(action, "Declared by the extension's manifest")
                }
            }
            return out
        }

        private fun parseSettings(json: JSONObject): List<OrpheonSetting> {
            val array = json.optJSONArray("settings") ?: return emptyList()
            val out = mutableListOf<OrpheonSetting>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val key = item.optString("key").trim()
                if (key.isBlank() || out.any { it.key == key }) continue
                val options = mutableListOf<String>()
                item.optJSONArray("options")?.let { values ->
                    for (optionIndex in 0 until values.length()) {
                        options += values.optString(optionIndex)
                    }
                }
                out += OrpheonSetting(
                    key = key,
                    type = item.optString("type", "text").trim().lowercase(),
                    label = item.optString("label", key).trim(),
                    description = item.optString("description").trim(),
                    default = if (item.has("default")) item.opt("default") else null,
                    options = options,
                    section = item.optString("section").takeIf { it.isNotBlank() },
                    role = item.optString("role").takeIf { it.isNotBlank() },
                    perNetwork = item.optBoolean("perNetwork", false),
                )
            }
            return out
        }
    }
}

/** An installed Orpheon extension: its parsed manifest and the folder holding its files. */
data class OrpheonPackage(
    val manifest: OrpheonManifest,
    val directory: java.io.File,
)
