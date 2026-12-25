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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Background as ZiroBackground
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.Raised as ZiroSurfaceRaised
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary
import com.music.spotui.ui.window.pagePadding
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Gives the debug console the song that is playing now, for the playback test. */
@HiltViewModel
class ExtensionDebugViewModel @Inject constructor(
    private val currentSongState: CurrentSongState,
) : ViewModel() {
    /** The song at the current queue position, or null when nothing is loaded. */
    fun currentSong(): SongsModel? {
        val queue = currentSongState.queue.value
        val index = currentSongState.songIndex.value
        val id = currentSongState.songId.value
        return queue.getOrNull(index)?.takeIf { it.id == id } ?: queue.firstOrNull { it.id == id }
    }
}

private enum class DebugFilter(val label: String) {
    All("All"),
    Problems("Problems"),
    Playback("Playback"),
    Calls("Calls"),
    Network("Network"),
    ExtensionLog("Extension log"),
    Process("Process"),
}

/**
 * Debug console for one extension (Settings > Extensions > an extension > Debug console).
 *
 * Shows what the host recorded for the extension: counters, each call with its duration and
 * outcome, playback decisions (asked, skipped and why, played), the network requests it made
 * through the host, process events and crashes, and the lines the extension wrote to its own log.
 * The report can be copied or shared, and is also written where `adb pull` can read it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExtensionDebugScreen(
    extensionId: String,
    onBack: () -> Unit,
    viewModel: ExtensionDebugViewModel = hiltViewModel(),
) {
    // The debug console counts as the extension's page for its own messages (ExtensionAttention).
    DisposableEffect(extensionId) {
        com.music.spotui.extensions.ExtensionAttention.pageOpened(extensionId)
        onDispose { com.music.spotui.extensions.ExtensionAttention.pageClosed(extensionId) }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by ExtensionDebug.changes.collectAsState()
    val host = SpotishitPlugins.host
    val connection = host?.bindingManager?.connectionStates?.collectAsState()?.value?.get(extensionId)
    var filter by rememberSaveable { mutableStateOf(DebugFilter.All) }
    var testRunning by remember { mutableStateOf(false) }
    var ownLog by remember { mutableStateOf<List<String>>(emptyList()) }

    // The extension's own log lives in a file its isolated process writes, so it is read again
    // every two seconds while that tab is open.
    LaunchedEffect(filter, extensionId, changes) {
        while (true) {
            ownLog = withContext(Dispatchers.IO) { ExtensionDebug.extensionLog(extensionId, 400) }
            if (filter != DebugFilter.ExtensionLog) break
            com.music.spotui.ui.components.visibleDelay(2_000L)
        }
    }

    val stats = remember(changes, extensionId) { ExtensionDebug.stats(extensionId) }
    val events = remember(changes, extensionId) { ExtensionDebug.events(extensionId).asReversed() }
    val shown = remember(events, filter) {
        when (filter) {
            DebugFilter.All -> events
            DebugFilter.Problems -> events.filter {
                it.level == ExtensionDebug.Level.ERROR || it.level == ExtensionDebug.Level.WARN
            }
            DebugFilter.Playback -> events.filter { it.kind == ExtensionDebug.Kind.PLAYBACK }
            DebugFilter.Calls -> events.filter { it.kind == ExtensionDebug.Kind.CALL }
            DebugFilter.Network -> events.filter { it.kind == ExtensionDebug.Kind.NETWORK }
            DebugFilter.Process -> events.filter {
                it.kind == ExtensionDebug.Kind.LIFECYCLE || it.kind == ExtensionDebug.Kind.CRASH ||
                    (it.kind == ExtensionDebug.Kind.NOTE && it.message.startsWith("trace:"))
            }
            DebugFilter.ExtensionLog -> emptyList()
        }
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground),
        contentPadding = pagePadding(bottom = bottomChromeInset() + 32.dp),
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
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
                    Text(Lang.t("Back"), color = AppPalette, fontSize = 15.sp)
                }
                Text(
                    text = Lang.t("Debug console"),
                    color = ZiroTextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                Text(
                    text = extensionId,
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        item(key = "summary") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ExtensionCard {
                    SummaryLine(
                        Lang.t("Connection"),
                        connection?.name?.lowercase(Locale.ROOT)?.replaceFirstChar { it.uppercase() }
                            ?: Lang.t("Not started in this session"),
                    )
                    SummaryLine(
                        Lang.t("Calls"),
                        "${stats.calls} · ${stats.callFailures} ${Lang.t("failed")} · ${stats.timeouts} ${Lang.t("timed out")} · ${Lang.t("avg")} ${stats.averageCallMs} ms",
                    )
                    SummaryLine(
                        Lang.t("Playback"),
                        "${stats.playbackWins} ${Lang.t("played")} · ${stats.playbackMisses} ${Lang.t("could not play")} · ${stats.playbackSkips} ${Lang.t("skipped")}",
                    )
                    SummaryLine(
                        Lang.t("Network"),
                        "${stats.requests} ${Lang.t("requests")} · ${stats.requestFailures} ${Lang.t("failed")}",
                    )
                    SummaryLine(Lang.t("Crashes"), stats.crashes.toString())
                    stats.lastError?.let { error ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = Lang.t("Last problem") + " · " + timeFormat.format(Date(stats.lastErrorAtMs)),
                            color = ZiroTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = error,
                            color = ZiroRed,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        item(key = "actions") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ExtensionPillButton(
                    text = if (testRunning) Lang.t("Testing…") else Lang.t("Test with current song"),
                    enabled = !testRunning && host != null,
                    onClick = {
                        val song = viewModel.currentSong()
                        if (song == null || host == null) {
                            com.music.spotui.update.AppNotice.show(Lang.t("Play a song first"))
                            return@ExtensionPillButton
                        }
                        testRunning = true
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) { runPlaybackTest(context, extensionId, song) }
                            testRunning = false
                            com.music.spotui.update.AppNotice.show(outcome, durationMs = com.music.spotui.update.AppNotice.LONG_MS)
                        }
                    },
                )
                ExtensionGhostButton(
                    text = Lang.t("Share report"),
                    onClick = { scope.launch { shareReport(context, extensionId) } },
                )
                val copyLabel = rememberCopyLabel("Copy report")
                ExtensionGhostButton(
                    text = Lang.t(copyLabel.text),
                    modifier = copyLabel.keepsSize,
                    onClick = {
                        scope.launch {
                            copyText(context, reportText(context, extensionId))
                            copyLabel.confirm()
                        }
                    },
                )
                ExtensionGhostButton(
                    text = Lang.t("Restart extension"),
                    enabled = host != null,
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { host?.bindingManager?.unbind(extensionId) }
                            ExtensionDebug.record(
                                extensionId,
                                ExtensionDebug.Kind.LIFECYCLE,
                                ExtensionDebug.Level.INFO,
                                "Stopped from the debug console; the next request starts it again",
                            )
                        }
                    },
                )
                ExtensionGhostButton(
                    text = Lang.t("Clear"),
                    contentColor = ZiroRed,
                    onClick = { scope.launch { withContext(Dispatchers.IO) { ExtensionDebug.clear(extensionId) } } },
                )
            }
        }

        item(key = "filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in DebugFilter.entries) {
                    val selected = option == filter
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) AppPalette else ZiroSurfaceRaised)
                            .quietClick(role = Role.Tab) { filter = option }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = Lang.t(option.label),
                            color = if (selected) ZiroBackground else ZiroTextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (filter == DebugFilter.ExtensionLog) {
            if (ownLog.isEmpty()) {
                item(key = "log_empty") {
                    EmptyNote(
                        Lang.t(
                            "Nothing logged yet. Sandboxed extensions appear here when they write to their logger or print; extensions installed as apps log to the system log instead.",
                        ),
                    )
                }
            } else {
                items(ownLog.asReversed()) { line ->
                    val level = line.split(' ').getOrNull(2).orEmpty()
                    LogLine(
                        text = line,
                        color = when (level) {
                            "E" -> ZiroRed
                            "W" -> extensionWarningColor()
                            else -> ZiroTextPrimary
                        },
                        onCopy = { copyText(context, line) },
                    )
                }
            }
        } else if (shown.isEmpty()) {
            item(key = "events_empty") {
                EmptyNote(
                    Lang.t(
                        "No events yet. Play a song, search, or open the extension's settings, and what happens between Spotishit and this extension shows up here.",
                    ),
                )
            }
        } else {
            items(shown) { event ->
                val color = when (event.level) {
                    ExtensionDebug.Level.ERROR -> ZiroRed
                    ExtensionDebug.Level.WARN -> extensionWarningColor()
                    ExtensionDebug.Level.INFO -> ZiroTextPrimary
                    ExtensionDebug.Level.DEBUG -> ZiroTextSecondary
                }
                val text = buildString {
                    append(timeFormat.format(Date(event.timeMs))).append("  ")
                    append(event.kind.name.lowercase(Locale.ROOT)).append("  ")
                    append(event.message)
                    if (event.durationMs >= 0) append("  [").append(event.durationMs).append(" ms]")
                }
                LogLine(text = text, color = color, onCopy = { copyText(context, text) })
            }
        }

        item(key = "adb_hint") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text(
                    text = Lang.t("For developers"),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                val folder = ExtensionDebug.reportFolder()?.absolutePath
                    ?: "/sdcard/Android/data/${context.packageName}/files/extension-debug"
                Text(
                    text = "adb logcat -s ${ExtensionDebug.TAG}\nadb pull $folder\n" +
                        Lang.t("Long-press a line to copy it."),
                    color = ZiroTextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(
            text = label,
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.width(92.dp),
        )
        Text(
            text = value,
            color = ZiroTextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text = text,
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LogLine(text: String, color: Color, onCopy: () -> Unit) {
    val label = rememberCopyLabel(text)
    Text(
        text = Lang.t(label.text),
        color = color,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
        modifier = label.keepsSize
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
                onLongClick = {
                    onCopy()
                    label.confirm()
                },
            )
            .padding(horizontal = 16.dp, vertical = 3.dp),
    )
}

/**
 * Asks only [extensionId] for [song] as a pinned background request, without playing the result,
 * and describes the outcome. Built-in sources are not allowed to take over playback, and any
 * stream descriptors returned are closed.
 */
