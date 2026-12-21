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
package com.music.spotui.extensions

import android.content.Context
import com.music.spotui.plugin.host.bundle.BundleInspectionResult
import com.music.spotui.plugin.host.bundle.BundleVerificationResult
import com.music.spotui.plugin.host.bundle.BundleVerifier
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Sandboxed `.sxt` extension bundles packaged inside Spotishit's own signed APK so they can be
 * discovered and installed without Developer mode even before the remote catalog lists them.
 *
 * Each entry pins its exact SHA-256 digest and version. When the remote obeliskbots.us catalog
 * publishes an entry for the same extension ID, [BundleExtensionStore] prefers the catalog entry
 * and accepts normal signed updates from it.
 */
object BundledExtensions {

    /** Descriptor for one `.sxt` bundle shipped inside `assets/extensions/`. */
    data class Spec(
        val id: String,
        val name: String,
        val version: String,
        val assetPath: String,
        val sha256: String,
        val sizeBytes: Long,
        val brandColor: Long,
        val tagline: String,
        val description: String,
        val features: Set<ExtensionFeature>,
        val sites: List<String>,
        val minHostApi: Int = 4,
    )

    val YOUTUBE: Spec = Spec(
        id = ProviderDefaults.YOUTUBE_ID,
        name = "YouTube & Alternative",
        version = "1.0.3",
        assetPath = "extensions/com.music.spotui.plugin.youtube.sxt",
        sha256 = "332f9136e8a166df6c0215ac90b095f79c4726dd8019e1f2f5713172382694f5",
        sizeBytes = 3_343_721L,
        brandColor = 0xFFFF4040L,
        tagline = "YouTube Music and YouTube audio",
        description = "Matches and streams audio from YouTube Music and YouTube.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("youtube.com", "googlevideo.com", "ytimg.com", "googleapis.com", "googleusercontent.com", "ggpht.com", "youtu.be"),
        minHostApi = 1,
    )

    /**
     * JioSaavn catalogue source. Its `.sxt` is not part of the public repository; a build lists it
     * only when the file is placed in `assets/extensions/`. It is offered in Discover, never
     * installed without the listener's tap.
     */
    val JIOSAAVN: Spec = Spec(
        id = ProviderDefaults.JIOSAAVN_ID,
        name = "JioSaavn",
        version = "1.0.0",
        assetPath = "extensions/com.music.spotui.plugin.jiosaavn.sxt",
        sha256 = "c2d4cb3a09a71d58918109d1ff9563961709b437d02673bc4ef06becc7b03e82",
        sizeBytes = 46_441L,
        brandColor = 0xFF1CA08CL,
        tagline = "AAC audio up to 320 kbps from the JioSaavn catalogue",
        description = "Matches each song in the JioSaavn catalogue by title, artist and length and plays the same " +
            "recording. Songs without an exact match go to the next source in the play order. The catalogue " +
            "offered depends on your region.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("jiosaavn.com", "saavncdn.com"),
        minHostApi = 5,
    )

    /**
     * Home Server (WebDAV): lists and plays the listener's own music files from a WebDAV server
     * they add under Library, Your servers (plugin API 1.6, "library"). Like JioSaavn, a build
     * lists it only when the file is placed in `assets/extensions/`.
     */
    val WEBDAV: Spec = Spec(
        id = "com.music.spotui.plugin.webdav",
        name = "Home Server (WebDAV)",
        version = "1.0.0",
        assetPath = "extensions/com.music.spotui.plugin.webdav.sxt",
        sha256 = "9286e80ca6c9ace6f9c53651c5c92d98183a4babac72eab9934025fc9cf142d2",
        sizeBytes = 56_450L,
        brandColor = 0xFF5B4FD6L,
        tagline = "Play the music files on your own server",
        description = "Browse, search and play the music files on a WebDAV server you add, for example Nextcloud, " +
            "ownCloud or a NAS. Add the server under Library, Your servers. Only HTTPS servers are supported, and " +
            "Spotishit plays each file straight from your server.",
        features = emptySet(),
        sites = emptyList(),
        minHostApi = 7,
    )

