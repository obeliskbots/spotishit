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

package com.music.spotui.data.preferences

import android.content.Context
import com.music.spotui.data.entity.AlbumsModel

fun addLikedAlbumId(context: Context, albumId: String) {
    val sharedPreferences = context.getSharedPreferences("LikedAlbums", Context.MODE_PRIVATE)
    val editor = sharedPreferences.edit()
    editor.putString(albumId, albumId)
    editor.apply()
}

fun removeLikedAlbumId(context: Context, albumId: String) {
    val sharedPreferences = context.getSharedPreferences("LikedAlbums", Context.MODE_PRIVATE)
    val editor = sharedPreferences.edit()
    editor.remove(albumId)
    editor.apply()
}

fun isAlbumLiked(context: Context, albumId: String): Boolean {
    val sharedPreferences = context.getSharedPreferences("LikedAlbums", Context.MODE_PRIVATE)
    return sharedPreferences.contains(albumId)
}

fun getLikedAlbumIds(context: Context): Set<Int> {
    val sharedPreferences = context.getSharedPreferences("LikedAlbums", Context.MODE_PRIVATE)
    return sharedPreferences.all.keys.map { it.toInt() }.toSet()
}

fun getAlbumsByIds(albumIds: Set<Int>, albums: List<AlbumsModel>): List<AlbumsModel> {
    return albums.filter { album -> album.id in albumIds }
}