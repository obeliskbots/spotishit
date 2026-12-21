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
package com.music.spotui.ui.accounts

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Warning
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.stream.Lang
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.DiscoBall
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.SignatureBackdrop
import com.music.spotui.ui.onboarding.pressScale
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay

/**
 * The Spotify accounts page.
 *
 * Without added accounts it introduces the idea in a few words: some extensions limit how many
 * songs one account can start, so extra accounts let them take turns. Skipping asks for a
 * confirmation first. With accounts it lists every account by its Spotify name and picture (the
 * main account first, then each extra account) with its state (checking, ready, resting after a
 * rate limit, or signed out), lets the listener remove one after a confirmation, shows how close
 * prefetching is to being unlocked, and offers two switches, both off by default: keep the main
 * account out of extension and Direct use (from [SpotifyAccountPool.EXCLUDE_MAIN_MIN_ADDED] added
 * accounts) and the experimental spread prefetch (from [SpotifyAccountPool.SPREAD_MIN_ADDED] added
 * accounts). Done closes the page; with fewer accounts than prefetching needs, Spotishit first
 * recommends adding another.
 */
@Composable
fun AccountsScreen(
    fromOnboarding: Boolean,
    onAdd: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val state by SpotifyAccountPool.state.collectAsState()
    var confirmRemove by remember { mutableStateOf<SpotifyAccountPool.AccountView?>(null) }
    var confirmSkip by remember { mutableStateOf(false) }
    var recommend by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        ProfileCache.ensure(context)
        SpotifyAccountPool.refreshProfiles(context)
    }
    // Only tick the countdown clock while at least one account is resting, and pause when hidden.
    val latestRestEnd = remember(state.mainRestingUntilMs, state.accounts) {
        maxOf(state.mainRestingUntilMs, state.accounts.maxOfOrNull { it.restingUntilMs } ?: 0L)
    }
    LaunchedEffect(latestRestEnd) {
        while (System.currentTimeMillis() < latestRestEnd) {
            com.music.spotui.ui.components.visibleDelay(1_000L)
            now = System.currentTimeMillis()
        }
        now = System.currentTimeMillis()
    }
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(4_000)
            SpotifyAccountPool.clearNotice()
        }
    }
    val added = state.accounts.size
    val hasAccounts = added > 0
    val spreadNeeds = SpotifyAccountPool.SPREAD_MIN_ADDED - added
    val add: () -> Unit = {
        SpotifyAccountPool.markIntroSeen(context)
        confirmSkip = false
        recommend = false
        onAdd()
    }
    val done: () -> Unit = {
        if (spreadNeeds > 0) recommend = true else onClose()
    }
    BackHandler {
        when {
            confirmRemove != null -> confirmRemove = null
            confirmSkip -> confirmSkip = false
            recommend -> recommend = false
            else -> onClose()
        }
    }
    val mainName = ProfileCache.name?.takeIf { it.isNotBlank() } ?: Lang.t("Your account")
    val mainImage = ProfileCache.imageUrl.orEmpty()

    Box(Modifier.fillMaxSize().background(BrandNight)) {
        SignatureBackdrop(intensity = if (hasAccounts) 0.55f else 0.9f)
        // Wide windows keep the page at a readable width.
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 20.dp),
            ) {
                if (!hasAccounts) {
                    OrbitHero(modifier = Modifier.riseIn(0))
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = Lang.t("Skip the waits"),
                        color = Color.White,
                        fontFamily = AppTitle,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.riseIn(60),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = Lang.t("Some extensions cap how many songs one account can start. Extra accounts let them take turns."),
                        color = BrandMuted,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 8.dp).riseIn(110),
                    )
                    Spacer(Modifier.height(26.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        FeatureTile(Lang.t("Fewer waits"), Modifier.weight(1f).fillMaxHeight().riseIn(170, 18.dp)) { tint ->
                            BoltGlyph(tint, Modifier.size(22.dp))
                        }
                        FeatureTile(Lang.t("Library untouched"), Modifier.weight(1f).fillMaxHeight().riseIn(220, 18.dp)) { tint ->
                            Icon(Icons.Filled.Favorite, null, tint = tint, modifier = Modifier.size(21.dp))
                        }
                        FeatureTile(Lang.t("Remove anytime"), Modifier.weight(1f).fillMaxHeight().riseIn(270, 18.dp)) { tint ->
                            Icon(Icons.Filled.Close, null, tint = tint, modifier = Modifier.size(22.dp))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                } else {
                    AccountStack(
                        mainImage = mainImage,
                        mainName = mainName,
                        accounts = state.accounts,
                        modifier = Modifier.riseIn(0),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = Lang.t("Your Spotify accounts"),
                        color = Color.White,
                        fontFamily = AppTitle,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.riseIn(60),
                    )
                    Spacer(Modifier.height(10.dp))
                    val rotating = added + if (state.excludeMain) 0 else 1
                    RotationPill(rotating, Modifier.riseIn(110))
                    Spacer(Modifier.height(22.dp))

                    GroupLabel(Lang.t("Accounts"))
                    MainAccountCard(
                        name = mainName,
                        imageUrl = mainImage,
                        excluded = state.excludeMain,
                        direct = state.directOnMain,
                        restingMs = (state.mainRestingUntilMs - now).coerceAtLeast(0L),
                        inUse = state.mainInUseBy,
                    )
                    state.accounts.forEachIndexed { index, account ->
                        Spacer(Modifier.height(10.dp))
                        AddedAccountCard(
                            account = account,
                            number = index + 1,
                            restingMs = (account.restingUntilMs - now).coerceAtLeast(0L),
                            onRemove = { confirmRemove = account },
                            onRecheck = { SpotifyAccountPool.recheck(context, account.id) },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    AddCard(onClick = add)
                    Spacer(Modifier.height(24.dp))

                    GroupLabel(if (spreadNeeds > 0) Lang.t("Unlock next") else Lang.t("Prefetching"))
                    PrefetchCard(
                        added = added,
                        checked = state.spreadPrefetch,
                        rotating = rotating,
                        onAdd = add,
                        onChange = { SpotifyAccountPool.setSpreadPrefetch(context, it) },
                    )
                    Spacer(Modifier.height(24.dp))

                    GroupLabel(Lang.t("How they're used"))
                    SwitchCard(
                        title = Lang.t("Keep my main account out"),
                        caption = Lang.t("Extensions and Direct playback use only your extra accounts."),
                        checked = state.excludeMain,
                        lockedNeeds = SpotifyAccountPool.EXCLUDE_MAIN_MIN_ADDED - added,
                        onLockedTap = add,
                        onChange = { SpotifyAccountPool.setExcludeMain(context, it) },
                        icon = { tint -> Icon(Icons.Filled.Person, null, tint = tint, modifier = Modifier.size(20.dp)) },
                    )
                    Spacer(Modifier.height(18.dp))
                }
            }
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 12.dp)) {
                if (!hasAccounts) {
                    GlowButton(
                        text = Lang.t("Add a Spotify account"),
                        onClick = add,
                        modifier = Modifier.riseIn(330, 26.dp),
                        leading = { Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (fromOnboarding) Lang.t("Not now") else Lang.t("Maybe later"),
                        color = BrandMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(50))
                            .clickable { confirmSkip = true }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                } else {
                    GlowButton(
                        text = Lang.t("Done"),
                        onClick = done,
                        leading = { Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                    )
                }
            }
        }

        // Sign-in notices, such as an account that is already connected.
        AnimatedVisibility(
            visible = state.notice != null,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 16.dp),
        ) {
            Text(
                text = Lang.t(state.notice.orEmpty()),
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xF02A0C14))
                    .border(1.dp, BrandRed.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        SkipSheet(
            visible = confirmSkip,
            onAdd = add,
            onSkip = {
                SpotifyAccountPool.markIntroSeen(context)
                confirmSkip = false
                onClose()
            },
            onDismiss = { confirmSkip = false },
        )

        RecommendSheet(
            visible = recommend,
            needs = spreadNeeds.coerceAtLeast(1),
            onAdd = add,
            onDone = {
                recommend = false
                onClose()
            },
            onDismiss = { recommend = false },
        )

        RemoveSheet(
            account = confirmRemove,
            onDismiss = { confirmRemove = null },
            onConfirm = { account ->
                SpotifyAccountPool.remove(context, account.id)
                confirmRemove = null
            },
        )
    }
}