    /**
     * Tidal: plays the matching recording from the listener's own paid Tidal subscription, signed in
     * with a code on Tidal's page. Like JioSaavn, a build lists it only when the file is placed in
     * `assets/extensions/`.
     */
    val TIDAL: Spec = Spec(
        id = "com.music.spotui.plugin.tidal",
        name = "Tidal",
        version = "1.0.0",
        assetPath = "extensions/com.music.spotui.plugin.tidal.sxt",
        sha256 = "c786be924e812080de6d0535cd6d575da288af538f24f5342a72947c8d3aeed5",
        sizeBytes = 61_418L,
        brandColor = 0xFF2B2F3AL,
        tagline = "Lossless FLAC from your Tidal subscription",
        description = "Matches each song in Tidal's catalogue by ISRC, or by title, artist and length, and plays " +
            "the same recording from your own Tidal subscription: FLAC (16-bit, 44.1 kHz) at Lossless quality or " +
            "higher, AAC otherwise. A paid Tidal subscription is needed; you sign in on Tidal's page with a code.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("tidal.com"),
        minHostApi = 7,
    )

    /**
     * Qobuz: plays the matching recording from the listener's own paid Qobuz subscription, signed in
     * on Qobuz's page. Like JioSaavn, a build lists it only when the file is placed in `assets/extensions/`.
     */
    val QOBUZ: Spec = Spec(
        id = "com.music.spotui.plugin.qobuz",
        name = "Qobuz",
        version = "1.0.0",
        assetPath = "extensions/com.music.spotui.plugin.qobuz.sxt",
        sha256 = "dd6718330e4ec0651f48ff35bed1a6d17497ca5a2088256a10d10bd6797024d0",
        sizeBytes = 67_384L,
        brandColor = 0xFF1F3A73L,
        tagline = "Lossless and hi-res FLAC from your Qobuz subscription",
        description = "Matches each song in Qobuz's catalogue by ISRC, or by title, artist and length, and plays " +
            "the same recording from your own Qobuz subscription: FLAC up to 24-bit and 192 kHz at Hi-Res quality, " +
            "16-bit FLAC at Lossless, MP3 320 kbps otherwise. A paid Qobuz subscription is needed; you sign in on " +
            "Qobuz's page.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("qobuz.com"),
        minHostApi = 7,
    )

    /**
     * ARCOD: plays the matching recording from ARCOD Player with the listener's ARCOD account, signed
     * in on ARCOD's page. Like JioSaavn, a build lists it only when the file is placed in `assets/extensions/`.
     */
    val ARCOD: Spec = Spec(
        id = ProviderDefaults.ARCOD_ID,
        name = "ARCOD",
        version = "1.0.1",
        assetPath = "extensions/com.music.spotui.plugin.arcod.sxt",
        sha256 = "94be823d2a10ab0184192a4bba49953c10708ee49e586b37a3ffa1e238d01a7d",
        sizeBytes = 52_145L,
        brandColor = 0xFF3A165CL,
        tagline = "Lossless and hi-res FLAC from ARCOD Player",
        description = "Finds each song in ARCOD Player's catalogue by ISRC, or by title, artist and length, and plays " +
            "the matching recording: FLAC up to 24-bit and 192 kHz at Hi-Res quality, 16-bit FLAC at Lossless, MP3 " +
            "320 kbps otherwise. An ARCOD account is needed; you sign in on ARCOD's own page.",
        features = setOf(ExtensionFeature.Play),
        sites = listOf("arcod.xyz"),
        minHostApi = 7,
    )

    /**
     * Cyan: finds each song in Amazon Music's catalogue through cyan-dl.pages.dev and plays and saves
     * the matching recording as lossless FLAC. Like JioSaavn, a build lists it only when the file is
     * placed in `assets/extensions/`.
     */
    val CYAN: Spec = Spec(
        id = ProviderDefaults.CYAN_ID,
        name = "Cyan",
        version = "1.0.3",
        assetPath = "extensions/com.music.spotui.plugin.cyan.sxt",
        sha256 = "2334c8d57a059f877b164c14f0cc366c4391eae2ea0d6aaf0132dff3d084ec54",
        sizeBytes = 78_103L,
        brandColor = 0xFF0E9BB8L,
        tagline = "Lossless FLAC from Amazon Music through Cyan",
        description = "Finds each song in Amazon Music's catalogue through cyan-dl.pages.dev by title, artist and " +
            "length, then plays and saves the matching recording as lossless FLAC. Spotishit's lossless check " +
            "verifies the audio while it plays. No account is needed.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("cyan-dl.pages.dev", "d17vo8z6jop21h.cloudfront.net"),
        minHostApi = 7,
    )

