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
package com.music.spotui.plugin.host.callback

import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.v1.ServiceAccessToken
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin

/** Issues short-lived tokens after checking the service, plugin package, signing pin, and user grant. */
fun interface ServiceAccessTokenBroker {
    fun request(plugin: DiscoveredPlugin, serviceId: String, forceRefresh: Boolean): ServiceAccessToken?
}

/** Opens a bounded write channel for a provider-scoped prefix at byte zero in the host media cache. */
fun interface MediaCacheWarmer {
    fun openPrefix(plugin: DiscoveredPlugin, cacheKey: String, qualityTier: String, expectedBytes: Long): ParcelFileDescriptor?
}
