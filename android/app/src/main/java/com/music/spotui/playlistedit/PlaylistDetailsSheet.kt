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

package com.music.spotui.playlistedit

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.playlistedit.cover.CoverEditor
import com.music.spotui.playlistedit.cover.CoverIcons
import com.music.spotui.playlistedit.cover.CoverSession
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.create.BottomCardDialog
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insideWindow
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// The Name & details sheet rises on a short decelerating curve and leaves on a shorter
// accelerating one, as the official app's sheets do (measured frame by frame on a phone).
private val SheetEnter = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val SheetExit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** What the Name & details sheet of [target] holds: the fields as they are typed, and what is under way. */
@Stable
private class PlaylistDetails(private val context: Context, val target: PlaylistEdit.Target) {
    var title by mutableStateOf(TextFieldValue(target.name, TextRange(target.name.length)))
    var about by mutableStateOf(target.description)

    /** The picture chosen for the playlist: as it is sent, and as it is shown. */
    var picture by mutableStateOf<Pair<ByteArray, Bitmap>?>(null)

    /** The chosen photo is being read. */
    var preparing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var deleting by mutableStateOf(false)
        private set
    var changingVisibility by mutableStateOf(false)
        private set
    var role by mutableStateOf(PlaylistEdit.knownRole(target.id))
        private set
    var visibility by mutableStateOf(PlaylistEdit.knownVisibility(target.id))
        private set

    val name: String get() = title.text.trim()
    val busy: Boolean get() = saving || deleting
    val canSave: Boolean by derivedStateOf {
        val changed = name.isNotEmpty() && (picture != null || name != target.name || about.trim() != target.description.trim())
        changed && !preparing && !saving
    }

    /** Reads what the listener may do with the playlist, unless that is known. */
    suspend fun readRights() {
        if (role == null) role = PlaylistEdit.role(context, target.id)
        if (visibility == null && role == PlaylistRole.OWNER) visibility = PlaylistEdit.visibility(context, target.id)
    }

    /** Cuts the photo to a square and takes it as the picture. */
    fun choosePhoto(uri: Uri, scope: CoroutineScope) {
        preparing = true
        scope.launch {
            val prepared = PlaylistEdit.prepareCover(context, uri)
            preparing = false
            if (prepared == null) AppNotice.error(Lang.t("Couldn't read that picture")) else picture = prepared
        }
    }

    /** Saves the fields and calls [done], or says why that failed. */
    fun save(scope: CoroutineScope, done: () -> Unit) {
        saving = true
        scope.launch {
            val problem = PlaylistEdit.save(context, target, name, about.trim(), picture?.first)
            saving = false
            if (problem == null) done() else AppNotice.error(Lang.t(problem))
        }
    }

    /** Makes the playlist public or private. A name, description or picture typed but not yet saved is saved first. */
    fun setPublic(makePublic: Boolean, scope: CoroutineScope) {
        val pending = if (canSave) Triple(name, about.trim(), picture?.first) else null
        changingVisibility = true
        scope.launch {
            try {
                if (pending != null) {
                    val problem = PlaylistEdit.save(context, target, pending.first, pending.second, pending.third)
                    if (problem != null) {
                        AppNotice.error(Lang.t(problem))
                        return@launch
                    }
                }
                PlaylistEdit.setPublic(context, target.id, makePublic)
            } finally {
                changingVisibility = false
            }
        }
    }

    fun delete(scope: CoroutineScope, done: () -> Unit) {
        deleting = true
        scope.launch {
            val ok = PlaylistEdit.delete(context, target.id)
            deleting = false
            if (ok) done()
        }
    }
}

/**
 * The Name & details sheet for a playlist the listener owns, laid out like the official app's: a
 * bar with Cancel, the title and Save; the picture with a pencil (a photo cut to a square, or a
 * cover made in the cover art editor) beside the name and description fields; then Make private
 * or Make public, and Delete playlist. The sheet rises from the bottom over a dimmed page and
 * moves above the keyboard while a field is edited. Visibility changes and deletion run in
 * [hostScope], so they finish even if the sheet is closed first.
 */
