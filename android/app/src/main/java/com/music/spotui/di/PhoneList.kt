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

package com.music.spotui.di

import kotlinx.serialization.Serializable

/**
 * A list that music can play from and that [SpotifyPlaybackContext] cannot name: one kept on the
 * phone, such as the downloaded songs or an album of the phone's own music, or an album, an artist
 * or the radio stations. It has the [name] of the list and the [route] of its page.
 */
@Serializable
data class PhoneList(val name: String, val route: String)