    /**
     * Ak1ra: plays and saves lossless ALAC from Apple Music through wrapper-lite, with direct
     * streaming and no audio cache. Like JioSaavn, a build lists it only when the file is
     * placed in `assets/extensions/`.
     */
    val AK1RA: Spec = Spec(
        id = ProviderDefaults.AK1RA_ID,
        name = "Ak1ra",
        version = "2.0.0",
        assetPath = "extensions/com.music.spotui.plugin.ak1ra.sxt",
        sha256 = "eb5e3b2bd0f992e844823f649ed82e6ddb2d645c261aedb9e5b7b67adea10628",
        sizeBytes = 117_845L,
        brandColor = 0xFF19344AL,
        tagline = "Lightweight lossless ALAC playback and downloads from Apple Music",
        description = "Matches each song in the public iTunes catalogue by title, artist and length, gets the " +
            "lossless ALAC HLS stream through wrapper-lite at wm.wol.moe with the listener's API key, and " +
            "pipes the repaired fragments directly to playback or a download without an audio cache. " +
            "Requires a wrapper-lite API key in the extension settings.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("wm.wol.moe", "itunes.apple.com", "aod.itunes.apple.com"),
        minHostApi = 7,
    )

    /**
     * SpotiFLAC: matches each song in Qobuz's public catalogue and requests the FLAC file through
     * SpotiFLAC's provider gateway after a one-time device verification. Like JioSaavn, a build lists
     * it only when the file is placed in `assets/extensions/`.
     */
    val SPOTIFLAC: Spec = Spec(
        id = ProviderDefaults.SPOTIFLAC_ID,
        name = "SpotiFLAC",
        version = "1.1.3",
        assetPath = "extensions/com.music.spotui.plugin.spotiflac.sxt",
        sha256 = "af09e37e2c978a3cbefa91dc38c37045f4cf2cf496bf467db49b3adfa1ec4b52",
        sizeBytes = 77_845L,
        brandColor = 0xFF1DB954L,
        tagline = "Lossless FLAC playback and downloads",
        description = "Matches each song in Qobuz's public catalogue by ISRC, or by title and artist, and requests " +
            "the FLAC file through SpotiFLAC's provider gateway (api.zarz.moe). It plays that file and saves it as a " +
            "download. The gateway asks for a device verification once; Spotishit runs that browser check out of " +
            "sight when it can and shows the page only if Cloudflare needs an answer.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
        sites = listOf("api.zarz.moe", "www.qobuz.com", "akamaized.net"),
        minHostApi = 7,
    )

    /**
     * Monochrome 1.0.6 for Monochrome's current service: audio needs a session, which Monochrome
     * issues for the result of its browser check on monochrome.st/challenge. The app runs that
     * check out of sight ([AutomaticChecks]); no account is involved. 1.0.6 also accepts the
     * signed Cloudflare R2 addresses (`r2.cloudflarestorage.com`) that many of Monochrome's
     * playback grants now return; 1.0.5 refused them as outside its allowed sites. Preferred over
     * the catalog's older 1.0.2, which still uses the retired address.
     */
    val MONOCHROME: Spec = Spec(
        id = ProviderDefaults.MONOCHROME_ID,
        name = "Monochrome",
        version = "1.0.6",
        assetPath = "extensions/com.music.spotui.plugin.monochrome.sxt",
        sha256 = "b66e344e0f870ad6303b4ae737e93b697220faa7770ede942ad263bf0432c3f5",
        sizeBytes = 92_125L,
        brandColor = 0xFF9AA0A6L,
        tagline = "Lossless and hi-res FLAC streaming, downloads and lyrics",
        description = "Matches tracks in Monochrome's catalog by ISRC, or by title, version, artist and length, then " +
            "plays and saves the FLAC audio Monochrome serves. Monochrome asks each device to pass a short browser " +
            "check on monochrome.st before it serves audio. No account is needed: Spotishit runs the check out of " +
            "sight when the extension asks for it, and shows it only if it needs an answer.",
        features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
        sites = listOf("monochrome.st", "r2.cloudflarestorage.com", "lrc.red", "lyrics-api.binimum.org"),
        minHostApi = 7,
    )

