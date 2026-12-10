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
package com.music.spotui.plugin.host.trust

/**
 * Persisted user consent and enablement state for an installed plugin package,
 * pinned to a specific APK signing certificate SHA-256 digest.
 */
data class PluginTrustRecord(
    val packageName: String,
    val signingCertSha256: String,
    val approvedCapabilities: Int,
    val approvedAtEpochMs: Long,
    val enabled: Boolean = true,
    val dangerousApproved: Boolean = false,
    val dangerousGrantedAtEpochMs: Long? = null,
    val revokedDueToCertChange: Boolean = false,
) {
    /**
     * Returns `true` when [certSha256] matches the approved certificate pin and this
     * record has not been revoked.
     */
    fun isApprovedFor(certSha256: String): Boolean =
        !revokedDueToCertChange &&
            signingCertSha256.isNotEmpty() &&
            signingCertSha256.equals(certSha256, ignoreCase = true)

    /**
     * Returns `true` when [certSha256] matches and the plugin is both approved and enabled.
     */
    fun isEnabledFor(certSha256: String): Boolean =
        isApprovedFor(certSha256) && enabled

    /**
     * Returns `true` when Dangerous Mode is explicitly granted for [certSha256] and enabled.
     */
    fun isDangerousApprovedFor(certSha256: String): Boolean =
        isEnabledFor(certSha256) && dangerousApproved
}

/**
 * Computed trust classification for a discovered plugin.
 */
enum class PluginApprovalState {
    /** Plugin has no active approval for its current signing certificate. */
    PENDING_APPROVAL,

    /** Prior approval was automatically revoked because the signing certificate changed. */
    REVOKED_CERT_CHANGED,

    /** Approved for the current certificate, but currently disabled. */
    APPROVED_DISABLED,

    /** Approved for the current certificate and enabled for binding/dispatch. */
    APPROVED_ENABLED,
}

/**
 * Observable events emitted by [PluginTrustStore] when consent or trust state changes.
 */
sealed class TrustEvent {
    data class Approved(val packageName: String, val signingCertSha256: String, val capabilities: Int) : TrustEvent()
    data class ApprovalRevoked(val packageName: String) : TrustEvent()
    data class CertificateChangedRevoked(
        val packageName: String,
        val previousCertSha256: String,
        val newCertSha256: String,
    ) : TrustEvent()

    data class EnabledChanged(val packageName: String, val enabled: Boolean) : TrustEvent()
    data class DangerousModeGranted(
        val packageName: String,
        val signingCertSha256: String,
        val grantedAtEpochMs: Long,
    ) : TrustEvent()

    data class DangerousModeRevoked(val packageName: String) : TrustEvent()
}
