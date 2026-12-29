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

package com.music.spotui.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.bumptech.glide.Glide
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

/**
 * Serves the covers that [CarArtwork] handed out to Android Auto and other media browsers.
 *
 * The provider is exported so the car's media app can read it, and it serves only addresses
 * that carry a valid tag (see [CarArtwork.source]); every other request is refused. Web covers
 * are read through Glide's disk cache, so a cover the app has shown before is served without a
 * network request, and a new one is downloaded once. Local covers are opened read-only. Nothing
 * can be written.
 */
class CarArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "image/*"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val context = context ?: throw FileNotFoundException("No context")
        val source = CarArtwork.source(context, uri) ?: throw FileNotFoundException("Unknown cover")
        return when {
            source.startsWith("https://") || source.startsWith("http://") -> {
                val file = runCatching {
                    val target = Glide.with(context.applicationContext).downloadOnly().load(source).submit()
                    try { target.get(LOAD_TIMEOUT_S, TimeUnit.SECONDS) }
                    finally { com.bumptech.glide.Glide.with(context.applicationContext).clear(target) }
                }.onFailure { Log.w(TAG, "Cover not loaded: ${it.javaClass.simpleName}") }.getOrNull()
                    ?: throw FileNotFoundException("Cover not available")
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            source.startsWith("content://") ->
                context.contentResolver.openFileDescriptor(Uri.parse(source), "r")
                    ?: throw FileNotFoundException("Cover not available")
            else -> {
                val file = File(source.removePrefix("file://"))
                if (!file.isFile) throw FileNotFoundException("Cover not available")
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val TAG = "SpotishitCarArt"
        const val LOAD_TIMEOUT_S = 12L
    }
}
