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

package com.metrolist.spotify.models

import kotlinx.serialization.Serializable

/**
 * One page of a paginated Spotify collection.
 *
 * [consumedCount] is the number of raw entries that the response contributed to this page,
 * including entries that were dropped while parsing. Pagination uses it to advance the offset past
 * entries that were not returned as [items]. It is zero when the page does not record a count.
 */
@Serializable
data class SpotifyPaging<T>(
    val items: List<T> = emptyList(),
    val total: Int = 0,
    val limit: Int = 20,
    val offset: Int = 0,
    val next: String? = null,
    val previous: String? = null,
    val href: String? = null,
    val consumedCount: Int = 0,
    val revisionId: String? = null,
)
