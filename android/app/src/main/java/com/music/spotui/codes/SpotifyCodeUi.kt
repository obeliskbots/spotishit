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
package com.music.spotui.codes

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bumptech.glide.Glide
import com.music.spotui.stream.Lang
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

private const val TAG = "SpotifyCodes"
private val SheetBackground = Color(0xFF1C1C1C)
private val Muted = Color(0xFFB3B3B3)

/** The card colour used when the cover has no usable colour or is still loading. */
private const val DEFAULT_CARD = 0x3A3A3A

/** The camera must read the same code twice within this time before it is looked up. */
private const val CONFIRM_MS = 2_000L

/** The open and close state of the code sheet and the scanner, shared by every screen. */
object SpotifyCodeState {
    /** An item whose code is shown: its `spotify:` URI, the names under the cover and the cover. */
    data class Item(val uri: String, val title: String, val subtitle: String, val cover: String)

    /** The item whose code sheet is open, or null. */
    var item by mutableStateOf<Item?>(null)
        private set

    /** Whether the scanner is open. */
    var scanning by mutableStateOf(false)
        private set

    /** Opens the code sheet for [uri]. Kinds that have no code are ignored. */
    @JvmStatic
    @JvmOverloads
    fun show(uri: String, title: String, subtitle: String = "", cover: String = "") {
        if (SpotifyCodes.webLink(uri) == null) return
        item = Item(uri, title, subtitle, cover)
    }

    /** Opens the scanner, closing the code sheet if it is open. */
    @JvmStatic
    fun scan() {
        item = null
        scanning = true
    }

    internal fun closeCode() {
        item = null
    }

    internal fun closeScanner() {
        scanning = false
    }
}

