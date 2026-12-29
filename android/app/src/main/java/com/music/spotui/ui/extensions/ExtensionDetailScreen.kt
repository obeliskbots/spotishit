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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionAttention
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.orpheon.OrpheonPages
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSetting
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Background as ZiroBackground
import com.music.spotui.ui.extensions.StorePalette.Raised as ZiroSurfaceRaised
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.Surface as ZiroSurface
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.plugins.PluginDetailInfo
import com.music.spotui.ui.plugins.PluginDetailState
import com.music.spotui.ui.plugins.PluginDetailStateHolder
import com.music.spotui.ui.window.pagePadding
import kotlinx.coroutines.CoroutineScope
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
        ExtensionAttention.pageOpened(extensionId)
        onDispose { ExtensionAttention.pageClosed(extensionId) }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by store.state.collectAsState()
    val listing = remember(state, extensionId) {
        (state.installed + state.discover + state.advanced).firstOrNull { it.id == extensionId }
    }
    val host = SpotishitPlugins.host
    val holder = remember(host) { host?.let(::PluginDetailStateHolder) }
    val detail = holder?.state?.collectAsState()?.value
    KeepDetailRead(extensionId, listing, holder, detail)
    val technicalOpen = rememberSaveable { mutableStateOf(false) }
    val questions = remember { DetailQuestions() }
    if (listing == null) {
        ExtensionNotAvailable(onBack)
        return
    }

    val quietChecks by ExtensionIssues.quietChecks.collectAsState()
    val issue = remember(listing, quietChecks) { ExtensionIssues.shown(listing, quietChecks) }
    val allSettings = detail?.settings.orEmpty()
    val keySetting = if (issue?.fix == ExtensionIssues.Fix.ADD_KEY) askedKey(listing, allSettings) else null
    val primary = primaryActionFor(listing)
    val actions = remember(context, scope, store, holder, listing.id) { DetailActions(context, scope, store, holder, listing.id) }
    val texts = rememberPageTexts(listing, allSettings)
    val installed = listing.phase !is ExtensionPhase.NotInstalled

    CompositionLocalProvider(LocalExtensionText provides texts.translate) {
        StoreStatusScrim(ZiroBackground, resetKey = extensionId) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ZiroBackground),
                contentPadding = pagePadding(
                    bottom = bottomChromeInset() + 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
            ) {
                item(key = "hero") {
                    ExtensionHero(listing, state.developerMode, issue, primary, texts, onBack) {
                        when (primary) {
                            PrimaryAction.Get -> if (listing.hostAccounts.isNotEmpty() && !state.allowHostAccounts) questions.allowingAccount = true else actions.install()
                            PrimaryAction.SignIn -> actions.signIn()
                            PrimaryAction.TurnOn -> if (listing.statusText == "Needs approval") onOpenApproval(listing.id) else actions.turnOn()
                            PrimaryAction.Update -> actions.update()
                            null -> Unit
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
                            onSaveKey = { value -> keySetting?.let { actions.saveText(it, value) } },
                            onOpenAddress = actions::openAddress,
                            onSignIn = actions::signIn,
                            onUpdate = actions::update,
                            onRemove = { questions.removing = true },
                            onOpenDebug = { onOpenDebug(listing.id) },
                        )
                    }
                }
                if (listing.browserCheck && installed && issue?.fix != ExtensionIssues.Fix.RUN_CHECK) {
                    item(key = "browser_check") { BrowserCheckSection(onRun = actions::signIn) }
                }
                // The colour of this extension's name in Now Playing's quality badge, for extensions that play.
                if (installed && ExtensionFeature.Play in listing.features) {
                    item(key = "source_color") {
                        SourceColorCard(listing, Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp))
                    }
                }
                listing.setup?.takeUnless { installed }?.let { setup ->
                    item(key = "setup") { SetupSection(setup, actions::openAddress) }
                }
                if (listing.account !is ExtensionAccount.NotNeeded && installed) {
                    item(key = "account") { AccountSection(listing.account, onSignIn = actions::signIn, onSignOut = actions::signOut) }
                }
                orpheonSections(listing.id, context)
                if (listing.hasSettings) {
                    val shown = allSettings.filterNot { it === keySetting || issue != null && isWarning(it) }
                    groupSettingsIntoCards(shown, defaultHeading = Lang.t("Settings")).forEachIndexed { index, group ->
                        item(key = "settings_group_${index}_${group.heading}") { SettingsSection(group, detail?.detail, actions, questions) }
                    }
                }
                // What the extension does and where it comes from, after actionable controls.
                item(key = "about") { AboutSection(listing) }
                item(key = "privacy") { PrivacySection(listing, onOpenDangerousMode) }
                if (installed) item(key = "debug_console") { DebugSection(listing.id, onOpen = { onOpenDebug(listing.id) }) }
                item(key = "technical_details") { TechnicalSection(listing, detail?.detail, technicalOpen) }
                if (installed) item(key = "remove") { RemoveRow(onRemove = { questions.removing = true }) }
            }
        }
    }
    DetailDialogs(questions, listing.name, texts.translate, actions, onBack)
}

