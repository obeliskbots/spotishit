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
package com.music.spotui.ui.screens

import android.app.Activity
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.NewerAndroid
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.downloads.DownloadText
import com.music.spotui.downloads.formatBytes
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.DownloadRecognitionRules
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PublicFiles
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The duplicate finder of the Downloaded page: it keeps the best copy of each song and asks before
 * deleting files. [onRemoved] is called when files are gone.
 */
internal class DuplicateFinder(private val context: Context, private val scope: CoroutineScope, private val onRemoved: () -> Unit) {
    var scanning by mutableStateOf(false)
        private set

    /** What was found, while the listener is asked about it. */
    var groups by mutableStateOf<List<DownloadRecognitionRules.DuplicateGroup>?>(null)
        private set

    /** The groups whose files the system asks about. */
    private var removing: List<DownloadRecognitionRules.DuplicateGroup> = emptyList()

    /** The files that Android 10 has not asked about yet; it asks about one at a time. */
    private var waiting: List<Uri> = emptyList()

    /** Opens the system's question; its answer goes to [answered]. */
    internal lateinit var ask: (IntentSender) -> Unit

    fun scan() {
        if (scanning) return
        scanning = true
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { DownloadRecognition.scanDuplicates(context) }
                // An empty result needs no decision, so it is reported on the notice pill.
                if (found.isEmpty()) {
                    groups = null
                    AppNotice.show(Lang.t("No duplicate downloads found"), AppNoticeKind.SUCCESS)
                } else {
                    groups = found
                }
            } catch (stopped: kotlinx.coroutines.CancellationException) {
                throw stopped
            } catch (failed: Exception) {
                android.util.Log.w("Spotishit", "duplicate downloads step failed", failed)
                AppNotice.error(Lang.t("Couldn't check for duplicates"))
            } finally {
                scanning = false
            }
        }
    }

    fun close() {
        groups = null
    }

    /** Removes the extra files of [chosen], after the system asked about those outside the app's folder. */
    fun remove(chosen: List<DownloadRecognitionRules.DuplicateGroup>) {
        if (chosen.isEmpty()) {
            groups = null
            return
        }
        val uris = DownloadRecognition.externalDeleteUris(chosen.flatMap { it.remove })
        if (uris.isEmpty()) {
            finish(chosen)
            return
        }
        removing = chosen
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ask(MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender)
        } else {
            removeEach(uris, chosen)
        }
    }

    /** Takes the answer to the system's question. */
    fun answered(allowed: Boolean) {
        if (!allowed) {
            removing = emptyList()
            waiting = emptyList()
            return
        }
        val chosen = removing
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            finish(chosen)
            return
        }
        val head = waiting.firstOrNull()
        val tail = waiting.drop(1)
        scope.launch {
            if (head != null) {
                val removed = withContext(Dispatchers.IO) { runCatching { PublicFiles.delete(context, head) } }
                if (removed.isFailure || removed.getOrDefault(0) <= 0) {
                    removing = emptyList()
                    waiting = emptyList()
                    groups = chosen
                    AppNotice.error(Lang.t("Couldn't delete the file"))
                    return@launch
                }
            }
            if (tail.isEmpty()) finish(chosen) else removeEach(tail, chosen)
        }
    }

    /** Deletes [uris] one after the other, up to one that the system has to ask about. */
    private fun removeEach(uris: List<Uri>, chosen: List<DownloadRecognitionRules.DuplicateGroup>) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { PublicFiles.allowed(context, true) }
                for ((index, uri) in uris.withIndex()) {
                    val question = withContext(Dispatchers.IO) { questionFor(uri) } ?: continue
                    waiting = uris.subList(index, uris.size)
                    ask(question)
                    return@launch
                }
                finish(chosen)
            } catch (stopped: kotlinx.coroutines.CancellationException) {
                throw stopped
            } catch (failed: Exception) {
                android.util.Log.w("Spotishit", "duplicate downloads step failed", failed)
                removing = emptyList()
                waiting = emptyList()
                groups = chosen
                AppNotice.error(Lang.t("Couldn't delete the file"))
            }
        }
    }

    /** Deletes [uri], or gives the question that the system wants answered before. */
    private fun questionFor(uri: Uri): IntentSender? = try {
        PublicFiles.delete(context, uri)
        null
    } catch (denied: SecurityException) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) NewerAndroid.deletionRequest(denied) else null
    } catch (_: Throwable) {
        null
    }

    private fun finish(chosen: List<DownloadRecognitionRules.DuplicateGroup>) {
        val extras = chosen.flatMap { it.remove }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    DownloadRecognition.deleteConfirmedPrivateDuplicates(extras)
                    DownloadRecognition.onDuplicatesDeleted(context, chosen)
                }
                onRemoved()
            } catch (stopped: kotlinx.coroutines.CancellationException) {
                throw stopped
            } catch (failed: Exception) {
                android.util.Log.w("Spotishit", "duplicate downloads step failed", failed)
                AppNotice.error(Lang.t("Couldn't delete the file"))
            } finally {
                removing = emptyList()
                waiting = emptyList()
                groups = null
            }
        }
    }
}

