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

package com.music.spotui.lyrics.studio

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/** Most lines a shared quote can hold, like a lyric card. */
private const val MAX_SHARED_LINES = 5

/** How long the copy button reads "Copied!" before the sheet closes. */
private const val COPIED_BEFORE_CLOSE_MS = 700L

/**
 * Actions for one lyric line, opened by a long press: play from the line, copy it, share it as
 * text, share it as an image card, or open the song's meaning sheet with the chosen lines. Up to
 * [MAX_SHARED_LINES] following lines can be added.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LineMenu(line: StudioLine, state: StudioUiState, highlight: Color, actions: StudioActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val font = LocalStudioFont.current
    val lineFont = LocalLyricLineFont.current
    val sung = remember(state.lines) { state.lines.filterNot { it.isGap } }
    val start = remember(sung, line) { sung.indexOfFirst { it === line }.coerceAtLeast(0) }
    var count by remember(line) { mutableIntStateOf(1) }
    val available = (sung.size - start).coerceIn(1, MAX_SHARED_LINES)
    val quote = remember(sung, start, count) {
        sung.subList(start, (start + count).coerceAtMost(sung.size)).joinToString("\n") { it.text }.ifEmpty { line.text }
    }
    val synced = sung.any { it.timeMs > 0 }
    val copyLabel = rememberCopyLabel("Copy")
    // Copying closes the sheet once its button has said so.
    LaunchedEffect(copyLabel.copies) {
        if (copyLabel.copies == 0) return@LaunchedEffect
        delay(COPIED_BEFORE_CLOSE_MS)
        onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = Color(0xFF1F1F1F),
        scrimColor = Color.Black.copy(alpha = 0.45f),
    ) {
        DialogNavigationButtonsOver(Color(0xFF1F1F1F))
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 18.dp).navigationBarsPadding()) {
            Text(
                Lang.name(quote),
                style = TextStyle(fontFamily = lineFont, fontWeight = FontWeight.Bold, fontSize = fixedSp(20f), lineHeight = fixedSp(25f)),
                color = Color.White, maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            Text(
                Lang.name(listOf(state.title, state.artist).filter { it.isNotBlank() }.joinToString(" · ")),
                style = TextStyle(fontFamily = font, fontSize = fixedSp(13f)),
                color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (available > 1) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Lang.t("Lines"),
                        style = TextStyle(fontFamily = font, fontSize = fixedSp(14f), fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    Stepper(Lang.t("Fewer lines"), "−", enabled = count > 1) { count-- }
                    Text(
                        "$count",
                        style = TextStyle(fontFamily = font, fontSize = fixedSp(15f), fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                    Stepper(Lang.t("More lines"), "+", enabled = count < available) { count++ }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (synced && line.timeMs > 0) {
                    MenuPill(Lang.t("Play from here"), highlight) {
                        actions.seek(line.timeMs)
                        onDismiss()
                    }
                }
                MenuPill(copyLabel.text, null) {
                    copyLyrics(context, quote)
                    copyLabel.confirm()
                }
                MenuPill(Lang.t("Share"), null) {
                    shareLyricsText(context, quote, state.title, state.artist)
                    onDismiss()
                }
                MenuPill(Lang.t("Share as image"), null) {
                    // A white highlight would vanish on the card, so the card takes the cover colour then.
                    val accent = if (state.config.highlight == StudioPrefs.HIGHLIGHT_WHITE) state.accent ?: Color.White else highlight
                    LyricCard.share(
                        context, quote, state.title, state.artist,
                        cover = state.cover?.asAndroidBitmap(), blurred = state.blurred?.asAndroidBitmap(),
                        accent = accent.toArgb(), font = state.config.font,
                        onError = { actions.note(Lang.t("Couldn't make the image")) },
                    )
                    onDismiss()
                }
                if (state.title.isNotBlank()) {
                    // Opens the Genius meaning sheet hosted by Now Playing, with the chosen lines to explain.
                    MenuPill(Lang.t("What it means"), null) {
                        onDismiss()
                        com.music.spotui.meaning.SongMeanings.open(
                            state.title, state.artist, state.trackId, "", state.durationMs, quote,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Stepper(description: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(18f), fontWeight = FontWeight.Bold),
        color = Color.White.copy(alpha = if (enabled) 1f else 0.3f),
        modifier = Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f))
            .clickable(enabled = enabled, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = 5.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

@Composable
private fun MenuPill(label: String, accent: Color?, onClick: () -> Unit) {
    val background = accent ?: Color.White.copy(alpha = 0.1f)
    val ink = if (accent == null) Color.White else if (accent.luminance() > 0.5f) Color(0xFF1A1420) else Color.White
    Text(
        label,
        style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(14f), fontWeight = FontWeight.Bold),
        color = ink,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(background).clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
    )
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

/** Puts lyric text on the clipboard. */
internal fun copyLyrics(context: Context, text: String) {
    runCatching {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Lyrics", text))
    }
}

/** Opens the share sheet with the lyrics in quotes, followed by the title and artist. */
internal fun shareLyricsText(context: Context, text: String, title: String, artist: String) {
    val credit = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" · ")
    val body = "“$text”" + if (credit.isEmpty()) "" else "\n\n$credit"
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
    val chooser = Intent.createChooser(send, null)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}

