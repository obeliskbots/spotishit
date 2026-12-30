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

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.drive.AppearancePart
import com.music.spotui.drive.BackupPart
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveApi
import com.music.spotui.drive.DriveBackup
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DriveFolders
import com.music.spotui.drive.DriveJobs
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStore
import com.music.spotui.drive.ExtensionsPart
import com.music.spotui.drive.KeysPart
import com.music.spotui.drive.ListeningPart
import com.music.spotui.drive.PlaylistsPart
import com.music.spotui.drive.SettingsPart
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.stream.TuneUi
import com.music.spotui.ui.DateText
import com.music.spotui.ui.bedtime.bedtimeOption
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.PageMenu
import com.music.spotui.ui.components.SettingsDivider
import com.music.spotui.ui.components.SettingsGroup
import com.music.spotui.ui.components.SettingsHeader
import com.music.spotui.ui.components.SettingsLook
import com.music.spotui.ui.components.SettingsPressRow
import com.music.spotui.ui.components.SettingsRow
import com.music.spotui.ui.components.SettingsSwitchRow
import com.music.spotui.ui.components.SheetKeyboardInset
import com.music.spotui.ui.extensions.ExtensionIcon
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.window.ThisDevice
import com.music.spotui.ui.window.insidePage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The connected Google Drive, laid out like a page of Settings: the account, the songs and the
 * backup with what they hold.
 */
@Composable
internal fun DriveSettingsPage(onBack: () -> Unit, onSongs: () -> Unit, onBedtime: () -> Unit, onDisconnected: () -> Unit) {
    val context = LocalContext.current
    val state by DriveStore.state(context).collectAsState()
    val work = rememberDriveWork()
    LaunchedEffect(Unit) { work.look() }
    var opened by remember { mutableStateOf<DriveBackup.Found?>(null) }
    Box(Modifier.fillMaxSize().background(SettingsLook.Background)) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .insidePage()
                .padding(bottom = bottomChromeInset()),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onBack),
                ) { LineIcon("back", SettingsLook.Text, 24.dp, Modifier.semantics { contentDescription = Lang.t("Back") }) }
                Spacer(Modifier.weight(1f))
                PageMenu(NAME, mark = { Canvas(Modifier.size(width = 26.dp, height = 23.2.dp)) { driveMark() } }) {
                    listOf(
                        bedtimeOption(onBedtime),
                        MenuOption(MenuGlyphs.Folder, Lang.t("Open in Google Drive"), onClick = work::open),
                        MenuOption(MenuGlyphs.CrossCircle, Lang.t("Disconnect")) {
                            AppAlert.confirm(context, "Disconnect Google Drive?", "Your backup stays in Google Drive.", "Disconnect") {
                                Drive.disconnect(context)
                                onDisconnected()
                            }
                        },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 14.dp)) {
                Canvas(Modifier.size(width = 34.dp, height = 30.4.dp)) { driveMark() }
                Text(
                    Lang.name(NAME),
                    color = SettingsLook.Text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            AccountGroup(state, work)
            SettingsHeader("Songs")
            SongsGroup(state, work, onSongs)
            SettingsHeader("Backup")
            BackupGroup(state, work) { opened = it }
            Spacer(Modifier.height(32.dp))
        }
        opened?.let { backup ->
            BackupSheet(
                backup = backup,
                own = backup.device == remember { DriveStore.device(context) },
                onDismiss = { opened = null },
                onRestore = { parts -> work.restore(backup, parts) },
                onRemove = { work.remove(backup) },
            )
        }
    }
}

internal const val NAME = "Google Drive"

/** Work with Drive that the page starts, and what it shows meanwhile. */
private class DriveWork(private val context: Context, private val scope: CoroutineScope) {
    var saving by mutableStateOf(false)
        private set
    var removing by mutableStateOf(false)
        private set

    /** The backups in Drive once they were asked for; [asking] while they are read. */
    var backups by mutableStateOf<List<DriveBackup.Found>?>(null)
        private set
    var asking by mutableStateOf(false)
        private set

    /** Whether the backups could not be read. */
    var unread by mutableStateOf(false)
        private set

    /** The phone whose backup is being restored, and the one whose backup could not be. */
    var restoring by mutableStateOf<String?>(null)
        private set
    var refused by mutableStateOf<String?>(null)
        private set

    /** Reads the space used in the account and which songs are there. */
    fun look() = run({}, "account") { api ->
        val account = api.account()
        DriveStore.update(context) { it.copy(used = account.used, limit = account.limit) }
        DriveSongs.refresh(context, api)
    }

    fun save() {
        if (!saving) run({ saving = it }, "backup") { api -> DriveBackup.save(context, api, everything = true) }
    }

