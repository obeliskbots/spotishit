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

package com.music.spotui.ui.create

import android.view.WindowManager
import com.music.spotui.stream.Lang
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.HomeGlow
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import com.music.spotui.ui.window.insideWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * State of the create flow opened from the Library's add button: the choice overlay, the naming
 * screen for an empty playlist and the AI playlist screen. Each is drawn by [CreateFlowHost].
 */
object CreateFlow {
    var menu by mutableStateOf(false)
    var naming by mutableStateOf(false)
    var ai by mutableStateOf(false)
    var defaultName by mutableStateOf("My playlist")

    /** The Library folder the new playlist or folder goes into, or null for the top level. */
    var folder by mutableStateOf<String?>(null)

    /** The playlist file being imported, or null when the import screen is closed. */
    var importUri by mutableStateOf<android.net.Uri?>(null)

    /** Increases after a playlist is created, so the Library can reload its list. */
    var revision by mutableIntStateOf(0)

    /**
     * Opens the choice overlay. [existingNames] are the names in the Library, used to number the
     * suggested name the way the official clients do ("My playlist #6").
     */
    fun openMenu(existingNames: List<String>, folder: String? = null) {
        defaultName = suggestedName(existingNames)
        this.folder = folder
        menu = true
    }

    /** The name suggested for a new playlist, numbered after [existingNames] ("My playlist #6"). */
    fun suggestedName(existingNames: List<String>): String {
        val numbered = Regex("^my playlist #(\\d+)$", RegexOption.IGNORE_CASE)
        val highest = existingNames.mapNotNull { numbered.find(it.trim())?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull()
        return "My playlist #${(highest ?: existingNames.size) + 1}"
    }

    /** Files the created playlist [id] under the folder the flow was opened for, if any. */
    internal fun created(context: android.content.Context, id: String) {
        folder?.let { com.music.spotui.library.LibraryFolders.movePlaylist(context, id, it) }
        folder = null
        revision++
    }

    /** Opens the AI playlist screen directly, for example from the DJ sheet. */
    @JvmStatic
    fun openAi() {
        folder = null
        ai = true
    }
}

/** Draws whichever part of the create flow is open. Placed once at the root of the app. */
@Composable
fun CreateFlowHost(navController: NavController) {
    // The system file picker for "Import from file". Several providers label CSV files as plain
    // text or as a generic binary type, so those types are offered too.
    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) CreateFlow.importUri = uri }
    if (CreateFlow.menu) {
        CreateMenu(
            onPlaylist = {
                CreateFlow.menu = false
                CreateFlow.naming = true
            },
            onFolder = {
                CreateFlow.menu = false
                com.music.spotui.ui.screens.FolderFlow.newFolder(into = CreateFlow.folder)
            },
            onAi = {
                CreateFlow.menu = false
                CreateFlow.ai = true
            },
            onImport = {
                CreateFlow.menu = false
                runCatching { pickFile.launch(ImportMimeTypes) }.onFailure {
                    com.music.spotui.update.AppNotice.error(Lang.t("No file picker available"))
                }
            },
            onDismiss = { CreateFlow.menu = false },
        )
    }
    val context = LocalContext.current
    CreateFlow.importUri?.let { uri ->
        val player: com.music.spotui.ui.viewmodel.PlayerViewModel = androidx.hilt.navigation.compose.hiltViewModel()
        ImportPlaylistScreen(
            uri = uri,
            onSaved = { id, name ->
                CreateFlow.importUri = null
                CreateFlow.created(context, id)
                navController.navigate(playlistRoute(id, name))
            },
            onPlay = { songs, index ->
                val song = songs[index]
                player.updateQueue(songs)
                player.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
                com.music.spotui.di.SongPlayer.playChosen(song.url, context)
            },
            onDismiss = { CreateFlow.importUri = null },
        )
    }
    if (CreateFlow.naming) {
        NamePlaylistScreen(
            initial = CreateFlow.defaultName,
            onCreated = { id, name ->
                CreateFlow.naming = false
                CreateFlow.created(context, id)
                navController.navigate(playlistRoute(id, name))
            },
            onDismiss = { CreateFlow.naming = false },
        )
    }
    if (CreateFlow.ai) {
        val player: com.music.spotui.ui.viewmodel.PlayerViewModel = androidx.hilt.navigation.compose.hiltViewModel()
        AiPlaylistScreen(
            onSaved = { id, name ->
                CreateFlow.ai = false
                CreateFlow.created(context, id)
                navController.navigate(playlistRoute(id, name))
            },
            // Plays the draft as the queue, starting at the tapped row, without saving it.
            onPlay = { songs, index ->
                val song = songs[index]
                player.updateQueue(songs)
                player.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
                com.music.spotui.di.SongPlayer.playChosen(song.url, context)
            },
            onDismiss = { CreateFlow.ai = false },
        )
    }
}

