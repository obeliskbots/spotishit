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

package com.music.spotui.stream;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests track recognition precedence, title/artist/duration normalization, best-copy selection,
 * duplicate grouping, and already-downloaded decisions in [DownloadRecognitionRules].
 */
public final class DownloadRecognitionRulesTest {

    /** Plain ASCII text takes a shorter way, which must end at the same text as the general rule. */
    @Test
    public void asciiTextIsNormalizedAsTheGeneralRuleDoes() {
        java.util.Random random = new java.util.Random(7);
        String letters = "aBcZ09  ''&&-_().,/!";
        for (int round = 0; round < 5_000; round++) {
            StringBuilder text = new StringBuilder();
            for (int i = random.nextInt(14); i > 0; i--) text.append(letters.charAt(random.nextInt(letters.length())));
            String expected = text.toString().toLowerCase(java.util.Locale.ROOT).replace("'", "").replace("&", " and ")
                    .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
            assertEquals(text.toString(), expected, DownloadRecognitionRules.normalizePlain(text.toString()));
        }
    }

    /** Titles without anything to remove skip the patterns; words that only look alike stay. */
    @Test
    public void titlesKeepWordsThatOnlyResembleATag() {
        assertEquals("a feather left behind", DownloadRecognitionRules.normalizeTitle("A Feather Left Behind"));
        assertEquals("defeat", DownloadRecognitionRules.normalizeTitle("Defeat"));
        assertEquals("song", DownloadRecognitionRules.normalizeTitle("Song FT. Someone"));
        assertEquals("song", DownloadRecognitionRules.normalizeTitle("Song Featuring Someone"));
        assertEquals("song", DownloadRecognitionRules.normalizeTitle("Song \u2013 2011 Remaster"));
        assertEquals("cafe del mar", DownloadRecognitionRules.normalizeTitle("Caf\u00e9 del Mar"));
    }

    private static DownloadRecognitionRules.AudioCandidate candidate(
            String path,
            String spotifyTrackId,
            String isrc,
            String title,
            String artist,
            String album,
            long durationMs,
            long sizeBytes,
            int bitrateBps,
            boolean lossless,
            boolean hasArtwork,
            boolean hasLyrics,
            long timestampMs,
            boolean privateCopy) {
        String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
        String parent = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        String folder = parent.contains("/") ? parent.substring(parent.lastIndexOf('/') + 1) : parent;
        return new DownloadRecognitionRules.AudioCandidate(
                path,
                privateCopy ? "" : "content://media/external/audio/media/" + Math.abs(path.hashCode()),
                name,
                folder,
                "",
                spotifyTrackId,
                isrc,
                title,
                artist,
                album,
                durationMs,
                sizeBytes,
                bitrateBps,
                lossless ? 44100 : 44100,
                lossless ? 16 : 0,
                lossless,
                hasArtwork,
                hasLyrics,
                timestampMs,
                privateCopy);
    }

    @Test
    public void matchesSpotifyIdBeforeIsrcAndTitle() {
        DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                101,
                "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
                "4uLU6hMCjMI75M1A2tKUQC",
                "USRC17607839",
                "Never Gonna Give You Up",
                "Rick Astley",
                213_000L);

        DownloadRecognitionRules.AudioCandidate byTitle = candidate(
                "/Music/spotui/Rick Astley - Never Gonna Give You Up.mp3",
                "", "", "Never Gonna Give You Up (Remaster)", "Rick Astley", "",
                213_500L, 8_000_000L, 320_000, false, false, false, 1000L, false);
        DownloadRecognitionRules.AudioCandidate byIsrc = candidate(
                "/Music/Spotishit/Track [1111111111111111111111].flac",
                "1111111111111111111111", "USRC17607839", "Track", "Rick Astley", "",
                213_000L, 28_000_000L, 900_000, true, true, false, 2000L, false);
        DownloadRecognitionRules.AudioCandidate byId = candidate(
                "/Music/Spotishit/Never Gonna Give You Up - Rick Astley [4uLU6hMCjMI75M1A2tKUQC].m4a",
                "spotify:track:4uLU6hMCjMI75M1A2tKUQC", "", "Never Gonna Give You Up", "Rick Astley", "",
                213_000L, 6_000_000L, 256_000, false, false, false, 3000L, false);

        DownloadRecognitionRules.MatchResult m1 = DownloadRecognitionRules.findBestMatch(
                query, Arrays.asList(byTitle, byIsrc, byId));
        assertNotNull(m1);
        assertEquals(DownloadRecognitionRules.MatchKind.SPOTIFY_ID, m1.kind);
        assertEquals(byId.path, m1.candidate.path);

        DownloadRecognitionRules.MatchResult m2 = DownloadRecognitionRules.findBestMatch(
                query, Arrays.asList(byTitle, byIsrc));
        assertNotNull(m2);
        assertEquals(DownloadRecognitionRules.MatchKind.ISRC, m2.kind);
        assertEquals(byIsrc.path, m2.candidate.path);

