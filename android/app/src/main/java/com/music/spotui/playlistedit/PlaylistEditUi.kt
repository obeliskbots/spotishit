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

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import android.os.Build
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.play.TrackSearch
import com.music.spotui.playlistedit.cover.CoverEditor
import com.music.spotui.playlistedit.cover.CoverIcons
import com.music.spotui.playlistedit.cover.CoverSession
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Name & details sheet rises on a short decelerating curve and leaves on a shorter
// accelerating one, as the official app's sheets do (measured frame by frame on a phone).
private val SheetEnter = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val SheetExit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** Height of the bar at the top of the editing pages, below the status bar. */
internal val EditPageBarHeight = 55.dp

/** The text colour that reads on the accent fill: black on a light accent, white on a dark one. */
internal fun onAccent(): Color = if (ZiroRed.luminance() > 0.4f) Color.Black else Color.White

/** Draws the playlist editing pages over the app while one is open. Placed once in the app shell. */
@Composable
fun PlaylistEditHost() {
    // Changes started from a page (visibility, deletion) finish even when the page closes first.
    val hostScope = rememberCoroutineScope()
    PlaylistEdit.adding?.let { AddSongsPage(it) }
    PlaylistEdit.editing?.let { PlaylistEditorPage(it, hostScope) }
    PlaylistEdit.designing?.let { StandaloneCoverEditor(it) }
    PlaylistEdit.reordering?.let { ReorderSongsPage(it) }
}

/**
 * Turns off the window animation of the dialog this is placed in, so the page's own motion is the
 * only one seen when it closes. Dialog windows otherwise play the platform's fade on removal.
 */
@Composable
internal fun QuietDialogWindow() {
    val view = LocalView.current
    LaunchedEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.setWindowAnimations(0)
    }
}

/**
 * The bar at the top of the editing pages: the raised surface colour from the top of the screen,
 * a back arrow, a centred title and an optional control at the end.
 */
@Composable
internal fun EditPageTopBar(
    title: String,
    onBack: () -> Unit,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    center: (@Composable () -> Unit)? = null,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(ZiroSurface)
            .statusBarsPadding()
            .height(EditPageBarHeight),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 4.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onBack)
                .semantics { contentDescription = Lang.t("Back") },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(28.dp))
        }
        // [center], when given, takes the title's place (the Edit page's undo and redo controls).
        if (center != null) {
            Box(Modifier.align(Alignment.Center)) { center() }
        } else {
            Text(
                title,
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 76.dp),
            )
        }
        if (trailing != null) {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) { trailing() }
        }
    }
}

/**
 * The cover art editor opened on its own for [target], for example right after the playlist was
 * created. Save uploads the cover at once and closes the editor when the upload succeeds.
 */
@Composable
private fun StandaloneCoverEditor(target: PlaylistEdit.Target) {
    val context = LocalContext.current
    CoverEditor(
        title = target.name,
        coverUrl = target.cover,
        artwork = target.artwork,
        resume = null,
        onCancel = { PlaylistEdit.closeCoverEditor() },
        onSave = { result ->
            val problem = PlaylistEdit.save(context, target, target.name, target.description, result.jpeg)
            if (problem == null) {
                AppNotice.success(Lang.t("Cover saved"))
                PlaylistEdit.closeCoverEditor()
                true
            } else {
                AppNotice.error(Lang.t(problem))
                false
            }
        },
    )
}

/** The small "Added by" line under a song of a shared playlist. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun AddedByLine(adder: AddedBy, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(top = 3.dp)) {
        Box(
            Modifier.size(15.dp).clip(CircleShape).background(ZiroSurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (adder.image.isNotBlank()) {
                GlideImage(model = adder.image, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
            } else {
                Text(adder.name.take(1).uppercase(), color = ZiroTextPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            Lang.t("Added by {}").replace("{}", adder.name),
            modifier = Modifier.padding(start = 5.dp),
            color = ZiroTextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ── Add to this playlist ─────────────────────────────────────────────

/** Where a song on the Add to this playlist page stands. */
private enum class AddState { NEW, ADDING, ADDED, IN_PLAYLIST }

/** What a list on the Add to this playlist page currently shows. */
private sealed class Listing {
    data object Loading : Listing()
    data class Ready(val songs: List<AddCandidate>) : Listing()
    data object Failed : Listing()
}

/** The lists the Add to this playlist page offers while its search field is empty. */
private enum class AddSource(val label: String) {
    /** Catalog suggestions drawn from the playlist's own songs. */
    SONGS("Songs"),

