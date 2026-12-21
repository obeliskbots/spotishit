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

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.music.spotui.stream.Lang
import com.music.spotui.stream.WhatsNew
import com.music.spotui.ui.extensions.ExtensionIcon
import com.music.spotui.ui.extensions.ExtensionsViewModel
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.plugins.ProviderQualityTiers
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "SpotishitSetup"

/** The sources prepared by setup for the standard tiers, in the order saved for them. */
private val DEFAULT_SOURCES = listOf(
    ProviderDefaults.NOTEBURNER_ID to "NoteBurner",
    SpotifyAccountPool.SIDIFY_ID to "Sidify",
    ProviderDefaults.DIRECT_ID to "Direct",
    ProviderDefaults.YOUTUBE_ID to "YouTube & Alternative",
)

/**
 * The lossless sources setup installs, in the order saved at the lossless tiers ahead of
 * [DEFAULT_SOURCES]. The standard tiers keep the order of [DEFAULT_SOURCES].
 */
private val LOSSLESS_SOURCES = ProviderDefaults.LOSSLESS_SEED.map { id ->
    id to when (id) {
        ProviderDefaults.AK1RA_ID -> "Ak1ra"
        ProviderDefaults.CYAN_ID -> "Cyan"
        ProviderDefaults.LOSSLESS_FLAC_ID -> "Lossless FLAC"
        ProviderDefaults.ARCOD_ID -> "ARCOD"
        ProviderDefaults.MONOCHROME_ID -> "Monochrome"
        ProviderDefaults.SPOTIFLAC_ID -> "SpotiFLAC"
        else -> id
    }
}

/** The play and download order the setup screen saves at the standard tiers. */
internal val DEFAULT_PLAY_ORDER = DEFAULT_SOURCES.map { (id, _) -> id }