    fun removeSongs() {
        if (!removing) run({ removing = it }, "removing songs") { api -> DriveSongs.discard(context, api, DriveCopies.all(context)) }
    }

    /** Removes the songs that do not fit into the space the listener chose. */
    fun shrink() {
        if (!removing) run({ removing = it }, "removing songs") { api -> DriveSongs.shrink(context, api) }
    }

    /** Shows the folder of the app in Google Drive. */
    fun open() = run({}, "folder") { api ->
        // On a phone with several accounts, Drive and the browser open the one the folder belongs to.
        val account = DriveStore.now(context).email
        val address = DriveFolders(api).homePage().toUri().buildUpon().appendQueryParameter("authuser", account).build()
        val page = Intent(Intent.ACTION_VIEW, address).putExtra("accountName", account)
        runCatching { context.startActivity(page) }
    }

    fun askBackups() {
        if (backups != null) {
            backups = null
            return
        }
        if (asking) return
        asking = true
        scope.launch {
            backups = withContext(Dispatchers.IO) {
                var found: List<DriveBackup.Found>? = null
                Drive.attempt(context, "backups") { api -> found = DriveBackup.all(api) }
                found
            }
            unread = backups == null
            asking = false
        }
    }

    fun remove(backup: DriveBackup.Found) {
        scope.launch {
            val removed = withContext(Dispatchers.IO) {
                Drive.attempt(context, "removing a backup") { api -> DriveBackup.remove(api, backup) }
            }
            if (removed) backups = backups?.minus(backup)
        }
    }

    fun restore(backup: DriveBackup.Found, parts: Set<BackupPart>) {
        if (restoring != null) return
        restoring = backup.device
        refused = null
        scope.launch {
            val worked = withContext(Dispatchers.IO) { Drive.restore(context, backup, parts) }
            if (worked) startAgain(context)
            restoring = null
            refused = backup.device
        }
    }

    private fun run(busy: (Boolean) -> Unit, what: String, work: (DriveApi) -> Unit) {
        busy(true)
        scope.launch {
            withContext(Dispatchers.IO) { Drive.attempt(context, what, work) }
            busy(false)
        }
    }
}

@Composable
private fun rememberDriveWork(): DriveWork {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context) { DriveWork(context, scope) }
}