/** Reads the facts and the settings of the extension, and the settings again when they may have changed. */
@Composable
private fun KeepDetailRead(extensionId: String, listing: ExtensionListing?, holder: PluginDetailStateHolder?, detail: PluginDetailState?) {
    LaunchedEffect(extensionId, listing?.enabled, listing?.hasSettings) {
        if (holder != null && listing != null) {
            withContext(Dispatchers.IO) {
                holder.load(extensionId)
                if (listing.enabled && listing.hasSettings) {
                    holder.loadDeclaredSettings(extensionId)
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
            withContext(Dispatchers.IO) { holder?.loadDeclaredSettings(extensionId) }
        }
    }

    // An extension that waits for something the listener does elsewhere (for example approving a
    // sign-in code in a browser) asks for its settings to be read again while this page is open.
    val refreshMs = remember(detail?.settings) { settingsRefreshMs(detail?.settings.orEmpty()) }
    LaunchedEffect(refreshMs, extensionId) {
        val wait = refreshMs ?: return@LaunchedEffect
        while (true) {
            visibleDelay(wait)
            withContext(Dispatchers.IO) { holder?.loadDeclaredSettings(extensionId) }
        }
    }
}

/** What the listener is asked on the page of an extension: a confirmation, a choice or a text. */
internal class DetailQuestions {
    var removing by mutableStateOf(false)

    /** Whether an extension that reads the listener's account may be installed. */
    var allowingAccount by mutableStateOf(false)

    /** An action of the extension that deletes something. */
    var destructive by mutableStateOf<SettingItem?>(null)
    var choosing by mutableStateOf<SettingItem?>(null)
    var editing by mutableStateOf<SettingItem?>(null)
}

/** What the controls on the page of the extension [id] do. */
internal class DetailActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: ExtensionStore,
    private val holder: PluginDetailStateHolder?,
    private val id: String,
) {
    fun install() {
        scope.launch { store.install(id) }
    }

    /** Lets extensions read the listener's account and installs this one. */
    fun allowAndInstall() {
        scope.launch {
            store.setAllowHostAccounts(true)
            store.install(id)
        }
    }

    fun turnOn() {
        scope.launch { store.setEnabled(id, true) }
    }

    fun update() {
        scope.launch { store.update(id) }
    }

    fun remove(onRemoved: () -> Unit) {
        scope.launch {
            store.uninstall(id)
            onRemoved()
        }
    }

    fun signIn() = store.startSignIn(id)

    fun signOut() {
        scope.launch { store.signOut(id) }
    }

    fun saveSwitch(key: String, value: Boolean) = change { updateBool(id, key, value) }

    fun saveNumber(key: String, value: Int) = change { updateInt(id, key, value) }

    fun saveText(setting: SettingItem, value: String) = change { updateString(id, setting.key, value) }

    fun run(action: SettingItem) = change { invokeAction(id, action.key) }

    fun openAddress(address: String) = openSettingAddress(context, address)

    /** Opens the settings page of an extension that is an app of its own. */
    fun openSettings(info: PluginDetailInfo?) {
        if (info?.settingsActivityAction != null) launchActivity(context, info.packageName, info.settingsActivityAction)
    }

    private fun change(call: suspend PluginDetailStateHolder.() -> Unit) {
        scope.launch(Dispatchers.IO) { holder?.call() }
    }
}

/**
 * How the page shows the texts that the extension writes itself: in the app language (ExtensionTexts),
 * or in their original wording when the listener switched back to it.
 */
internal class ExtensionPageTexts(val original: MutableState<Boolean>, val translatedAny: Boolean, val translate: (String) -> String)

@Composable
private fun rememberPageTexts(listing: ExtensionListing, settings: List<SettingItem>): ExtensionPageTexts {
    val original = rememberSaveable(listing.id) { mutableStateOf(false) }
    val ownTexts = remember(listing, settings) { extensionOwnTexts(listing, settings) }
    val translations = rememberExtensionTranslations(ownTexts, listOf(listing.name))
    val showOriginal = original.value
    return remember(ownTexts, translations, showOriginal) {
        ExtensionPageTexts(original, ownTexts.any(translations::has)) { text -> if (showOriginal) text else translations.of(text) }
    }
}

@Composable
private fun ExtensionNotAvailable(onBack: () -> Unit) {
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
}

/** The setting the fix card asks for when the extension needs a key: the one its setup names, else the first empty text setting. */
private fun askedKey(listing: ExtensionListing, settings: List<SettingItem>): SettingItem? =
    settings.firstOrNull { it.type == PluginContract.SettingType.TEXT && it.key == listing.setup?.readyKey }
        ?: settings.firstOrNull { it.type == PluginContract.SettingType.TEXT && it.stringValue.isNullOrBlank() }

/** Whether [setting] only says what the fix card above it says already. */
private fun isWarning(setting: SettingItem): Boolean =
    setting.type == PluginContract.SettingType.STATUS_BADGE && setting.badgeLevel >= PluginContract.BadgeLevel.WARN

/** What an extension that runs in the app's own script engine adds to its page. */
private fun LazyListScope.orpheonSections(id: String, context: Context) {
    val extension = if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) OrpheonRuntime.packageForId(id) else null
    val manifest = extension?.manifest ?: return
    manifest.welcome?.let { welcome ->
        item(key = "orpheon_welcome") { OrpheonWelcomeCard(welcome) }
    }
    val replaced = manifest.replaces.filter { OrpheonRuntime.packageForId(it) != null && OrpheonRuntime.isEnabled(it) }
    if (replaced.isNotEmpty() && OrpheonRuntime.isEnabled(id)) {
        item(key = "orpheon_replaces") { OrpheonReplacesCard(manifest.name, replaced) }
    }
    if (manifest.hasAction("webview.page") && OrpheonRuntime.isEnabled(id)) {
        item(key = "orpheon_page") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ExtensionGhostButton(text = Lang.t("Open its page"), onClick = { OrpheonPages.open(context, id) })
            }
        }
    }
    if (manifest.settings.isNotEmpty()) {
        item(key = "orpheon_settings") { OrpheonSettingsSection(id, manifest.name, manifest.settings) }
    }
}

