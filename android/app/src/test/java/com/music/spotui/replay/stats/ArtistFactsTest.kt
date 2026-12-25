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
package com.music.spotui.replay.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks which answers of the genre service count as one, so that an artist is not without a genre because of an outage. */
class ArtistFactsTest {
    @Test
    fun onlyAnAnswerAboutTheArtistIsRemembered() {
        assertEquals(listOf("indie", "seen live"), ArtistFacts.tagsIn("""{"toptags":{"tag":[{"name":"indie"},{"name":"seen live"}]}}"""))
        assertEquals(emptyList<String>(), ArtistFacts.tagsIn("""{"toptags":{"tag":[]}}"""))
        assertEquals("a name that is not known", emptyList<String>(), ArtistFacts.tagsIn("""{"error":6,"message":"not found"}"""))
        assertNull("asked too often", ArtistFacts.tagsIn("""{"error":29,"message":"Rate limit exceeded"}"""))
        assertNull("a page of the network", ArtistFacts.tagsIn("<html>Sign in</html>"))
    }
}
