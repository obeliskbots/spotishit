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
package com.music.spotui.plugin.host.registry

import com.music.spotui.plugin.api.PluginContract

/**
 * High-level capability buckets for which Spotishit maintains ordered provider chains.
 */
enum class ProviderCapability(val contractFlag: Int) {
    MATCH(PluginContract.Capability.CAP_MEDIA_MATCH),
    STREAM(PluginContract.Capability.CAP_MEDIA_STREAM),
    DOWNLOAD(PluginContract.Capability.CAP_DOWNLOAD),
    LYRICS(PluginContract.Capability.CAP_LYRICS),
    CONNECT(PluginContract.Capability.CAP_CONNECT_DEVICES),
}
