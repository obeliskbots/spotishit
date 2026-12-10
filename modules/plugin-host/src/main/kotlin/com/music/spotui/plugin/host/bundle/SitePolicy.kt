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

import java.net.URI
import java.util.Locale

/**
 * Enforces HTTPS-only network access restricted to a sandboxed extension's declared site suffixes.
 */
object SitePolicy {

    /** Outcome of validating a target URL against an extension's declared site allowlist. */
    sealed class Decision {
        data class Allowed(val normalizedHost: String) : Decision()
        data class Denied(val reason: String, val host: String? = null) : Decision()
    }

    /**
     * Evaluates whether [rawUrl] is permitted for an extension declaring [allowedSites].
     *
     * Rules:
     * - Scheme must be `https`.
     * - URL must not contain embedded userinfo (`user:pass@host`).
     * - Host must match an allowed suffix exactly or as a subdomain (`host == s || host.endsWith(".$s")`).
     */
    fun evaluate(rawUrl: String?, allowedSites: List<String>): Decision {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return Decision.Denied("Empty URL")
        }
        val uri = try {
            URI(trimmed)
        } catch (err: Exception) {
            return Decision.Denied("Malformed URL: ${err.message}")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "https") {
            return Decision.Denied("Only HTTPS requests are allowed (got '$scheme')", uri.host)
        }
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return Decision.Denied("URL userinfo credentials are not permitted", uri.host)
        }
        val host = normalizeHost(uri.host)
            ?: return Decision.Denied("Missing host in URL")
        if (allowedSites.isEmpty()) {
            return Decision.Denied("Extension declares no allowed sites", host)
        }
        for (site in allowedSites) {
            val suffix = normalizeHost(site) ?: continue
            if (host == suffix || host.endsWith(".$suffix")) {
                return Decision.Allowed(host)
            }
        }
        return Decision.Denied("Host '$host' is outside the extension's allowed sites", host)
    }

    /** Normalizes a hostname or suffix to lowercase without trailing dots or leading wildcards. */
    fun normalizeHost(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().lowercase(Locale.ROOT).removePrefix("*.").trimEnd('.')
        if (cleaned.isEmpty() || cleaned.contains('/') || cleaned.contains(' ') || cleaned.contains('@')) {
            return null
        }
        return cleaned
    }
}