    /** The listener's most recent liked songs. */
    LIKED("From your Liked Songs"),

    /** The songs played most recently on this device. */
    RECENT("Recently played"),
}

/**
 * Full-screen page that adds songs to a playlist, laid out like the official app's: a bar with a
 * back arrow, chips for suggested songs, liked songs and recently played songs, a list where each
 * song is added with one tap, and a search field floating at the bottom. Typing searches the
 * catalog and replaces the chips and the list with the results. Leaving the page reloads the
 * playlist and reports how many songs were added.
 */
@Composable
private fun AddSongsPage(target: PlaylistEdit.Target) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf(AddSource.SONGS) }
    var suggestionRound by remember { mutableIntStateOf(0) }
    // Lists read ahead while the playlist page was open show at once.
    val suggestionsAhead = remember(target) { PlaylistEdit.suggestionsAhead(target) }
    var suggestions by remember { mutableStateOf<Listing>(suggestionsAhead?.let { Listing.Ready(it) } ?: Listing.Loading) }
    var liked by remember { mutableStateOf<Listing>(Listing.Loading) }
    var likedAttempt by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf<Listing>(PlaylistEdit.recentAhead()?.let { Listing.Ready(it) } ?: Listing.Loading) }
    var recentAttempt by remember { mutableIntStateOf(0) }
    var searchAttempt by remember { mutableIntStateOf(0) }
    // Songs the playlist service confirmed as added from this page, in the order they were added.
    val added = remember { mutableStateListOf<String>() }
    // What each song's mark shows: true for a check. It changes at the tap; a failed request
    // turns it back.
    val marked = remember { mutableStateMapOf<String, Boolean>() }
    val tapOrder = remember { ArrayList<String>() }
    val inPlaylist = remember(target) { target.trackIds.filter { it.isNotBlank() }.toSet() }
    val appear = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(100, easing = LinearEasing)) }
    // The search field takes focus and the keyboard opens as the page appears.
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { searchFocus.requestFocus() }
        keyboard?.show()
    }

    // Suggestions are loaded when the page opens, on refresh, and when the listener comes back
    // from a search after adding songs, so the songs just added steer the next suggestions.
    var loadedFor by remember { mutableStateOf<Pair<Int, List<String>>?>(suggestionsAhead?.let { 0 to emptyList() }) }
    val searching = query.isNotBlank()
    LaunchedEffect(suggestionRound, searching) {
        if (searching) return@LaunchedEffect
        val addedNow = added.toList()
        val key = suggestionRound to addedNow
        if (loadedFor == key) return@LaunchedEffect
        val refreshing = loadedFor != null && loadedFor?.first != suggestionRound
        val (pool, _) = PlaylistEdit.seedPool(target, addedNow)
        val shownBefore = if (refreshing) {
            (suggestions as? Listing.Ready)?.songs.orEmpty().map { it.id }.toSet()
        } else {
            emptySet()
        }
        val exclude = inPlaylist + addedNow
        suggestions = Listing.Loading
        var answer = PlaylistEdit.suggestions(context, pool, exclude + shownBefore, suggestionRound)
        // A refresh prefers songs not shown before, but never leaves the list empty for it.
        if (shownBefore.isNotEmpty() && answer.getOrNull()?.isEmpty() == true) {
            answer = PlaylistEdit.suggestions(context, pool, exclude, suggestionRound)
        }
        suggestions = answer.fold({ Listing.Ready(it) }, { Listing.Failed })
        if (suggestionRound == 0 && addedNow.isEmpty()) answer.getOrNull()?.let { PlaylistEdit.keepSuggestions(target, it) }
        loadedFor = key
    }
    // The other two lists are read the first time their chip is chosen, and again on retry.
    LaunchedEffect(source, likedAttempt) {
        if (source != AddSource.LIKED || liked is Listing.Ready) return@LaunchedEffect
        liked = Listing.Loading
        liked = PlaylistEdit.likedCandidates(context).fold({ Listing.Ready(it) }, { Listing.Failed })
    }
    // Recently played songs held from an earlier reading show at once and are read again when
    // something else was played since.
    var recentChecked by remember { mutableStateOf(false) }
    LaunchedEffect(source, recentAttempt) {
        if (source != AddSource.RECENT || recentChecked) return@LaunchedEffect
        if (recent !is Listing.Ready) recent = Listing.Loading
        val answer = PlaylistEdit.recentCandidates(context)
        if (answer.isSuccess || recent !is Listing.Ready) recent = answer.fold({ Listing.Ready(it) }, { Listing.Failed })
        recentChecked = answer.isSuccess
    }
    // Typing searches as the Search page does: each change of the text asks for the quick
    // suggestion answer (at most two requests at once, a newer text replacing one still waiting),
    // and the full catalog answer is read once typing pauses. The list shows only songs that match
    // the text in the field: the answers for that text when any is held; else the songs of the
    // answer for a shorter text that contain every typed word, with matching songs from this
    // page's lists and Liked Songs; else placeholder rows. "No songs found" appears only once both
    // answers for the text are in and neither has a song.
    var searchRevision by remember { mutableIntStateOf(0) }
    val suggestionRequests = remember { SuggestionRequests(scope) { searchRevision++ } }
    val fullAnswers = remember { HashMap<String, List<AddCandidate>>() }
    val fullFailed = remember { HashSet<String>() }
    var localFor by remember { mutableStateOf("" to emptyList<AddCandidate>()) }
    LaunchedEffect(query, searchAttempt) {
        val text = query.trim()
        if (text.isEmpty()) return@LaunchedEffect
        val key = TrackSearch.key(text)
        if (!TrackSearch.fresh(key)) suggestionRequests.request(text)
        if (localFor.first != key) {
            val pool = listOf(suggestions, liked, recent).flatMap { (it as? Listing.Ready)?.songs.orEmpty() }
            val local = withContext(Dispatchers.Default) {
                PlaylistEditLogic.localMatches(text, pool + PlaylistEdit.heldLikedCandidates())
            }
            localFor = key to local
        }
        if (fullAnswers.containsKey(key) || TrackSearch.cachedFull(key) != null) return@LaunchedEffect
        delay(300)
        try {
            fullAnswers[key] = TrackSearch.full(text)
            fullFailed.remove(key)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            fullFailed.add(key)
        }
        searchRevision++
    }
    // The line under the bar runs until the full answer for the text in the field is in.
    val searchBusy = run {
        searchRevision
        val key = TrackSearch.key(query.trim())
        query.isNotBlank() && !fullAnswers.containsKey(key) && TrackSearch.cachedFull(key) == null && key !in fullFailed
    }
    val searchListing: Listing = run {
        // Read so the list is worked out again after each answer.
        searchRevision
        val text = query.trim()
        if (text.isEmpty()) return@run Listing.Ready(emptyList())
        val key = TrackSearch.key(text)
        val suggested = TrackSearch.cachedSuggestions(key)
        val full = fullAnswers[key] ?: TrackSearch.cachedFull(key)
        val catalog = (suggested.orEmpty() + full.orEmpty()).distinctBy { it.id }
        if (catalog.isNotEmpty()) return@run Listing.Ready(catalog)
        val suggestDone = suggested != null || key in suggestionRequests.failed
        val fullDone = full != null || key in fullFailed
        if (suggestDone && fullDone) {
            return@run if (suggested != null && full != null) Listing.Ready(emptyList()) else Listing.Failed
        }
        val partial = (TrackSearch.prefixMatches(key) + localFor.second.takeIf { localFor.first == key }.orEmpty())
            .distinctBy { it.id }
        if (partial.isNotEmpty()) Listing.Ready(partial) else Listing.Loading
    }

    fun finish() {
        if (leaving) return
        leaving = true
        keyboard?.hide()
        // Songs whose request is still under way count as added: their rows already show.
        PlaylistEdit.addsDone(context, target, tapOrder.filter { marked[it] == true })
        // Leaving cuts straight back to the playlist, as in the official app.
        PlaylistEdit.closeAdd()
    }

    fun stateOf(song: AddCandidate): AddState = when {
        marked[song.id] == true -> AddState.ADDED
        song.id in inPlaylist -> AddState.IN_PLAYLIST
        else -> AddState.NEW
    }

    // After a song is added from the suggestions, two songs like it appear under it, as in the
    // official app.
    fun suggestAround(song: AddCandidate) {
        if (searching || source != AddSource.SONGS || PlaylistEdit.isLiked(target)) return
        scope.launch {
            val more = PlaylistEdit.related(context, song.id)
            val current = (suggestions as? Listing.Ready)?.songs ?: return@launch
            val known = current.mapTo(HashSet()) { it.id }
            val picks = more.filter { it.id !in known && it.id !in inPlaylist && marked[it.id] != true }.take(2)
            val at = current.indexOfFirst { it.id == song.id }
            if (picks.isEmpty() || at < 0) return@launch
            suggestions = Listing.Ready(current.subList(0, at + 1) + picks + current.subList(at + 1, current.size))
        }
    }

    fun tap(song: AddCandidate) {
        val id = song.id
        when (stateOf(song)) {
            AddState.IN_PLAYLIST -> AppNotice.show(Lang.t(if (PlaylistEdit.isLiked(target)) "Already in Liked Songs" else "Already in this playlist"))
            AddState.ADDED -> {
                // A second tap takes the song back out, as in the official app.
                marked[id] = false
                PlaylistEdit.setAdded(context, target.id, song, wanted = false) { ok ->
                    if (ok) {
                        added.remove(id)
                    } else {
                        if (marked[id] == false) marked[id] = true
                        AppNotice.error(Lang.t("Couldn't remove {}").replace("{}", song.title))
                    }
                }
            }
            AddState.NEW, AddState.ADDING -> {
                // The mark changes at once; a failed request takes it back and says so. The
                // request goes on when the page closes.
                marked[id] = true
                if (id !in tapOrder) tapOrder += id
                PlaylistEdit.setAdded(context, target.id, song, wanted = true) { ok ->
                    if (ok) {
                        if (id !in added) added += id
                    } else {
                        if (marked[id] == true) marked[id] = false
                        AppNotice.error(Lang.t("Couldn't add {}").replace("{}", song.title))
                    }
                }
                suggestAround(song)
            }
        }
    }

    Dialog(
        onDismissRequest = { finish() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        QuietDialogWindow()
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val backdrop = rememberGraphicsLayer()
        var listOrigin by remember { mutableStateOf(Offset.Zero) }
        // The page background appears at once and its content fades in over it.
        Box(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .graphicsLayer { alpha = appear.value },
        ) {
            Column(Modifier.fillMaxSize()) {
                EditPageTopBar(title = Lang.t(if (PlaylistEdit.isLiked(target)) "Add to Liked Songs" else "Add to this playlist"), onBack = { finish() })
                AnimatedVisibility(
                    visible = !searching,
                    enter = expandVertically(tween(160)) + fadeIn(tween(160)),
                    exit = shrinkVertically(tween(140)) + fadeOut(tween(90)),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        // Liked Songs offers no list of its own songs to add to itself.
                        AddSource.entries.filter { it != AddSource.LIKED || !PlaylistEdit.isLiked(target) }.forEach { entry ->
                            SourceChip(Lang.t(entry.label), selected = entry == source) { source = entry }
                        }
                    }
                }
                SearchProgressLine(running = searching && searchBusy)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .imePadding()
                        .onPlaced { listOrigin = it.positionInRoot() }
                        // The list is drawn into a layer as well, which the glass search field
                        // samples for the blurred view behind it.
                        .drawWithContent {
                            backdrop.record { this@drawWithContent.drawContent() }
                            drawLayer(backdrop)
                        },
                ) {
                    val shown = if (searching) "search" else source.name
                    // Each list keeps its own scroll position object, so switching starts at the top.
                    key(shown) {
                        val bottom = navBottom + 72.dp
                        when {
                            searching -> SongListing(
                                listing = searchListing,
                                bottomPadding = bottom,
                                empty = Lang.t("No songs found for “{}”").replace("{}", query.trim()),
                                failed = Lang.t("Couldn't search. Check your connection and try again."),
                                onRetry = {
                                    val key = TrackSearch.key(query.trim())
                                    suggestionRequests.failed.remove(key)
                                    fullFailed.remove(key)
                                    searchAttempt++
                                },
                                stateOf = ::stateOf,
                                onTap = ::tap,
                                placeholders = true,
                                animated = false,
                            )
                            source == AddSource.SONGS -> SongListing(
                                listing = suggestions,
                                bottomPadding = bottom,
                                empty = if (inPlaylist.isEmpty() && added.isEmpty()) {
                                    Lang.t("Search for songs to start this playlist.")
                                } else {
                                    Lang.t("No suggestions right now. Search for songs to add.")
                                },
                                failed = Lang.t("Couldn't load suggestions. Check your connection and try again."),
                                onRetry = { suggestionRound++ },
                                stateOf = ::stateOf,
                                onTap = ::tap,
                                footer = Lang.t("Refresh") to { suggestionRound++ },
                            )
                            source == AddSource.LIKED -> SongListing(
                                listing = liked,
                                bottomPadding = bottom,
                                empty = Lang.t("Songs you like appear here."),
                                failed = Lang.t("Couldn't load your Liked Songs. Check your connection and try again."),
                                onRetry = { likedAttempt++ },
                                stateOf = ::stateOf,
                                onTap = ::tap,
                            )
                            else -> SongListing(
                                listing = recent,
                                bottomPadding = bottom,
                                empty = Lang.t("Songs you play appear here."),
                                failed = Lang.t("Couldn't load recently played songs. Check your connection and try again."),
                                onRetry = { recentAttempt++ },
                                stateOf = ::stateOf,
                                onTap = ::tap,
                            )
                        }
                    }
                }
            }
            // The field floats over the list as a pane of glass, with no strip behind it.
            AddSearchField(
                focusRequester = searchFocus,
                query = query,
                onChange = { query = it },
                onSearch = { keyboard?.hide() },
                backdrop = backdrop,
                backdropOrigin = { listOrigin },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            )
        }
    }
}

