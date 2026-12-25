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
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The cards "About the artist" and "Credits" in another language. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class TrackInfoCardsTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @After
    public void tearDown() {
        TestLanguage.reset(context);
    }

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

    @Test
    public void namesAndTheBiographyAreShownAsWritten() {
        TestLanguage.use(
                context,
                "es",
                Map.of(
                        "Home", "Inicio",
                        "Queue", "Cola",
                        "Library", "Biblioteca",
                        "Lyrics", "Letra",
                        "Composer", "Compositor",
                        "Credits", "Créditos",
                        "Source: {}", "Fuente: {}"));
        PlaybackTrackInfo.Info info = new PlaybackTrackInfo.Info();
        info.artistId = "4cOdK2wGLETKBW3PvgPWqT";
        info.artistName = "Home";
        info.biography = "Queue";
        info.credits.add(new PlaybackTrackInfo.Credit("Library", "Composer", ""));
        info.sources.add("Lyrics");
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        PlaybackTrackInfo.Holder holder = new PlaybackTrackInfo.Holder(activity, new View(activity));
        holder.creditsExpanded = true;
        TrackInfoCards.show(holder, info);

        List<String> texts = texts(holder.cards);
        assertTrue(texts.containsAll(List.of("Créditos", "Compositor")));
        assertTrue(texts.contains("Home"));
        assertTrue(texts.contains("Queue"));
        assertTrue(texts.contains("Library"));
        assertTrue(texts.contains("Fuente: Lyrics"));
        assertFalse(texts.contains("Inicio"));
        assertEquals(1, texts.stream().filter("Library"::equals).count());
    }
}