        DownloadRecognitionRules.MatchResult m3 = DownloadRecognitionRules.findBestMatch(
                query, Collections.singletonList(byTitle));
        assertNotNull(m3);
        assertEquals(DownloadRecognitionRules.MatchKind.TITLE_ARTIST_DURATION, m3.kind);
        assertEquals(byTitle.path, m3.candidate.path);
    }

    @Test
    public void matchesLegacyNumericFilenameWhenDurationIsMissing() {
        DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                102, "", "5555555555555555555555", "", "Midnight City", "M83", 243_000L);
        DownloadRecognitionRules.AudioCandidate good = candidate(
                "/Music/Spotishit/Midnight City - M83 [102] (1).m4a",
                "", "", "Midnight City", "M83", "", 0L, 1000L, 0, false, false, false, 0, false);
        DownloadRecognitionRules.AudioCandidate wrongArtist = candidate(
                "/Music/Spotishit/Midnight City - Other Artist [102].m4a",
                "", "", "Midnight City", "Other Artist", "", 0L, 1000L, 0, false, false, false, 0, false);
        assertEquals(DownloadRecognitionRules.MatchKind.LEGACY_FILENAME, DownloadRecognitionRules.matchKind(query, good));
        assertEquals(DownloadRecognitionRules.MatchKind.NONE, DownloadRecognitionRules.matchKind(query, wrongArtist));
    }

    @Test
    public void indexedLibraryMatchesAFullLikedSongsCollection() {
        List<DownloadRecognitionRules.AudioCandidate> library = new java.util.ArrayList<>();
        for (int i = 0; i < 2_500; i++) {
            library.add(candidate(
                    "/Music/Spotishit/Track " + i + " - Artist [" + (i + 1) + "].m4a",
                    "", "", "Track " + i, "Artist", "", 180_000L,
                    1000L, 0, false, false, false, 0L, false));
        }
        DownloadRecognitionRules.CandidateIndex index = new DownloadRecognitionRules.CandidateIndex(library);
        for (int i = 0; i < 1_980; i++) {
            DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                    i + 1, "", "", "", "Track " + i, "Artist", 180_000L);
            DownloadRecognitionRules.MatchResult match = index.find(query);
            assertNotNull(match);
            assertEquals(DownloadRecognitionRules.MatchKind.LEGACY_FILENAME, match.kind);
            assertEquals(library.get(i).path, match.candidate.path);
        }
        assertNull(index.find(new DownloadRecognitionRules.TrackQuery(
                0, "", "", "", "Missing track", "Artist", 180_000L)));
    }

    @Test
    public void matchesLegacyDownloadWhenMediaStoreReportsTheFilenameAsTitle() {
        DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                523868137, "", "3UaFnnUo80mv431WHEzaj9", "", "Implicit Demand For Proof", "Twenty One Pilots", 291_933L);
        DownloadRecognitionRules.AudioCandidate saved = candidate(
                "/Music/Spotishit/Implicit Demand For Proof - Twenty One Pilots [523868137].m4a",
                "", "", "Implicit Demand For Proof - Twenty One Pilots [523868137]", "<unknown>",
                "", 291_933L, 1000L, 0, false, false, false, 0L, false);
        assertEquals(DownloadRecognitionRules.MatchKind.LEGACY_FILENAME, DownloadRecognitionRules.matchKind(query, saved));
    }

    @Test
    public void conflictingIsrcPreventsFalseTitleMatch() {
        DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                102, "", "5555555555555555555555", "GBAAA1111111", "Midnight City", "M83", 243_000L);
        DownloadRecognitionRules.AudioCandidate liveDifferentIsrc = candidate(
                "/Music/Spotishit/Midnight City - M83.mp3",
                "", "GBAAA2222222", "Midnight City", "M83", "Live",
                243_000L, 7_000_000L, 320_000, false, false, false, 1000L, false);

        assertNull(DownloadRecognitionRules.findBestMatch(
                query, Collections.singletonList(liveDifferentIsrc)));
    }

    @Test
    public void normalizesFeatBracketsRemasterCasePunctuationAndPrimaryArtist() {
        assertEquals(
                DownloadRecognitionRules.normalizeTitle("Blinding Lights (feat. Rosalía) [2020 Remastered Version]"),
                DownloadRecognitionRules.normalizeTitle("blinding lights - ft. Rosalia"));
        assertEquals(
                DownloadRecognitionRules.normalizeTitle("Don't Stop Me Now - 2011 Remaster"),
                DownloadRecognitionRules.normalizeTitle("dont stop me now (Official Audio) [Explicit]"));
        assertEquals(
                DownloadRecognitionRules.normalizeTitle("Café del Mar (Radio Edit) - feat. DJ Paul"),
                DownloadRecognitionRules.normalizeTitle("Cafe del Mar"));

        assertTrue(DownloadRecognitionRules.samePrimaryArtist("Daft Punk, Pharrell Williams", "Daft Punk & Nile Rodgers"));
        assertTrue(DownloadRecognitionRules.samePrimaryArtist("Simon & Garfunkel - Topic", "Simon and Garfunkel"));
        assertFalse(DownloadRecognitionRules.samePrimaryArtist("Pharrell Williams", "Daft Punk"));
    }

    @Test
    public void enforcesThreeSecondDurationTolerance() {
        DownloadRecognitionRules.TrackQuery query = new DownloadRecognitionRules.TrackQuery(
                103, "", "", "", "Instant Crush", "Daft Punk", 337_000L);

        DownloadRecognitionRules.AudioCandidate within = candidate(
                "/Music/spotui/Daft Punk - Instant Crush.mp3",
                "", "", "Instant Crush (feat. Julian Casablancas)", "Daft Punk, Julian Casablancas", "",
                340_000L, 9_000_000L, 256_000, false, false, false, 1000L, false);
        assertNotNull(DownloadRecognitionRules.findBestMatch(query, Collections.singletonList(within)));

        DownloadRecognitionRules.AudioCandidate tooFar = candidate(
                "/Music/spotui/Daft Punk - Instant Crush.mp3",
                "", "", "Instant Crush", "Daft Punk", "",
                340_500L, 9_000_000L, 256_000, false, false, false, 1000L, false);
        assertNull(DownloadRecognitionRules.findBestMatch(query, Collections.singletonList(tooFar)));
    }

    @Test
    public void comparesQualityAndSelectsBestDuplicateCopy() {
        DownloadRecognitionRules.AudioCandidate mp3Low = candidate(
                "/Music/spotui/Song.mp3",
                "", "US1112223334", "Song Title", "Main Artist", "",
                200_000L, 3_200_000L, 128_000, false, false, false, 1000L, false);
        DownloadRecognitionRules.AudioCandidate mp3HighComplete = candidate(
                "/Music/Spotishit/Song Title - Main Artist [2222222222222222222222].mp3",
                "2222222222222222222222", "US1112223334", "Song Title", "Main Artist", "Album",
                200_000L, 8_000_000L, 320_000, false, true, true, 2000L, false);
        DownloadRecognitionRules.AudioCandidate flac = candidate(
                "/Music/Spotishit/Song Title - Main Artist [2222222222222222222222] (1).flac",
                "2222222222222222222222", "US1112223334", "Song Title (Remaster)", "Main Artist", "",
                200_500L, 25_000_000L, 950_000, true, false, false, 5000L, false);

        assertTrue(DownloadRecognitionRules.isHigherQuality(flac, mp3HighComplete));
        assertFalse(DownloadRecognitionRules.isHigherQuality(mp3HighComplete, flac));
        assertTrue(DownloadRecognitionRules.isHigherQuality(mp3HighComplete, mp3Low));

        List<DownloadRecognitionRules.DuplicateGroup> groups = DownloadRecognitionRules.groupDuplicates(
                Arrays.asList(mp3Low, mp3HighComplete, flac));
        assertEquals(1, groups.size());
        DownloadRecognitionRules.DuplicateGroup group = groups.get(0);
        assertEquals(flac.path, group.keep.path);
        assertEquals(2, group.remove.size());
        assertEquals(3_200_000L + 8_000_000L, group.reclaimBytes);

        // Lossy tiebreaker: bitrate -> tags complete -> oldest timestamp.
        DownloadRecognitionRules.AudioCandidate sparseOlder = candidate(
                "/Music/Spotishit/A (1).m4a", "", "GB1234567890", "A", "B", "",
                180_000L, 5_760_000L, 256_000, false, false, false, 1000L, false);
        DownloadRecognitionRules.AudioCandidate fullNewer = candidate(
                "/Music/Spotishit/A.m4a", "3333333333333333333333", "GB1234567890", "A", "B", "Alb",
                180_000L, 5_760_000L, 256_000, false, true, true, 9000L, false);
        List<DownloadRecognitionRules.DuplicateGroup> tieGroups = DownloadRecognitionRules.groupDuplicates(
                Arrays.asList(sparseOlder, fullNewer));
        assertEquals(1, tieGroups.size());
        assertEquals(fullNewer.path, tieGroups.get(0).keep.path);

        DownloadRecognitionRules.AudioCandidate equallyFullOldest = candidate(
                "/Music/Spotishit/A-old.m4a", "3333333333333333333333", "GB1234567890", "A", "B", "Alb",
                180_000L, 5_760_000L, 256_000, false, true, true, 500L, false);
        List<DownloadRecognitionRules.DuplicateGroup> ageGroups = DownloadRecognitionRules.groupDuplicates(
                Arrays.asList(fullNewer, equallyFullOldest));
        assertEquals(1, ageGroups.size());
        assertEquals(equallyFullOldest.path, ageGroups.get(0).keep.path);
    }
}