/** One chip above the list of the Add to this playlist page; the chosen one takes the accent. */
@Composable
private fun SourceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    // A chosen chip that is partly off the screen scrolls fully into view.
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, tween(90), label = "source chip press")
    val fill by animateColorAsState(if (selected) ZiroRed else ZiroSurfaceRaised, tween(120), label = "source chip fill")
    val ink by animateColorAsState(if (selected) onAccent() else ZiroTextPrimary, tween(120), label = "source chip ink")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .bringIntoViewRequester(requester)
            .height(32.dp)
            .clip(RoundedCornerShape(50))
            .background(fill)
            .semantics { role = Role.Tab }
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Text(label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/**
 * The search field floating at the bottom of the Add to this playlist page: a pill of frosted
 * glass with a magnifier, the hint "What would you like to add?" and a clear control while text
 * is entered. On Android 12 and later the pill shows a blurred view of the songs behind it,
 * sampled from [backdrop] (the list's layer, whose top left corner is at [backdropOrigin] in the
 * window); earlier versions draw a translucent fill instead. A light rim, brighter along the top,
 * and a soft sheen give it the look of a glass pane.
 */
@Composable
private fun AddSearchField(
    focusRequester: FocusRequester,
    query: String,
    onChange: (String) -> Unit,
    onSearch: () -> Unit,
    backdrop: GraphicsLayer,
    backdropOrigin: () -> Offset,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    val blurred = rememberGraphicsLayer()
    val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var origin by remember { mutableStateOf(Offset.Zero) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .onPlaced { origin = it.positionInRoot() }
            .shadow(18.dp, shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black)
            .drawWithCache {
                val radius = size.height / 2f
                val stroke = 1.dp.toPx()
                val blur = 22.dp.toPx()
                val pad = blur * 2f
                val outline = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius))) }
                val page = AppBackground
                val tint = if (blurs) ZiroSurface.copy(alpha = 0.36f) else ZiroSurface.copy(alpha = 0.94f)
                val sheen = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.02f), Color.Transparent),
                    endY = size.height * 0.7f,
                )
                val rim = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.2f)),
                )
                if (blurs) blurred.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                onDrawBehind {
                    clipPath(outline) {
                        // The list's layer has no background of its own, so the page colour is
                        // laid first; the sharp rows under the pill would show through otherwise.
                        drawRect(page)
                        if (blurs) {
                            val shift = origin - backdropOrigin()
                            blurred.record(IntSize((size.width + pad * 2f).toInt(), (size.height + pad * 2f).toInt())) {
                                translate(pad - shift.x, pad - shift.y) { drawLayer(backdrop) }
                            }
                            translate(-pad, -pad) { drawLayer(blurred) }
                        }
                        drawRect(tint)
                        drawRect(sheen)
                    }
                    drawRoundRect(
                        rim,
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(radius - stroke / 2f),
                        style = Stroke(stroke),
                    )
                }
            }
            .padding(start = 16.dp, end = 4.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
        BasicTextField(
            value = query,
            onValueChange = { if (it.length <= 120) onChange(it) },
            singleLine = true,
            cursorBrush = SolidColor(ZiroTextPrimary),
            textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 16.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f).padding(start = 10.dp, end = 6.dp).focusRequester(focusRequester),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            Lang.t("What would you like to add?"),
                            color = ZiroTextPrimary.copy(alpha = 0.78f),
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable { onChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, contentDescription = Lang.t("Clear"), tint = ZiroTextSecondary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun SongListing(
    listing: Listing,
    bottomPadding: androidx.compose.ui.unit.Dp,
    empty: String,
    failed: String,
    onRetry: () -> Unit,
    stateOf: (AddCandidate) -> AddState,
    onTap: (AddCandidate) -> Unit,
    footer: Pair<String, () -> Unit>? = null,
    placeholders: Boolean = false,
    animated: Boolean = true,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
        when (listing) {
            Listing.Loading -> if (placeholders) {
                // Grey rows in the shape of song rows, as the Search page shows while it reads.
                items(6, key = { "placeholder$it" }) { PlaceholderRow() }
            } else {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                    }
                }
            }
            Listing.Failed -> item(key = "failed") { Message(failed, Lang.t("Try again"), onRetry) }
            is Listing.Ready -> if (listing.songs.isEmpty()) {
                item(key = "empty") { Message(empty, null, null) }
            } else {
                items(listing.songs, key = { it.id }) { song ->
                    // Songs added under a song slide in rather than appear at once; search
                    // results change with each key and are shown without movement.
                    Box(if (animated) Modifier.animateItem(fadeInSpec = tween(180), fadeOutSpec = null) else Modifier) {
                        CandidateRow(song, stateOf(song)) { onTap(song) }
                    }
                }
                if (footer != null) {
                    item(key = "footer") {
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                            OutlinePill(footer.first, footer.second)
                        }
                    }
                }
            }
        }
    }
}

