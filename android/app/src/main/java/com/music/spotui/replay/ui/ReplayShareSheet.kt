/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/ui/replay/ReplayShareSheet.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.ui

import com.music.spotui.replay.compat.*

import com.music.spotui.R
import com.music.spotui.stream.PublicFiles

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.replay.compat.trs
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.music.spotui.replay.stats.ReplaySummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/**
 * The picture, and the apps that can take it.
 *
 * Deliberately not the system chooser on its own. A chooser is a modal list of
 * app names with no sight of what is about to be sent, and what is about to be
 * sent here is the entire point — nobody shares a Replay they have not looked
 * at. So the image is the sheet, full size, and the apps sit under it as a row
 * of icons the way every story-sharing surface does.
 *
 * "More" still opens the chooser, because the row is only ever the handful that
 * fit and the right app is sometimes the twelfth one.
 */
@Composable
fun ReplayShareSheet(
    summary: ReplaySummary,
    holder: String,
    memberSince: String?,
    /** The card being sent, or null for the whole Replay. */
    page: ReplayStoryPage?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var poster by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(summary, page) {
        poster = null
        failed = false
        poster = runCatching { renderReplayPoster(context, summary, holder, memberSince, page) }
            .onFailure { failed = true }
            .getOrNull()
    }

    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
    ) {
        Text(
            text = trs(R.string.rp_share_my_replay),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.W800,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Text(
            text = if (page == null) {
                trs(R.string.rp_replay_share_summary_description)
            } else {
                trs(R.string.rp_replay_share_card_description)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        // Small enough that the row of apps under it is on screen with it. A
        // preview that pushes the share targets below the fold is a preview
        // nobody scrolls past, and the targets are the point of the sheet.
        Box(
            Modifier
                .fillMaxWidth(0.42f)
                .align(Alignment.CenterHorizontally)
                .aspectRatio(9f / 16f)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val image = poster
            when {
                image != null -> Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = trs(R.string.rp_your_replay),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth(),
                )
                failed -> Text(
                    text = trs(R.string.rp_couldnt_draw_picture),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                else -> CircularProgressIndicator()
            }
        }

        Spacer(Modifier.height(22.dp))

        // Two buttons, not a row of app icons.
        //
        // Resolving the apps that accept an image and drawing their launcher
        // icons was the first version. It looked like a share sheet because it
        // was imitating one — and the system already has a share sheet, kept up
        // to date, ordered by what this user actually shares to, and reachable
        // in one tap. Reimplementing it meant asking the package manager for
        // every app on the device, loading five icons out of other APKs, and
        // still showing a worse list than the one Android would have shown.
        //
        // Disabled rather than hidden while the poster renders: buttons that
        // appear a second after the sheet does are buttons that get tapped at
        // exactly the moment they move.
        ReplayShareButtons(
            poster = poster,
            saveLabel = summary.label,
            onDismiss = onDismiss,
        )
    }
}

/** Save-to-gallery and system-share action row shared by monthly and yearly Replay share sheets. */
@Composable
internal fun ReplayShareButtons(
    poster: Bitmap?,
    saveLabel: String,
    cacheFileName: String = "replay.png",
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(false) }
    val ready = poster != null
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ShareAction(
            label = if (saved) trs(R.string.rp_saved) else trs(R.string.rp_save),
            icon = ReplayIcons.Download,
            accent = false,
            enabled = ready && !saved,
            modifier = Modifier.weight(1f),
        ) {
            val image = poster ?: return@ShareAction
            scope.launch { saved = saveToGallery(context, image, saveLabel) }
        }
        ShareAction(
            label = trs(R.string.rp_share),
            icon = ReplayIcons.Share,
            accent = true,
            enabled = ready,
            modifier = Modifier.weight(1f),
        ) {
            val image = poster ?: return@ShareAction
            scope.launch {
                val uri = cacheForSharing(context, image, fileName = cacheFileName) ?: return@launch
                context.startActivity(
                    Intent.createChooser(sendIntent(uri), context.tString(R.string.rp_share_your_replay)),
                )
                onDismiss()
            }
        }
    }
}

@Composable
internal fun ShareAction(
    label: String,
    icon: ImageVector,
    /** The one that sends it, which is the one that should be reached for. */
    accent: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background = if (accent) colors.primary else colors.surfaceVariant
    val foreground = if (accent) colors.onPrimary else colors.onSurface
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(background.copy(alpha = if (enabled) 1f else 0.4f))
            .clickable(enabled = enabled, onClick = onClick)
            // The sides carried nothing but the label's own advance, so the
            // words sat against the pill's edges; the vertical rhythm is the
            // one the Replay's buttons use.
            .padding(horizontal = 18.dp, vertical = 15.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.W700,
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun sendIntent(uri: Uri) = Intent(Intent.ACTION_SEND)
    .setType(MIME)
    .putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/**
 * Writes the poster somewhere another app can read it.
 *
 * The app's own cache, exposed through a [FileProvider] rather than by handing
 * out a `file://` path: that has been illegal since API 24, and a content URI is
 * what lets the read grant travel with the intent and expire with it — the other
 * app gets this one picture and nothing else in the folder.
 *
 * Shared with the lyrics card, which writes under its own [fileName] so the two
 * hand-offs can't overwrite each other while the receiving app is still reading.
 */
internal suspend fun cacheForSharing(
    context: Context,
    bitmap: Bitmap,
    fileName: String = "replay.png",
): Uri? = withContext(Dispatchers.IO) {
    runCatching {
        val folder = File(context.cacheDir, SHARE_FOLDER).apply { mkdirs() }
        // One name, overwritten: the folder is a hand-off point, not an album,
        // and a file per share would accumulate megabytes nobody ever looks at.
        val file = File(folder, fileName)
        FileOutputStream(file).use(bitmap::writePng)
        FileProvider.getUriForFile(context, "${context.packageName}.lyricshare", file)
    }.getOrNull()
}

/** Writes the picture as a PNG. [Bitmap.compress] reports a full storage by its answer alone. */
private fun Bitmap.writePng(output: OutputStream) {
    if (!compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("The picture could not be written")
}

/**
 * Saves the poster to the device's pictures, where a gallery will find it.
 *
 * Through MediaStore, which from API 29 needs no permission at all for a row the
 * app created. Below that [PublicFiles] writes into the public Pictures folder,
 * after asking for the storage permission.
 */
internal suspend fun saveToGallery(
    context: Context,
    bitmap: Bitmap,
    label: String,
    prefix: String = "spotishit-replay",
): Boolean = withContext(Dispatchers.IO) {
    val name = "$prefix-${label.replace(' ', '-').lowercase(Locale.ROOT)}.png"
    runCatching {
        val folder = "${Environment.DIRECTORY_PICTURES}/Spotishit"
        if (PublicFiles.direct) {
            PublicFiles.allowed(context, ask = true)
            PublicFiles.create(context, folder, name, bitmap::writePng)
            return@runCatching true
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, MIME)
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no row")
        try {
            resolver.openOutputStream(uri)?.use(bitmap::writePng) ?: error("no stream")
        } catch (error: Exception) {
            // Otherwise the gallery shows the part that was written.
            resolver.delete(uri, null, null)
            throw error
        }
        true
    }.getOrDefault(false)
}

private const val MIME = "image/png"
private const val SHARE_FOLDER = "replay-cards"
