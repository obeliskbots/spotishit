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

package com.music.spotui.data.entity

import kotlinx.serialization.Serializable

/** An artist card or search result. */
@Serializable
data class ArtistsModel(
    val name: String,
    val coverUri: String,
    // Real Spotify artist id. Opening it loads that exact artist, so a name search cannot
    // resolve to a different artist with a similar name. Empty when unknown.
    val id: String = "",
) {
    constructor() : this("", "", "")
}
