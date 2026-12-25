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

import android.content.Context
import com.music.spotui.cache.CachedSong
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.stream.DownloadTrackInfo
import com.music.spotui.stream.TaggedCopy
import java.io.File
import java.util.UUID

/**
 * A song as it goes to Google Drive: an ordinary music file with its details, cover and lyrics, and
 * the place and the words it gets there. [close] removes it from the phone again.
 */
internal class DriveSongFile private constructor(
    val file: File,
    val container: String,
    /** How many bytes the details, cover and lyrics add to the audio. */
    val added: Long,
    private val release: DownloadTrackInfo.Info?,
    private val cover: ByteArray?,
) : AutoCloseable {

    override fun close() {
        file.delete()
    }

    /** What Drive shows for the file of [song], sorted into its folder, with the app's own [marks]. */
    fun label(song: SongsModel, marks: Map<String, String>, folders: DriveFolders): DriveLabel {
        val artist = clean(release?.firstAlbumArtist ?: song.singer.substringBefore(", "), "Unknown artist")
        return DriveLabel(
            name = clean(numbered(song.title, release?.trackNumber, release?.discNumber), "Song") + "." + container,
            marks = marks,
            folder = folders.album(artist, clean(song.album, "Singles")),
            description = describe(
                song,
                release?.releaseDate,
                DriveCopy.formatOf(container, marks["quality"].orEmpty(), DriveCopy.kbpsOf(file.length(), song.durationMs)).format,
                marks.getValue("source"),
            ),
            picture = cover,
        )
    }

    companion object {
        private val SLASHES = Regex("[\\\\/:]+")
        private val FORBIDDEN = Regex("[*?\"<>|\\p{Cntrl}]+")
        private val SPACES = Regex("\\s+")

        /** Writes [copy], which is one of [song], to a file and adds the details. Blocking. */
        fun of(context: Context, copy: CachedSong, song: SongsModel): DriveSongFile = of(context, song, copy.container) { file ->
            check(copy.writeTo(context, file)) { "The cache lets go of ${copy.key}" }
        }

        /**
         * The audio of [song] in [container], which [write] puts into the file it is given, with the
         * details added. Blocking.
         */
        fun of(context: Context, song: SongsModel, container: String?, write: (File) -> Unit): DriveSongFile {
            val plain = File(context.cacheDir, "drive-${UUID.randomUUID()}.${fileKind(container)}")
            try {
                write(plain)
                val audio = plain.length()
                val tagged = TaggedCopy.of(context, song, plain)
                if (tagged.file != plain) plain.delete()
                val added = (tagged.file.length() - audio).coerceAtLeast(0L)
                return DriveSongFile(tagged.file, tagged.file.extension, added, DownloadTrackInfo.lookup(song.spotifyTrackId), tagged.cover)
            } catch (error: Throwable) {
                plain.delete()
                throw error
            }
        }

        /** The ending of a file with audio in [container], as music players know it. */
        internal fun fileKind(container: String?): String = when (val kind = container.orEmpty().lowercase()) {
            "flac", "mp3", "ogg", "opus", "wav", "aac" -> kind
            // WebM audio is Opus, which music players know in an Ogg file.
            "webm" -> "opus"
            else -> "m4a"
        }

        internal fun numbered(title: String, track: Int?, disc: Int?): String = when {
            track == null -> title
            disc != null && disc > 1 -> "%d-%02d %s".format(java.util.Locale.ROOT, disc, track, title)
            else -> "%02d %s".format(java.util.Locale.ROOT, track, title)
        }

        /** [name] without the characters that a computer refuses in the name of a file. */
        internal fun clean(name: String, otherwise: String): String = name
            .replace(SLASHES, "-").replace(FORBIDDEN, "").replace(SPACES, " ")
            .trim(' ', '.').take(120).trim().ifEmpty { otherwise }

        private fun describe(song: SongsModel, released: String?, format: String, provider: String): String = listOf(
            song.title,
            song.singer,
            song.album,
            listOf(released.orEmpty().take(4), format, DownloadSources.nameOf(provider)).filter(String::isNotBlank).joinToString(" · "),
            "https://open.spotify.com/track/${song.spotifyTrackId}",
        ).joinToString("\n") { it.replace('\n', ' ') }
    }
}
