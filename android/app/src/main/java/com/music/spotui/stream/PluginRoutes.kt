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
package com.music.spotui.stream

import android.content.Context
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.currentStreamingQuality
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import java.util.concurrent.ConcurrentHashMap

/**
 * Connects the playback and download start paths to the plugin host.
 *
 * The host is used only when a source other than Direct can stream or download: an enabled,
 * approved external plugin, an Orpheon extension, or a source the app itself adds while it is
 * needed ([addedSources]). Without one, every caller keeps its shipped route. When the host is used, the
 * provider order comes from the user's Playback or Download order for the quality tier, and each
 * source switch under This song maps to a stable provider ID.
 */
object PluginRoutes {

    /** Source switch kinds that the host routes, and the provider ID each one maps to. */
    private val kindToProviderId: Map<String, String> = linkedMapOf(
        Tune.MONOCHROME to ProviderDefaults.MONOCHROME_ID,
        Tune.DIRECT to ProviderDefaults.DIRECT_ID,
        Tune.NOTEBURNER to ProviderDefaults.NOTEBURNER_ID,
    )

    private val providerIdToKind: Map<String, String> = kindToProviderId.entries.associate { (kind, id) -> id to kind }

    private val downloadJobs = ConcurrentHashMap<String, DownloadJob>()

    /** A download request in flight, so a built-in provider can save the track through its own entry point. */
    class DownloadJob(val context: Context, val song: SongsModel, val callback: Any?)

    /** The pin state of a song under This song. */
    sealed class Pin {
        /** No pin: the user's order applies. */
        object None : Pin()

        /** Pinned to a provider the host routes. */
        data class Host(val providerId: String) : Pin()

        /** Pinned to a source the host does not route (NoteBurner or the web player). */
        object Unrouted : Pin()
    }

    /** The started host, or null before the plugin host has been initialized in this process. */
    fun host(): PluginHost? = SpotishitPlugins.host

    /** True when a source other than Direct can stream. */
    fun streamRouted(): Boolean =
        hasEnabledCapability(PluginContract.Capability.CAP_MEDIA_STREAM) || OrpheonRuntime.hasStreamProvider() ||
            addedSources(ProviderCapability.STREAM).isNotEmpty()

    /** The same for the song with this queue [address], which its own engine may stream. */
    fun streamRouted(address: String): Boolean =
        EngineSongs.sourceOf(address) != null || EngineSongs.isDescribed(address) || streamRouted()

    /** True when a source other than Direct can download. */
    fun downloadRouted(): Boolean =
        hasEnabledCapability(PluginContract.Capability.CAP_DOWNLOAD) || OrpheonRuntime.hasDownloadProvider() ||
            addedSources(ProviderCapability.DOWNLOAD).isNotEmpty()

    /** The same for the song with this queue [address], which its own engine may download. */
    fun downloadRouted(address: String): Boolean = EngineSongs.engineOf(address) != null || downloadRouted()

    /**
     * The sources with [capability] that the app itself adds to the host while they are needed
     * ([com.music.spotui.youtube.BuiltInYouTube]). Direct, Orpheon extensions and the plugins that
     * run in this process are registered with the host in the same way and are not among them.
     */
    private fun addedSources(capability: ProviderCapability): List<BuiltInProvider> {
        val host = host() ?: return emptyList()
        return host.registry.listBuiltInProviders().filter { source ->
            capability in source.capabilities && !source.pinnedOnly && source.providerId != ProviderDefaults.DIRECT_ID &&
                OrpheonRuntime.providerIdOrNull(source.providerId) == null &&
                host.catalog.findById(source.providerId) == null
        }
    }

    /** True when [providerId] is a stream source that the app itself added ([addedSources]). */
    fun isAddedSource(providerId: String): Boolean =
        addedSources(ProviderCapability.STREAM).any { it.providerId == providerId }

    private fun hasEnabledCapability(flag: Int): Boolean {
        val host = host() ?: return false
        return host.catalog.plugins.value.any { plugin ->
            isPluginUsable(host, plugin, flag)
        }
    }

