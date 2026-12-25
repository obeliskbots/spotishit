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

import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Result of verifying a `.sxt` sandboxed extension bundle before installation.
 */
sealed class BundleVerificationResult {
    data class Valid(
        val manifest: BundleManifest,
        val bundleSha256: String,
        val signerKeyHex: String,
        val dexEntryNames: List<String>,
        val hasIcon: Boolean,
    ) : BundleVerificationResult()

    /** The bundle is refused for [reasonCode]; [detail] is for the log and for developers. */
    data class Invalid(
        val reasonCode: String,
        val detail: String,
    ) : BundleVerificationResult() {
        /** What a listener reads. */
        val plainMessage: String get() = ExternalBundleVerifier.refusalFor(reasonCode)
    }
}

/**
 * Result of inspecting an unpinned `.sxt` archive (structural safety, manifest, dex, API
 * compatibility, and canonical digest payload for Ed25519 signature matching).
 */
sealed class BundleInspectionResult {
    data class Ready(
        val manifest: BundleManifest,
        val bundleSha256: String,
        val sizeBytes: Long,
        val canonicalManifest: ByteArray,
        val signatureBytes: ByteArray,
        val dexEntryNames: List<String>,
        val iconBytes: ByteArray?,
    ) : BundleInspectionResult() {
        /** Returns `true` if [keyHex] verifies this bundle's Ed25519 signature. */
        fun matchesKey(keyHex: String): Boolean {
            val normalized = keyHex.trim().lowercase(Locale.ROOT)
            val keyBytes = Ed25519Verifier.hexToBytes(normalized) ?: return false
            if (keyBytes.size != 32) return false
            return Ed25519Verifier.verify(canonicalManifest, signatureBytes, keyBytes)
        }

        /** Converts a structurally valid inspection into a [BundleVerificationResult.Valid]. */
        fun toValid(signerKeyHex: String): BundleVerificationResult.Valid = BundleVerificationResult.Valid(
            manifest = manifest,
            bundleSha256 = bundleSha256,
            signerKeyHex = signerKeyHex,
            dexEntryNames = dexEntryNames,
            hasIcon = iconBytes != null,
        )
    }

    /** The bundle is refused for [reasonCode]; [detail] is for the log and for developers. */
    data class Invalid(
        val reasonCode: String,
        val detail: String,
    ) : BundleInspectionResult() {
        /** What a listener reads. */
        val plainMessage: String get() = ExternalBundleVerifier.refusalFor(reasonCode)
    }
}

/**
 * Verifies `.sxt` extension bundles: file SHA-256, pinned Ed25519 signer trust, Ed25519
 * signature over the canonical SHA-256 entry manifest, absence of native binaries, manifest
 * schema validity, and host API compatibility.
 */
