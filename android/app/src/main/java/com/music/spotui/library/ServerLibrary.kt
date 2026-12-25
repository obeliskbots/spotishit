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
package com.music.spotui.library

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.bundle.ListenerSites
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.SongSources
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Music on the listener's own servers, served by extensions that declare the "library"
 * capability (plugin API 1.6), such as the bundled Home Server (WebDAV) extension.
 *
 * A server song plays as a queue entry whose address is `server:<extension id>/<item id>`.
 * [com.music.spotui.di.SongPlayer] asks the extension for the file's address and request headers
 * right before playing it, through [resolve], and keeps what it reads in the playback cache.
 */
object ServerLibrary {
    private const val TAG = "SpotishitServers"
    const val PREFIX = "server:"
    private const val ART_DIR = "server-art"
    private const val ART_MAX_FILES = 400

    /**
     * An installed, enabled extension that offers a music library. One that [takesServer] lists the
     * music of the server the listener connects it to; any other has a library of its own.
     */
    data class Source(val pluginId: String, val name: String, val hosts: List<String>, val takesServer: Boolean = true) {
        /** True when there is music to search: a connected server or a library of its own. */
        val searchable: Boolean get() = hosts.isNotEmpty() || !takesServer
    }

    /** Items seen in this process, so the queue and Now Playing can name them. */
    private val known = ConcurrentHashMap<String, LibraryItem>()

    /** The library extensions that are enabled and approved for the library capability. */
    @JvmStatic
    fun sources(context: Context): List<Source> {
        val host = SpotishitPlugins.host ?: return emptyList()
        return host.catalog.plugins.value.filter { plugin ->
            (plugin.capabilities and PluginContract.Capability.CAP_LIBRARY) != 0 &&
                host.trustStore.isPluginEnabled(plugin) &&
                (host.trustStore.approvedCapabilitiesFor(plugin) and PluginContract.Capability.CAP_LIBRARY) != 0
        }
            // An extension installed both as a bundle and as an app is discovered twice. The
            // Servers page keys its rows by plugin id, so each id is listed once, in catalog order
            // (the bundle first).
            .distinctBy { it.pluginId }
            .map {
                val takesServer = host.bundleRepository.findInstalled(it.pluginId)?.manifest?.listenerSites ?: true
                Source(it.pluginId, it.displayName.ifBlank { it.pluginId }, ListenerSites.hosts(context, it.pluginId), takesServer)
            }
    }

    /** The queue address of [itemId] from [pluginId]. */
    @JvmStatic
    fun queryOf(pluginId: String, itemId: String): String = "$PREFIX$pluginId/$itemId"

    /** True for a server queue address. */
    @JvmStatic
    fun isServer(query: String?): Boolean = query?.startsWith(PREFIX) == true

    /** The extension and item id of a server queue address, or null for anything else. */
    @JvmStatic
    fun parse(query: String?): Pair<String, String>? {
        if (!isServer(query)) return null
        val rest = query!!.removePrefix(PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash == rest.length - 1) return null
        return rest.substring(0, slash) to rest.substring(slash + 1)
    }

