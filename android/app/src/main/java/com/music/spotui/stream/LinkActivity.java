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

/** Framework component for link activity. */
public final class LinkActivity extends Activity {
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinkPolicy link = Intent.ACTION_VIEW.equals(getIntent().getAction()) ? LinkPolicy.parse(getIntent().getDataString()) : null;
        if (link == null) { FrameworkTasks.message(this, "This link is not supported by Spotishit."); finish(); return; }
        AppLinks.open(this, link);
    }
}
