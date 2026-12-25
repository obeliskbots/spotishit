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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which words in a title count as marks of another version, and which do not. */
class VersionWordsTest {

    private fun assertMarks(expected: String, vararg titles: String) {
        for (title in titles) assertEquals(title, setOf(expected), VersionWords.of(title) - VersionWords.CUTS)
    }

    @Test
    fun findsAnotherVoice() {
        assertMarks("male", "How Sweet (Male Ver.)", "How Sweet - Boy Version", "How Sweet 男声版", "How Sweet (남자 버전)", "Песня (мужская версия)")
        assertMarks("female", "Perfect (Female Version)", "晴天 (女声版)", "노래 (여자 ver.)")
    }

    @Test
    fun findsCoversInSeveralLanguages() {
        assertMarks(
            "cover",
            "How Sweet (Cover)", "How Sweet (AI Cover)", "How Sweet [AI]", "How Sweet (翻唱)", "How Sweet (Cover: NewJeans)",
            "アイドル 歌ってみた", "アイドル (カバー)", "밤양갱 커버", "Группа крови (кавер)", "Creep (Originally Performed by Radiohead)",
            "Creep (Made Famous by Radiohead)", "Creep (Tribute to Radiohead)",
        )
    }

    @Test
    fun findsOtherVersions() {
        assertMarks("live", "Creep (Live)", "晴天 (现场版)", "アイドル (ライブ)", "봄날 라이브", "Perfecta (En Vivo)")
        assertMarks("karaoke", "Creep (Karaoke Version)", "アイドル カラオケ", "Группа крови (караоке)")
        assertMarks("instrumental", "Ditto (Instrumental)", "Ditto (Inst.)", "晴天 (伴奏)")
        assertMarks("sped up", "Snowfall (Sped Up)", "Snowfall - spedup", "Snowfall (Speed Up Ver.)")
        assertEquals(setOf("slowed", "reverb"), VersionWords.of("Snowfall (Slowed + Reverb)"))
    }

    @Test
    fun findsVersionsInMoreLanguages() {
        assertMarks("remix", "نور العين ريمكس", "پارتی (ریمیکس)", "पार्वती (रीमिक्स)", "שיר (רמיקס)")
        assertMarks("live", "حفلة دبي 2024 - عمري كلو", "मन चंद्रा (अनप्लग्ड) [लाइव]", "Yüce Aşk (Canlı)", "เพลง (แสดงสด)")
        assertMarks("vocals only", "رعاك الله (بدون موسيقى)", "Kill Bill (Vocals)")
        assertMarks("cover", "عليكي عيون بصوت أمل", "שיר (קאבר)")
        assertMarks("other style", "Say So Rock Version", "Aïcha (Reggae Version)")
    }

    @Test
    fun languagesInSuffixesTellVersionsApart() {
        val telugu = listOf("Brahmakalasha (From \"Kantara - Telugu\")")
        assertTrue(VersionWords.languagesDiffer(listOf("Brahmakalasha (From \"Kantara - Kannada\")"), telugu))
        assertTrue(VersionWords.languagesDiffer(listOf("Brahmakalasha", "Kantara (Kannada)"), telugu))
        assertFalse(VersionWords.languagesDiffer(listOf("Brahmakalasha"), telugu))
        assertEquals(emptySet<String>(), VersionWords.languages("English Summer Rain"))
    }

    @Test
    fun ordinaryTitlesCarryNoMarks() {
        val titles = listOf(
            "How Sweet", "Boy With Luv (feat. Halsey)", "Man! I Feel Like A Woman!", "Piano Man", "Alive", "Olive Tree",
            "Discovery", "Recovery", "Boys Don't Cry", "Girls Like You", "AI", "ドライブ", "リカバー", "Baby I'm Yours",
            "Bohemian Rhapsody - Remastered 2011", "Dangerous Woman", "The Lady Is a Tramp",
        )
        for (title in titles) assertEquals(title, emptySet<String>(), VersionWords.of(title))
    }

    @Test
    fun theSongsOwnWordsAreNoMarks() {
        val own = VersionWords.compare("Live Forever", "Live Forever", listOf("Oasis"))
        assertFalse(own.differ)
        val live = VersionWords.compare("Live Forever", "Live Forever (Live)", listOf("Oasis"))
        assertEquals(setOf("live"), live.found)
        assertTrue(live.differ)
        assertFalse(VersionWords.compare("Karaoke", "Karaoke (Lyrics)", listOf("Drake")).differ)
        assertFalse(VersionWords.compare("Selling the Drama", "Live - Selling The Drama", listOf("Live")).differ)
    }

    @Test
    fun aVersionOnEitherSideDiffers() {
        assertTrue(VersionWords.compare("Heat Waves - Sped Up", "Heat Waves", listOf("Glass Animals")).differ)
        assertTrue(VersionWords.compare("Heat Waves", "Heat Waves (Sped Up)", listOf("Glass Animals")).differ)
        assertFalse(VersionWords.compare("Heat Waves - Sped Up", "Heat Waves (sped up version)", listOf("Glass Animals")).differ)
        assertFalse("another cut is not another performance", VersionWords.compare("Shivers", "Shivers (Radio Edit)", listOf("Ed Sheeran")).differ)
    }

    @Test
    fun recognisesAnArtistsNameButNotItsImitators() {
        assertTrue(VersionWords.isNameOf("Queen", "QueenVEVO"))
        assertTrue(VersionWords.isNameOf("Queen", "Queen Official"))
        assertTrue(VersionWords.isNameOf("JAY-Z", "JAŸ-Z"))
        assertFalse(VersionWords.isNameOf("Queen", "Queensrÿche"))
        assertFalse(VersionWords.isNameOf("Queen", "Queen Tribute Band"))
        assertFalse(VersionWords.isNameOf("Eagles", "Made famous by Eagles"))
    }
}
