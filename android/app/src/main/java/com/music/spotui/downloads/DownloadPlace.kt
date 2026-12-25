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
package com.music.spotui.downloads

import android.content.Context
import androidx.compose.runtime.State
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.SongSources
import kotlinx.coroutines.flow.StateFlow

/**
 * Where a list download puts its songs: on the phone ([PhonePlace]) or in the listener's Google
 * Drive ([com.music.spotui.drive.DriveDownloads]). The download sheet serves both.
 */
internal interface DownloadPlace {
    /** The state of the songs that are on their way there. */
    val board: DownloadBoard

    /**
     * How many songs of a list are on their way there at once, not counting those that wait for a source
     * of their own. Each source is asked only for as many as it can serve.
     */
    val songsAtOnce: Int get() = 3

    /** The lists that are kept complete there. */
    val lists: KeptLists

    /** Changes when [sources] has changed. */
    val revision: State<Int>

    /** Whether [song] can be put there at all. */
    fun hasPlace(song: SongsModel): Boolean = true

    /** Whether files of the source [providerId] can be put there. */
    fun takes(providerId: String): Boolean = true

    /** The sources that the listener can choose for the file of [song] there. */
    fun choices(context: Context, song: SongsModel): List<SourceChoice> = SourceChoice.of(context, song, ::takes)

    /** Changes whenever one of the [choices] has to rest, or null without sources. */
    val rests: StateFlow<Int>? get() = PluginRoutes.host()?.dispatcher?.rests

    /** The local ids of those of [songs] that are there. Blocking. */
    fun saved(context: Context, songs: List<SongsModel>): Set<Int>

    /** Puts [song] there and calls [done] once with the outcome, on any thread. */
    fun save(context: Context, song: SongsModel, done: (Boolean) -> Unit)

    /**
     * Gets [song] there from the source [providerId] alone, which its later downloads ask first, or in
     * the usual order when it is null. A file that is there stays until the new one takes its place.
     */
    fun saveFrom(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit)

    /** The first source that brings lossless audio there, by name, or null without one or at another quality. */
    fun losslessSource(context: Context): String? = PluginRoutes.losslessDownloadSource(context, ::takes)

    /** The addresses of those of [songs] whose files there hold compressed audio. Blocking. */
    fun compressed(context: Context, songs: List<SongsModel>): Set<String> {
        val files = sources(context)
        return songs.mapNotNullTo(HashSet()) { song -> song.url.takeIf { files[it]?.lossless == false } }
    }

    /**
     * Replaces the compressed file of [song] there by a lossless one. [done] gets whether that worked,
     * and a note when a source needs the listener to sign in again.
     */
    fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit)

    /** Notes that the listener asks for [songs], which are there already. */
    fun chosenToo(context: Context, songs: List<SongsModel>) {}

    /** Whether the song with the address [url], which did not get there, may do so when it is tried again by itself. */
    fun worthAnotherTry(context: Context, url: String): Boolean = true

    /** Whether the song with the address [url] is on its way there, for this list or for another one. */
    fun onItsWay(url: String): Boolean = false

    /** Why the song with the address [url] did not get there, or null. */
    fun failure(url: String): String?

    /** Stops the songs with the addresses [urls] that are on their way. */
    fun cancel(urls: Collection<String>)

    /** Where the songs came from and what their files are, by address. Blocking. */
    fun sources(context: Context): Map<String, DownloadSources.Source>

    /** Removes [songs] from there and calls [done] on the main thread with how many are gone. */
    fun remove(context: Context, songs: List<SongsModel>, done: (Int) -> Unit)
}

/** The music folder of the phone. */
internal object PhonePlace : DownloadPlace {
    override val board: DownloadBoard get() = DownloadActivity
    override val lists: KeptLists get() = KeptDownloads
    override val revision: State<Int> get() = DownloadSources.revision

    override fun saved(context: Context, songs: List<SongsModel>): Set<Int> = downloadedTrackIds(context, songs)

    override fun save(context: Context, song: SongsModel, done: (Boolean) -> Unit) =
        SongPlayer.downloadSong(song, context, false, done)

    override fun saveFrom(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) =
        SongSources.downloadFrom(context, song, providerId, done = done)

    /** A song that no source is on record for is judged by its file. */
    override fun compressed(context: Context, songs: List<SongsModel>): Set<String> {
        val records = sources(context)
        return songs.mapNotNullTo(HashSet()) { song ->
            val lossless = records[song.url]?.lossless ?: DownloadSources.formatOfFile(
                context,
                downloadedPathForQuery(context, song.url) ?: DownloadRecognition.recognizedPath(context, song, null, false),
            )?.second
            song.url.takeIf { lossless == false }
        }
    }

    override fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit) = SongPlayer.upgradeSong(song, context, done)

    /** A song that every source says it does not have is not there a minute later either. */
    override fun worthAnotherTry(context: Context, url: String): Boolean = !board.allRefused(url)

    override fun onItsWay(url: String): Boolean = SongPlayer.isDownloading(url)

    override fun failure(url: String): String? = SongPlayer.downloadFailure(url)

    override fun cancel(urls: Collection<String>) = SongPlayer.cancelDownloads(urls)

    override fun sources(context: Context): Map<String, DownloadSources.Source> = DownloadSources.all(context)

    override fun remove(context: Context, songs: List<SongsModel>, done: (Int) -> Unit) =
        DownloadDeletion.remove(context, { DownloadDeletion.targetsFor(context, songs) }, done)
}
