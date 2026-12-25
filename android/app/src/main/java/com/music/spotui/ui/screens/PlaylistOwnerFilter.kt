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

package com.music.spotui.ui.screens

/**
 * Owner restriction for playlists in "Your Library". [ALL] keeps every playlist,
 * [BY_YOU] keeps playlists whose owner matches the signed-in account name, and
 * [BY_SPOTIFY] keeps playlists published by Spotify or labelled "Made for". [FOLDERS] shows the
 * folders of playlists alone.
 */
enum class PlaylistOwnerFilter(val label: String) {
    ALL("All playlists"),
    BY_YOU("By you"),
    BY_SPOTIFY("By Spotify"),
    FOLDERS("Folders"),
}
