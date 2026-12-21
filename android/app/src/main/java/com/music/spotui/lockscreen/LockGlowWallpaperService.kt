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

package com.music.spotui.lockscreen

import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.music.spotui.R
import com.music.spotui.lyrics.LockGlowShader
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.json.JSONObject

/**
 * The lock screen glow wallpaper.
 *
 * While music plays and the lock screen is showing, it draws the moving glow of the song's cover
 * (the same shader as the lyrics screen) with the current lyric line, or the title and artist when
 * the song has no synced lyrics. When the music stops, after a short pause, and on the home screen,
 * it shows the user's own picture remembered by [LockGlow]. The song and the play state come from
 * [LockGlowPublisher] in the main process.
 *
 * It runs in the `:lockglow` process and animates only while it is visible, the glow is showing
 * and Battery Saver is off; otherwise it draws a frame only when something changes.
 */
class LockGlowWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = GlowEngine()

    private class Track(
        val key: String,
        val title: String,
        val artist: String,
        val cover: String,
        val coverReady: Boolean,
        val lyrics: Boolean,
        val lines: List<LockGlowLyrics.Line>,
    )

    private inner class GlowEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private val density = resources.displayMetrics.density
        private var width = 0
        private var height = 0
        private var visible = false

        private var enabled = true
        private var playing = false
        private var positionMs = 0L
        private var atMs = 0L
        private var speed = 1f
        private var stateAtMs = 0L
        private var stoppedAtMs = 0L
        private var keyguardLocked = true

        private var track: Track? = null
        private var coverShown = ""
        private var blurPrevious: Bitmap? = null
        private var blurCurrent: Bitmap? = null
        private var coverChangedAt = 0L
        private var accent = Color.rgb(255, 83, 100)

        private var picture: Bitmap? = null
        private var pictureName = ""

        private var glow = 0f
        private var lastFrameAt = 0L
        private var shaderTime = 0f
        private var shaderSpeed = 0.1f
        private var shader: Any? = null
        private var node: RenderNode? = null
        private var hardwareFailed = false

        private var lyricsMoving = false
        private var style = LockGlowLyrics.Style()
        private var dim = 30
        private var offsetMs = 0L
        private var appOffsetMs = 0L
        private val dimPaint = Paint()

        private val pictureBitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val shadePaint = Paint()
        private val bold: Typeface = runCatching { ResourcesCompat.getFont(this@LockGlowWallpaperService, R.font.montserrat_extrabold) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        private val lyrics = LockGlowLyrics(density, bold)

        private val frame = Runnable { draw() }

        /**
         * While the wallpaper shows the lock screen and music plays, the position is asked for again
         * every few seconds, so the lyrics stay with the audio after buffering or a change of speed.
         * The home screen shows no lyrics, so there the state arrives only with the publisher's own
         * updates (at least every 30 seconds while playing), which keeps it current.
         */
        private val sync = object : Runnable {
            override fun run() {
                if (!visible) return
                if (playing && onLockScreen()) pull()
                handler.postDelayed(this, LockGlowPublisher.VISIBLE_SYNC_MS)
            }
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    LockGlow.ACTION_STATE -> {
                        val wasPlaying = playing
                        playing = intent.getBooleanExtra(LockGlow.EXTRA_PLAYING, false)
                        positionMs = intent.getLongExtra(LockGlow.EXTRA_POSITION, 0L)
                        atMs = intent.getLongExtra(LockGlow.EXTRA_AT, SystemClock.elapsedRealtime())
                        speed = intent.getFloatExtra(LockGlow.EXTRA_SPEED, 1f).takeIf { it > 0f } ?: 1f
                        stateAtMs = SystemClock.elapsedRealtime()
                        if (wasPlaying && !playing) stoppedAtMs = stateAtMs
                        if (playing) stoppedAtMs = 0L
                    }
                    LockGlow.ACTION_CONFIG -> reload()
                    Intent.ACTION_USER_PRESENT -> keyguardLocked = false
                    Intent.ACTION_SCREEN_OFF -> keyguardLocked = true
                    Intent.ACTION_SCREEN_ON -> keyguardLocked = keyguardIsLocked()
                }
                requestFrame()
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            val filter = IntentFilter().apply {
                addAction(LockGlow.ACTION_STATE)
                addAction(LockGlow.ACTION_CONFIG)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this@LockGlowWallpaperService, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            keyguardLocked = keyguardIsLocked()
            reload()
            pull()
        }

        override fun onDestroy() {
            handler.removeCallbacks(frame)
            handler.removeCallbacks(sync)
            runCatching { unregisterReceiver(receiver) }
            node?.discardDisplayList()
            lyrics.release()
            super.onDestroy()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (visible) {
                keyguardLocked = keyguardIsLocked()
                pull()
                lastFrameAt = 0L
                // The screen turning on shows the right content at once, without a fade.
                glow = if (wantsGlow(SystemClock.elapsedRealtime())) 1f else 0f
                lyrics.jump()
                handler.removeCallbacks(sync)
                handler.postDelayed(sync, LockGlowPublisher.VISIBLE_SYNC_MS)
                requestFrame()
            } else {
                handler.removeCallbacks(frame)
                handler.removeCallbacks(sync)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            this.width = width
            this.height = height
            requestFrame()
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            draw()
        }

        /** Asks the main process for the current state; ignored when it is not running. */
        private fun pull() {
            runCatching { sendBroadcast(Intent(LockGlow.ACTION_PULL).setPackage(packageName)) }
        }

        private fun keyguardIsLocked(): Boolean =
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked ?: true

        /** True when this engine is drawing the lock screen right now. */
        private fun onLockScreen(): Boolean {
            if (isPreview) return true
            if (Build.VERSION.SDK_INT >= 34) {
                val flags = wallpaperFlags
                if (flags == WallpaperManager.FLAG_LOCK) return true
                if (flags == WallpaperManager.FLAG_SYSTEM) return false
            }
            return keyguardLocked
        }

        /** Reads the settings, the song and the picture for the current screen. */
        private fun reload() {
            val folder = LockGlow.folder(this@LockGlowWallpaperService)
            runCatching {
                val text = File(folder, LockGlow.CONFIG_FILE).takeIf { it.isFile }?.readText()
                val config = text?.let { JSONObject(it) } ?: JSONObject()
                enabled = config.optBoolean("enabled", true)
                fun value(setting: LockGlow.Setting) = config.optInt(setting.key, setting.default).coerceIn(setting.min, setting.max)
                style = LockGlowLyrics.Style(
                    position = value(LockGlow.Setting.POSITION),
                    size = value(LockGlow.Setting.SIZE),
                    rows = value(LockGlow.Setting.ROWS),
                    margin = value(LockGlow.Setting.MARGIN),
                    align = value(LockGlow.Setting.ALIGN),
                    glow = value(LockGlow.Setting.GLOW),
                )
                dim = value(LockGlow.Setting.DIM)
                offsetMs = value(LockGlow.Setting.OFFSET).toLong()
                appOffsetMs = config.optInt("appOffset", 0).coerceIn(-2000, 2000).toLong()
            }
            val loaded = runCatching { readTrack(File(folder, LockGlow.TRACK_FILE)) }.getOrNull()
            if (loaded != null) {
                track = loaded
                    if (loaded.coverReady && loaded.cover != coverShown) {
                    val blurred = runCatching { blur(File(folder, LockGlow.COVER_FILE)) }.getOrNull()
                    if (blurred != null) {
                        blurPrevious = blurCurrent ?: blurred
                        blurCurrent = blurred
                        coverShown = loaded.cover
                        coverChangedAt = SystemClock.uptimeMillis()
                        accent = accentOf(blurred)
                        val inputs = shader
                        if (inputs != null && Build.VERSION.SDK_INT >= 33) setShaderImages(inputs)
                    }
                }
            }
            pictureName = ""
        }

        private fun readTrack(file: File): Track? {
            if (!file.isFile) return null
            val json = JSONObject(file.readText())
            val source = json.optJSONArray("lines")
            val lines = ArrayList<LockGlowLyrics.Line>()
            for (i in 0 until (source?.length() ?: 0)) {
                val entry = source!!.optJSONArray(i) ?: continue
                val text = entry.optString(2).trim()
                if (text.isEmpty()) continue
                val timed = entry.optJSONArray(3)
                val words = if (timed != null && timed.length() > 0) {
                    Array(timed.length()) { w ->
                        val word = timed.optJSONArray(w)
                        longArrayOf(word?.optLong(0) ?: 0L, word?.optLong(1) ?: 0L, word?.optLong(2) ?: 0L, word?.optLong(3) ?: 0L)
                    }
                } else {
                    null
                }
                lines += LockGlowLyrics.Line(entry.optLong(0), entry.optLong(1), text, words)
            }
            val count = lines.size
            val cover = json.optString("cover")
            return Track(
                key = json.optString("key"),
                title = json.optString("title"),
                artist = json.optString("artist"),
                cover = cover,
                coverReady = cover.isNotEmpty() && cover == json.optString("want"),
                lyrics = json.optBoolean("lyrics", true) && json.optBoolean("synced") && count > 0,
                lines = lines,
            )
        }

        /** The user's picture for the screen this engine shows now, decoded to the surface size. */
        private fun currentPicture(): Bitmap? {
            val context = this@LockGlowWallpaperService
            val wanted = if (onLockScreen()) {
                LockGlow.lockPicture(context) ?: LockGlow.homePicture(context)
            } else {
                LockGlow.homePicture(context) ?: LockGlow.lockPicture(context)
            }
            val name = wanted?.let { it.name + ":" + it.lastModified() } ?: ""
            if (name == pictureName) return picture
            pictureName = name
            picture?.recycle()
            picture = wanted?.let { decodeFitting(it, max(width, 1), max(height, 1)) }
            return picture
        }

        private fun wantsGlow(now: Long): Boolean {
            // The wallpaper preview always shows the glow, so the lyrics style can be checked there.
            if (isPreview) return true
            val song = track ?: return false
            if (!enabled || song.title.isBlank() || blurCurrent == null || !onLockScreen()) return false
            // A state that is not refreshed (the main process stopped) counts as stopped.
            if (playing && now - stateAtMs > 75_000L) return false
            if (playing) return true
            return stoppedAtMs > 0L && now - stoppedAtMs < PAUSE_GRACE_MS
        }

        private fun requestFrame() {
            if (!visible) return
            handler.removeCallbacks(frame)
            handler.post(frame)
        }

        private fun draw() {
            handler.removeCallbacks(frame)
            val holder = surfaceHolder ?: return
            if (width <= 0 || height <= 0) return
            val now = SystemClock.elapsedRealtime()
            val uptime = SystemClock.uptimeMillis()
            val dt = if (lastFrameAt == 0L) 0f else min(0.1f, (uptime - lastFrameAt) / 1000f)
            lastFrameAt = uptime
            val target = if (wantsGlow(now)) 1f else 0f
            glow = if (target > glow) min(target, glow + dt / FADE_SECONDS) else max(target, glow - dt / FADE_SECONDS)
            val motion = motionAllowed()
            val speedTarget = if (playing && motion) 0.65f else 0.1f
            shaderSpeed += (speedTarget - shaderSpeed) * (1f - kotlin.math.exp(-dt * 3f))
            shaderTime += dt * shaderSpeed

            var canvas: Canvas? = null
            try {
                canvas = if (Build.VERSION.SDK_INT >= 26 && !hardwareFailed) {
                    runCatching { holder.lockHardwareCanvas() }.getOrElse { hardwareFailed = true; holder.lockCanvas() }
                } else {
                    holder.lockCanvas()
                }
                if (canvas == null) return
                if (glow < 1f || blurCurrent == null) drawPicture(canvas)
                if (glow > 0f) drawGlow(canvas, glow, uptime, dt)
            } catch (error: Throwable) {
                Log.w(TAG, "frame not drawn", error)
            } finally {
                if (canvas != null) runCatching { holder.unlockCanvasAndPost(canvas) }
            }

            val fading = glow != target
            val lineMoving = lyricsMoving
            val coverBlending = uptime - coverChangedAt < COVER_BLEND_MS
            val animating = visible && glow > 0f && motion && (playing || coverBlending)
            when {
                !visible -> Unit
                fading || lineMoving || animating -> handler.postDelayed(frame, FRAME_MS)
                glow > 0f && !playing && stoppedAtMs > 0L -> {
                    // Fade back to the picture when the pause grace period ends.
                    handler.postDelayed(frame, max(FRAME_MS, PAUSE_GRACE_MS - (now - stoppedAtMs)))
                }
                // The sung words keep lighting up even when Battery Saver stops the backdrop's motion.
                glow > 0f && track?.lyrics == true -> handler.postDelayed(frame, if (playing) 66L else 250L)
            }
        }

        private fun motionAllowed(): Boolean = runCatching {
            !(getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode &&
                !com.music.spotui.cache.ThermalGuard.still(this@LockGlowWallpaperService)
        }.getOrDefault(true)

        private fun drawPicture(canvas: Canvas) {
            val image = currentPicture()
            if (image == null) {
                canvas.drawColor(Color.rgb(16, 20, 24))
                return
            }
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(image, cropMatrix(image.width, image.height, 1f), pictureBitmapPaint)
        }

        private fun cropMatrix(imageWidth: Int, imageHeight: Int, zoom: Float): Matrix {
            val scale = max(width.toFloat() / imageWidth, height.toFloat() / imageHeight) * zoom
            return Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - imageWidth * scale) / 2f, (height - imageHeight * scale) / 2f)
            }
        }

        private fun drawGlow(canvas: Canvas, alpha: Float, uptime: Long, dt: Float) {
            val drawn = blurCurrent != null && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && drawShader(canvas, alpha, uptime)
            if (!drawn) drawSoftGlow(canvas, alpha)
            shadePaint.shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(0x40000000, 0x00000000, 0x30000000, 0x99000000.toInt()),
                floatArrayOf(0f, 0.3f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
            shadePaint.alpha = (alpha * 255).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shadePaint)
            if (dim > 0) {
                dimPaint.color = Color.argb((alpha * dim * 2.55f).toInt().coerceIn(0, 255), 0, 0, 0)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            }
            drawText(canvas, alpha, uptime)
        }

        @RequiresApi(33)
        private fun drawShader(canvas: Canvas, alpha: Float, uptime: Long): Boolean = try {
            val runtime = (shader as? RuntimeShader) ?: RuntimeShader(LockGlowShader.source()).also {
                shader = it
                setShaderImages(it)
            }
            val renderWidth: Int
            val renderHeight: Int
            val scale = 320f / max(width, height)
            renderWidth = max(1, (width * scale).toInt())
            renderHeight = max(1, (height * scale).toInt())
            runtime.setFloatUniform("u_resolution", renderWidth.toFloat(), renderHeight.toFloat())
            runtime.setFloatUniform("u_time", shaderTime)
            runtime.setFloatUniform("u_blend", min(1f, (uptime - coverChangedAt) / COVER_BLEND_MS.toFloat()))
            glowPaint.shader = runtime
            val target = node ?: RenderNode("LockGlow").also { node = it }
            target.setPosition(0, 0, renderWidth, renderHeight)
            target.alpha = alpha
            val recording = target.beginRecording()
            try {
                recording.drawPaint(glowPaint)
            } finally {
                target.endRecording()
            }
            val saved = canvas.save()
            canvas.scale(width.toFloat() / renderWidth, height.toFloat() / renderHeight)
            canvas.drawRenderNode(target)
            canvas.restoreToCount(saved)
            true
        } catch (error: Throwable) {
            Log.w(TAG, "glow shader unavailable; using the plain glow", error)
            shader = null
            false
        }

        @RequiresApi(33)
        private fun setShaderImages(inputs: Any) {
            val runtime = inputs as? RuntimeShader ?: return
            val previous = blurPrevious ?: blurCurrent ?: return
            val current = blurCurrent ?: return
            runtime.setInputBuffer("u_previous", linear(previous))
            runtime.setInputBuffer("u_current", linear(current))
            runtime.setFloatUniform("u_previousSize", previous.width.toFloat(), previous.height.toFloat())
            runtime.setFloatUniform("u_currentSize", current.width.toFloat(), current.height.toFloat())
        }

        @RequiresApi(33)
        private fun linear(image: Bitmap): BitmapShader =
            BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }

        /** The glow without the shader: the blurred cover, slowly turning and breathing. */
        private fun drawSoftGlow(canvas: Canvas, alpha: Float) {
            val image = blurCurrent ?: return
            canvas.drawColor(Color.argb((alpha * 255).toInt(), 0, 0, 0))
            val zoom = 1.6f + 0.08f * sin(shaderTime * 0.9f)
            val matrix = cropMatrix(image.width, image.height, zoom)
            matrix.postRotate(sin(shaderTime * 0.35f) * 12f, width / 2f, height / 2f)
            glowPaint.shader = null
            glowPaint.alpha = (alpha * 255 * 0.85f).toInt()
            canvas.drawBitmap(image, matrix, glowPaint)
            glowPaint.alpha = 255
        }

        private fun drawText(canvas: Canvas, alpha: Float, uptime: Long) {
            val song = track
            lyrics.resize(width, height)
            lyrics.style(style)
            if (song == null) {
                // The wallpaper preview before any song has played shows where the lyrics go.
                if (isPreview) lyrics.drawTitle(canvas, alpha, "Your lyrics appear here", "Spotishit", accent)
                lyricsMoving = false
                return
            }
            if (song.lyrics) {
                lyrics.setLines(song.key, song.lines)
                lyricsMoving = lyrics.draw(canvas, alpha, lyricTime(), uptime, accent)
                return
            }
            lyricsMoving = false
            lyrics.drawTitle(canvas, alpha, song.title, song.artist, accent)
        }

        /**
         * The lyric time now: the last reported position moved on by the time since and the play
         * speed, less the timing corrections (positive corrections show the lyrics later).
         */
        private fun lyricTime(): Long {
            val now = SystemClock.elapsedRealtime()
            val position = if (playing) positionMs + ((now - atMs) * speed).toLong() else positionMs
            return position - appOffsetMs - offsetMs
        }
    }

    private companion object {
        const val TAG = "LockGlow"
        const val FRAME_MS = 33L
        const val FADE_SECONDS = 0.6f
        const val COVER_BLEND_MS = 700L

        /** How long the glow stays after the music pauses before the user's picture returns. */
        const val PAUSE_GRACE_MS = 8_000L

        /** Decodes [file] at the smallest power-of-two size that still covers the surface. */
        fun decodeFitting(file: File, width: Int, height: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
            return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }

        /** A 128 px blurred copy of the cover, made the same way as the lyrics backdrop's. */
        fun blur(file: File): Bitmap? {
            if (!file.isFile) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = max(1, Integer.highestOneBit(max(bounds.outWidth, bounds.outHeight) / 128))
            }
            val source = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
            val small = Bitmap.createScaledBitmap(source, 128, 128, true)
            if (small !== source) source.recycle()
            var pixels = IntArray(128 * 128)
            var next = IntArray(128 * 128)
            small.getPixels(pixels, 0, 128, 0, 0, 128, 128)
            small.recycle()
            for (pass in 0 until 8) {
                val offset = pass + 1
                for (y in 0 until 128) {
                    for (x in 0 until 128) {
                        val top = max(0, y - offset) * 128
                        val bottom = min(127, y + offset) * 128
                        val l = max(0, x - offset)
                        val r = min(127, x + offset)
                        val a = pixels[top + l]
                        val b = pixels[top + r]
                        val c = pixels[bottom + l]
                        val d = pixels[bottom + r]
                        val red = (((a ushr 16) and 255) + ((b ushr 16) and 255) + ((c ushr 16) and 255) + ((d ushr 16) and 255)) / 4
                        val green = (((a ushr 8) and 255) + ((b ushr 8) and 255) + ((c ushr 8) and 255) + ((d ushr 8) and 255)) / 4
                        val blue = ((a and 255) + (b and 255) + (c and 255) + (d and 255)) / 4
                        next[y * 128 + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                }
                val swap = pixels
                pixels = next
                next = swap
            }
            return Bitmap.createBitmap(pixels, 128, 128, Bitmap.Config.ARGB_8888)
        }

        /** The most saturated bright colour of [image], used for the glow around the text. */
        fun accentOf(image: Bitmap): Int {
            var best = Color.rgb(255, 83, 100)
            var bestScore = -1f
            val hsv = FloatArray(3)
            for (y in 8 until image.height step 16) {
                for (x in 8 until image.width step 16) {
                    Color.colorToHSV(image.getPixel(x, y), hsv)
                    val score = hsv[1] * 0.7f + hsv[2] * 0.3f
                    if (score > bestScore) {
                        bestScore = score
                        best = Color.HSVToColor(floatArrayOf(hsv[0], min(1f, hsv[1] * 1.1f), max(0.85f, hsv[2])))
                    }
                }
            }
            return best
        }
    }
}