/**
 * The introduction's picture: the mirror ball with three account bubbles slowly circling it, each
 * carrying a small plus.
 */
@Composable
private fun OrbitHero(modifier: Modifier = Modifier) {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val turnState: androidx.compose.runtime.State<Float>?
    val bobState: androidx.compose.runtime.State<Float>?
    if (active) {
        val transition = rememberInfiniteTransition(label = "orbit")
        turnState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Restart),
            label = "orbit-turn",
        )
        bobState = transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "orbit-bob",
        )
    } else {
        turnState = null
        bobState = null
    }
    Box(modifier = modifier.size(220.dp), contentAlignment = Alignment.Center) {
        // The ring the bubbles travel on.
        Canvas(Modifier.size(176.dp)) {
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = size.minDimension / 2f,
                style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 10f))),
            )
        }
        DiscoBall(size = 84.dp)
        val radius = 88.dp
        for (i in 0 until 3) {
            Box(
                modifier = Modifier.graphicsLayer {
                    val angle = turnState?.value ?: 0f
                    val bob = bobState?.value ?: 0f
                    val radians = Math.toRadians((angle + i * 120f).toDouble())
                    val depth = ((kotlin.math.sin(radians) + 1.0) / 2.0).toFloat()
                    val r = radius.toPx()
                    translationX = r * kotlin.math.cos(radians).toFloat()
                    translationY = r * kotlin.math.sin(radians).toFloat() * 0.92f + (bob * 3f).dp.toPx()
                    val s = 0.82f + 0.22f * depth
                    scaleX = s
                    scaleY = s
                },
            ) {
                OrbitBubble(seed = "orbit-$i")
            }
        }
    }
}

