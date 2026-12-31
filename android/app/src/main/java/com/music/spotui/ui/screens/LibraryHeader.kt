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

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class,
)

package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.LibraryTitle
import com.music.spotui.vibes.PageStyles
import kotlinx.coroutines.delay

/** The open search of the library. Back closes it, as its arrow does. */
@Composable
internal fun LibrarySearchBarRow(
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    closeLabel: String,
    placeholderText: String,
    backIconSize: Dp = 23.dp,
    fieldHeight: Dp = 54.dp,
    placeholderSize: TextUnit = 15.sp,
    leadingIconSize: Dp = 21.dp,
    clearIconSize: Dp = 22.dp,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(enabled = searchActive, onBack = onCloseSearch)
    LaunchedEffect(searchActive) {
        if (searchActive) {
            kotlinx.coroutines.delay(130)
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }
    Row(
        Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryIconButton(label = closeLabel, onClick = onCloseSearch) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(backIconSize), tint = libraryHeaderColour())
        }
        val touches = remember { MutableInteractionSource() }
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f).height(fieldHeight).focusRequester(focusRequester),
            textStyle = LocalTextStyle.current.copy(color = ZiroTextPrimary),
            cursorBrush = SolidColor(ZiroRed),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            interactionSource = touches,
        ) { words ->
            TextFieldDefaults.DecorationBox(
                value = query,
                innerTextField = words,
                enabled = true,
                singleLine = true,
                visualTransformation = VisualTransformation.None,
                interactionSource = touches,
                placeholder = { Text(placeholderText, color = ZiroTextSecondary, fontSize = placeholderSize, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(leadingIconSize), tint = ZiroTextPrimary) },
                trailingIcon = {
                    AnimatedVisibility(visible = query.isNotBlank()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = Lang.t("Clear search"),
                            modifier = Modifier.size(clearIconSize).clickable(role = Role.Button) { onQueryChange("") },
                            tint = ZiroTextSecondary,
                        )
                    }
                },
                shape = LookUi.round(16f),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                    unfocusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                    cursorColor = ZiroRed,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                // The line stands in the middle of the field. With the usual space above and below,
                // large text would not fit in the field's height.
                contentPadding = TextFieldDefaults.contentPaddingWithoutLabel(top = 0.dp, bottom = 0.dp),
            )
        }
    }
}

@Composable
internal fun LibraryHeader(
    account: AccountModel,
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onOpenAccount: () -> Unit,
    onCreatePlaylist: () -> Unit,
) {
    val titleStyle = PageStyles.current.libraryTitle
    val colour = libraryHeaderColour()
    AnimatedContent(
        targetState = searchActive,
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(130)) },
        label = "library-search-header",
    ) { expanded ->
        if (expanded) {
            LibrarySearchBarRow(
                searchActive = searchActive,
                query = query,
                onQueryChange = onQueryChange,
                onCloseSearch = onCloseSearch,
                closeLabel = Lang.t("Close library search"),
                placeholderText = Lang.t("Search your library"),
            )
        } else {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                AnimatedPressable(
                    onClick = onOpenAccount,
                    label = Lang.t("Open account menu"),
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(5.dp)
                            .border(1.dp, ZiroOutline.copy(alpha = 0.56f), CircleShape)
                            .padding(2.dp)
                            .clip(CircleShape)
                            .themedBackground(ZiroSurfaceRaised, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (account.imageUrl.isNotBlank()) {
                            AccountAvatar(account.imageUrl, 34.dp)
                        } else {
                            Icon(
                                Icons.Default.Person,
                                contentDescription = null,
                                modifier = Modifier.size(21.dp),
                                tint = ZiroTextPrimary,
                            )
                        }
                    }
                }
                if (titleStyle == LibraryTitle.LARGE) {
                    Spacer(Modifier.weight(1f))
                } else {
                    LibraryTitleText(titleStyle, Lang.t("Your Library"), Modifier.weight(1f).padding(start = 8.dp, end = 6.dp), libraryTitleSize(titleStyle), plain = colour)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    LibraryIconButton(
                        label = Lang.t("Search your library"),
                        onClick = onOpenSearch,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_search_big),
                            contentDescription = null,
                            modifier = Modifier.size(23.dp),
                            tint = colour,
                        )
                    }
                    LibraryIconButton(
                        label = Lang.t("Create a playlist"),
                        onClick = onCreatePlaylist,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(26.dp),
                            tint = colour,
                        )
                    }
                }
            }
        }
    }
    // A large title has a line of its own under the buttons and leaves while the library is searched.
    AnimatedVisibility(
        visible = titleStyle == LibraryTitle.LARGE && !searchActive,
        enter = fadeIn(tween(220)) + expandVertically(tween(260)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(220)),
    ) {
        LibraryTitleText(LibraryTitle.LARGE, Lang.t("Your Library"), Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, bottom = 10.dp), libraryTitleSize(LibraryTitle.LARGE), plain = colour)
    }
}

@Composable
internal fun LibraryIconButton(
    label: String,
    onClick: () -> Unit,
    accent: Boolean = false,
    icon: @Composable () -> Unit,
) {
    AnimatedPressable(
        onClick = onClick,
        label = label,
        shape = CircleShape,
        modifier = Modifier.size(48.dp),
    ) {
        Box(
            Modifier.fillMaxSize()
                .themedBackground(if (accent) ZiroRed.copy(alpha = 0.16f) else Color.Transparent, CircleShape)
                .border(
                    if (accent) 1.dp else 0.dp,
                    if (accent) ZiroRed.copy(alpha = 0.34f) else Color.Transparent,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
    }
}

@Composable
private fun AccountAvatar(url: String, size: Dp) {
    GlideImage(
        requestBuilderTransform = LeanArtwork.transform,
        model = url,
        contentDescription = Lang.t("Account profile picture"),
        modifier = Modifier.size(size).clip(CircleShape),
        contentScale = ContentScale.Crop,
        loading = placeholder(artworkSkeleton()),
        failure = placeholder(ArtworkSkeleton.failed),
    )
}
