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
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.modes.AppModes
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Controls
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.Lang
import com.music.spotui.stream.WhatsNew
import com.music.spotui.ui.extensions.ExtensionIcon
import com.music.spotui.ui.extensions.ExtensionsViewModel
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.plugins.ProviderQualityTiers
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "SpotishitSetup"

/** The sources prepared by setup, in the order saved for playback and downloads. */
private val DEFAULT_SOURCES = listOf(
    ProviderDefaults.NOTEBURNER_ID to "NoteBurner",
    SpotifyAccountPool.SIDIFY_ID to "Sidify",
    ProviderDefaults.DIRECT_ID to "Direct",
    ProviderDefaults.YOUTUBE_ID to "YouTube & Alternative",
)

/** The play and download order the setup screen saves. */
internal val DEFAULT_PLAY_ORDER = DEFAULT_SOURCES.map { (id, _) -> id }

/** State of one row on the setup screen. */
private enum class TaskState { WAITING, RUNNING, DONE, SKIPPED }

/** One row on the setup screen. */
private class SetupTask(val id: String, val title: String) {
    var state by mutableStateOf(TaskState.WAITING)
    var note by mutableStateOf("")
}

/**
 * "Getting things ready for you": the last step of the first start.
 *
 * With Spotify enabled, installs the default catalog extensions and saves the source order.
 */