@Composable
private fun OrbitBubble(seed: String) {
    Box(contentAlignment = Alignment.BottomEnd) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(avatarColor(seed), lerp(avatarColor(seed), BrandNight, 0.5f))))
                .border(2.dp, BrandNight, CircleShape),
        ) {
            Icon(Icons.Filled.Person, null, tint = Color.White.copy(alpha = 0.92f), modifier = Modifier.size(22.dp))
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .offset(x = 3.dp, y = 3.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(Color.White)
                .border(2.dp, BrandNight, CircleShape),
        ) {
            Icon(Icons.Filled.Add, null, tint = BrandRed, modifier = Modifier.size(12.dp))
        }
    }
}

/** A small square tile with a glowing icon over a two-word label. */
@Composable
private fun FeatureTile(label: String, modifier: Modifier = Modifier, icon: @Composable (Color) -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .padding(horizontal = 8.dp, vertical = 16.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(BrandRed.copy(alpha = 0.6f), BrandRed.copy(alpha = 0.14f)))),
        ) { icon(Color.White) }
        Spacer(Modifier.height(10.dp))
        Text(
            label,
            color = Color.White,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/** A lightning bolt drawn to match the Material icon weight. */
@Composable
private fun BoltGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24f
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(13.5f * unit, 2f * unit)
            lineTo(4.5f * unit, 13.6f * unit)
            lineTo(11.2f * unit, 13.6f * unit)
            lineTo(10.2f * unit, 22f * unit)
            lineTo(19.5f * unit, 9.8f * unit)
            lineTo(12.6f * unit, 9.8f * unit)
            close()
        }
        drawPath(path, tint)
    }
}

