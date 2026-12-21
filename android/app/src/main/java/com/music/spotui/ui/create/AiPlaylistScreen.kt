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

import com.music.spotui.stream.Lang
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.dj.AiMix
import com.music.spotui.dj.AiPick
import com.music.spotui.dj.AiPlaylistBuilder
import com.music.spotui.dj.AiPlaylistDraft
import com.music.spotui.dj.AiTasteSnapshot
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.screens.homeAmbienceStops
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Stage { PROMPT, WORKING, REVIEW }

/**
 * The last AI playlist the listener worked on in this session, so closing the screen by accident
 * does not lose a generated list. Cleared after the playlist is saved.
 */
private object AiSession {
    var request = ""
    var length: Int? = null
    var mix = AiMix.AUTO
    var draft: AiPlaylistDraft? = null
    var picks: List<AiPick> = emptyList()
    var name = ""

    fun clear() {
        request = ""
        length = null
        mix = AiMix.AUTO
        draft = null
        picks = emptyList()
        name = ""
    }
}

/** Track counts offered under the request. */
private val Lengths = listOf(15, 25, 40)

/** Quick revisions offered on the review step; each is sent to the model as feedback. */
private val Tweaks = listOf("More upbeat", "Chiller", "Less familiar", "More like the first few", "No slow songs")

/**
 * The AI playlist screen. The listener's own music is on screen from the start: the covers of what
 * they play most fan out above the request, and the suggestions name their recent artists. The
 * builder plans the list from their taste; while it works the covers move and the steps it has
 * finished are ticked off. The review step plays the list as a preview, takes quick revisions,
 * removes songs and saves the playlist. It closes with the system back gesture.
 */