/**
 * Draws lyric lines as a portrait image card (the blurred cover behind the words, the cover,
 * title and artist at the top) and shares it through the app's file provider. Cards are kept in
 * the cache folder `lyric-cards`, which holds only the most recent one.
 */
internal object LyricCard {
    private const val WIDTH = 1080
    private const val HEIGHT = 1350
    private const val MARGIN = 96f
    private val MAIN = Handler(Looper.getMainLooper())
    private val WORK = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue())

    fun share(
        context: Context, text: String, title: String, artist: String,
        cover: Bitmap?, blurred: Bitmap?, accent: Int, font: Int, onError: () -> Unit,
    ) {
        val app = context.applicationContext
        // Copies keep the card independent of the screen, which may release its bitmaps.
        val coverCopy = cover?.takeUnless { it.isRecycled }?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
        val blurredCopy = blurred?.takeUnless { it.isRecycled }?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
        WORK.execute {
            val uri = runCatching {
                val card = render(app, text, title, artist, coverCopy, blurredCopy, accent, font)
                val folder = File(app.cacheDir, "lyric-cards").apply { mkdirs() }
                folder.listFiles()?.forEach { it.delete() }
                val file = File(folder, "lyrics-${System.currentTimeMillis()}.jpg")
                FileOutputStream(file).use { card.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                card.recycle()
                FileProvider.getUriForFile(app, app.packageName + ".lyricshare", file)
            }.getOrNull()
            coverCopy?.recycle()
            blurredCopy?.recycle()
            MAIN.post {
                if (uri == null) {
                    onError()
                    return@post
                }
                val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(null, uri)
                val chooser = Intent.createChooser(send, null)
                if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(chooser) }.onFailure { onError() }
            }
        }
    }

    /** Draws the card. Lyric text starts large and shrinks until it fits the space under the header. */
    fun render(
        context: Context, text: String, title: String, artist: String,
        cover: Bitmap?, blurred: Bitmap?, accent: Int, font: Int,
    ): Bitmap {
        val card = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val full = RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        if (blurred != null) canvas.drawBitmap(blurred, cropTo(blurred, WIDTH, HEIGHT), full, paint)
        else canvas.drawColor(0xFF2A1F35.toInt())
        paint.shader = LinearGradient(
            0f, 0f, 0f, HEIGHT.toFloat(),
            intArrayOf(0x40000000, 0x66000000, 0xD0000000.toInt()), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(full, paint)
        paint.shader = null

        val thumb = 136f
        var textLeft = MARGIN
        if (cover != null) {
            val box = RectF(MARGIN, MARGIN, MARGIN + thumb, MARGIN + thumb)
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, 24f, 24f, Path.Direction.CW) })
            canvas.drawBitmap(cover, cropTo(cover, 1, 1), box, paint)
            canvas.restore()
            textLeft = MARGIN + thumb + 34f
        }
        val headWidth = WIDTH - MARGIN - textLeft
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 46f
            typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, true)
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3FFFFFF.toInt()
            textSize = 36f
            typeface = StudioPrefs.typeface(context, StudioPrefs.FONT_LYRICS, false)
        }
        val middle = MARGIN + thumb / 2f
        canvas.drawText(TextUtils.ellipsize(title, titlePaint, headWidth, TextUtils.TruncateAt.END).toString(), textLeft, middle - 8f, titlePaint)
        canvas.drawText(TextUtils.ellipsize(artist, artistPaint, headWidth, TextUtils.TruncateAt.END).toString(), textLeft, middle + 44f, artistPaint)

        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            typeface = StudioPrefs.typeface(context, font, true)
        }
        val width = (WIDTH - MARGIN * 2).toInt()
        val top = MARGIN + thumb + 90f
        val bottom = HEIGHT - MARGIN - 40f
        var size = 96f
        var layout: StaticLayout
        while (true) {
            lyricPaint.textSize = size
            layout = StaticLayout.Builder.obtain(text, 0, text.length, lyricPaint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.12f)
                .build()
            if (layout.height <= bottom - top || size <= 44f) break
            size -= 4f
        }
        val y = top + ((bottom - top) - layout.height).coerceAtLeast(0f) * 0.35f
        paint.color = accent
        canvas.drawRoundRect(RectF(MARGIN, y - 44f, MARGIN + 84f, y - 32f), 6f, 6f, paint)
        canvas.save()
        canvas.translate(MARGIN, y)
        layout.draw(canvas)
        canvas.restore()
        return card
    }

    /** The part of [source] with the aspect ratio [width] to [height], centred. */
    private fun cropTo(source: Bitmap, width: Int, height: Int): Rect {
        val wanted = width.toFloat() / height
        val actual = source.width.toFloat() / source.height
        return if (actual > wanted) {
            val w = (source.height * wanted).toInt()
            val left = (source.width - w) / 2
            Rect(left, 0, left + w, source.height)
        } else {
            val h = (source.width / wanted).toInt()
            val topEdge = (source.height - h) / 2
            Rect(0, topEdge, source.width, topEdge + h)
        }
    }
}
