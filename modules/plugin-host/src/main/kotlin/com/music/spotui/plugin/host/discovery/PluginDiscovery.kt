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
package com.music.spotui.plugin.host.discovery

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import java.security.MessageDigest
import java.util.Locale

/**
 * Abstraction for querying installed Spotishit plugins without binding to their services.
 */
interface PluginDiscoverySource {
    /** Queries all installed services exporting [PluginContract.ACTION_PLUGIN]. */
    fun discoverInstalled(): List<DiscoveredPlugin>
}

/**
 * Default [PluginDiscoverySource] backed by Android [PackageManager].
 */
class AndroidPluginDiscoverySource(
    context: Context,
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
) : PluginDiscoverySource {

    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager

    override fun discoverInstalled(): List<DiscoveredPlugin> {
        val intent = Intent(PluginContract.ACTION_PLUGIN)
        val resolveInfos = queryPluginServices(intent)
        return resolveInfos.mapNotNull { resolveInfo ->
            val serviceInfo = resolveInfo.serviceInfo ?: return@mapNotNull null
            if (serviceInfo.packageName == RETIRED_CONNECT_PACKAGE) return@mapNotNull null
            parseResolveInfo(serviceInfo)
        }
    }

    internal fun parseResolveInfo(serviceInfo: ServiceInfo): DiscoveredPlugin {
        val metaData = serviceInfo.metaData ?: Bundle.EMPTY
        val packageName = serviceInfo.packageName.orEmpty()
        val packageInfo = getPackageInfoWithSigning(packageName)

        val certDigests = extractSigningDigests(packageInfo)
        val primaryCert = certDigests.activePrimarySha256

        val pluginId = readString(metaData, PluginContract.MetaData.ID)?.trim().orEmpty()
        val displayName = readString(metaData, PluginContract.MetaData.NAME)?.trim().orEmpty()
        val description = readString(metaData, PluginContract.MetaData.DESCRIPTION)?.trim().orEmpty()
        val author = readString(metaData, PluginContract.MetaData.AUTHOR)?.trim().orEmpty()
        val apiVersion = readInt(metaData, PluginContract.MetaData.API_VERSION) ?: 0
        val minHostApiVersion = readInt(metaData, PluginContract.MetaData.MIN_HOST_API_VERSION)
            ?: PluginContract.MIN_SUPPORTED_HOST_API_VERSION
        val capabilitiesRaw = readString(metaData, PluginContract.MetaData.CAPABILITIES)
        val capabilities = PluginContract.Capability.parseTokens(capabilitiesRaw)
        val dangerousModeFlag = readBoolean(metaData, PluginContract.MetaData.DANGEROUS_MODE) ?: false
        val dangerousEntry = readString(metaData, PluginContract.MetaData.DANGEROUS_ENTRY)?.trim()
            ?.takeIf { it.isNotEmpty() }
        val dangerousReason = readString(metaData, PluginContract.MetaData.DANGEROUS_REASON)?.trim()
            ?.takeIf { it.isNotEmpty() }
        val settingsAction = readString(metaData, PluginContract.MetaData.SETTINGS_ACTION)?.trim()
            ?.takeIf { it.isNotEmpty() }
        val authAction = readString(metaData, PluginContract.MetaData.AUTH_ACTION)?.trim()
            ?.takeIf { it.isNotEmpty() }

        val pickerAction = readString(metaData, PluginContract.MetaData.PICKER_ACTION)?.trim()?.takeIf { it.isNotEmpty() }
        val signInRequirement = readString(metaData, PluginContract.MetaData.SIGN_IN)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf {
                it == PluginContract.SignIn.REQUIRED ||
                    it == PluginContract.SignIn.OPTIONAL ||
                    it == PluginContract.SignIn.NONE
            } ?: if (authAction != null) PluginContract.SignIn.OPTIONAL else PluginContract.SignIn.NONE
        val dangerousRequested = dangerousModeFlag ||
            ((capabilities and PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS) != 0)

        val validationErrors = mutableListOf<String>()
        if (!serviceInfo.exported) {
            validationErrors += "Plugin service ${serviceInfo.name} is not exported"
        }
        if (pluginId.isEmpty()) {
            validationErrors += "Missing required metadata ${PluginContract.MetaData.ID}"
        }
        if (displayName.isEmpty()) {
            validationErrors += "Missing required metadata ${PluginContract.MetaData.NAME}"
        }
        if (apiVersion <= 0) {
            validationErrors += "Missing or invalid metadata ${PluginContract.MetaData.API_VERSION}"
        }
        if (capabilitiesRaw.isNullOrBlank() || capabilities == 0) {
            validationErrors += "Missing or empty metadata ${PluginContract.MetaData.CAPABILITIES}"
        }
        if (primaryCert.isEmpty()) {
            validationErrors += "Unable to read signing certificate for $packageName"
        }
        if (dangerousRequested) {
            if (dangerousEntry == null) {
                validationErrors += "Dangerous mode requested without ${PluginContract.MetaData.DANGEROUS_ENTRY}"
            }
            if (dangerousReason == null) {
                validationErrors += "Dangerous mode requested without ${PluginContract.MetaData.DANGEROUS_REASON}"
            }
        }

        val compatibility = compatibilityChecker.check(apiVersion, minHostApiVersion)
        val versionName = packageInfo?.versionName.orEmpty()
        val versionCode = if (packageInfo != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
        } else {
            0L
        }

        return DiscoveredPlugin(
            pluginId = pluginId.ifEmpty { "$packageName:${serviceInfo.name}" },
            packageName = packageName,
            serviceClassName = serviceInfo.name.orEmpty(),
            displayName = displayName.ifEmpty { packageName },
            description = description,
            author = author,
            versionName = versionName,
            versionCode = versionCode,
            apiVersion = apiVersion,
            minHostApiVersion = minHostApiVersion,
            capabilities = capabilities,
            dangerousModeRequested = dangerousRequested,
            dangerousEntryClass = dangerousEntry,
            dangerousReason = dangerousReason,
            settingsActivityAction = settingsAction,
            authActivityAction = authAction,
            signingCertSha256 = primaryCert,
            signingCertDigests = certDigests.allDigests,
            compatibility = compatibility,
            validationErrors = validationErrors,
            defaultPriority = readInt(metaData, PluginContract.MetaData.DEFAULT_PRIORITY) ?: 100,
            supportsWifi = readBoolean(metaData, PluginContract.MetaData.SUPPORTS_WIFI) ?: true,
            supportsCellular = readBoolean(metaData, PluginContract.MetaData.SUPPORTS_CELLULAR) ?: true,
            supportedQualities = readString(metaData, PluginContract.MetaData.SUPPORTED_QUALITIES)
                .orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() },
            pickerActivityAction = pickerAction,
            uid = serviceInfo.applicationInfo?.uid,
            signInRequirement = signInRequirement,
        )
    }

    private fun queryPluginServices(intent: Intent): List<ResolveInfo> {
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(
                intent,
                PackageManager.ResolveInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, flags)
        }
    }

    private fun getPackageInfoWithSigning(packageName: String): PackageInfo? {
        if (packageName.isBlank()) return null
        return try {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(flags.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, flags)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private data class SigningDigestSet(
        val activePrimarySha256: String,
        val allDigests: Set<String>,
    )

    private fun extractSigningDigests(packageInfo: PackageInfo?): SigningDigestSet {
        if (packageInfo == null) return SigningDigestSet("", emptySet())
        val signingInfo = packageInfo.signingInfo
        if (signingInfo != null) {
            val active = signingInfo.apkContentsSigners.orEmpty().map { sha256Hex(it.toByteArray()) }
            val history = signingInfo.signingCertificateHistory.orEmpty().map { sha256Hex(it.toByteArray()) }
            val all = (active + history).toSet()
            val primary = when {
                active.size == 1 -> active.first()
                active.size > 1 -> active.sorted().joinToString("+")
                history.isNotEmpty() -> history.first()
                else -> ""
            }
            return SigningDigestSet(primary, all)
        }

        @Suppress("DEPRECATION")
        val legacy = packageInfo.signatures.orEmpty().map { sha256Hex(it.toByteArray()) }
        val primary = when {
            legacy.size == 1 -> legacy.first()
            legacy.size > 1 -> legacy.sorted().joinToString("+")
            else -> ""
        }
        return SigningDigestSet(primary, legacy.toSet())
    }

    @Suppress("DEPRECATION")
    private fun readString(bundle: Bundle, key: String): String? {
        if (!bundle.containsKey(key)) return null
        return bundle.getString(key) ?: bundle.get(key)?.toString()
    }

    @Suppress("DEPRECATION")
    private fun readInt(bundle: Bundle, key: String): Int? {
        if (!bundle.containsKey(key)) return null
        return when (val raw = bundle.get(key)) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun readBoolean(bundle: Bundle, key: String): Boolean? {
        if (!bundle.containsKey(key)) return null
        return when (val raw = bundle.get(key)) {
            is Boolean -> raw
            is String -> raw.trim().lowercase(Locale.ROOT).let {
                when (it) {
                    "true" -> true
                    "false" -> false
                    else -> null
                }
            }
            else -> null
        }
    }

    companion object {
        private const val RETIRED_CONNECT_PACKAGE = "com.music.spotui.plugin.connect"

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xff
                if (v < 0x10) sb.append('0')
                sb.append(v.toString(16))
            }
            return sb.toString().lowercase(Locale.ROOT)
        }
    }
}