@Composable
internal fun PlaylistEditorPage(target: PlaylistEdit.Target, hostScope: CoroutineScope) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val details = remember(target.id) { PlaylistDetails(context, target) }
    var choosingCover by remember { mutableStateOf(false) }
    var designingCover by remember { mutableStateOf(false) }
    var coverDesign by remember { mutableStateOf<CoverSession?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(target.id) { details.readRights() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) details.choosePhoto(uri, scope)
    }

    // The scrim fades in over 150 ms while the sheet rises over 240 ms; closing takes 170 ms.
    val scrim = remember { Animatable(0f) }
    val rise = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        launch { scrim.animateTo(1f, tween(150, easing = LinearEasing)) }
        rise.animateTo(1f, tween(240, easing = SheetEnter))
    }

    fun close() {
        if (closing) return
        closing = true
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        scope.launch {
            launch { scrim.animateTo(0f, tween(150, easing = LinearEasing)) }
            rise.animateTo(0f, tween(170, easing = SheetExit))
            PlaylistEdit.closeEdit()
        }
    }

    Dialog(
        onDismissRequest = { if (!details.busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        QuietDialogWindow()
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = 0.6f * scrim.value) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (!details.busy) close() }
                .imePadding(),
        ) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .insideWindow()
                    .fillMaxWidth()
                    .graphicsLayer { translationY = (1f - rise.value) * size.height }
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(ZiroSurface)
                    // Taps on the sheet itself do not close it.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding()
                    .padding(top = 24.dp, bottom = 2.dp),
            ) {
                DetailsBar(details, onCancel = ::close) {
                    if (details.canSave) {
                        keyboard?.hide()
                        details.save(scope, ::close)
                    }
                }
                Spacer(Modifier.height(32.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    PlaylistPicture(details) { choosingCover = true }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        NameField(details)
                        Spacer(Modifier.height(16.dp))
                        AboutField(details)
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (PlaylistEditLogic.offersVisibilityChange(details.role, details.visibility)) {
                    val makePublic = details.visibility == PlaylistVisibility.PRIVATE
                    DetailsRow(
                        icon = if (makePublic) MenuGlyphs.Globe else MenuGlyphs.Lock,
                        label = Lang.t(if (makePublic) "Make public" else "Make private"),
                        working = details.changingVisibility,
                        enabled = !details.busy && !details.changingVisibility,
                    ) {
                        // As in the official app, the sheet closes at once and the playlist page
                        // shows the new visibility; the change finishes in the host's scope.
                        details.setPublic(makePublic, hostScope)
                        close()
                    }
                }
                if (details.role == PlaylistRole.OWNER) {
                    DetailsRow(
                        icon = PlaylistGlyphs.Trash,
                        label = Lang.t("Delete playlist"),
                        working = details.deleting,
                        enabled = !details.busy,
                    ) { confirmDelete = true }
                }
            }
        }
        if (confirmDelete) {
            DeleteQuestion(target.name, onDismiss = { confirmDelete = false }) {
                confirmDelete = false
                details.delete(hostScope, ::close)
            }
        }
    }
    if (choosingCover) {
        CoverChoiceSheet(
            onPhoto = {
                choosingCover = false
                runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    .onFailure { AppNotice.error(Lang.t("No photo picker available")) }
            },
            onDesign = {
                choosingCover = false
                keyboard?.hide()
                designingCover = true
            },
            onDismiss = { choosingCover = false },
        )
    }
    if (designingCover) {
        CoverEditor(
            title = details.name.ifBlank { target.name },
            coverUrl = target.cover,
            artwork = target.artwork,
            resume = coverDesign,
            onCancel = { designingCover = false },
            onSave = { result ->
                details.picture = result.jpeg to result.preview
                coverDesign = result.session
                designingCover = false
                true
            },
        )
    }
}