    /**
     * Returns the host provider ID for a source switch kind, or null when the host does not route it.
     * A stream plugin's kind is its own plugin ID, so an installed, enabled and approved stream
     * plugin maps to itself. The Sources rows and the Now Playing chips both use these kinds.
     */
    fun providerIdFor(kind: String): String? =
        kindToProviderId[kind] ?: installedStreamPlugin(kind) ?: OrpheonRuntime.providerIdOrNull(kind)
            ?: kind.takeIf { isAddedSource(it) }

    /** Returns [pluginId] when it names an enabled, approved stream plugin that is installed, or null. */
    private fun installedStreamPlugin(pluginId: String): String? {
        val host = host() ?: return null
        val flag = ProviderCapability.STREAM.contractFlag
        val plugin = host.catalog.plugins.value.firstOrNull { it.pluginId == pluginId } ?: return null
        return if (plugin.hasCapability(flag) && isPluginUsable(host, plugin, flag)) pluginId else null
    }

    private fun isPluginUsable(
        host: PluginHost,
        plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin,
        flag: Int,
    ): Boolean {
        if (!host.trustStore.isPluginEnabled(plugin)) return false
        if ((host.trustStore.approvedCapabilitiesFor(plugin) and flag) == 0) return false
        if (plugin.requestsInProcessExecution && !host.trustStore.isDangerousModeApproved(plugin)) return false
        return true
    }


    /**
     * Returns the pin state of [song]: a pin to a routed provider, a pin to an unrouted source, or
     * none. A song that was added from another engine is pinned to that engine.
     */
    fun pinFor(context: Context, song: SongsModel): Pin {
        EngineSongs.sourceOf(song.url)?.let { return Pin.Host(it) }
        val kind = Tune.pin(context, Tune.key(song))
        if (kind.isNullOrEmpty()) {
            // Without a source that can search for a described song, the app's own YouTube source does.
            val alone = EngineSongs.isDescribed(song.url) && sourceRows(context).all { isCatalogSource(it.providerId) }
            return if (alone) Pin.Host(ProviderDefaults.YOUTUBE_ID) else Pin.None
        }
        return providerIdFor(kind)?.let { Pin.Host(it) } ?: Pin.Unrouted
    }

    /** Removes the source chosen for [song] under This song, so the song uses the automatic order again. */
    fun clearPin(context: Context, song: SongsModel) {
        Tune.setPin(context, Tune.key(song), "")
    }

    /**
     * Whether Direct is likely to be asked for a song soon: it works on this device, and it is the
     * first source in the order or started a song lately. Its sign-in is prepared ahead only then,
     * because the preparation runs a web page in a process of its own.
     */
    @JvmStatic
    fun directExpected(context: Context): Boolean =
        host() != null && !DirectDeviceVerdict.unavailable(context) &&
            (DirectDeviceVerdict.usedLately(context) || sourceRows(context).firstOrNull()?.providerId == ProviderDefaults.DIRECT_ID)

    /**
     * Provider IDs whose source switch rules out [song] on the current network, or whose switch is
     * off for it. Only sources that [sourceRows] lists can be switched off. A song with a pin
     * ignores these switches.
     */
    fun switchedOffFor(context: Context, song: SongsModel): Set<String> {
        val off = sourceRows(context).filter { row -> !Tune.allow(context, song, row.kind) }.map { it.providerId }.toSet()
        // Direct counts as switched off on a device whose DRM module the license service refuses.
        return if (DirectDeviceVerdict.unavailable(context)) off + ProviderDefaults.DIRECT_ID else off
    }