class BundleVerifier(
    private val trustedSignerKeys: Set<String> = TrustedExtensionKeys.OFFICIAL_KEYS,
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
) {
    /**
     * Inspects [bundleFile] for archive safety, manifest schema, absence of native code, dex
     * presence, and API compatibility without checking who signed it yet.
     */
    fun inspect(
        bundleFile: File,
        expectedSha256: String? = null,
        expectedId: String? = null,
        expectedVersion: String? = null,
    ): BundleInspectionResult {
        if (!bundleFile.isFile || bundleFile.length() <= 0L) {
            return BundleInspectionResult.Invalid("missing_file", "Extension file could not be read.")
        }

        val actualFileSha = sha256File(bundleFile)
        val wantedSha = expectedSha256?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (wantedSha.isNotEmpty() && actualFileSha != wantedSha) {
            return BundleInspectionResult.Invalid(
                "sha256_mismatch",
                "Extension download was modified or corrupted.",
            )
        }

        val entryDigests = sortedMapOf<String, String>()
        var signatureBytes: ByteArray? = null
        var extensionManifestText: String? = null
        var altManifestText: String? = null
        val dexEntries = mutableListOf<String>()
        var iconBytes: ByteArray? = null

        try {
            ZipFile(bundleFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    if (!isSafeEntryPath(name)) {
                        return BundleInspectionResult.Invalid(
                            "unsafe_path",
                            "Extension bundle contains an unsafe file path.",
                        )
                    }
                    if (isNativeEntry(name)) {
                        return BundleInspectionResult.Invalid(
                            "native_code_forbidden",
                            "Sandboxed extensions cannot contain native code.",
                        )
                    }
                    if (entry.size > MAX_ENTRY_BYTES) {
                        return BundleInspectionResult.Invalid(
                            "entry_too_large",
                            "Extension bundle contains an oversized file.",
                        )
                    }
                    val bytes = readBounded(zip.getInputStream(entry), MAX_ENTRY_BYTES)
                        ?: return BundleInspectionResult.Invalid(
                            "entry_too_large",
                            "Extension bundle contains an oversized file.",
                        )
                    if (name == SIGNATURE_ENTRY) {
                        signatureBytes = bytes
                    } else {
                        if (entryDigests.containsKey(name)) {
                            return BundleInspectionResult.Invalid(
                                "duplicate_entry",
                                "Extension bundle contains duplicate files.",
                            )
                        }
                        entryDigests[name] = sha256Bytes(bytes)
                        when {
                            name == MANIFEST_ENTRY -> extensionManifestText = String(bytes, StandardCharsets.UTF_8)
                            name == ALT_MANIFEST_ENTRY -> altManifestText = String(bytes, StandardCharsets.UTF_8)
                            name == ICON_ENTRY -> iconBytes = bytes
                            DEX_ENTRY_REGEX.matches(name) -> dexEntries += name
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return BundleInspectionResult.Invalid("corrupt_zip", "Extension bundle is corrupted.")
        }

        val sig = signatureBytes
        if (sig == null || sig.size != 64) {
            return BundleInspectionResult.Invalid("missing_signature", "Extension bundle is not signed.")
        }

        val rawManifest = extensionManifestText ?: altManifestText
            ?: return BundleInspectionResult.Invalid("missing_manifest", "Extension metadata is missing.")
        val manifest = try {
            BundleManifest.parse(rawManifest)
        } catch (_: Exception) {
            return BundleInspectionResult.Invalid("bad_manifest", "Extension metadata is unreadable.")
        }

        val manifestErrors = manifest.validate()
        if (manifestErrors.isNotEmpty()) {
            return BundleInspectionResult.Invalid(
                "invalid_manifest",
                "Extension metadata is invalid: ${manifestErrors.first()}.",
            )
        }
        if (!expectedId.isNullOrBlank() && manifest.id != expectedId) {
            return BundleInspectionResult.Invalid(
                "id_mismatch",
                "Extension identity does not match the catalog entry.",
            )
        }
        if (!expectedVersion.isNullOrBlank() && manifest.version != expectedVersion) {
            return BundleInspectionResult.Invalid(
                "version_mismatch",
                "Extension version does not match the catalog entry.",
            )
        }

        if ("classes.dex" !in dexEntries) {
            return BundleInspectionResult.Invalid("missing_dex", "Extension contains no executable code.")
        }

        val compat = compatibilityChecker.check(manifest.apiVersion, manifest.minHostApiVersion)
        if (compat is CompatibilityResult.Incompatible) {
            return BundleInspectionResult.Invalid(
                "incompatible_api",
                "This extension requires a newer version of Spotishit.",
            )
        }

        val sortedDex = dexEntries.sortedWith(compareBy({ dexIndex(it) }, { it }))
        return BundleInspectionResult.Ready(
            manifest = manifest,
            bundleSha256 = actualFileSha,
            sizeBytes = bundleFile.length(),
            canonicalManifest = buildCanonicalManifest(entryDigests),
            signatureBytes = sig,
            dexEntryNames = sortedDex,
            iconBytes = iconBytes,
        )
    }

    /**
     * Verifies [bundleFile] against [expectedSha256] (if non-blank), [signerKeyHex],
     * [trustedSignerKeys], and optional catalog identity constraints.
     */
    fun verify(
        bundleFile: File,
        signerKeyHex: String,
        expectedSha256: String? = null,
        expectedId: String? = null,
        expectedVersion: String? = null,
    ): BundleVerificationResult {
        val normalizedKey = signerKeyHex.trim().lowercase(Locale.ROOT)
        val keyBytes = Ed25519Verifier.hexToBytes(normalizedKey)
        if (keyBytes == null || keyBytes.size != 32) {
            return BundleVerificationResult.Invalid("invalid_signer", "Extension signer key is invalid.")
        }

        val normalizedTrusted = trustedSignerKeys.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        if (normalizedTrusted.isEmpty() || normalizedKey !in normalizedTrusted) {
            return BundleVerificationResult.Invalid(
                "untrusted_signer",
                "This extension isn't signed by a trusted key.",
            )
        }

        return when (val inspected = inspect(bundleFile, expectedSha256, expectedId, expectedVersion)) {
            is BundleInspectionResult.Invalid ->
                BundleVerificationResult.Invalid(inspected.reasonCode, inspected.detail)
            is BundleInspectionResult.Ready -> {
                if (!Ed25519Verifier.verify(inspected.canonicalManifest, inspected.signatureBytes, keyBytes)) {
                    BundleVerificationResult.Invalid(
                        "bad_signature",
                        "Extension signature check failed. The file may have been altered.",
                    )
                } else {
                    inspected.toValid(normalizedKey)
                }
            }
        }
    }

    companion object {
        const val MANIFEST_ENTRY = "extension.json"
        const val ALT_MANIFEST_ENTRY = "manifest.json"
        const val SIGNATURE_ENTRY = "signature"
        const val ICON_ENTRY = "icon.png"
        private const val MAX_ENTRY_BYTES = 32 * 1024 * 1024
        private val DEX_ENTRY_REGEX = Regex("^classes([2-9]|[1-9][0-9]*)?\\.dex$")

        internal fun buildCanonicalManifest(sortedEntryDigests: Map<String, String>): ByteArray {
            val sb = StringBuilder()
            for (name in sortedEntryDigests.keys.sorted()) {
                sb.append(name).append('\n').append(sortedEntryDigests.getValue(name)).append('\n')
            }
            return sb.toString().toByteArray(StandardCharsets.UTF_8)
        }

        fun sha256File(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return toHex(md.digest())
        }

        internal fun sha256Bytes(bytes: ByteArray): String =
            toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun toHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                if (v < 0x10) sb.append('0')
                sb.append(v.toString(16))
            }
            return sb.toString().lowercase(Locale.ROOT)
        }

        private fun isSafeEntryPath(name: String): Boolean {
            if (name.isEmpty() || name.startsWith("/") || name.contains('\u0000')) return false
            val segments = name.split('/')
            return segments.none { it == ".." || it.isEmpty() }
        }

        private fun isNativeEntry(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return lower.endsWith(".so") || lower.startsWith("lib/") || lower.contains("/lib/")
        }

        private fun dexIndex(name: String): Int {
            if (name == "classes.dex") return 1
            return name.removePrefix("classes").removeSuffix(".dex").toIntOrNull() ?: Int.MAX_VALUE
        }

        private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (total + n > maxBytes) return null
                    out.write(buf, 0, n)
                    total += n
                }
                return out.toByteArray()
            }
        }
    }
}
