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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** Unit tests for Now Playing track-id extraction, formatting, and retry cooldown logic. */
public class PlaybackTrackInfoTest {

    private static final String TRACK_ID = "4cOdK2wGLETKBW3PvgPWqT";

    @Test
    public void extractTrackIdUsesDirectSpotifyTrackIdFirst() {
        assertEquals(TRACK_ID, PlaybackArtistsData.extractTrackId(TRACK_ID, "https://example.invalid/audio"));
    }

    @Test
    public void extractTrackIdFallsBackToSpotifyTrackUri() {
        assertEquals(TRACK_ID, PlaybackArtistsData.extractTrackId("", "spotify:track:" + TRACK_ID));
        assertEquals(
                TRACK_ID,
                PlaybackArtistsData.extractTrackId("", "spotify:track:" + TRACK_ID + "|Song Title|Artist Name"));
        assertEquals(
                TRACK_ID,
                PlaybackArtistsData.extractTrackId(null, "spotify:track:" + TRACK_ID + "?si=abc"));
    }

    @Test
    public void extractTrackIdRejectsInvalidAndEpisodeUris() {
        assertEquals("", PlaybackArtistsData.extractTrackId("", "episode:1234567890123456789012"));
        assertEquals("", PlaybackArtistsData.extractTrackId("too-short", "spotify:track:short"));
        assertEquals("", PlaybackArtistsData.extractTrackId("", ""));
    }

    @Test
    public void retryCooldownSkipsImmediateRetryAndAllowsLaterRetry() {
        long failedAt = 10_000L;
        assertTrue(PlaybackTrackInfo.shouldSkipRetry(TRACK_ID, TRACK_ID, failedAt, failedAt + 1_000L));
        assertTrue(
                PlaybackTrackInfo.shouldSkipRetry(
                        TRACK_ID, TRACK_ID, failedAt, failedAt + PlaybackTrackInfo.RETRY_COOLDOWN_MS - 1L));
        assertFalse(
                PlaybackTrackInfo.shouldSkipRetry(
                        TRACK_ID, TRACK_ID, failedAt, failedAt + PlaybackTrackInfo.RETRY_COOLDOWN_MS));
        assertFalse(
                PlaybackTrackInfo.shouldSkipRetry(
                        "0VjIjW4GlUZAMYd2vXMi3b", TRACK_ID, failedAt, failedAt + 500L));
        assertFalse(PlaybackTrackInfo.shouldSkipRetry("", TRACK_ID, failedAt, failedAt + 500L));
    }

    @Test
    public void plainStripsHtmlMarkupAndEntities() {
        assertEquals(
                "Line one\nLine two & more",
                PlaybackTrackInfo.plain("<p>Line one<br/>Line two &amp; more</p>"));
    }

    @Test
    public void anArtistWithoutABiographyHasNone() throws Exception {
        PlaybackTrackInfo.Info info = PlaybackTrackInfo.parse(new JSONObject(
                "{\"artistUnion\":{\"id\":\"" + TRACK_ID + "\",\"profile\":{\"name\":\"N-Core\",\"biography\":{\"text\":null}}}}"));
        assertEquals("N-Core", info.artistName);
        assertEquals("", info.biography);
    }

    @Test
    public void aContributorHasEachRoleOnce() throws Exception {
        assertEquals("Co-Producer, Producer", rolesOf("Co-Producer", "Producer", "producer"));
        assertEquals("Composer, Lyricist", rolesOf("Composer, Lyricist", "Lyricist", "", "Composer"));
        assertEquals("Writer", rolesOf("", "Writer"));
    }

    /** What the card shows for a contributor who is listed once for each of [roles]. */
    private static String rolesOf(String... roles) throws Exception {
        StringBuilder items = new StringBuilder();
        for (String role : roles) {
            items.append(items.length() == 0 ? "" : ",")
                    .append("{\"name\":\"Ada\",\"role\":\"").append(role).append("\"}");
        }
        PlaybackTrackInfo.Info info = PlaybackTrackInfo.parse(new JSONObject(
                "{\"trackUnion\":{\"creditsTrait\":{\"contributors\":{\"items\":[" + items + "]}}}}"));
        assertEquals(1, info.credits.size());
        return info.credits.get(0).role;
    }
}
