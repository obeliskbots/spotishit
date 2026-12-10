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
package com.music.spotui.ui.extensions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.music.spotui.R
import com.music.spotui.extensions.CatalogStatus
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.plugins.PluginSettingsDependencies
import com.music.spotui.ui.plugins.ProviderOrderStateHolder
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * ViewModel providing [ExtensionStore] to the Extensions navigation destinations.
 */
@HiltViewModel
class ExtensionsViewModel @Inject constructor(
    val store: ExtensionStore,
) : ViewModel()

/**
 * Screen 1: Extensions hub (Settings > Extensions).
 */
@Composable
fun ExtensionsScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    initialOpenOrder: Boolean = false,
    viewModel: ExtensionsViewModel = hiltViewModel(),
) {
    ExtensionsScreenBody(
        store = viewModel.store,
        onBack = onBack,
        onOpenDetail = onOpenDetail,
        onOpenApproval = onOpenApproval,
        onOpenDangerousMode = onOpenDangerousMode,
        initialOpenOrder = initialOpenOrder,
    )
}

@Composable
internal fun ExtensionsScreenBody(
    store: ExtensionStore,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    initialOpenOrder: Boolean = false,
    initialAdvancedOpen: Boolean = false,
) {
    val context = LocalContext.current
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var removeTarget by remember { mutableStateOf<ExtensionListing?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    var orderSheetOpen by rememberSaveable { mutableStateOf(initialOpenOrder) }
    var advancedOpen by rememberSaveable { mutableStateOf(initialAdvancedOpen) }
    var confirmDeveloperMode by remember { mutableStateOf(false) }
    var orpheonAddressDialog by remember { mutableStateOf(false) }
    var orpheonAddressDraft by remember { mutableStateOf("") }
    var pendingHostAccountInstall by remember { mutableStateOf<ExtensionListing?>(null) }
    var previousInstalledIds by remember { mutableStateOf(state.installed.map { it.id }.toSet()) }

    val host = SpotishitPlugins.host
    val orderStore = host?.orderingStore
    val orderHolder = remember(host) {
        host?.let {
            val deps = PluginSettingsDependencies.fromHost(it, context)
            ProviderOrderStateHolder(
                deps.catalog,
                deps.trustStore,
                deps.orderingStore,
                deps.providerRegistry,
            )
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(store) {
        store.refreshCatalog(force = false)
    }

    DisposableEffect(lifecycleOwner, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { store.refreshCatalog(force = false) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.installed) {
        val currentIds = state.installed.map { it.id }.toSet()
        val added = state.installed.filter { it.id !in previousInstalledIds }
        previousInstalledIds = currentIds
        val newest = added.firstOrNull()
        if (newest != null && state.discover.none { it.id == newest.id }) {
            // Show undo snackbar only for newly installed items triggered in this session.
        }
    }

    Scaffold(
        containerColor = ZiroBackground,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = bottomChromeInset()),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(ZiroBackground)
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = bottomChromeInset() + 28.dp,
            ),
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .quietClick(role = Role.Button, onClick = onBack),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Chevron(ChevronDirection.Left, AppPalette, size = 18.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = Lang.t("Settings"),
                        color = AppPalette,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = Lang.t("Extensions"),
                    color = ZiroTextPrimary,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.ExtraBold,
                    ),
                    modifier = Modifier.padding(top = 6.dp),
                )
                Text(
                    text = Lang.t("Add sources for playing, downloading and lyrics."),
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
                )
            }

            val attentionItems = buildAttentionItems(state)
            if (attentionItems.isNotEmpty()) {
                item(key = "attention") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        attentionItems.forEach { issue ->
                            when (issue) {
                                is AttentionIssue.SignIn -> {
                                    ExtensionAttentionCard {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ExtensionIcon(
                                                id = issue.listing.id,
                                                name = issue.listing.name,
                                                iconUrl = issue.listing.iconUrl,
                                                brandColor = issue.listing.brandColor,
                                                size = 32.dp,
                                                cornerRadius = 9f,
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text = langFormat("{} needs you to sign in", issue.listing.name),
                                                color = ZiroTextPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            ExtensionPillButton(
                                                text = Lang.t("Sign in"),
                                                onClick = {
                                                    if (!store.startSignIn(issue.listing.id)) {
                                                        onOpenDetail(issue.listing.id)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }

                                is AttentionIssue.Updates -> {
                                    ExtensionAttentionCard {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val msg = if (issue.ids.size == 1) {
                                                Lang.t("1 update ready")
                                            } else {
                                                langFormat("{} updates ready", issue.ids.size)
                                            }
                                            Text(
                                                text = msg,
                                                color = ZiroTextPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            ExtensionPillButton(
                                                text = Lang.t("Update all"),
                                                onClick = {
                                                    scope.launch {
                                                        issue.ids.forEach { store.update(it) }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
            }

            if (state.installed.isNotEmpty()) {
                item(key = "your_extensions_header") {
                    ExtensionSectionHeading(
                        text = Lang.t("Your extensions"),
                        modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
                    )
                }
                item(key = "your_extensions_card") {
                    ExtensionCard(padding = 12.dp) {
                        state.installed.forEachIndexed { index, listing ->
                            AnimatedVisibility(
                                visible = true,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically(),
                            ) {
                                Column {
                                    if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
                                    InstalledExtensionRow(
                                        listing = listing,
                                        developerMode = state.developerMode,
                                        onClick = { onOpenDetail(listing.id) },
                                        onToggle = { enabled ->
                                            scope.launch { store.setEnabled(listing.id, enabled) }
                                        },
                                        onRemove = { removeTarget = listing },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "discover_header") {
                Column(modifier = Modifier.padding(top = 26.dp, bottom = 14.dp)) {
                    Text(
                        text = Lang.t("Discover"),
                        color = ZiroTextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }

            if (state.catalogStatus is CatalogStatus.Offline) {
                item(key = "discover_offline") {
                    ExtensionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = Lang.t("Couldn't load the list. Your extensions still work."),
                                color = ZiroTextSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(10.dp))
                            ExtensionGhostButton(
                                text = Lang.t("Retry"),
                                onClick = { scope.launch { store.refreshCatalog(force = true) } },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            val discoverItems = discoverListings(state.discover, state.installed)
            if (discoverItems.isNotEmpty()) {
                item(key = "discover_store") {
                    Box(modifier = Modifier.fullBleed(16.dp)) {
                        DiscoverSection(
                            listings = discoverItems,
                            developerMode = state.developerMode,
                            onOpen = { listing -> onOpenDetail(listing.id) },
                            onGet = { listing ->
                                if (listing.hostAccounts.isNotEmpty() && !state.allowHostAccounts) {
                                    pendingHostAccountInstall = listing
                                } else {
                                    scope.launch {
                                        store.install(listing.id)
                                        val result = snackbarHostState.showSnackbar(
                                            message = langFormat("{} added", listing.name),
                                            actionLabel = Lang.t("Undo"),
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            store.uninstall(listing.id)
                                        }
                                    }
                                }
                            },
                            onUpdate = { listing -> scope.launch { store.update(listing.id) } },
                        )
                    }
                }
            }

            if (orderHolder != null && orderStore != null) {
                item(key = "play_order") {
                    Spacer(Modifier.height(28.dp))
                    PlayOrderCard(
                        stateHolder = orderHolder,
                        orderingStore = orderStore,
                        installed = state.installed,
                        onMoreOptions = { orderSheetOpen = true },
                    )
                }
            }

            item(key = "advanced_section") {
                Spacer(Modifier.height(22.dp))
                ExtensionDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .quietClick(role = Role.Button) { advancedOpen = !advancedOpen }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = Lang.t("Advanced"),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Chevron(
                        if (advancedOpen) ChevronDirection.Up else ChevronDirection.Down,
                        ZiroTextSecondary,
                        size = 14.dp,
                    )
                }

                AnimatedVisibility(visible = advancedOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ExtensionCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = Lang.t("Automatic updates"),
                                    color = ZiroTextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                ExtensionSwitch(
                                    checked = state.autoUpdate,
                                    onCheckedChange = { enabled ->
                                        scope.launch { store.setAutoUpdate(enabled) }
                                    },
                                )
                            }
                        }

                        ExtensionCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = Lang.t("Developer mode"),
                                        color = ZiroTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = Lang.t("Allow installing extensions from unknown sources."),
                                        color = ZiroTextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                ExtensionSwitch(
                                    checked = state.developerMode,
                                    onCheckedChange = { enabled ->
                                        if (enabled) {
                                            confirmDeveloperMode = true
                                        } else {
                                            scope.launch { store.setDeveloperMode(false) }
                                        }
                                    },
                                )
                            }
                        }

                        ExtensionCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = Lang.t("Allow extensions account credentials"),
                                        color = ZiroTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = Lang.t(
                                            "Share your active Spotify session (read-only) with extensions that declare host account access.",
                                        ),
                                        color = ZiroTextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                ExtensionSwitch(
                                    checked = state.allowHostAccounts,
                                    onCheckedChange = { enabled ->
                                        scope.launch { store.setAllowHostAccounts(enabled) }
                                    },
                                )
                            }
                        }

                        ExtensionCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .quietClick(role = Role.Button) {
                                        orpheonAddressDraft = ""
                                        orpheonAddressDialog = true
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = Lang.t("Install Orpheon extension"),
                                        color = ZiroTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = Lang.t("Install from a GitHub, GitLab, Codeberg or .zip address."),
                                        color = ZiroTextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                Chevron(ChevronDirection.Right, ZiroTextSecondary, size = 14.dp)
                            }
                        }

                        ExtensionSectionHeading(
                            text = Lang.t("Developer extensions"),
                            modifier = Modifier.padding(top = 6.dp),
                        )

                        if (state.advanced.isEmpty()) {
                            ExtensionCard {
                                Text(
                                    text = Lang.t("No developer APK extensions installed."),
                                    color = ZiroTextSecondary,
                                    fontSize = 13.sp,
                                )
                            }
                        } else {
                            ExtensionCard(padding = 12.dp) {
                                state.advanced.forEachIndexed { index, listing ->
                                    if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .quietClick { onOpenDetail(listing.id) }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ExtensionIcon(
                                            id = listing.id,
                                            name = listing.name,
                                            iconUrl = listing.iconUrl,
                                            brandColor = listing.brandColor,
                                            size = 40.dp,
                                            cornerRadius = 10f,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = listing.name,
                                                color = ZiroTextPrimary,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Text(
                                                text = extensionStatusPhrase(listing),
                                                color = extensionStatusColor(listing),
                                                fontSize = 12.sp,
                                            )
                                        }
                                        if (listing.statusText == "Needs approval") {
                                            ExtensionGhostButton(
                                                text = Lang.t("Approve"),
                                                onClick = { onOpenApproval(listing.id) },
                                            )
                                        } else {
                                            ExtensionSwitch(
                                                checked = listing.enabled,
                                                onCheckedChange = { enabled ->
                                                    scope.launch { store.setEnabled(listing.id, enabled) }
                                                },
                                            )
                                        }
                                    }
                                    if (listing.kind == ExtensionKind.Dangerous ||
                                        host?.catalog?.findById(listing.id)?.dangerousModeRequested == true
                                    ) {
                                        Text(
                                            text = Lang.t("Dangerous Mode"),
                                            color = extensionWarningColor(),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .quietClick { onOpenDangerousMode(listing.id) }
                                                .padding(vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (orderSheetOpen) {
        OrderSheet(
            stateHolder = orderHolder,
            installed = state.installed,
            onToggleExtension = { id, enabled ->
                scope.launch { store.setEnabled(id, enabled) }
            },
            onDismiss = { orderSheetOpen = false },
        )
    }

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            containerColor = com.music.spotui.ui.theme.ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(langFormat("Remove {}?", target.name)) },
            text = { Text(Lang.t("This deletes its settings, sign-in and cached data.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeTarget = null
                        scope.launch { store.uninstall(target.id) }
                    },
                ) {
                    Text(Lang.t("Remove"), color = com.music.spotui.ui.theme.ZiroRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }

    if (orpheonAddressDialog) {
        AlertDialog(
            onDismissRequest = { orpheonAddressDialog = false },
            containerColor = com.music.spotui.ui.theme.ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(Lang.t("Install Orpheon extension")) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = orpheonAddressDraft,
                    onValueChange = { orpheonAddressDraft = it },
                    placeholder = { Text("gitlab.com/user/repo or https://…/extension.zip") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val address = orpheonAddressDraft.trim()
                        orpheonAddressDialog = false
                        if (address.isNotBlank()) {
                            scope.launch {
                                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    OrpheonRuntime.installFromAddress(context, address)
                                }
                                val msg = res.fold(
                                    onSuccess = { "${it.manifest.name} installed" },
                                    onFailure = { it.message ?: "Could not install extension" },
                                )
                                snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
                            }
                        }
                    },
                ) {
                    Text(Lang.t("Install"), color = AppPalette, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { orpheonAddressDialog = false }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }

    if (confirmDeveloperMode) {
        AlertDialog(
            onDismissRequest = { confirmDeveloperMode = false },
            containerColor = com.music.spotui.ui.theme.ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(Lang.t("Turn on Developer mode?")) },
            text = {
                Text(
                    Lang.t(
                        "Extensions from unknown sources aren't checked by Obelisk Bots. They still run in a sandbox, but only install files from developers you trust.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeveloperMode = false
                        scope.launch { store.setDeveloperMode(true) }
                    },
                ) {
                    Text(Lang.t("Turn on"), color = extensionWarningColor(), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeveloperMode = false }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }

    pendingHostAccountInstall?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingHostAccountInstall = null },
            containerColor = com.music.spotui.ui.theme.ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(Lang.t("Allow Spotify account access?")) },
            text = {
                Text(
                    langFormat(
                        "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Advanced, giving extensions that declare it read-only access to your active Spotify session without another login.",
                        target.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingHostAccountInstall = null
                        scope.launch {
                            store.setAllowHostAccounts(true)
                            store.install(target.id)
                            val result = snackbarHostState.showSnackbar(
                                message = langFormat("{} added", target.name),
                                actionLabel = Lang.t("Undo"),
                                duration = SnackbarDuration.Short,
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                store.uninstall(target.id)
                            }
                        }
                    },
                ) {
                    Text(Lang.t("Install"), color = AppPalette, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHostAccountInstall = null }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }
}

@Composable
private fun InstalledExtensionRow(
    listing: ExtensionListing,
    developerMode: Boolean,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .quietClick(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtensionIcon(
            id = listing.id,
            name = listing.name,
            iconUrl = listing.iconUrl,
            brandColor = listing.brandColor,
            size = 44.dp,
            cornerRadius = 12f,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = listing.name,
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = extensionStatusPhrase(listing),
                color = extensionStatusColor(listing),
                fontSize = 12.sp,
                fontWeight = if (listing.account is ExtensionAccount.SignedOut && listing.enabled) {
                    FontWeight.SemiBold
                } else {
                    FontWeight.Normal
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (listing.publisherKind == ExtensionPublisherKind.Unverified && developerMode) {
                PublisherBadge(
                    publisherName = listing.publisherName,
                    publisherKind = listing.publisherKind,
                    developerMode = true,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        val phase = listing.phase
        if (phase is ExtensionPhase.Installing || phase is ExtensionPhase.Updating) {
            val progress = when (phase) {
                is ExtensionPhase.Installing -> phase.progress
                is ExtensionPhase.Updating -> phase.progress
                else -> null
            }
            if (progress != null) {
                CircularProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.size(28.dp),
                    color = AppPalette,
                    trackColor = ZiroSurfaceRaised,
                    strokeWidth = 3.dp,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = AppPalette,
                    trackColor = ZiroSurfaceRaised,
                    strokeWidth = 3.dp,
                )
            }
        } else {
            Text(
                text = Lang.t("Remove"),
                color = com.music.spotui.ui.theme.ZiroRed,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .quietClick(role = Role.Button, onClick = onRemove)
                    .padding(horizontal = 8.dp, vertical = 14.dp),
            )
            val toggleLabel = listing.name
            ExtensionSwitch(
                checked = listing.enabled,
                onCheckedChange = onToggle,
                enabled = phase !is ExtensionPhase.Broken,
                modifier = Modifier.semantics { contentDescription = toggleLabel },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscoverExtensionCard(
    listing: ExtensionListing,
    onClick: () -> Unit,
    onGet: () -> Unit,
) {
    ExtensionCard(
        modifier = Modifier.quietClick(onClick = onClick),
        padding = 12.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExtensionIcon(
                id = listing.id,
                name = listing.name,
                iconUrl = listing.iconUrl,
                brandColor = listing.brandColor,
                size = 44.dp,
                cornerRadius = 12f,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = listing.name,
                    color = ZiroTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = listing.tagline,
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            when (val phase = listing.phase) {
                is ExtensionPhase.Installing -> {
                    Box(
                        modifier = Modifier.size(40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val p = phase.progress
                        if (p != null) {
                            CircularProgressIndicator(
                                progress = { p.coerceIn(0f, 1f) },
                                modifier = Modifier.size(36.dp),
                                color = AppPalette,
                                trackColor = ZiroSurfaceRaised,
                                strokeWidth = 3.dp,
                            )
                            Text(
                                text = "${(p * 100).toInt()}%",
                                color = ZiroTextPrimary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                color = AppPalette,
                                trackColor = ZiroSurfaceRaised,
                                strokeWidth = 3.dp,
                            )
                        }
                    }
                }

                is ExtensionPhase.NotInstalled -> {
                    if (phase.available) {
                        ExtensionPillButton(
                            text = Lang.t("Get"),
                            onClick = onGet,
                        )
                    } else {
                        ExtensionPillButton(
                            text = Lang.t("Coming soon"),
                            onClick = {},
                            enabled = false,
                        )
                    }
                }

                else -> {
                    ExtensionGhostButton(
                        text = Lang.t("Open"),
                        onClick = onClick,
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listing.features.forEach { feature ->
                val chipShape = CircleShape
                Box(
                    modifier = Modifier
                        .clip(chipShape)
                        .let { LookUi.bgd(it, ZiroSurfaceRaised.value.toLong(), chipShape, 0, null) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = featureChipLabel(feature),
                        color = ZiroTextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            formatExtensionSize(listing.sizeBytes)?.let { sizeLabel ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .let { LookUi.bgd(it, ZiroSurfaceRaised.value.toLong(), CircleShape, 0, null) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = sizeLabel,
                        color = ZiroTextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Text(
            text = sandboxSummary(listing.sites),
            color = ZiroTextSecondary,
            fontSize = 11.sp,
        )
    }
}

private fun featureChipLabel(feature: ExtensionFeature): String = when (feature) {
    ExtensionFeature.Play -> Lang.t("Plays music")
    ExtensionFeature.Download -> Lang.t("Downloads")
    ExtensionFeature.Lyrics -> Lang.t("Lyrics")
    ExtensionFeature.Devices -> Lang.t("Devices")
    ExtensionFeature.Look -> Lang.t("Look")
    ExtensionFeature.Blocks -> Lang.t("Blocks")
}

private fun sandboxSummary(sites: List<String>): String = when {
    sites.isEmpty() -> Lang.t("Sandboxed")
    sites.size == 1 -> langFormat("Sandboxed · reaches {}", sites.first())
    else -> langFormat("Sandboxed · reaches {} and {} more", sites.first(), sites.size - 1)
}

private fun orderSummaryText(installed: List<ExtensionListing>): String {
    val players = installed.filter { it.enabled && ExtensionFeature.Play in it.features }
    return when {
        players.isEmpty() -> Lang.t("Choose which source Spotishit tries first.")
        players.size == 1 -> langFormat("When a song plays, Spotishit tries {}.", players[0].name)
        else -> langFormat("When a song plays, Spotishit tries {}, then {}.", players[0].name, players[1].name)
    }
}

private sealed interface AttentionIssue {
    data class SignIn(val listing: ExtensionListing) : AttentionIssue
    data class Updates(val ids: List<String>) : AttentionIssue
}

private fun buildAttentionItems(state: ExtensionsState): List<AttentionIssue> {
    val items = mutableListOf<AttentionIssue>()
    val signInNeeded = state.installed.firstOrNull {
        it.enabled && it.account is ExtensionAccount.SignedOut
    }
    if (signInNeeded != null) {
        items.add(AttentionIssue.SignIn(signInNeeded))
    }
    val updateIds = state.installed
        .filter { it.phase is ExtensionPhase.UpdateAvailable }
        .map { it.id }
    if (updateIds.isNotEmpty() && items.size < 2) {
        items.add(AttentionIssue.Updates(updateIds))
    }
    return items.take(2)
}
