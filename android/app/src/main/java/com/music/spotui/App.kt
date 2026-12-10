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

package com.music.spotui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.extensions.ExtensionOverlays
import com.music.spotui.extensions.ExternalInstallState
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.HomeEntryCornerTrace
import com.music.spotui.ui.components.SpotuiProfileHub
import com.music.spotui.ui.extensions.ExtensionInstallSheet
import com.music.spotui.ui.extensions.ExtensionsViewModel
import com.music.spotui.ui.extensions.langFormat
import com.music.spotui.ui.navigation.BottomChromeState
import com.music.spotui.ui.navigation.LocalBottomChrome
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.extensionDetailRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.update.LocalNoticePill
import com.music.spotui.update.NoticePill
import com.music.spotui.update.rememberNoticePillState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Root content of the main activity.
 *
 * The navigation shell owns the bottom bars and the app content. The account
 * panel opens over that content and pushes it to the right; navigating to
 * another destination closes the panel.
 */

/**
 * Root of the Compose UI. [widgetIntent] is the launch or new intent of MainActivity when it came
 * from a home screen widget; the matching screen is opened once, after the navigation graph exists.
 */
@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun App(
    widgetIntent: Intent? = null,
    extensionsRoute: String? = null,
    onExtensionsRouteConsumed: () -> Unit = {},
    externalExtensionIntent: Intent? = null,
    onExternalExtensionIntentConsumed: () -> Unit = {},
    tvPairUri: String? = null,
    onTvPairUriConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val bottomBarState = rememberSaveable { mutableStateOf(true) }
    val bottomBarPlayerState = rememberSaveable { mutableStateOf(true) }
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val route = navBackStackEntry?.destination?.route
    val extensionViewModel: ExtensionsViewModel = hiltViewModel()
    val externalInstallState by extensionViewModel.store.externalInstallState.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Consuming the launch intent clears it in the activity, which recomposes this block. The
    // install handler therefore runs in the composition scope so that verification of a bundle
    // file, which suspends on disk and crypto work, is not cancelled halfway through.
    val externalIntentScope = rememberCoroutineScope()
    val handledExternalIntent = remember { mutableStateOf<Intent?>(null) }
    LaunchedEffect(externalExtensionIntent) {
        val intent = externalExtensionIntent ?: return@LaunchedEffect
        if (handledExternalIntent.value === intent) return@LaunchedEffect
        handledExternalIntent.value = intent
        onExternalExtensionIntentConsumed()
        externalIntentScope.launch {
            handleExternalExtensionIntent(context, intent, extensionViewModel.store)
        }
    }

    LaunchedEffect(externalInstallState) {
        val current = externalInstallState
        if (current is ExternalInstallState.Installed) {
            extensionViewModel.store.dismissExternalInstall()
            snackbarHostState.showSnackbar(
                message = langFormat("{} added", current.preview.name),
                duration = SnackbarDuration.Short,
            )
        }
    }

    LaunchedEffect(widgetIntent, navBackStackEntry) {
        val intent = widgetIntent ?: return@LaunchedEffect
        if (navBackStackEntry == null || !intent.hasExtra(WidgetLinks.EXTRA_KIND)) return@LaunchedEffect
        val target = widgetRoute(intent)
        intent.removeExtra(WidgetLinks.EXTRA_KIND)
        if (target != null) navController.navigate(target)
    }

    LaunchedEffect(extensionsRoute, navBackStackEntry) {
        val target = extensionsRoute ?: return@LaunchedEffect
        if (navBackStackEntry == null) return@LaunchedEffect
        onExtensionsRouteConsumed()
        navController.navigate(target)
    }

    LaunchedEffect(tvPairUri, navBackStackEntry) {
        val uri = tvPairUri ?: return@LaunchedEffect
        if (navBackStackEntry == null) return@LaunchedEffect
        onTvPairUriConsumed()
        navController.navigate(com.music.spotui.ui.navigation.tvCompanionRoute(uri))
    }

    LaunchedEffect(extensionViewModel) {
        ExtensionEvents.events.filter {
            it !is ExtensionEvent.SignInNeeded && it !is ExtensionEvent.DirectRateLimited
        }.collectLatest { event ->
            when (event) {
                is ExtensionEvent.SignInNeeded, is ExtensionEvent.DirectRateLimited -> Unit
                is ExtensionEvent.PlaybackSignInPrompt -> {
                    val result = snackbarHostState.showSnackbar(
                        message = langFormat("Sign in to {} to play this song", event.extensionName),
                        actionLabel = Lang.t("Sign in"),
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        if (!extensionViewModel.store.startSignIn(event.extensionId)) {
                            navController.navigate(extensionDetailRoute(event.extensionId))
                        }
                    }
                }

                ExtensionEvent.PlaybackUnavailable -> snackbarHostState.showSnackbar(
                    message = Lang.t("Couldn't play this track"),
                    duration = SnackbarDuration.Short,
                )

                is ExtensionEvent.MoreAccountsSuggested -> {
                    val result = snackbarHostState.showSnackbar(
                        message = langFormat("{} hit its limit. Add an account so extensions can take turns.", event.extensionName),
                        actionLabel = Lang.t("Add account"),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        com.music.spotui.accounts.SpotifyAccountsActivity.open(context)
                    }
                }

            }
        }
    }

    var profilePanelOpen by remember { mutableStateOf(false) }
    var profilePanelAccount by remember { mutableStateOf(AccountModel()) }
    var profilePanelRefresh by remember { mutableStateOf<() -> Unit>({}) }

    BackHandler(enabled = profilePanelOpen) {
        profilePanelOpen = false
    }
    LaunchedEffect(route) {
        profilePanelOpen = false
    }

    when (route) {
        Routes.Home.route -> bottomBarState.value = true
        Routes.Search.route -> bottomBarState.value = true
        Routes.Library.route -> bottomBarState.value = true
        Routes.Album.route -> bottomBarState.value = false
    }

    // The bottom chrome height is measured by the navigation bar and read by every
    // scrolling screen, so the state is shared across the whole shell.
    val bottomChrome = remember { BottomChromeState() }
    val overlayState by ExtensionOverlays.state.collectAsState()
    val baseDensity = LocalDensity.current
    val scaledDensity = remember(baseDensity, overlayState.textScale) {
        Density(baseDensity.density, baseDensity.fontScale * overlayState.textScale)
    }
    // Observe overlay palette fields so Compose screens re-read ThemeStore cleanly on toggle.
    @Suppress("UNUSED_VARIABLE")
    val overlayThemeRevision = Triple(
        overlayState.accentArgb,
        overlayState.backgroundArgb,
        overlayState.surfaceArgb,
    )
    CompositionLocalProvider(
        LocalBottomChrome provides bottomChrome,
        LocalDensity provides scaledDensity,
        LocalNoticePill provides rememberNoticePillState(),
    ) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidth: Dp = maxWidth * 0.92f
        val contentOffset by animateDpAsState(
            targetValue = if (profilePanelOpen) panelWidth else 0.dp,
            animationSpec = tween(330),
            label = "spotui-profile-panel-push",
        )
        val openness = if (panelWidth == 0.dp) {
            0f
        } else {
            (contentOffset / panelWidth).coerceIn(0f, 1f)
        }

        // Like the shipped shell, the panel is composed before the content and the
        // content (with the dismiss scrim inside it) comes after, so panel rows are the
        // first focusable items and receive taps, keys and focus.
        if (profilePanelOpen || openness > 0.001f) {
            SpotuiProfileHub(
                account = profilePanelAccount,
                onSettings = {
                    profilePanelOpen = false
                    navController.navigate(Routes.Settings.route)
                },
                onAppearance = {
                    profilePanelOpen = false
                    com.music.spotui.stream.SettingsHome.startAt("Appearance")
                    navController.navigate(Routes.Settings.route)
                },
                onTv = {
                    profilePanelOpen = false
                    navController.navigate(Routes.TvCompanion.route)
                },
                onExtensions = {
                    profilePanelOpen = false
                    navController.navigate(Routes.Extensions.route)
                },
                onHistory = {
                    profilePanelOpen = false
                    navController.navigate(Routes.History.route)
                },
                onRefresh = {
                    profilePanelOpen = false
                    profilePanelRefresh()
                },
                onAbout = {
                    profilePanelOpen = false
                    com.music.spotui.stream.SettingsHome.startAt("About")
                    navController.navigate(Routes.Settings.route)
                },
                onAccount = {
                    profilePanelOpen = false
                    // The sidebar opens the account page directly; Back from it returns here.
                    com.music.spotui.stream.SettingsHome.startAt("Account")
                    navController.navigate(Routes.Settings.route)
                },
                modifier = Modifier.width(panelWidth),
            )
        }
        Box(
            Modifier
                .offset(x = contentOffset)
                .fillMaxSize(),
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(bottom = bottomChromeInset()),
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = ZiroSurfaceRaised,
                            contentColor = ZiroTextPrimary,
                            actionColor = AppPalette,
                        )
                    }
                },
                bottomBar = {
                    MainBottomNavigation(
                        navController = navController,
                        bottomBarState = bottomBarState,
                        bottomBarPlayerState = bottomBarPlayerState,
                    )
                },
            ) {
                MyNavHost(
                    navHostController = navController,
                    bottomBarState = bottomBarState,
                    bottomBarPlayerState = bottomBarPlayerState,
                    onOpenProfilePanel = { account, onRefresh ->
                        profilePanelAccount = account
                        profilePanelRefresh = onRefresh
                        profilePanelOpen = true
                    },
                )
            }

            if (route != Routes.Player.route) {
                val chromeHeight = bottomChrome.height
                val inset = if (chromeHeight > 0.dp) {
                    Modifier.padding(bottom = chromeHeight)
                } else {
                    Modifier.navigationBarsPadding()
                }
                NoticePill(
                    Modifier.align(Alignment.BottomCenter).then(inset)
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }

            if (route == Routes.Home.route) {
                HomeEntryCornerTrace()
            }

            com.music.spotui.ui.create.CreateFlowHost(navController)

            // The scrim covers only the content region, so a tap on the visible
            // strip beside the panel closes it. It is drawn after the content.
            if (profilePanelOpen) {
                Box(
                    LookUi.bgd(
                        Modifier.fillMaxSize(),
                        Color.Black.copy(alpha = openness * 0.48f).value.toLong(),
                        null,
                        2,
                        null,
                    ).clickable(
                        role = Role.Button,
                        onClickLabel = "Close profile panel",
                        onClick = { profilePanelOpen = false },
                    ),
                )
            }
        }

    }
    }

    val extensionsState by extensionViewModel.store.state.collectAsState()
    externalInstallState?.let { installState ->
        if (installState !is ExternalInstallState.Installed) {
            ExtensionInstallSheet(
                state = installState,
                allowHostAccounts = extensionsState.allowHostAccounts,
                onInstall = {
                    coroutineScope.launch { extensionViewModel.store.confirmExternalInstall() }
                },
                onEnableHostAccountsAndInstall = {
                    coroutineScope.launch {
                        extensionViewModel.store.setAllowHostAccounts(true)
                        extensionViewModel.store.confirmExternalInstall()
                    }
                },
                onDismiss = { extensionViewModel.store.dismissExternalInstall() },
            )
        }
    }
}