// ── Shared look ────────────────────────────────────────────────────────

private val CardColor = Color(0xFF262626)
private val RowIconColor = Color(0xFF3A3A3A)
private val Muted = Color(0xFFB3B3B3)

/** Document types offered by the file picker for playlist imports. */
private val ImportMimeTypes = arrayOf(
    "text/csv",
    "text/comma-separated-values",
    "text/tab-separated-values",
    "text/plain",
    "application/csv",
    "application/vnd.ms-excel",
    "application/octet-stream",
)

/** Makes a full-screen dialog window draw edge to edge without the platform dim. Its bottom has the colour [bottom]. */
@Composable
internal fun EdgeToEdgeWindow(resize: Boolean, bottom: Color = AppBackground) {
    DialogNavigationButtonsOver(bottom)
    val view = LocalView.current
    LaunchedEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.let { window ->
            window.setDimAmount(0f)
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            window.setSoftInputMode(
                if (resize) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
            )
        }
    }
}

/** The listener's Home glow colour, or a neutral grey when Home is set to Dark. */
@Composable
internal fun glowColor(): Color {
    val context = LocalContext.current
    val value = remember { HomeGlow.color(context) }
    return if (value == HomeGlow.DARK) Color(0xFF4E4E4E) else Color(value)
}

// ── Choice overlay ─────────────────────────────────────────────────────

/**
 * Floating bottom card dialog that slides up over the active screen and closes smoothly when
 * dismissed or when [closeAndRun] is invoked by a child row.
 */
@Composable
internal fun BottomCardDialog(
    containerColor: Color,
    scrimAlpha: Float = 0f,
    shadowElevation: androidx.compose.ui.unit.Dp = 24.dp,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(closeAndRun: (() -> Unit) -> Unit) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scrim by animateFloatAsState(if (shown) scrimAlpha else 0f, tween(180), label = "bottom-card-scrim")
    LaunchedEffect(Unit) { shown = true }
    fun close(then: () -> Unit) {
        if (!shown) return
        shown = false
        scope.launch {
            delay(170)
            then()
        }
    }
    Dialog(
        onDismissRequest = { close(onDismiss) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = false, bottom = containerColor)
        Box(
            Modifier
                .fillMaxSize()
                .then(if (scrim > 0f) Modifier.background(Color.Black.copy(alpha = scrim)) else Modifier)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    close(onDismiss)
                },
        ) {
            AnimatedVisibility(
                visible = shown,
                enter = slideInVertically(spring(dampingRatio = 0.82f, stiffness = 520f)) { it / 2 } + fadeIn(tween(140)),
                exit = slideOutVertically(tween(170)) { it / 2 } + fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    Modifier
                        .insideWindow()
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 12.dp, end = 12.dp, bottom = 14.dp)
                        .shadow(shadowElevation, RoundedCornerShape(22.dp), ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(RoundedCornerShape(22.dp))
                        .background(containerColor)
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(22.dp))
                        // Taps on the card itself do not close it.
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .padding(vertical = 10.dp),
                ) {
                    content(::close)
                }
            }
        }
    }
}

/**
 * The overlay shown by the add button: a card at the bottom of the screen with the ways to
 * create a playlist. The page behind stays as it is; a tap anywhere outside the card closes it.
 */
