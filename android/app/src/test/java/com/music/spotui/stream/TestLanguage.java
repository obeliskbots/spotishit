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

import android.content.Context;
import java.util.Map;

/** Shows the app in another language, with a few texts that the test gives, in any package. */
public final class TestLanguage {
    private static final Lang.TableReader BUNDLED = Lang.bundledTable;

    private TestLanguage() {}

    /** Translates [texts], from the English text to the one on screen, as the language [tag]. */
    public static void use(Context context, String tag, Map<String, String> texts) {
        Lang.bundledTable = (c, wanted) -> SourceLanguageTables.INSTANCE.of(texts);
        Lang.load(context, Lang.DEFAULT);
        Lang.load(context, tag);
    }

    /** Goes back to English. */
    public static void reset(Context context) {
        Lang.load(context, Lang.DEFAULT);
        Lang.bundledTable = BUNDLED;
    }
}