    /**
     * The playback cache key of the file [stream] that plays the server queue address [query]. A
     * library with several files per song names the file. The key never contains a password.
     */
    fun cacheKey(query: String, stream: StreamResult): String {
        val file = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY).orEmpty()
        return "server|${query.removePrefix(PREFIX)}" + if (file.isEmpty()) "" else "|$file"
    }

    /** The name of the extension that serves [query], for Now Playing's source line. */
    fun sourceName(context: Context, query: String): String {
        val pluginId = parse(query)?.first ?: return "Your server"
        return sources(context).firstOrNull { it.pluginId == pluginId }?.name ?: "Your server"
    }

    /**
     * Connects [pluginId] to the server at [address], signing in with [user] and [password] when
     * given. The server's host is allowed for that extension only, then the extension is asked for
     * the server's top folder; when that fails the host is removed again, unless it was allowed
     * before, and the reason is returned. The extension takes the new server into use only after it
     * has listed that folder, so a server connected earlier stays when the sign-in is wrong.
     */
    suspend fun connect(context: Context, pluginId: String, address: String, user: String, password: String): Result<Unit> {
        val host = SpotishitPlugins.host ?: return Result.failure(IllegalStateException("Extensions are not ready yet"))
        val appContext = context.applicationContext
        val before = ListenerSites.hosts(appContext, pluginId)
        val granted = ListenerSites.grant(appContext, pluginId, address.trim()).getOrElse { return Result.failure(it) }
        val dispatcher = host.dispatcher
        fun undo() {
            if (granted !in before) ListenerSites.revoke(appContext, pluginId, granted)
        }
        val steps = listOf(
            PluginContract.Library.SETTING_SERVER_URL to address.trim(),
            PluginContract.Library.SETTING_SERVER_USER to user.trim(),
            PluginContract.Library.SETTING_SERVER_PASSWORD to password,
        )
        for ((key, value) in steps) {
            val answer = dispatcher.updateSettingString(pluginId, key, value)
            val refused = when (answer) {
                is PluginHostResult.Success -> answer.value.takeIf { it.code != PluginContract.ErrorCode.ERROR_NONE }?.message
                is PluginHostResult.Failure -> describe(answer.error)
            }
            if (refused != null) {
                undo()
                return Result.failure(IllegalStateException(refused.ifBlank { "The extension did not accept the server" }))
            }
        }
        return when (val root = dispatcher.libraryRoot(pluginId, Bundle())) {
            is PluginHostResult.Success -> {
                // A different server replaces the earlier one, whose host is no longer needed.
                before.filter { it != granted }.forEach { ListenerSites.revoke(appContext, pluginId, it) }
                Result.success(Unit)
            }
            is PluginHostResult.Failure -> {
                undo()
                Result.failure(IllegalStateException(describe(root.error)))
            }
        }
    }

    /** Removes the server of [pluginId]: its address, sign-in and allowed hosts. */
    suspend fun disconnect(context: Context, pluginId: String) {
        val host = SpotishitPlugins.host
        host?.dispatcher?.updateSettingString(pluginId, PluginContract.Library.SETTING_SERVER_URL, "")
        ListenerSites.clear(context.applicationContext, pluginId)
    }

    /** The top folder of [pluginId]'s server. */
    suspend fun root(pluginId: String): Result<List<LibraryItem>> = call { it.libraryRoot(pluginId, Bundle()) }

    /** The entries inside the folder [folderId] of [pluginId]'s server. */
    suspend fun children(pluginId: String, folderId: String): Result<List<LibraryItem>> =
        call { it.libraryChildren(pluginId, folderId, Bundle()) }

    /** Songs and folders of [pluginId]'s server whose names match [query]. */
    suspend fun search(pluginId: String, query: String): Result<List<LibraryItem>> =
        call { it.searchLibrary(pluginId, query, Bundle().apply { putInt(PluginContract.Library.EXTRA_LIMIT, 80) }) }

    /**
     * The address and request headers of the server song named by the queue address [query], in the
     * quality [tier] when the library has a choice. A server that does not answer or fails is an
     * [IOException], since the song may play from it later.
     */
    suspend fun resolve(query: String, tier: String): Result<StreamResult> {
        val (pluginId, itemId) = parse(query) ?: return Result.failure(IllegalArgumentException("Not a server song"))
        val host = SpotishitPlugins.host ?: return Result.failure(IllegalStateException("Extensions are not ready yet"))
        val request = Bundle().apply { putString(PluginContract.Library.EXTRA_QUALITY, tier) }
        return when (val result = host.dispatcher.resolveLibraryTrack(pluginId, itemId, request)) {
            is PluginHostResult.Success -> Result.success(result.value)
            is PluginHostResult.Failure -> {
                Log.w(TAG, "song not playable: ${result.error.javaClass.simpleName}")
                Result.failure(failure(result.error))
            }
        }
    }

    /** [error] in the words of [describe], as an [IOException] when the song may play later. */
    internal fun failure(error: PluginHostError): Exception {
        val reason = describe(error)
        return if (PlaybackRecoveryPolicy.isPassingPluginError(error)) IOException(reason) else IllegalStateException(reason)
    }

    /**
     * The local file of the picture [artworkId] of [pluginId], read from the extension once and
     * kept in the app's cache, or null when the server has no such picture.
     */
    suspend fun artwork(context: Context, pluginId: String, artworkId: String): File? {
        if (artworkId.isBlank()) return null
        val dir = File(context.cacheDir, ART_DIR)
        val file = File(dir, digest("$pluginId\n$artworkId") + ".img")
        if (file.isFile && file.length() > 0L) return file
        val host = SpotishitPlugins.host ?: return null
        val answer = host.dispatcher.libraryArtwork(pluginId, artworkId)
        val descriptor = (answer as? PluginHostResult.Success)?.value ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { keepArtwork(it, file) }
            }.getOrNull()?.also { trimArtwork(dir) }
        }
    }

    /**
     * Writes the picture [input] to [file] and returns it, or null for an empty one. The songs of an
     * album ask for the same picture at the same time, so each request writes a file of its own first.
     */
    internal fun keepArtwork(input: InputStream, file: File): File? {
        val dir = checkNotNull(file.parentFile).apply { mkdirs() }
        val partial = File.createTempFile("art", ".part", dir)
        try {
            partial.outputStream().use { input.copyTo(it) }
            if (partial.length() == 0L) return null
            // Where a rename does not replace a file, the same picture lies there from another request.
            return file.takeIf { partial.renameTo(it) || it.length() > 0L }
        } finally {
            partial.delete()
        }
    }

    /** The picture file of [artworkId] if it was read before, without asking the extension. */
    fun cachedArtwork(context: Context, pluginId: String, artworkId: String): File? {
        if (artworkId.isBlank()) return null
        val file = File(File(context.cacheDir, ART_DIR), digest("$pluginId\n$artworkId") + ".img")
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * The queue entry of the server song [item]. Its id stays the same for the same file. [query] is
     * its queue address, which differs for a song that the extension plays as a source.
     */
    fun songOf(
        context: Context,
        pluginId: String,
        item: LibraryItem,
        coverPath: String = "",
        query: String = queryOf(pluginId, item.id),
    ): SongsModel {
        known[query] = item
        val cover = coverPath.ifBlank { cachedArtwork(context, pluginId, item.artworkId)?.absolutePath.orEmpty() }
        return SongsModel(
            id = query.hashCode() and 0x7fffffff,
            title = item.title.ifBlank { "Untitled" },
            album = item.album,
            singer = item.artist.ifBlank { item.albumArtist },
            coverUri = cover,
            url = query,
            durationMs = item.durationMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /** A server item seen in this process for the queue address [query]. */
    fun knownItem(query: String): LibraryItem? = known[query]

    /** The quality line of a resolved song: the extension's own, or for example "FLAC · Lossless". */
    fun qualityLabel(stream: StreamResult): String {
        val audio = stream.audio ?: return ""
        audio.qualityLabel?.takeIf { it.isNotBlank() }?.let { return it }
        val format = audio.container?.takeIf { it.isNotBlank() }
            ?: audio.mimeType.substringAfter('/').uppercase(java.util.Locale.ROOT)
        return if (audio.lossless) "$format · Lossless" else format
    }

    private suspend fun call(
        block: suspend (com.music.spotui.plugin.host.dispatch.PluginDispatcher) -> PluginHostResult<List<LibraryItem>>,
    ): Result<List<LibraryItem>> {
        val host = SpotishitPlugins.host ?: return Result.failure(IllegalStateException("Extensions are not ready yet"))
        return when (val result = block(host.dispatcher)) {
            is PluginHostResult.Success -> Result.success(result.value)
            is PluginHostResult.Failure -> Result.failure(IllegalStateException(describe(result.error)))
        }
    }

    /** Whether the song named by [query] lies on a server the listener added, not in an extension's own catalog. */
    fun onOwnServer(context: Context, query: String): Boolean {
        val pluginId = parse(query)?.first ?: return false
        return sources(context).firstOrNull { it.pluginId == pluginId }?.takesServer != false
    }

    /** A few words for the listener that explain [error]; the app's own ones are in every language table. */
    fun describe(error: PluginHostError): String = when (error) {
        // The library extension reports failures as exceptions whose message is written for the
        // listener; they arrive as a failed call carrying that message.
        is PluginHostError.BindingFailed ->
            error.message.takeIf { error.cause is IllegalStateException && it.isNotBlank() } ?: "Extension is not running"
        is PluginHostError.InvalidStreamResult -> SongSources.tidy(error.message).replaceFirstChar { it.uppercaseChar() }
        is PluginHostError.PluginReported ->
            error.userMessage ?: SongSources.tidy(error.message).replaceFirstChar { it.uppercaseChar() }
        is PluginHostError.RemoteDead -> "Extension is not running"
        is PluginHostError.Disabled -> "Turn it on in Extensions"
        is PluginHostError.CapabilityDenied -> "Not available"
        else -> error.userMessage ?: "The server did not answer"
    }

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private fun trimArtwork(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: return
        if (files.size <= ART_MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - ART_MAX_FILES).forEach { it.delete() }
    }
}
