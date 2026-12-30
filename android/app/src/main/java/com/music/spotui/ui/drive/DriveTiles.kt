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
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.toPath
import com.bumptech.glide.Glide
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.ui.components.svgPathNodes
import java.util.concurrent.TimeUnit

/** The outlines (24 x 24) of what Drive keeps, also shown as plain icons under the title. */
internal object DriveIcons {
    const val LOOK = "M12 2C6.49 2 2 6.49 2 12s4.49 10 10 10a2.5 2.5 0 0 0 2.5-2.5c0-.61-.23-1.2-.64-1.67a.53.53 0 0 1-.13-.33c0-.28.22-.5.5-.5H16c3.31 0 6-2.69 6-6 0-4.96-4.49-9-10-9zM6.5 13a1.5 1.5 0 1 1 0-3 1.5 1.5 0 0 1 0 3zm3-4a1.5 1.5 0 1 1 0-3 1.5 1.5 0 0 1 0 3zm5 0a1.5 1.5 0 1 1 0-3 1.5 1.5 0 0 1 0 3zm3 4a1.5 1.5 0 1 1 0-3 1.5 1.5 0 0 1 0 3z"
    const val KEYS = "M12.65 10A5.99 5.99 0 0 0 7 6a6 6 0 1 0 5.65 8H17v4h4v-4h2v-4H12.65zM7 14a2 2 0 1 1 0-4 2 2 0 0 1 0 4z"
    const val LISTS = "M15 6H3v2h12V6zm0 4H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18A3 3 0 1 0 19 17V8h3V6h-5z"
    const val SONGS = "M12 3v10.55A4 4 0 1 0 14 17V7h4V3h-6z"
}

/**
 * The pictures of the things that fly to Drive, drawn once: covers, the look, keys and playlists.
 * Each lies in the middle of a square with room for its shadow around it.
 */
internal class DriveTile(val light: Color, private val dark: Color, private val icon: String?) {

    /** This tile, [size] pixels wide, with [cover] on it when it stands for a song. */
    fun draw(size: Int, cover: Bitmap?): ImageBitmap {
        val room = size * ROOM
        val side = (size + 2 * room).toInt()
        val picture = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.translate(room, room)
        val s = size.toFloat()
        val radius = s * 0.24f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fill.shader = LinearGradient(0f, 0f, s, s, light.toArgb(), dark.toArgb(), Shader.TileMode.CLAMP)
        fill.setShadowLayer(s * 0.13f, 0f, s * 0.07f, 0x99000000.toInt())
        canvas.drawRoundRect(0f, 0f, s, s, radius, radius, fill)
        fill.clearShadowLayer()
        when {
            icon != null -> canvas.drawIcon(icon, s)
            cover != null -> {
                fill.shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    val scale = s / minOf(cover.width, cover.height)
                    setLocalMatrix(android.graphics.Matrix().apply { setScale(scale, scale) })
                }
                canvas.drawRoundRect(0f, 0f, s, s, radius, radius, fill)
            }
            else -> canvas.drawIcon(DriveIcons.SONGS, s)
        }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG)
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = maxOf(1f, s * 0.025f)
        edge.shader = LinearGradient(0f, 0f, 0f, s, 0x8CFFFFFF.toInt(), 0x0AFFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(0f, 0f, s, s, radius, radius, edge)
        return picture.asImageBitmap()
    }

    private fun Canvas.drawIcon(outline: String, size: Float) {
        save()
        val scale = size * 0.56f / 24f
        translate(size * 0.22f, size * 0.22f)
        scale(scale, scale)
        val path: Path = svgPathNodes(outline).toPath().asAndroidPath()
        drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
        restore()
    }

    companion object {
        /** The room around a tile for its shadow, as a part of its width. */
        const val ROOM = 0.25f

        private val SONG_LIGHTS = listOf(Color(0xFFFF7A59), Color(0xFF35D0BA), Color(0xFFFF5C8A))
        private val SONG_DARKS = listOf(Color(0xFF7A1B6B), Color(0xFF0A3D62), Color(0xFF2B1055))

        private fun song(i: Int) = DriveTile(SONG_LIGHTS[i], SONG_DARKS[i], null)

        /** In the order in which they fly. Every second one is a song. */
        val ALL = listOf(
            song(0),
            DriveTile(Color(0xFFB28DFF), Color(0xFF5A2EE0), DriveIcons.LOOK),
            song(1),
            DriveTile(Color(0xFFFFD76A), Color(0xFFE08A00), DriveIcons.KEYS),
            song(2),
            DriveTile(Color(0xFF6FE08A), Color(0xFF0F8A4A), DriveIcons.LISTS),
        )

        /** The covers of songs the listener played last, for the song tiles. Blocking. */
        fun covers(context: Context, size: Int): List<Bitmap> =
            CachedSongIndex.all(context).map { it.coverUri }.filter(String::isNotBlank).distinct().take(SONG_LIGHTS.size)
                .mapNotNull { cover ->
                    runCatching {
                        val target = Glide.with(context.applicationContext).asBitmap().load(PlaybackArtwork.model(cover)).disallowHardwareConfig().centerCrop().submit(size, size)
                        try { target.get(4, TimeUnit.SECONDS).copy(android.graphics.Bitmap.Config.ARGB_8888, false) }
                        finally { com.bumptech.glide.Glide.with(context.applicationContext).clear(target) }
                    }.getOrNull()
                }
    }
}
