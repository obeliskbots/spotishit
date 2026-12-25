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
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The palette in use while other threads draw with it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class ThemeStoreTest {
    private static final int EXTENSION_SURFACE = 0xff123456;

    /** The app's name for the surface, which stands second in a palette. */
    private static final int SURFACE = ThemeStore.DEFAULT[1];

    private final Context context = RuntimeEnvironment.getApplication();

    @After
    public void tearDown() {
        ThemeStore.clearExtensionOverlay(context);
        ThemeStore.prefs(context).edit().clear().commit();
        ThemeStore.init(context);
    }

    /** Pure black and the strongest battery mode left the dark text of a light theme on a black page. */
    @Test
    public void aLightThemeStaysReadableOnBlack() {
        for (String light : new String[] {DAYLIGHT, "F9F6FF F0EAFE E6DDFC D9CDF8 21163D 5F5380 6B3FD0 CBBBF2 A23FC4 4C4070"}) {
            assertReadable(ThemeStore.black(ThemeStore.palette(light)));
        }
    }

    @Test
    public void aDarkThemeKeepsItsTextOnBlack() {
        int[] iris = ThemeStore.palette(ThemeStore.DEFAULT_PALETTE);
        int[] black = ThemeStore.black(iris);
        for (int role = 4; role < iris.length; role++) assertEquals(iris[role], black[role]);
    }

    /** An extension may only set dark pages and cards, which a light theme's text was not made for. */
    @Test
    public void anExtensionsDarkPageTurnsTheTextOfALightTheme() {
        ThemeStore.apply(context, "Daylight", DAYLIGHT);
        ThemeStore.setExtensionOverlay(context, 0xff101418, EXTENSION_SURFACE, null);
        assertReadable(shown());
        ThemeStore.setExtensionOverlay(context, null, EXTENSION_SURFACE, null);
        assertReadable(shown());
        ThemeStore.clearExtensionOverlay(context);
        assertEquals(DAYLIGHT, ThemeStore.encode(shown()));
    }

    private static final String DAYLIGHT =
            "FFFFFF F5F5F7 ECECEF E0E0E5 111113 66666C 1A1A1D D2D2D8 E5484D 4E4E54";

    private static int[] shown() {
        int[] out = new int[ThemeStore.DEFAULT.length];
        for (int i = 0; i < out.length; i++) out[i] = ThemeStore.map(ThemeStore.DEFAULT[i]);
        return out;
    }

    /** The text on the page and on every card, and the accent and highlight on the page. */
    private static void assertReadable(int[] colours) {
        for (int behind = 0; behind < 4; behind++) {
            assertTrue(ThemeStore.encode(colours), ThemeStore.contrast(colours[4], colours[behind]) >= 4.5);
        }
        for (int role : new int[] {5, 6, 8, 9}) {
            assertTrue(ThemeStore.encode(colours), ThemeStore.contrast(colours[role], colours[0]) >= 3);
        }
    }

    @Test
    public void anExtensionsColourStaysWhileThePaletteIsReadAgain() throws Exception {
        ThemeStore.setExtensionOverlay(context, null, EXTENSION_SURFACE, null);
        AtomicBoolean drawing = new AtomicBoolean(true);
        AtomicInteger others = new AtomicInteger();
        Thread drawer = new Thread(() -> {
            while (drawing.get()) {
                if (ThemeStore.map(SURFACE) != EXTENSION_SURFACE) {
                    others.incrementAndGet();
                }
            }
        });
        drawer.start();
        for (int i = 0; i < 40_000; i++) {
            ThemeStore.init(context);
        }
        drawing.set(false);
        drawer.join();
        assertEquals(0, others.get());
    }
}