@Composable
fun SetupScreen(navController: NavController) {
    val context = LocalContext.current
    val store = hiltViewModel<ExtensionsViewModel>().store
    val storeState by store.state.collectAsState()
    val spotify = remember { AppModes.spotifyEnabled(context) }

    val tasks = remember {
        mutableStateListOf<SetupTask>().apply {
            if (spotify) {
                DEFAULT_SOURCES.forEach { (id, name) -> add(SetupTask(id, name)) }
                add(SetupTask("order", "Play order"))
            }
            add(SetupTask("library", if (spotify) "Your library" else "Music on this phone"))
        }
    }
    var finished by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val completed = tasks.count { it.state == TaskState.DONE || it.state == TaskState.SKIPPED }
    val progress by animateFloatAsState(
        completed.toFloat() / tasks.size.coerceAtLeast(1),
        spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessVeryLow),
        label = "setup-progress",
    )

    BackHandler(enabled = true) { /* The setup finishes on its own; Back waits for it. */ }

    LaunchedEffect(Unit) {
        delay(650)
        runSetup(context, store, tasks, spotify)
        delay(250)
        OnboardingState.finish(context)
        finished = true
        // Let "You're all set" settle, then zoom through the ball into Home.
        delay(1_300)
        leaving = true
        delay(520)
        navController.navigate(Controls.start(Routes.Home.route)) {
            popUpTo(Routes.Setup.route) { inclusive = true }
        }
        (context as? Activity)?.let(WhatsNew::show)
    }

    val zoom by animateFloatAsState(if (leaving) 7f else 1f, tween(560, easing = FastOutSlowInEasing), label = "zoom")
    val fade by animateFloatAsState(if (leaving) 0f else 1f, tween(420), label = "setup-fade")

    Box(Modifier.fillMaxSize()) {
        SignatureBackdrop(intensity = if (finished) 1f else 0.75f)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(18.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    alpha = if (leaving) fade.coerceAtLeast(0f) else 1f
                },
            ) {
                ProgressHalo(progress = progress, working = !finished, modifier = Modifier.size(210.dp))
                DiscoBall(size = 96.dp, spinning = !finished)
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer { alpha = fade },
            ) {
                AnimatedContent(
                    targetState = finished,
                    transitionSpec = {
                        (fadeIn(tween(360, 120)) + slideInVertically(tween(420)) { it / 3 }) togetherWith
                            (fadeOut(tween(200)) + slideOutVertically(tween(260)) { -it / 3 })
                    },
                    label = "setup-title",
                ) { done ->
                    Text(
                        text = if (done) Lang.t("You're all set") else Lang.t("Getting things ready for you"),
                        color = Color.White,
                        fontFamily = AppTitle,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().riseIn(120),
                    )
                }
                Spacer(Modifier.height(6.dp))
                val running = tasks.firstOrNull { it.state == TaskState.RUNNING }
                AnimatedContent(
                    targetState = when {
                        finished -> Lang.t("Your music is ready to play.")
                        running != null -> runningLine(running)
                        else -> Lang.t("This only takes a moment.")
                    },
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) },
                    label = "setup-line",
                ) { line ->
                    Text(
                        text = line,
                        color = BrandMuted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().riseIn(200),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    tasks.forEachIndexed { index, task ->
                        val listing = (storeState.installed + storeState.discover).firstOrNull { it.id == task.id }
                        val phase = listing?.phase
                        val fraction = when (phase) {
                            is ExtensionPhase.Installing -> phase.progress
                            is ExtensionPhase.Updating -> phase.progress
                            else -> null
                        }
                        TaskRow(
                            task = task,
                            iconUrl = listing?.iconUrl,
                            brandColor = listing?.brandColor,
                            installFraction = fraction,
                            modifier = Modifier.riseIn(320 + index * 110, 18.dp),
                        )
                    }
                    if (spotify) {
                        Text(
                            text = Lang.t("NoteBurner and Sidify use your Spotify session."),
                            color = BrandFaint,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, start = 8.dp, end = 8.dp)
                                .riseIn(900),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

/** The one-line status under the title while [task] runs. */
private fun runningLine(task: SetupTask): String = when (task.id) {
    "order" -> Lang.t("Setting your play order…")
    "library" -> Lang.t("Warming up your library…")
    ProviderDefaults.DIRECT_ID -> Lang.t("Preparing Direct…")
    else -> Lang.t("Installing") + " " + task.title + "…"
}

/** Runs every setup task in order. Each row stays on screen long enough to be read. */
private suspend fun runSetup(
    context: Context,
    store: ExtensionStore,
    tasks: List<SetupTask>,
    spotify: Boolean,
) {
    if (spotify) {
        // Wait briefly for the plugin host, which starts with the application.
        withTimeoutOrNull(6_000) {
            while (SpotishitPlugins.host == null) delay(100)
        }
        runCatching { store.setAllowHostAccounts(true) }
        runCatching { store.refreshCatalog(force = false) }
    }
    for (task in tasks) {
        task.state = TaskState.RUNNING
        val started = System.currentTimeMillis()
        val ok = runCatching {
            when (task.id) {
                "order" -> applyDefaultOrder()
                ProviderDefaults.DIRECT_ID -> true // The app registers Direct at startup.
                "library" -> {
                    if (AppModes.localEnabled(context)) LocalLibraryStore.ensureStarted(context)
                    true
                }
                else -> installExtension(store, task)
            }
        }.onFailure { Log.w(TAG, "setup task ${task.id} failed", it) }.getOrDefault(false)
        val elapsed = System.currentTimeMillis() - started
        if (elapsed < 750) delay(750 - elapsed)
        if (ok) {
            task.state = TaskState.DONE
        } else {
            if (task.note.isBlank()) task.note = Lang.t("Skipped. Add it later in Extensions.")
            task.state = TaskState.SKIPPED
        }
        delay(140)
    }
}

/** Installs one catalog extension unless it is already installed. Returns true when it is installed. */
private suspend fun installExtension(store: ExtensionStore, task: SetupTask): Boolean {
    fun installed(): Boolean = store.state.value.installed.any {
        it.id == task.id &&
            it.phase !is ExtensionPhase.Broken
    }
    if (installed()) {
        task.note = Lang.t("Already installed")
        return true
    }
    store.install(task.id)
    // The store publishes the new list shortly after the install returns.
    val ok = withTimeoutOrNull(4_000) {
        while (!installed()) delay(120)
        true
    } ?: false
    if (!ok) {
        val broken = store.state.value.installed.firstOrNull { it.id == task.id }?.phase as? ExtensionPhase.Broken
        Log.w(TAG, "install ${task.id} did not finish: ${broken?.message}")
    }
    return ok
}

/**
 * Saves the default play and download order for every quality tier. Providers the user already
 * had in a saved order keep their place after the four default ones.
 */
private fun applyDefaultOrder(): Boolean {
    val ordering = SpotishitPlugins.host?.orderingStore ?: return false
    for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
        val existing = ordering.getPreferredOrder(capability).orEmpty()
        val full = DEFAULT_PLAY_ORDER + existing.filter { it !in DEFAULT_PLAY_ORDER }
        ordering.setProviderOrder(capability, full)
        ProviderQualityTiers.all.forEach { tier ->
            val tierExisting = ordering.getPreferredOrder(capability, tier.value).orEmpty()
            ordering.setProviderOrder(capability, DEFAULT_PLAY_ORDER + tierExisting.filter { it !in DEFAULT_PLAY_ORDER }, tier.value)
        }
    }
    return true
}

/** A rotating red arc around the mirror ball, filling up with the setup progress. */
@Composable
private fun ProgressHalo(progress: Float, working: Boolean, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "halo-spin")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    val shine by animateFloatAsState(if (working) 1f else 0f, tween(600), label = "halo-shine")
    Canvas(modifier) {
        val stroke = 4.dp.toPx()
        val inset = stroke * 2
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = Color.White.copy(alpha = 0.08f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(stroke),
        )
        drawArc(
            brush = Brush.sweepGradient(listOf(BrandCrimson, BrandRed, BrandRedHot, BrandRed)),
            startAngle = -90f,
            sweepAngle = 360f * progress.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
        if (shine > 0f) {
            drawArc(
                color = Color.White.copy(alpha = 0.55f * shine),
                startAngle = spin,
                sweepAngle = 26f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke * 0.6f, cap = StrokeCap.Round),
            )
        }
    }
}

/** One setup row: icon, name, status line, thin progress bar and the state mark. */
@Composable
private fun TaskRow(
    task: SetupTask,
    iconUrl: String?,
    brandColor: Long?,
    installFraction: Float?,
    modifier: Modifier = Modifier,
) {
    val active = task.state == TaskState.RUNNING
    val light by animateFloatAsState(if (active) 1f else 0f, tween(300), label = "row-light")
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(BrandSurface.copy(alpha = 0.66f), Color(0xFF2E0E17), light))
            .border(1.dp, androidx.compose.ui.graphics.lerp(BrandOutline, BrandRed.copy(alpha = 0.8f), light), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (task.id) {
                "order" -> GlyphTile { OrderGlyph() }
                "library" -> GlyphTile { LibraryGlyph() }
                else -> ExtensionIcon(
                    name = task.title,
                    iconUrl = iconUrl,
                    brandColor = brandColor,
                    size = 40.dp,
                    id = task.id,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text = Lang.t(task.title), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val status = when (task.state) {
                    TaskState.WAITING -> Lang.t("Waiting")
                    TaskState.RUNNING -> when (task.id) {
                        "order" -> Lang.t("NoteBurner, Sidify, Direct, YouTube")
                        "library", ProviderDefaults.DIRECT_ID -> Lang.t("Preparing")
                        else -> installFraction?.let { Lang.t("Installing") + " " + (it * 100).toInt() + "%" }
                            ?: Lang.t("Installing")
                    }
                    TaskState.DONE -> task.note.ifBlank { Lang.t("Ready") }
                    TaskState.SKIPPED -> task.note
                }
                Text(
                    text = status,
                    color = if (task.state == TaskState.SKIPPED) Color(0xFFFFB4A9) else BrandMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            StateMark(task.state)
        }
        AnimatedVisibility(visible = active) {
            Column {
                Spacer(Modifier.height(10.dp))
                ThinProgress(installFraction)
            }
        }
    }
}

/** Small rounded tile holding a drawn glyph, sized like an extension icon. */
@Composable
private fun GlyphTile(content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(percent = 22))
            .background(Brush.linearGradient(listOf(BrandRedHot, BrandCrimson))),
    ) { content() }
}