@Composable
private fun AccountGroup(state: DriveStore.State, work: DriveWork) {
    SettingsGroup {
        SettingsPressRow(onClick = null) {
            AccountPicture(state, 46.dp)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(
                    Lang.name(state.name.ifBlank { state.email }),
                    color = SettingsLook.Text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.name.isNotBlank()) {
                    Text(Lang.name(state.email), color = SettingsLook.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (state.limit > 0L) {
            SpaceBar(state)
            Text(
                Lang.format("{} of {}", driveSize(state.used), driveSize(state.limit)),
                color = SettingsLook.Muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp),
            )
        }
        when {
            state.problem == DriveStore.Problem.SIGNED_OUT -> {
                val link = rememberDriveLink()
                SettingsDivider()
                SettingsRow("Sign in again", link::connect, icon = "sync", iconTint = SettingsLook.Accent, titleColor = SettingsLook.Accent, chevron = false)
            }
            state.problem == DriveStore.Problem.FULL || state.room == 0L -> {
                SettingsDivider()
                SettingsRow("Google Drive is full", null, icon = "about", iconTint = SettingsLook.Danger)
            }
        }
    }
}

/** The space used in the account, with the part of the songs in the accent colour. */
@Composable
private fun SpaceBar(state: DriveStore.State) {
    val used = (state.used.toFloat() / state.limit).coerceIn(0f, 1f)
    val songs = (state.songBytes.toFloat() / state.limit).coerceIn(0f, used)
    Box(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(6.dp).drawBehind {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(SettingsLook.Line, cornerRadius = radius)
            drawRoundRect(SettingsLook.Muted, size = size.copy(width = size.width * used), cornerRadius = radius)
            drawRoundRect(SettingsLook.Accent, size = size.copy(width = size.width * songs), cornerRadius = radius)
        },
    )
}

/** The picture of the Google account, or its first letter. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun AccountPicture(state: DriveStore.State, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(0xFF2B66D9)), contentAlignment = Alignment.Center) {
        val letter = state.name.ifBlank { state.email }.take(1).uppercase()
        Text(Lang.name(letter), color = Color.White, fontSize = (size.value * 0.45f).sp, fontWeight = FontWeight.Bold)
        if (state.photo.isNotBlank()) {
            GlideImage(state.photo, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun SongsGroup(state: DriveStore.State, work: DriveWork, onSongs: () -> Unit) {
    val context = LocalContext.current
    fun choose(change: (DriveStore.State) -> DriveStore.State) {
        DriveStore.update(context, change)
        DriveJobs.choicesChanged(context)
    }
    SettingsGroup(Modifier.animateContentSize()) {
        SettingsRow(
            "Songs", onSongs, icon = "song",
            value = if (state.songs > 0) "${state.songs} · ${driveSize(state.songBytes)}" else "0",
        )
        SettingsDivider()
        SettingsSwitchRow("Keep slow-loading songs", state.keepsSongs, { on -> choose { it.copy(keepsSongs = on) } }, icon = "upload")
        if (state.keepsSongs) {
            SettingsDivider()
            SettingsSwitchRow("Use mobile data", state.mobileData, { on -> choose { it.copy(mobileData = on) } }, icon = "cell")
            SettingsDivider()
            RoomRows(state) { room ->
                val apply = { choose { it.copy(chosenRoom = room) } }
                if (room >= state.allowed || room >= state.songBytes) {
                    apply()
                } else {
                    AppAlert.confirm(context, "Remove songs from Google Drive?", "", "Remove") {
                        apply()
                        work.shrink()
                    }
                }
            }
        }
        if (state.songs > 0) {
            SettingsDivider()
            SettingsRow(
                title = "Remove songs",
                onClick = {
                    AppAlert.confirm(context, "Remove songs from Google Drive?", "", "Remove", work::removeSongs)
                },
                icon = "trash",
                value = if (work.removing) "…" else "",
                chevron = false,
            )
        }
    }
}

/** The most space that songs may take: a few sizes to choose from, and a field for any other. */
@Composable
private fun RoomRows(state: DriveStore.State, onChoose: (Long) -> Unit) {
    var typing by remember { mutableStateOf(false) }
    val chosen = state.allowed
    val own = chosen.takeIf { room -> ROOMS.none { it * DriveStore.GB == room } }
    // Less than the chosen space when the account does not have it.
    SettingsRow("Storage limit", null, icon = "cloud", value = driveSize(state.room))
    Row(
        Modifier
            .padding(start = SettingsLook.TextInset, end = 12.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SettingsLook.Line),
    ) {
        for (gb in ROOMS) {
            val room = gb * DriveStore.GB
            RoomChoice(room == chosen && !typing, "Storage limit", { typing = false; onChoose(room) }) { SizeText(driveSize(room), it) }
        }
        RoomChoice(own != null || typing, "Custom size", { typing = !typing }) {
            if (own != null) SizeText(driveSize(own), true) else LineIcon("pencil", SettingsLook.Text, 17.dp)
        }
    }
    if (typing) {
        RoomField { room ->
            typing = false
            onChoose(room)
        }
    }
}

@Composable
private fun RowScope.RoomChoice(chosen: Boolean, label: String, onClick: () -> Unit, content: @Composable (Boolean) -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (chosen) SettingsLook.Accent else Color.Transparent)
            .clickable(role = Role.RadioButton, onClickLabel = Lang.t(label), onClick = onClick)
            .semantics { selected = chosen },
    ) { content(chosen) }
}

@Composable
private fun SizeText(text: String, bold: Boolean) {
    Text(
        Lang.name(text),
        color = SettingsLook.Text,
        fontSize = 13.5.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
    )
}

/** The field for a number of gigabytes. */
@Composable
private fun RoomField(onChoose: (Long) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    SheetKeyboardInset()
    val room = roomOf(text)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = SettingsLook.TextInset, end = 12.dp, bottom = 12.dp).fillMaxWidth(),
    ) {
        BasicTextField(
            value = text,
            onValueChange = { typed -> if (typed.length <= 7) text = typed.filter { it.isDigit() || it == '.' || it == ',' } },
            singleLine = true,
            cursorBrush = SolidColor(SettingsLook.Accent),
            textStyle = TextStyle(color = SettingsLook.Text, fontFamily = AppSans, fontSize = 17.sp, fontWeight = FontWeight.Bold),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (room != null) onChoose(room) }),
            modifier = Modifier.weight(1f).focusRequester(focus),
            decorationBox = { field ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).background(SettingsLook.Pressed).padding(horizontal = 14.dp),
                ) {
                    Box(Modifier.weight(1f)) { field() }
                    Text(Lang.name("GB"), color = SettingsLook.Muted, fontSize = 15.sp)
                }
            },
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(start = 8.dp)
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (room != null) SettingsLook.Accent else SettingsLook.Pressed)
                .clickable(enabled = room != null, role = Role.Button, onClickLabel = Lang.t("Save")) { room?.let(onChoose) },
        ) { LineIcon("check", if (room != null) SettingsLook.Text else SettingsLook.Faint, 20.dp) }
    }
}

