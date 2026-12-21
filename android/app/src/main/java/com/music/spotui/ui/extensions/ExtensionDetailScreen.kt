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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionIssues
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
import com.music.spotui.ui.components.AttentionDotColor
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.plugins.PluginDetailStateHolder
import com.music.spotui.ui.plugins.PluginSettingsDependencies
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Background as ZiroBackground
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.Surface as ZiroSurface
import com.music.spotui.ui.extensions.StorePalette.Raised as ZiroSurfaceRaised
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary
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
    // Messages this extension writes itself are shown while its page is open (ExtensionAttention).
    DisposableEffect(extensionId) {
        com.music.spotui.extensions.ExtensionAttention.pageOpened(extensionId)
        onDispose { com.music.spotui.extensions.ExtensionAttention.pageClosed(extensionId) }
    }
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

    // The extension's own status row is part of its settings, so they are read again when its
    // reported status changes while the page is open (for example when a browser check that ran
    // out of sight has finished). The first value is skipped because the effect above reads them.
    val statusKey = listing?.let { it.statusText to it.needsAction }
    var lastStatusKey by remember(extensionId) { mutableStateOf(statusKey) }
    LaunchedEffect(statusKey) {
        if (statusKey == lastStatusKey) return@LaunchedEffect
        lastStatusKey = statusKey
        if (listing?.enabled == true && listing.hasSettings) {
            withContext(Dispatchers.IO) { detailHolder?.loadDeclaredSettings(extensionId) }
        }
    }

    // An extension that waits for something the listener does elsewhere (for example approving a
    // sign-in code in a browser) asks for its settings to be read again while this page is open.
    val refreshMs = remember(detailState?.settings) { settingsRefreshMs(detailState?.settings.orEmpty()) }
    LaunchedEffect(refreshMs, extensionId) {
        val wait = refreshMs ?: return@LaunchedEffect
        while (true) {
            com.music.spotui.ui.components.visibleDelay(wait)
            withContext(Dispatchers.IO) { detailHolder?.loadDeclaredSettings(extensionId) }
        }
    }

    var technicalOpen by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmHostAccountInstall by remember { mutableStateOf(false) }
    var pendingDestructiveAction by remember { mutableStateOf<SettingItem?>(null) }
    var activeChoiceSetting by remember { mutableStateOf<SettingItem?>(null) }
    var editingText by remember { mutableStateOf<SettingItem?>(null) }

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
    val quietChecks by ExtensionIssues.quietChecks.collectAsState()
    val issue = remember(listing, quietChecks) { ExtensionIssues.shown(listing, quietChecks) }
    val allSettings = detailState?.settings.orEmpty()
    // The setting the fix card asks for when the extension needs a key: the one its setup names,
    // else the first empty text setting.
    val keySetting = if (issue?.fix == ExtensionIssues.Fix.ADD_KEY) {
        allSettings.firstOrNull { it.type == PluginContract.SettingType.TEXT && it.key == listing.setup?.readyKey }
            ?: allSettings.firstOrNull { it.type == PluginContract.SettingType.TEXT && it.stringValue.isNullOrBlank() }
    } else {
        null
    }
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

    // Texts the extension writes itself are shown in the app language (ExtensionTexts); the
    // listener can switch back to the original wording on this page.
    val translateOn = remember(extensionId) { com.music.spotui.extensions.ExtensionTexts.enabled(context) }
    var showOriginal by rememberSaveable(extensionId) { mutableStateOf(false) }
    val ownTexts = remember(listing, detailState?.settings) { extensionOwnTexts(listing, detailState?.settings.orEmpty()) }
    var translations by remember(extensionId) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(ownTexts, translateOn) {
        if (!translateOn || ownTexts.isEmpty()) return@LaunchedEffect
        val found = withContext(Dispatchers.IO) {
            runCatching { com.music.spotui.extensions.ExtensionTexts.translate(context, ownTexts) }.getOrDefault(emptyMap())
        }
        if (found.isNotEmpty()) translations = translations + found
    }
    val translatedAny = ownTexts.any { com.music.spotui.lyrics.LyricsTranslator.differs(it, translations[it]) }
    val translate: (String) -> String = { text ->
        if (showOriginal) text else translations[text]?.takeIf { com.music.spotui.lyrics.LyricsTranslator.differs(text, it) } ?: text
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalExtensionText provides translate) {
    StoreStatusScrim(ZiroBackground, resetKey = extensionId) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground),
        contentPadding = PaddingValues(
            bottom = bottomChromeInset() + 32.dp +
                androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
    ) {
        // Store listing header: back button, icon beside the name and publisher, badges, the
        // fact strip and one full-width action, over a soft wash of the extension's colour.
        item(key = "hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(heroTint.copy(alpha = 0.26f), ZiroBackground),
                        ),
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.28f))
                            .quietClick(role = Role.Button, onClick = onBack),
                        contentAlignment = Alignment.Center,
                    ) {
                        StoreIcon(StoreGlyph.Back, ZiroTextPrimary, size = 20.dp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ExtensionIcon(
                        id = listing.id,
                        name = listing.name,
                        iconUrl = listing.iconUrl,
                        brandColor = listing.brandColor,
                        size = 76.dp,
                        cornerRadius = 20f,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = listing.name,
                            color = ZiroTextPrimary,
                            fontSize = 24.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                        )
                        Text(
                            text = listing.publisherName,
                            color = AppPalette,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Text(
                            text = listOfNotNull(
                                categoryOf(listing),
                                Lang.t("Reviewed by Obelisk Bots")
                                    .takeIf { listing.publisherKind == ExtensionPublisherKind.Community },
                            ).joinToString(" · "),
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (listing.lossless) LosslessBadge()
                    // The publisher's name is already under the title, so the row names only the
                    // kind of publisher.
                    when (listing.publisherKind) {
                        ExtensionPublisherKind.Official ->
                            StoreTag(Lang.t("Official"), StoreGlyph.Check, ink = StorePalette.Accent)
                        ExtensionPublisherKind.Community -> StoreTag(Lang.t("Community"), null)
                        ExtensionPublisherKind.Unverified -> PublisherBadge(
                            publisherName = "",
                            publisherKind = listing.publisherKind,
                            developerMode = state.developerMode,
                        )
                    }
                    if (listing.kind == ExtensionKind.Sandboxed) {
                        StoreTag(Lang.t("Sandboxed"), StoreGlyph.Shield)
                    }
                }
                if (translatedAny) {
                    Text(
                        text = Lang.t(if (showOriginal) "Original text · Translate" else "Translated by " + com.music.spotui.extensions.ExtensionTexts.SERVICE + " · Show original"),
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .quietClick(role = Role.Button) { showOriginal = !showOriginal },
                    )
                }
                Spacer(Modifier.height(16.dp))
                when {
                    listing.phase is ExtensionPhase.Installing || listing.phase is ExtensionPhase.Updating ->
                        StoreActionButton(
                            listing = listing,
                            onInstall = {},
                            onUpdate = {},
                            onOpen = {},
                            modifier = Modifier.fillMaxWidth(),
                            large = true,
                        )
                    // The fix card below carries the sign-in or update this extension needs.
                    issue != null -> Unit
                    primaryAction != null ->
                        StorePill(
                            text = when (primaryAction) {
                                PrimaryAction.Get -> Lang.t("Install")
                                PrimaryAction.SignIn -> Lang.t("Sign in")
                                PrimaryAction.TurnOn -> Lang.t("Turn on")
                                PrimaryAction.Update -> Lang.t("Update")
                            },
                            primary = true,
                            large = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = runPrimary,
                        )
                    listing.phase is ExtensionPhase.NotInstalled ->
                        StorePill(
                            text = Lang.t("Needs a newer Spotishit"),
                            primary = false,
                            enabled = false,
                            large = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {},
                        )
                    else ->
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            StoreIcon(StoreGlyph.Check, extensionStatusColor(listing), size = 16.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = xt(extensionStatusPhrase(listing)),
                                color = extensionStatusColor(listing),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                }
            }
        }

        // What needs fixing comes first, with the control that fixes it, so nobody has to read
        // the rest of the page to find it.
        if (issue != null) {
            item(key = "fix") {
                ExtensionFixCard(
                    listing = listing,
                    issue = issue,
                    keySetting = keySetting,
                    onSaveKey = { value ->
                        val key = keySetting?.key ?: return@ExtensionFixCard
                        scope.launch(Dispatchers.IO) { detailHolder?.updateString(listing.id, key, value) }
                    },
                    onOpenAddress = { openSettingAddress(context, it) },
                    onSignIn = { store.startSignIn(listing.id) },
                    onUpdate = { scope.launch { store.update(listing.id) } },
                    onRemove = { confirmRemove = true },
                    onOpenDebug = { onOpenDebug(listing.id) },
                )
            }
        }

        if (listing.browserCheck && listing.phase !is ExtensionPhase.NotInstalled && issue?.fix != ExtensionIssues.Fix.RUN_CHECK) {
            item(key = "browser_check") {
                // The check runs by itself when the extension asks for it; the button runs it now.
                // One row in one card, so the section does not leave an empty card around the button.
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp)) {
                    ExtensionCard(padding = 14.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = Lang.t("Browser check"),
                                color = ZiroTextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f).padding(start = 4.dp),
                            )
                            ExtensionGhostButton(Lang.t("Run check"), onClick = { store.startSignIn(listing.id) })
                        }
                    }
                }
            }
        }

        // The colour of this extension's name in Now Playing's quality badge, for extensions that play.
        if (listing.phase !is ExtensionPhase.NotInstalled && ExtensionFeature.Play in listing.features) {
            item(key = "source_color") {
                SourceColorCard(listing, Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp))
            }
        }

        // Pre-install setup steps so the listener sees requirements before installing.
        listing.setup?.takeIf { listing.phase is ExtensionPhase.NotInstalled }?.let { setup ->
            item(key = "setup") {
                DetailCardSection(Lang.t("Setup")) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(xt(Lang.t(setup.summary)), color = ZiroTextPrimary, fontSize = 14.sp)
                        NumberedSteps(setup.steps, fontSize = 14.sp, numberWidth = 22.dp, topPadding = 8.dp)
                        setup.url?.let { url ->
                            Spacer(Modifier.height(12.dp))
                            ExtensionGhostButton(Lang.t(setup.urlLabel ?: "Open page"), onClick = { openSettingAddress(context, url) })
                        }
                    }
                }
            }
        }

        if (listing.account !is ExtensionAccount.NotNeeded && listing.phase !is ExtensionPhase.NotInstalled) {
            item(key = "account") {
                DetailCardSection(Lang.t("Account")) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val accountLabel = when (val acc = listing.account) {
                            is ExtensionAccount.SignedIn -> acc.displayName?.takeIf { it.isNotBlank() }
                                ?.let { langFormat("Signed in as {}", it) } ?: Lang.t("Signed in")
                            ExtensionAccount.SignedOut -> Lang.t("Not signed in")
                            ExtensionAccount.NotNeeded -> ""
                        }
                        Text(accountLabel, color = ZiroTextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        if (listing.account is ExtensionAccount.SignedIn) {
                            ExtensionGhostButton(Lang.t("Sign out"), onClick = { scope.launch { store.signOut(listing.id) } })
                        } else {
                            ExtensionGhostButton(Lang.t("Sign in"), onClick = { store.startSignIn(listing.id) })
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
        val welcome = orpheonPkg?.manifest?.welcome
        if (orpheonPkg != null && welcome != null) {
            item(key = "orpheon_welcome") { OrpheonWelcomeCard(welcome) }
        }
        val replaced = orpheonPkg?.manifest?.replaces.orEmpty()
            .filter { OrpheonRuntime.packageForId(it) != null && OrpheonRuntime.isEnabled(it) }
        if (orpheonPkg != null && replaced.isNotEmpty() && OrpheonRuntime.isEnabled(listing.id)) {
            item(key = "orpheon_replaces") { OrpheonReplacesCard(orpheonPkg.manifest.name, replaced) }
        }
        if (orpheonPkg != null && orpheonPkg.manifest.hasAction("webview.page") && OrpheonRuntime.isEnabled(listing.id)) {
            item(key = "orpheon_page") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    ExtensionGhostButton(
                        text = Lang.t("Open its page"),
                        onClick = { com.music.spotui.orpheon.OrpheonPages.open(context, listing.id) },
                    )
                }
            }
        }
        if (orpheonPkg != null && orpheonPkg.manifest.settings.isNotEmpty()) {
            item(key = "orpheon_settings") {
                OrpheonSettingsSection(listing.id, orpheonPkg.manifest.name, orpheonPkg.manifest.settings)
            }
        }

        val settings = allSettings.filter { item ->
            item !== keySetting &&
                !(issue != null && item.type == PluginContract.SettingType.STATUS_BADGE &&
                    item.badgeLevel >= PluginContract.BadgeLevel.WARN)
        }
        val settingsGroups = groupSettingsIntoCards(settings, defaultHeading = Lang.t("Settings"))
        if (listing.hasSettings && settingsGroups.isNotEmpty()) {
            settingsGroups.forEachIndexed { groupIndex, group ->
                item(key = "settings_group_${groupIndex}_${group.heading}") {
                    DetailCardSection(group.heading, cardPadding = 14.dp) {
                        group.items.forEachIndexed { index, setting ->
                            if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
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
                                    val address = settingOpenUrl(item)
                                    when {
                                        address != null -> openSettingAddress(context, address)
                                        isDestructiveAction(item) -> pendingDestructiveAction = item
                                        else -> scope.launch(Dispatchers.IO) { detailHolder?.invokeAction(listing.id, item.key) }
                                    }
                                },
                                onLaunchSettings = {
                                    val info = detailState?.detail
                                    if (info?.settingsActivityAction != null) {
                                        launchActivity(context, info.packageName, info.settingsActivityAction)
                                    }
                                },
                                onLaunchAuth = { store.startSignIn(listing.id) },
                                onEditText = { editingText = it },
                            )
                        }
                    }
                }
            }
        }

        // What the extension does and where it comes from, after actionable controls.
        item(key = "about") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ExtensionSectionHeading(Lang.t("About"), Modifier.padding(top = 20.dp, bottom = 10.dp))
                val about = listing.description.ifBlank { listing.tagline }
                if (about.isNotBlank()) {
                    Text(xt(about), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
                }
                val capabilities = remember(listing) { extensionCapabilities(listing) }
                if (capabilities.isNotEmpty()) {
                    Text(
                        text = Lang.t("What it does"),
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    capabilities.forEach { ExtensionCapabilityRow(it) }
                }
                Spacer(Modifier.height(16.dp))
                StoreInfoStrip(listing)
                if (!listing.origin.isNullOrBlank()) {
                    Text(
                        text = "${Lang.t("Origin")} · ${listing.origin}",
                        color = ZiroTextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }

        item(key = "privacy") {
            DetailCardSection(Lang.t("Privacy")) {
                val privacy = remember(listing.sites) { privacySites(listing.sites) }
                Text(
                    text = when {
                        listing.kind == ExtensionKind.Apk -> Lang.t("Installed as a separate app.")
                        listing.kind == ExtensionKind.Dangerous ->
                            Lang.t("Runs in Spotishit's process and can access app data and network directly.")
                        privacy.anyHost && privacy.sites.isEmpty() -> Lang.t("It can contact any website.")
                        privacy.anyHost -> Lang.t("It can contact any website. It names these:")
                        privacy.sites.isEmpty() -> Lang.t("It doesn't contact any website.")
                        else -> Lang.t("It can contact only these websites:")
                    },
                    color = if (privacy.anyHost) AttentionDotColor else ZiroTextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                privacy.sites.forEach { site ->
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(ZiroTextSecondary))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(site.domain, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
                            site.detail?.let { Text(Lang.t(it), color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 16.sp) }
                        }
                    }
                }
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

        if (listing.phase !is ExtensionPhase.NotInstalled) {
            item(key = "debug_console") {
                val changes by com.music.spotui.plugin.host.debug.ExtensionDebug.changes.collectAsState()
                val stats = remember(changes, listing.id) {
                    com.music.spotui.plugin.host.debug.ExtensionDebug.stats(listing.id)
                }
                DetailCardSection(
                    heading = Lang.t("Debug"),
                    cardModifier = Modifier.quietClick(role = Role.Button) { onOpenDebug(listing.id) },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(Lang.t("Debug console"), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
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
                                Text(error, color = ZiroRed, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Chevron(ChevronDirection.Right, ZiroTextSecondary, size = 14.dp)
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
                    Text(Lang.t("Technical details"), color = ZiroTextSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Chevron(if (technicalOpen) ChevronDirection.Up else ChevronDirection.Down, ZiroTextSecondary, size = 14.dp)
                }
                AnimatedVisibility(visible = technicalOpen) {
                    ExtensionCard {
                        TechnicalFact(Lang.t("Publisher"), listing.publisherName)
                        if (!listing.origin.isNullOrBlank()) TechnicalFact(Lang.t("Origin"), listing.origin)
                        TechnicalFact(Lang.t("ID"), listing.id)
                        TechnicalFact(Lang.t("Version"), listing.version ?: Lang.t("Not available"))
                        TechnicalFact(Lang.t("API version"), detailState?.detail?.apiVersion?.toString() ?: "1")
                        TechnicalFact(Lang.t("Signer SHA-256"), detailState?.detail?.signingFingerprint?.ifBlank { null } ?: Lang.t("Not available"))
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
                    Text(Lang.t("Remove extension"), color = ZiroRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    }
    }

    if (confirmRemove) {
        DetailConfirmDialog(
            title = langFormat("Remove {}?", listing.name),
            body = Lang.t("This deletes its settings, sign-in and cached data."),
            confirmLabel = Lang.t("Remove"),
            confirmColor = ZiroRed,
            onConfirm = {
                confirmRemove = false
                scope.launch {
                    store.uninstall(listing.id)
                    onBack()
                }
            },
            onDismiss = { confirmRemove = false },
        )
    }

    pendingDestructiveAction?.let { actionItem ->
        DetailConfirmDialog(
            title = actionItem.title,
            body = actionItem.summary ?: Lang.t("This cannot be undone."),
            confirmLabel = Lang.t("Continue"),
            confirmColor = ZiroRed,
            onConfirm = {
                pendingDestructiveAction = null
                scope.launch(Dispatchers.IO) { detailHolder?.invokeAction(listing.id, actionItem.key) }
            },
            onDismiss = { pendingDestructiveAction = null },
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

    editingText?.let { textItem ->
        TextSettingDialog(
            setting = textItem,
            onSave = { value ->
                editingText = null
                scope.launch(Dispatchers.IO) { detailHolder?.updateString(listing.id, textItem.key, value) }
            },
            onDismiss = { editingText = null },
        )
    }

    if (confirmHostAccountInstall) {
        DetailConfirmDialog(
            title = Lang.t("Allow Spotify account access?"),
            body = langFormat(
                "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Advanced, giving extensions that declare it read-only access to your active Spotify session without another login.",
                listing.name,
            ),
            confirmLabel = Lang.t("Install"),
            confirmColor = AppPalette,
            onConfirm = {
                confirmHostAccountInstall = false
                scope.launch {
                    store.setAllowHostAccounts(true)
                    store.install(listing.id)
                }
            },
            onDismiss = { confirmHostAccountInstall = false },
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

/** The shortest refresh interval any setting asks for, at least one second, or null when none does. */
private fun settingsRefreshMs(settings: List<SettingItem>): Long? =
    settings.mapNotNull { item ->
        @Suppress("DEPRECATION")
        (item.extras.get(PluginContract.SettingExtra.REFRESH_MS) as? Number)?.toLong()?.takeIf { it > 0 }
    }.minOrNull()?.coerceAtLeast(1_000L)

/** The `https` address an action item asks the host to open, if it names one. */
private fun settingOpenUrl(item: SettingItem): String? {
    if (item.type != PluginContract.SettingType.ACTION) return null
    val raw = item.extras.getString(PluginContract.SettingExtra.OPEN_URL)?.trim().orEmpty()
    val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull() ?: return null
    return raw.takeIf { uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() }
}

/** Opens an address an extension's setting names in the listener's browser. */
private fun openSettingAddress(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(address))
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        com.music.spotui.update.AppNotice.show(context, Lang.t("No browser is available to open this address"))
    }
}

@Composable
private fun DetailCardSection(
    heading: String,
    cardModifier: Modifier = Modifier,
    cardPadding: Dp = 16.dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        ExtensionSectionHeading(heading, Modifier.padding(top = 20.dp, bottom = 10.dp))
        ExtensionCard(modifier = cardModifier, padding = cardPadding, content = content)
    }
}

@Composable
private fun DetailConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    confirmColor: Color,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        titleContentColor = ZiroTextPrimary,
        textContentColor = ZiroTextSecondary,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = confirmColor, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
        },
    )
}

@Composable
private fun NumberedSteps(
    steps: List<String>,
    fontSize: TextUnit,
    numberWidth: Dp,
    topPadding: Dp,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    steps.forEachIndexed { index, step ->
        // The number and the step share a line height, so both sit on the same first line.
        Row(Modifier.padding(top = topPadding)) {
            Text("${index + 1}.", color = ZiroTextSecondary, fontSize = fontSize, lineHeight = lineHeight, modifier = Modifier.width(numberWidth))
            Text(xt(Lang.t(step)), color = ZiroTextSecondary, fontSize = fontSize, lineHeight = lineHeight, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun settingFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = ZiroTextPrimary,
    unfocusedTextColor = ZiroTextPrimary,
    focusedBorderColor = AppPalette,
    unfocusedBorderColor = ZiroTextSecondary.copy(alpha = 0.5f),
    focusedLabelColor = AppPalette,
    unfocusedLabelColor = ZiroTextSecondary,
    cursorColor = AppPalette,
)

@Composable
private fun SettingRow(
    title: String,
    summary: String? = null,
    titleColor: Color = ZiroTextPrimary,
    titleWeight: FontWeight = FontWeight.Medium,
    verticalPadding: Dp = 8.dp,
    summaryTopPadding: Dp = 3.dp,
    endPadding: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    role: Role? = null,
    extraBody: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val clickMod = if (onClick != null) Modifier.quietClick(enabled = enabled, role = role, onClick = onClick) else Modifier
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(clickMod)
            .padding(vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = endPadding)) {
            Text(title, color = titleColor, fontSize = 14.sp, fontWeight = titleWeight, lineHeight = 20.sp)
            summary?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = summaryTopPadding))
            }
            extraBody?.invoke()
        }
        trailing?.invoke()
    }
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
    onEditText: (SettingItem) -> Unit = {},
) {
    val largeFont = LocalConfiguration.current.fontScale >= 1.25f
    val summaryText = setting.summary?.takeIf { it.isNotBlank() }?.let { xt(it) }
    when (setting.type) {
        PluginContract.SettingType.GROUP -> Text(
            text = xt(setting.title),
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )

        PluginContract.SettingType.TEXT -> {
            val shown = shownTextValue(setting)
            SettingRow(
                title = xt(setting.title),
                onClick = { onEditText(setting) },
                enabled = setting.enabled,
                role = Role.Button,
                extraBody = {
                    Text(
                        text = shown ?: Lang.t("Not set · tap to add"),
                        color = if (shown == null) extensionWarningColor() else AppPalette,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                },
                trailing = {
                    Text(Lang.t(if (shown == null) "Add" else "Edit"), color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                },
            )
        }

        PluginContract.SettingType.HINT -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            if (setting.title.isNotBlank()) {
                Text(xt(setting.title), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            }
            (setting.stringValue ?: setting.summary)?.takeIf { it.isNotBlank() }?.let { text ->
                Text(
                    text = xt(text),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = if (setting.title.isNotBlank()) 3.dp else 0.dp),
                )
            }
        }

        PluginContract.SettingType.TOGGLE -> SettingRow(
            title = xt(setting.title),
            summary = summaryText,
            trailing = {
                ExtensionSwitch(
                    checked = setting.boolValue,
                    onCheckedChange = { onBool(setting.key, it) },
                    enabled = setting.enabled,
                )
            },
        )

        PluginContract.SettingType.CHOICE -> {
            val selectedLabel = setting.choiceValues.indexOf(setting.stringValue)
                .takeIf { it >= 0 }
                ?.let { setting.choiceLabels.getOrNull(it) ?: setting.stringValue }
                ?: setting.stringValue.orEmpty()
            val stackChoiceValue = largeFont || selectedLabel.length > 18
            SettingRow(
                title = xt(setting.title),
                summary = summaryText,
                onClick = { onOpenChoices(setting) },
                enabled = setting.enabled,
                extraBody = if (stackChoiceValue && selectedLabel.isNotBlank()) {
                    {
                        Text(selectedLabel, color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    }
                } else {
                    null
                },
                trailing = {
                    if (!stackChoiceValue && selectedLabel.isNotBlank()) {
                        Text(
                            text = selectedLabel,
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.End,
                            modifier = Modifier.widthIn(max = 140.dp).padding(end = 6.dp),
                        )
                    }
                    Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp)
                },
            )
        }

        PluginContract.SettingType.SLIDER -> {
            var sliderValue by remember(setting.key, setting.intValue) { mutableFloatStateOf(setting.intValue.toFloat()) }
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = xt(setting.title),
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Text(sliderValue.toInt().toString(), color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                summaryText?.let {
                    Text(it, color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp))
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
            SettingRow(
                title = xt(setting.title),
                summary = summaryText,
                titleColor = if (destructive) ZiroRed else ZiroTextPrimary,
                titleWeight = if (destructive) FontWeight.SemiBold else FontWeight.Medium,
                endPadding = 0.dp,
                onClick = { onAction(setting) },
                enabled = setting.enabled,
            )
        }

        PluginContract.SettingType.STATUS_BADGE -> {
            val badge = setting.stringValue?.takeIf { it.isNotBlank() }
            val summary = setting.summary?.takeIf { it.isNotBlank() && it != badge }?.let { xt(it) }
            val inlineBadge = badge != null && !largeFont && badge.length <= 18
            SettingRow(
                title = xt(setting.title),
                summary = summary,
                endPadding = if (inlineBadge) 12.dp else 0.dp,
                extraBody = if (!inlineBadge && badge != null) {
                    {
                        Text(badge, color = AppPalette, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                } else {
                    null
                },
                trailing = if (inlineBadge) {
                    {
                        Box(
                            Modifier
                                .widthIn(max = 140.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ZiroSurfaceRaised)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(badge, color = ZiroTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
                        }
                    }
                } else {
                    null
                },
            )
        }

        PluginContract.SettingType.LAUNCH_SETTINGS, PluginContract.SettingType.LAUNCH_AUTH -> SettingRow(
            title = xt(setting.title),
            summary = summaryText,
            onClick = if (setting.type == PluginContract.SettingType.LAUNCH_SETTINGS) onLaunchSettings else onLaunchAuth,
            trailing = { Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp) },
        )
    }
}

/** Shows an extension's own text in the app language on its page ([ExtensionTexts]). */
internal val LocalExtensionText = androidx.compose.runtime.staticCompositionLocalOf<(String) -> String> { { it } }

/** [text] as the current extension page shows it: translated, or the original when asked for. */
@Composable
internal fun xt(text: String): String = LocalExtensionText.current(text)

/** The texts an extension writes itself, which its page offers to translate. */
internal fun extensionOwnTexts(listing: ExtensionListing, settings: List<SettingItem>): List<String> {
    val out = LinkedHashSet<String>()
    out += listing.description
    out += listing.tagline
    listing.statusText?.let { out += it }
    listing.setup?.let { setup ->
        out += setup.summary
        out += setup.steps
    }
    for (item in settings) {
        out += item.title
        item.summary?.let { out += it }
        if (item.type == PluginContract.SettingType.HINT || item.type == PluginContract.SettingType.STATUS_BADGE) {
            item.stringValue?.let { out += it }
        }
        out += item.choiceLabels
    }
    if (listing.id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
        OrpheonRuntime.packageForId(listing.id)?.manifest?.let { manifest ->
            manifest.welcome?.let { welcome ->
                out += welcome.message
                out += welcome.steps
            }
            for (setting in manifest.settings) {
                out += setting.label
                out += setting.description
            }
        }
    }
    return out.filter { com.music.spotui.extensions.ExtensionTexts.worthSending(it) }
}

/** True when [item] holds a key, token, session or password, whose value is not shown in full. */
internal fun looksSecret(item: SettingItem): Boolean =
    SECRET_WORDS.any { item.key.contains(it, ignoreCase = true) || item.title.contains(it, ignoreCase = true) }

private val SECRET_WORDS = listOf("key", "token", "session", "password", "secret", "cookie", "bearer")

/** What a text setting's row shows: null when empty, the last four characters of a secret, else the value. */
internal fun shownTextValue(item: SettingItem): String? {
    val value = item.stringValue?.trim().orEmpty()
    if (value.isEmpty()) return null
    return if (looksSecret(item)) "${Lang.t("Saved")} · ••••${value.takeLast(4)}" else value
}

/**
 * The card at the top of an extension's page while it needs the listener ([ExtensionIssues]): the
 * problem in one line, the setup steps if any, and the control that resolves it. For a missing key
 * the key field itself is in the card, with Paste and Save.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ExtensionFixCard(
    listing: ExtensionListing,
    issue: ExtensionIssues.Issue,
    keySetting: SettingItem?,
    onSaveKey: (String) -> Unit,
    onOpenAddress: (String) -> Unit,
    onSignIn: () -> Unit,
    onUpdate: () -> Unit,
    onRemove: () -> Unit,
    onOpenDebug: () -> Unit,
) {
    val setup = listing.setup?.takeIf { listing.setupNeeded }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var draft by rememberSaveable(listing.id) { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        StoreGlassCard(extensionWarningColor()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.music.spotui.ui.components.AttentionDot(size = 9.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    text = Lang.t("Needs your attention"),
                    color = extensionWarningColor(),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = xt(Lang.t(setup?.summary ?: issue.problem)),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp),
            )
            setup?.steps?.let { NumberedSteps(it, fontSize = 13.sp, numberWidth = 20.dp, topPadding = 6.dp, lineHeight = 18.sp) }
            if (issue.fix == ExtensionIssues.Fix.ADD_KEY && keySetting != null) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    placeholder = { Text(Lang.t("Paste your key here"), color = ZiroTextSecondary) },
                    label = { Text(keySetting.title) },
                    colors = settingFieldColors(),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                )
            }
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 14.dp),
            ) {
                when (issue.fix) {
                    ExtensionIssues.Fix.ADD_KEY -> if (keySetting != null) {
                        if (draft.isBlank()) {
                            StorePill(Lang.t("Paste key"), primary = true) {
                                draft = clipboard.getText()?.text?.trim().orEmpty()
                            }
                        } else {
                            StorePill(Lang.t("Save key"), primary = true) {
                                onSaveKey(draft.trim())
                                draft = ""
                            }
                        }
                    }
                    ExtensionIssues.Fix.SIGN_IN -> StorePill(Lang.t("Sign in"), primary = true, onClick = onSignIn)
                    ExtensionIssues.Fix.RUN_CHECK -> StorePill(Lang.t("Run check"), primary = true, onClick = onSignIn)
                    ExtensionIssues.Fix.SET_UP -> Unit
                    ExtensionIssues.Fix.OPEN -> if (listing.phase !is ExtensionPhase.Broken) {
                        StorePill(Lang.t("Debug console"), primary = false, onClick = onOpenDebug)
                    }
                }
                setup?.url?.let { url ->
                    StorePill(Lang.t(setup.urlLabel ?: "Open page"), primary = false) { onOpenAddress(url) }
                }
                if (listing.phase is ExtensionPhase.UpdateAvailable) {
                    StorePill(Lang.t("Update"), primary = issue.fix == ExtensionIssues.Fix.OPEN, onClick = onUpdate)
                }
                if (listing.phase is ExtensionPhase.Broken) {
                    StorePill(Lang.t("Remove"), primary = false, danger = true, onClick = onRemove)
                }
            }
        }
    }
}

/** Edits a text setting: the saved value (empty to clear), with Paste. */
@Composable
private fun TextSettingDialog(
    setting: SettingItem,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var draft by rememberSaveable(setting.key) { mutableStateOf(setting.stringValue.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        titleContentColor = ZiroTextPrimary,
        textContentColor = ZiroTextSecondary,
        title = { Text(setting.title) },
        text = {
            Column {
                setting.summary?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 13.sp, lineHeight = 18.sp)
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    colors = settingFieldColors(),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                Row(Modifier.padding(top = 8.dp)) {
                    TextButton(onClick = { draft = clipboard.getText()?.text?.trim().orEmpty() }) {
                        Text(Lang.t("Paste"), color = AppPalette)
                    }
                    if (draft.isNotEmpty()) {
                        TextButton(onClick = { draft = "" }) { Text(Lang.t("Clear"), color = ZiroTextSecondary) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.trim()) }) {
                Text(Lang.t("Save"), color = AppPalette, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
        },
    )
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
    val settingsStore = OrpheonRuntime.settingsStore() ?: return
    val rawId = providerId.removePrefix(OrpheonRuntime.PROVIDER_PREFIX)
    var refreshTick by remember { mutableStateOf(0) }
    var editingChoice by remember { mutableStateOf<OrpheonSetting?>(null) }
    var editingText by remember { mutableStateOf<OrpheonSetting?>(null) }
    var textDraft by remember { mutableStateOf("") }

    fun saveValue(setting: OrpheonSetting, value: Any) {
        settingsStore.setValue(rawId, setting, value)
        OrpheonRuntime.fireSettingChanged(providerId, setting.key)
        refreshTick++
    }

    DetailCardSection(Lang.t("Settings"), cardPadding = 14.dp) {
        settings.forEachIndexed { index, setting ->
            if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
            val currentValue = remember(refreshTick, setting.key) { settingsStore.valueFor(rawId, setting) }
            val description = setting.description.takeIf { it.isNotBlank() }?.let { xt(it) }
            when (setting.type) {
                "toggle" -> SettingRow(
                    title = xt(setting.label),
                    summary = description,
                    titleWeight = FontWeight.SemiBold,
                    verticalPadding = 6.dp,
                    summaryTopPadding = 2.dp,
                    trailing = {
                        ExtensionSwitch(
                            checked = currentValue as? Boolean ?: false,
                            onCheckedChange = { saveValue(setting, it) },
                        )
                    },
                )
                "choice" -> {
                    val label = currentValue?.toString().orEmpty().ifBlank { setting.options.firstOrNull().orEmpty() }
                    SettingRow(
                        title = xt(setting.label),
                        summary = description,
                        titleWeight = FontWeight.SemiBold,
                        verticalPadding = 6.dp,
                        summaryTopPadding = 2.dp,
                        onClick = { editingChoice = setting },
                        extraBody = {
                            Text(label, color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        },
                        trailing = { Chevron(ChevronDirection.Right, ZiroTextSecondary.copy(alpha = 0.6f), size = 12.dp) },
                    )
                }
                "button" -> SettingRow(
                    title = xt(setting.label),
                    summary = description,
                    titleColor = AppPalette,
                    titleWeight = FontWeight.SemiBold,
                    verticalPadding = 6.dp,
                    summaryTopPadding = 2.dp,
                    onClick = {
                        OrpheonRuntime.fireSetting(providerId, setting.key)
                        com.music.spotui.update.AppNotice.show("$extensionName: ${setting.label}")
                    },
                )
                else -> {
                    val rawText = currentValue?.toString().orEmpty()
                    val display = if (setting.type == "secret" && rawText.isNotBlank()) "••••••" else rawText.ifBlank { Lang.t("Not set") }
                    SettingRow(
                        title = xt(setting.label),
                        summary = description,
                        titleWeight = FontWeight.SemiBold,
                        verticalPadding = 6.dp,
                        summaryTopPadding = 2.dp,
                        onClick = {
                            textDraft = rawText
                            editingText = setting
                        },
                        extraBody = {
                            Text(
                                text = display,
                                color = if (rawText.isBlank()) ZiroTextSecondary else AppPalette,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        },
                        trailing = { Text(Lang.t("Edit"), color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.Bold) },
                    )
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
                        val choose = {
                            saveValue(setting, option)
                            editingChoice = null
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable(onClick = choose).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = option == selected,
                                onClick = choose,
                                colors = RadioButtonDefaults.colors(selectedColor = AppPalette),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(option, color = ZiroTextPrimary, fontSize = 14.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingChoice = null }) { Text(Lang.t("Close"), color = ZiroTextPrimary) }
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
                OutlinedTextField(
                    value = textDraft,
                    onValueChange = { textDraft = it },
                    singleLine = setting.type != "secret",
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        saveValue(setting, if (setting.type == "number") textDraft.toDoubleOrNull() ?: 0 else textDraft)
                        editingText = null
                    },
                ) {
                    Text(Lang.t("Save"), color = AppPalette, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingText = null }) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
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

private fun isDestructiveAction(item: SettingItem): Boolean {
    val text = "${item.key} ${item.title}".lowercase()
    return "clear" in text || "reset" in text || "delete" in text || "remove" in text
}

private fun launchActivity(context: Context, packageName: String, action: String) {
    try {
        context.startActivity(Intent(action).setPackage(packageName))
    } catch (_: ActivityNotFoundException) {
        com.music.spotui.update.AppNotice.error(Lang.t("This plugin's screen is not available."))
    }
}


/**
 * Horizontal facts under the About text, like a store listing: what it adds, size and version,
 * separated by thin rules. How it runs and what accounts it uses are listed under What it does.
 */
@Composable
private fun StoreInfoStrip(listing: ExtensionListing) {
    val facts = buildList {
        add(Lang.t("Adds") to listing.features.size.toString())
        formatExtensionSize(listing.sizeBytes)?.let { add(Lang.t("Size") to it) }
        (listing.latestVersion ?: listing.version)?.takeIf { it.isNotBlank() }?.let { add(Lang.t("Version") to it) }
    }
    Column {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(StorePalette.Outline))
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
                            .background(StorePalette.Outline),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(StorePalette.Outline))
    }
}

/** The extension's own `welcome`: what it does and the steps left to the listener. */
@Composable
private fun OrpheonWelcomeCard(welcome: com.music.spotui.orpheon.OrpheonWelcome) {
    ExtensionCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        ExtensionSectionHeading(Lang.t("Getting started"))
        if (welcome.message.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(xt(welcome.message), color = ZiroTextSecondary, fontSize = 14.sp)
        }
        welcome.steps.forEachIndexed { index, step ->
            Spacer(Modifier.height(6.dp))
            Text("${index + 1}. ${xt(step)}", color = ZiroTextPrimary, fontSize = 14.sp)
        }
    }
}

/**
 * Shown when this extension says it takes the place of others that are still on ([replaced]):
 * one button turns each of them off.
 */
@Composable
private fun OrpheonReplacesCard(name: String, replaced: List<String>) {
    var remaining by remember(replaced) { mutableStateOf(replaced) }
    if (remaining.isEmpty()) return
    ExtensionCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            langFormat("{} takes the place of these extensions:", name),
            color = ZiroTextSecondary,
            fontSize = 14.sp,
        )
        remaining.forEach { id ->
            val other = OrpheonRuntime.packageForId(id)?.manifest?.name ?: id
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(other, color = ZiroTextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                ExtensionGhostButton(
                    text = Lang.t("Turn off"),
                    onClick = {
                        OrpheonRuntime.setEnabled(id, false)
                        remaining = remaining - id
                    },
                )
            }
        }
    }
}
