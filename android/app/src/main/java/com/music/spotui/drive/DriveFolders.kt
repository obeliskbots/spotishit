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
package com.music.spotui.drive

/**
 * The folders of the app in the listener's Drive, each made when it is needed first:
 *
 *     Spotishit/Backups/<phone> settings.json, ...
 *     Spotishit/Music/<artist>/<album>/<number title>
 */
internal class DriveFolders(private val api: DriveApi) {
    /** The id of every folder by the folder it lies in and its name. */
    private val known by lazy {
        api.folders().associateTo(HashMap()) { (it.folder to it.name) to it.id }
    }
    private val home: String by lazy {
        // The listener may have moved this folder or given it another name.
        (api.list(HOME).firstOrNull() ?: api.createFolder("Spotishit", HOME, color = RED)).id
    }

    val backups: String by lazy { folder("Backups", home) }
    private val music: String by lazy { folder("Music", home) }

    fun album(artist: String, album: String): String = folder(album, folder(artist, music))

    /** The page of the folder "Spotishit" in Google Drive. */
    fun homePage(): String = "https://drive.google.com/drive/folders/$home"

    private fun folder(name: String, parent: String): String =
        known.getOrPut(parent to name) { api.createFolder(name, "folder", parent).id }

    private companion object {
        const val HOME = "home"
        const val RED = "#e0245e"
    }
}
