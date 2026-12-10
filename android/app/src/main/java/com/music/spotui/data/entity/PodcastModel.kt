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

/**
 * A podcast show (search result or show header). [id] is the raw Spotify show id so the
 * detail screen can load its episodes. Episodes are modelled as [SongsModel] with
 * url = "episode:<rawId>", so they move through the same queue and player as tracks; the
 * player routes that prefix to the episode page.
 */
data class PodcastModel(
    val id: String,
    val name: String,
    val publisher: String,
    val coverUri: String,
) {
    constructor() : this("", "", "", "")
}
