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

package com.music.spotui.dj;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Checks Spotify identity matching and continuity scoring. */
public final class DjPlaylistAndMixTest {
    @Test
    public void playlistMatchesBothTitleAndArtistWithoutSubstitutingVersions() {
        DjTrack live = track("Deja Vu (Live)", "Beyoncé");
        DjTrack cover = track("Déjà Vu", "Other Artist");
        DjTrack studio = track("Déjà Vu", "Beyoncé, JAY-Z");
        assertSame(studio, AiPlaylistBuilder.match("Deja Vu", "Beyonce", Arrays.asList(live, cover, studio)));
        assertNull(AiPlaylistBuilder.match("Deja Vu", "Beyonce", Arrays.asList(live, cover)));
    }

    @Test
    public void playlistMatchAcceptsFeatureSuffixButNotOtherVersions() {
        DjTrack featured = track("Stay (with Justin Bieber)", "The Kid LAROI, Justin Bieber");
        DjTrack sped = track("Stay - Sped Up", "The Kid LAROI");
        assertSame(featured, AiPlaylistBuilder.match("Stay", "The Kid LAROI", Arrays.asList(sped, featured)));
        assertNull(AiPlaylistBuilder.match("Stay", "The Kid LAROI", Arrays.asList(sped)));
    }

    @Test
    public void playlistLengthFollowsCountOrDuration() {
        assertEquals(AiPlaylistBuilder.DEFAULT_COUNT, AiPlaylistBuilder.count("Early 2000s house"));
        assertEquals(5, AiPlaylistBuilder.count("5 tracks for a run"));
        assertEquals(AiPlaylistBuilder.MAX_COUNT, AiPlaylistBuilder.count("500 songs"));
        assertEquals(16, AiPlaylistBuilder.count("Pregame hype, 1 hour"));
        assertEquals(32, AiPlaylistBuilder.count("2 hours of focus"));
        assertEquals(11, AiPlaylistBuilder.count("a 45 minute run"));
    }

    @Test
    public void transitionCostUsesConfidentEnergyAndTempo() {
        DjFeatures playing = features(0.2f, 0.3f, 0.9f);
        assertEquals(0, DjPlanner.transitionCost(playing, features(0.25f, 0.4f, 0.9f)), 0.001);
        assertTrue(DjPlanner.transitionCost(playing, features(0.9f, 0.85f, 0.9f)) > 0.8);
        assertEquals(0, DjPlanner.transitionCost(playing, features(0.9f, 0.85f, 0.1f)), 0.001);
    }

    private static DjTrack track(String title, String artist) {
        return new DjTrack("1234567890123456789012", title, artist, "", "", 180000, false);
    }

    private static DjFeatures features(float energy, float tempo, float confidence) {
        return new DjFeatures(new float[] {energy, 0.5f, 0.5f, 0.5f, tempo}, confidence,
                Collections.emptyList(), 0);
    }
}