@Composable
internal fun rememberDuplicateFinder(onRemoved: () -> Unit): DuplicateFinder {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val finder = remember { DuplicateFinder(context, scope, onRemoved) }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        finder.answered(result.resultCode == Activity.RESULT_OK)
    }
    finder.ask = { question.launch(IntentSenderRequest.Builder(it).build()) }
    return finder
}

/** The duplicate finder's result: what is kept and removed in each group, in the theme's colours. */
@Composable
internal fun DuplicateDialog(
    groups: List<DownloadRecognitionRules.DuplicateGroup>,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    val totalRemove = groups.sumOf { it.remove.size }
    val totalReclaim = groups.sumOf { it.reclaimBytes }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurfaceRaised,
        shape = RoundedCornerShape(16.dp),
        title = { DownloadText(Lang.t("Duplicate downloads"), 18.sp, weight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DownloadText(
                    "${groups.size} ${Lang.t("songs")} · $totalRemove ${Lang.t("extra files")} · ${formatBytes(totalReclaim)}",
                    13.sp,
                    color = ZiroTextSecondary,
                )
                groups.forEach { group ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(ZiroSurface).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        DownloadText(
                            if (group.displayArtist.isNotBlank()) "${group.displayTitle} — ${group.displayArtist}" else group.displayTitle,
                            14.sp,
                            weight = FontWeight.SemiBold,
                            maxLines = 2,
                        )
                        DownloadText(
                            "${Lang.t("Keep")}: ${group.keep.fileName} (${formatBytes(group.keep.fileSizeBytes)}${qualityOf(group.keep)})",
                            12.sp,
                            color = DownloadColors.Accent,
                            maxLines = 2,
                        )
                        group.remove.forEach { extra ->
                            DownloadText(
                                "${Lang.t("Remove")}: ${extra.fileName} (${formatBytes(extra.fileSizeBytes)}${qualityOf(extra)})",
                                12.sp,
                                color = DownloadColors.Danger,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRemove) {
                Text(
                    "${Lang.t("Remove duplicates")} ($totalRemove · ${formatBytes(totalReclaim)})",
                    color = DownloadColors.Danger,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextSecondary) }
        },
    )
}

/** ", Lossless", ", 256 kbps" and the folder of a file found by the duplicate finder. */
private fun qualityOf(file: DownloadRecognitionRules.AudioCandidate): String {
    val quality = when {
        file.lossless -> Lang.t("Lossless")
        file.effectiveBitrateBps() > 0L -> "${file.effectiveBitrateBps() / 1000L} kbps"
        else -> ""
    }
    return (if (quality.isNotEmpty()) ", $quality" else "") + (if (file.folderName.isNotEmpty()) ", ${file.folderName}" else "")
}