/** Four stacked bars of falling length: the glyph for the play order. */
@Composable
private fun OrderGlyph() {
    Canvas(Modifier.size(20.dp)) {
        for (i in 0 until 4) {
            val y = size.height * (0.15f + i * 0.23f)
            drawLine(
                Color.White,
                Offset(0f, y),
                Offset(size.width * (1f - i * 0.18f), y),
                strokeWidth = 2.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** A record with a highlight: the glyph for the library. */
@Composable
private fun LibraryGlyph() {
    Canvas(Modifier.size(20.dp)) {
        drawCircle(Color.White, radius = size.minDimension / 2f, style = Stroke(2.2.dp.toPx()))
        drawCircle(Color.White, radius = size.minDimension / 7f)
    }
}

/** Waiting dot, spinning ring, popping check, or a muted info mark for a skipped task. */
@Composable
private fun StateMark(state: TaskState) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = state,
            transitionSpec = {
                (fadeIn(tween(200)) + androidx.compose.animation.scaleIn(spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium), initialScale = 0.3f)) togetherWith
                    fadeOut(tween(120))
            },
            label = "state-mark",
        ) { shown ->
            when (shown) {
                TaskState.WAITING -> Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f)),
                )
                TaskState.RUNNING -> Spinner()
                TaskState.DONE -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(BrandRed),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = Lang.t("Ready"), tint = Color.White, modifier = Modifier.size(16.dp))
                }
                TaskState.SKIPPED -> Icon(
                    Icons.Filled.Info,
                    contentDescription = Lang.t("Skipped"),
                    tint = Color(0xFFFFB4A9),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** A small spinning red arc. */
@Composable
private fun Spinner() {
    val transition = rememberInfiniteTransition(label = "row-spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "row-spin",
    )
    Canvas(Modifier.size(22.dp)) {
        drawArc(
            brush = Brush.sweepGradient(listOf(Color.Transparent, BrandRedHot)),
            startAngle = angle,
            sweepAngle = 280f,
            useCenter = false,
            style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/**
 * Thin bar under a running row: the install fraction when the store reports one, otherwise a
 * light that sweeps back and forth.
 */
@Composable
private fun ThinProgress(fraction: Float?) {
    val transition = rememberInfiniteTransition(label = "thin-progress")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "sweep",
    )
    val shown by animateFloatAsState(fraction ?: 0f, tween(250), label = "fraction")
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(50)),
    ) {
        drawRect(Color.White.copy(alpha = 0.08f))
        if (fraction != null) {
            drawRect(
                Brush.horizontalGradient(listOf(BrandRed, BrandRedHot)),
                size = Size(size.width * shown, size.height),
            )
        } else {
            val width = size.width * 0.32f
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, BrandRedHot, Color.Transparent), startX = (size.width - width) * sweep, endX = (size.width - width) * sweep + width),
                topLeft = Offset((size.width - width) * sweep, 0f),
                size = Size(width, size.height),
            )
        }
    }
}
