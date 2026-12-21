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

package com.music.spotui.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.modes.AppModes
import com.music.spotui.playcount.PlayCountSettings
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The steps of the welcome flow, in order. */
private enum class WelcomeStep { WELCOME, LANGUAGE, MODES }

/**
 * First-start welcome flow, shown once on a new install.
 *
 * Steps: a branded welcome, the app language, and the listening modes (Spotify, music on this
 * phone, or both, plus "Count plays on Spotify"). Every step shares the animated red backdrop and
 * the mirror ball, which shrinks to the top once the welcome is passed. Finishing opens the
 * sign-in when Spotify was chosen without a session, otherwise the permissions screen
 * ([PermissionsScreen]), which leads to the setup screen ([SetupScreen]).
 *
 * Choosing a language other than English (US) restarts the app so every screen loads its strings;
 * the flow then resumes at the modes step.
 */
@Composable
fun OnboardingScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resumed = remember { OnboardingState.resumeStep(context) }
    var step by rememberSaveable {
        mutableStateOf(
            when (resumed) {
                WelcomeStep.MODES.name -> WelcomeStep.MODES
                else -> WelcomeStep.WELCOME
            },
        )
    }
    var spotifySelected by rememberSaveable { mutableStateOf(true) }
    var localSelected by rememberSaveable { mutableStateOf(false) }
    var countPlays by rememberSaveable { mutableStateOf(PlayCountSettings.enabled(context)) }
    var leaving by remember { mutableStateOf(false) }

    val steps = remember {
        if (Lang.chosen(context)) listOf(WelcomeStep.WELCOME, WelcomeStep.MODES)
        else WelcomeStep.entries.toList()
    }

    val finish: () -> Unit = {
        AppModes.setModes(context, spotify = spotifySelected, local = localSelected, chosen = true)
        PlayCountSettings.setEnabled(context, countPlays)
        if (localSelected) LocalLibraryStore.ensureStarted(context)
        OnboardingState.welcomeFinished(context)
        // The optional accounts screen follows permissions in this flow.
        OnboardingState.skipPlaybackAccountPrompt(context)
        leaving = true
        scope.launch {
            delay(320)
            val target = if (spotifySelected && SpotifySession.spDc(context).isBlank()) {
                Routes.Login.route
            } else {
                Routes.Permissions.route
            }
            navController.navigate(target) {
                popUpTo(Routes.Onboarding.route) { inclusive = true }
            }
        }
    }

    BackHandler(enabled = step != WelcomeStep.WELCOME) {
        step = when (step) {
            WelcomeStep.MODES -> if (WelcomeStep.LANGUAGE in steps) WelcomeStep.LANGUAGE else WelcomeStep.WELCOME
            else -> WelcomeStep.WELCOME
        }
    }

    // The ball opens from a point on the first frame of the welcome.
    val entrance = remember { Animatable(if (step == WelcomeStep.WELCOME) 0f else 1f) }
    LaunchedEffect(Unit) {
        delay(120)
        entrance.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessVeryLow))
    }
    val isWelcome = step == WelcomeStep.WELCOME
    val exitFade by animateFloatAsState(if (leaving) 0f else 1f, tween(300), label = "leave")

    Box(Modifier.fillMaxSize()) {
        SignatureBackdrop(intensity = if (isWelcome) 1f else 0.7f)
        // On short landscape screens the ball stays beside the steps instead of above them.
        OnboardingFrame(
            modifier = Modifier.graphicsLayer { alpha = exitFade },
            art = { side, height ->
                val ballSize by animateDpAsState(
                    when {
                        side && isWelcome -> (height * 0.42f).coerceIn(84.dp, 150.dp)
                        side -> (height * 0.26f).coerceIn(58.dp, 96.dp)
                        isWelcome -> 150.dp
                        else -> 58.dp
                    },
                    spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessLow),
                    label = "ball-size",
                )
                val ballTop by animateDpAsState(
                    if (isWelcome && !side) 72.dp else 0.dp,
                    spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow),
                    label = "ball-top",
                )
                Box(
                    // The springs overshoot a little; padding and sizes must stay non-negative.
                    modifier = Modifier.fillMaxWidth().padding(top = ballTop.coerceAtLeast(0.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    DiscoBall(size = ballSize.coerceAtLeast(1.dp), entrance = entrance.value, haloStrength = if (isWelcome) 1f else 0.7f)
                }
                if (!isWelcome) {
                    StepDots(
                        count = steps.size - 1,
                        current = (steps.indexOf(step) - 1).coerceAtLeast(0),
                        modifier = Modifier.padding(top = if (side) 16.dp else 0.dp, bottom = 6.dp),
                    )
                }
            },
        ) { side, _ ->
            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    stepTransition(forward)
                },
                label = "welcome-step",
            ) { shown ->
                when (shown) {
                    WelcomeStep.WELCOME -> WelcomeBody(
                        compact = side,
                        onStart = {
                            step = if (WelcomeStep.LANGUAGE in steps) WelcomeStep.LANGUAGE else WelcomeStep.MODES
                        },
                    )
                    WelcomeStep.LANGUAGE -> LanguageBody(
                        headingInList = side,
                        onChosen = { code ->
                            if (code == Lang.defaultTag()) {
                                Lang.choose(context, code, false)
                                step = WelcomeStep.MODES
                            } else {
                                OnboardingState.saveStep(context, WelcomeStep.MODES.name)
                                leaving = true
                                scope.launch {
                                    delay(340)
                                    Lang.choose(context, code, true)
                                }
                            }
                        },
                    )
                    WelcomeStep.MODES -> ModesBody(
                        spotify = spotifySelected,
                        local = localSelected,
                        countPlays = countPlays,
                        onSpotify = { spotifySelected = !spotifySelected },
                        onLocal = { localSelected = !localSelected },
                        onCountPlays = { countPlays = it },
                        onContinue = finish,
                    )
                }
            }
        }
    }
}

