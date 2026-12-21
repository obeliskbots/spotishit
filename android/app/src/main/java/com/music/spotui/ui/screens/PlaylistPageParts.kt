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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.ListDownloadButton
import com.music.spotui.ui.components.SpotifyShuffleModeMenu
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.Locale

/*
 * The parts of a playlist page below its cover, laid out after the official app's own-playlist
 * page as measured on a phone: the owner line right under the title, a line with the playlist's
 * visibility and length, the control row (download and share on the left, shuffle and play on the
 * right), the row of tool chips, and the pieces of the page's Select mode.
 */

/** Size of the owner picture and of the round add-collaborator control in the owner line. */
private val OWNER_AVATAR = 23.dp

/** Height of a tool chip under the control row. */
private val CHIP_HEIGHT = 32.dp

/** The decelerating curve the page's small transitions use. */
internal val PageEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * The length of a list in the official app's short form: "95h 43min", or "43min" under an hour.
 * Blank when nothing has a known length.
 */
fun spotifyDurationText(durationMs: Long): String {
    if (durationMs <= 0L) return ""
    val totalMinutes = (durationMs / 60_000L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) "${hours}h ${minutes}min" else "${minutes}min"
}

/** The total length of [songs] in [spotifyDurationText] form. */
fun spotifyDurationText(songs: List<SongsModel>): String {
    var total = 0L
    for (song in songs) total += song.durationMs.coerceAtLeast(0)
    return spotifyDurationText(total)
}

/**
 * The colour of the page's filled pills (the active Select chip and the selection actions): the
 * cover's main colour held to a middle brightness and a moderate saturation, so white text on it
 * stays readable whatever the cover.
 */
internal fun playlistPillColor(palette: CoverPaletteColors): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(palette.primary.toArgb(), hsv)
    hsv[1] = hsv[1].coerceIn(0.35f, 0.72f)
    hsv[2] = hsv[2].coerceIn(0.42f, 0.56f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * The owner line under the title: the owner's picture (with the round add-collaborator control
 * before it when the listener may invite), then the owner's name. A playlist made by the service
 * shows the app's mark and "Made for you". The whole line opens the People sheet.
 */
