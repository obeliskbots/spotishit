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

package com.music.spotui.stream

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/** The Home card that invites the listener to support the project, on the launches [GithubNudge] picks for it. */
fun LazyListScope.supportCard() {
    val stage = GithubNudge.dueStage()
    if (stage == GithubNudge.NONE) return
    val name = if (stage == GithubNudge.DISCORD) "spotishit-discord-nudge" else "spotishit-github-nudge"
    // The card is a platform view that takes the colours and fonts once, so a new look makes a new card.
    item("$name-${Restyle.count()}") {
        AndroidView(factory = { context -> GithubNudge.build(context, stage) }, modifier = Modifier.fillMaxWidth())
    }
}