/** How many accounts extensions currently rotate across. */
@Composable
private fun RotationPill(count: Int, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(BrandRed.copy(alpha = 0.14f))
            .border(1.dp, BrandRedHot.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Icon(Icons.Filled.Refresh, null, tint = BrandRedHot, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(7.dp))
        Text(
            if (count == 1) Lang.t("1 account in rotation") else Lang.t("{} accounts in rotation").replace("{}", count.toString()),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Shared modal bottom sheet frame for account onboarding confirmations. */
@Composable
private fun AccountPromptSheet(
    visible: Boolean,
    title: String,
    subtitle: String,
    primaryLabel: String,
    secondaryLabel: String,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onDismiss: () -> Unit,
    topSpacer: Dp = 20.dp,
    badgeSize: Dp = 56.dp,
    badgeBrush: Brush,
    badgeIcon: @Composable () -> Unit,
    eyebrow: (@Composable () -> Unit)? = null,
    footer: String? = null,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(),
            exit = slideOutVertically(tween(220)) { it } + fadeOut(),
        ) {
            val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Color(0xFF1A0B10))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 20.dp),
            ) {
                Box(Modifier.width(40.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.2f)))
                Spacer(Modifier.height(topSpacer))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(badgeSize).clip(CircleShape).background(badgeBrush),
                ) { badgeIcon() }
                Spacer(Modifier.height(14.dp))
                eyebrow?.let {
                    it()
                    Spacer(Modifier.height(10.dp))
                }
                Text(title, color = Color.White, fontFamily = AppTitle, fontWeight = FontWeight.Black, fontSize = 24.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text(subtitle, color = BrandMuted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(22.dp))
                GlowButton(
                    text = primaryLabel,
                    onClick = onPrimary,
                    leading = { Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                )
                Spacer(Modifier.height(10.dp))
                GhostButton(text = secondaryLabel, onClick = onSecondary)
                if (footer != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(footer, color = BrandFaint, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

/** Bottom confirmation shown when the listener skips adding accounts. */
@Composable
private fun SkipSheet(visible: Boolean, onAdd: () -> Unit, onSkip: () -> Unit, onDismiss: () -> Unit) {
    AccountPromptSheet(
        visible = visible,
        title = Lang.t("Are you sure?"),
        subtitle = Lang.t("With one account, songs can stall when an extension hits its limit."),
        primaryLabel = Lang.t("Add an account"),
        secondaryLabel = Lang.t("Skip for now"),
        onPrimary = onAdd,
        onSecondary = onSkip,
        onDismiss = onDismiss,
        badgeBrush = Brush.radialGradient(listOf(Color(0xFFFFB547).copy(alpha = 0.5f), Color(0xFFFFB547).copy(alpha = 0.1f))),
        badgeIcon = { Icon(Icons.Filled.Warning, null, tint = Color(0xFFFFC56B), modifier = Modifier.size(28.dp)) },
        footer = Lang.t("You can add accounts later from your profile."),
    )
}

private fun avatarColor(seed: String): Color {
    val hue = ((seed.hashCode() and 0x7fffffff) % 60) - 30f
    return Color.hsv(((354f + hue) % 360f + 360f) % 360f, 0.72f, 0.88f)
}

/** Overlapping round avatars: the main account plus up to three added accounts, below the mark. */
@Composable
private fun AccountStack(
    mainImage: String,
    mainName: String,
    accounts: List<SpotifyAccountPool.AccountView>,
    modifier: Modifier = Modifier,
) {
    val count = accounts.size
    Box(modifier = modifier.height(128.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        DiscoBall(size = 64.dp, haloStrength = 0.7f, modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp))
        val shown = minOf(count, 3)
        Row(
            horizontalArrangement = Arrangement.spacedBy((-12).dp),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Avatar(name = mainName, imageUrl = mainImage, seed = "main", size = 44.dp)
            for (account in accounts.take(shown)) {
                Avatar(name = account.label, imageUrl = account.imageUrl, seed = account.id, size = 44.dp)
            }
            if (count > shown) Avatar(name = "", imageUrl = "", seed = "more", size = 44.dp, initials = "+${count - shown}")
        }
    }
}

/**
 * A round account picture. The account's Spotify picture is shown when it has one; otherwise, and
 * while it loads, the first letter of the name sits on a colour picked from [seed].
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Avatar(
    name: String,
    imageUrl: String,
    seed: String,
    size: Dp,
    initials: String = name.trim().firstOrNull()?.uppercase() ?: "S",
) {
    val base = avatarColor(seed)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(base, lerp(base, BrandNight, 0.45f))))
            .border(2.dp, BrandNight, CircleShape),
    ) {
        Text(initials, color = Color.White, fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.Black, maxLines = 1)
        if (imageUrl.isNotBlank()) {
            GlideImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier.fillMaxSize().padding(2.dp).clip(CircleShape),
            )
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text = text.uppercase(),
        color = BrandFaint,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.6.sp,
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 10.dp),
    )
}

@Composable
private fun CardShell(
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val light by animateFloatAsState(if (highlighted) 1f else 0f, tween(360, easing = FastOutSlowInEasing), label = "card-light")
    Box(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.045f + 0.025f * light))
            .border(1.dp, lerp(Color.White.copy(alpha = 0.08f), BrandRed.copy(alpha = 0.5f), light), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) { content() }
}

/** A small role label under an account's name, such as "Main account", with an optional detail. */
@Composable
private fun RoleLine(role: String, detail: String, roleColor: Color = BrandRedHot) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            role.uppercase(),
            color = roleColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp,
            maxLines = 1,
        )
        if (detail.isNotBlank()) {
            Text(
                "  ·  $detail",
                color = BrandMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MainAccountCard(
    name: String,
    imageUrl: String,
    excluded: Boolean,
    direct: Boolean,
    restingMs: Long,
    inUse: Int,
) {
    CardShell(highlighted = !excluded) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.BottomEnd) {
                Avatar(name = name, imageUrl = imageUrl, seed = "main", size = 48.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset(x = 2.dp, y = 2.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(BrandRed)
                        .border(2.dp, BrandNight, CircleShape),
                ) {
                    Icon(Icons.Filled.Home, null, tint = Color.White, modifier = Modifier.size(10.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                RoleLine(
                    Lang.t("Main account"),
                    when {
                        excluded -> Lang.t("Library only")
                        direct -> Lang.t("Library and Direct")
                        else -> Lang.t("Library")
                    },
                )
            }
            when {
                excluded -> Chip(Lang.t("Kept out"), Color.White.copy(alpha = 0.5f))
                restingMs > 0L -> Chip(resting(restingMs), Color(0xFFFFB547))
                inUse > 0 -> Chip(Lang.t("In use"), BrandRedHot)
                else -> Chip(Lang.t("Ready"), Color(0xFF7BE0A0))
            }
        }
    }
}

@Composable
private fun AddedAccountCard(
    account: SpotifyAccountPool.AccountView,
    number: Int,
    restingMs: Long,
    onRemove: () -> Unit,
    onRecheck: () -> Unit,
) {
    CardShell(highlighted = account.inUseBy > 0 || account.direct) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(name = account.label, imageUrl = account.imageUrl, seed = account.id, size = 48.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    account.label,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val detail = when {
                    account.health == SpotifyAccountPool.Health.SIGNED_OUT -> Lang.t("Signed out")
                    account.health == SpotifyAccountPool.Health.CHECKING -> Lang.t("Checking…")
                    account.direct && account.inUseBy > 0 -> Lang.t("Direct and extensions")
                    account.direct -> Lang.t("Plays Direct")
                    account.inUseBy == 1 -> Lang.t("Used by 1 extension")
                    account.inUseBy > 1 -> Lang.t("Used by {} extensions").replace("{}", account.inUseBy.toString())
                    else -> Lang.t("Waiting its turn")
                }
                RoleLine(
                    Lang.t("Extra {}").replace("{}", number.toString()),
                    detail,
                    roleColor = lerp(avatarColor(account.id), Color.White, 0.35f),
                )
            }
            when {
                account.health == SpotifyAccountPool.Health.SIGNED_OUT -> RoundIcon(onClick = onRecheck, size = 36.dp) {
                    Icon(Icons.Filled.Refresh, Lang.t("Check again"), tint = Color.White, modifier = Modifier.size(18.dp))
                }
                restingMs > 0L -> Chip(resting(restingMs), Color(0xFFFFB547))
                account.health == SpotifyAccountPool.Health.READY -> Chip(Lang.t("Ready"), Color(0xFF7BE0A0))
            }
            Spacer(Modifier.width(6.dp))
            RoundIcon(onClick = onRemove, size = 36.dp) {
                Icon(Icons.Filled.Close, Lang.t("Remove account"), tint = BrandMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Text for an account that is waiting after a rate limit. */
private fun resting(remainingMs: Long): String {
    val seconds = (remainingMs + 999L) / 1000L
    return when {
        seconds >= 3600L -> Lang.t("Resting {} h").replace("{}", ((seconds + 1799L) / 3600L).toString())
        seconds >= 60L -> Lang.t("Resting {} min").replace("{}", ((seconds + 59L) / 60L).toString())
        else -> Lang.t("Resting {} s").replace("{}", seconds.toString())
    }
}

@Composable
private fun Chip(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun AddCard(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(22.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .pressScale(interaction, 0.98f)
            .clip(shape)
            .drawBehind {
                drawRoundRect(
                    color = BrandRedHot.copy(alpha = 0.55f),
                    cornerRadius = CornerRadius(22.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))),
                )
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Icon(Icons.Filled.Add, null, tint = BrandRedHot, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(Lang.t("Add another account"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * A setting card with an icon, a title, a short caption and a switch. While [lockedNeeds] is above
 * zero the switch is replaced by a lock and the caption says how many more accounts unlock it;
 * tapping the card then calls [onLockedTap].
 */
@Composable
private fun SwitchCard(
    title: String,
    caption: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: @Composable (Color) -> Unit,
    badge: String? = null,
    lockedNeeds: Int = 0,
    onLockedTap: () -> Unit = {},
) {
    val locked = lockedNeeds > 0
    val interaction = remember { MutableInteractionSource() }
    val dim by animateFloatAsState(if (locked) 0.55f else 1f, tween(260), label = "switch-card-dim")
    Box(
        Modifier
            .pressScale(interaction, 0.985f)
            .clickable(interactionSource = interaction, indication = null) {
                if (locked) onLockedTap() else onChange(!checked)
            },
    ) {
        CardShell(highlighted = checked && !locked) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (checked && !locked) {
                                Brush.radialGradient(listOf(BrandRed.copy(alpha = 0.65f), BrandRed.copy(alpha = 0.2f)))
                            } else {
                                Brush.radialGradient(listOf(Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.04f)))
                            },
                        ),
                ) { icon(Color.White.copy(alpha = dim)) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title,
                            color = Color.White.copy(alpha = dim),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (badge != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                badge.uppercase(),
                                color = BrandRedHot,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 1.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .border(1.dp, BrandRedHot.copy(alpha = 0.6f), RoundedCornerShape(50))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (locked) {
                            if (lockedNeeds == 1) {
                                Lang.t("Add 1 more account to unlock")
                            } else {
                                Lang.t("Add {} more accounts to unlock").replace("{}", lockedNeeds.toString())
                            }
                        } else {
                            caption
                        },
                        color = if (locked) BrandRedHot else BrandMuted,
                        fontSize = 13.sp,
                        fontWeight = if (locked) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                Spacer(Modifier.width(12.dp))
                if (locked) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 48.dp, height = 28.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.08f)),
                    ) {
                        Icon(Icons.Filled.Lock, Lang.t("Locked"), tint = BrandMuted, modifier = Modifier.size(15.dp))
                    }
                } else {
                    GlowSwitch(checked)
                }
            }
        }
    }
}

/** A pill switch whose knob slides over and lights red when on. */
@Composable
private fun GlowSwitch(checked: Boolean) {
    val position by animateFloatAsState(
        if (checked) 1f else 0f,
        spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "switch",
    )
    Box(
        modifier = Modifier
            .width(48.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(lerp(Color.White.copy(alpha = 0.14f), BrandRed, position)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.height / 2f - 3.dp.toPx()
            val x = 3.dp.toPx() + radius + (size.width - 2f * (3.dp.toPx() + radius)) * position
            if (position > 0f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(BrandRedHot.copy(alpha = 0.6f * position), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(x, size.height / 2f),
                        radius = radius * 2.2f,
                    ),
                    radius = radius * 2.2f,
                    center = androidx.compose.ui.geometry.Offset(x, size.height / 2f),
                )
            }
            drawCircle(Color.White, radius, androidx.compose.ui.geometry.Offset(x, size.height / 2f))
        }
    }
}

/**
 * The prefetching card. Before it is unlocked it shows what prefetching does, a meter of the extra
 * accounts it needs ([SpotifyAccountPool.SPREAD_MIN_ADDED]) and a button to add the next one. Once
 * unlocked it becomes a large switch; when on it says how many accounts share the work.
 */
@Composable
private fun PrefetchCard(
    added: Int,
    checked: Boolean,
    rotating: Int,
    onAdd: () -> Unit,
    onChange: (Boolean) -> Unit,
) {
    val needed = SpotifyAccountPool.SPREAD_MIN_ADDED
    val locked = added < needed
    val shape = RoundedCornerShape(26.dp)
    val animateCard = (locked || checked) && com.music.spotui.ui.components.rememberAnimationsActive()
    val shimmerState: androidx.compose.runtime.State<Float>?
    val pulseState: androidx.compose.runtime.State<Float>?
    if (animateCard) {
        val transition = rememberInfiniteTransition(label = "prefetch")
        shimmerState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3_200, easing = LinearEasing), RepeatMode.Restart),
            label = "prefetch-shimmer",
        )
        pulseState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "prefetch-pulse",
        )
    } else {
        shimmerState = null
        pulseState = null
    }
    val lit by animateFloatAsState(if (locked || checked) 1f else 0.45f, tween(320), label = "prefetch-lit")
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.985f)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        BrandRed.copy(alpha = 0.34f * lit),
                        Color(0xFF240A13),
                        Color(0xFF5B1FD1).copy(alpha = 0.22f * lit),
                    ),
                ),
            )
            .drawBehind {
                // A light travels around the border while the card is lit.
                val sweep = shimmerState?.value
                if (sweep != null) {
                    val head = (sweep + 0.14f).coerceAtMost(1f)
                    drawRoundRect(
                        brush = Brush.sweepGradient(
                            0f to BrandRedHot.copy(alpha = 0.3f),
                            sweep to BrandRedHot.copy(alpha = 0.3f),
                            head to Color.White.copy(alpha = 0.9f * lit),
                            1f to BrandRedHot.copy(alpha = 0.3f),
                        ),
                        cornerRadius = CornerRadius(26.dp.toPx()),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                } else {
                    drawRoundRect(
                        color = BrandRedHot.copy(alpha = 0.3f),
                        cornerRadius = CornerRadius(26.dp.toPx()),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
            .clickable(interactionSource = interaction, indication = null) {
                if (locked) onAdd() else onChange(!checked)
            }
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(56.dp)) {
                Box(
                    Modifier
                        .size(56.dp)
                        .graphicsLayer {
                            val s = 0.8f + 0.2f * (pulseState?.value ?: 0.5f)
                            scaleX = s
                            scaleY = s
                        }
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(BrandRedHot.copy(alpha = 0.6f * lit), Color.Transparent))),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(BrandRedHot, BrandRed))),
                ) { BoltGlyph(Color.White, Modifier.size(23.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    Lang.t("Instant starts"),
                    color = Color.White,
                    fontFamily = AppTitle,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Black,
                )
                Spacer(Modifier.height(3.dp))
                val tag = if (locked) Lang.t("Recommended") else Lang.t("Experimental")
                val tagColor = if (locked) Color(0xFFFFD27A) else BrandRedHot
                Text(
                    tag.uppercase(),
                    color = tagColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .border(1.dp, tagColor.copy(alpha = 0.6f), RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            if (!locked) {
                Spacer(Modifier.width(10.dp))
                GlowSwitch(checked)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            Lang.t("Your next songs load ahead, so they play the moment you tap."),
            color = Color.White.copy(alpha = 0.84f),
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        if (!locked) {
            Spacer(Modifier.height(10.dp))
            Text(
                if (checked) {
                    Lang.t("On · {} accounts share the work").replace("{}", rotating.toString())
                } else {
                    Lang.t("Unlocked · tap to turn on")
                },
                color = if (checked) Color(0xFF7BE0A0) else BrandRedHot,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        } else {
            Spacer(Modifier.height(16.dp))
            // One segment per extra account that prefetching needs.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                for (i in 0 until needed) {
                    val filled = i < added
                    val next = i == added
                    Box(
                        Modifier
                            .weight(1f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(50))
                            .drawBehind {
                                when {
                                    filled -> drawRect(Brush.horizontalGradient(listOf(BrandRed, BrandRedHot)))
                                    next -> drawRect(
                                        Brush.horizontalGradient(
                                            listOf(
                                                BrandRedHot.copy(alpha = 0.18f + 0.22f * (pulseState?.value ?: 0.5f)),
                                                Color.White.copy(alpha = 0.1f),
                                            ),
                                        ),
                                    )
                                    else -> drawRect(Color.White.copy(alpha = 0.1f))
                                }
                            },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, null, tint = BrandMuted, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    Lang.t("{} of {} extra accounts added")
                        .replaceFirst("{}", added.toString())
                        .replaceFirst("{}", needed.toString()),
                    color = BrandMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(16.dp))
            val more = needed - added
            GlowButton(
                text = if (more == 1) Lang.t("Add 1 more to unlock") else Lang.t("Add {} more to unlock").replace("{}", more.toString()),
                onClick = onAdd,
                leading = { Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
            )
        }
    }
}

/**
 * Bottom sheet shown on Done while prefetching is still locked: Spotishit recommends adding
 * [needs] more accounts, and the listener can add one or finish anyway.
 */
@Composable
private fun RecommendSheet(visible: Boolean, needs: Int, onAdd: () -> Unit, onDone: () -> Unit, onDismiss: () -> Unit) {
    AccountPromptSheet(
        visible = visible,
        title = if (needs == 1) Lang.t("Add one more account") else Lang.t("Add {} more accounts").replace("{}", needs.toString()),
        subtitle = Lang.t("It unlocks instant starts."),
        primaryLabel = Lang.t("Add another account"),
        secondaryLabel = Lang.t("Done for now"),
        onPrimary = onAdd,
        onSecondary = onDone,
        onDismiss = onDismiss,
        topSpacer = 18.dp,
        badgeSize = 60.dp,
        badgeBrush = Brush.radialGradient(listOf(BrandRedHot.copy(alpha = 0.55f), BrandRed.copy(alpha = 0.12f))),
        badgeIcon = { BoltGlyph(Color.White, Modifier.size(30.dp)) },
        eyebrow = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFFFFC56B).copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Filled.Warning, null, tint = Color(0xFFFFC56B), modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    Lang.t("Spotishit recommends").uppercase(),
                    color = Color(0xFFFFC56B),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.2.sp,
                )
            }
        },
    )
}

@Composable
private fun RoundIcon(onClick: () -> Unit, size: Dp = 44.dp, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick),
    ) { content() }
}