@Composable
internal fun PlaylistOwnerLine(
    ownerName: String,
    ownerImage: String,
    madeForYou: Boolean,
    canInvite: Boolean,
    others: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        if (madeForYou) {
            SpotuiCircularLogo(Modifier.size(OWNER_AVATAR))
        } else {
            val overlap = 1.5.dp
            Box(Modifier.width(if (canInvite) OWNER_AVATAR * 2 - overlap else OWNER_AVATAR).height(OWNER_AVATAR)) {
                if (canInvite) {
                    Box(
                        Modifier
                            .size(OWNER_AVATAR)
                            .clip(CircleShape)
                            .background(ZiroTextPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(PlaylistGlyphs.Plus, contentDescription = Lang.t("Add collaborator"), tint = ZiroTextPrimary, modifier = Modifier.size(15.dp))
                    }
                }
                OwnerPicture(
                    image = ownerImage,
                    name = ownerName,
                    size = OWNER_AVATAR,
                    modifier = Modifier.offset(x = if (canInvite) OWNER_AVATAR - overlap else 0.dp),
                )
            }
        }
        val name = when {
            madeForYou -> Lang.t("Made for you")
            others == 1 -> Lang.t("{} and 1 other").replace("{}", ownerName.ifBlank { "Spotishit" })
            others > 1 -> Lang.t("{} and {} others").replaceFirst("{}", ownerName.ifBlank { "Spotishit" }).replaceFirst("{}", others.toString())
            else -> ownerName.ifBlank { "Spotishit" }
        }
        Text(
            text = name,
            modifier = Modifier.padding(start = 9.dp),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A round profile picture, or the first letter of [name] on the accent colour when there is none. */
@Composable
internal fun OwnerPicture(image: String, name: String, size: Dp, modifier: Modifier = Modifier) {
    if (image.isNotBlank()) {
        GlideImage(
            model = image,
            contentDescription = null,
            modifier = modifier.size(size).clip(CircleShape),
            contentScale = ContentScale.Crop,
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
        )
    } else {
        Box(
            modifier.size(size).clip(CircleShape).background(ZiroRed.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.trim().firstOrNull()?.toString()?.uppercase(Locale.ROOT) ?: "S",
                color = ZiroBackground,
                fontSize = (size.value * 0.46f).sp,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

/** What the small mark before the playlist's length says about who can open it. */
internal enum class PlaylistReach { PUBLIC, PRIVATE, SHARED, NONE }

/** The line under the owner: a globe, lock or people mark for the listener's own playlists, then the length. */
@Composable
internal fun PlaylistMetaLine(reach: PlaylistReach, text: String, modifier: Modifier = Modifier) {
    if (text.isBlank() && reach == PlaylistReach.NONE) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.height(18.dp)) {
        val mark = when (reach) {
            PlaylistReach.PUBLIC -> PlaylistGlyphs.PublicMark
            PlaylistReach.PRIVATE -> PlaylistGlyphs.Lock
            PlaylistReach.SHARED -> PlaylistGlyphs.People
            PlaylistReach.NONE -> null
        }
        if (mark != null) {
            Icon(
                mark,
                contentDescription = when (reach) {
                    PlaylistReach.PUBLIC -> Lang.t("Public playlist")
                    PlaylistReach.PRIVATE -> Lang.t("Private playlist")
                    else -> Lang.t("Collaborative playlist")
                },
                tint = ZiroTextSecondary,
                // The app font's digits sit low in their line, so the mark moves down to centre on them.
                modifier = Modifier.offset(y = 2.5.dp).size(15.dp),
            )
            // The lock and globe leave a little of their box empty, so they get a little more room.
            if (text.isNotBlank()) Spacer(Modifier.width(if (reach == PlaylistReach.SHARED) 7.dp else 8.dp))
        }
        if (text.isNotBlank()) {
            Text(text, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The control row of a playlist: download and share side by side on the left, the shuffle mode
 * and the round play control on the right. The play control hands over to the top bar through
 * [collapse] as the list scrolls. Without [showShare] the share control is left out, as on
 * Liked Songs; without [showDownload] the download control is left out too, as on the lists of
 * songs already kept on the phone.
 */
@Composable
internal fun PlaylistControlRow(
    songs: List<SongsModel>,
    downloaded: Boolean,
    playing: Boolean,
    shuffleMode: SpotifyShuffleMode,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onPlay: () -> Unit,
    collapse: PlaylistCollapse?,
    modifier: Modifier = Modifier,
    downloadDescription: String = "Download playlist",
    previewCover: String? = null,
    onPreview: (() -> Unit)? = null,
    showShare: Boolean = true,
    showDownload: Boolean = true,
) {
    val preview = onPreview != null && previewCover != null
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // The first mark lines up with the text above it, 16 dp from the edge: the previews
        // thumbnail, or else the download ring's glyph.
        modifier = modifier.fillMaxWidth().height(PLAY_CONTROL).padding(start = if (preview) 16.dp else 6.dp, end = 20.dp),
    ) {
        if (preview) {
            PreviewStack(cover = previewCover.orEmpty(), onClick = onPreview!!)
            Spacer(Modifier.width(10.dp))
        }
        if (showDownload) Box(
            Modifier
                .size(44.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDownload,
                ),
            contentAlignment = Alignment.Center,
        ) {
            ListDownloadButton(
                songs = songs,
                downloaded = downloaded,
                onClick = onDownload,
                contentDescription = downloadDescription,
                // A 28 dp mark draws a 22 dp ring at full strength, the size of the official app's.
                size = 28.dp,
                idleTint = ZiroTextSecondary,
                accent = ZiroRed,
                ringAlpha = 1f,
            )
        }
        if (showShare) {
            Spacer(Modifier.width(4.dp))
            PressableIcon(PlaylistGlyphs.Share, Lang.t("Share"), size = 27.dp, onClick = onShare)
        }
        Spacer(Modifier.weight(1f))
        SpotifyShuffleModeMenu(mode = shuffleMode, onModeChange = onShuffleModeChange, size = 26.dp)
        Spacer(Modifier.width(16.dp))
        PlaylistPlayCircle(
            playing = playing,
            modifier = Modifier
                .collapsePlayAnchor(collapse)
                .semantics {
                    contentDescription = if (playing) "Pause" else "Play"
                    role = Role.Button
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlay,
                ),
        )
    }
}

/**
 * The previews thumbnail of the control row, drawn like the official app's: [cover] (the first
 * song's) on a 28 by 40 dp card with a light border, and a second card tilted 6 degrees behind it
 * that shows on the right. [onClick] opens the playlist's previews.
 */
@Composable
internal fun PreviewStack(cover: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, tween(90), label = "preview press")
    val description = Lang.t("Previews")
    Box(
        modifier
            .size(width = 36.dp, height = 40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .drawBehind {
                // The card behind shows only to the right of the front card, past a thin gap.
                val front = 28.dp.toPx()
                val gap = 1.6.dp.toPx()
                val w = 24.dp.toPx()
                val h = 30.dp.toPx()
                val left = 31.8.dp.toPx() - w
                val top = 3.7.dp.toPx()
                clipRect(left = front + gap) {
                    rotate(6f, pivot = Offset(left + w / 2f, top + h / 2f)) {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.66f), Color.White.copy(alpha = 0.46f)),
                                startY = top,
                                endY = top + h,
                            ),
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = CornerRadius(3.dp.toPx()),
                        )
                    }
                }
            },
    ) {
        Box(
            Modifier
                .size(width = 28.dp, height = 40.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color.White.copy(alpha = 0.8f))
                .padding(1.8.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(Color.Black),
        ) {
            if (cover.isNotBlank()) {
                GlideImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** An icon in a 44 dp touch area that dims and shrinks slightly while it is pressed. */
@Composable
internal fun PressableIcon(icon: ImageVector, description: String, size: Dp, tint: Color = ZiroTextSecondary, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(90), label = "icon press")
    Box(
        Modifier
            .size(44.dp)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable(interactionSource = source, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (pressed) tint.copy(alpha = tint.alpha * 0.7f) else tint,
            modifier = Modifier.size(size).graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

/** One chip of the tool row: its label, its mark, whether it is switched on, and its action. */
internal data class PlaylistTool(
    val label: String,
    val icon: ImageVector,
    val on: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * The tool chips under the control row (Add, Edit, Name & details, Sort, Select), small grey
 * pills that scroll sideways. A chip that is switched on fills with [onColor].
 */
@Composable
internal fun PlaylistToolChips(
    tools: List<PlaylistTool>,
    onColor: Color,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
) {
    if (tools.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp),
    ) {
        tools.forEach { tool -> ToolChip(tool, onColor) }
    }
}

/**
 * The tool chips held under the top bar once the header's own row reaches it
 * ([PlaylistCollapse.toolsPinned]), on a strip of the page colour, as in the official app. The
 * two rows share [scroll], so the chips stay where the listener left them. The strip takes the
 * taps that land on it, and a vertical drag on it scrolls the list.
 */
@Composable
internal fun PinnedToolChips(
    collapse: PlaylistCollapse,
    tools: List<PlaylistTool>,
    onColor: Color,
    scroll: ScrollState,
) {
    val pinned by remember(collapse) { derivedStateOf { collapse.toolsPinned() } }
    if (!pinned || tools.isEmpty()) return
    Box(
        Modifier
            .fillMaxWidth()
            .offset { IntOffset(0, collapse.barBottom.roundToInt()) }
            .background(pageBackground())
            .scrollable(collapse.listState, Orientation.Vertical, reverseDirection = true)
            .padding(vertical = TOOLS_GAP),
    ) {
        PlaylistToolChips(tools, onColor, scroll = scroll)
    }
}

@Composable
private fun ToolChip(tool: PlaylistTool, onColor: Color) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, tween(90), label = "chip press")
    val fill by animateColorAsState(if (tool.on) onColor else ZiroSurfaceRaised, tween(120), label = "chip fill")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(CHIP_HEIGHT)
            .clip(RoundedCornerShape(50))
            .background(fill)
            .semantics { role = Role.Button }
            .clickable(interactionSource = source, indication = null, onClick = tool.onClick)
            .padding(start = 11.dp, end = 14.dp),
    ) {
        Icon(tool.icon, contentDescription = null, tint = if (tool.on) Color.White else ZiroTextPrimary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(tool.label, color = if (tool.on) Color.White else ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The square check box of a row in Select mode: an outline, or filled with the accent and a check. */
@Composable
internal fun SelectionBox(checked: Boolean, modifier: Modifier = Modifier) {
    val fill by animateColorAsState(if (checked) ZiroRed else Color.Transparent, tween(110), label = "check fill")
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier
            .size(16.dp)
            .clip(shape)
            .background(fill)
            .then(if (checked) Modifier else Modifier.border(1.5.dp, ZiroTextSecondary, shape)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(PlaylistGlyphs.Check, contentDescription = null, tint = ZiroBackground, modifier = Modifier.size(13.dp))
    }
}

/**
 * The actions of Select mode, floating above the mini player once a song is checked: a round
 * close control, then Add to playlist, Add to queue and, for playlists the listener may change,
 * Remove, as pills in the playlist's colour.
 */
@Composable
internal fun PlaylistSelectionBar(
    visible: Boolean,
    color: Color,
    canRemove: Boolean,
    onClose: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onAddToQueue: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)) + slideInVertically(tween(200, easing = PageEase)) { it / 2 },
        exit = fadeOut(tween(110)) + slideOutVertically(tween(150)) { it / 2 },
        modifier = modifier,
    ) {
        // Sizes follow the official app's bar (a 32 dp close control and 32 dp pills); the row
        // scrolls when a wide font or a long translation does not fit the screen.
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(color)
                    .semantics {
                        contentDescription = Lang.t("Close")
                        role = Role.Button
                    }
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            SelectionPill(Lang.t("Add to playlist"), color, onAddToPlaylist)
            SelectionPill(Lang.t("Add to queue"), color, onAddToQueue)
            if (canRemove) SelectionPill(Lang.t("Remove"), color, onRemove)
        }
    }
}

@Composable
private fun SelectionPill(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** One person on the People sheet: their name and picture, and how many of the songs they added. */
internal data class PlaylistPerson(val name: String, val image: String, val songs: Int, val owner: Boolean)

/**
 * The People sheet opened from the owner line: Add collaborator for the owner, then the owner and
 * everyone else who added songs, each with the number of songs they added.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistPeopleSheet(
    people: List<PlaylistPerson>,
    canInvite: Boolean,
    onInvite: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                Lang.t("People"),
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            HorizontalDivider(color = ZiroSurfaceRaised)
            Spacer(Modifier.height(6.dp))
            if (canInvite) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onInvite).padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(ZiroTextPrimary.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(PlaylistGlyphs.Plus, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
                    }
                    Text(Lang.t("Add collaborator"), modifier = Modifier.padding(start = 14.dp), color = ZiroTextPrimary, fontSize = 16.sp)
                }
            }
            people.forEach { person ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    OwnerPicture(person.image, person.name, 48.dp)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(person.name.ifBlank { "Spotishit" }, color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val count = if (person.songs == 1) Lang.t("1 song") else Lang.t("{} songs").replace("{}", person.songs.toString())
                        Text(
                            if (person.owner) Lang.t("Owner") + " • " + count else count,
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Outline marks for the playlist page, its tool chips and its option sheet, drawn on a 24-unit
 * grid with round line ends so they match the thin marks of the official app.
 */
internal object PlaylistGlyphs {
    private fun glyph(name: String, width: Float = 1.7f, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    // Marks shared with the other option sheets and tools of the app.
    val Plus: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Plus
    val Lines: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Lines
    val Pencil: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Pencil
    val Sort: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Sort
    val Share: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Share
    val Download: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Download
    val PlusCircle: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.PlusCircle
    val AddToList: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.PlusCircle
    val Queue: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.AddToQueue
    val PersonPlus: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.PersonPlus
    val Globe: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Globe
    val CoverArt: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.CoverArt
    val Trash: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Trash
    val Library: ImageVector get() = com.music.spotui.ui.components.MenuGlyphs.Checked

    val Select: ImageVector by lazy {
        glyph("Select", 2f) {
            moveTo(3.5f, 7f); lineTo(5.5f, 9f); lineTo(9f, 5.3f)
            moveTo(12.5f, 7f); lineTo(20.5f, 7f)
            moveTo(4f, 14.5f); lineTo(8.5f, 14.5f); lineTo(8.5f, 19f); lineTo(4f, 19f); close()
            moveTo(12.5f, 16.8f); lineTo(20.5f, 16.8f)
        }
    }

    val Check: ImageVector by lazy {
        glyph("Check", 2.6f) {
            moveTo(5f, 12.5f); lineTo(9.5f, 17f); lineTo(19f, 7.5f)
        }
    }

    val People: ImageVector by lazy {
        glyph("People", 1.6f) {
            moveTo(12.2f, 8f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, -6.4f, 0f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, 6.4f, 0f)
            moveTo(2.5f, 19.5f)
            curveTo(2.8f, 15.8f, 5.4f, 13.8f, 9f, 13.8f)
            curveTo(12.6f, 13.8f, 15.2f, 15.8f, 15.5f, 19.5f)
            moveTo(15.5f, 5.2f)
            arcToRelative(3f, 3f, 0f, false, true, 0f, 5.8f)
            moveTo(17.8f, 13.9f)
            curveTo(20f, 14.6f, 21.3f, 16.6f, 21.5f, 19.5f)
        }
    }

    /**
     * The private playlist mark, drawn after the official app's: a solid padlock body with a
     * rounded shackle above it, about 12 by 14 dp at the 15 dp size the meta line uses.
     */
    val Lock: ImageVector by lazy {
        ImageVector.Builder("Lock", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2.9f, strokeLineCap = StrokeCap.Butt) {
                moveTo(7.45f, 11.2f)
                lineTo(7.45f, 6.9f)
                arcTo(4.55f, 4.55f, 0f, false, true, 16.55f, 6.9f)
                lineTo(16.55f, 11.2f)
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(3.7f, 10.6f)
                lineTo(20.3f, 10.6f)
                arcTo(1.6f, 1.6f, 0f, false, true, 21.9f, 12.2f)
                lineTo(21.9f, 21.5f)
                arcTo(1.6f, 1.6f, 0f, false, true, 20.3f, 23.1f)
                lineTo(3.7f, 23.1f)
                arcTo(1.6f, 1.6f, 0f, false, true, 2.1f, 21.5f)
                lineTo(2.1f, 12.2f)
                arcTo(1.6f, 1.6f, 0f, false, true, 3.7f, 10.6f)
                close()
            }
        }.build()
    }

    /**
     * The public playlist mark, drawn after the official app's: a circle about 13.5 dp across at the
     * 15 dp size the meta line uses, with one equator and one oval meridian, in a heavier line than
     * the menu's globe.
     */
    val PublicMark: ImageVector by lazy {
        ImageVector.Builder("PublicMark", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round) {
                moveTo(21.85f, 12f)
                arcTo(9.85f, 9.85f, 0f, true, true, 2.15f, 12f)
                arcTo(9.85f, 9.85f, 0f, true, true, 21.85f, 12f)
                moveTo(12f, 2.15f)
                arcTo(2.6f, 9.85f, 0f, false, false, 12f, 21.85f)
                arcTo(2.6f, 9.85f, 0f, false, false, 12f, 2.15f)
                moveTo(2.15f, 12f)
                lineTo(21.85f, 12f)
            }
        }.build()
    }


}
