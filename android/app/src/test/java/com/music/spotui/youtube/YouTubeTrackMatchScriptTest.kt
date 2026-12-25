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
package com.music.spotui.youtube

import android.app.Application
import com.music.spotui.youtube.YouTubeTrackMatch.Candidate
import com.music.spotui.youtube.YouTubeTrackMatch.Kind
import com.music.spotui.youtube.YouTubeTrackMatch.Target
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks songs whose title or artist YouTube Music writes in another script than the catalogue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YouTubeTrackMatchScriptTest {

    private fun score(title: String, artist: String, seconds: Int, foundTitle: String, foundArtist: String, foundSeconds: Int): Double? =
        YouTubeTrackMatch.score(
            Target("x", title, artist, seconds * 1000L),
            Candidate("song", foundTitle, listOf(foundArtist), foundSeconds * 1000L, Kind.SONG),
            video = false,
        )

    @Test
    fun theArtistInAnotherScriptMatches() {
        assertNotNull(score("كله قالي اشمعنا هو", "Amr Gaber", 174, "كله قالي اشمعنا هو", "عمرو جابر", 175))
        assertNotNull(score("ПЛАКАЛ ГОЛЛИВУД", "Lusia Chebotina", 142, "ПЛАКАЛ ГОЛЛИВУД", "Люся Чеботина", 143))
        assertNull(score("كله قالي اشمعنا هو", "Amr Gaber", 174, "كله قالي اشمعنا هو", "عمرو دياب", 175))
    }

    @Test
    fun theTitleInAnotherScriptMatchesAtTheSameLength() {
        assertNotNull(score("خليك معايا", "Amr Diab", 232, "Khalik Ma'aya", "Amr Diab", 233))
        assertNotNull(score("Nour El Ein", "Amr Diab", 307, "نور العين", "عمرو دياب", 306))
        assertNotNull(score("Tum Se Hi", "Pritam, Mohit Chauhan", 321, "तुम से ही", "मोहित चौहान", 322))
        assertNull("another length", score("خليك معايا", "Amr Diab", 232, "Khalik Ma'aya", "Amr Diab", 235))
        assertNull("another song", score("خليك معايا", "Amr Diab", 232, "Wahashteeny", "Amr Diab", 233))
        assertNull("a remix", score("Nour El Ein", "Amr Diab", 307, "نور العين (ريمكس)", "عمرو دياب", 306))
    }
}
