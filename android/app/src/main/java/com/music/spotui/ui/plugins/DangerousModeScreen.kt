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
package com.music.spotui.ui.plugins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.extensions.extensionWarningColor
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary

/**
 * Separate, deliberate consent for in-process plugin execution.
 *
 * The user must type the plugin's name before the grant button becomes available. The screen
 * also exposes the persisted device-wide switch and explains that changes apply on the next
 * app start.
 */
@Composable
fun DangerousModeScreen(
    stateHolder: DangerousModeStateHolder,
    pluginId: String,
    onBack: () -> Unit,
    onOpenApproval: (String) -> Unit,
) {
    val state by stateHolder.state.collectAsState()
    LaunchedEffect(pluginId) { stateHolder.load(pluginId) }

    PluginPage(title = Lang.t("Dangerous Mode"), onBack = onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(PluginPagePadding),
        ) {
            Text(
                text = state.displayName.ifBlank { Lang.t("Plugin") },
                color = Color.White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
            )
            PluginMuted(state.packageName, Modifier.padding(top = 3.dp))

            Spacer(Modifier.height(16.dp))
            PluginCard {
                Text(
                    text = Lang.t("What Dangerous Mode does"),
                    color = extensionWarningColor(),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                PluginBody(
                    Lang.t(
                        "Dangerous Mode runs the plugin inside Spotishit's process. " +
                            "The plugin is not separated by Android's app sandbox at that point.",
                    ),
                    Modifier.padding(top = 9.dp),
                )
                PluginBody(
                    Lang.t(
                        "It can access Spotishit's data and network directly, including " +
                            "the current session and local library information.",
                    ),
                    Modifier.padding(top = 7.dp),
                )
                PluginBody(
                    Lang.t(
                        "Only give this access to plugins from sources you trust. " +
                            "A plugin with this access can read or change anything the app can.",
                    ),
                    Modifier.padding(top = 7.dp),
                )
            }

            if (!state.requested && state.pluginId.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                PluginCard {
                    PluginMuted(Lang.t("This plugin does not request Dangerous Mode."))
                }
            }

            if (!state.available) {
                Spacer(Modifier.height(12.dp))
                PluginCard {
                    PluginBody(Lang.t("Dangerous Mode is not available in this build."))
                    PluginMuted(
                        Lang.t(
                            "Spotishit can still use the plugin in its normal sandbox " +
                                "if the plugin supports it.",
                        ),
                        Modifier.padding(top = 4.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            PluginSectionTitle(Lang.t("Device setting"))
            PluginCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            Lang.t("Allow Dangerous Mode"),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        PluginMuted(
                            Lang.t(
                                "This switch applies to every plugin with Dangerous Mode " +
                                    "consent. It takes effect on the next app start.",
                            ),
                            Modifier.padding(top = 3.dp),
                        )
                    }
                    PluginSwitch(
                        checked = state.globalEnabledForNextStart,
                        onCheckedChange = { stateHolder.setGlobalEnabled(it) },
                        modifier = Modifier.semantics { contentDescription = Lang.t("Allow Dangerous Mode") },
                        enabled = state.available,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            PluginSectionTitle(Lang.t("This plugin"))
            when {
                state.approved -> {
                    PluginCard {
                        Text(
                            text = Lang.t("Dangerous Mode is approved"),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        PluginMuted(
                            Lang.t(
                                "The plugin keeps this access until you turn it off or " +
                                    "the signing certificate changes.",
                            ),
                            Modifier.padding(top = 4.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        PluginSecondaryButton(
                            text = Lang.t("Turn off Dangerous Mode for this plugin"),
                            onClick = { stateHolder.disableForPlugin() },
                            contentColor = extensionWarningColor(),
                        )
                    }
                }

                state.requested -> {
                    PluginCard {
                        Text(
                            text = Lang.t("Type the plugin name to confirm"),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        PluginMuted(
                            Lang.t(
                                "This extra step makes sure the grant is deliberate. " +
                                    "Type the name exactly as shown above.",
                            ),
                            Modifier.padding(top = 4.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = state.confirmation,
                            onValueChange = stateHolder::updateConfirmation,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(Lang.t("Plugin name")) },
                            placeholder = { Text(state.displayName) },
                        )
                        Spacer(Modifier.height(10.dp))
                        PluginPrimaryButton(
                            text = Lang.t("Enable Dangerous Mode"),
                            onClick = { stateHolder.confirm() },
                            enabled = state.canConfirm,
                            color = extensionWarningColor(),
                        )
                        if (!state.canConfirm && state.confirmation.isNotBlank()) {
                            PluginMuted(
                                Lang.t("The name does not match yet."),
                                Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }

            if (state.restartRequired) {
                Spacer(Modifier.height(12.dp))
                PluginCard {
                    Text(
                        text = Lang.t("Restart required"),
                        color = extensionWarningColor(),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    PluginMuted(
                        Lang.t(
                            "Restart Spotishit to finish turning Dangerous Mode off. " +
                                "The plugin stays loaded until the process ends.",
                        ),
                        Modifier.padding(top = 4.dp),
                    )
                }
            }

            state.error?.let { error ->
                Spacer(Modifier.height(10.dp))
                PluginMuted(
                    Lang.t(
                        when (error) {
                            DangerousModeError.CONFIRMATION_REQUIRED ->
                                "Type the full plugin name before enabling Dangerous Mode."
                            DangerousModeError.PLUGIN_NOT_APPROVED ->
                                "Approve the plugin first, then grant Dangerous Mode."
                            DangerousModeError.NOT_AVAILABLE ->
                                "Dangerous Mode is not available in this build."
                            DangerousModeError.NOT_REQUESTED ->
                                "This plugin does not request Dangerous Mode."
                            DangerousModeError.UNCHANGED ->
                                "Dangerous Mode is already approved for this plugin."
                        },
                    ),
                )
            }

            if (state.requested && !state.approved) {
                Spacer(Modifier.height(8.dp))
                PluginSecondaryButton(
                    text = "Review plugin approval",
                    onClick = { onOpenApproval(pluginId) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(16.dp))
            PluginCard {
                Text(
                    text = Lang.t("How to turn it off"),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                PluginMuted(
                    Lang.t(
                        "Turn off the plugin's Dangerous Mode here, or switch off " +
                            "Allow Dangerous Mode for every plugin. Restart Spotishit " +
                            "to unload plugin code that is already in memory. Removing " +
                            "the plugin also removes its access.",
                    ),
                    Modifier.padding(top = 4.dp),
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = formattedFingerprint(state.signingFingerprint),
                color = ZiroTextSecondary,
                fontSize = 10.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
            )
            state.reason?.takeIf { it.isNotBlank() }?.let {
                PluginMuted(
                    Lang.t("Plugin's stated reason") + ": " + it,
                    Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