private suspend fun handleExternalExtensionIntent(
    context: Context,
    intent: Intent,
    store: com.music.spotui.extensions.ExtensionStore,
) {
    val action = intent.action
    if (action == Intent.ACTION_VIEW) {
        val data = intent.data ?: return
        if (data.scheme.equals("spotishit", ignoreCase = true) &&
            data.host.equals("extension", ignoreCase = true)
        ) {
            val id = data.pathSegments.firstOrNull().orEmpty()
            store.openExternalExtensionLink(id)
            return
        }
        stageUriAndOpen(context, data, store)
        return
    }
    if (action == Intent.ACTION_SEND) {
        @Suppress("DEPRECATION")
        val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            ?: run {
                store.reportExternalInstallFailure(null, "Extension file could not be read.")
                return
            }
        stageUriAndOpen(context, streamUri, store)
    }
}

private suspend fun stageUriAndOpen(
    context: Context,
    uri: Uri,
    store: com.music.spotui.extensions.ExtensionStore,
) {
    val displayName = resolveUriDisplayName(context, uri)
    val staged = withContext(Dispatchers.IO) {
        runCatching {
            val stagingDir = File(context.cacheDir, "external-install").apply { mkdirs() }
            val dest = File(stagingDir, "bundle-${UUID.randomUUID()}.sxt")
            val input = when {
                uri.scheme.equals("file", ignoreCase = true) -> {
                    val path = uri.path ?: throw IOException("Extension file could not be read.")
                    FileInputStream(File(path))
                }
                else -> context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Extension file could not be read.")
            }
            input.use { src ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    val maxBytes = 50L * 1024L * 1024L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) {
                            throw IOException("Extension file is too large.")
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            dest
        }
    }
    staged.fold(
        onSuccess = { file ->
            store.openExternalBundleFile(file, displayName = displayName, deleteFileOnDismiss = true)
        },
        onFailure = { err ->
            store.reportExternalInstallFailure(
                name = displayName?.removeSuffix(".sxt"),
                reason = err.message?.takeIf { it.isNotBlank() } ?: "Extension file could not be read.",
            )
        },
    )
}

private fun resolveUriDisplayName(context: Context, uri: Uri): String? {
    if (uri.scheme.equals("content", ignoreCase = true)) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)?.takeIf { it.isNotBlank() }
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

/** The route that a widget tap opens, or null when the tap only brings the app to the front. */
private fun widgetRoute(intent: Intent): String? {
    val id = intent.getStringExtra(WidgetLinks.EXTRA_ID).orEmpty()
    val name = intent.getStringExtra(WidgetLinks.EXTRA_NAME).orEmpty()
    val artist = intent.getStringExtra(WidgetLinks.EXTRA_ARTIST).orEmpty()
    return when (intent.getStringExtra(WidgetLinks.EXTRA_KIND)) {
        WidgetLinks.KIND_PLAYER -> Routes.Player.route
        WidgetLinks.KIND_LIKED -> Routes.Liked.route
        WidgetLinks.KIND_PLAYLIST -> playlistRoute(id, name)
        WidgetLinks.KIND_ALBUM -> albumRoute(name, artist)
        WidgetLinks.KIND_ARTIST -> artistRoute(name, id)
        else -> null
    }
}