/** Slides the next step in from the side it comes from, with a fade and a slight scale. */
private fun stepTransition(forward: Boolean): ContentTransform {
    val direction = if (forward) 1 else -1
    return (
        slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessLow)) { it / 4 * direction } +
            fadeIn(tween(380, delayMillis = 90)) +
            scaleIn(tween(420, easing = FastOutSlowInEasing), initialScale = 0.97f)
        ) togetherWith (
        slideOutHorizontally(tween(320, easing = FastOutSlowInEasing)) { -it / 5 * direction } +
            fadeOut(tween(200))
        )
}

/**
 * The first step: the wordmark spelled out letter by letter, a tagline and "Get started". With
 * [compact] (beside the ball on short landscape screens) the content is centred and kept close
 * together. The page scrolls when the window is too short for it.
 */
@Composable
private fun WelcomeBody(compact: Boolean, onStart: () -> Unit) {
    FitOrScroll(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        centred = compact,
    ) {
        Spacer(Modifier.height(if (compact) 8.dp else 28.dp))
        Text(
            text = Lang.t("Welcome to"),
            color = BrandMuted,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.riseIn(500),
        )
        Spacer(Modifier.height(4.dp))
        Wordmark(startDelayMs = 620)
        Spacer(Modifier.height(14.dp))
        Text(
            text = Lang.t("Your music, beautifully played. Streaming, lossless and your own files in one player."),
            color = BrandMuted,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.riseIn(1_250),
        )
        if (compact) Spacer(Modifier.height(26.dp)) else Spacer(Modifier.weight(1f))
        GlowButton(
            text = Lang.t("Get started"),
            onClick = onStart,
            modifier = Modifier.riseIn(1_450, 34.dp),
        )
        Spacer(Modifier.height(if (compact) 16.dp else 26.dp))
        Text(
            text = Lang.t("Presented by O.B.L"),
            color = BrandFaint,
            fontSize = 12.sp,
            modifier = Modifier.riseIn(1_650),
        )
        Spacer(Modifier.height(18.dp))
    }
}

/** "Spotishit" in large type; each letter drops in a little after the one before it. */
@Composable
private fun Wordmark(startDelayMs: Int) {
    val letters = "Spotishit"
    Row {
        letters.forEachIndexed { index, char ->
            val progress = remember { Animatable(0f) }
            LaunchedEffect(Unit) {
                delay((startDelayMs + index * 55).toLong())
                progress.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessLow))
            }
            Text(
                text = char.toString(),
                color = Color.White,
                fontFamily = AppTitle,
                fontSize = 46.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.graphicsLayer {
                    alpha = progress.value.coerceIn(0f, 1f)
                    translationY = (1f - progress.value) * -26.dp.toPx()
                    val s = 0.6f + 0.4f * progress.value
                    scaleX = s
                    scaleY = s
                },
            )
        }
    }
}