/** The bar of the sheet: Cancel, the title, and Save, which is a spinner while the fields are saved. */
@Composable
private fun DetailsBar(details: PlaylistDetails, onCancel: () -> Unit, onSave: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(48.dp)) {
        Text(
            Lang.t("Cancel"),
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clickable(enabled = !details.busy, interactionSource = remember { MutableInteractionSource() }, indication = null) { onCancel() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        )
        Text(
            Lang.t("Name & details"),
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center),
        )
        // Save ends 35 dp from the edge, where the official app places it.
        Box(Modifier.align(Alignment.CenterEnd).padding(end = 23.dp), contentAlignment = Alignment.Center) {
            if (details.saving) {
                CircularProgressIndicator(
                    color = ZiroTextPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.padding(horizontal = 12.dp).size(20.dp),
                )
            } else {
                val saveTint by animateColorAsState(
                    if (details.canSave) ZiroRed else ZiroRed.copy(alpha = 0.3f),
                    tween(160),
                    label = "details save tint",
                )
                Text(
                    Lang.t("Save"),
                    color = saveTint,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable(enabled = details.canSave, interactionSource = remember { MutableInteractionSource() }, indication = null) { onSave() }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** The picture of the playlist, or the one chosen for it, with a pencil. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PlaylistPicture(details: PlaylistDetails, onClick: () -> Unit) {
    Box(
        Modifier
            .size(112.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(ZiroSurfaceRaised)
            .clickable(enabled = !details.busy && !details.preparing) { onClick() }
            .semantics { contentDescription = Lang.t("Change picture") },
        contentAlignment = Alignment.Center,
    ) {
        val chosen = details.picture?.second
        val cover = details.target.cover
        when {
            chosen != null -> Image(chosen.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            cover.isNotBlank() -> GlideImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = LeanArtwork.transform, modifier = Modifier.fillMaxSize())
            else -> Icon(CoverIcons.Image, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(36.dp))
        }
        if (details.preparing) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
        } else {
            // A soft shade behind the pencil keeps it legible on light pictures.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 15.dp)
                    .size(24.dp)
                    .drawBehind {
                        drawCircle(
                            Brush.radialGradient(
                                listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent),
                                center = Offset(size.width / 2f, size.height / 2f),
                                radius = size.width,
                            ),
                            radius = size.width,
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(PlaylistGlyphs.Pencil, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun NameField(details: PlaylistDetails) = BasicTextField(
    value = details.title,
    onValueChange = { if (it.text.length <= maxOf(100, details.title.text.length)) details.title = it },
    singleLine = true,
    enabled = !details.busy,
    cursorBrush = SolidColor(ZiroTextPrimary),
    textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 16.sp),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    modifier = Modifier.fillMaxWidth(),
    decorationBox = { inner ->
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(ZiroSurfaceSoft)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (details.title.text.isEmpty()) Text(Lang.t("Name"), color = ZiroTextSecondary, fontSize = 16.sp)
            inner()
        }
    },
)

@Composable
private fun AboutField(details: PlaylistDetails) = BasicTextField(
    value = details.about,
    onValueChange = { if (it.length <= maxOf(300, details.about.length)) details.about = it },
    enabled = !details.busy,
    cursorBrush = SolidColor(ZiroTextPrimary),
    textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp, lineHeight = 20.sp),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    modifier = Modifier.fillMaxWidth(),
    decorationBox = { inner ->
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 78.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(ZiroSurfaceSoft)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (details.about.isEmpty()) Text(Lang.t("Add description"), color = ZiroTextSecondary, fontSize = 16.sp)
            inner()
        }
    },
)

/** Asks before the playlist [name] is deleted. */
@Composable
private fun DeleteQuestion(name: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurfaceRaised,
        title = {
            Text(
                Lang.format("Delete {}?", name.ifBlank { Lang.t("this playlist") }),
                color = ZiroTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = { Text(Lang.t("The playlist is removed from your account."), color = ZiroTextSecondary) },
        confirmButton = {
            TextButton(onClick = onDelete) { Text(Lang.t("Delete"), color = ZiroRed, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Lang.t("Cancel"), color = ZiroTextPrimary)
            }
        },
    )
}

/** One action row of the Name & details sheet: a 24 dp mark and a label, with a spinner while it runs. */
@Composable
private fun DetailsRow(icon: ImageVector, label: String, working: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(9.dp))
        Text(label, color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (working) CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
    }
}

/**
 * The choice shown when the playlist picture is tapped: a photo from the device or a cover made in
 * the cover art editor. A card slides up from the bottom; a tap outside it closes it.
 */
@Composable
private fun CoverChoiceSheet(onPhoto: () -> Unit, onDesign: () -> Unit, onDismiss: () -> Unit) {
    BottomCardDialog(
        containerColor = ZiroSurfaceRaised,
        scrimAlpha = 0.5f,
        onDismiss = onDismiss,
    ) { close ->
        Text(
            Lang.t("Playlist picture"),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 22.dp, top = 6.dp, bottom = 4.dp),
        )
        CoverChoiceRow(CoverIcons.Image, Lang.t("Choose photo"), Lang.t("Pick a picture from your phone")) { close(onPhoto) }
        CoverChoiceRow(CoverIcons.Sticker, Lang.t("Create cover art"), Lang.t("Design one with colours, text, pictures and stickers")) { close(onDesign) }
    }
}

@Composable
private fun CoverChoiceRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(ZiroTextPrimary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 17.sp)
        }
    }
}