/** A card with settings that the extension declares under one heading. */
@Composable
private fun SettingsSection(group: SettingsSectionGroup, info: PluginDetailInfo?, actions: DetailActions, questions: DetailQuestions) {
    DetailCardSection(group.heading, cardPadding = 14.dp) {
        group.items.forEachIndexed { index, setting ->
            if (index > 0) ExtensionDivider(Modifier.padding(vertical = 4.dp))
            ThemedSettingRow(
                setting = setting,
                onBool = actions::saveSwitch,
                onOpenChoices = { questions.choosing = it },
                onInt = actions::saveNumber,
                onAction = { item ->
                    val address = settingOpenUrl(item)
                    when {
                        address != null -> actions.openAddress(address)
                        isDestructiveAction(item) -> questions.destructive = item
                        else -> actions.run(item)
                    }
                },
                onLaunchSettings = { actions.openSettings(info) },
                onLaunchAuth = actions::signIn,
                onEditText = { questions.editing = it },
            )
        }
    }
}

/** The [questions] that are open. [name] is the extension's, and [onRemoved] closes the page. */
@Composable
private fun DetailDialogs(
    questions: DetailQuestions,
    name: String,
    translate: (String) -> String,
    actions: DetailActions,
    onRemoved: () -> Unit,
) {
    if (questions.removing) {
        DetailConfirmDialog(
            title = Lang.format("Remove {}?", name),
            body = Lang.t("This deletes its settings, sign-in and cached data."),
            confirmLabel = Lang.t("Remove"),
            confirmColor = ZiroRed,
            onConfirm = {
                questions.removing = false
                actions.remove(onRemoved)
            },
            onDismiss = { questions.removing = false },
        )
    }
    questions.destructive?.let { action ->
        DetailConfirmDialog(
            title = translate(action.title),
            body = action.summary?.let(translate) ?: Lang.t("This cannot be undone."),
            confirmLabel = Lang.t("Continue"),
            confirmColor = ZiroRed,
            onConfirm = {
                questions.destructive = null
                actions.run(action)
            },
            onDismiss = { questions.destructive = null },
        )
    }
    questions.choosing?.let { setting ->
        ChoiceBottomSheet(
            title = translate(setting.title),
            choices = setting.choiceValues.mapIndexed { index, value -> value to translate(setting.choiceLabels.getOrNull(index) ?: value) },
            chosen = setting.stringValue,
            onSelect = { value ->
                questions.choosing = null
                actions.saveText(setting, value)
            },
            onDismiss = { questions.choosing = null },
        )
    }
    questions.editing?.let { setting ->
        TextSettingDialog(
            setting = setting,
            onSave = { value ->
                questions.editing = null
                actions.saveText(setting, value)
            },
            onDismiss = { questions.editing = null },
        )
    }
    if (questions.allowingAccount) {
        DetailConfirmDialog(
            title = Lang.t("Allow Spotify account access?"),
            body = Lang.format(
                "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Advanced, giving extensions that declare it read-only access to your active Spotify session without another login.",
                name,
            ),
            confirmLabel = Lang.t("Install"),
            confirmColor = AppPalette,
            onConfirm = {
                questions.allowingAccount = false
                actions.allowAndInstall()
            },
            onDismiss = { questions.allowingAccount = false },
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
        com.music.spotui.update.AppNotice.show(context, Lang.t("No browser found"))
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

        PluginContract.SettingType.TOGGLE -> {
            val title = xt(setting.title)
            SettingRow(
                title = title,
                summary = summaryText,
                trailing = {
                    ExtensionSwitch(
                        checked = setting.boolValue,
                        onCheckedChange = { onBool(setting.key, it) },
                        modifier = Modifier.semantics { contentDescription = Lang.name(title) },
                        enabled = setting.enabled,
                    )
                },
            )
        }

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
            val rangeMin = minOf(setting.minInt, setting.maxInt).toFloat()
            val rangeMax = maxOf(setting.minInt, setting.maxInt).toFloat()
            var sliderValue by remember(setting.key, setting.intValue, rangeMin, rangeMax) {
                mutableFloatStateOf(setting.intValue.toFloat().coerceIn(rangeMin, rangeMax))
            }
            val title = xt(setting.title)
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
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
                    value = sliderValue.coerceIn(rangeMin, rangeMax),
                    onValueChange = { sliderValue = it.coerceIn(rangeMin, rangeMax) },
                    onValueChangeFinished = { onInt(setting.key, sliderValue.toInt()) },
                    modifier = Modifier.semantics {
                        contentDescription = Lang.name(title)
                        stateDescription = sliderValue.toInt().toString()
                    },
                    valueRange = rangeMin..rangeMax,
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

/** The texts an extension writes itself, which its page offers to translate. */
internal fun extensionOwnTexts(listing: ExtensionListing, settings: List<SettingItem>): List<String> {
    val out = LinkedHashSet<String>()
    out += listing.description
    out += listing.tagline
    listing.statusText?.let { out += it }
    listing.setup?.let { setup ->
        out += setup.summary
        out += setup.steps
        setup.urlLabel?.let { out += it }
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
                    StorePill(xt(Lang.t(setup.urlLabel ?: "Open page")), primary = false) { onOpenAddress(url) }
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
        title = { Text(xt(setting.title)) },
        text = {
            Column {
                setting.summary?.takeIf { it.isNotBlank() }?.let {
                    Text(xt(it), fontSize = 13.sp, lineHeight = 18.sp)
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

/** A sheet under [title] with one row per choice, each a value and its label; the row of [chosen] is marked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChoiceBottomSheet(
    title: String,
    choices: List<Pair<String, String>>,
    chosen: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        contentColor = ZiroTextPrimary,
        dragHandle = { StoreSheetHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = title,
                color = ZiroTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            choices.forEach { (value, label) ->
                val selected = value == chosen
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
                "toggle" -> {
                    val title = xt(setting.label)
                    SettingRow(
                        title = title,
                        summary = description,
                        titleWeight = FontWeight.SemiBold,
                        verticalPadding = 6.dp,
                        summaryTopPadding = 2.dp,
                        trailing = {
                            ExtensionSwitch(
                                checked = currentValue as? Boolean ?: false,
                                onCheckedChange = { saveValue(setting, it) },
                                modifier = Modifier.semantics { contentDescription = Lang.name(title) },
                            )
                        },
                    )
                }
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
                "button" -> {
                    // A check at the row says for a moment that the extension was asked.
                    var asked by remember(setting.key) { mutableStateOf(0) }
                    var confirmed by remember(setting.key) { mutableStateOf(false) }
                    LaunchedEffect(asked) {
                        if (asked == 0) return@LaunchedEffect
                        confirmed = true
                        kotlinx.coroutines.delay(1_500L)
                        confirmed = false
                    }
                    SettingRow(
                        title = xt(setting.label),
                        summary = description,
                        titleColor = AppPalette,
                        titleWeight = FontWeight.SemiBold,
                        verticalPadding = 6.dp,
                        summaryTopPadding = 2.dp,
                        onClick = {
                            OrpheonRuntime.fireSetting(providerId, setting.key)
                            asked++
                        },
                        trailing = { if (confirmed) StoreIcon(StoreGlyph.Check, AppPalette, size = 16.dp) },
                    )
                }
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
            title = { Text(xt(setting.label)) },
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
                            Text(xt(option), color = ZiroTextPrimary, fontSize = 14.sp)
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
            title = { Text(xt(setting.label)) },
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
                        val number = textDraft.trim().toDoubleOrNull()
                        if (setting.type != "number" || number != null) {
                            saveValue(setting, if (setting.type == "number") number!! else textDraft)
                            editingText = null
                        }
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

/** What the main button of the page does. */
internal enum class PrimaryAction { Get, SignIn, TurnOn, Update }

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
        val intent = Intent(action).setPackage(packageName)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        com.music.spotui.update.AppNotice.error(Lang.t("Couldn't open this page"))
    }
}