@Composable
fun AiPlaylistScreen(
    onSaved: (String, String) -> Unit,
    onPlay: (List<SongsModel>, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var stage by remember { mutableStateOf(if (AiSession.draft != null) Stage.REVIEW else Stage.PROMPT) }
    var request by remember { mutableStateOf(AiSession.request) }
    var length by remember { mutableStateOf(AiSession.length) }
    var mix by remember { mutableStateOf(AiSession.mix) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<AiTasteSnapshot?>(null) }
    var draft by remember { mutableStateOf(AiSession.draft) }
    val picks = remember { mutableStateListOf<AiPick>().apply { addAll(AiSession.picks) } }
    var name by remember { mutableStateOf(AiSession.name) }
    var tweak by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var saved by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        snapshot = runCatching { AiPlaylistBuilder.snapshot(context) }.getOrNull()
    }
    DisposableEffect(Unit) {
        onDispose {
            if (saved) {
                AiSession.clear()
            } else {
                AiSession.request = request
                AiSession.length = length
                AiSession.mix = mix
                AiSession.draft = draft
                AiSession.picks = picks.toList()
                AiSession.name = name
            }
        }
    }

    fun generate(feedback: String? = null) {
        val text = request.trim()
        if (text.isEmpty()) {
            error = "Describe the playlist you want."
            return
        }
        keyboard?.hide()
        error = null
        val previousStage = stage
        val previous = draft?.let { it.copy(picks = picks.toList(), name = name.ifBlank { it.name }) }
        stage = Stage.WORKING
        status = "Reading your listening"
        job = scope.launch {
            try {
                val result = AiPlaylistBuilder.build(
                    context, text, previous, feedback,
                    length = length, mix = mix,
                ) { status = it }
                draft = result
                picks.clear()
                picks.addAll(result.picks)
                name = result.name
                tweak = ""
                stage = Stage.REVIEW
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Throwable) {
                error = failure.message?.takeIf { it.length in 4..160 && !it.startsWith("HTTP") }
                    ?: "Couldn't build the playlist. Check the AI connection in DJ settings and try again."
                stage = if (previousStage == Stage.REVIEW) Stage.REVIEW else Stage.PROMPT
            }
        }
    }

    fun save() {
        val current = draft ?: return
        if (saving || picks.isEmpty()) return
        saving = true
        error = null
        val title = name.trim().ifEmpty { current.name }
        scope.launch {
            val result = AiPlaylistBuilder.save(context, title, current.description, picks.map { it.id })
            saving = false
            result.onSuccess { id ->
                saved = true
                com.music.spotui.update.AppNotice.show(Lang.t("Added to Your Library"), com.music.spotui.update.AppNoticeKind.SUCCESS)
                onSaved(id, title)
            }.onFailure {
                error = "Couldn't save the playlist. Try again in a moment."
            }
        }
    }

    Dialog(
        onDismissRequest = {
            when {
                saving -> Unit
                stage == Stage.WORKING -> {
                    job?.cancel()
                    stage = if (draft != null) Stage.REVIEW else Stage.PROMPT
                }
                else -> {
                    keyboard?.hide()
                    onDismiss()
                }
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        Box(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .background(Brush.verticalGradient(*homeAmbienceStops())),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                AnimatedContent(
                    targetState = stage,
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(140)) },
                    modifier = Modifier.weight(1f),
                    label = "ai-stage",
                ) { current ->
                    when (current) {
                        Stage.PROMPT -> PromptStage(
                            request = request,
                            onRequest = { request = it.take(400); error = null },
                            snapshot = snapshot,
                            length = length,
                            onLength = { length = if (length == it) null else it },
                            mix = mix,
                            onMix = { mix = if (mix == it) AiMix.AUTO else it },
                            error = error,
                            focus = focus,
                            onGenerate = { generate() },
                        )
                        Stage.WORKING -> WorkingStage(request = request, status = status, covers = snapshot?.covers.orEmpty())
                        Stage.REVIEW -> ReviewStage(
                            draft = draft,
                            picks = picks,
                            name = name,
                            onName = { name = it.take(100) },
                            tweak = tweak,
                            onTweak = { tweak = it.take(300) },
                            onSendTweak = { text -> if (text.isNotBlank()) generate(text) },
                            onRemove = { picks.remove(it) },
                            onPlay = { index -> if (picks.isNotEmpty()) onPlay(AiPlaylistBuilder.songsOf(picks), index) },
                            onRegenerate = { generate() },
                            onEditPrompt = { stage = Stage.PROMPT },
                            error = error,
                            saving = saving,
                            onSave = { save() },
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(stage) {
        if (stage == Stage.PROMPT && request.isEmpty()) {
            delay(350)
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
}

// ── Prompt ─────────────────────────────────────────────────────────────

/** Requests named after the listener's own artists first, then general ones. */
private fun ideasFor(snapshot: AiTasteSnapshot?): List<String> {
    val artists = snapshot?.recentArtists.orEmpty()
    return buildList {
        artists.getOrNull(0)?.let { add("More like $it") }
        add("Workout that keeps building")
        add("Songs I've had on repeat")
        artists.getOrNull(1)?.let { add("Late-night drive with $it") }
        add("Discover artists I'd like")
        add("Focus, no vocals")
        artists.getOrNull(2)?.let { add("$it and similar, 1 hour") }
        add("Throwbacks from my library")
        add("Rainy Sunday morning")
    }
}

/** Example requests typed into the empty field, one after another. */
private fun examplesFor(snapshot: AiTasteSnapshot?): List<String> {
    val artists = snapshot?.recentArtists.orEmpty()
    return buildList {
        add("a workout that keeps building")
        artists.getOrNull(0)?.let { add("$it and artists like them") }
        add("songs I've had on repeat, but chill")
        add("late-night drive, 1 hour")
        artists.getOrNull(1)?.let { add("new music for fans of $it") }
        add("focus music, no vocals")
    }
}

@Composable
private fun PromptStage(
    request: String,
    onRequest: (String) -> Unit,
    snapshot: AiTasteSnapshot?,
    length: Int?,
    onLength: (Int) -> Unit,
    mix: AiMix,
    onMix: (AiMix) -> Unit,
    error: String?,
    focus: FocusRequester,
    onGenerate: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(18.dp))
            TasteDeck(
                covers = snapshot?.covers.orEmpty(),
                working = false,
                cardSize = 104.dp,
                modifier = Modifier.fillMaxWidth().height(170.dp),
            )
            Spacer(Modifier.height(18.dp))
            Column(Modifier.padding(horizontal = 22.dp)) {
                Eyebrow()
                Spacer(Modifier.height(6.dp))
                TasteLine(snapshot)
                Spacer(Modifier.height(18.dp))
                // The request is the page's headline: large type, with example requests typed in
                // while it is empty.
                Box(Modifier.fillMaxWidth()) {
                    if (request.isEmpty()) TypedExamples(examplesFor(snapshot), active = true)
                    BasicTextField(
                        value = request,
                        onValueChange = onRequest,
                        cursorBrush = SolidColor(ZiroRed),
                        textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onGenerate() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 70.dp)
                            .focusRequester(focus)
                            .onFocusChanged { focused = it.isFocused },
                    )
                }
                val line by animateFloatAsState(if (focused || request.isNotEmpty()) 1f else 0.35f, tween(220), label = "ai-line")
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(Brush.horizontalGradient(listOf(ZiroRed.copy(alpha = line), ZiroRed.copy(alpha = line * 0.25f)))),
                )
                AnimatedVisibility(visible = error != null) {
                    Text(error.orEmpty(), color = Color(0xFFFF98A3), fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ideasFor(snapshot).forEach { idea -> Chip(idea, selected = request == idea) { onRequest(idea) } }
            }
            Spacer(Modifier.height(22.dp))
            Column(Modifier.padding(horizontal = 22.dp)) {
                OptionLabel("Length")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Lengths.forEach { n -> Chip("$n songs", selected = length == n) { onLength(n) } }
                }
                Spacer(Modifier.height(16.dp))
                OptionLabel("Mix")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("My favourites", selected = mix == AiMix.FAVOURITES) { onMix(AiMix.FAVOURITES) }
                    Chip("Balanced", selected = mix == AiMix.BALANCED) { onMix(AiMix.BALANCED) }
                    Chip("Discover", selected = mix == AiMix.DISCOVER) { onMix(AiMix.DISCOVER) }
                }
                if (snapshot != null && !snapshot.aiReady) {
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "No AI model is connected, so this uses your library and search only. " +
                            "Connect one in DJ settings under AI connection.",
                        color = ZiroTextSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            CreateButton(enabled = request.isNotBlank(), onClick = onGenerate)
        }
    }
}

@Composable
private fun Eyebrow() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SparkleGlyph(Modifier.size(15.dp), ZiroRed)
        Spacer(Modifier.width(7.dp))
        Text("AI PLAYLIST", color = ZiroTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
    }
}

@Composable
private fun OptionLabel(text: String) {
    Text(text, color = ZiroTextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
}

/** States plainly what the playlist is built from. */
@Composable
private fun TasteLine(snapshot: AiTasteSnapshot?) {
    val text = when {
        snapshot == null -> "Reading your listening…"
        snapshot.plays == 0 && snapshot.likedSongs == 0 -> "It gets more personal as you listen."
        else -> buildString {
            append("Built from your ")
            val parts = mutableListOf<String>()
            if (snapshot.likedSongs > 0) parts += "%,d liked songs".format(snapshot.likedSongs)
            if (snapshot.plays > 0) parts += "%,d plays".format(snapshot.plays)
            append(parts.joinToString(" and "))
            append('.')
        }
    }
    Text(text, color = ZiroTextSecondary, fontSize = 14.5.sp, lineHeight = 20.sp)
}

/** Types [examples] into the empty field one after another, with a caret, then erases each. */
@Composable
private fun TypedExamples(examples: List<String>, active: Boolean) {
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(examples, active) {
        if (!active || examples.isEmpty()) return@LaunchedEffect
        var index = 0
        com.music.spotui.ui.components.visibleDelay(500L)
        while (true) {
            val text = examples[index % examples.size]
            for (i in 1..text.length) {
                shown = text.substring(0, i)
                com.music.spotui.ui.components.visibleDelay(42L)
            }
            com.music.spotui.ui.components.visibleDelay(1800L)
            for (i in text.length downTo 0) {
                shown = text.substring(0, i)
                com.music.spotui.ui.components.visibleDelay(16L)
            }
            com.music.spotui.ui.components.visibleDelay(260L)
            index++
        }
    }
    Text(
        shown,
        color = ZiroTextSecondary.copy(alpha = 0.75f),
        fontSize = 27.sp,
        lineHeight = 33.sp,
        fontWeight = FontWeight.Bold,
    )
}

/**
 * The covers of the listener's most played songs fanned out like a hand of cards. They drift
 * gently; while a playlist is being built the fan opens and closes and the cards lift in turn.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun TasteDeck(covers: List<String>, working: Boolean, cardSize: Dp, modifier: Modifier) {
    val shown = covers.take(5)
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val clockState: androidx.compose.runtime.State<Float>?
    val spreadState: androidx.compose.runtime.State<Float>?
    if (active) {
        val transition = rememberInfiniteTransition(label = "deck")
        clockState = transition.animateFloat(
            0f, (2 * Math.PI).toFloat(),
            infiniteRepeatable(tween(if (working) 2600 else 7000, easing = LinearEasing)),
            label = "deck-clock",
        )
        spreadState = if (working) {
            transition.animateFloat(
                0.55f, 1.15f,
                infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "deck-spread",
            )
        } else null
    } else {
        clockState = null
        spreadState = null
    }
    val density = LocalDensity.current
    val cardPx = with(density) { cardSize.toPx() }
    val cardShape = remember { RoundedCornerShape(9.dp) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (shown.isEmpty()) {
            Box(
                Modifier
                    .size(cardSize)
                    .shadow(18.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(ZiroSurfaceRaised),
                contentAlignment = Alignment.Center,
            ) { SparkleGlyph(Modifier.size(cardSize * 0.36f), ZiroTextSecondary) }
            return@Box
        }
        val mid = (shown.size - 1) / 2f
        // Outer cards first so the middle card is on top.
        val order = remember(shown.size) { shown.indices.sortedByDescending { abs(it - mid) } }
        order.forEach { i ->
            val offset = i - mid
            GlideImage(
                model = shown[i],
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier
                    .size(cardSize)
                    .graphicsLayer {
                        val clock = clockState?.value ?: 0f
                        val spread = if (working) spreadState?.value ?: 1f else 1f
                        val phase = clock + i * 1.1f
                        val lift = if (clockState == null) 0f
                            else if (working) (sin(phase) * 0.5f + 0.5f) * cardPx * 0.16f
                            else sin(phase) * cardPx * 0.035f
                        translationX = offset * cardPx * 0.56f * spread
                        translationY = abs(offset) * abs(offset) * cardPx * 0.07f - lift
                        rotationZ = offset * 8.5f * spread
                        shadowElevation = 14.dp.toPx()
                        shape = cardShape
                        clip = true
                    },
            )
        }
    }
}

// ── Working ────────────────────────────────────────────────────────────

private val Steps = listOf("Reading your listening", "Planning the playlist", "Finding the songs", "Putting it in order")

private fun stepOf(status: String): Int = when {
    status.startsWith("Reading") -> 0
    status.startsWith("Planning") || status.startsWith("Gathering") || status.startsWith("Matching") -> 1
    status.startsWith("Finding") || status.startsWith("Searching") || status.startsWith("Adding") || status.startsWith("Filling") -> 2
    status.startsWith("Sequencing") -> 3
    else -> 0
}

@Composable
private fun WorkingStage(request: String, status: String, covers: List<String>) {
    val step = stepOf(status)
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        TasteDeck(covers = covers, working = true, cardSize = 118.dp, modifier = Modifier.fillMaxWidth().height(190.dp))
        Spacer(Modifier.height(26.dp))
        Text(
            "“${request.trim()}”",
            color = ZiroTextPrimary,
            fontSize = 21.sp,
            lineHeight = 27.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(26.dp))
        Column(Modifier.width(250.dp)) {
            Steps.forEachIndexed { i, label ->
                StepRow(label = if (i == step && status.isNotBlank() && i == 2) status else label, state = i.compareTo(step))
            }
        }
    }
}

/** One step of the build: done (state < 0), in progress (0) or still to come (> 0). */
@Composable
private fun StepRow(label: String, state: Int) {
    val alpha by animateFloatAsState(if (state > 0) 0.38f else 1f, tween(300), label = "step-alpha")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).graphicsLayer { this.alpha = alpha },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when {
                state < 0 -> Box(
                    Modifier.size(20.dp).clip(CircleShape).background(ZiroRed),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
                state == 0 -> CircularProgressIndicator(Modifier.size(18.dp), color = ZiroTextPrimary, strokeWidth = 2.dp)
                else -> Box(Modifier.size(8.dp).clip(CircleShape).background(ZiroTextSecondary))
            }
        }
        Spacer(Modifier.width(14.dp))
        Text(label, color = ZiroTextPrimary, fontSize = 15.5.sp, fontWeight = if (state == 0) FontWeight.Bold else FontWeight.Medium)
    }
}

// ── Review ─────────────────────────────────────────────────────────────

@Composable
private fun ReviewStage(
    draft: AiPlaylistDraft?,
    picks: List<AiPick>,
    name: String,
    onName: (String) -> Unit,
    tweak: String,
    onTweak: (String) -> Unit,
    onSendTweak: (String) -> Unit,
    onRemove: (AiPick) -> Unit,
    onPlay: (Int) -> Unit,
    onRegenerate: () -> Unit,
    onEditPrompt: () -> Unit,
    error: String?,
    saving: Boolean,
    onSave: () -> Unit,
) {
    if (draft == null) return
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
            item {
                Column(Modifier.padding(horizontal = 18.dp)) {
                    Spacer(Modifier.height(16.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Mosaic(
                            picks.map { it.cover }.filter { it.isNotBlank() }.distinct(),
                            Modifier.size(210.dp).shadow(26.dp, RoundedCornerShape(6.dp)),
                        )
                    }
                    Spacer(Modifier.height(22.dp))
                    Eyebrow()
                    Spacer(Modifier.height(6.dp))
                    BasicTextField(
                        value = name,
                        onValueChange = onName,
                        maxLines = 2,
                        cursorBrush = SolidColor(ZiroRed),
                        textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    )
                    if (draft.description.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(draft.description, color = ZiroTextSecondary, fontSize = 14.5.sp, lineHeight = 20.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stats(picks), color = ZiroTextSecondary, fontSize = 14.sp)
                    if (draft.note.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(draft.note, color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SaveButton(saving = saving, enabled = picks.isNotEmpty(), onClick = onSave)
                        Spacer(Modifier.width(6.dp))
                        IconAction(Icons.Default.Refresh, "Make a new mix", onRegenerate)
                        IconAction(Icons.Default.Edit, "Change the request", onEditPrompt)
                        Spacer(Modifier.weight(1f))
                        PlayCircle(enabled = picks.isNotEmpty()) { onPlay(0) }
                    }
                    AnimatedVisibility(visible = error != null) {
                        Text(error.orEmpty(), color = Color(0xFFFF98A3), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            itemsIndexed(picks, key = { _, pick -> pick.id }) { index, pick ->
                PickRow(pick, onPlay = { onPlay(index) }, onRemove = { onRemove(pick) }, modifier = Modifier.animateItem())
            }
        }
        // Quick revisions and a free-text request for changes, sent to the model with the draft.
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Tweaks.forEach { label -> Chip(label, selected = false, compact = true) { onSendTweak(label) } }
        }
        TextField(
            value = tweak,
            onValueChange = onTweak,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text("Ask for changes", color = ZiroTextSecondary, fontSize = 15.sp) },
            singleLine = true,
            textStyle = TextStyle(fontSize = 15.sp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSendTweak(tweak) }),
            trailingIcon = {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Apply changes",
                    tint = if (tweak.isBlank()) ZiroTextSecondary else ZiroRed,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(enabled = tweak.isNotBlank(), role = Role.Button) { onSendTweak(tweak) }
                        .padding(11.dp),
                )
            },
            shape = LookUi.round(24f),
            colors = fieldColors(),
        )
    }
}

private fun stats(picks: List<AiPick>): String {
    val minutes = picks.sumOf { it.durationMs.toLong() } / 60000
    val time = if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min" else "$minutes min"
    val fresh = picks.count { !it.familiar }
    return "${picks.size} songs · $time · $fresh new to you"
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PickRow(pick: AiPick, onPlay: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Play ${pick.title}") { onPlay() }
            .padding(start = 18.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(ZiroSurfaceRaised),
        ) {
            if (pick.cover.isNotBlank()) {
                GlideImage(model = pick.cover, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(pick.title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!pick.familiar) {
                    Text(
                        "NEW",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(ZiroRed)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(pick.artist, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (pick.reason.isNotBlank()) {
                Text(
                    pick.reason,
                    color = ZiroTextSecondary.copy(alpha = 0.7f),
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Remove ${pick.title}") { onRemove() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Close, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

/** Four covers in a square, like a playlist without its own picture, or one cover when there are fewer. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun Mosaic(covers: List<String>, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(ZiroSurfaceRaised)) {
        when {
            covers.size >= 4 -> Column(Modifier.fillMaxSize()) {
                for (row in 0..1) {
                    Row(Modifier.weight(1f)) {
                        for (col in 0..1) {
                            GlideImage(
                                model = covers[row * 2 + col],
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                                modifier = Modifier.weight(1f).fillMaxSize(),
                            )
                        }
                    }
                }
            }
            covers.isNotEmpty() -> GlideImage(
                model = covers.first(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// ── Controls ───────────────────────────────────────────────────────────

@Composable
internal fun Chip(label: String, selected: Boolean, compact: Boolean = false, onClick: () -> Unit) {
    val shape = LookUi.round(24f)
    Text(
        label,
        color = if (selected) Color.White else ZiroTextPrimary,
        fontSize = if (compact) 14.sp else 15.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .let {
                if (selected) it.background(ZiroRed)
                else LookUi.bg(it, ZiroSurfaceRaised.copy(alpha = 0.94f).value.toLong(), shape)
                    .border(1.dp, ZiroOutline.copy(alpha = 0.62f), shape)
            }
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = if (compact) 14.dp else 16.dp, vertical = if (compact) 8.dp else 10.dp),
    )
}

/** Full-width button that starts the build. */
@Composable
private fun CreateButton(enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) ZiroRed else ZiroSurfaceRaised)
            .clickable(enabled = enabled, role = Role.Button) { onClick() },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SparkleGlyph(Modifier.size(19.dp), if (enabled) Color.White else ZiroTextSecondary)
        Spacer(Modifier.width(10.dp))
        Text(
            "Create playlist",
            color = if (enabled) Color.White else ZiroTextSecondary,
            fontSize = 16.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun SaveButton(saving: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(50))
            .border(1.dp, ZiroTextPrimary.copy(alpha = if (enabled) 0.7f else 0.25f), RoundedCornerShape(50))
            .clickable(enabled = enabled && !saving, role = Role.Button) { onClick() }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (saving) {
            CircularProgressIndicator(Modifier.size(16.dp), color = ZiroTextPrimary, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (saving) "Saving" else "Save", color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** The page's play button: plays the draft as a preview, before it is saved. */
@Composable
internal fun PlayCircle(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (enabled) ZiroRed else ZiroSurfaceRaised)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Play") { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
    }
}

@Composable
internal fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(46.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = ZiroTextSecondary, modifier = Modifier.size(25.dp))
    }
}

@Composable
private fun fieldColors() = TextFieldDefaults.colors(
    focusedTextColor = ZiroTextPrimary,
    unfocusedTextColor = ZiroTextPrimary,
    focusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
    unfocusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
    cursorColor = ZiroRed,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
)
