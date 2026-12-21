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
package com.music.spotui.plugin.host.bundle

import com.music.spotui.plugin.api.PluginContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Trust category of a publisher declared in a v2 extension catalog.
 */
enum class PublisherKind {
    OFFICIAL,
    COMMUNITY,
}

/**
 * Publisher entry declared under `publishers[]` in a v2 extension catalog.
 */
data class CatalogPublisher(
    val id: String,
    val name: String,
    val kind: PublisherKind,
    val url: String? = null,
    val keys: Set<String> = emptySet(),
)

/**
 * Revoked signing keys and bundle SHA-256 hashes declared under `revoked` in a v2 catalog.
 */
data class CatalogRevocations(
    val keys: Set<String> = emptySet(),
    val bundles: Set<String> = emptySet(),
)

/**
 * One extension entry parsed from the extensions catalog JSON index.
 */
data class CatalogEntry(
    val id: String,
    val name: String,
    val tagline: String,
    val description: String,
    val author: String,
    val iconUrl: String?,
    val brandColor: Long?,
    val version: String,
    val bundleUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val signerKey: String,
    val minHostApi: Int,
    val features: List<String>,
    val sites: List<String>,
    val signIn: String,
    val signInUrl: String? = null,
    val signInDoneUrlPrefix: String? = null,
    val publisherId: String? = null,
    val screenshots: List<String> = emptyList(),
    val updatedAt: String? = null,
    val installs: Long = 0L,
    val hostAccounts: List<String> = emptyList(),
    val category: String? = null,
    val origin: String? = null,
    /**
     * Whether the extension returns lossless audio (FLAC, ALAC or WAV), from the entry's
     * `lossless` key or a `lossless` feature token. Null when the catalog does not say.
     */
    val lossless: Boolean? = null,
    /** What the listener has to do before the extension serves audio (entry key `setup`). */
    val setup: ExtensionSetup? = null,
) {
    val isAvailable: Boolean get() = bundleUrl.isNotBlank()
}

/**
 * Parsed extension catalog index (supports v1 and v2 schemas).
 */
data class CatalogIndex(
    val version: Int,
    val extensions: List<CatalogEntry>,
    val sourceBaseDir: File? = null,
    val generatedAt: String? = null,
    val publishers: List<CatalogPublisher> = emptyList(),
    val revoked: CatalogRevocations = CatalogRevocations(),
) {
    private val publishersById: Map<String, CatalogPublisher> by lazy {
        publishers.associateBy { it.id }
    }

    /**
     * Resolves the publisher for [entry]. Version 1 catalogs without `publishers` treat every
     * entry as Official ("Obelisk Bots").
     */
    fun publisherFor(entry: CatalogEntry): CatalogPublisher? {
        val pubId = entry.publisherId?.takeIf { it.isNotBlank() }
        if (pubId != null) {
            return publishersById[pubId]
        }
        if (version < 2 && publishers.isEmpty()) {
            return CatalogPublisher(
                id = OFFICIAL_PUBLISHER_ID,
                name = OFFICIAL_PUBLISHER_NAME,
                kind = PublisherKind.OFFICIAL,
                keys = TrustedExtensionKeys.OFFICIAL_KEYS,
            )
        }
        return null
    }

    /**
     * Returns `true` when [entry] is structurally trustworthy: not revoked, and for available
     * entries its [CatalogEntry.signerKey] belongs to its declared publisher's active keys.
     */
    fun isEntryValid(
        entry: CatalogEntry,
        officialKeys: Set<String> = TrustedExtensionKeys.OFFICIAL_KEYS,
    ): Boolean {
        val normalizedKey = entry.signerKey.trim().lowercase(Locale.ROOT)
        val normalizedSha = entry.sha256.trim().lowercase(Locale.ROOT)
        if (normalizedKey.isNotEmpty() && normalizedKey in revoked.keys) return false
        if (normalizedSha.isNotEmpty() && normalizedSha in revoked.bundles) return false

        if (!entry.isAvailable) {
            // Coming soon entry: if v2 specifies a publisher id, ensure it exists.
            if (version >= 2 && !entry.publisherId.isNullOrBlank()) {
                return publishersById[entry.publisherId] != null
            }
            return true
        }

        if (version < 2 && publishers.isEmpty() && entry.publisherId.isNullOrBlank()) {
            val normalizedOfficial = officialKeys.map { it.trim().lowercase(Locale.ROOT) }.toSet()
            return normalizedKey.isNotEmpty() && normalizedKey in normalizedOfficial
        }

        val pub = publisherFor(entry) ?: return false
        if (normalizedKey.isEmpty() || normalizedKey !in pub.keys) return false
        return true
    }

    /**
     * Finds an active (non-revoked) publisher that owns [signerKeyHex].
     */
    fun findPublisherByKey(signerKeyHex: String): CatalogPublisher? {
        val key = signerKeyHex.trim().lowercase(Locale.ROOT)
        if (key.isEmpty() || key in revoked.keys) return null
        val official = publishers.firstOrNull { it.kind == PublisherKind.OFFICIAL && key in it.keys }
        if (official != null) return official
        return publishers.firstOrNull { key in it.keys }
    }

    /**
     * Returns `true` if either [signerKeyHex] or [bundleSha256] is listed in [revoked].
     */
    fun isBundleRevoked(signerKeyHex: String, bundleSha256: String): Boolean {
        val key = signerKeyHex.trim().lowercase(Locale.ROOT)
        val sha = bundleSha256.trim().lowercase(Locale.ROOT)
        return (key.isNotEmpty() && key in revoked.keys) ||
            (sha.isNotEmpty() && sha in revoked.bundles)
    }

    /** Returns all active official keys from both [officialKeys] and any Official catalog publisher. */
    fun activeOfficialKeys(officialKeys: Set<String> = TrustedExtensionKeys.OFFICIAL_KEYS): Set<String> {
        val out = officialKeys.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toMutableSet()
        for (pub in publishers) {
            if (pub.kind == PublisherKind.OFFICIAL) {
                out.addAll(pub.keys)
            }
        }
        out.removeAll(revoked.keys)
        return out
    }

    companion object {
        const val OFFICIAL_PUBLISHER_ID = "obeliskbots"
        const val OFFICIAL_PUBLISHER_NAME = "Obelisk Bots"
    }
}

