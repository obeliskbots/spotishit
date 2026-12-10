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

import android.content.Context
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Manages per-plugin approval records keyed by `(packageName, signingCertSha256)`,
 * enablement state, Dangerous Mode consent grants, and automatic revocation on
 * signing certificate changes.
 */
class PluginTrustStore(
    private val storage: PluginTrustStorage,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context) : this(SharedPreferencesTrustStorage(context.applicationContext))

    private val lock = Any()
    private val _records = MutableStateFlow(storage.loadAll())

    /** Current map of persisted trust records keyed by Android package name. */
    val records: StateFlow<Map<String, PluginTrustRecord>> = _records.asStateFlow()

    private val _events = MutableSharedFlow<TrustEvent>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Stream of consent and certificate-revocation events. */
    val events: SharedFlow<TrustEvent> = _events.asSharedFlow()

    /**
     * Grants sandboxed approval for [packageName] pinned to [signingCertSha256] and
     * [approvedCapabilities]. Dangerous Mode remains off unless explicitly granted.
     */
    fun approvePlugin(
        packageName: String,
        signingCertSha256: String,
        approvedCapabilities: Int,
        enabled: Boolean = true,
    ): PluginTrustRecord {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(signingCertSha256.isNotBlank()) { "signingCertSha256 must not be blank" }

        val normalizedCert = signingCertSha256.lowercase(Locale.ROOT)
        val record = synchronized(lock) {
            val existing = _records.value[packageName]
            val preserveDangerous = existing != null &&
                existing.isApprovedFor(normalizedCert) &&
                existing.dangerousApproved
            val updated = PluginTrustRecord(
                packageName = packageName,
                signingCertSha256 = normalizedCert,
                approvedCapabilities = approvedCapabilities,
                approvedAtEpochMs = clock(),
                enabled = enabled,
                dangerousApproved = preserveDangerous,
                dangerousGrantedAtEpochMs = if (preserveDangerous) existing?.dangerousGrantedAtEpochMs else null,
                revokedDueToCertChange = false,
            )
            storage.saveRecord(updated)
            _records.value = _records.value + (packageName to updated)
            updated
        }
        _events.tryEmit(TrustEvent.Approved(packageName, normalizedCert, approvedCapabilities))
        return record
    }

    /**
     * Enables or disables an already-approved plugin. Has no effect if the plugin
     * has no active approval record.
     */
    fun setEnabled(packageName: String, enabled: Boolean): Boolean {
        val updated = synchronized(lock) {
            val existing = _records.value[packageName] ?: return false
            if (existing.revokedDueToCertChange) return false
            if (existing.enabled == enabled) return true
            val next = existing.copy(enabled = enabled)
            storage.saveRecord(next)
            _records.value = _records.value + (packageName to next)
            true
        }
        if (updated) {
            _events.tryEmit(TrustEvent.EnabledChanged(packageName, enabled))
        }
        return updated
    }

    /**
     * Records explicit Dangerous Mode consent for [packageName] pinned to [signingCertSha256].
     * Requires that the plugin is already approved for the exact same certificate.
     */
    fun grantDangerousMode(packageName: String, signingCertSha256: String): Boolean {
        val normalizedCert = signingCertSha256.lowercase(Locale.ROOT)
        val now = clock()
        val granted = synchronized(lock) {
            val existing = _records.value[packageName] ?: return false
            if (!existing.isApprovedFor(normalizedCert)) return false
            val next = existing.copy(
                dangerousApproved = true,
                dangerousGrantedAtEpochMs = now,
            )
            storage.saveRecord(next)
            _records.value = _records.value + (packageName to next)
            true
        }
        if (granted) {
            _events.tryEmit(TrustEvent.DangerousModeGranted(packageName, normalizedCert, now))
        }
        return granted
    }

    /**
     * Revokes Dangerous Mode consent for [packageName] while preserving sandboxed approval.
     */
    fun revokeDangerousMode(packageName: String): Boolean {
        val revoked = synchronized(lock) {
            val existing = _records.value[packageName] ?: return false
            if (!existing.dangerousApproved && existing.dangerousGrantedAtEpochMs == null) return false
            val next = existing.copy(
                dangerousApproved = false,
                dangerousGrantedAtEpochMs = null,
            )
            storage.saveRecord(next)
            _records.value = _records.value + (packageName to next)
            true
        }
        if (revoked) {
            _events.tryEmit(TrustEvent.DangerousModeRevoked(packageName))
        }
        return revoked
    }

    /**
     * Removes approval and dangerous-mode consent for [packageName].
     */
    fun revokeApproval(packageName: String) {
        val removed = synchronized(lock) {
            if (!_records.value.containsKey(packageName)) return
            storage.deleteRecord(packageName)
            _records.value = _records.value - packageName
            true
        }
        if (removed) {
            _events.tryEmit(TrustEvent.ApprovalRevoked(packageName))
        }
    }

    /**
     * Reconciles stored trust pins against currently discovered plugins. Any plugin whose
     * current signing certificate differs from its approved certificate pin has both normal
     * and dangerous-mode approvals immediately revoked.
     */
    fun reconcileWithDiscovered(plugins: List<DiscoveredPlugin>): List<TrustEvent.CertificateChangedRevoked> {
        val revokedEvents = mutableListOf<TrustEvent.CertificateChangedRevoked>()
        synchronized(lock) {
            var nextMap = _records.value
            val byPackage = plugins.groupBy { it.packageName }
            for ((packageName, pkgPlugins) in byPackage) {
                val existing = nextMap[packageName] ?: continue
                if (existing.revokedDueToCertChange) continue
                val currentCert = pkgPlugins.firstOrNull { it.signingCertSha256.isNotEmpty() }?.signingCertSha256
                    ?.lowercase(Locale.ROOT)
                    ?: ""
                if (currentCert.isEmpty() || !existing.signingCertSha256.equals(currentCert, ignoreCase = true)) {
                    val revoked = existing.copy(
                        enabled = false,
                        dangerousApproved = false,
                        dangerousGrantedAtEpochMs = null,
                        revokedDueToCertChange = true,
                    )
                    storage.saveRecord(revoked)
                    nextMap = nextMap + (packageName to revoked)
                    revokedEvents += TrustEvent.CertificateChangedRevoked(
                        packageName = packageName,
                        previousCertSha256 = existing.signingCertSha256,
                        newCertSha256 = currentCert,
                    )
                }
            }
            _records.value = nextMap
        }
        for (event in revokedEvents) {
            _events.tryEmit(event)
        }
        return revokedEvents
    }

    /** Computes the [PluginApprovalState] for [plugin]. */
    fun approvalStateFor(plugin: DiscoveredPlugin): PluginApprovalState {
        val record = _records.value[plugin.packageName] ?: return PluginApprovalState.PENDING_APPROVAL
        if (record.revokedDueToCertChange) return PluginApprovalState.REVOKED_CERT_CHANGED
        if (!record.isApprovedFor(plugin.signingCertSha256)) {
            return PluginApprovalState.REVOKED_CERT_CHANGED
        }
        return if (record.enabled) {
            PluginApprovalState.APPROVED_ENABLED
        } else {
            PluginApprovalState.APPROVED_DISABLED
        }
    }

    /** Returns `true` if [plugin] is approved, enabled, and valid for its current certificate. */
    fun isPluginEnabled(plugin: DiscoveredPlugin): Boolean {
        if (!plugin.isValid) return false
        val record = _records.value[plugin.packageName] ?: return false
        return record.isEnabledFor(plugin.signingCertSha256)
    }

    /** Returns the intersection of [plugin]'s declared capabilities and the user's approved capabilities. */
    fun approvedCapabilitiesFor(plugin: DiscoveredPlugin): Int {
        val record = _records.value[plugin.packageName] ?: return 0
        if (!record.isApprovedFor(plugin.signingCertSha256)) return 0
        return plugin.capabilities and record.approvedCapabilities
    }

    /** Returns `true` if Dangerous Mode has been explicitly approved for [plugin]'s current certificate. */
    fun isDangerousModeApproved(plugin: DiscoveredPlugin): Boolean {
        if (!plugin.isValid || !plugin.requestsInProcessExecution) return false
        val record = _records.value[plugin.packageName] ?: return false
        return record.isDangerousApprovedFor(plugin.signingCertSha256)
    }

    /** Returns the stored trust record for [packageName], if any. */
    fun getRecord(packageName: String): PluginTrustRecord? = _records.value[packageName]
}
