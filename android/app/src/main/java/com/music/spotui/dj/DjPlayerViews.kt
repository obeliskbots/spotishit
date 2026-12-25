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

package com.music.spotui.dj

import androidx.compose.runtime.Composable
import androidx.compose.ui.viewinterop.AndroidView

/** The DJ's spoken line and its button on Now Playing. Both are empty while the DJ is off. */
@Composable
fun DjPlayerViews() {
    AndroidView(factory = { context ->
        DjEngine.get(context)
        DjTalkView(context)
    })
    AndroidView(factory = { context ->
        DjEngine.get(context)
        DjPillView(context)
    })
}