/** The bytes of the typed number of gigabytes, or null when it is none. */
internal fun roomOf(text: String): Long? =
    // An Arabic or Persian keyboard writes digits of its own.
    text.map { if (it.isDigit()) it.digitToInt().digitToChar() else it }.joinToString("").replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 }?.let { (it * DriveStore.GB).toLong() }?.takeIf { it > 0L }

private val ROOMS = longArrayOf(5, 12, 25, 50)

@Composable
private fun BackupGroup(state: DriveStore.State, work: DriveWork, onOpen: (DriveBackup.Found) -> Unit) {
    val context = LocalContext.current
    val contents by produceState<DriveContents?>(null, state.savedAt) { value = DriveContents.read(context) }
    SettingsGroup(Modifier.animateContentSize()) {
        SettingsRow(
            title = if (work.saving) "Backing up…" else if (state.savedAt > 0L) "Backed up" else "Back up now",
            onClick = work::save,
            leading = {
                LineIcon("check", if (state.savedAt > 0L) SettingsLook.Accent else SettingsLook.Faint)
                Spacer(Modifier.width(14.dp))
            },
            trailing = {
                if (state.savedAt > 0L) Text(Lang.name(savedText(state.savedAt)), color = SettingsLook.Muted, fontSize = 15.sp)
                LineIcon("sync", SettingsLook.Muted, 18.dp, Modifier.padding(start = 10.dp, end = 4.dp))
            },
        )
        SettingsDivider()
        SettingsRow(AppearancePart.title, { TuneUi.included(context, true) }, icon = AppearancePart.icon)
        SettingsDivider()
        SettingsRow(SettingsPart.title, { TuneUi.included(context, false) }, icon = SettingsPart.icon)
        contents?.let { Contents(it) }
        SettingsDivider()
        val asked = when {
            work.asking -> "…"
            work.unread -> Lang.t("Try again")
            else -> ""
        }
        SettingsRow("Restore", work::askBackups, icon = "reset", value = asked, chevron = work.backups == null)
        val own = remember { DriveStore.device(context) }
        for (backup in work.backups.orEmpty()) {
            SettingsDivider()
            SettingsRow(
                title = Lang.name(backup.name),
                onClick = { onOpen(backup) },
                icon = "device",
                subtitle = if (backup.device == own) ThisDevice.name() else "",
                value = when (backup.device) {
                    work.restoring -> Lang.t("Restoring…")
                    work.refused -> Lang.t("Try again")
                    else -> backupDate(backup.savedAt)
                },
            )
        }
    }
}

/** What the backup holds next to the settings, a row for each kind. */
@Composable
private fun Contents(contents: DriveContents) {
    if (contents.extensions.isNotEmpty()) {
        SettingsDivider()
        SettingsRow(ExtensionsPart.title, null, icon = ExtensionsPart.icon, trailing = {
            for (extension in contents.extensions.take(MOST_ICONS)) {
                ExtensionIcon(
                    extension.name, extension.icon, extension.color, size = 24.dp, id = extension.id, modifier = Modifier.padding(start = 6.dp),
                )
            }
            val more = contents.extensions.size - MOST_ICONS
            if (more > 0) Text(Lang.name("+$more"), color = SettingsLook.Muted, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
        })
    }
    if (contents.addedSongs > 0) {
        SettingsDivider()
        SettingsRow(PlaylistsPart.title, null, icon = PlaylistsPart.icon, value = songCount(contents.addedSongs))
    }
    SettingsDivider()
    SettingsRow(ListeningPart.title, null, icon = ListeningPart.icon, value = if (contents.plays > 0) Lang.t(SpotifyCatchup.plays(contents.plays)) else "0")
    if (contents.keys.isNotEmpty()) {
        SettingsDivider()
        SettingsRow(KeysPart.title, null, icon = KeysPart.icon, value = contents.keys.joinToString(" · ") { Lang.t(it) })
    }
}

private const val MOST_ICONS = 5

/** [bytes] as Google Drive writes sizes: in steps of 1,024, with one decimal at most. */
internal fun driveSize(bytes: Long): String {
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1_000 && unit < UNITS.lastIndex) {
        value /= 1_024
        unit++
    }
    val number = String.format(Locale.US, if (value >= 100 || unit < 2) "%.0f" else "%.1f", value)
    return "${number.removeSuffix(".0")} ${UNITS[unit]}"
}

private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

/** The day of a backup, or its time when it is of today, from the time as the service writes it. */
internal fun backupDate(savedAt: String): String =
    runCatching { dateText(Instant.parse(savedAt).atZone(ZoneId.systemDefault())) }.getOrDefault("")

private fun savedText(at: Long): String = dateText(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

private fun dateText(time: ZonedDateTime): String = DateText.of(
    time,
    when {
        time.toLocalDate() == LocalDate.now() -> "jm"
        time.year == LocalDate.now().year -> "MMMd"
        else -> "yMMMd"
    },
)
