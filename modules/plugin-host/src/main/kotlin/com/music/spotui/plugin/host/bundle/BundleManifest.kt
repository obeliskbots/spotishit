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

import com.music.spotui.plugin.api.PluginContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Parsed representation of `extension.json` inside a `.sxt` sandboxed extension bundle.
 */
data class BundleManifest(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long = 1L,
    val apiVersion: Int,
    val minHostApiVersion: Int = 1,
    val entryClass: String,
    val features: List<String>,
    val capabilities: List<String> = emptyList(),
    val sites: List<String>,
    val signIn: String = PluginContract.SignIn.NONE,
    val signInUrl: String? = null,
    val signInDoneUrlPrefix: String? = null,
    /**
     * True when the extension prepares its sign-in address at runtime and writes it to its own
     * storage under `spotishit.auth.start_url` (for example a short-lived verification challenge).
     */
    val signInRuntimeUrl: Boolean = false,
    /**
     * How the sign-in window hands the sign-in page's result to the extension (manifest
     * `signInCapture`). `turnstile`: the result of the page's verification widget, which the
     * person completes, is sent to the done address as `?token=`. `bridge`: the page hands the
     * full done address to the `SpotiflacGrant` bridge itself, so the host only waits for the
     * result. `storage:<key>`: the value the sign-in page stores under `<key>` in its local
     * storage is sent as `?session=`. `youtube`: the person presses Done on YouTube Music, and
     * the page's identity is stored with the cookies, as JSON under `spotishit.auth.identity`.
     * Null for the default flow.
     */
    val signInCapture: String? = null,
    /** One line the sign-in window shows above the page (manifest `signInHint`). */
    val signInHint: String? = null,
    val author: String = "",
    val description: String = "",
    val tagline: String = "",
    val defaultPriority: Int = 100,
    val supportsWifi: Boolean = true,
    val supportsCellular: Boolean = true,
    val supportedQualities: List<String> = emptyList(),
    val hasStaticSettingsSchema: Boolean = false,
    val hostAccounts: List<String> = emptyList(),
    val category: String? = null,
    val origin: String? = null,
    val uiStyle: BundleUiStyle? = null,
    val declarativeBlocks: BundleBlocksSpec? = null,
    /**
     * API 1.6: the extension may reach servers that the listener adds in Spotishit (for example a
     * home music server), in addition to [sites]. Each added server is kept by [ListenerSites].
     */
    val listenerSites: Boolean = false,
    /**
     * Whether the extension returns lossless audio (manifest `lossless`): true for FLAC, ALAC or
     * WAV sources, false for sources that return compressed audio, null when not declared.
     */
    val lossless: Boolean? = null,
    /**
     * What the listener has to do outside Spotishit before the extension serves audio, such as
     * creating an account or requesting an API key (manifest `setup`); null when nothing is needed.
     */
    val setup: ExtensionSetup? = null,
) {
    /** Computes the [PluginContract.Capability] bitmask declared by this manifest. */
    fun capabilitiesMask(): Int {
        var mask = 0
        if (capabilities.isNotEmpty()) {
            mask = PluginContract.Capability.parseTokens(capabilities.joinToString(","))
        } else {
            for (feature in features) {
                when (feature.lowercase(Locale.ROOT)) {
                    "play" -> mask = mask or
                        PluginContract.Capability.CAP_MEDIA_MATCH or
                        PluginContract.Capability.CAP_MEDIA_STREAM or
                        PluginContract.Capability.CAP_PREFETCH
                    "download" -> mask = mask or PluginContract.Capability.CAP_DOWNLOAD
                    "lyrics" -> mask = mask or PluginContract.Capability.CAP_LYRICS
                    "devices" -> mask = mask or PluginContract.Capability.CAP_CONNECT_DEVICES
                    "radio" -> mask = mask or PluginContract.Capability.CAP_RADIO
                    "library" -> mask = mask or PluginContract.Capability.CAP_LIBRARY
                    "look", "blocks" -> mask = mask or PluginContract.Capability.CAP_SETTINGS_SCHEMA
                }
            }
            mask = mask or PluginContract.Capability.CAP_SETTINGS_SCHEMA
        }
        if (uiStyle != null || declarativeBlocks != null) {
            mask = mask or PluginContract.Capability.CAP_SETTINGS_SCHEMA
        }
        // Sandboxed bundles can never request in-process Dangerous Mode execution.
        mask = mask and PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS.inv()
        return mask
    }

    /** Validates required manifest fields, returning a list of plain error messages (empty when valid). */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (id.isBlank() || !ID_REGEX.matches(id)) {
            errors += "Invalid extension id"
        }
        if (name.isBlank()) {
            errors += "Missing extension name"
        }
        if (version.isBlank()) {
            errors += "Missing extension version"
        } else if (version in RESERVED_VERSIONS) {
            errors += "Invalid extension version '$version'"
        }
        if (apiVersion < 1) {
            errors += "Invalid API version"
        }
        if (entryClass.isBlank() || !CLASS_REGEX.matches(entryClass)) {
            errors += "Invalid extension entry class"
        }
        if (signIn !in VALID_SIGN_IN_VALUES) {
            errors += "Invalid signIn value '$signIn'"
        }
        if (signInUrl != null && !signInUrl.startsWith("https://")) {
            errors += "signInUrl must use HTTPS"
        }
        if (capabilitiesMask() == 0) {
            errors += "Extension declares no capabilities or features"
        }
        for (site in sites) {
            if (SitePolicy.normalizeHost(site) == null) {
                errors += "Invalid site entry '$site'"
            }
        }
        uiStyle?.let { errors += it.validate() }
        return errors
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("version", version)
        put("versionCode", versionCode)
        put("apiVersion", apiVersion)
        put("minHostApiVersion", minHostApiVersion)
        put("entryClass", entryClass)
        put("features", JSONArray(features))
        if (capabilities.isNotEmpty()) put("capabilities", JSONArray(capabilities))
        put("sites", JSONArray(sites))
        put("signIn", signIn)
        if (!signInUrl.isNullOrBlank()) put("signInUrl", signInUrl)
        if (!signInDoneUrlPrefix.isNullOrBlank()) put("signInDoneUrlPrefix", signInDoneUrlPrefix)
        if (signInRuntimeUrl) put("signInRuntimeUrl", true)
        if (!signInCapture.isNullOrBlank()) put("signInCapture", signInCapture)
        if (!signInHint.isNullOrBlank()) put("signInHint", signInHint)
        if (author.isNotBlank()) put("author", author)
        if (description.isNotBlank()) put("description", description)
        if (tagline.isNotBlank()) put("tagline", tagline)
        put("defaultPriority", defaultPriority)
        put("supportsWifi", supportsWifi)
        put("supportsCellular", supportsCellular)
        if (supportedQualities.isNotEmpty()) put("supportedQualities", JSONArray(supportedQualities))
        lossless?.let { put("lossless", it) }
        if (hasStaticSettingsSchema) put("hasStaticSettingsSchema", true)
        if (hostAccounts.isNotEmpty()) put("hostAccounts", JSONArray(hostAccounts))
        if (!category.isNullOrBlank()) put("category", category)
        if (!origin.isNullOrBlank()) put("origin", origin)
        uiStyle?.let { put("ui", it.toJson()) }
        declarativeBlocks?.let { put("blocks", it.toJson()) }
        if (listenerSites) put("listenerSites", true)
        setup?.let { put("setup", it.toJson()) }
    }

    companion object {
        private val ID_REGEX = Regex("^[a-zA-Z0-9._-]{3,128}$")

        /** Each version is unpacked into a folder of that name, so these would replace other files. */
        private val RESERVED_VERSIONS = setOf(".", "..", "data", "current.json", "current.json.tmp")
        private val CLASS_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_.$]*$")
        private val VALID_SIGN_IN_VALUES = setOf(
            PluginContract.SignIn.NONE,
            PluginContract.SignIn.OPTIONAL,
            PluginContract.SignIn.REQUIRED,
        )

        /** Parses [jsonText] into a [BundleManifest], throwing on malformed JSON. */
        fun parse(jsonText: String): BundleManifest {
            val obj = JSONObject(jsonText)
            val signInRaw = obj.optString("signIn", PluginContract.SignIn.NONE)
                .trim()
                .lowercase(Locale.ROOT)
                .ifEmpty { PluginContract.SignIn.NONE }
            return BundleManifest(
                id = obj.optString("id").trim(),
                name = obj.optString("name").trim(),
                version = obj.optString("version").trim(),
                versionCode = obj.optLong("versionCode", 1L),
                apiVersion = obj.optInt("apiVersion", 0),
                minHostApiVersion = obj.optInt("minHostApiVersion", 1),
                entryClass = obj.optString("entryClass").trim(),
                features = readStringList(obj.optJSONArray("features")),
                capabilities = readStringList(obj.optJSONArray("capabilities")),
                sites = readStringList(obj.optJSONArray("sites")).mapNotNull { SitePolicy.normalizeHost(it) },
                signIn = signInRaw,
                signInUrl = obj.optString("signInUrl").trim().takeIf { it.isNotEmpty() },
                signInDoneUrlPrefix = obj.optString("signInDoneUrlPrefix").trim().takeIf { it.isNotEmpty() },
                signInRuntimeUrl = obj.optBoolean("signInRuntimeUrl", false),
                signInCapture = obj.optString("signInCapture").trim().takeIf { it.isNotEmpty() },
                signInHint = obj.optString("signInHint").trim().take(200).takeIf { it.isNotEmpty() },
                author = obj.optString("author").trim(),
                description = obj.optString("description").trim(),
                tagline = obj.optString("tagline").trim(),
                defaultPriority = obj.optInt("defaultPriority", 100),
                supportsWifi = obj.optBoolean("supportsWifi", true),
                supportsCellular = obj.optBoolean("supportsCellular", true),
                supportedQualities = readStringList(obj.optJSONArray("supportedQualities"))
                    .map { it.lowercase(Locale.ROOT) },
                hasStaticSettingsSchema = obj.has("settingsSchema") || obj.optBoolean("hasStaticSettingsSchema", false),
                hostAccounts = readStringList(obj.optJSONArray("hostAccounts"))
                    .map { it.lowercase(Locale.ROOT) }
                    .distinct(),
                category = obj.optString("category").trim().takeIf { it.isNotEmpty() },
                origin = obj.optString("origin").trim()
                    .ifEmpty { obj.optString("credit").trim() }
                    .takeIf { it.isNotEmpty() },
                uiStyle = BundleUiStyle.parse(obj.optJSONObject("ui")),
                declarativeBlocks = BundleBlocksSpec.parse(obj.optJSONObject("blocks")),
                listenerSites = obj.optBoolean("listenerSites", false),
                lossless = if (obj.has("lossless") && !obj.isNull("lossless")) obj.optBoolean("lossless") else null,
                setup = ExtensionSetup.parse(obj.optJSONObject("setup")),
            )
        }

        private fun readStringList(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until array.length()) {
                val item = array.optString(i).trim()
                if (item.isNotEmpty()) out += item
            }
            return out
        }
    }
}