@Composable
private fun CreateMenu(onPlaylist: () -> Unit, onFolder: () -> Unit, onAi: () -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    BottomCardDialog(containerColor = CardColor, shadowElevation = 28.dp, onDismiss = onDismiss) { close ->
        MenuRow(
            title = "Playlist",
            subtitle = "Create a playlist with songs",
            icon = { NoteGlyph(Modifier.size(30.dp)) },
            onClick = { close(onPlaylist) },
        )
        MenuRow(
            title = Lang.t("Folder"),
            subtitle = Lang.t("Organize your playlists"),
            icon = {
                androidx.compose.material3.Icon(
                    com.music.spotui.ui.components.MenuGlyphs.Folder,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            },
            onClick = { close(onFolder) },
        )
        MenuRow(
            title = "AI playlist",
            subtitle = "Describe it and get a playlist from your taste",
            badge = true,
            icon = { SparkleGlyph(Modifier.size(28.dp), Color.White) },
            onClick = { close(onAi) },
        )
        MenuRow(
            title = Lang.t("Import from file"),
            subtitle = Lang.t("Turn a CSV export from another service into a playlist"),
            icon = { ImportGlyph(Modifier.size(28.dp)) },
            onClick = { close(onImport) },
        )
    }
}
@Composable
private fun MenuRow(
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    badge: Boolean = false,
    iconBackground: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(if (iconBackground) RowIconColor else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (badge) {
                    Spacer(Modifier.width(9.dp))
                    AiBadge()
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(subtitle, color = Muted, fontSize = 15.sp, lineHeight = 19.sp)
        }
    }
}

/** A small tag reading "AI", in the style of the official app's "New" and "Beta" labels. */
@Composable
internal fun AiBadge(modifier: Modifier = Modifier) {
    Text(
        "AI",
        color = Color.Black,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** A four-pointed sparkle with a smaller companion. */
@Composable
internal fun SparkleGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier) { drawSparkle(color) }
}

internal fun DrawScope.drawSparkle(color: Color) {
    fun star(cx: Float, cy: Float, r: Float) {
        val pinch = r * 0.22f
        val path = Path().apply {
            moveTo(cx, cy - r)
            quadraticTo(cx + pinch, cy - pinch, cx + r, cy)
            quadraticTo(cx + pinch, cy + pinch, cx, cy + r)
            quadraticTo(cx - pinch, cy + pinch, cx - r, cy)
            quadraticTo(cx - pinch, cy - pinch, cx, cy - r)
            close()
        }
        drawPath(path, color)
    }
    val w = size.width
    star(w * 0.42f, size.height * 0.56f, w * 0.42f)
    star(w * 0.84f, size.height * 0.18f, w * 0.17f)
}

/** A document with an arrow into it, the import option's icon. */
@Composable
private fun ImportGlyph(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 2.2.dp.toPx()
        val w = size.width
        val h = size.height
        val fold = w * 0.22f
        val page = Path().apply {
            moveTo(w * 0.22f, h * 0.06f)
            lineTo(w * 0.78f - fold, h * 0.06f)
            lineTo(w * 0.78f, h * 0.06f + fold)
            lineTo(w * 0.78f, h * 0.94f)
            lineTo(w * 0.22f, h * 0.94f)
            close()
        }
        drawPath(page, Color.White, style = Stroke(stroke, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        val cx = w * 0.5f
        drawLine(Color.White, Offset(cx, h * 0.34f), Offset(cx, h * 0.74f), stroke, StrokeCap.Round)
        drawLine(Color.White, Offset(cx - w * 0.14f, h * 0.60f), Offset(cx, h * 0.74f), stroke, StrokeCap.Round)
        drawLine(Color.White, Offset(cx + w * 0.14f, h * 0.60f), Offset(cx, h * 0.74f), stroke, StrokeCap.Round)
    }
}

/** A beamed pair of music notes, the plain playlist option's icon. */
@Composable
private fun NoteGlyph(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 2.4.dp.toPx()
        val w = size.width
        val h = size.height
        val r = w * 0.15f
        val left = Offset(w * 0.24f, h * 0.78f)
        val right = Offset(w * 0.74f, h * 0.70f)
        drawCircle(Color.White, r, left, style = Stroke(stroke))
        drawCircle(Color.White, r, right, style = Stroke(stroke))
        val stemL = left.x + r
        val stemR = right.x + r
        drawLine(Color.White, Offset(stemL, left.y), Offset(stemL, h * 0.16f), stroke, StrokeCap.Round)
        drawLine(Color.White, Offset(stemR, right.y), Offset(stemR, h * 0.08f), stroke, StrokeCap.Round)
        drawLine(Color.White, Offset(stemL, h * 0.16f), Offset(stemR, h * 0.08f), stroke, StrokeCap.Round)
    }
}

// ── Naming screen ──────────────────────────────────────────────────────

/**
 * Full-screen naming step for an empty playlist, on a gradient of the listener's Home glow. The
 * suggested name is selected and the keyboard opens at once, so typing replaces it.
 */
@Composable
internal fun NamePlaylistScreen(initial: String, onCreated: (String, String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf(false) }
    val glow = glowColor()
    val appear by animateFloatAsState(if (shown) 1f else 0f, tween(260), label = "name-appear")

    LaunchedEffect(Unit) {
        shown = true
        delay(120)
        focus.requestFocus()
        keyboard?.show()
    }

    fun create(designCover: Boolean = false) {
        val name = value.text.trim().ifEmpty { initial }
        if (creating) return
        creating = true
        error = null
        scope.launch {
            val id = runCatching {
                check(SpotifyTokenProvider.ensureToken(context.applicationContext)) { "signed out" }
                Spotify.createPlaylist(name).getOrThrow().id
            }.getOrNull()
            creating = false
            if (id.isNullOrBlank()) {
                error = "Couldn't create the playlist. Check your connection and try again."
            } else {
                keyboard?.hide()
                onCreated(id, name)
                if (designCover) {
                    // The cover art editor opens over the new playlist's page and uploads on Save.
                    com.music.spotui.playlistedit.PlaylistEdit.openCoverEditor(
                        com.music.spotui.playlistedit.PlaylistEdit.Target(id = id, name = name, description = "", cover = "", trackIds = emptyList()),
                    )
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!creating) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true, bottom = Color(0xFF121212))
        CoversWindowsBelow()
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to lerp(glow, Color.White, 0.06f),
                        0.45f to lerp(glow, AppBackground, 0.55f),
                        1f to Color(0xFF121212),
                    ),
                ),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .insideWindow()
                    .statusBarsPadding()
                    .imePadding()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    "Give your playlist a name",
                    color = Color.White.copy(alpha = appear),
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(34.dp))
                BasicTextField(
                    value = value,
                    onValueChange = { if (it.text.length <= 100) value = it },
                    enabled = !creating,
                    singleLine = true,
                    cursorBrush = SolidColor(Color.White),
                    textStyle = TextStyle(
                        color = Color.White,
                        fontFamily = AppTitle,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                    ),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { inner ->
                        Column {
                            Box(Modifier.fillMaxWidth().padding(bottom = 10.dp), contentAlignment = Alignment.Center) { inner() }
                            Box(Modifier.fillMaxWidth().height(1.5.dp).background(Color.White.copy(alpha = 0.45f)))
                        }
                    },
                )
                AnimatedVisibility(visible = error != null) {
                    Text(
                        error.orEmpty(),
                        color = Color(0xFFFFB4BC),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                }
                Spacer(Modifier.height(36.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .border(1.dp, Color.White.copy(alpha = 0.55f), RoundedCornerShape(50))
                            .clickable(enabled = !creating, role = Role.Button) {
                                keyboard?.hide()
                                onDismiss()
                            }
                            .padding(horizontal = 30.dp, vertical = 14.dp),
                    ) {
                        Text("Cancel", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(ZiroRed)
                            .clickable(enabled = !creating, role = Role.Button) { create() }
                            .padding(horizontal = 30.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (creating) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.4.dp)
                        } else {
                            Text("Create", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = !creating, role = Role.Button) { create(designCover = true) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    SparkleGlyph(Modifier.size(16.dp), Color.White.copy(alpha = 0.85f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        Lang.t("Create and design a cover"),
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