    /**
     * Bundled extensions this build can offer. Each is listed only when its asset is present in the
     * APK, so the public framework build, which ships no content extension, lists none.
     */
    val ALL: List<Spec> = listOf(SPOTIFLAC, MONOCHROME, JIOSAAVN, WEBDAV, TIDAL, QOBUZ, ARCOD, CYAN, AK1RA)

    /** Earlier YouTube releases used weaker recording checks. */
    internal val previousYouTubeVersions = setOf("1.0.0", "1.0.1", "1.0.2")

    /** Returns all bundled extension specs whose asset file is present in this APK. */
    fun available(context: Context): List<Spec> = ALL.filter { hasAsset(context, it.assetPath) }

    /** Finds a bundled extension spec by [id] when its asset is present in this APK. */
    fun findAvailable(context: Context, id: String): Spec? =
        ALL.firstOrNull { it.id == id }?.takeIf { hasAsset(context, it.assetPath) }

    /** Converts [spec] into a Discover listing shown when the remote catalog does not list it yet. */
    fun toDiscoverListing(
        spec: Spec,
        inFlight: ExtensionPhase?,
        hostSupportsApi: Boolean,
    ): ExtensionListing = ExtensionListing(
        id = spec.id,
        name = spec.name,
        tagline = spec.tagline,
        description = spec.description,
        author = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
        iconUrl = null,
        brandColor = spec.brandColor,
        version = null,
        latestVersion = spec.version,
        sizeBytes = spec.sizeBytes,
        features = spec.features,
        sites = spec.sites,
        kind = ExtensionKind.Sandboxed,
        phase = inFlight ?: ExtensionPhase.NotInstalled(available = hostSupportsApi),
        enabled = false,
        account = ExtensionAccount.NotNeeded,
        statusText = null,
        hasSettings = false,
        publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
        publisherKind = ExtensionPublisherKind.Official,
        lossless = ProviderDefaults.returnsLossless(spec.id),
        setup = ExtensionSetups.known(spec.id),
    )

    /**
     * Copies the bundled asset for [spec] into a temporary file, checks its exact pinned SHA-256
     * and bundle structure via [BundleVerifier.inspect], and returns both the temp file and a
     * [BundleVerificationResult.Valid] descriptor ready for `BundleRepository.installVerified`.
     */
    @Throws(IOException::class)
    fun stageAndVerify(
        context: Context,
        spec: Spec,
        compatibilityChecker: ApiCompatibilityChecker,
    ): Pair<File, BundleVerificationResult.Valid> {
        val tempFile = File(context.cacheDir, "bundled-${spec.id}-${UUID.randomUUID()}.sxt")
        try {
            context.assets.open(spec.assetPath).use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            val verifier = BundleVerifier(
                trustedSignerKeys = emptySet(),
                compatibilityChecker = compatibilityChecker,
            )
            when (val inspected = verifier.inspect(
                bundleFile = tempFile,
                expectedSha256 = spec.sha256,
                expectedId = spec.id,
                expectedVersion = spec.version,
            )) {
                is BundleInspectionResult.Invalid -> {
                    tempFile.delete()
                    throw IOException(inspected.plainMessage)
                }
                is BundleInspectionResult.Ready -> {
                    val valid = inspected.toValid("bundled:${spec.sha256}")
                    return tempFile to valid
                }
            }
        } catch (err: Throwable) {
            tempFile.delete()
            if (err is IOException) throw err
            throw IOException(err.message ?: "Failed to verify bundled extension.", err)
        }
    }

    private fun hasAsset(context: Context, assetPath: String): Boolean = runCatching {
        context.assets.open(assetPath).use { true }
    }.getOrDefault(false)
}
