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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.compose.runtime.MutableState;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyPlaybackContext;
import java.lang.reflect.Field;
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
import org.robolectric.annotation.Config;

/** The cards of Now Playing for the sound: the speed card and "This song". */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, qualifiers = "w411dp-h891dp-xxhdpi")
public class NowPlayingCardsTest {
    private static final SongsModel SONG =
            new SongsModel(7, "Blue Moon", "Night", "Home", "", "u7", "track7");
    private static final SongsModel EPISODE =
            new SongsModel(9, "Talk 1", "Show", "Host", "", "episode:e9");
    private static final SpotifyPlaybackContext LIST =
            new SpotifyPlaybackContext("playlist", "37i9dQZF1DXcBWIGoYBM5M");

    private final Context context = RuntimeEnvironment.getApplication();

    @Before
    public void setUp() {
        SoundFx.init(context);
    }

    @After
    public void tearDown() throws Exception {
        bind(null);
        Tune.prefs(context).edit().clear().commit();
        SoundFx.prefs(context).edit().clear().commit();
        NowLayout.reset(context);
        TestLanguage.reset(context);
    }

    private static void bind(CurrentSongState state) throws Exception {
        Field bound = SongPlayer.class.getDeclaredField("boundState");
        bound.setAccessible(true);
        bound.set(null, state);
    }

    private static void play(SongsModel song, SpotifyPlaybackContext list) throws Exception {
        CurrentSongState state = new CurrentSongState();
        state.applyQueueState(List.of(song), list, 0, null, 0);
        Field id = CurrentSongState.class.getDeclaredField("_songId");
        id.setAccessible(true);
        @SuppressWarnings("unchecked")
        MutableState<Integer> playing = (MutableState<Integer>) id.get(state);
        playing.setValue(song.getId());
        bind(state);
        assertEquals(song.getTitle(), PlayingSong.now().title);
    }

    private static Activity activity() {
        return Robolectric.buildActivity(Activity.class).setup().get();
    }

    /** The texts on [view] and what is in it. */
    private static List<String> texts(View view) {
        List<String> texts = new ArrayList<>();
        if (view instanceof TextView text) {
            texts.add(text.getText().toString());
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                texts.addAll(texts(group.getChildAt(i)));
            }
        }
        return texts;
    }

    /** The deepest view of [root] whose text begins with [start]. */
    private static View withText(View root, String start) {
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = withText(group.getChildAt(i), start);
                if (found != null) {
                    return found;
                }
            }
        }
        boolean here = root instanceof TextView text && text.getText().toString().startsWith(start);
        return here ? root : null;
    }

    @Test
    public void theVolumeOfASongFollowsItsRemovalInSettings() throws Exception {
        play(SONG, null);
        String track = PlayingSong.now().track;
        Tune.setGain(context, track, 6f);
        SongCard card = new SongCard(activity());
        assertTrue(texts(card).contains("+6.0 dB"));

        // As "Song settings" does under Settings › Storage.
        Tune.prefs(context).edit().clear().commit();
        card.sync();
        assertFalse(texts(card).contains("+6.0 dB"));
        assertTrue(texts(card).contains("Normal"));
    }

    @Test
    public void theArtistOnTheCardIsAName() throws Exception {
        TestLanguage.use(context, "es", Map.of("Home", "Inicio", "Never play", "No reproducir"));
        play(SONG, null);
        List<String> texts = texts(new SongCard(activity()));
        assertTrue(texts.contains("No reproducir"));
        assertTrue(texts.contains("Home"));
        assertFalse(texts.contains("Inicio"));
    }

    @Test
    public void theSpeedCardOfAnEpisodeIsBuiltOnce() throws Exception {
        play(EPISODE, LIST);
        assertNotNull(PlayingSong.now().context);
        SpeedCard.Card card = new SpeedCard.Card(activity());
        card.check();
        View before = withText(card, "Pitch follows speed");
        assertNotNull(before);
        // The card asks every second. A chip that is replaced meanwhile loses the touch on it.
        card.check();
        assertSame(before, withText(card, "Pitch follows speed"));
    }

    @Test
    public void theSpeedCardFollowsChangesMadeElsewhere() throws Exception {
        for (SongsModel playing : List.of(SONG, EPISODE)) {
            play(playing, null);
            SpeedCard.Card card = new SpeedCard.Card(activity());
            card.check();
            assertTrue(texts(card).contains("1.00×"));
            // As the page "Speed and pitch" does, which the card opens.
            SpeedsAndEffects.setSpeed(context, 2, PlayingSong.now().track, null, 1.5f, 1f);
            card.check();
            assertTrue(texts(card).contains("1.50×"));
        }
    }

    @Test
    public void anAddedPartMakesTheLayoutCustom() {
        assertFalse(NowLayout.custom(context));
        NowLayout.setPartOn(context, "lyricline", true);
        assertTrue(NowLayout.custom(context));
        NowLayout.setPartOn(context, "lyricline", false);
        assertFalse(NowLayout.custom(context));
        NowLayout.setPartOn(context, "canvas", false);
        assertTrue(NowLayout.custom(context));
        assertEquals(false, NowLayout.partOn(context, "canvas"));
    }
}