/** A Spotify Code: a sound wave beside a circle, the symbol used for showing and scanning codes. */
val SpotifyCodeIcon: ImageVector by lazy {
    ImageVector.Builder(name = "SpotifyCode", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes(
                "M4.5,12m-2.5,0a2.5,2.5 0 1 1 5,0a2.5,2.5 0 1 1 -5,0" +
                    "M9.5,10.5V13.5M12,8V16M14.5,9.5V14.5M17,6.5V17.5M19.5,10V14M22,11.5V12.5",
            ),
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** Draws the code sheet and the scanner when either is open. Placed once, above all screens. */
@Composable
fun SpotifyCodeHost() {
    SpotifyCodeState.item?.let { item ->
        CodeSheet(item, onDismiss = { SpotifyCodeState.closeCode() })
    }
    if (SpotifyCodeState.scanning) {
        ScannerDialog(onDismiss = { SpotifyCodeState.closeScanner() })
    }
}

/** The loaded pictures of a code card. */
private class CardArt(val color: Int, val cover: Bitmap?, val code: Bitmap?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeSheet(item: SpotifyCodeState.Item, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var attempt by remember(item) { mutableIntStateOf(0) }
    var art by remember(item) { mutableStateOf<CardArt?>(null) }
    var failed by remember(item) { mutableStateOf(false) }
    var sharing by remember(item) { mutableStateOf(false) }

    LaunchedEffect(item, attempt) {
        failed = false
        val loaded = loadArt(context.applicationContext, item)
        art = loaded
        failed = loaded.code == null
    }

    val cardColor by animateColorAsState(
        targetValue = Color(0xFF000000.toInt() or (art?.color ?: DEFAULT_CARD)),
        animationSpec = tween(350),
        label = "codeCard",
    )
    val lightBars = SpotifyCodes.lightBarsOn(art?.color ?: DEFAULT_CARD)
    val onCard = if (lightBars) Color.White else Color(0xFF121212)

    com.music.spotui.ui.components.AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SheetBackground,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Scrolls when the screen is too short for the code and its buttons.
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 18.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(Lang.t("Spotify Code"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardColor)
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val cover = art?.cover
                Box(
                    modifier = Modifier
                        .size(196.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x22FFFFFF)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (cover != null) {
                        Image(
                            bitmap = cover.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    if (item.title.isBlank()) Lang.t("Untitled") else Lang.name(item.title),
                    color = onCard,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                if (item.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        Lang.name(item.subtitle),
                        color = onCard.copy(alpha = 0.75f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(18.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(4f),
                    contentAlignment = Alignment.Center,
                ) {
                    val code = art?.code
                    when {
                        code != null -> Image(
                            bitmap = code.asImageBitmap(),
                            contentDescription = Lang.t("Spotify Code"),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                Lang.t("Couldn't load the code. Check your connection."),
                                color = onCard,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Pill(Lang.t("Try again"), filled = false, tint = onCard) {
                                art = null
                                attempt++
                            }
                        }
                        else -> CircularProgressIndicator(color = onCard, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(
                    if (sharing) Lang.t("Preparing…") else Lang.t("Share"),
                    filled = true,
                    enabled = art?.code != null && !sharing,
                ) {
                    val ready = art ?: return@Pill
                    sharing = true
                    scope.launch {
                        val ok = share(context, item, ready)
                        sharing = false
                        if (!ok) AppNotice.error(Lang.t("Couldn't share the code"))
                    }
                }
                Pill(Lang.t("Scan a code"), filled = false) { SpotifyCodeState.scan() }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                Lang.t("Point the Spotify app or Spotishit's scanner at this code to open it."),
                color = Muted,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Loads the cover, picks the card colour from it and loads the code picture on that colour. */
private suspend fun loadArt(context: Context, item: SpotifyCodeState.Item): CardArt = withContext(Dispatchers.IO) {
    val cover = item.cover.takeIf { it.isNotBlank() }?.let { url ->
        runCatching {
            Glide.with(context).asBitmap()
                .load(com.music.spotui.stream.PlaybackArtwork.model(url))
                .submit(640, 640)
                .get(15, TimeUnit.SECONDS)
        }.getOrNull()
    }
    val color = cover?.let { cardColor(it) } ?: DEFAULT_CARD
    val code = runCatching {
        Glide.with(context).asBitmap()
            .load(SpotifyCodes.imageUrl(item.uri, color, SpotifyCodes.lightBarsOn(color), 960))
            .submit()
            .get(15, TimeUnit.SECONDS)
    }.onFailure { Log.w(TAG, "code picture failed: ${it.javaClass.simpleName}") }.getOrNull()
    CardArt(color, cover, code)
}

/** The card colour for a cover: its most vivid colour, darkened when it is very light. */
private fun cardColor(cover: Bitmap): Int {
    val small = Bitmap.createScaledBitmap(cover, 64, 64, true)
    val palette = androidx.palette.graphics.Palette.from(small).generate()
    val rgb = (palette.vibrantSwatch ?: palette.darkVibrantSwatch ?: palette.dominantSwatch)?.rgb ?: return DEFAULT_CARD
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(rgb, hsv)
    // Very light cards wash out the cover's edges, so their brightness is capped.
    hsv[2] = min(hsv[2], 0.82f)
    return android.graphics.Color.HSVToColor(hsv) and 0xffffff
}

/** Draws the shareable 1080 x 1350 picture and hands it to the system share sheet. */
private suspend fun share(context: Context, item: SpotifyCodeState.Item, art: CardArt): Boolean {
    val code = art.code ?: return false
    val picture = withContext(Dispatchers.Default) { runCatching { drawCard(item, art, code) }.getOrNull() } ?: return false
    val uri = com.music.spotui.replay.ui.cacheForSharing(context, picture, "spotify-code.png") ?: return false
    val link = SpotifyCodes.webLink(item.uri)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        if (link != null) putExtra(Intent.EXTRA_TEXT, link)
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(send, Lang.t("Share")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}

private fun drawCard(item: SpotifyCodeState.Item, art: CardArt, code: Bitmap): Bitmap {
    val width = 1080
    val height = 1350
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(0xFF000000.toInt() or art.color)
    val light = SpotifyCodes.lightBarsOn(art.color)
    val ink = if (light) 0xFFFFFFFF.toInt() else 0xFF121212.toInt()

    val coverSize = 640f
    val coverTop = 120f
    val coverRect = RectF((width - coverSize) / 2f, coverTop, (width + coverSize) / 2f, coverTop + coverSize)
    val cover = art.cover
    if (cover != null) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = max(coverSize / cover.width, coverSize / cover.height)
        val matrix = android.graphics.Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate(
            coverRect.left + (coverSize - cover.width * scale) / 2f,
            coverRect.top + (coverSize - cover.height * scale) / 2f,
        )
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
    } else {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
    }

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        textSize = 54f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val title = TextUtils.ellipsize(item.title, titlePaint, 920f, TextUtils.TruncateAt.END).toString()
    canvas.drawText(title, width / 2f, 870f, titlePaint)
    if (item.subtitle.isNotBlank()) {
        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            alpha = 190
            textSize = 38f
            textAlign = Paint.Align.CENTER
        }
        val sub = TextUtils.ellipsize(item.subtitle, subPaint, 920f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(sub, width / 2f, 930f, subPaint)
    }

    val codeWidth = 880f
    val codeHeight = codeWidth * code.height / code.width
    val codeRect = RectF((width - codeWidth) / 2f, 1000f, (width + codeWidth) / 2f, 1000f + codeHeight)
    canvas.drawBitmap(code, null, codeRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return out
}

@Composable
private fun Pill(
    label: String,
    filled: Boolean,
    enabled: Boolean = true,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (filled) tint.copy(alpha = if (enabled) 1f else 0.5f) else tint.copy(alpha = 0.14f))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 22.dp, vertical = 11.dp),
    ) {
        Text(
            label,
            color = if (filled) Color.Black else tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** What the scanner shows. */
private sealed class ScanState {
    /** The camera is running and no code has been read yet. */
    data object Looking : ScanState()

    /** A code was read and is being looked up. */
    data object Checking : ScanState()

    /** A code was read but could not be opened. */
    data class Problem(val title: String, val detail: String) : ScanState()
}

@Composable
private fun ScannerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var refusals by remember { mutableIntStateOf(0) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<ScanState>(ScanState.Looking) }
    var readingPicture by remember { mutableStateOf(false) }
    val paused = remember { AtomicBoolean(false) }
    val dismiss by rememberUpdatedState(onDismiss)

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) refusals++
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permission.launch(Manifest.permission.CAMERA)
    }

    // Looks the code up and opens what it points at. A reference that the lookup cannot place
    // leaves the scanner open with an explanation.
    fun resolve(reference: Long) {
        if (state == ScanState.Checking) return
        paused.set(true)
        state = ScanState.Checking
        scope.launch {
            when (val result = SpotifyCodes.lookup(context, reference)) {
                is CodeLookup.Found -> {
                    if (SpotifyCodes.open(context, result.uri)) {
                        dismiss()
                    } else {
                        state = ScanState.Problem(
                            Lang.t("Can't open this yet"),
                            Lang.t("This code points to something Spotishit can't open yet."),
                        )
                    }
                }
                CodeLookup.Unknown -> state = ScanState.Problem(
                    Lang.t("Code not recognised"),
                    Lang.t("This code isn't linked to anything on Spotify."),
                )
                is CodeLookup.Failed -> state = ScanState.Problem(Lang.t("Couldn't check the code"), Lang.t(result.message))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        readingPicture = true
        paused.set(true)
        scope.launch {
            val reference = readPicture(context, uri)
            readingPicture = false
            if (reference != null) {
                resolve(reference)
            } else {
                paused.set(state != ScanState.Looking)
                AppNotice.warning(Lang.t("No Spotify Code found"))
            }
        }
    }
    fun pickPicture() {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = false, bottom = Color.Black)
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            val cameraOn = hasPermission && cameraError == null
            if (cameraOn) {
                CameraCodePreview(
                    paused = paused,
                    onReference = { resolve(it) },
                    onError = { cameraError = it },
                )
                // A wide frame the shape of a code, to show where to hold it.
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.82f)
                        .aspectRatio(3.2f)
                        .border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(18.dp)),
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 36.dp, start = 28.dp, end = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(Lang.t("Scan a Spotify Code"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (cameraOn) Lang.t("Hold the code inside the frame, level with the screen.")
                    else Lang.t("Pick a picture of a code, or allow the camera to scan one."),
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }

            // The panel near the bottom: progress, a problem, or the camera request.
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val current = state
                when {
                    current == ScanState.Checking || readingPicture -> Panel {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (readingPicture) Lang.t("Reading the picture…") else Lang.t("Found a code. Opening…"),
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                    }
                    current is ScanState.Problem -> Panel {
                        Text(Lang.name(current.title), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(6.dp))
                        Text(current.detail, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        Pill(Lang.t("Try again"), filled = true) {
                            state = ScanState.Looking
                            paused.set(false)
                        }
                    }
                    !cameraOn -> Panel {
                        Text(
                            if (cameraError != null) Lang.t("Camera unavailable") else Lang.t("Camera access is off"),
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            cameraError?.let { Lang.t(it) } ?: Lang.t("Spotishit uses the camera only while this scanner is open."),
                            color = Muted,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        if (cameraError == null) {
                            Spacer(Modifier.height(16.dp))
                            Pill(Lang.t("Allow camera"), filled = true) {
                                if (refusals >= 2) {
                                    // Android stops showing the request after two refusals, so the
                                    // app's settings page is opened instead.
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                } else {
                                    permission.launch(Manifest.permission.CAMERA)
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Pill(Lang.t("Pick a picture"), filled = false, enabled = !readingPicture) { pickPicture() }
                Pill(Lang.t("Close"), filled = false) { onDismiss() }
            }
        }
    }

    // A permission granted on the app's settings page is noticed when the app comes back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !hasPermission) {
                hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            paused.set(true)
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE6202020))
            .padding(horizontal = 24.dp, vertical = 22.dp)
            .width(260.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

/** Decodes a picked picture at up to 1600 pixels on its long side and reads a code from it. */
private suspend fun readPicture(context: Context, uri: Uri): Long? = withContext(Dispatchers.Default) {
    runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longSide = max(bounds.outWidth, bounds.outHeight)
        if (longSide <= 0) return@runCatching null
        var sample = 1
        while (longSide / (sample * 2) >= 1600) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return@runCatching null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        SpotifyCodeReader.readArgb(pixels, bitmap.width, bitmap.height)
    }.onFailure { Log.w(TAG, "picture read failed: ${it.javaClass.simpleName}") }.getOrNull()
}

@Composable
private fun CameraCodePreview(paused: AtomicBoolean, onReference: (Long) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val report by rememberUpdatedState(onReference)
    val fail by rememberUpdatedState(onError)
    val holder = remember { CodeCamera(context, paused, { report(it) }, { fail(it) }) }
    DisposableEffect(Unit) {
        onDispose { holder.close() }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        fillView(this@apply)
                        holder.start(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                        fillView(this@apply)
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        holder.close()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
    )
}

/**
 * Scales the 1280 x 720 camera picture so that it fills [view] without being stretched, cutting
 * off the edges that do not fit.
 */
private fun fillView(view: TextureView) {
    val width = view.width.toFloat()
    val height = view.height.toFloat()
    if (width <= 0f || height <= 0f) return
    val picture = if (height > width) 720f / 1280f else 1280f / 720f
    val shape = width / height
    val matrix = android.graphics.Matrix()
    if (shape < picture) matrix.setScale(picture / shape, 1f, width / 2f, height / 2f)
    else matrix.setScale(1f, shape / picture, width / 2f, height / 2f)
    view.setTransform(matrix)
}

/**
 * Runs the back camera for the scanner and reads codes from its frames on a background thread.
 * A reference is reported only after two frames within [CONFIRM_MS] gave the same value, so a
 * single misread frame never opens anything.
 */
internal class CodeCamera(
    private val context: Context,
    private val paused: AtomicBoolean,
    private val onReference: (Long) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var lastFrameMs = 0L
    private var frames = 0
    private var lastReference = -1L
    private var lastReferenceMs = 0L

    @SuppressLint("MissingPermission")
    fun start(surfaceTexture: SurfaceTexture) {
        try {
            val worker = HandlerThread("SpotishitCodeCamera").apply { start() }
            val handler = Handler(worker.looper)
            thread = worker
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
            if (cameraId == null) {
                onError("No camera found on this device.")
                return
            }
            surfaceTexture.setDefaultBufferSize(1280, 720)
            val surface = Surface(surfaceTexture)
            previewSurface = surface
            val frameReader = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2)
            frameReader.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (paused.get() || now - lastFrameMs < 120L) return@setOnImageAvailableListener
                    lastFrameMs = now
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val data = ByteArray(buffer.remaining())
                    buffer.get(data)
                    val reference = readFrame(data, image.width, image.height, plane.rowStride)
                    if (reference != null) confirm(reference, now)
                } finally {
                    image.close()
                }
            }, handler)
            imageReader = frameReader

            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (!keep(device, worker)) {
                            device.close()
                            return
                        }
                        runCatching {
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                addTarget(frameReader.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            @Suppress("DEPRECATION")
                            device.createCaptureSession(
                                listOf(surface, frameReader.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(s: CameraCaptureSession) {
                                        session = s
                                        runCatching { s.setRepeatingRequest(request.build(), null, handler) }
                                    }

                                    override fun onConfigureFailed(s: CameraCaptureSession) {
                                        main.post { onError("Could not open camera.") }
                                    }
                                },
                                handler,
                            )
                        }.onFailure { main.post { onError("Could not open camera.") } }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        main.post { onError("The camera is in use by another app.") }
                    }
                },
                handler,
            )
        } catch (t: Throwable) {
            onError("Could not open camera.")
        }
    }

    /** Keeps [device], opened by [worker]; false when the scanner was left while the camera was being opened. */
    private fun keep(device: CameraDevice, worker: HandlerThread): Boolean = synchronized(this) {
        (thread === worker).also { if (it) camera = device }
    }

    /**
     * Reads one frame. Every other frame only the middle of the picture is searched, which helps
     * when the surroundings are much brighter or darker than the code.
     */
    private fun readFrame(data: ByteArray, width: Int, height: Int, rowStride: Int): Long? {
        frames++
        if (frames % 2 == 0) return SpotifyCodeReader.read(data, width, height, rowStride)
        val cropWidth = width * 3 / 4
        val cropHeight = height * 3 / 4
        val left = (width - cropWidth) / 2
        val top = (height - cropHeight) / 2
        val crop = ByteArray(cropWidth * cropHeight)
        for (y in 0 until cropHeight) {
            System.arraycopy(data, (top + y) * rowStride + left, crop, y * cropWidth, cropWidth)
        }
        return SpotifyCodeReader.read(crop, cropWidth, cropHeight, cropWidth)
    }

    private fun confirm(reference: Long, now: Long) {
        if (reference == lastReference && now - lastReferenceMs <= CONFIRM_MS) {
            lastReference = -1L
            paused.set(true)
            main.post { onReference(reference) }
        } else {
            lastReference = reference
            lastReferenceMs = now
        }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        val worker = thread
        val opened = synchronized(this) {
            thread = null
            camera.also { camera = null }
        }
        runCatching { opened?.close() }
        val frames = imageReader
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        if (worker != null) {
            // Closing the reader also closes the frame being read, so the worker thread closes it
            // after that frame.
            Handler(worker.looper).post { runCatching { frames?.close() } }
            // The camera reports on the worker thread that it closed, or that it is open only now and
            // is to be closed, so the thread is ended a little later instead of at once.
            main.postDelayed({ runCatching { worker.quitSafely() } }, if (opened == null) 10_000L else 1_000L)
        }
    }
}