private suspend fun runPlaybackTest(context: Context, extensionId: String, song: SongsModel): String {
    val host = SpotishitPlugins.host ?: return Lang.t("Extensions are not available.")
    val track = PluginRoutes.descriptor(song, PluginRoutes.playbackTier(context), pinned = true)
    ExtensionDebug.record(
        extensionId,
        ExtensionDebug.Kind.NOTE,
        ExtensionDebug.Level.INFO,
        "Test started for \"${song.title}\" by ${song.singer} at tier ${track.preferredQuality}",
    )
    val started = System.currentTimeMillis()
    val result = runCatching {
        host.dispatcher.resolvePlayback(
            track = track,
            interactiveTap = false,
            pinnedProviderId = extensionId,
            claimBuiltIn = { _, _ -> null },
        )
    }.getOrElse { error ->
        ExtensionDebug.record(
            extensionId, ExtensionDebug.Kind.NOTE, ExtensionDebug.Level.ERROR,
            "Test ended with ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
        )
        return "${Lang.t("Test failed")}: ${error.message ?: error.javaClass.simpleName}"
    }
    val elapsed = System.currentTimeMillis() - started
    val summary = when (result) {
        is PluginHostResult.Success -> {
            val stream = result.value.streamResult
            runCatching { stream?.streamFd?.close() }
            runCatching { stream?.introPrefixFd?.close() }
            if (result.value.providerId == extensionId) {
                "${Lang.t("Test passed")}: ${Lang.t("the extension returned a stream")} ($elapsed ms)"
            } else {
                "${Lang.t("Test answered by")} ${result.value.providerId} ($elapsed ms)"
            }
        }
        is PluginHostResult.Failure -> {
            val error = result.error
            val reason = when (error) {
                is PluginHostError.PinnedUnavailable -> error.causeError?.message ?: error.userMessage
                is PluginHostError.AllProvidersFailed ->
                    error.attempts.firstOrNull { it.providerId == extensionId }?.error?.message ?: error.message
                else -> error.message
            }
            "${Lang.t("Test failed")}: $reason ($elapsed ms)"
        }
    }
    ExtensionDebug.record(
        extensionId,
        ExtensionDebug.Kind.NOTE,
        if (result is PluginHostResult.Success) ExtensionDebug.Level.INFO else ExtensionDebug.Level.ERROR,
        summary,
        elapsed,
    )
    return summary
}

private const val MAX_SHARED_CHARS = 400_000

private suspend fun reportText(context: Context, extensionId: String): String = withContext(Dispatchers.IO) {
    val version = runCatching {
        context.assets.open("spotishit-release").bufferedReader().use { it.readLine() }
    }.getOrNull() ?: "?"
    val header = "Spotishit $version | Android ${android.os.Build.VERSION.RELEASE} | " +
        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
    ExtensionDebug.writeReport(extensionId)
    val text = ExtensionDebug.report(extensionId, header)
    if (text.length > MAX_SHARED_CHARS) "…" + text.takeLast(MAX_SHARED_CHARS) else text
}

private suspend fun shareReport(context: Context, extensionId: String) {
    val text = reportText(context, extensionId)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, "Spotishit extension report: $extensionId")
        .putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, Lang.t("Share report"))) }
        .onFailure { com.music.spotui.update.AppNotice.error(Lang.t("Couldn't open the share sheet")) }
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Spotishit extension debug", text))
}
