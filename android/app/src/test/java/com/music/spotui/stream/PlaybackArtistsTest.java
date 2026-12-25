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

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.metrolist.spotify.models.SpotifySimpleAlbum;
import com.metrolist.spotify.models.SpotifySimpleArtist;
import com.metrolist.spotify.models.SpotifyTrack;
import com.music.spotui.data.api.SpotifyTokenProvider;
import com.music.spotui.data.entity.LibraryEntry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

/** The sheet "Artists & release" of a song. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class PlaybackArtistsTest {
    private static final String TRACK = "4cOdK2wGLETKBW3PvgPWqT";
    private static final String ARTIST = "0VjIjW4GlUZAMYd2vXMi3b";
    private static final String ALBUM = "1A2GTWGtFfWp7KSQTwWOyo";

    private final Context context = RuntimeEnvironment.getApplication();

    /** The sheet has a token, so it asks no server for one. */
    @Before
    public void setUp() {
        token("token", Long.MAX_VALUE);
    }

    @After
    public void tearDown() throws Exception {
        token(null, 0L);
        known().clear();
        TestLanguage.reset(context);
    }

    private static void token(String token, long until) {
        ReflectionHelpers.setField(SpotifyTokenProvider.INSTANCE, "publicToken", token);
        ReflectionHelpers.setField(SpotifyTokenProvider.INSTANCE, "publicExpiresAtMs", until);
    }

    /** What the sheet has loaded already, by track. */
    @SuppressWarnings("unchecked")
    private static Map<String, List<PlaybackArtistsData.Entry>> known() throws Exception {
        Field cache = PlaybackArtistsData.class.getDeclaredField("CACHE");
        cache.setAccessible(true);
        return (Map<String, List<PlaybackArtistsData.Entry>>) cache.get(null);
    }

    /** The texts and descriptions on [view] and what is in it. */
    private static List<String> texts(View view) {
        List<String> texts = new ArrayList<>();
        if (view instanceof TextView text) {
            texts.add(text.getText().toString());
        }
        if (view.getContentDescription() != null) {
            texts.add(view.getContentDescription().toString());
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                texts.addAll(texts(group.getChildAt(i)));
            }
        }
        return texts;
    }

    @Test
    public void namesAreShownAsWritten() throws Exception {
        TestLanguage.use(
                context,
                "es",
                Map.of("Home", "Inicio", "Library", "Biblioteca", "Album", "Álbum"));
        known().put(
                TRACK,
                List.of(
                        new PlaybackArtistsData.Entry(
                                ARTIST, "Home", PlaybackArtistsData.Entry.ARTIST, "", ""),
                        new PlaybackArtistsData.Entry(ALBUM, "Library", "Album", "", "Home")));
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        PlaybackAccounts.foreground(activity);
        assertTrue(PlaybackArtists.show(TRACK, "", null));
        Dialog sheet = ShadowDialog.getLatestDialog();
        List<String> texts = texts(sheet.getWindow().getDecorView());
        for (long end = System.nanoTime() + 30_000_000_000L;
                !texts.contains("Álbum") && System.nanoTime() < end; ) {
            Thread.sleep(5);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            texts = texts(sheet.getWindow().getDecorView());
        }
        // Each name stands on its row and is the description of its picture.
        assertEquals(2, texts.stream().filter("Home"::equals).count());
        assertEquals(2, texts.stream().filter("Library"::equals).count());
        assertFalse(texts.contains("Inicio"));
        assertFalse(texts.contains("Biblioteca"));
        sheet.dismiss();
    }

    @Test
    public void anEpIsCalledSoWhereverItsDataComesFrom() throws Exception {
        assertEquals("EP", kindOf("ep"));
        assertEquals("EP", kindOf("EP"));
        assertEquals("Single", kindOf("single"));
        assertEquals("Album", kindOf("album"));
        assertEquals("Album", kindOf("compilation"));
        assertEquals("Album", kindOf(null));
    }

    /** "Go to artist" on the saved album needs the whole name, also one with a comma. */
    @Test
    public void aSavedAlbumKnowsItsFirstArtist() throws Exception {
        List<SpotifySimpleArtist> artists =
                List.of(
                        new SpotifySimpleArtist(ARTIST, "Ada, The Second", null),
                        new SpotifySimpleArtist("1VjIjW4GlUZAMYd2vXMi3b", "Mira", null));
        LibraryEntry row = album("album", artists).libraryEntry();
        assertEquals("Album • Ada, The Second, Mira", row.getSubtitle());
        assertEquals("Ada, The Second, Mira", row.getArtists());
        assertEquals("Ada, The Second", row.getFirstArtist());
        assertEquals(ARTIST, row.getFirstArtistId());
    }

    /** What the sheet calls an album of [type] in the metadata of a song. */
    private static String kindOf(String type) throws Exception {
        return album(type, List.of(new SpotifySimpleArtist(ARTIST, "Ada", null))).kind;
    }

    /** The album of [type] as the sheet lists it for a song of [artists]. */
    private static PlaybackArtistsData.Entry album(String type, List<SpotifySimpleArtist> artists)
            throws Exception {
        SpotifySimpleAlbum album =
                new SpotifySimpleAlbum(ALBUM, "Night", List.of(), null, type, List.of(), null);
        SpotifyTrack track =
                new SpotifyTrack(
                        TRACK, "Song", artists, album,
                        0, false, false, null, null, null, null, null, null, null);
        Method parse =
                PlaybackArtistsData.class.getDeclaredMethod("parseMetadata", SpotifyTrack.class);
        parse.setAccessible(true);
        List<?> entries = (List<?>) parse.invoke(null, track);
        return (PlaybackArtistsData.Entry) entries.get(entries.size() - 1);
    }
}
