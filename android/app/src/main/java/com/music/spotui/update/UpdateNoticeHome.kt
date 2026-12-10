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

package com.music.spotui.update

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Places the update card inline in the Home feed, below the greeting and filter row. The card
 * takes no height while no newer version is offered.
 */
@Composable
fun UpdateNoticeCard() {
    AndroidView(
        factory = { context -> UpdateNotice.card(context) },
        modifier = Modifier.fillMaxWidth(),
    )
}