/** Title and subtitle at the top of a step. */
@Composable
private fun StepHeading(title: String, subtitle: String) {
    Text(
        text = title,
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 28.sp,
        fontWeight = FontWeight.ExtraBold,
        lineHeight = 34.sp,
        modifier = Modifier.riseIn(60),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = subtitle,
        color = BrandMuted,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        modifier = Modifier.riseIn(140),
    )
}

/**
 * The language step: the phone's language first, then every language with a string table. With
 * [headingInList] (beside the ball on short landscape screens) the heading scrolls with the list,
 * so the list keeps room for its rows.
 */
@Composable
private fun LanguageBody(headingInList: Boolean, onChosen: (String) -> Unit) {
    val context = LocalContext.current
    val phone = remember { Lang.phoneLanguage(context) }
    val languages = remember {
        val all = Lang.languages(context).toMutableList()
        if (phone != null && phone != Lang.defaultTag()) {
            val index = all.indexOfFirst { it[0] == phone }
            if (index > 0) all.add(1, all.removeAt(index))
        }
        all
    }
    var chosen by rememberSaveable { mutableStateOf(Lang.defaultTag()) }
    val chosenName = languages.firstOrNull { it[0] == chosen }?.get(1) ?: chosen

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        val heading: @Composable () -> Unit = {
            StepHeading(
                title = Lang.t("Choose your language"),
                subtitle = Lang.t("Spotishit and the music it shows will use this language. You can change it any time in Settings."),
            )
        }
        Spacer(Modifier.height(10.dp))
        if (!headingInList) {
            heading()
            Spacer(Modifier.height(14.dp))
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (headingInList) {
                item(key = "heading") {
                    Column(Modifier.padding(bottom = 6.dp)) { heading() }
                }
            }
            itemsIndexed(languages, key = { _, item -> item[0] }) { index, item ->
                val detail = when {
                    item[0] == Lang.defaultTag() -> Lang.t("Default")
                    item[0] == phone -> Lang.t("Your phone's language")
                    item[2] != item[1] -> item[2]
                    else -> ""
                }
                LanguageRow(
                    name = item[1],
                    detail = detail,
                    selected = item[0] == chosen,
                    onClick = { chosen = item[0] },
                    modifier = if (index < 9) Modifier.riseIn(180 + index * 45, 16.dp) else Modifier,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        GlowButton(
            text = Lang.t("Continue in") + " " + chosenName,
            onClick = { onChosen(chosen) },
            modifier = Modifier.riseIn(260, 30.dp),
        )
        Spacer(Modifier.height(18.dp))
    }
}

/** One language choice; the selected row lights up red and shows a check. */
@Composable
private fun LanguageRow(
    name: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val light by animateFloatAsState(if (selected) 1f else 0f, tween(260), label = "language-light")
    val shape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.98f)
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(BrandSurface.copy(alpha = 0.72f), Color(0xFF3A0E19), light))
            .border(1.dp, androidx.compose.ui.graphics.lerp(BrandOutline, BrandRedHot, light), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (detail.isNotBlank()) {
                Text(text = detail, color = BrandMuted, fontSize = 12.sp)
            }
        }
        SelectionMark(selected)
    }
}

