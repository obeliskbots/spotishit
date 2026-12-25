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

package com.music.spotui.ui.navigation

import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.local.LocalLibraryStore

/**
 * The pages Now Playing opens for the song that plays. A file of the phone leads to the pages of the
 * phone's own music: the catalog knows it by its name at best, and shows a namesake then.
 */
object SongPages {
    /** Whether [url] is a file of the phone's music library, which is there without a download. */
    fun isPhoneFile(url: String?): Boolean = url?.startsWith("content://") == true

    /**
     * The route of the [album] by [singer] that the song with the address [url] is from, or null when
     * there is none. In the catalog the song [trackId] names its own release.
     */
    fun album(url: String?, album: String, singer: String, trackId: String): String? = when {
        isPhoneFile(url) -> LocalLibraryStore.find(url.orEmpty())?.let { localAlbumRoute(it.albumId, it.album) }
        album.isBlank() -> null
        else -> albumRoute(album, singer, id = AlbumPageCache.ofSong(trackId))
    }
}
