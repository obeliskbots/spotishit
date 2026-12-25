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

package com.metrolist.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks how the new episodes of the followed podcasts are read from the "What's New" feed. */
class NewEpisodesTest {
    @Test fun readsEpisodesAndTheirShowsAndSkipsAlbums() {
        val episodes = WhatsNewCatalog.parseNewEpisodes(Json.parseToJsonElement("""
            {"data":{"whatsNewFeedItems":{"totalCount":3,"items":[
              {"content":{"__typename":"EpisodeOrChapterResponseWrapper","data":{"__typename":"Episode",
                "uri":"spotify:episode:e1","name":"One","releaseDate":{"isoString":"2026-12-20T08:00:00Z"},
                "podcastV2":{"data":{"__typename":"Podcast","uri":"spotify:show:s1","name":"A show"}}}}},
              {"content":{"__typename":"AlbumResponseWrapper","data":{"__typename":"Album","uri":"spotify:album:a1"}}},
              {"content":{"__typename":"EpisodeOrChapterResponseWrapper","data":{"__typename":"NotFound"}}}
            ]}}}
        """).jsonObject)
        assertEquals(listOf("e1" to "s1"), episodes.map { it.id to it.showId })
        assertEquals("2026-12-20T08:00:00Z", episodes.single().releaseDate)
    }
}
