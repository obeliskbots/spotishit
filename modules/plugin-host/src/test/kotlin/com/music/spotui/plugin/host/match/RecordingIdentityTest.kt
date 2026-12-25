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
package com.music.spotui.plugin.host.match

import com.music.spotui.plugin.host.match.RecordingIdentity.Recording
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks when the host takes the recording a source reports for another one. */
class RecordingIdentityTest {

    private val howSweet = Recording("How Sweet", listOf("NewJeans"), "USA2P2420651")

    private fun accepts(wanted: Recording, title: String, vararg artists: String, complete: Boolean = false, album: String? = null) =
        assertNull("$title / ${artists.toList()}", RecordingIdentity.mismatch(wanted, Recording(title, artists.toList(), album = album), complete))

    private fun refuses(wanted: Recording, title: String, vararg artists: String, complete: Boolean = false, album: String? = null) =
        assertNotNull("$title / ${artists.toList()}", RecordingIdentity.mismatch(wanted, Recording(title, artists.toList(), album = album), complete))

    @Test
    fun refusesOtherVoicesAndCoversOfHowSweet() {
        refuses(howSweet, "How Sweet (Male Ver.)", "NewJeans")
        refuses(howSweet, "NewJeans - How Sweet (Boy Ver.)", "Some Channel")
        refuses(howSweet, "How Sweet (AI Cover)", "NewJeans")
        refuses(howSweet, "How Sweet 男声版", "NewJeans")
        refuses(howSweet, "How Sweet (커버)", "NewJeans")
        refuses(howSweet, "How Sweet", "Somebody Else")
    }

    @Test
    fun acceptsTheRecordingAsSourcesNameIt() {
        accepts(howSweet, "How Sweet", "NewJeans")
        accepts(howSweet, "NewJeans (뉴진스) 'How Sweet' Official MV", "HYBE LABELS")
        accepts(howSweet, "How Sweet", "뉴진스")
        accepts(howSweet, "How Sweet (Official Audio)", "NewJeansOfficial")
        accepts(howSweet, "How Sweet")
        accepts(howSweet, "")
    }

    @Test
    fun anArtistInAnotherSpellingIsTheSameArtist() {
        accepts(Recording("Joumhoureyet Alby", listOf("Mohamad Eskandar")), "Joumhoureyet Alby", "Mohamad Iskandar")
        accepts(Recording("Einy", listOf("Hamid Al Shaeri, Hisham Abbas")), "Einy (feat. Hisham Abbas)", "Hamid El Shaeri")
        refuses(Recording("Habibi Ya Einy", listOf("Nourhanne")), "Habibi Ya Ayni", "Maya Yazbek")
    }

    @Test
    fun aFilmSongInAnotherLanguageIsAnotherRecording() {
        val telugu = Recording("Aaya Sher (From \"The Paradise\") (Telugu)", listOf("Anirudh Ravichander"))
        refuses(telugu, "Aaya Sher (From \"The Paradise\") (Hindi)", "Anirudh Ravichander")
        accepts(telugu, "Aaya Sher", "Anirudh Ravichander")
        refuses(Recording("Tera Mera Rishta", listOf("Pritam")), "Tera Mera Rishta - New Version", "Pritam")
    }

    @Test
    fun anEqualIsrcSettlesIt() {
        val live = Recording("How Sweet (Live)", listOf("Somebody Else"), "usa2p2420651")
        assertNull(RecordingIdentity.mismatch(howSweet, live))
    }

    @Test
    fun aVersionTheTrackCarriesItselfIsRight() {
        accepts(Recording("Perfect - Female Version", listOf("Seraphina Rossi")), "Perfect (Female Version)", "Seraphina Rossi")
        accepts(Recording("22 (Taylor's Version)", listOf("Taylor Swift")), "22 (Taylor's Version)", "Taylor Swift")
        accepts(Recording("Live Forever", listOf("Oasis")), "Live Forever - Remastered", "Oasis")
    }

    @Test
    fun namedVersionsAreOtherRecordings() {
        refuses(Recording("Cupid", listOf("FIFTY FIFTY")), "Cupid (Twin Ver.)", "FIFTY FIFTY")
        refuses(Recording("22", listOf("Taylor Swift")), "22 (Taylor's Version)", "Taylor Swift")
        accepts(Recording("Creep", listOf("Radiohead")), "Creep (Album Version)", "Radiohead")
    }

    @Test
    fun anotherCutIsLeftToTheSource() {
        accepts(Recording("Shivers", listOf("Ed Sheeran")), "Shivers (Radio Edit)", "Ed Sheeran")
    }

    @Test
    fun aCompleteEntryMayListNoUnknownPerformer() {
        // An uploader's own version, listed under the original artist and the uploader.
        refuses(howSweet, "How Sweet", "NewJeans, DanielleMarsh", complete = true, album = "How Sweet")
        accepts(howSweet, "How Sweet", "NewJeans, DanielleMarsh")
        accepts(howSweet, "How Sweet", "NewJeans", complete = true, album = "How Sweet")
        accepts(Recording("Stay", listOf("The Kid LAROI, Justin Bieber")), "STAY", "The Kid LAROI、Justin Bieber", complete = true)
        accepts(Recording("晴天", listOf("Jay Chou")), "晴天", "周杰伦", complete = true)
    }

    @Test
    fun aCompleteEntryNamesTheTracksVersionAndGuests() {
        val twin = Recording("Cupid - Twin Ver.", listOf("FIFTY FIFTY"))
        refuses(twin, "Cupid", "FIFTY FIFTY", complete = true)
        accepts(twin, "Cupid (Twin Version)", "FIFTY FIFTY", complete = true)
        val remix = Recording("Roses - Imanbek Remix", listOf("SAINt JHN"))
        refuses(remix, "Roses", "SAINt JHN", complete = true)
        accepts(remix, "Roses (Imanbek Remix)", "SAINt JHN", complete = true)
        val duet = Recording("Let Me Down Slowly (feat. Alessia Cara)", listOf("Alec Benjamin"))
        refuses(duet, "Let Me Down Slowly", "Alec Benjamin", complete = true)
        accepts(duet, "Let Me Down Slowly", "Alec Benjamin, Alessia Cara", complete = true)
    }

    @Test
    fun missingNamesWhatAnEntryDoesNotState() {
        fun missing(wanted: String, found: String, artist: String = "Someone", oneName: Boolean = false) =
            RecordingIdentity.missing(Recording(wanted, listOf(artist)), Recording(found, listOf(artist)), oneName)
        assertNotNull(missing("Creep - Acoustic", "Creep"))
        assertNull(missing("Creep - Acoustic", "Creep (Acoustic)"))
        assertNotNull(missing("Anti-Hero (feat. Bleachers)", "Anti-Hero"))
        assertNull(missing("Anti-Hero (feat. Bleachers)", "Anti-Hero feat. Bleachers"))
        assertNull(missing("Around the World", "Around the World (Official Video)"))
        val both = "All Too Well (10 Minute Version) (Taylor's Version)"
        assertNotNull(missing(both, "All Too Well (Taylor's Version)", "Taylor Swift"))
        assertNull(missing(both, "All Too Well (Taylor's Version)", "Taylor Swift", oneName = true))
        assertNotNull(missing(both, "All Too Well", "Taylor Swift", oneName = true))
    }
}