    /**
     * Stream sources that look a track up by its catalog ID instead of searching for it: Direct,
     * and installed extensions whose manifest asks for the host's Spotify account. For a track the
     * catalog reports as not playable these sources can only return a substitute recording.
     */
    fun catalogSourceIds(): Set<String> {
        val ids = linkedSetOf(ProviderDefaults.DIRECT_ID)
        val host = host() ?: return ids
        for (plugin in host.catalog.plugins.value) {
            if (plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) }) ids += plugin.pluginId
        }
        return ids
    }

    /** True when [providerId] looks tracks up by catalog ID (see [catalogSourceIds]). */
    fun isCatalogSource(providerId: String): Boolean = providerId in catalogSourceIds()

    /**
     * Catalog sources to leave out for [song] because the catalog reported it as not playable or
     * does not list it, or an empty set. Unknown playability leaves every source in.
     */
    fun unplayableExclusions(song: SongsModel): Set<String> =
        if (TrackIdentityCheck.catalogUnplayable(song.spotifyPlayable) || EngineSongs.isDescribed(song.url)) catalogSourceIds() else emptySet()

    /** Whether the current playback order has a source that can search for this recording. */
    fun hasSearchSource(context: Context, song: SongsModel): Boolean {
        if (PlaylistFiles.needsOwnCopy(song.url)) return false
        val pin = pinFor(context, song)
        if (pin is Pin.Unrouted) return false
        val excluded = catalogSourceIds()
        return sourceRows(context).any { row ->
            row.providerId !in excluded &&
                (if (pin is Pin.Host) row.providerId == pin.providerId else Tune.allow(context, song, row.kind))
        }
    }

    /** Returns the source switch kind for a host provider ID, or null for other providers. */
    fun kindFor(providerId: String): String? = providerIdToKind[providerId]

    internal fun beforeDirect(rows: List<SourceRow>, excluded: Set<String>): List<SourceRow> =
        rows.filterNot { it.providerId in excluded }.takeWhile { it.providerId != ProviderDefaults.DIRECT_ID }

    internal fun noteBurnerBeforeDirect(rows: List<SourceRow>, excluded: Set<String>): Boolean =
        ProviderDefaults.DIRECT_ID !in excluded && rows.any { it.providerId == ProviderDefaults.DIRECT_ID } &&
            beforeDirect(rows, excluded).any { it.providerId == ProviderDefaults.NOTEBURNER_ID }

    /** One source on the Playback sources page: its provider ID, switch kind, name and whether it is built in. */
    data class SourceRow(
        val providerId: String,
        val kind: String,
        val displayName: String,
        val builtIn: Boolean,
        val priority: Int = 0,
    )

    /**
     * Stream sources in the order the Playback chain tries them for [tier]: Direct, which is built
     * in, each installed plugin that is enabled and approved for stream playback, Orpheon
     * extensions, and the sources the app adds itself. The saved
     * order comes first. Sources that are not in it follow built-in first, then by priority and ID,
     * which is the order the Extensions screen shows.
     */
    fun sourceRows(context: Context, tier: String = playbackTier(context)): List<SourceRow> {
        val direct = SourceRow(ProviderDefaults.DIRECT_ID, Tune.DIRECT, "Direct", builtIn = true, priority = 50)
        val orpheon = OrpheonRuntime.sourceRows()
        val host = host() ?: return listOf(direct) + orpheon
        val flag = ProviderCapability.STREAM.contractFlag
        val installed = host.catalog.plugins.value
            .distinctBy { it.pluginId }
            .filter { plugin ->
                plugin.hasCapability(flag) && isPluginUsable(host, plugin, flag) &&
                    ProviderDefaults.supportsPlaybackTier(plugin.pluginId, tier)
            }
        val rows = linkedMapOf(ProviderDefaults.DIRECT_ID to direct)
        for (plugin in installed) {
            rows[plugin.pluginId] = SourceRow(
                plugin.pluginId,
                kindFor(plugin.pluginId) ?: plugin.pluginId,
                plugin.displayName,
                builtIn = false,
                priority = plugin.defaultPriority,
            )
        }
        for (row in orpheon) rows[row.providerId] = row
        for (added in addedSources(ProviderCapability.STREAM)) {
            rows[added.providerId] = SourceRow(
                added.providerId, added.providerId, added.displayName, builtIn = false, priority = added.defaultPriority,
            )
        }
        // A source that has no audio of this quality is not asked, so it goes behind the ones that are.
        val candidates = host.registry.lineupCandidates(ProviderCapability.STREAM, tier)
        val asked = candidates.mapTo(HashSet()) { it.id }
        val unasked = installed.map { it.pluginId }.filterNot { it in asked }.toSet()
        // At Data saver a source without small versions is asked after the ones that have them.
        val large = if (tier != PluginContract.Quality.DATA_SAVER) emptySet() else
            candidates.filterNot(host.registry::servesSmallVersions).mapTo(HashSet()) { it.id }
        val rank = host.orderingStore.getPreferredOrder(ProviderCapability.STREAM, tier).orEmpty()
            .filterNot { it in unasked }
            .withIndex().associate { it.value to it.index }
        return rows.values.sortedWith(
            compareBy<SourceRow> { if (it.providerId in large) 1 else 0 }
                .thenBy { rank[it.providerId] ?: Int.MAX_VALUE }
                // A newly installed Orpheon source is asked before the app's own sources until
                // the user moves it in Playback and download order.
                .thenBy { if (it.providerId.startsWith("orpheon.")) 0 else 1 }
                .thenBy { if (it.builtIn) 0 else 1 }
                .thenByDescending { it.priority }
                .thenBy { it.providerId },
        )
    }

    /** Maps a Settings stream quality to the tier the host dispatches on. */
    fun tierFor(quality: StreamQuality): String = when (quality) {
        StreamQuality.LOW, StreamQuality.NORMAL -> PluginContract.Quality.DATA_SAVER
        StreamQuality.HIGH -> PluginContract.Quality.HIGH
        StreamQuality.LOSSLESS -> PluginContract.Quality.LOSSLESS
    }

    /** The playback tier for the current network, from the Media quality setting. */
    fun playbackTier(context: Context): String = tierFor(currentStreamingQuality(context))

    /** The download tier, from the Download quality setting. */
    fun downloadTier(context: Context): String = tierFor(getDownloadQuality(context))

    /** True for the tiers that ask for lossless audio. */
    fun isLosslessTier(tier: String): Boolean =
        tier == PluginContract.Quality.LOSSLESS || tier == PluginContract.Quality.HIRES || tier == PluginContract.Quality.ATMOS

    /**
     * Download sources that cannot deliver lossless audio: the catalog sources (see
     * [catalogSourceIds]), which return the catalog's own compressed files, and the search sources
     * that serve compressed streams. A request for a lossless copy leaves them out.
     */
    fun lossySourceIds(): Set<String> {
        val fixed = catalogSourceIds() + setOf(ProviderDefaults.YOUTUBE_ID, ProviderDefaults.JIOSAAVN_ID)
        val host = host() ?: return fixed
        // Every other download source that does not declare lossless audio is left out as well, also
        // while it rests or when the listener left it out of the Downloads order.
        val undeclared = host.registry.lineupCandidates(ProviderCapability.DOWNLOAD)
            .filterNot { host.registry.returnsLossless(it) }
            .map { it.id }
        return fixed + undeclared
    }

    /**
     * Name of the first source in the Downloads order that can deliver lossless audio and that
     * [accepts] allows, or null when the download quality is not lossless or no such source is
     * installed and enabled. One that takes no requests at the moment counts, because downloads
     * wait for it.
     */
    fun losslessDownloadSource(context: Context, accepts: (providerId: String) -> Boolean = { true }): String? {
        val tier = downloadTier(context)
        if (!isLosslessTier(tier) || !downloadRouted()) return null
        return losslessDownloadSources(tier).firstOrNull(accepts)?.let { com.music.spotui.downloads.DownloadSources.nameOf(it) }
    }

    /** The sources in the Downloads order for [tier] that return lossless audio, also those that take no requests at the moment. */
    fun losslessDownloadSources(tier: String): List<String> {
        val host = host() ?: return emptyList()
        val lossy = lossySourceIds()
        return host.registry.getOrderedProviders(ProviderCapability.DOWNLOAD, qualityTier = tier, includeCoolingDown = true)
            .filter { it.id !in lossy && host.registry.returnsLossless(it) }
            .map { it.id }
    }

    /**
     * Builds the track descriptor the host dispatches on. The track ID is the song's queue URL,
     * which is also the query the player uses, so a built-in provider can find the request.
     */
    fun descriptor(song: SongsModel, tier: String, pinned: Boolean): TrackDescriptor = TrackDescriptor(
        spotishitTrackId = song.url,
        spotifyTrackId = song.spotifyTrackId.takeIf { it.isNotBlank() },
        isrc = song.spotifyTrackId.takeIf { it.isNotBlank() }?.let(LyricsProviders::cachedIsrc),
        title = song.title,
        artists = listOf(song.singer).filter { it.isNotBlank() },
        album = song.album.takeIf { it.isNotBlank() },
        durationMs = song.durationMs.coerceAtLeast(0).toLong(),
        uri = song.url.takeIf { it.startsWith("spotify:") && !SpotifyLocalFile.isAddress(it) } ?: EngineSongs.sourceAddress(song.url),
        preferredQuality = tier,
        pinned = pinned,
    )

    /**
     * Fills the ISRC and duration the host needs for matching, from the Spotify metadata that the
     * app already reads for lyrics. Returns null when the track has no Spotify ID or the lookup has
     * no values. Values already on the descriptor are kept.
     */
    fun resolveIdentity(track: TrackDescriptor): TrackDescriptor? {
        val id = track.spotifyTrackId ?: return null
        val values = LyricsProviders.identity(id) ?: return null
        val isrc = values.getOrNull(0) ?: track.isrc
        val duration = if (track.durationMs > 0L) track.durationMs else values.getOrNull(1)?.toLongOrNull() ?: 0L
        return track.copy(isrc = isrc, durationMs = duration)
    }

    /**
     * Songs being downloaded again, by song address: the value is the one source to ask, or an
     * empty string for the usual Downloads order. Set by [SongSources.redownload].
     */
    private val redownloads = ConcurrentHashMap<String, String>()

    /**
     * Marks the next download of the song with address [url] as a download again: the saved file
     * stays until a new file is saved and is then replaced by it, whatever their qualities, and
     * only [providerId] is asked when it is given. [endRedownload] clears the mark.
     */
    fun beginRedownload(url: String, providerId: String?) {
        if (url.isBlank()) return
        redownloads[url] = providerId.orEmpty()
    }

    /** Clears the mark set by [beginRedownload]. */
    fun endRedownload(url: String) {
        redownloads.remove(url)
    }

    /** True while the song with address [url] is being downloaded again (see [beginRedownload]). */
    fun isRedownload(url: String?): Boolean = url != null && redownloads.containsKey(url)

    /** The single download source for the song with address [url], chosen or its own, or null for the usual order. */
    fun downloadOnlyFor(url: String): String? = redownloads[url]?.takeIf { it.isNotEmpty() } ?: EngineSongs.sourceOf(url)
        ?: ProviderDefaults.YOUTUBE_ID.takeIf { EngineSongs.isDescribed(url) && savingSourceIds().all(::isCatalogSource) }

    /** IDs of the download sources the host would ask at [tier], including ones resting after failures. */
    fun downloadSourceIds(tier: String): List<String> {
        val host = host() ?: return emptyList()
        return host.registry.getOrderedProviders(ProviderCapability.DOWNLOAD, qualityTier = tier, includeCoolingDown = true)
            .map { it.id }
            .distinct()
    }

    /** IDs of every installed source that can save songs, also at another quality or outside the Downloads order. */
    fun savingSourceIds(): List<String> =
        host()?.registry?.lineupCandidates(ProviderCapability.DOWNLOAD)?.map { it.id }.orEmpty()

    /** Registers a download request for the duration of a dispatch. */
    fun beginDownload(job: DownloadJob) {
        downloadJobs[job.song.url] = job
    }

    /** Removes the download request registered for [trackId]. */
    fun endDownload(trackId: String) {
        downloadJobs.remove(trackId)
    }

    /** The download request registered for [trackId], or null when none is in flight. */
    fun downloadJob(trackId: String): DownloadJob? = downloadJobs[trackId]
}
