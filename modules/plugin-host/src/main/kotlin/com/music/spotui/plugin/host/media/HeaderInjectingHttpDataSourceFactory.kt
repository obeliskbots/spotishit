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
package com.music.spotui.plugin.host.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import com.music.spotui.plugin.api.v1.HeaderEntry
import java.util.Locale

/**
 * Wraps Media3's [DefaultHttpDataSource.Factory] to inject per-stream HTTP headers returned in
 * `StreamResult.headers` (including `User-Agent` and provider authorization headers).
 */
@OptIn(UnstableApi::class)
class HeaderInjectingHttpDataSourceFactory(
    private val headers: List<HeaderEntry>,
    private val defaultUserAgent: String? = null,
    private val connectTimeoutMs: Int = DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMs: Int = DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS,
    private val allowCrossProtocolRedirects: Boolean = true,
    private val delegateFactory: HttpDataSource.Factory? = null,
) : HttpDataSource.Factory {

    private val extraProperties: MutableMap<String, String> = linkedMapOf()
    private var resolvedUserAgent: String? = defaultUserAgent

    init {
        applyHeaders(headers)
    }

    private fun applyHeaders(entries: List<HeaderEntry>) {
        for (entry in entries) {
            val name = entry.name.trim()
            if (name.isEmpty()) continue
            if (name.lowercase(Locale.ROOT) == "user-agent") {
                resolvedUserAgent = entry.value
            } else {
                extraProperties[name] = entry.value
            }
        }
    }

    /** Returns an immutable snapshot of injected non-User-Agent headers. */
    fun injectedHeadersSnapshot(): Map<String, String> = extraProperties.toMap()

    /** Returns the resolved User-Agent override, if any. */
    fun resolvedUserAgent(): String? = resolvedUserAgent

    override fun createDataSource(): HttpDataSource {
        val factory = delegateFactory ?: DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(connectTimeoutMs)
            .setReadTimeoutMs(readTimeoutMs)
            .setAllowCrossProtocolRedirects(allowCrossProtocolRedirects)
            .apply {
                resolvedUserAgent?.let { setUserAgent(it) }
            }
        if (extraProperties.isNotEmpty()) {
            factory.setDefaultRequestProperties(extraProperties)
        }
        return factory.createDataSource()
    }

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
        extraProperties.clear()
        extraProperties.putAll(defaultRequestProperties)
        return this
    }
}
