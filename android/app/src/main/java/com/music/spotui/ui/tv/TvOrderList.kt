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

package com.music.spotui.ui.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.ui.extensions.DragHandle
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextSecondary

/** One entry of a [TvOrderList]; [id] stays the same wherever it stands. */
internal class TvOrderItem(val id: String, val title: String, val subtitle: String)

/**
 * A numbered list whose order is changed with the remote control: OK picks the focused row up, Up
 * and Down move it, and OK or Back puts it down. Leaving the row by any other way puts it down too.
 * [onMove] saves a move and returns whether it was made; a row that cannot go further stays.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvOrderList(items: List<TvOrderItem>, onMove: (from: Int, to: Int) -> Boolean) {
    var held by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { index, item ->
            key(item.id) {
                val up = held == item.id
                val view = remember { BringIntoViewRequester() }
                // The focus moves with the row, so the page does not scroll to it by itself.
                LaunchedEffect(index) { if (up) view.bringIntoView() }
                TvFocusableSurface(
                    onClick = { held = if (up) null else item.id },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = ZiroSurfaceRaised.copy(alpha = 0.65f),
                    focusedContainerColor = if (up) AppPalette else ZiroSurfaceRaised,
                    focusedBorderColor = Color.White,
                    focusedScale = 1.02f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(view)
                        .onFocusChanged { if (!it.hasFocus && held == item.id) held = null }
                        .onPreviewKeyEvent { event ->
                            val step = when (event.key) {
                                Key.DirectionUp -> -1
                                Key.DirectionDown -> 1
                                Key.Back, Key.Escape -> 0
                                else -> return@onPreviewKeyEvent false
                            }
                            if (held != item.id) return@onPreviewKeyEvent false
                            // Back acts when it is released, so its press is kept from the page too.
                            if (step == 0) {
                                if (event.type == KeyEventType.KeyUp) held = null
                            } else if (event.type == KeyEventType.KeyDown) {
                                onMove(index, index + step)
                            }
                            true
                        },
                ) { focused ->
                    val text = if (focused && up) ZiroBackground else Color.White
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text("${index + 1}. ${item.title}", color = text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(item.subtitle, color = if (focused && up) text.copy(alpha = 0.75f) else ZiroTextSecondary, fontSize = 13.sp)
                        }
                        if (focused) DragHandle(text, Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