/** A song row's shape in grey, 64 dp tall, shown while search results are read. */
@Composable
private fun PlaceholderRow() {
    val pulse by rememberInfiniteTransition(label = "placeholder").animateFloat(
        initialValue = 0.11f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
        label = "placeholderAlpha",
    )
    val shade = ZiroTextSecondary.copy(alpha = pulse)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(2.dp)).background(shade))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 48.dp)) {
            Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(shade))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.45f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(shade))
        }
    }
}

/**
 * A 2 dp line under the page's bar while a search is read: a segment a third of the width sweeps
 * across in 1.1 s, in the highlight colour, as on the Search page. The space stays when idle, so
 * the list does not move when the line starts or stops.
 */
@Composable
private fun SearchProgressLine(running: Boolean) {
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (!running) return@Box
        val sweep by rememberInfiniteTransition(label = "searchLine").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "searchLineSweep",
        )
        val color = ZiroRed
        Canvas(Modifier.fillMaxSize()) {
            val span = size.width * 0.32f
            val x = -span + (size.width + span) * sweep
            val left = x.coerceAtLeast(0f)
            val right = (x + span).coerceAtMost(size.width)
            if (right > left) {
                drawRoundRect(
                    color,
                    topLeft = Offset(left, 0f),
                    size = Size(right - left, size.height),
                    cornerRadius = CornerRadius(size.height / 2f),
                )
            }
        }
    }
}

