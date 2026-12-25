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

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExternalInstallState
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsHome
import com.music.spotui.stream.WidgetsPage
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.ui.extensions.ExtensionFiles
import com.music.spotui.ui.extensions.ExtensionInstallSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.extensionPageId
import com.music.spotui.ui.navigation.openExtensionPage
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.tvCompanionRoute
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Opens the page that the app was started with, once the navigation shows its first [page]: that of a
 * home screen widget ([widgetIntent]), of an extension ([extensionsRoute]) or the pairing with a TV
 * ([tvPairUri]).
 */
@Composable
internal fun OpenFromOutside(
    navController: NavHostController,
    page: NavBackStackEntry?,
    widgetIntent: Intent?,
    extensionsRoute: String?,
    onExtensionsRouteConsumed: () -> Unit,
    tvPairUri: String?,
    onTvPairUriConsumed: () -> Unit,
) {
    LaunchedEffect(widgetIntent, page) {
        val intent = widgetIntent ?: return@LaunchedEffect
        if (page == null || !intent.hasExtra(WidgetLinks.EXTRA_KIND)) return@LaunchedEffect
        val target = widgetRoute(intent)
        intent.removeExtra(WidgetLinks.EXTRA_KIND)
        if (target == Routes.Player.route) NowPlayingPane.show(navController) else if (target != null) navController.navigate(target)
    }

    LaunchedEffect(extensionsRoute, page) {
        val target = extensionsRoute ?: return@LaunchedEffect
        if (page == null) return@LaunchedEffect
        onExtensionsRouteConsumed()
        // An extension page opened from outside the app gets the store beneath it as well.
        val pageId = extensionPageId(target)
        if (pageId != null) navController.openExtensionPage(pageId) else navController.navigate(target)
    }

    LaunchedEffect(tvPairUri, page) {
        val uri = tvPairUri ?: return@LaunchedEffect
        if (page == null) return@LaunchedEffect
        onTvPairUriConsumed()
        navController.navigate(tvCompanionRoute(uri))
    }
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
        WidgetLinks.KIND_SEARCH -> Routes.Search.route
        WidgetLinks.KIND_WIDGET_SETTINGS -> {
            // The launcher's reconfigure action names the widget; the page opens straight at it.
            val widgetId = id.toIntOrNull()
            if (widgetId != null) WidgetsPage.startAt(widgetId)
            else SettingsHome.startAt(WidgetsPage.TITLE)
            Routes.Settings.route
        }
        else -> null
    }
}

/** Checks the extension that a file or a link given to the app ([externalExtensionIntent]) names; [InstallSheet] then asks. */
@Composable
internal fun ImportExtension(externalExtensionIntent: Intent?, onExternalExtensionIntentConsumed: () -> Unit, store: ExtensionStore) {
    val context = LocalContext.current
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
            // The activity stays until the bundle file has been staged, so the import is not
            // cancelled by a release while the app is hidden.
            HiddenUiRelease.hold("extension import")
            try {
                handleExternalExtensionIntent(context, intent, store)
            } finally {
                HiddenUiRelease.unhold("extension import")
            }
        }
    }
}

private suspend fun handleExternalExtensionIntent(
    context: Context,
    intent: Intent,
    store: ExtensionStore,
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
    store: ExtensionStore,
) {
    val displayName = ExtensionFiles.displayName(context, uri)
    val staged = withContext(Dispatchers.IO) {
        runCatching { ExtensionFiles.stage(context, uri) }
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

/** Asks whether to install the extension that came from outside, and says when it was added. */
@Composable
internal fun InstallSheet(store: ExtensionStore) {
    val install by store.externalInstallState.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(install) {
        val current = install
        if (current is ExternalInstallState.Installed) {
            store.dismissExternalInstall()
            AppNotice.show(
                Lang.format("{} added", current.preview.name),
                AppNoticeKind.SUCCESS,
            )
        }
    }
    install?.let { installState ->
        if (installState !is ExternalInstallState.Installed) {
            // The extension list is collected only while the install sheet shows: while anything
            // collects it, the store rebuilds it from the installed bundles a few times a second
            // instead of every few seconds.
            val extensionsState by store.state.collectAsState()
            ExtensionInstallSheet(
                state = installState,
                allowHostAccounts = extensionsState.allowHostAccounts,
                onInstall = {
                    scope.launch { store.confirmExternalInstall() }
                },
                onEnableHostAccountsAndInstall = {
                    scope.launch {
                        store.setAllowHostAccounts(true)
                        store.confirmExternalInstall()
                    }
                },
                onDismiss = { store.dismissExternalInstall() },
            )
        }
    }
}
