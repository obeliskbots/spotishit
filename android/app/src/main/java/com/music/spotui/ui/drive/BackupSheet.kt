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
package com.music.spotui.ui.drive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.drive.BackupPart
import com.music.spotui.drive.DriveBackup
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.ThisDevice

/**
 * One backup in Google Drive: which of its parts to put on this phone, all of them at first. The
 * backup of another phone can be removed; that of this phone ([own]) is saved again anyway.
 */
@Composable
internal fun BackupSheet(
    backup: DriveBackup.Found,
    own: Boolean,
    onDismiss: () -> Unit,
    onRestore: (Set<BackupPart>) -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    var wanted by remember(backup) { mutableStateOf(backup.parts) }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = "",
                title = backup.name,
                subtitle = listOf(if (own) ThisDevice.name() else "", backupDate(backup.savedAt)).filter(String::isNotEmpty).joinToString(" · "),
                artwork = { LineIcon("device", ZiroTextPrimary, 24.dp) },
                trailing = if (own) null else ({
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = Lang.t("Remove")) {
                            AppAlert.confirm(context, "Remove this backup?", "", "Remove") {
                                onDismiss()
                                onRemove()
                            }
                        },
                    ) { LineIcon("trash", ZiroTextSecondary, 22.dp) }
                }),
            )
        },
    ) {
        for (part in backup.parts) {
            PartRow(part, part in wanted) { wanted = if (it) wanted + part else wanted - part }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .fillMaxWidth()
                .height(50.dp)
                .clip(RoundedCornerShape(25.dp))
                .background(if (wanted.isEmpty()) ZiroTextSecondary.copy(alpha = 0.25f) else ZiroRed)
                .clickable(enabled = wanted.isNotEmpty(), role = Role.Button) {
                    onDismiss()
                    onRestore(wanted)
                },
        ) {
            Text(
                Lang.t("Restore"),
                color = if (wanted.isEmpty()) ZiroTextSecondary else onAccent(),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PartRow(part: BackupPart, taken: Boolean, onTake: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(52.dp).toggleable(taken, role = Role.Checkbox, onValueChange = onTake).padding(horizontal = 16.dp),
    ) {
        LineIcon(part.icon, if (taken) ZiroTextPrimary else ZiroTextSecondary, 23.dp)
        Text(
            Lang.t(part.title),
            color = if (taken) ZiroTextPrimary else ZiroTextSecondary,
            fontSize = 16.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(24.dp).clip(CircleShape).background(if (taken) ZiroRed else ZiroTextSecondary.copy(alpha = 0.22f)),
        ) { if (taken) LineIcon("check", onAccent(), 15.dp) }
    }
}
