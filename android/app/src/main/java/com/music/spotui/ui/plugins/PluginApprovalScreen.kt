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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.extensions.extensionWarningColor
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Explains a plugin's requested capabilities before it is approved for the first time.
 *
 * Approval enables the plugin for its current signing certificate. It does not grant
 * Dangerous Mode consent.
 */
@Composable
fun PluginApprovalScreen(
    stateHolder: PluginApprovalStateHolder,
    pluginId: String,
    onBack: () -> Unit,
    onApproved: () -> Unit,
) {
    val info = remember(pluginId, stateHolder) { stateHolder.load(pluginId) }

    PluginPage(title = Lang.t("Approve plugin"), onBack = onBack) { padding ->
        if (info == null) {
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                PluginBody(Lang.t("This plugin is no longer installed."))
            }
            return@PluginPage
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PluginPagePadding,
        ) {
            item {
                PluginCard {
                    Text(
                        text = info.displayName,
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    PluginMuted(info.packageName, Modifier.padding(top = 3.dp))
                    Spacer(Modifier.height(12.dp))
                    PluginBody(
                        Lang.t(
                            "This plugin runs in its own Android sandbox. It talks to " +
                                "Spotishit through the plugin service and can only do the " +
                                "things listed below.",
                        ),
                    )
                }
                Spacer(Modifier.height(16.dp))
                PluginSectionTitle("What this plugin can do")
            }

            if (info.capabilities.isEmpty()) {
                item {
                    PluginCard {
                        PluginMuted(Lang.t("This plugin does not declare any capabilities."))
                    }
                }
            } else {
                items(info.capabilities, key = { it.flag }) { capability ->
                    PluginCard(Modifier.padding(bottom = 8.dp)) {
                        Text(
                            text = Lang.t(capability.titleKey),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        PluginMuted(Lang.t(capability.detailKey), Modifier.padding(top = 3.dp))
                    }
                }
            }

            item {
                Spacer(Modifier.height(12.dp))
                PluginCard {
                    PluginSectionTitle("Signing certificate")
                    Text(
                        text = formattedFingerprint(info.signingFingerprint),
                        color = ZiroTextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                    )
                    PluginMuted(
                        Lang.t(
                            "Approval is tied to this certificate. If the package is signed " +
                                "with a different certificate, Spotishit revokes the approval " +
                                "and asks again.",
                        ),
                        Modifier.padding(top = 8.dp),
                    )
                }
                if (info.dangerousModeRequested) {
                    Spacer(Modifier.height(12.dp))
                    PluginCard {
                        Text(
                            text = Lang.t("Dangerous Mode is separate"),
                            color = extensionWarningColor(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        PluginMuted(
                            Lang.t(
                                "This plugin also requests in-process execution. That access " +
                                    "needs its own confirmation on the Dangerous Mode screen " +
                                    "and is not granted by this approval.",
                            ),
                            Modifier.padding(top = 5.dp),
                        )
                    }
                }
            }

            item {
                Spacer(Modifier.height(22.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PluginSecondaryButton(
                        text = "Cancel",
                        onClick = onBack,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.padding(horizontal = 5.dp))
                    PluginPrimaryButton(
                        text = if (info.alreadyApproved) "Enable plugin" else "Approve and enable",
                        onClick = {
                            if (stateHolder.approve(pluginId)) onApproved()
                        },
                        modifier = Modifier.weight(1.4f),
                    )
                }
            }
        }
    }
}
