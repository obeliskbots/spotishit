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

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel providing [ExtensionStore] to the Extensions navigation destinations.
 */
@HiltViewModel
class ExtensionsViewModel @Inject constructor(
    val store: ExtensionStore,
) : ViewModel()

/**
 * The extension store (Settings > Extensions). [initialFilter] `lossless` opens the Lossless tab
 * and `installed` the Installed tab.
 */
@Composable
fun ExtensionsScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    initialFilter: String = "",
    viewModel: ExtensionsViewModel = hiltViewModel(),
) {
    ExtensionStoreBody(
        store = viewModel.store,
        onBack = onBack,
        onOpenDetail = onOpenDetail,
        onOpenApproval = onOpenApproval,
        onOpenDangerousMode = onOpenDangerousMode,
        initialTab = when {
            initialFilter.equals("lossless", ignoreCase = true) -> StoreTab.Lossless
            initialFilter.equals("installed", ignoreCase = true) -> StoreTab.Installed
            else -> StoreTab.Discover
        },
    )
}

/** Which of the store's dialogs and sheets are open. */
@Stable
internal class StoreDialogs {
    var removeTarget by mutableStateOf<ExtensionListing?>(null)
    var confirmDeveloperMode by mutableStateOf(false)
    var orpheonAddress by mutableStateOf(false)
    var hostAccountInstall by mutableStateOf<ExtensionListing?>(null)
}

/** Shows the store's dialogs described by [dialogs]. */
@Composable
internal fun StoreDialogHost(
    store: ExtensionStore,
    state: ExtensionsState,
    dialogs: StoreDialogs,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    dialogs.removeTarget?.let { target ->
        StoreAlert(
            title = Lang.format("Remove {}?", target.name),
            text = Lang.t("This deletes its settings, sign-in and cached data."),
            confirm = Lang.t("Remove"),
            destructive = true,
            onConfirm = {
                dialogs.removeTarget = null
                scope.launch { store.uninstall(target.id) }
            },
            onDismiss = { dialogs.removeTarget = null },
        )
    }

    if (dialogs.orpheonAddress) {
        var draft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { dialogs.orpheonAddress = false },
            containerColor = StorePalette.Surface,
            titleContentColor = StorePalette.TextPrimary,
            textContentColor = StorePalette.TextSecondary,
            title = { Text(Lang.t("Install Orpheon extension")) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("gitlab.com/user/repo or https://…/extension.zip") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = StorePalette.TextPrimary,
                        unfocusedTextColor = StorePalette.TextPrimary,
                        focusedBorderColor = StorePalette.Accent,
                        unfocusedBorderColor = StorePalette.Outline,
                        cursorColor = StorePalette.Accent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val address = draft.trim()
                        dialogs.orpheonAddress = false
                        if (address.isNotBlank()) {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { OrpheonRuntime.installFromAddress(context, address) }
                                result.fold(
                                    onSuccess = { AppNotice.success("${it.manifest.name} installed") },
                                    onFailure = { AppNotice.error(it.message ?: "Couldn't install it") },
                                )
                            }
                        }
                    },
                ) { Text(Lang.t("Install"), color = StorePalette.Accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { dialogs.orpheonAddress = false }) { Text(Lang.t("Cancel"), color = StorePalette.TextPrimary) }
            },
        )
    }

    if (dialogs.confirmDeveloperMode) {
        StoreAlert(
            title = Lang.t("Turn on Developer mode?"),
            text = Lang.t(
                "Extensions from unknown sources aren't checked by Obelisk Bots. They still run in a sandbox, but only install files from developers you trust.",
            ),
            confirm = Lang.t("Turn on"),
            warning = true,
            onConfirm = {
                dialogs.confirmDeveloperMode = false
                scope.launch { store.setDeveloperMode(true) }
            },
            onDismiss = { dialogs.confirmDeveloperMode = false },
        )
    }

    dialogs.hostAccountInstall?.let { target ->
        StoreAlert(
            title = Lang.t("Allow Spotify account access?"),
            text = Lang.format(
                "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Installed, giving extensions that declare it read-only access to your active Spotify session without another login.",
                target.name,
            ),
            confirm = Lang.t("Install"),
            onConfirm = {
                dialogs.hostAccountInstall = null
                scope.launch {
                    store.setAllowHostAccounts(true)
                    installWithOffer(context, store, target)
                }
            },
            onDismiss = { dialogs.hostAccountInstall = null },
        )
    }
}

/** A two-button dialog in the store's colours. */
@Composable
private fun StoreAlert(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
    warning: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StorePalette.Surface,
        titleContentColor = StorePalette.TextPrimary,
        textContentColor = StorePalette.TextSecondary,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirm,
                    color = when {
                        destructive -> StorePalette.Red
                        warning -> StorePalette.Warning
                        else -> StorePalette.Accent
                    },
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = StorePalette.TextPrimary) }
        },
    )
}