/**
 * Suggestion requests of the Add page's search, run as the Search page runs them: at most two
 * at once, and a text typed while both are busy waits, replaced by any newer text. [onAnswer]
 * runs on the main thread after each answer or failure; [failed] holds the texts whose last
 * request failed.
 */
private class SuggestionRequests(private val scope: CoroutineScope, private val onAnswer: () -> Unit) {
    private var pending: String? = null
    private var inFlight = 0
    val failed = HashSet<String>()

    /** Asks for the suggestion answer for [text], now or once a request finishes. */
    fun request(text: String) {
        pending = text
        pump()
    }

    private fun pump() {
        while (inFlight < 2) {
            val text = pending ?: return
            pending = null
            val key = TrackSearch.key(text)
            if (TrackSearch.fresh(key)) continue
            inFlight++
            scope.launch {
                val ok = try {
                    TrackSearch.suggestions(text)
                    true
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    false
                } finally {
                    inFlight--
                }
                if (ok) failed.remove(key) else failed.add(key)
                onAnswer()
                pump()
            }
        }
    }
}

@Composable
private fun OutlinePill(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .border(1.dp, ZiroTextSecondary.copy(alpha = 0.6f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(label, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Message(text: String, action: String?, onAction: (() -> Unit)?) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = ZiroTextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            OutlinePill(action, onAction)
        }
    }
}

/**
 * One song on the Add to this playlist page: a 48 dp cover, the title and artists, and an add
 * mark at the end that turns into a check in the accent colour once the song is added.
 */
@Composable
private fun CandidateRow(song: AddCandidate, state: AddState, onTap: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        ResilientArtworkImage(url = song.cover, compact = true, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(2.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            // Fixed line heights keep each row 64 dp tall whatever the chosen font's metrics.
            Text(song.title, color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                if (song.explicit) {
                    Box(
                        Modifier.padding(end = 5.dp).clip(RoundedCornerShape(2.dp)).background(ZiroTextSecondary).padding(horizontal = 3.dp),
                    ) {
                        Text("E", color = AppBackground, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    if (state == AddState.IN_PLAYLIST) Lang.t("In this playlist") + " · " + song.artists else song.artists,
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Only songs added on this visit carry the check, and a tap on it takes them back out.
        // Songs already in the playlist keep the add mark and say so under the title, as in the
        // official app.
        AnimatedContent(
            targetState = state == AddState.ADDED,
            transitionSpec = {
                (fadeIn(tween(110)) + scaleIn(spring(dampingRatio = 0.55f, stiffness = 700f), initialScale = 0.6f))
                    .togetherWith(fadeOut(tween(80)))
            },
            contentAlignment = Alignment.Center,
            label = "add mark",
            modifier = Modifier.size(40.dp),
        ) { done ->
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                if (done) {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape).background(ZiroRed),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(PlaylistGlyphs.Check, contentDescription = Lang.t("Added"), tint = onAccent(), modifier = Modifier.size(15.dp))
                    }
                } else {
                    Icon(PlaylistGlyphs.PlusCircle, contentDescription = Lang.t("Add"), tint = ZiroTextSecondary, modifier = Modifier.size(27.dp))
                }
            }
        }
    }
}

// ── Name & details ───────────────────────────────────────────────────

/**
 * The Name & details sheet for a playlist the listener owns, laid out like the official app's: a
 * bar with Cancel, the title and Save; the picture with a pencil (a photo cut to a square, or a
 * cover made in the cover art editor) beside the name and description fields; then Make private
 * or Make public, and Delete playlist. The sheet rises from the bottom over a dimmed page and
 * moves above the keyboard while a field is edited. Visibility changes and deletion run in
 * [hostScope], so they finish even if the sheet is closed first.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PlaylistEditorPage(target: PlaylistEdit.Target, hostScope: CoroutineScope) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var title by remember { mutableStateOf(TextFieldValue(target.name, TextRange(target.name.length))) }
    var about by remember { mutableStateOf(target.description) }
    var picture by remember { mutableStateOf<Pair<ByteArray, Bitmap>?>(null) }
    var preparing by remember { mutableStateOf(false) }
    var choosingCover by remember { mutableStateOf(false) }
    var designingCover by remember { mutableStateOf(false) }
    var coverDesign by remember { mutableStateOf<CoverSession?>(null) }
    var saving by remember { mutableStateOf(false) }
    var role by remember(target.id) { mutableStateOf(PlaylistEdit.knownRole(target.id)) }
    var visibility by remember(target.id) { mutableStateOf(PlaylistEdit.knownVisibility(target.id)) }
    var changingVisibility by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(target.id) {
        if (role == null) role = PlaylistEdit.role(context, target.id)
        if (visibility == null && role == PlaylistRole.OWNER) visibility = PlaylistEdit.visibility(context, target.id)
    }
    val name = title.text.trim()
    val changed = name.isNotEmpty() && (picture != null || name != target.name || about.trim() != target.description.trim())
    val canSave = changed && !preparing && !saving
    val busy = saving || deleting

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            preparing = true
            scope.launch {
                val prepared = PlaylistEdit.prepareCover(context, uri)
                preparing = false
                if (prepared == null) AppNotice.error(Lang.t("Couldn't read that picture")) else picture = prepared
            }
        }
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

    fun save() {
        if (!canSave) return
        keyboard?.hide()
        saving = true
        scope.launch {
            val problem = PlaylistEdit.save(context, target, name, about.trim(), picture?.first)
            saving = false
            if (problem == null) {
                AppNotice.success(Lang.t("Playlist updated"))
                close()
            } else {
                AppNotice.error(Lang.t(problem))
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        QuietDialogWindow()
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = 0.6f * scrim.value) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (!busy) close() }
                .imePadding(),
        ) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer { translationY = (1f - rise.value) * size.height }
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(ZiroSurface)
                    // Taps on the sheet itself do not close it.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding()
                    .padding(top = 24.dp, bottom = 2.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(48.dp)) {
                    Text(
                        Lang.t("Cancel"),
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clickable(enabled = !busy, interactionSource = remember { MutableInteractionSource() }, indication = null) { close() }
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
                        if (saving) {
                            CircularProgressIndicator(
                                color = ZiroTextPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.padding(horizontal = 12.dp).size(20.dp),
                            )
                        } else {
                            val saveTint by animateColorAsState(
                                if (canSave) ZiroRed else ZiroRed.copy(alpha = 0.3f),
                                tween(160),
                                label = "details save tint",
                            )
                            Text(
                                Lang.t("Save"),
                                color = saveTint,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable(enabled = canSave, interactionSource = remember { MutableInteractionSource() }, indication = null) { save() }
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(32.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Box(
                        Modifier
                            .size(112.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(ZiroSurfaceRaised)
                            .clickable(enabled = !busy && !preparing) { choosingCover = true }
                            .semantics { contentDescription = Lang.t("Change picture") },
                        contentAlignment = Alignment.Center,
                    ) {
                        val chosen = picture?.second
                        when {
                            chosen != null -> Image(chosen.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            target.cover.isNotBlank() -> GlideImage(model = target.cover, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
                            else -> Icon(CoverIcons.Image, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(36.dp))
                        }
                        if (preparing) {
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
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        BasicTextField(
                            value = title,
                            onValueChange = { if (it.text.length <= 100) title = it },
                            singleLine = true,
                            enabled = !busy,
                            cursorBrush = SolidColor(ZiroTextPrimary),
                            textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 16.sp),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(ZiroSurfaceSoft)
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (title.text.isEmpty()) Text(Lang.t("Name"), color = ZiroTextSecondary, fontSize = 16.sp)
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.height(16.dp))
                        BasicTextField(
                            value = about,
                            onValueChange = { if (it.length <= 300) about = it },
                            enabled = !busy,
                            cursorBrush = SolidColor(ZiroTextPrimary),
                            textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 20.sp),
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
                                    if (about.isEmpty()) Text(Lang.t("Add description"), color = ZiroTextSecondary, fontSize = 16.sp)
                                    inner()
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (PlaylistEditLogic.offersVisibilityChange(role, visibility)) {
                    val makePublic = visibility == PlaylistVisibility.PRIVATE
                    DetailsRow(
                        icon = if (makePublic) com.music.spotui.ui.components.MenuGlyphs.Globe else com.music.spotui.ui.components.MenuGlyphs.Lock,
                        label = Lang.t(if (makePublic) "Make public" else "Make private"),
                        working = changingVisibility,
                        enabled = !busy && !changingVisibility,
                    ) {
                        // As in the official app, the sheet closes at once and the playlist page
                        // shows the new visibility; the change finishes in the host's scope. A
                        // name, description or picture typed but not yet saved is saved first.
                        val pending = if (canSave) Triple(name, about.trim(), picture?.first) else null
                        changingVisibility = true
                        hostScope.launch {
                            if (pending != null) {
                                PlaylistEdit.save(context, target, pending.first, pending.second, pending.third)
                                    ?.let { AppNotice.error(Lang.t(it)) }
                            }
                            PlaylistEdit.setPublic(context, target.id, makePublic)
                        }
                        close()
                    }
                }
                if (role == PlaylistRole.OWNER) {
                    DetailsRow(
                        icon = PlaylistGlyphs.Trash,
                        label = Lang.t("Delete playlist"),
                        working = deleting,
                        enabled = !busy,
                    ) { confirmDelete = true }
                }
            }
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                containerColor = ZiroSurfaceRaised,
                title = {
                    Text(
                        Lang.t("Delete {}?").replace("{}", target.name.ifBlank { Lang.t("this playlist") }),
                        color = ZiroTextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = { Text(Lang.t("The playlist is removed from your account."), color = ZiroTextSecondary) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        deleting = true
                        hostScope.launch {
                            val ok = PlaylistEdit.delete(context, target.id)
                            deleting = false
                            if (ok) close()
                        }
                    }) { Text(Lang.t("Delete"), color = ZiroRed, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDelete = false }) {
                        Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                    }
                },
            )
        }
    }
    if (choosingCover) {
        CoverChoiceSheet(
            onPhoto = {
                choosingCover = false
                runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    .onFailure { AppNotice.error(Lang.t("No photo picker is available on this device.")) }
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
            title = name.ifBlank { target.name },
            coverUrl = target.cover,
            artwork = target.artwork,
            resume = coverDesign,
            onCancel = { designingCover = false },
            onSave = { result ->
                picture = result.jpeg to result.preview
                coverDesign = result.session
                designingCover = false
                true
            },
        )
    }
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
    com.music.spotui.ui.create.BottomCardDialog(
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
