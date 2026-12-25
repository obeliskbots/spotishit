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

import android.app.Application;
import android.content.Context;
import java.util.concurrent.CountDownLatch;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The loudness that the players measure and save for songs and albums. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class MeasuredLoudnessTest {
    private static final int SONGS = 150;

    private final Context context = RuntimeEnvironment.getApplication();

    @Before
    public void setUp() {
        SoundFx.init(context);
        MeasuredLoudness.forgetAll(context);
    }

    @After
    public void tearDown() {
        MeasuredLoudness.forgetAll(context);
    }

    /** During a crossfade two players measure two songs of one album at the same time. */
    @Test
    public void twoPlayersKeepEachOthersSongsOfAnAlbum() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        Thread[] players = new Thread[2];
        for (int i = 0; i < players.length; i++) {
            String name = "player" + i + "-";
            players[i] = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException error) {
                    return;
                }
                for (int song = 0; song < SONGS; song++) {
                    MeasuredLoudness.remember(new SongTag(name + song, "album"), -10f, 30);
                }
            });
            players[i].start();
        }
        start.countDown();
        for (Thread player : players) {
            player.join();
        }
        JSONObject album = new JSONObject(MeasuredLoudness.prefs(context).getString("a:album", "{}"));
        assertEquals(2 * SONGS, album.length());
        assertEquals(2 * SONGS, MeasuredLoudness.learned(context));
        assertEquals(-10f, MeasuredLoudness.ofAlbum("album"), 0.01f);
    }

    @Test
    public void aShorterMeasurementDoesNotReplaceALongerOne() {
        SongTag song = new SongTag("song", "album");
        MeasuredLoudness.remember(song, -10f, 60);
        MeasuredLoudness.remember(song, -20f, 30);
        assertEquals(-10f, MeasuredLoudness.ofSong("song"), 0.01f);
        MeasuredLoudness.remember(song, -12f, 90);
        assertEquals(-12f, MeasuredLoudness.ofSong("song"), 0.01f);
    }
}
