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

    /** No content extensions are bundled inside the framework APK by default. */
    val ALL: List<Spec> = emptyList()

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