/** The play and download order the setup screen saves at the lossless tiers. */
internal val DEFAULT_LOSSLESS_ORDER = LOSSLESS_SOURCES.map { (id, _) -> id } + DEFAULT_PLAY_ORDER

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
                (LOSSLESS_SOURCES + DEFAULT_SOURCES).forEach { (id, name) -> add(SetupTask(id, name)) }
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
        // Large screens switch to the wide layout once Home shows.
        (context as? Activity)?.let(WhatsNew::show)
    }

    val zoom by animateFloatAsState(if (leaving) 7f else 1f, tween(560, easing = FastOutSlowInEasing), label = "zoom")
    val fade by animateFloatAsState(if (leaving) 0f else 1f, tween(420), label = "setup-fade")

    Box(Modifier.fillMaxSize()) {
        SignatureBackdrop(intensity = if (finished) 1f else 0.75f)
        // On short landscape screens the progress ring stays on the left and the tasks on the right.
        OnboardingFrame(
            horizontalPadding = 24.dp,
            art = { side, height ->
                // Beside the tasks the ring takes most of the height, up to its normal size.
                val halo = if (side) (height * 0.7f).coerceIn(140.dp, 210.dp) else 210.dp
                if (!side) Spacer(Modifier.height(18.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        alpha = if (leaving) fade.coerceAtLeast(0f) else 1f
                    },
                ) {
                    ProgressHalo(progress = progress, working = !finished, modifier = Modifier.size(halo))
                    DiscoBall(size = halo * (96f / 210f), spinning = !finished)
                }
            },
        ) { side, _ ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer { alpha = fade },
            ) {
                if (side) Spacer(Modifier.height(16.dp))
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
                val running = tasks.filter { it.state == TaskState.RUNNING }
                AnimatedContent(
                    targetState = when {
                        finished -> Lang.t("Your music is ready to play.")
                        running.isNotEmpty() -> runningLine(running)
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
                // Every extension is a tile in one grid, installed side by side, so the whole
                // setup is visible at once; the play order and the library follow as two chips.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val sources = tasks.filter { it.id != "order" && it.id != "library" }
                    InstallGrid(sources) { task ->
                        val listing = (storeState.installed + storeState.discover).firstOrNull { it.id == task.id }
                        val fraction = when (val phase = listing?.phase) {
                            is ExtensionPhase.Installing -> phase.progress
                            is ExtensionPhase.Updating -> phase.progress
                            else -> null
                        }
                        Triple(listing?.iconUrl, listing?.brandColor, fraction)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        tasks.filter { it.id == "order" || it.id == "library" }.forEachIndexed { index, task ->
                            StepChip(task, Modifier.weight(1f).riseIn(420 + index * 90, 14.dp))
                        }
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
                                .padding(start = 8.dp, end = 8.dp)
                                .riseIn(700),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

/** The one-line status under the title while the [running] tasks run. */
private fun runningLine(running: List<SetupTask>): String {
    val first = running.first()
    return when {
        first.id == "order" -> Lang.t("Setting your play order…")
        first.id == "library" -> Lang.t("Warming up your library…")
        running.size == 1 -> Lang.t("Installing") + " " + first.title + "…"
        else -> Lang.t("Installing {} extensions…").replace("{}", running.size.toString())
    }
}

/** How long a tile shows its ring at least, so a quick install is still seen. */
private const val TILE_MIN_MS = 650L

/** The gap between the starts of two tiles, which makes the installs start as a wave. */
private const val TILE_STAGGER_MS = 90L

/**
 * Runs the setup: every extension installs at the same time (each start a moment after the one
 * before), then the play order is saved and the library warmed up.
 */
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
    val steps = tasks.filter { it.id == "order" || it.id == "library" }
    coroutineScope {
        tasks.filter { it !in steps }.forEachIndexed { index, task ->
            launch {
                delay(index * TILE_STAGGER_MS)
                runTask(context, store, task, TILE_MIN_MS)
            }
        }
    }
    for (task in steps) {
        runTask(context, store, task, 600L)
        delay(120)
    }
}

/** Runs one setup task, keeping it visibly running for at least [minMs]. */
private suspend fun runTask(context: Context, store: ExtensionStore, task: SetupTask, minMs: Long) {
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
    if (elapsed < minMs) delay(minMs - elapsed)
    if (ok) {
        task.state = TaskState.DONE
    } else {
        if (task.note.isBlank()) task.note = Lang.t("Skipped. Add it later in Extensions.")
        task.state = TaskState.SKIPPED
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
 * Saves the default play and download order for every quality tier: [DEFAULT_LOSSLESS_ORDER] at
 * the lossless tiers and [DEFAULT_PLAY_ORDER] at the others. Providers the user already had in a
 * saved order keep their place after the default ones.
 */
private fun applyDefaultOrder(): Boolean {
    val ordering = SpotishitPlugins.host?.orderingStore ?: return false
    for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
        val existing = ordering.getPreferredOrder(capability).orEmpty()
        val full = DEFAULT_PLAY_ORDER + existing.filter { it !in DEFAULT_PLAY_ORDER }
        ordering.setProviderOrder(capability, full)
        ProviderQualityTiers.all.forEach { tier ->
            val defaults = if (ProviderDefaults.isLosslessTier(tier.value)) DEFAULT_LOSSLESS_ORDER else DEFAULT_PLAY_ORDER
            val tierExisting = ordering.getPreferredOrder(capability, tier.value).orEmpty()
            ordering.setProviderOrder(capability, defaults + tierExisting.filter { it !in defaults }, tier.value)
        }
    }
    return true
}

/** A rotating red arc around the mirror ball, filling up with the setup progress. */
@Composable
private fun ProgressHalo(progress: Float, working: Boolean, modifier: Modifier = Modifier) {
    val active = working && com.music.spotui.ui.components.rememberAnimationsActive()
    val spin = if (active) {
        rememberInfiniteTransition(label = "halo-spin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart),
            label = "spin",
        )
    } else null
    val shine = animateFloatAsState(if (working) 1f else 0f, tween(600), label = "halo-shine")
    Canvas(modifier.graphicsLayer()) {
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
        val s = shine.value
        if (s > 0f && spin != null) {
            drawArc(
                color = Color.White.copy(alpha = 0.55f * s),
                startAngle = spin.value,
                sweepAngle = 26f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke * 0.6f, cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * The extensions setup installs, as a grid of round tiles four to a row. [lookup] gives a task's
 * icon address, brand colour and install fraction from the store.
 */
@Composable
private fun InstallGrid(tasks: List<SetupTask>, lookup: (SetupTask) -> Triple<String?, Long?, Float?>) {
    if (tasks.isEmpty()) return
    val columns = 4
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        tasks.chunked(columns).forEachIndexed { row, chunk ->
            Row(Modifier.fillMaxWidth()) {
                chunk.forEachIndexed { column, task ->
                    val (icon, brand, fraction) = lookup(task)
                    InstallTile(
                        task = task,
                        iconUrl = icon,
                        brandColor = brand,
                        fraction = fraction,
                        modifier = Modifier.weight(1f).riseIn(260 + (row * columns + column) * 60, 16.dp),
                    )
                }
                repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * One extension being installed: its icon inside a ring. Waiting, the icon is dim and slightly
 * small; running, it lights up and the ring fills with the install fraction (or a light circles
 * it while the store reports none); done, the ring closes, a pulse spreads from it and a check
 * pops in. A skipped extension stays dim with an info mark.
 */
@Composable
private fun InstallTile(
    task: SetupTask,
    iconUrl: String?,
    brandColor: Long?,
    fraction: Float?,
    modifier: Modifier = Modifier,
) {
    val state = task.state
    val lit by animateFloatAsState(
        when (state) {
            TaskState.WAITING -> 0.42f
            TaskState.SKIPPED -> 0.38f
            else -> 1f
        },
        tween(320),
        label = "tile-lit",
    )
    val grow by animateFloatAsState(
        if (state == TaskState.WAITING) 0.86f else 1f,
        spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow),
        label = "tile-grow",
    )
    val ring by animateFloatAsState(
        when (state) {
            TaskState.DONE -> 1f
            TaskState.RUNNING -> (fraction ?: 0f).coerceIn(0f, 1f)
            else -> 0f
        },
        tween(if (state == TaskState.DONE) 380 else 250, easing = FastOutSlowInEasing),
        label = "tile-ring",
    )
    val pulse by animateFloatAsState(if (state == TaskState.DONE) 1f else 0f, tween(700, easing = FastOutSlowInEasing), label = "tile-pulse")
    val circling = state == TaskState.RUNNING && fraction == null &&
        com.music.spotui.ui.components.rememberAnimationsActive(respectReducedMotion = false)
    val spin = if (circling) {
        rememberInfiniteTransition(label = "tile-spin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1_000, easing = LinearEasing), RepeatMode.Restart),
            label = "tile-spin-angle",
        )
    } else null
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(70.dp)) {
            Canvas(Modifier.matchParentSize().graphicsLayer()) {
                val stroke = 3.dp.toPx()
                val inset = stroke
                val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                val topLeft = Offset(inset, inset)
                drawArc(Color.White.copy(alpha = 0.07f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                if (ring > 0f) {
                    drawArc(
                        brush = Brush.sweepGradient(listOf(BrandCrimson, BrandRed, BrandRedHot, BrandCrimson)),
                        startAngle = -90f,
                        sweepAngle = 360f * ring,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                if (spin != null) {
                    drawArc(
                        color = BrandRedHot.copy(alpha = 0.9f),
                        startAngle = spin.value,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                // The pulse: a ring that spreads out and fades once the install is done.
                if (pulse in 0.01f..0.99f) {
                    val spread = size.minDimension / 2f * (1f + 0.32f * pulse)
                    drawCircle(BrandRedHot.copy(alpha = 0.55f * (1f - pulse)), radius = spread, style = Stroke(stroke * (1f - pulse * 0.6f)))
                }
            }
            Box(
                Modifier.graphicsLayer {
                    scaleX = grow
                    scaleY = grow
                    alpha = lit
                },
            ) {
                ExtensionIcon(name = task.title, iconUrl = iconUrl, brandColor = brandColor, size = 50.dp, id = task.id)
            }
            Box(Modifier.align(Alignment.BottomEnd).size(24.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = state,
                    transitionSpec = {
                        (fadeIn(tween(160)) + androidx.compose.animation.scaleIn(spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium), initialScale = 0.2f)) togetherWith
                            fadeOut(tween(100))
                    },
                    label = "tile-mark",
                ) { shown ->
                    when (shown) {
                        TaskState.DONE -> Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(BrandRed)
                                .border(2.dp, Color(0xFF14060A), CircleShape),
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = Lang.t("Ready"), tint = Color.White, modifier = Modifier.size(13.dp))
                        }
                        TaskState.SKIPPED -> Icon(
                            Icons.Filled.Info,
                            contentDescription = Lang.t("Skipped"),
                            tint = Color(0xFFFFB4A9),
                            modifier = Modifier.size(20.dp),
                        )
                        else -> Spacer(Modifier.size(1.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = Lang.t(task.title),
            color = if (state == TaskState.SKIPPED) Color(0xFFFFB4A9) else Color.White.copy(alpha = 0.55f + 0.45f * lit),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

/** A step after the installs (the play order or the library): a glyph, its name and its mark. */
@Composable
private fun StepChip(task: SetupTask, modifier: Modifier = Modifier) {
    val active = task.state == TaskState.RUNNING
    val light by animateFloatAsState(if (active) 1f else 0f, tween(300), label = "chip-light")
    val shape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(BrandSurface.copy(alpha = 0.66f), Color(0xFF2E0E17), light))
            .border(1.dp, androidx.compose.ui.graphics.lerp(BrandOutline, BrandRed.copy(alpha = 0.8f), light), shape)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        GlyphTile(size = 30.dp) { if (task.id == "order") OrderGlyph() else LibraryGlyph() }
        Spacer(Modifier.width(9.dp))
        Text(
            text = Lang.t(task.title),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        StateMark(task.state)
    }
}

/** Small rounded tile holding a drawn glyph. */
@Composable
private fun GlyphTile(size: androidx.compose.ui.unit.Dp = 40.dp, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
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
    val active = com.music.spotui.ui.components.rememberAnimationsActive(respectReducedMotion = false)
    val angle = if (active) {
        rememberInfiniteTransition(label = "row-spinner").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "row-spin",
        )
    } else null
    Canvas(Modifier.size(22.dp).graphicsLayer()) {
        drawArc(
            brush = Brush.sweepGradient(listOf(Color.Transparent, BrandRedHot)),
            startAngle = angle?.value ?: 0f,
            sweepAngle = 280f,
            useCenter = false,
            style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}
