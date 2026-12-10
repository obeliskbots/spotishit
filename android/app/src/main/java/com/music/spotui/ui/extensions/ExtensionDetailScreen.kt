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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSetting
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.plugins.PluginDetailStateHolder
import com.music.spotui.ui.plugins.PluginSettingsDependencies
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screen 2: Extension detail page.
 */
@Composable
fun ExtensionDetailScreen(
    extensionId: String,
    onBack: () -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    onOpenDebug: (String) -> Unit = {},
    viewModel: ExtensionsViewModel = hiltViewModel(),
) {
    ExtensionDetailBody(
        extensionId = extensionId,
        store = viewModel.store,
        onBack = onBack,
        onOpenApproval = onOpenApproval,
        onOpenDangerousMode = onOpenDangerousMode,
        onOpenDebug = onOpenDebug,
    )
}

@Composable
internal fun ExtensionDetailBody(
    extensionId: String,
    store: ExtensionStore,
    onBack: () -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    onOpenDebug: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by store.state.collectAsState()
    val listing = remember(state, extensionId) {
        (state.installed + state.discover + state.advanced).firstOrNull { it.id == extensionId }
    }

    val host = SpotishitPlugins.host
    val detailHolder = remember(host) {
        host?.let { PluginDetailStateHolder(PluginSettingsDependencies.fromHost(it, context)) }
    }
    val detailState = detailHolder?.state?.collectAsState()?.value

    LaunchedEffect(extensionId, listing?.enabled, listing?.hasSettings) {
        if (detailHolder != null && listing != null) {
            withContext(Dispatchers.IO) {
                detailHolder.load(extensionId)
                if (listing.enabled && listing.hasSettings) {
                    detailHolder.loadDeclaredSettings(extensionId)
                }
            }
        }
    }

    var technicalOpen by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmHostAccountInstall by remember { mutableStateOf(false) }
    var pendingDestructiveAction by remember { mutableStateOf<SettingItem?>(null) }
    var activeChoiceSetting by remember { mutableStateOf<SettingItem?>(null) }

    if (listing == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ZiroBackground)
                .statusBarsPadding()
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .quietClick(role = Role.Button, onClick = onBack),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Chevron(ChevronDirection.Left, AppPalette, size = 18.dp)
                Spacer(Modifier.width(4.dp))
                Text(Lang.t("Back"), color = AppPalette, fontSize = 15.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = Lang.t("This extension is not available."),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
            )
        }
        return
    }

    val heroTint = listing.brandColor?.let { Color(it.toInt()) } ?: AppPalette
    val primaryAction = primaryActionFor(listing)
    val runPrimary: () -> Unit = {
        when (primaryAction) {
            PrimaryAction.Get -> {
                if (listing.hostAccounts.isNotEmpty() && !state.allowHostAccounts) {
                    confirmHostAccountInstall = true
                } else {
                    scope.launch { store.install(listing.id) }
                }
            }
            PrimaryAction.SignIn -> store.startSignIn(listing.id)
            PrimaryAction.TurnOn -> {
                if (listing.statusText == "Needs approval") {
                    onOpenApproval(listing.id)
                } else {
                    scope.launch { store.setEnabled(listing.id, true) }
                }
            }
            PrimaryAction.Update -> scope.launch { store.update(listing.id) }
            null -> Unit
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground),
        contentPadding = PaddingValues(bottom = bottomChromeInset() + 32.dp),
    ) {
        // Store-style header: icon on the left, name, tagline and the one action on the
        // right, over a soft wash of the extension's colour.
        item(key = "hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(heroTint.copy(alpha = 0.32f), ZiroBackground),
                        ),
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .quietClick(role = Role.Button, onClick = onBack),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Chevron(ChevronDirection.Left, AppPalette, size = 18.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(text = Lang.t("Extensions"), color = AppPalette, fontSize = 15.sp)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Top) {
                    ExtensionIcon(
                        id = listing.id,
                        name = listing.name,
                        iconUrl = listing.iconUrl,
                        brandColor = listing.brandColor,
                        size = 112.dp,
                        cornerRadius = 26f,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f).heightIn(min = 112.dp)) {
                        Text(
                            text = listing.name,
                            color = ZiroTextPrimary,
                            fontSize = 22.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                        )
                        Text(
                            text = listing.tagline,
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            maxLines = 2,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        PublisherBadge(
                            publisherName = listing.publisherName,
                            publisherKind = listing.publisherKind,
                            developerMode = state.developerMode,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            text = buildString {
                                append(langFormat("Made by {}", listing.publisherName))
                                if (listing.publisherKind == ExtensionPublisherKind.Community) {
                                    append(" · ")
                                    append(Lang.t("Reviewed by Obelisk Bots"))
                                }
                            },
                            color = ZiroTextSecondary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                        if (!listing.origin.isNullOrBlank()) {
                            Text(
                                text = "${Lang.t("Origin")} · ${listing.origin}",
                                color = ZiroTextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (primaryAction != null) {
                                ExtensionPill(
                                    text = when (primaryAction) {
                                        PrimaryAction.Get -> Lang.t("Get")
                                        PrimaryAction.SignIn -> Lang.t("Sign in")
                                        PrimaryAction.TurnOn -> Lang.t("Turn on")
                                        PrimaryAction.Update -> Lang.t("Update")
                                    }.uppercase(),
                                    onClick = runPrimary,
                                    containerColor = AppPalette,
                                    contentColor = ZiroBackground,
                                    fontSize = 14,
                                )
                            } else if (listing.phase is ExtensionPhase.NotInstalled) {
                                ExtensionPill(
                                    text = Lang.t("Soon").uppercase(),
                                    onClick = {},
                                    enabled = false,
                                    containerColor = ZiroSurfaceRaised,
                                    contentColor = ZiroTextSecondary,
                                    fontSize = 14,
                                )
                            }
                            if (listing.phase !is ExtensionPhase.NotInstalled) {
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = extensionStatusPhrase(listing),
                                    color = extensionStatusColor(listing),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                StoreInfoStrip(listing)
                if (listing.description.isNotBlank() && listing.description != listing.tagline) {
                    Text(
                        text = listing.description,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                }
            }
        }

        item(key = "preview") {
            // Store-style preview tiles: catalog screenshots when present, else two brand illustrations.
            Column(Modifier.padding(top = 18.dp)) {
                Text(
                    text = Lang.t("Preview"),
                    color = ZiroTextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(10.dp))
                if (listing.screenshots.isNotEmpty()) {
                    @OptIn(ExperimentalGlideComposeApi::class)
                    androidx.compose.foundation.lazy.LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(listing.screenshots) { shotUrl ->
                            Box(
                                modifier = Modifier
                                    .width(220.dp)
                                    .height(300.dp)
                                    .clip(LookUi.round(20f))
                                    .background(ZiroSurfaceRaised),
                            ) {
                                FeaturedArtwork(
                                    id = listing.id,
                                    brand = heroTint,
                                    variant = 0,
                                    modifier = Modifier.fillMaxSize().padding(14.dp),
                                )
                                GlideImage(
                                    model = shotUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                } else {
                    androidx.compose.foundation.lazy.LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(2) { variant ->
                            Box(
                                modifier = Modifier
                                    .width(220.dp)
                                    .height(300.dp)
                                    .clip(LookUi.round(20f))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                androidx.compose.ui.graphics.lerp(heroTint, Color.White, 0.10f),
                                                androidx.compose.ui.graphics.lerp(heroTint, Color.Black, 0.50f),
                                            ),
                                        ),
                                    ),
                            ) {
                                FeaturedArtwork(
                                    id = listing.id,
                                    brand = heroTint,
                                    variant = variant,
                                    modifier = Modifier.fillMaxSize().padding(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (listing.features.isNotEmpty()) {
            item(key = "what_it_adds") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    ExtensionSectionHeading(
                        text = Lang.t("What it adds"),
                        modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
                    )
                    listing.features.forEach { feature ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(LookUi.round(10f))
                                    .background(ZiroSurfaceRaised),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(featureIconRes(feature)),
                                    contentDescription = null,
                                    tint = ZiroTextPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = featureSentence(feature),
                                color = ZiroTextPrimary,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }

        if (listing.account !is ExtensionAccount.NotNeeded && listing.phase !is ExtensionPhase.NotInstalled) {
            item(key = "account") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    ExtensionSectionHeading(
                        text = Lang.t("Account"),
                        modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
                    )
                    ExtensionCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val accountLabel = when (val acc = listing.account) {
                                is ExtensionAccount.SignedIn -> {
                                    if (!acc.displayName.isNullOrBlank()) {
                                        langFormat("Signed in as {}", acc.displayName!!)
                                    } else {
                                        Lang.t("Signed in")
                                    }
                                }
                                ExtensionAccount.SignedOut -> Lang.t("Not signed in")
                                ExtensionAccount.NotNeeded -> ""
                            }
                            Text(
                                text = accountLabel,
                                color = ZiroTextPrimary,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (listing.account is ExtensionAccount.SignedIn) {
                                ExtensionGhostButton(
                                    text = Lang.t("Sign out"),
                                    onClick = { scope.launch { store.signOut(listing.id) } },
                                )
                            } else {
                                ExtensionGhostButton(
                                    text = Lang.t("Sign in"),
                                    onClick = { store.startSignIn(listing.id) },
                                )
                            }
                        }
                    }
                }
            }
        }

        val orpheonPkg = if (listing.id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            OrpheonRuntime.packageForId(listing.id)
        } else {
            null
        }
        if (orpheonPkg != null && orpheonPkg.manifest.settings.isNotEmpty()) {
            item(key = "orpheon_settings") {
                OrpheonSettingsSection(
                    providerId = listing.id,
                    extensionName = orpheonPkg.manifest.name,
                    settings = orpheonPkg.manifest.settings,
                )
            }
        }

        val settings = detailState?.settings.orEmpty()
        val settingsGroups = groupSettingsIntoCards(settings, defaultHeading = Lang.t("Settings"))
        if (listing.hasSettings && settingsGroups.isNotEmpty()) {
            settingsGroups.forEachIndexed { groupIndex, group ->
                item(key = "settings_group_${groupIndex}_${group.heading}") {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        ExtensionSectionHeading(
                            text = group.heading,
                            modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
                        )
                        ExtensionCard(padding = 14.dp) {
                            group.items.forEachIndexed { index, setting ->
                                if (index > 0) {
                                    ExtensionDivider(Modifier.padding(vertical = 4.dp))
                                }
                                ThemedSettingRow(
                                    setting = setting,
                                    onBool = { key, value ->
                                        scope.launch(Dispatchers.IO) { detailHolder?.updateBool(listing.id, key, value) }
                                    },
                                    onOpenChoices = { activeChoiceSetting = it },
                                    onInt = { key, value ->
                                        scope.launch(Dispatchers.IO) { detailHolder?.updateInt(listing.id, key, value) }
                                    },
                                    onAction = { item ->
                                        if (isDestructiveAction(item)) {
                                            pendingDestructiveAction = item
                                        } else {
                                            scope.launch(Dispatchers.IO) { detailHolder?.invokeAction(listing.id, item.key) }
                                        }
                                    },
                                    onLaunchSettings = {
                                        val info = detailState?.detail
                                        if (info?.settingsActivityAction != null) {
                                            launchActivity(context, info.packageName, info.settingsActivityAction)
                                        }
                                    },
                                    onLaunchAuth = { store.startSignIn(listing.id) },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "privacy") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ExtensionSectionHeading(
                    text = Lang.t("Privacy"),
                    modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
                )
                ExtensionCard {
                    val privacyText = when (listing.kind) {
                        ExtensionKind.Sandboxed -> buildString {
                            if (listing.hostAccounts.isNotEmpty()) {
                                append(Lang.t("Runs sandboxed. It can't see your files or other apps."))
                                append("\n")
                                append(
                                    Lang.t(
                                        "Uses your active Spotify session (read-only) when \"Allow extensions account credentials\" is turned on.",
                                    ),
                                )
                            } else {
                                append(Lang.t("Runs sandboxed. It can't see your files, other apps or your Spotify account."))
                            }
                            if (listing.sites.isNotEmpty()) {
                                append("\n")
                                append(langFormat("Reaches: {}", listing.sites.joinToString(", ")))
                            }
                        }
                        ExtensionKind.Apk -> Lang.t("Installed as a separate app.")
                        ExtensionKind.Dangerous -> Lang.t(
                            "Runs in Spotishit's process and can access app data and network directly.",
                        )
                    }
                    Text(
                        text = privacyText,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    if (listing.kind == ExtensionKind.Dangerous) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = Lang.t("Manage Dangerous Mode"),
                            color = extensionWarningColor(),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.quietClick { onOpenDangerousMode(listing.id) },
                        )
                    }
                }
            }
        }

        if (listing.phase !is ExtensionPhase.NotInstalled) {
            item(key = "debug_console") {
                val changes by com.music.spotui.plugin.host.debug.ExtensionDebug.changes.collectAsState()
                val stats = remember(changes, listing.id) {
                    com.music.spotui.plugin.host.debug.ExtensionDebug.stats(listing.id)
                }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    ExtensionSectionHeading(
                        text = Lang.t("Debug"),
                        modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
                    )
                    ExtensionCard(
                        modifier = Modifier.quietClick(role = Role.Button) { onOpenDebug(listing.id) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = Lang.t("Debug console"),
                                    color = ZiroTextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = if (stats.calls == 0 && stats.requests == 0 && stats.lastError == null) {
                                        Lang.t("Calls, playback decisions, network requests and the extension's own log.")
                                    } else {
                                        "${stats.calls} ${Lang.t("calls")} · ${stats.callFailures} ${Lang.t("failed")} · " +
                                            "${stats.requests} ${Lang.t("requests")} · ${stats.crashes} ${Lang.t("crashes")}"
                                    },
                                    color = ZiroTextSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                                stats.lastError?.let { error ->
                                    Text(
                                        text = error,
                                        color = ZiroRed,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        maxLines = 2,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Chevron(ChevronDirection.Right, ZiroTextSecondary, size = 14.dp)
                        }
                    }
                }
            }
        }

        item(key = "technical_details") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(18.dp))
                ExtensionDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .quietClick(role = Role.Button) { technicalOpen = !technicalOpen }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = Lang.t("Technical details"),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Chevron(
                        if (technicalOpen) ChevronDirection.Up else ChevronDirection.Down,
                        ZiroTextSecondary,
                        size = 14.dp,
                    )
                }

                AnimatedVisibility(visible = technicalOpen) {
                    ExtensionCard {
                        TechnicalFact(Lang.t("Publisher"), listing.publisherName)
                        if (!listing.origin.isNullOrBlank()) {
                            TechnicalFact(Lang.t("Origin"), listing.origin)
                        }
                        TechnicalFact(Lang.t("ID"), listing.id)
                        TechnicalFact(Lang.t("Version"), listing.version ?: Lang.t("Not available"))
                        TechnicalFact(
                            Lang.t("API version"),
                            detailState?.detail?.apiVersion?.toString() ?: "1",
                        )
                        TechnicalFact(
                            Lang.t("Signer SHA-256"),
                            detailState?.detail?.signingFingerprint?.ifBlank { Lang.t("Not available") }
                                ?: Lang.t("Not available"),
                        )
                        TechnicalFact(Lang.t("Kind"), listing.kind.name)
                    }
                }
            }
        }

        if (listing.phase !is ExtensionPhase.NotInstalled) {
            item(key = "remove") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .heightIn(min = 48.dp)
                        .quietClick(role = Role.Button) { confirmRemove = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = Lang.t("Remove extension"),
                        color = ZiroRed,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            containerColor = ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(langFormat("Remove {}?", listing.name)) },
            text = { Text(Lang.t("This deletes its settings, sign-in and cached data.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            store.uninstall(listing.id)
                            onBack()
                        }
                    },
                ) {
                    Text(Lang.t("Remove"), color = ZiroRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }

    pendingDestructiveAction?.let { actionItem ->
        AlertDialog(
            onDismissRequest = { pendingDestructiveAction = null },
            containerColor = ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(actionItem.title) },
            text = { Text(actionItem.summary ?: Lang.t("This cannot be undone.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDestructiveAction = null
                        scope.launch(Dispatchers.IO) { detailHolder?.invokeAction(listing.id, actionItem.key) }
                    },
                ) {
                    Text(Lang.t("Continue"), color = ZiroRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDestructiveAction = null }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }

    activeChoiceSetting?.let { choiceItem ->
        ChoiceBottomSheet(
            setting = choiceItem,
            onSelect = { value ->
                activeChoiceSetting = null
                scope.launch(Dispatchers.IO) { detailHolder?.updateString(listing.id, choiceItem.key, value) }
            },
            onDismiss = { activeChoiceSetting = null },
        )
    }

    if (confirmHostAccountInstall) {
        AlertDialog(
            onDismissRequest = { confirmHostAccountInstall = false },
            containerColor = ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(Lang.t("Allow Spotify account access?")) },
            text = {
                Text(
                    langFormat(
                        "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Advanced, giving extensions that declare it read-only access to your active Spotify session without another login.",
                        listing.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmHostAccountInstall = false
                        scope.launch {
                            store.setAllowHostAccounts(true)
                            store.install(listing.id)
                        }
                    },
                ) {
                    Text(Lang.t("Install"), color = AppPalette, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmHostAccountInstall = false }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }
}

internal data class SettingsSectionGroup(
    val heading: String,
    val items: List<SettingItem>,
)

internal fun groupSettingsIntoCards(
    settings: List<SettingItem>,
    defaultHeading: String = "Settings",
): List<SettingsSectionGroup> {
    if (settings.isEmpty()) return emptyList()
    val groups = mutableListOf<SettingsSectionGroup>()
    var currentHeading: String? = null
    var currentItems = mutableListOf<SettingItem>()
    for (item in settings) {
        if (item.type == PluginContract.SettingType.GROUP) {
            if (currentItems.isNotEmpty()) {
                groups += SettingsSectionGroup(
                    heading = currentHeading ?: defaultHeading,
                    items = currentItems.toList(),
                )
                currentItems = mutableListOf()
            }
            currentHeading = item.title.ifBlank { defaultHeading }
        } else {
            currentItems += item
        }
    }
    if (currentItems.isNotEmpty()) {
        groups += SettingsSectionGroup(
            heading = currentHeading ?: defaultHeading,
            items = currentItems.toList(),
        )
    }
    return groups
}

@Composable
private fun ThemedSettingRow(
    setting: SettingItem,
    onBool: (String, Boolean) -> Unit,
    onOpenChoices: (SettingItem) -> Unit,
    onInt: (String, Int) -> Unit,
    onAction: (SettingItem) -> Unit,
    onLaunchSettings: () -> Unit,
    onLaunchAuth: () -> Unit,
) {
    val largeFont = LocalConfiguration.current.fontScale >= 1.25f
    when (setting.type) {
        PluginContract.SettingType.GROUP -> {
            Text(
                text = setting.title,
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
        }

        PluginContract.SettingType.HINT,
        PluginContract.SettingType.TEXT,
        -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            ) {
                if (setting.title.isNotBlank()) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                }
                val text = setting.stringValue ?: setting.summary
                if (!text.isNullOrBlank()) {
                    Text(
                        text = text,
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = if (setting.title.isNotBlank()) 3.dp else 0.dp),
                    )
                }
            }
        }

        PluginContract.SettingType.TOGGLE -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                    setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Text(
                            text = summary,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                ExtensionSwitch(
                    checked = setting.boolValue,
                    onCheckedChange = { onBool(setting.key, it) },
                    enabled = setting.enabled,
                )
            }
        }

        PluginContract.SettingType.CHOICE -> {
            val selectedLabel = setting.choiceValues.indexOf(setting.stringValue)
                .takeIf { it >= 0 }
                ?.let { setting.choiceLabels.getOrNull(it) ?: setting.stringValue }
                ?: setting.stringValue.orEmpty()
            val stackChoiceValue = largeFont || selectedLabel.length > 18
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .quietClick(enabled = setting.enabled) { onOpenChoices(setting) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                    setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Text(
                            text = summary,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    if (stackChoiceValue && selectedLabel.isNotBlank()) {
                        Text(
                            text = selectedLabel,
                            color = AppPalette,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (!stackChoiceValue && selectedLabel.isNotBlank()) {
                    Text(
                        text = selectedLabel,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.End,
                        modifier = Modifier
                            .widthIn(max = 140.dp)
                            .padding(end = 6.dp),
                    )
                }
                Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp)
            }
        }

        PluginContract.SettingType.SLIDER -> {
            var sliderValue by remember(setting.key, setting.intValue) {
                mutableFloatStateOf(setting.intValue.toFloat())
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    )
                    Text(
                        text = sliderValue.toInt().toString(),
                        color = AppPalette,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                    Text(
                        text = summary,
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = { onInt(setting.key, sliderValue.toInt()) },
                    valueRange = setting.minInt.toFloat()..setting.maxInt.toFloat(),
                    enabled = setting.enabled,
                    colors = SliderDefaults.colors(
                        thumbColor = AppPalette,
                        activeTrackColor = AppPalette,
                        inactiveTrackColor = ZiroSurfaceRaised,
                    ),
                )
            }
        }

        PluginContract.SettingType.ACTION -> {
            val destructive = isDestructiveAction(setting)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .quietClick(enabled = setting.enabled) { onAction(setting) }
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = setting.title,
                    color = if (destructive) ZiroRed else ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (destructive) FontWeight.SemiBold else FontWeight.Medium,
                    lineHeight = 20.sp,
                )
                setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                    Text(
                        text = summary,
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
        }

        PluginContract.SettingType.STATUS_BADGE -> {
            val badge = setting.stringValue?.takeIf { it.isNotBlank() }
            val summary = setting.summary?.takeIf { it.isNotBlank() }
            val inlineBadge = badge != null && !largeFont && badge.length <= 18
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = if (inlineBadge) 12.dp else 0.dp),
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                    if (!inlineBadge && badge != null) {
                        Text(
                            text = badge,
                            color = AppPalette,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    summary?.takeIf { it != badge }?.let { desc ->
                        Text(
                            text = desc,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                if (inlineBadge && badge != null) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 140.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ZiroSurfaceRaised)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = badge,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }
        }

        PluginContract.SettingType.LAUNCH_SETTINGS -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .quietClick(onClick = onLaunchSettings)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                    setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Text(
                            text = summary,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp)
            }
        }

        PluginContract.SettingType.LAUNCH_AUTH -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .quietClick(onClick = onLaunchAuth)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = setting.title,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                    )
                    setting.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Text(
                            text = summary,
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceBottomSheet(
    setting: SettingItem,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        contentColor = ZiroTextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = setting.title,
                color = ZiroTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            setting.choiceValues.forEachIndexed { index, value ->
                val label = setting.choiceLabels.getOrNull(index) ?: value
                val selected = setting.stringValue == value
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .quietClick { onSelect(value) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = { onSelect(value) },
                        colors = RadioButtonDefaults.colors(
                            selectedColor = AppPalette,
                            unselectedColor = ZiroTextSecondary,
                        ),
                    )
                    Text(label, color = ZiroTextPrimary, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TechnicalFact(label: String, value: String) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(label, color = ZiroTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(value, color = ZiroTextPrimary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun OrpheonSettingsSection(
    providerId: String,
    extensionName: String,
    settings: List<OrpheonSetting>,
) {
    val context = LocalContext.current
    val settingsStore = OrpheonRuntime.settingsStore() ?: return
    val rawId = providerId.removePrefix(OrpheonRuntime.PROVIDER_PREFIX)
    var refreshTick by remember { mutableStateOf(0) }
    var editingChoice by remember { mutableStateOf<OrpheonSetting?>(null) }
    var editingText by remember { mutableStateOf<OrpheonSetting?>(null) }
    var textDraft by remember { mutableStateOf("") }

    Column(Modifier.padding(horizontal = 16.dp)) {
        ExtensionSectionHeading(
            text = Lang.t("Settings"),
            modifier = Modifier.padding(top = 20.dp, bottom = 10.dp),
        )
        ExtensionCard(padding = 14.dp) {
            settings.forEachIndexed { index, setting ->
                if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
                val currentValue = remember(refreshTick, setting.key) {
                    settingsStore.valueFor(rawId, setting)
                }
                when (setting.type) {
                    "toggle" -> {
                        val checked = currentValue as? Boolean ?: false
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(setting.label, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                if (setting.description.isNotBlank()) {
                                    Text(setting.description, color = ZiroTextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                            ExtensionSwitch(
                                checked = checked,
                                onCheckedChange = { next ->
                                    settingsStore.setValue(rawId, setting, next)
                                    OrpheonRuntime.fireSettingChanged(providerId, setting.key)
                                    refreshTick++
                                },
                            )
                        }
                    }
                    "choice" -> {
                        val label = currentValue?.toString().orEmpty().ifBlank { setting.options.firstOrNull().orEmpty() }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .quietClick { editingChoice = setting }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(setting.label, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                if (setting.description.isNotBlank()) {
                                    Text(setting.description, color = ZiroTextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                            Text(label, color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    "button" -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .quietClick {
                                    OrpheonRuntime.fireSetting(providerId, setting.key)
                                    Toast.makeText(context, "$extensionName: ${setting.label}", Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(setting.label, color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                if (setting.description.isNotBlank()) {
                                    Text(setting.description, color = ZiroTextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                    else -> {
                        val rawText = currentValue?.toString().orEmpty()
                        val display = if (setting.type == "secret" && rawText.isNotBlank()) "••••••" else rawText.ifBlank { Lang.t("Not set") }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .quietClick {
                                    textDraft = rawText
                                    editingText = setting
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(setting.label, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                if (setting.description.isNotBlank()) {
                                    Text(setting.description, color = ZiroTextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                            Text(display, color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    editingChoice?.let { setting ->
        val selected = settingsStore.valueFor(rawId, setting)?.toString().orEmpty()
        AlertDialog(
            onDismissRequest = { editingChoice = null },
            containerColor = ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            title = { Text(setting.label) },
            text = {
                Column {
                    setting.options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    settingsStore.setValue(rawId, setting, option)
                                    OrpheonRuntime.fireSettingChanged(providerId, setting.key)
                                    refreshTick++
                                    editingChoice = null
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = option == selected,
                                onClick = {
                                    settingsStore.setValue(rawId, setting, option)
                                    OrpheonRuntime.fireSettingChanged(providerId, setting.key)
                                    refreshTick++
                                    editingChoice = null
                                },
                                colors = RadioButtonDefaults.colors(selectedColor = AppPalette),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(option, color = ZiroTextPrimary, fontSize = 14.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingChoice = null }) {
                    Text(Lang.t("Close"), color = ZiroTextPrimary)
                }
            },
        )
    }

    editingText?.let { setting ->
        AlertDialog(
            onDismissRequest = { editingText = null },
            containerColor = ZiroSurface,
            titleContentColor = ZiroTextPrimary,
            title = { Text(setting.label) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = textDraft,
                    onValueChange = { textDraft = it },
                    singleLine = setting.type != "secret",
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val saved: Any = if (setting.type == "number") {
                            textDraft.toDoubleOrNull() ?: 0
                        } else {
                            textDraft
                        }
                        settingsStore.setValue(rawId, setting, saved)
                        OrpheonRuntime.fireSettingChanged(providerId, setting.key)
                        refreshTick++
                        editingText = null
                    },
                ) {
                    Text(Lang.t("Save"), color = AppPalette, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingText = null }) {
                    Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                }
            },
        )
    }
}

private enum class PrimaryAction { Get, SignIn, TurnOn, Update }

private fun primaryActionFor(listing: ExtensionListing): PrimaryAction? = when {
    listing.phase is ExtensionPhase.Broken -> null
    listing.phase is ExtensionPhase.NotInstalled && listing.phase.available -> PrimaryAction.Get
    listing.phase is ExtensionPhase.NotInstalled -> null
    !listing.enabled -> PrimaryAction.TurnOn
    listing.account is ExtensionAccount.SignedOut -> PrimaryAction.SignIn
    listing.phase is ExtensionPhase.UpdateAvailable -> PrimaryAction.Update
    else -> null
}

private fun featureIconRes(feature: ExtensionFeature): Int = when (feature) {
    ExtensionFeature.Play -> R.drawable.play_svgrepo_com
    ExtensionFeature.Download -> R.drawable.ic_download
    ExtensionFeature.Lyrics -> R.drawable.ic_view_list
    ExtensionFeature.Devices -> R.drawable.ic_devices
    ExtensionFeature.Look -> R.drawable.ic_view_list
    ExtensionFeature.Blocks -> R.drawable.ic_view_list
}

private fun featureSentence(feature: ExtensionFeature): String = when (feature) {
    ExtensionFeature.Play -> Lang.t("Plays songs when Spotify can't")
    ExtensionFeature.Download -> Lang.t("Saves songs to your music folder")
    ExtensionFeature.Lyrics -> Lang.t("Shows synced lyrics")
    ExtensionFeature.Devices -> Lang.t("Connects to other playback devices")
    ExtensionFeature.Look -> Lang.t("Customizes colours, tabs, text scale, and Home layout")
    ExtensionFeature.Blocks -> Lang.t("Adds cards, menu actions, and track credits")
}

private fun isDestructiveAction(item: SettingItem): Boolean {
    val text = "${item.key} ${item.title}".lowercase()
    return "clear" in text || "reset" in text || "delete" in text || "remove" in text
}

private fun launchActivity(context: Context, packageName: String, action: String) {
    try {
        context.startActivity(Intent(action).setPackage(packageName))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, Lang.t("This plugin's screen is not available."), Toast.LENGTH_SHORT).show()
    }
}


/**
 * Horizontal facts under the header, like a store listing: what it adds, size,
 * account, how it runs and version, separated by thin rules.
 */
@Composable
private fun StoreInfoStrip(listing: ExtensionListing) {
    val facts = buildList {
        add(Lang.t("Adds") to listing.features.size.toString())
        formatExtensionSize(listing.sizeBytes)?.let { add(Lang.t("Size") to it) }
        add(
            Lang.t("Account") to when {
                listing.hostAccounts.isNotEmpty() -> Lang.t("Spotify")
                listing.account is com.music.spotui.extensions.ExtensionAccount.NotNeeded -> Lang.t("None")
                listing.account is com.music.spotui.extensions.ExtensionAccount.SignedIn -> Lang.t("Signed in")
                else -> Lang.t("Needed")
            },
        )
        add(
            Lang.t("Runs") to when (listing.kind) {
                com.music.spotui.extensions.ExtensionKind.Sandboxed -> Lang.t("Sandboxed")
                com.music.spotui.extensions.ExtensionKind.Apk -> Lang.t("App")
                com.music.spotui.extensions.ExtensionKind.Dangerous -> Lang.t("In app")
            },
        )
        (listing.latestVersion ?: listing.version)?.takeIf { it.isNotBlank() }?.let { add(Lang.t("Version") to it) }
    }
    Column {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(com.music.spotui.ui.theme.ZiroOutline))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
        ) {
            facts.forEachIndexed { index, fact ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = fact.first.uppercase(),
                        color = ZiroTextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = fact.second,
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                if (index < facts.lastIndex) {
                    Box(
                        Modifier
                            .width(0.5.dp)
                            .height(34.dp)
                            .align(Alignment.CenterVertically)
                            .background(com.music.spotui.ui.theme.ZiroOutline),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(com.music.spotui.ui.theme.ZiroOutline))
    }
}
