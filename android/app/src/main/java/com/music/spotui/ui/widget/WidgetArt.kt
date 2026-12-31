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

package com.music.spotui.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.Log
import android.util.LruCache
import androidx.core.content.ContextCompat
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import com.music.spotui.R
import com.music.spotui.ui.notification.PhoneCovers
import com.music.spotui.ui.notification.SessionCover
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Colours taken from a cover: the two tint ends and a vivid accent (0 when the cover has none). */
internal data class CoverColors(val top: Int, val bottom: Int, val accent: Int)

/**
 * Images for the widgets. Covers are downloaded once at a fixed size into the app cache, and
 * the rounded, cropped or blurred versions the layouts need are made from those files and kept
 * in memory, so redrawing a widget does not decode or download again.
 *
 * Every bitmap is made at the size the widget shows it, which keeps each update small: Android
 * limits the bitmap memory of one widget update to about one and a half screens.
 */
internal object WidgetArt {
    private const val TAG = "SpotishitWidgets"

    /** Edge of the stored cover of the current track. */
    const val TRACK_PX = 384

    /** Edge of a stored suggestion cover. */
    const val TILE_PX = 192

    /** Longest time one cover download may take. */
    private const val FETCH_TIMEOUT_S = 20L

    /** Socket timeout for a cover download, long enough for slow mobile networks. */
    private const val SOCKET_TIMEOUT_MS = 15_000

    /**
     * Processed bitmaps, keyed by source and shape, at most about 8 MB. After each complete drawing
     * of every widget only the bitmaps that drawing used are kept (see [endDrawing]), so the
     * covers of earlier tracks do not stay in memory while the app is used for a long time.
     */
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** Keys read or stored since [beginDrawing], or null while no complete drawing runs. */
    private var drawingKeys: MutableSet<String>? = null

    /** Guards [drawingKeys]. */
    private val drawingLock = Any()

    /** The processed bitmap for [key], noted as used by the current drawing. */
    private fun recall(key: String): Bitmap? = memory.get(key)?.also { noteUsed(key) }

    /** Stores [bitmap] under [key] and notes it as used by the current drawing. */
    private fun keep(key: String, bitmap: Bitmap) {
        memory.put(key, bitmap)
        noteUsed(key)
    }

    private fun noteUsed(key: String) {
        synchronized(drawingLock) { drawingKeys?.add(key) }
    }

    /** Starts noting the bitmaps used by a drawing of every placed widget. Widget worker thread. */
    fun beginDrawing() {
        synchronized(drawingLock) { drawingKeys = HashSet() }
    }

    /**
     * Ends the drawing started by [beginDrawing]. When [complete], every processed bitmap that
     * drawing did not use is dropped; the next drawing that needs one makes it again from the
     * stored cover file. A drawing that stopped early keeps everything.
     */
    fun endDrawing(complete: Boolean) {
        val used = synchronized(drawingLock) { drawingKeys.also { drawingKeys = null } } ?: return
        if (!complete) return
        for (key in memory.snapshot().keys) {
            if (key !in used) memory.remove(key)
        }
    }

    /** Folder for the widget images, inside the app cache. */
    fun dir(context: Context): File = File(context.cacheDir, "widget").apply { mkdirs() }

    /** File name stem for [url]. */
    private fun stem(url: String): String = Integer.toHexString(url.hashCode()) + "_" + url.length

    /** The stored file for [url] at [px], which may not exist yet. */
    fun file(context: Context, url: String, px: Int): File = File(dir(context), "c_${stem(url)}_$px.jpg")

    /** The stored file for [url] at [px] when it has been downloaded, else null. */
    fun cached(context: Context, url: String, px: Int): File? =
        url.takeIf { it.isNotBlank() }?.let { file(context, it, px) }?.takeIf { it.isFile && it.length() > 0L }

