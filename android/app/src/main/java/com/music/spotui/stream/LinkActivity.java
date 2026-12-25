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

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Opens Spotify item links (open.spotify.com) in the app. It runs in a task of its own that ends with
 * it: a task keeps the intent that started it, and Android answers the same intent by showing that
 * task again, so in the app's own task the same link would open only once.
 */
public final class LinkActivity extends Activity {
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if ((getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            // The app's task in Recents, started by a link in version 2.2.1 or older. That link was opened then.
            AppLinks.showApp(this);
            return;
        }
        LinkPolicy link = Intent.ACTION_VIEW.equals(getIntent().getAction()) ? LinkPolicy.parse(getIntent().getDataString()) : null;
        if (link == null) { FrameworkTasks.message(this, "Couldn't open this link"); finish(); return; }
        AppLinks.open(this, link);
    }
}
