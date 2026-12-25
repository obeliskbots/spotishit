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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonWelcome
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AttentionDotColor
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Background as ZiroBackground
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary
import com.music.spotui.ui.plugins.PluginDetailInfo
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage

/**
 * The head of the page, laid out like a store listing: back button, icon beside the name and publisher,
 * badges and one full-width action, over a soft wash of the extension's colour.
 */
@Composable
internal fun ExtensionHero(
    listing: ExtensionListing,
    developerMode: Boolean,
    issue: ExtensionIssues.Issue?,
    primary: PrimaryAction?,
    texts: ExtensionPageTexts,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
) {
    val tint = listing.brandColor?.let { Color(it.toInt()) } ?: AppPalette
    Column(
        modifier = Modifier
            .acrossPage()
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(tint.copy(alpha = 0.26f), ZiroBackground),
                ),
            )
            .statusBarsPadding()
            .insidePage()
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
                    .quietClick(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = Lang.t("Back") },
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
                    developerMode = developerMode,
                )
            }
            if (listing.kind == ExtensionKind.Sandboxed) {
                StoreTag(Lang.t("Sandboxed"), StoreGlyph.Shield)
            }
        }
        if (texts.translatedAny) {
            Text(
                text = Lang.t(if (texts.original.value) "Original text · Translate" else "Translated by " + ExtensionTexts.SERVICE + " · Show original"),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .padding(top = 10.dp)
                    .quietClick(role = Role.Button) { texts.original.value = !texts.original.value },
            )
        }
        Spacer(Modifier.height(16.dp))
        HeroAction(listing, issue, primary, onPrimary)
    }
}

/** What the listener can do first with the extension, or how it stands when there is nothing to do. */
@Composable
private fun HeroAction(listing: ExtensionListing, issue: ExtensionIssues.Issue?, primary: PrimaryAction?, onPrimary: () -> Unit) {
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
        primary != null ->
            StorePill(
                text = when (primary) {
                    PrimaryAction.Get -> Lang.t("Install")
                    PrimaryAction.SignIn -> Lang.t("Sign in")
                    PrimaryAction.TurnOn -> Lang.t("Turn on")
                    PrimaryAction.Update -> Lang.t("Update")
                },
                primary = true,
                large = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onPrimary,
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
                if (!listing.needsAction) {
                    StoreIcon(StoreGlyph.Check, extensionStatusColor(listing), size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                }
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

@Composable
internal fun BrowserCheckSection(onRun: () -> Unit) {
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
                ExtensionGhostButton(Lang.t("Run check"), onClick = onRun)
            }
        }
    }
}

/** The steps before an installation, so the listener sees what is needed. */
@Composable
internal fun SetupSection(setup: ExtensionSetup, onOpenAddress: (String) -> Unit) {
    DetailCardSection(Lang.t("Setup")) {
        Column(Modifier.fillMaxWidth()) {
            Text(xt(Lang.t(setup.summary)), color = ZiroTextPrimary, fontSize = 14.sp)
            NumberedSteps(setup.steps, fontSize = 14.sp, numberWidth = 22.dp, topPadding = 8.dp)
            setup.url?.let { url ->
                Spacer(Modifier.height(12.dp))
                ExtensionGhostButton(xt(Lang.t(setup.urlLabel ?: "Open page")), onClick = { onOpenAddress(url) })
            }
        }
    }
}

@Composable
internal fun AccountSection(account: ExtensionAccount, onSignIn: () -> Unit, onSignOut: () -> Unit) {
    DetailCardSection(Lang.t("Account")) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val accountLabel = when (account) {
                is ExtensionAccount.SignedIn -> account.displayName?.takeIf { it.isNotBlank() }
                    ?.let { Lang.format("Signed in as {}", it) } ?: Lang.t("Signed in")
                ExtensionAccount.SignedOut -> Lang.t("Not signed in")
                ExtensionAccount.NotNeeded -> ""
            }
            Text(accountLabel, color = ZiroTextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (account is ExtensionAccount.SignedIn) {
                ExtensionGhostButton(Lang.t("Sign out"), onClick = onSignOut)
            } else {
                ExtensionGhostButton(Lang.t("Sign in"), onClick = onSignIn)
            }
        }
    }
}

/** What the extension does and where it comes from. */
@Composable
internal fun AboutSection(listing: ExtensionListing) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        ExtensionSectionHeading(Lang.t("Details"), Modifier.padding(top = 20.dp, bottom = 10.dp))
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

@Composable
internal fun PrivacySection(listing: ExtensionListing, onOpenDangerousMode: (String) -> Unit) {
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

/** Leads to the extension's debug console and counts what it did. */
@Composable
internal fun DebugSection(extensionId: String, onOpen: () -> Unit) {
    val changes by ExtensionDebug.changes.collectAsState()
    val stats = remember(changes, extensionId) { ExtensionDebug.stats(extensionId) }
    DetailCardSection(
        heading = Lang.t("Debug"),
        cardModifier = Modifier.quietClick(role = Role.Button) { onOpen() },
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

/** The facts for somebody who looks closer, folded away until [open]. */
@Composable
internal fun TechnicalSection(listing: ExtensionListing, detail: PluginDetailInfo?, open: MutableState<Boolean>) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(18.dp))
        ExtensionDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .quietClick(role = Role.Button) { open.value = !open.value }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(Lang.t("Technical details"), color = ZiroTextSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Chevron(if (open.value) ChevronDirection.Up else ChevronDirection.Down, ZiroTextSecondary, size = 14.dp)
        }
        AnimatedVisibility(visible = open.value) {
            ExtensionCard {
                TechnicalFact(Lang.t("Publisher"), listing.publisherName)
                if (!listing.origin.isNullOrBlank()) TechnicalFact(Lang.t("Origin"), listing.origin)
                TechnicalFact(Lang.t("ID"), listing.id)
                TechnicalFact(Lang.t("Version"), listing.version ?: Lang.t("Not available"))
                TechnicalFact(Lang.t("API version"), detail?.apiVersion?.toString() ?: "1")
                TechnicalFact(Lang.t("Signer SHA-256"), detail?.signingFingerprint?.ifBlank { null } ?: Lang.t("Not available"))
                TechnicalFact(Lang.t("Kind"), listing.kind.name)
            }
        }
    }
}

@Composable
internal fun RemoveRow(onRemove: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .heightIn(min = 48.dp)
            .quietClick(role = Role.Button, onClick = onRemove),
        contentAlignment = Alignment.Center,
    ) {
        Text(Lang.t("Remove extension"), color = ZiroRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun DetailCardSection(
    heading: String,
    cardModifier: Modifier = Modifier,
    cardPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        ExtensionSectionHeading(heading, Modifier.padding(top = 20.dp, bottom = 10.dp))
        ExtensionCard(modifier = cardModifier, padding = cardPadding, content = content)
    }
}

@Composable
internal fun NumberedSteps(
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
private fun TechnicalFact(label: String, value: String) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(label, color = ZiroTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(value, color = ZiroTextPrimary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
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
internal fun OrpheonWelcomeCard(welcome: OrpheonWelcome) {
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
internal fun OrpheonReplacesCard(name: String, replaced: List<String>) {
    var remaining by remember(replaced) { mutableStateOf(replaced) }
    if (remaining.isEmpty()) return
    ExtensionCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            Lang.format("{} takes the place of these extensions:", name),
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
