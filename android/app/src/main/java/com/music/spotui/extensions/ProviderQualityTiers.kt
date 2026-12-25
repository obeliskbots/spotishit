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
package com.music.spotui.extensions

import com.music.spotui.plugin.api.PluginContract

/** The quality tiers that have a play and a download order of their own. */
val PROVIDER_QUALITY_TIERS: List<String> = listOf(
    PluginContract.Quality.DATA_SAVER,
    PluginContract.Quality.HIGH,
    PluginContract.Quality.LOSSLESS,
    PluginContract.Quality.HIRES,
    PluginContract.Quality.ATMOS,
)
