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
package com.music.spotui.downloads

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** The search of the sheet and the filters that hold songs, each with their number; [chosen] is filled with the accent. */
@Composable
internal fun FilterRow(filters: Map<DownloadFilter, Int>, chosen: DownloadFilter, onSearch: () -> Unit, choose: (DownloadFilter) -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth().background(ZiroSurface),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item("search") {
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(ZiroSurfaceRaised).clickable(role = Role.Button, onClick = onSearch),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Search, Lang.t("Search"), Modifier.size(19.dp), ZiroTextPrimary) }
        }
        items(filters.keys.toList(), key = { it }) { filter ->
            val on = filter == chosen
            val fill by animateColorAsState(if (on) ZiroRed else ZiroSurfaceRaised, tween(120), label = "filter fill")
            val ink = if (on) onAccent() else ZiroTextPrimary
            Row(
                Modifier
                    .animateItem()
                    .heightIn(min = 32.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .choice(on)
                    .clickable(role = Role.Tab) { choose(filter) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DownloadText(Lang.t(filter.label), 13.sp, color = ink, weight = FontWeight.Medium)
                DownloadText(filters[filter].toString(), 13.sp, Modifier.padding(start = 6.dp), ink.copy(alpha = 0.7f))
            }
        }
    }
}

/** The search field that takes the place of the filters. It has the focus as soon as it is there. */
@Composable
internal fun SheetSearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier
            .fillMaxWidth()
            .background(ZiroSurface)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(CircleShape)
            .background(ZiroSurfaceRaised)
            .heightIn(min = 40.dp)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, Modifier.size(20.dp), ZiroTextSecondary)
        Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) DownloadText(Lang.t("Search"), 15.sp, color = ZiroTextSecondary)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp),
                cursorBrush = SolidColor(ZiroRed),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Close, Lang.t("Close search"), Modifier.size(20.dp), ZiroTextSecondary) }
    }
}
