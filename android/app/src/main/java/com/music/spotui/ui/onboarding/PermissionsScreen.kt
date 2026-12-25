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

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.NavController
import com.music.spotui.accounts.SpotifyAccountsActivity
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.modes.AppModes
import com.music.spotui.power.BackgroundUse
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberPermissionQuestion
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay

/** Progress from the permissions screen through the optional accounts screen. */
private enum class PermissionsStep { REQUESTS, ACCOUNTS, SETUP }

/**
 * Permissions step of the first start, shown after sign-in and before the setup screen.
 *
 * Two short groups, each item a single line with a toggle:
 * - Recommended: notifications (playback controls on the lock screen; Android 13 and later only)
 *   and background use (see [BackgroundUse]). Android ends the music of an app whose background
 *   use is restricted as soon as the listener leaves it.
 * - Optional: music files (needed for Local; otherwise used to find saved songs).
 * Spotify listeners are offered extra accounts after leaving the permissions screen.
 *
 * "Turn on recommended" asks for the recommended items one after another; nothing is required to
 * continue. A permission the system no longer shows a dialog for opens the app's system settings,
 * and so does a restriction of background use that the dialog of the phone's Android cannot lift.
 * Turning a toggle on lights its icon with a short pulse.
 */
@Composable
fun PermissionsScreen(navController: NavController) {
    val context = LocalContext.current
    val spotify = remember { AppModes.spotifyEnabled(context) }
    val local = remember { AppModes.localEnabled(context) }

    // Bumped whenever the screen resumes or a request returns, so every toggle re-reads its state.
    var revision by remember { mutableIntStateOf(0) }
    var step by rememberSaveable { mutableStateOf(PermissionsStep.REQUESTS) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val needsNotificationAsk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val notificationsOn = remember(revision) {
        !needsNotificationAsk ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val backgroundOn = remember(revision) { BackgroundUse.allowed(context) }
    val filesOn = remember(revision) { LocalLibraryStore.hasAudioPermission(context) }
    val accountsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        step = PermissionsStep.SETUP
    }

    // Only shown, and so only asked, from Android 13 on.
    @SuppressLint("InlinedApi")
    val notifications = rememberPermissionQuestion(Manifest.permission.POST_NOTIFICATIONS) { revision++ }
    val files = rememberPermissionQuestion(LocalLibraryStore.audioPermission()) { granted ->
        if (granted) {
            DownloadRecognition.scheduleRefresh(context)
            if (local) LocalLibraryStore.ensureStarted(context)
        }
        revision++
    }

    // Background use follows the answer about notifications when both are asked for at once.
    var backgroundNext by rememberSaveable { mutableStateOf(false) }
    // What was opened for background use; the listener comes back from it.
    var backgroundStep by rememberSaveable { mutableStateOf<BackgroundUse.Step?>(null) }
    val askBackground: () -> Unit = { backgroundStep = BackgroundUse.request(context) }
    LaunchedEffect(revision) {
        if (backgroundNext) {
            backgroundNext = false
            if (!backgroundOn) askBackground()
        } else {
            backgroundStep?.let { BackgroundUse.complete(context, it) }
            backgroundStep = null
        }
    }

    val recommendedMissing = !notificationsOn || !backgroundOn
    val turnOnRecommended: () -> Unit = {
        if (!notificationsOn && (backgroundOn || !notifications.blocked)) {
            backgroundNext = !backgroundOn
            notifications.ask(settingsInstead = !backgroundNext)
        } else {
            askBackground()
        }
    }

    val next: () -> Unit = {
        if (step == PermissionsStep.REQUESTS) {
            // The regular start-up asks once for saved-music access; this screen already offered it.
            context.getSharedPreferences("spotishit_music_folder", Context.MODE_PRIVATE)
                .edit().putBoolean("asked_audio_access", true).apply()
            OnboardingState.markNotificationsAsked(context)
            if (spotify) {
                step = PermissionsStep.ACCOUNTS
                accountsLauncher.launch(SpotifyAccountsActivity.intent(context, onboarding = true))
            } else {
                step = PermissionsStep.SETUP
            }
        }
    }

    LaunchedEffect(step) {
        if (step == PermissionsStep.SETUP) {
            delay(300)
            navController.navigate(Routes.Setup.route) {
                popUpTo(Routes.Permissions.route) { inclusive = true }
            }
        }
    }

    BackHandler(enabled = true) { next() }

    val fade by animateFloatAsState(if (step == PermissionsStep.REQUESTS) 1f else 0f, tween(280), label = "permissions-fade")

    Box(Modifier.fillMaxSize()) {
        SignatureBackdrop(intensity = 0.75f)
        // On short landscape screens the heading stays on the left and the switches on the right.
        OnboardingFrame(
            modifier = Modifier.graphicsLayer { alpha = fade },
            horizontalPadding = 22.dp,
            art = { side, height ->
                Spacer(Modifier.height(if (side) 0.dp else 8.dp))
                // Beside the content the ball shrinks on very short screens so the title and
                // subtitle stay in view.
                val ball = if (side) (height * 0.22f).coerceIn(56.dp, 88.dp) else ballBeside(74.dp, PAGE_HEIGHT, height)
                if (ball > 0.dp) DiscoBall(size = ball) else Spacer(Modifier.height(topWithoutBall() - 8.dp))
                if (side || !headingScrolls(height)) Heading()
                Spacer(Modifier.height(if (side) 0.dp else 24.dp))
            },
        ) { side, height ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (side) {
                    Spacer(Modifier.height(16.dp))
                } else if (headingScrolls(height)) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) { Heading() }
                }
                GroupLabel(Lang.t("Recommended"), Modifier.riseIn(190))
                if (needsNotificationAsk) {
                    ToggleRow(
                        title = Lang.t("Notifications"),
                        caption = Lang.t("Controls on your lock screen"),
                        on = notificationsOn,
                        onTurnOn = { notifications.ask() },
                        icon = { Icon(Icons.Filled.Notifications, null, tint = Color.White, modifier = Modifier.size(22.dp)) },
                        modifier = Modifier.riseIn(240, 16.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                }
                ToggleRow(
                    title = Lang.t("Background use"),
                    caption = Lang.t("Keeps music playing"),
                    on = backgroundOn,
                    onTurnOn = askBackground,
                    icon = { Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(24.dp)) },
                    modifier = Modifier.riseIn(300, 16.dp),
                )
                Spacer(Modifier.height(22.dp))
                GroupLabel(Lang.t("Optional"), Modifier.riseIn(360))
                ToggleRow(
                    title = Lang.t("Music files"),
                    caption = if (local) Lang.t("Play songs stored on this phone") else Lang.t("Find songs you saved"),
                    on = filesOn,
                    onTurnOn = { files.ask() },
                    icon = { NoteGlyph() },
                    modifier = Modifier.riseIn(410, 16.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            AnimatedContent(
                targetState = recommendedMissing,
                transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) },
                label = "permissions-action",
                modifier = Modifier.riseIn(520, 30.dp),
            ) { missing ->
                GlowButton(
                    text = if (missing) Lang.t("Turn on recommended") else Lang.t("Continue"),
                    onClick = if (missing) turnOnRecommended else next,
                )
            }
            AnimatedVisibility(visible = recommendedMissing, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    text = Lang.t("Not now"),
                    color = BrandMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = next)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

/** The height of the whole page at the usual text size. */
private val PAGE_HEIGHT = 660.dp

/** The title of the page and the line under it, below each other in a column. */
@Composable
private fun Heading() {
    Text(
        text = Lang.t("Almost there"),
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 30.sp,
        fontWeight = FontWeight.Black,
        textAlign = TextAlign.Center,
        modifier = Modifier.riseIn(60),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = Lang.t("Turn on what you like. Change it anytime."),
        color = BrandMuted,
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.riseIn(130),
    )
}

/** Small spaced capitals above a group of toggles. */
@Composable
private fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = BrandFaint,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.6.sp,
        modifier = modifier.padding(start = 6.dp, bottom = 10.dp),
    )
}

/**
 * One permission on a single line: a round icon, a title with a short caption, and a toggle.
 * When [on] turns true the icon lights red and a ring pulses out from it. Without [onTurnOff] it
 * stays on, as a permission does.
 */
@Composable
internal fun ToggleRow(
    title: String,
    caption: String,
    on: Boolean,
    onTurnOn: () -> Unit,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onTurnOff: () -> Unit = {},
) {
    val interaction = remember { MutableInteractionSource() }
    val light by animateFloatAsState(if (on) 1f else 0f, tween(360, easing = FastOutSlowInEasing), label = "row-light")
    val pulse = remember { Animatable(1f) }
    var wasOn by remember { mutableStateOf(on) }
    LaunchedEffect(on) {
        if (on && !wasOn) {
            pulse.snapTo(0f)
            pulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
        }
        wasOn = on
    }
    val shape = RoundedCornerShape(22.dp)
    val titleStyle = LocalTextStyle.current.copy(fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.98f)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.045f + 0.03f * light))
            .border(1.dp, androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.08f), BrandRed.copy(alpha = 0.55f), light), shape)
            .toggleable(on, interactionSource = interaction, indication = null, role = Role.Switch) { if (it) onTurnOn() else onTurnOff() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // Without room for the longest word of the title beside it, the icon is left out.
        val word = title.split(' ').maxBy(String::length)
        val room = with(LocalDensity.current) { (maxWidth - ICON - ICON_GAP - TOGGLE_GAP - TOGGLE_WIDTH).toPx() }
        val withIcon = remember(word, room, titleStyle) { measurer.measure(word, titleStyle).size.width <= room }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (withIcon) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(ICON)
                        .drawBehind {
                            if (pulse.value < 1f) {
                                drawCircle(
                                    color = BrandRedHot.copy(alpha = 0.5f * (1f - pulse.value)),
                                    radius = size.minDimension / 2f * (1f + pulse.value * 0.9f),
                                    style = Stroke(2.dp.toPx()),
                                )
                            }
                            if (light > 0f) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        listOf(BrandRed.copy(alpha = 0.5f * light), Color.Transparent),
                                        radius = size.minDimension * 0.9f,
                                    ),
                                    radius = size.minDimension * 0.9f,
                                )
                            }
                        }
                        .clip(CircleShape)
                        .background(androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.08f), BrandRed, light)),
                ) { icon() }
                Spacer(Modifier.width(ICON_GAP))
            }
            Column(Modifier.weight(1f)) {
                Text(text = title, color = Color.White, style = titleStyle)
                Text(
                    text = caption,
                    color = BrandMuted,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.width(TOGGLE_GAP))
            GlowToggle(on = on, light = light)
        }
    }
}

private val ICON = 44.dp
private val ICON_GAP = 14.dp
private val TOGGLE_GAP = 10.dp
private val TOGGLE_WIDTH = 50.dp

/** A pill toggle whose knob slides right and lights red when [on]. */
@Composable
private fun GlowToggle(on: Boolean, light: Float) {
    val knob by animateFloatAsState(
        if (on) 1f else 0f,
        spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "knob",
    )
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .size(width = TOGGLE_WIDTH, height = 30.dp)
            .clip(RoundedCornerShape(50))
            .background(androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.12f), BrandRed, light)),
    ) {
        Box(
            Modifier
                .offset(x = (3f + 20f * knob).dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.7f + 0.3f * light)),
        )
    }
}

/** A music note: the glyph for music files. */
@Composable
private fun NoteGlyph() {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 2.4.dp.toPx()
        val stemX = size.width * 0.68f
        drawLine(Color.White, Offset(stemX, size.height * 0.72f), Offset(stemX, size.height * 0.08f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(Color.White, Offset(stemX, size.height * 0.08f), Offset(size.width * 0.95f, size.height * 0.24f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawCircle(Color.White, radius = size.width * 0.2f, center = Offset(stemX - size.width * 0.2f, size.height * 0.76f))
    }
}
