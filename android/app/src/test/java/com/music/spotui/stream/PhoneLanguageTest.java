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
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.content.Context;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The language that is suggested for the phone, and a change of language while texts are drawn. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class PhoneLanguageTest {
    private static final List<String[]> LANGUAGES = List.of(
            new String[] {"en", "English"},
            new String[] {"id", "Bahasa Indonesia"},
            new String[] {"pt-BR", "Português (Brasil)"},
            new String[] {"zh-CN", "简体中文"},
            new String[] {"zh-TW", "繁體中文"});

    private final Context context = RuntimeEnvironment.getApplication();
    private final Locale defaultLocale = Locale.getDefault();

    @After
    public void tearDown() {
        TestLanguage.reset(context);
        Locale.setDefault(defaultLocale);
    }

    private static String closest(String phone) {
        return Lang.closest(Locale.forLanguageTag(phone), LANGUAGES);
    }

    @Test
    public void chineseIsChosenByItsScript() {
        assertEquals("zh-TW", closest("zh-Hant-TW"));
        assertEquals("zh-TW", closest("zh-Hant-HK"));
        assertEquals("zh-TW", closest("zh-HK"));
        assertEquals("zh-TW", closest("zh-TW"));
        assertEquals("zh-CN", closest("zh-Hans-SG"));
        assertEquals("zh-CN", closest("zh-CN"));
        assertEquals("zh-CN", closest("zh"));
    }

    @Test
    public void otherLanguagesAreFoundWithoutTheirRegion() {
        assertEquals("id", closest("id-ID"));
        assertEquals("id", Lang.closest(new Locale("in", "ID"), LANGUAGES));
        assertEquals("en", closest("en-GB"));
        assertEquals("pt-BR", closest("pt-PT"));
        assertNull(closest("fi-FI"));
    }

    @Test
    public void aTextOfTheLanguageBeforeIsNotKept() throws Exception {
        // A list this long takes some milliseconds, so the language changes in the middle of it.
        int parts = 20_000;
        String english = String.join(", ", Collections.nCopies(parts, "Home"));
        String spanish = String.join(", ", Collections.nCopies(parts, "Inicio"));
        String german = String.join(", ", Collections.nCopies(parts, "Start"));
        for (int round = 0; round < 20; round++) {
            TestLanguage.use(context, "es", Map.of("Home", "Inicio"));
            assertEquals(spanish, Lang.view(english));
            TestLanguage.use(context, "es", Map.of("Home", "Inicio"));
            CountDownLatch drawing = new CountDownLatch(1);
            Thread drawer = new Thread(() -> {
                drawing.countDown();
                Lang.view(english);
            });
            drawer.start();
            drawing.await();
            Thread.sleep(round % 4);
            TestLanguage.use(context, "de", Map.of("Home", "Start"));
            drawer.join();
            assertEquals(german, Lang.view(english));
        }
    }
}