    /**
     * Stores [url] as a [px] square and returns the file, or null when it could not be loaded.
     * The cover is taken from the copies the lock screen and the app already hold when there are
     * any (see [SessionCover]), so a cover that shows elsewhere also shows here without waiting
     * on the network; otherwise it is downloaded. Blocks, so it runs on the widget worker thread
     * only.
     */
    fun fetch(context: Context, url: String, px: Int): File? {
        if (url.isBlank()) return null
        cached(context, url, px)?.let { return it }
        val started = coverGeneration
        val target = file(context, url, px)
        val app = context.applicationContext
        return runCatching {
            val loaded = loader(app, url, px) ?: return@runCatching null
            val square = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            Canvas(square).drawBitmap(
                loaded,
                cropMatrix(loaded.width, loaded.height, px, px),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            val temp = File(target.path + ".tmp")
            temp.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            // A download that started before the covers were deleted for an account change is
            // not stored, so it cannot bring back a cover of the previous account (M47).
            synchronized(fileLock) {
                if (coverGeneration != started) {
                    temp.delete()
                    return@runCatching null
                }
                if (!temp.renameTo(target)) temp.delete()
            }
            target.takeIf { it.isFile }
        }.onFailure { Log.w(TAG, "A widget cover could not be loaded: ${it.javaClass.simpleName}") }.getOrNull()
    }

    /** Deletes stored covers that are not in [keep] and were not used in the last two days. */
    fun prune(context: Context, keep: Set<File>) {
        val cutoff = System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000
        dir(context).listFiles()?.forEach { entry ->
            if (entry !in keep && entry.lastModified() < cutoff) entry.delete()
        }
        // Files from the previous widget version.
        dir(context).listFiles { entry -> entry.name.startsWith("art_") || entry.name.startsWith("shortcut_") }
            ?.forEach { it.delete() }
    }

    /** Colours for the album styles, from the stored cover. */
    fun colors(file: File): CoverColors? {
        val bitmap = decode(file, 128) ?: return null
        val palette = Palette.from(bitmap).generate()
        val (top, bottom) = WidgetRules.ambience(palette.darkVibrantSwatch?.rgb, palette.mutedSwatch?.rgb)
        val accent = palette.vibrantSwatch?.rgb
            ?: palette.lightVibrantSwatch?.rgb
            ?: palette.lightMutedSwatch?.rgb
            ?: 0
        return CoverColors(top, bottom, accent)
    }

    /**
     * A square cover of [px] with all corners rounded by [radiusPx], or null when [file] is null or
     * cannot be read. [leftOnly] rounds only the left corners, for a cover at the start of a pill.
     */
    fun rounded(file: File?, px: Int, radiusPx: Float, leftOnly: Boolean = false): Bitmap? {
        if (file == null) return null
        val size = px.coerceIn(16, TRACK_PX)
        val key = "r|${file.path}|$size|${radiusPx.roundToInt()}|$leftOnly"
        recall(key)?.let { return it }
        val source = decode(file, size) ?: return null
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(size / source.width.toFloat(), size / source.height.toFloat()) })
            }
        }
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        Canvas(out).drawPath(roundPath(rect, radiusPx.coerceIn(0f, size / 2f), leftOnly), paint)
        keep(key, out)
        return out
    }

    /**
     * The cover for the cover widget: cropped to the widget's [widthPx] by [heightPx], darkened at
     * the top and bottom so the white text and buttons stay readable, with rounded corners.
     */
    fun poster(file: File?, widthPx: Int, heightPx: Int, radiusPx: Float, darken: Boolean): Bitmap? {
        if (file == null || widthPx <= 0 || heightPx <= 0) return null
        val key = "p|${file.path}|$widthPx|$heightPx|${radiusPx.roundToInt()}|$darken"
        recall(key)?.let { return it }
        val source = decode(file, max(widthPx, heightPx)) ?: return null
        val out = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(cropMatrix(source.width, source.height, widthPx, heightPx))
            }
        }
        val shape = roundPath(rect, radiusPx.coerceIn(0f, min(widthPx, heightPx) / 2f), false)
        canvas.drawPath(shape, paint)
        if (darken) {
            val shade = Paint(Paint.ANTI_ALIAS_FLAG)
            shade.shader = LinearGradient(
                0f, 0f, 0f, heightPx * 0.32f,
                0x73000000, 0x00000000, Shader.TileMode.CLAMP,
            )
            canvas.drawPath(shape, shade)
            shade.shader = LinearGradient(
                0f, heightPx * 0.38f, 0f, heightPx.toFloat(),
                intArrayOf(0x00000000, 0x8c000000.toInt(), 0xd9000000.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(shape, shade)
        }
        keep(key, out)
        return out
    }

    /**
     * A strongly blurred cover in the widget's proportions, for the Artwork style. It is made
     * small ([widthPx] is at most about 120) because the blur hides any lack of detail.
     */
    fun blurred(file: File?, widthPx: Int, heightPx: Int, radiusPx: Float): Bitmap? {
        if (file == null || widthPx <= 0 || heightPx <= 0) return null
        val key = "b|${file.path}|$widthPx|$heightPx|${radiusPx.roundToInt()}"
        recall(key)?.let { return it }
        val source = decode(file, 96) ?: return null
        // Blur a small copy, then scale it up to the output with filtering.
        val smallW = max(8, widthPx / 6)
        val smallH = max(8, heightPx / 6)
        val small = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(
            source,
            cropMatrix(source.width, source.height, smallW, smallH),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        boxBlur(small, max(1, min(smallW, smallH) / 6))
        val out = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(widthPx / smallW.toFloat(), heightPx / smallH.toFloat()) })
            }
        }
        val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())
        Canvas(out).drawPath(roundPath(rect, radiusPx.coerceIn(0f, min(widthPx, heightPx) / 2f), false), paint)
        keep(key, out)
        return out
    }

    /**
     * The Liked Songs tile: a violet to blue gradient with a white heart, made at [px] with the
     * given corner radius.
     */
    fun likedTile(context: Context, px: Int, radiusPx: Float, leftOnly: Boolean = false): Bitmap {
        val size = px.coerceIn(16, TRACK_PX)
        val key = "liked|$size|${radiusPx.roundToInt()}|$leftOnly"
        recall(key)?.let { return it }
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), 0xff4a1fb8.toInt(), 0xff9ab8d9.toInt(), Shader.TileMode.CLAMP)
        }
        canvas.drawPath(roundPath(rect, radiusPx.coerceIn(0f, size / 2f), leftOnly), paint)
        ContextCompat.getDrawable(context, R.drawable.wgt_ic_heart_filled)?.let { heart ->
            val inset = (size * 0.3f).roundToInt()
            heart.setBounds(inset, inset, size - inset, size - inset)
            heart.draw(canvas)
        }
        keep(key, out)
        return out
    }

    /**
     * A stand-in for a cover that has not been downloaded: a rounded square in [background]
     * with a music note in [icon].
     */
    fun placeholder(context: Context, px: Int, radiusPx: Float, background: Int, icon: Int, leftOnly: Boolean = false): Bitmap {
        val size = px.coerceIn(16, TRACK_PX)
        val key = "ph|$size|${radiusPx.roundToInt()}|$background|$icon|$leftOnly"
        recall(key)?.let { return it }
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawPath(roundPath(rect, radiusPx.coerceIn(0f, size / 2f), leftOnly), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background })
        ContextCompat.getDrawable(context, R.drawable.wgt_ic_note)?.mutate()?.let { note ->
            val inset = (size * 0.32f).roundToInt()
            note.setBounds(inset, inset, size - inset, size - inset)
            note.setTint(icon)
            note.draw(canvas)
        }
        keep(key, out)
        return out
    }

    /**
     * The cover as a record: a black disc with grooves and a soft sheen, with the cover as the
     * round label in the middle. Made at [px] square; null when [file] cannot be read.
     */
    fun vinyl(file: File?, px: Int): Bitmap? {
        if (file == null) return null
        val size = px.coerceIn(24, TRACK_PX)
        val key = "v|${file.path}|$size"
        recall(key)?.let { return it }
        val source = decode(file, size) ?: return null
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val c = size / 2f
        val r = c - 0.5f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xff0b0b0d.toInt()
        canvas.drawCircle(c, c, r, paint)
        // Grooves: thin rings of slightly lighter black.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(0.6f, size / 260f)
        var ring = r * 0.96f
        var step = 0
        while (ring > r * 0.5f) {
            paint.color = if (step % 3 == 0) 0x2effffff else 0x14ffffff
            canvas.drawCircle(c, c, ring, paint)
            ring -= max(1.2f, size / 90f)
            step++
        }
        // A sheen across the disc, as light falling on the record.
        paint.style = Paint.Style.FILL
        paint.shader = SweepGradient(
            c, c,
            intArrayOf(0x00ffffff, 0x26ffffff, 0x00ffffff, 0x00ffffff, 0x1fffffff, 0x00ffffff),
            floatArrayOf(0f, 0.12f, 0.25f, 0.5f, 0.62f, 0.75f),
        )
        canvas.drawCircle(c, c, r, paint)
        paint.shader = null
        // The label, drawn opaque (the grooves left a faint colour in the paint).
        val label = r * 0.5f
        paint.color = 0xff000000.toInt()
        paint.shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    val scale = (label * 2f) / min(source.width, source.height).toFloat()
                    setScale(scale, scale)
                    postTranslate(c - source.width * scale / 2f, c - source.height * scale / 2f)
                },
            )
        }
        canvas.drawCircle(c, c, label, paint)
        paint.shader = null
        paint.color = 0xff0b0b0d.toInt()
        canvas.drawCircle(c, c, max(1.5f, size * 0.022f), paint)
        keep(key, out)
        return out
    }

    /**
     * [art] with a soft light of [color] around it. The result is [GLOW_SCALE] times larger than
     * [art] so the light has room; [round] shapes the light as a circle instead of a rounded square.
     */
    fun glow(art: Bitmap, color: Int, round: Boolean, key: String): Bitmap {
        val cacheKey = "g|$key|${art.width}|$color|$round"
        recall(cacheKey)?.let { return it }
        val size = (art.width * GLOW_SCALE).roundToInt()
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val c = size / 2f
        val half = art.width / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = (color and 0x00ffffff) or 0xb0000000.toInt()
        paint.maskFilter = BlurMaskFilter(art.width * 0.11f, BlurMaskFilter.Blur.NORMAL)
        val inset = half * 0.9f
        if (round) {
            canvas.drawCircle(c, c + art.width * 0.03f, inset, paint)
        } else {
            canvas.drawRoundRect(RectF(c - inset, c - inset + art.width * 0.04f, c + inset, c + inset + art.width * 0.04f), half * 0.3f, half * 0.3f, paint)
        }
        paint.maskFilter = null
        paint.shader = RadialGradient(c, c, c, (color and 0x00ffffff) or 0x40000000, color and 0x00ffffff, Shader.TileMode.CLAMP)
        canvas.drawCircle(c, c, c, paint)
        paint.shader = null
        canvas.drawBitmap(art, c - half, c - half, Paint(Paint.FILTER_BITMAP_FLAG))
        keep(cacheKey, out)
        return out
    }

    /** How much larger a bitmap with [glow] is than the artwork inside it. */
    const val GLOW_SCALE = 1.3f

    /**
     * Deletes every stored cover and forgets the processed bitmaps, so covers of shortcuts and
     * rows of an account that is no longer signed in do not stay on the phone. Covers still
     * needed are downloaded again at the next drawing.
     */
    fun forgetCovers(context: Context) {
        memory.evictAll()
        synchronized(fileLock) {
            coverGeneration++
            val current = WidgetState.prefs(context).getString(WidgetState.KEY_ART_FILE, "")
            dir(context).listFiles { entry -> entry.name.startsWith("c_") && entry.path != current }?.forEach { it.delete() }
        }
    }

    /**
     * Loads the cover [url] for a [px] square: from the copies the lock screen and the app hold,
     * else from the network. Blocks. Tests replace it.
     */
    @Volatile internal var loader: (Context, String, Int) -> Bitmap? = { app, url, px ->
        val manager = Glide.with(app)
        val cover = SessionCover.load(app, manager, url, px * 2)
        // A song of the phone has no other place to take a cover from.
        if (cover != null || PhoneCovers.isOne(url)) cover
        else manager.asBitmap().load(url).centerCrop().timeout(SOCKET_TIMEOUT_MS)
            .submit(px, px).get(FETCH_TIMEOUT_S, TimeUnit.SECONDS)
    }

    /** Orders the storing of a downloaded cover with [forgetCovers]. */
    private val fileLock = Any()

    /** Raised by [forgetCovers]; a download that started under an older value is not stored. */
    @Volatile private var coverGeneration = 0L

    /** Forgets the processed bitmaps, for example after the style changed. */
    fun clearMemory() = memory.evictAll()

    /**
     * Keeps at most [bytes] of processed bitmaps, dropping the least recently drawn first, so
     * the bitmaps of earlier tracks go and those of the current drawing stay.
     */
    fun trimMemory(bytes: Int) = memory.trimToSize(bytes)

    /** Decodes [file] at about [px] on its longer side, or null when it cannot be read. */
    private fun decode(file: File, px: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** A matrix that scales a [sw] by [sh] image to cover [dw] by [dh], centred. */
    private fun cropMatrix(sw: Int, sh: Int, dw: Int, dh: Int): Matrix {
        val scale = max(dw / sw.toFloat(), dh / sh.toFloat())
        return Matrix().apply {
            setScale(scale, scale)
            postTranslate((dw - sw * scale) / 2f, (dh - sh * scale) / 2f)
        }
    }

    /** A rectangle path with rounded corners; [leftOnly] keeps the right corners square. */
    private fun roundPath(rect: RectF, radius: Float, leftOnly: Boolean): Path {
        val right = if (leftOnly) 0f else radius
        val radii = floatArrayOf(radius, radius, right, right, right, right, radius, radius)
        return Path().apply { addRoundRect(rect, radii, Path.Direction.CW) }
    }

    /** Three passes of a box blur with [radius] pixels, in place. Used only on small bitmaps. */
    private fun boxBlur(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val buffer = IntArray(w * h)
        repeat(3) {
            pass(pixels, buffer, w, h, radius, horizontal = true)
            pass(buffer, pixels, w, h, radius, horizontal = false)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val length = if (horizontal) w else h
        for (line in 0 until lines) {
            var r = 0
            var g = 0
            var b = 0
            val window = radius * 2 + 1
            fun at(i: Int): Int {
                val index = i.coerceIn(0, length - 1)
                return if (horizontal) src[line * w + index] else src[index * w + line]
            }
            for (i in -radius..radius) {
                val c = at(i)
                r += (c shr 16) and 0xff
                g += (c shr 8) and 0xff
                b += c and 0xff
            }
            for (i in 0 until length) {
                val out = (0xff shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
                if (horizontal) dst[line * w + i] = out else dst[i * w + line] = out
                val add = at(i + radius + 1)
                val remove = at(i - radius)
                r += ((add shr 16) and 0xff) - ((remove shr 16) and 0xff)
                g += ((add shr 8) and 0xff) - ((remove shr 8) and 0xff)
                b += (add and 0xff) - (remove and 0xff)
            }
        }
    }
}
