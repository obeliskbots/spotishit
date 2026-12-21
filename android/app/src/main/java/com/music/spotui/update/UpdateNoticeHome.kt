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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Places the update card inline in the Home feed, below the greeting and filter row. No Android
 * View hierarchy is inflated while no newer version is offered.
 */
@Composable
fun UpdateNoticeCard() {
    var offered by remember { mutableStateOf(UpdateNotice.hasOffer()) }
    DisposableEffect(Unit) {
        val listener = Runnable { offered = UpdateNotice.hasOffer() }
        UpdateNotice.addOfferListener(listener)
        offered = UpdateNotice.hasOffer()
        onDispose { UpdateNotice.removeOfferListener(listener) }
    }
    if (!offered) return
    AndroidView(
        factory = { context -> UpdateNotice.card(context) },
        modifier = Modifier.fillMaxWidth(),
    )
}