/** Bottom confirmation before an account is removed. */
@Composable
private fun RemoveSheet(
    account: SpotifyAccountPool.AccountView?,
    onDismiss: () -> Unit,
    onConfirm: (SpotifyAccountPool.AccountView) -> Unit,
) {
    var shown by remember { mutableStateOf<SpotifyAccountPool.AccountView?>(null) }
    if (account != null) shown = account
    AnimatedVisibility(visible = account != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = account != null,
            enter = slideInVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(),
            exit = slideOutVertically(tween(220)) { it } + fadeOut(),
        ) {
            val target = shown ?: return@AnimatedVisibility
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .background(Color(0xFF1A0B10))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 20.dp),
            ) {
                Box(Modifier.width(40.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.2f)))
                Spacer(Modifier.height(18.dp))
                Avatar(name = target.label, imageUrl = target.imageUrl, seed = target.id, size = 64.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    Lang.t("Remove {}?").replace("{}", target.label),
                    color = Color.White,
                    fontFamily = AppTitle,
                    fontWeight = FontWeight.Black,
                    fontSize = 22.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Lang.t("Extensions stop using this account and Spotishit forgets its sign-in. You can add it again anytime."),
                    color = BrandMuted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                GlowButton(text = Lang.t("Remove account"), onClick = { onConfirm(target) })
                Spacer(Modifier.height(10.dp))
                GhostButton(text = Lang.t("Keep it"), onClick = onDismiss)
            }
        }
    }
}