/**
 * Verified catalog download containing the parsed index plus the exact raw bytes and Base64
 * signature that passed Ed25519 verification.
 */
data class VerifiedCatalog(
    val index: CatalogIndex,
    val rawBytes: ByteArray,
    val signatureBase64: String,
)

/**
 * Fetches, cryptographically verifies, and parses the JSON extension catalog from HTTPS or a
 * local development file override.
 */
object ExtensionCatalogClient {

    const val DEFAULT_INDEX_URL: String = "https://obeliskbots.us/spotishit/extensions.json"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_INDEX_BYTES = 1024 * 1024
    private const val MAX_SIG_BYTES = 16 * 1024

    /** Parses a catalog JSON string into a [CatalogIndex]. */
    fun parseIndex(jsonText: String, sourceBaseDir: File? = null): CatalogIndex {
        val root = JSONObject(jsonText)
        val version = root.optInt("version", 1)
        val generatedAt = root.optString("generatedAt").trim().takeIf { it.isNotEmpty() }
        val publishers = parsePublishers(root.optJSONArray("publishers"))
        val revoked = parseRevocations(root.optJSONObject("revoked"))

        val arr = root.optJSONArray("extensions") ?: JSONArray()
        val entries = mutableListOf<CatalogEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val publisherId = obj.optString("publisher").trim().takeIf { it.isNotEmpty() }
            entries += CatalogEntry(
                id = id,
                name = name,
                tagline = obj.optString("tagline").trim(),
                description = obj.optString("description").trim(),
                author = obj.optString("author").trim(),
                iconUrl = obj.optString("icon").trim()
                    .ifEmpty { obj.optString("iconUrl").trim() }
                    .ifEmpty { obj.optString("icon_url").trim() }
                    .takeIf { it.isNotEmpty() },
                brandColor = parseBrandColor(obj.optString("brandColor")),
                version = obj.optString("version").trim(),
                bundleUrl = obj.optString("bundleUrl").trim(),
                sha256 = obj.optString("sha256").trim().lowercase(Locale.ROOT),
                sizeBytes = obj.optLong("size", 0L).coerceAtLeast(0L),
                signerKey = obj.optString("signerKey").trim().lowercase(Locale.ROOT),
                minHostApi = obj.optInt("minHostApi", 1),
                features = readStringList(obj.optJSONArray("features")).map { it.lowercase(Locale.ROOT) },
                sites = readStringList(obj.optJSONArray("sites")).mapNotNull { SitePolicy.normalizeHost(it) },
                signIn = obj.optString("signIn", PluginContract.SignIn.NONE)
                    .trim()
                    .lowercase(Locale.ROOT)
                    .ifEmpty { PluginContract.SignIn.NONE },
                signInUrl = obj.optString("signInUrl").trim().takeIf { it.isNotEmpty() },
                signInDoneUrlPrefix = obj.optString("signInDoneUrlPrefix").trim().takeIf { it.isNotEmpty() },
                publisherId = publisherId,
                screenshots = readStringList(obj.optJSONArray("screenshots")),
                updatedAt = obj.optString("updatedAt").trim().takeIf { it.isNotEmpty() },
                installs = obj.optLong("installs", 0L).coerceAtLeast(0L),
                hostAccounts = readStringList(obj.optJSONArray("hostAccounts"))
                    .map { it.lowercase(Locale.ROOT) }
                    .distinct(),
                category = obj.optString("category").trim().takeIf { it.isNotEmpty() },
                origin = obj.optString("origin").trim()
                    .ifEmpty { obj.optString("credit").trim() }
                    .takeIf { it.isNotEmpty() },
                lossless = when {
                    obj.has("lossless") && !obj.isNull("lossless") -> obj.optBoolean("lossless")
                    readStringList(obj.optJSONArray("features")).any { it.equals("lossless", ignoreCase = true) } -> true
                    else -> null
                },
                setup = ExtensionSetup.parse(obj.optJSONObject("setup")),
            )
        }
        return CatalogIndex(
            version = version,
            extensions = entries,
            sourceBaseDir = sourceBaseDir,
            generatedAt = generatedAt,
            publishers = publishers,
            revoked = revoked,
        )
    }

    /**
     * Verifies a Base64-encoded Ed25519 [signatureBase64] over the exact [catalogBytes] against
     * any key in [catalogKeys].
     */
    fun verifyCatalogSignature(
        catalogBytes: ByteArray,
        signatureBase64: String,
        catalogKeys: Set<String> = TrustedExtensionKeys.CATALOG_KEYS,
    ): Boolean {
        val cleanSig = signatureBase64.trim()
        if (cleanSig.isEmpty()) return false
        val sigBytes = try {
            Base64.getDecoder().decode(cleanSig)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (sigBytes.size != 64) return false
        for (rawKey in catalogKeys) {
            val keyBytes = Ed25519Verifier.hexToBytes(rawKey.trim().lowercase(Locale.ROOT)) ?: continue
            if (keyBytes.size != 32) continue
            if (Ed25519Verifier.verify(catalogBytes, sigBytes, keyBytes)) {
                return true
            }
        }
        return false
    }

    /** Derives the `.sig` URL corresponding to [catalogUrl]. */
    fun signatureUrlFor(catalogUrl: String): String {
        val trimmed = catalogUrl.trim()
        val qIdx = trimmed.indexOf('?')
        return if (qIdx >= 0) {
            "${trimmed.substring(0, qIdx)}.sig${trimmed.substring(qIdx)}"
        } else {
            "$trimmed.sig"
        }
    }

    /**
     * Downloads [url] and its companion `.sig`, verifies the signature over the exact catalog
     * bytes using [catalogKeys], and returns the parsed [VerifiedCatalog].
     */
    @Throws(IOException::class)
    fun fetchAndVerifyHttps(
        url: String,
        catalogKeys: Set<String> = TrustedExtensionKeys.CATALOG_KEYS,
    ): VerifiedCatalog {
        val catalogBytes = fetchHttpsBytes(url, MAX_INDEX_BYTES, accept = "application/json")
        val sigUrl = signatureUrlFor(url)
        val sigBytes = fetchHttpsBytes(sigUrl, MAX_SIG_BYTES, accept = "text/plain")
        val sigText = String(sigBytes, StandardCharsets.UTF_8).trim()
        if (!verifyCatalogSignature(catalogBytes, sigText, catalogKeys)) {
            throw IOException("Catalog signature verification failed.")
        }
        val index = parseIndex(String(catalogBytes, StandardCharsets.UTF_8), sourceBaseDir = null)
        return VerifiedCatalog(index = index, rawBytes = catalogBytes, signatureBase64 = sigText)
    }

    /** Downloads bounded bytes over HTTPS. */
    @Throws(IOException::class)
    fun fetchHttpsBytes(
        url: String,
        maxBytes: Int = MAX_INDEX_BYTES,
        accept: String = "*/*",
    ): ByteArray {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            throw IOException("Catalog URL must use HTTPS")
        }
        val conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "Spotishit-ExtensionHost/1.2 (Android)")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Catalog server returned HTTP $code")
            }
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (total + n > maxBytes) {
                        throw IOException("Catalog response exceeded size limit")
                    }
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Parses `#RRGGBB` or `#AARRGGBB` into an unsigned ARGB [Long], or `null` if invalid. */
    fun parseBrandColor(raw: String?): Long? {
        val hex = raw?.trim()?.removePrefix("#").orEmpty()
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.or(0xFF000000L)
            8 -> hex.toLongOrNull(16)
            else -> null
        }
    }

    private fun parsePublishers(array: JSONArray?): List<CatalogPublisher> {
        if (array == null) return emptyList()
        val out = mutableListOf<CatalogPublisher>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val kindRaw = obj.optString("kind").trim().lowercase(Locale.ROOT)
            val kind = when (kindRaw) {
                "official" -> PublisherKind.OFFICIAL
                "community" -> PublisherKind.COMMUNITY
                else -> continue
            }
            val url = obj.optString("url").trim().takeIf { it.isNotEmpty() }
            val keys = readStringList(obj.optJSONArray("keys"))
                .map { it.lowercase(Locale.ROOT) }
                .filter { it.length == 64 }
                .toSet()
            out += CatalogPublisher(id = id, name = name, kind = kind, url = url, keys = keys)
        }
        return out
    }

    private fun parseRevocations(obj: JSONObject?): CatalogRevocations {
        if (obj == null) return CatalogRevocations()
        val keys = readStringList(obj.optJSONArray("keys"))
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
        val bundles = readStringList(obj.optJSONArray("bundles"))
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
        return CatalogRevocations(keys = keys, bundles = bundles)
    }

    private fun readStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item = array.optString(i).trim()
            if (item.isNotEmpty()) out += item
        }
        return out
    }
}