/** Round check mark that pops in when [selected] turns true. */
@Composable
private fun SelectionMark(selected: Boolean) {
    val pop by animateFloatAsState(
        if (selected) 1f else 0f,
        spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
        label = "check-pop",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .border(1.5.dp, if (selected) Color.Transparent else BrandOutline, CircleShape),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer {
                    scaleX = pop
                    scaleY = pop
                    alpha = pop.coerceIn(0f, 1f)
                }
                .clip(CircleShape)
                .background(BrandRed),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

/** The listening-modes step. */
@Composable
private fun ModesBody(
    spotify: Boolean,
    local: Boolean,
    countPlays: Boolean,
    onSpotify: () -> Unit,
    onLocal: () -> Unit,
    onCountPlays: (Boolean) -> Unit,
    onContinue: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(10.dp))
            StepHeading(
                title = Lang.t("How do you listen?"),
                subtitle = Lang.t("Pick one or both. You can change this any time in Settings."),
            )
            Spacer(Modifier.height(22.dp))
            ModeCard(
                title = Lang.t("Spotify"),
                subtitle = Lang.t("Your playlists, likes and Home from Spotify. Needs sign-in."),
                selected = spotify,
                onClick = onSpotify,
                selectedTile = Color(0xFF101010),
                icon = { _ ->
                    Icon(
                        painter = painterResource(R.drawable.ic_spotify_mark),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(28.dp),
                    )
                },
                modifier = Modifier.riseIn(220),
            )
            AnimatedVisibility(
                visible = spotify,
                enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow)) + fadeIn(tween(260, 80)),
                exit = shrinkVertically(tween(240)) + fadeOut(tween(160)),
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    CountPlaysRow(checked = countPlays, onCheckedChange = onCountPlays)
                }
            }
            Spacer(Modifier.height(14.dp))
            ModeCard(
                title = Lang.t("Local"),
                subtitle = Lang.t("Music files on this phone. No account needed."),
                selected = local,
                onClick = onLocal,
                icon = { tint ->
                    Icon(Icons.Filled.Phone, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                },
                modifier = Modifier.riseIn(320),
            )
            Spacer(Modifier.height(16.dp))
        }
        GlowButton(
            text = Lang.t("Continue"),
            onClick = onContinue,
            enabled = spotify || local,
            modifier = Modifier.riseIn(400, 30.dp),
        )
        Spacer(Modifier.height(18.dp))
    }
}

/** A large selectable card for one listening mode. */
@Composable
private fun ModeCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
    modifier: Modifier = Modifier,
    selectedTile: Color = BrandRed,
) {
    val interaction = remember { MutableInteractionSource() }
    val light by animateFloatAsState(if (selected) 1f else 0f, tween(320), label = "mode-light")
    val shape = RoundedCornerShape(24.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.97f)
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(BrandSurface.copy(alpha = 0.78f), Color(0xFF34101A), light))
            // The glow stays inside the card. Drawn outside it, the scrolling list clipped it to a
            // visible rectangle on wide screens.
            .drawBehind {
                if (light > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(BrandRed.copy(alpha = 0.32f * light), Color.Transparent),
                            center = Offset(size.width * 0.15f, size.height * 0.5f),
                            radius = size.width * 0.6f,
                        ),
                        radius = size.width * 0.6f,
                        center = Offset(size.width * 0.15f, size.height * 0.5f),
                    )
                }
            }
            .border(1.5.dp, androidx.compose.ui.graphics.lerp(BrandOutline, BrandRedHot, light), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(20.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.06f), selectedTile, light)),
        ) {
            icon(Color.White)
        }
        Column(Modifier.weight(1f)) {
            Text(text = title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(text = subtitle, color = BrandMuted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        SelectionMark(selected)
    }
}

/**
 * The "Count plays on Spotify" option under the Spotify choice: a headline, one line on what it
 * does, and two small facts about how it works. On by default; the same setting is in Settings >
 * Spotify Sync.
 */
@Composable
private fun CountPlaysRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val light by animateFloatAsState(if (checked) 1f else 0f, tween(280), label = "count-light")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp)
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(BrandSurface.copy(alpha = 0.6f), Color(0xFF26101A), light))
            .border(1.dp, androidx.compose.ui.graphics.lerp(BrandOutline, Color(0xFF1ED760).copy(alpha = 0.45f), light), shape)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1ED760).copy(alpha = 0.14f + 0.1f * light)),
            ) {
                PlayCountGlyph(Color(0xFF1ED760))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text = Lang.t("Count plays on Spotify"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    text = Lang.t("Your listens show up in Spotify history and stats."),
                    color = BrandMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = BrandRed,
                    checkedBorderColor = BrandRed,
                    uncheckedThumbColor = BrandMuted,
                    uncheckedTrackColor = BrandSurface,
                    uncheckedBorderColor = BrandOutline,
                ),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FactChip(Lang.t("Plays muted in the background"))
            FactChip(Lang.t("A little extra data"))
        }
    }
}

/** A small rounded label with one fact about a setting. */
@Composable
private fun FactChip(text: String) {
    Text(
        text = text,
        color = BrandMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Three rising bars: the glyph for counted plays. */
@Composable
private fun PlayCountGlyph(tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val stroke = 3.2.dp.toPx()
        val heights = listOf(0.45f, 0.75f, 1f)
        heights.forEachIndexed { i, h ->
            val x = size.width * (0.18f + i * 0.32f)
            drawLine(
                color = tint,
                start = Offset(x, size.height * 0.95f),
                end = Offset(x, size.height * (0.95f - 0.85f * h)),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
