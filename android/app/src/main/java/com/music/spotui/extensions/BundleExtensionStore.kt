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

import com.music.spotui.plugin.host.registry.ProviderDefaults.RETIRED_OCTAVE_ID
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.BuildConfig
import com.music.spotui.orpheon.OrpheonPackage
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleInspectionResult
import com.music.spotui.plugin.host.bundle.BundleInstallResult
import com.music.spotui.plugin.host.bundle.BundleInstaller
import com.music.spotui.plugin.host.bundle.BundleRepository
import com.music.spotui.plugin.host.bundle.BundleVerificationResult
import com.music.spotui.plugin.host.bundle.BundleVerifier
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.ExtensionCatalogClient
import com.music.spotui.plugin.host.bundle.ExternalBundleDecision
import com.music.spotui.plugin.host.bundle.ExternalBundleVerifier
import com.music.spotui.plugin.host.bundle.ExternalLinkDecision
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugin.host.bundle.PublisherKind
import com.music.spotui.plugin.host.bundle.ResolvedPublisherKind
import com.music.spotui.plugin.host.bundle.TrustedExtensionKeys
import com.music.spotui.plugin.host.bundle.VerifiedCatalog
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugins.SpotishitPlugins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Production [ExtensionStore] backed by [PluginHost], [BundleRepository], [BundleInstaller],
 * and [ExtensionCatalogClient].
 *
 * Merges three sources into [state]:
 * 1. The extension catalog (discoverable sandboxed bundles, verified via `extensions.json.sig`
 *    and cached with its signature for offline re-verification).
 * 2. Installed sandboxed `.sxt` bundles running in isolated `:extN` slots.
 * 3. Separately installed APK and Dangerous Mode plugins (shown under Advanced).
 */
class BundleExtensionStore(
    context: Context,
    private val hostProvider: () -> PluginHost? = { SpotishitPlugins.host },
    private val trustedKeysProvider: () -> Set<String> = { TrustedExtensionKeys.OFFICIAL_KEYS },
    private val trustedCatalogKeysProvider: () -> Set<String> = { TrustedExtensionKeys.CATALOG_KEYS },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val catalogFetcher: (String, Set<String>) -> VerifiedCatalog = { url, keys ->
        ExtensionCatalogClient.fetchAndVerifyHttps(url = url, catalogKeys = keys)
    },
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
) : ExtensionStore {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val refreshMutex = Mutex()
    private val cacheFile = File(appContext.filesDir, CATALOG_CACHE_FILE)
    private val cacheSigFile = File(appContext.filesDir, CATALOG_CACHE_SIG_FILE)

    private val _state = MutableStateFlow(
        ExtensionsState(
            discover = PREVIEW_CATALOG,
            autoUpdate = prefs.getBoolean(KEY_AUTO_UPDATE, true),
            developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
            allowHostAccounts = prefs.getBoolean(KEY_ALLOW_HOST_ACCOUNTS, false),
        ),
    )
    override val state: StateFlow<ExtensionsState> = _state.asStateFlow()

    private val _externalInstallState = MutableStateFlow<ExternalInstallState?>(null)
    override val externalInstallState: StateFlow<ExternalInstallState?> = _externalInstallState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)

    /** Plain-language error message from the most recent failed install or update, if any. */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var currentCatalog: CatalogIndex? = null

    @Volatile
    private var catalogStatus: CatalogStatus = CatalogStatus.Idle

    @Volatile
    private var pendingExternalAction: ExternalPendingAction? = null

    @Volatile
    private var pendingCleanupFiles: List<File> = emptyList()

    private val inFlightPhases = ConcurrentHashMap<String, ExtensionPhase>()
    private val brokenMessages = ConcurrentHashMap<String, String>()
    private val revokedMessages = ConcurrentHashMap<String, String>()

    init {
        ExtensionSignInActivity.onAuthUpdated = { _ ->
            publishNow()
        }
        val host = hostProvider()
        // The cached catalog is read and its signature checked off the main thread: the store is
        // created while the first screen is composed, and the check takes seconds on slow phones.
        // Holding the refresh lock makes a catalog refresh wait for this load.
        scope.launch {
            refreshMutex.withLock {
                loadCachedCatalogIfPresent()
                if (host != null) {
                    reconcileRevocations(host, currentCatalog)
                    val youtube = host.bundleRepository.findInstalled(BundledExtensions.YOUTUBE.id)
                    if (youtube?.activeVersion in BundledExtensions.previousYouTubeVersions &&
                        youtube?.publisherKind == KIND_TOKEN_OFFICIAL &&
                        prefs.getBoolean(KEY_AUTO_UPDATE, true) &&
                        !isBundleCurrentlyRevoked(host, BundledExtensions.YOUTUBE.id)
                    ) {
                        preferredBundledExtension(BundledExtensions.YOUTUBE.id, currentCatalog)?.let {
                            installBundledExtension(host, it, isUpdate = true)
                        }
                    }
                }
            }
            publishNow()
        }
        if (host != null) {
            scope.launch {
                combine(
                    host.catalog.plugins,
                    host.trustStore.records,
                    host.bindingManager.latestStatuses,
                    OrpheonRuntime.revision,
                ) { plugins, _, statuses, _ ->
                    plugins to statuses
                }.conflate().collect { (plugins, statuses) ->
                    publish(host, plugins, statuses)
                    // Binding statuses change on every extension lookup. Each rebuild reads the
                    // installed bundles from disk, so bursts are merged: while nothing observes
                    // the list (the Extensions screen is closed) it is rebuilt at most every few
                    // seconds, otherwise a few times per second.
                    kotlinx.coroutines.delay(
                        if (_state.subscriptionCount.value > 0) PUBLISH_INTERVAL_VISIBLE_MS else PUBLISH_INTERVAL_HIDDEN_MS,
                    )
                }
            }
        } else {
            publishNow()
        }
    }

    override suspend fun refreshCatalog(force: Boolean) {
        refreshMutex.withLock {
            val localFile = findLocalOverrideIndex()
            val now = clockMs()
            val lastFetch = prefs.getLong(KEY_LAST_FETCH_MS, 0L)
            if (!force && localFile == null && currentCatalog != null && (now - lastFetch) < CATALOG_TTL_MS) {
                publishNow()
                return
            }

            // Stale-while-revalidate: keep publishing any cached catalog entries while refreshing.
            catalogStatus = CatalogStatus.Loading
            publishNow()

            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (localFile != null) {
                        loadAndVerifyLocalOverride(localFile)
                    } else {
                        val url = prefs.getString(KEY_INDEX_URL, null)?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: ExtensionCatalogClient.DEFAULT_INDEX_URL
                        val verified = catalogFetcher(url, catalogKeysNow())
                        runCatching {
                            cacheFile.writeBytes(verified.rawBytes)
                            cacheSigFile.writeText(verified.signatureBase64, StandardCharsets.UTF_8)
                            // The fetcher verified this signature; remember it for the next start.
                            prefs.edit().putString(
                                KEY_VERIFIED_CATALOG_DIGEST,
                                verifiedDigest(verified.rawBytes, verified.signatureBase64.trim(), catalogKeysNow()),
                            ).apply()
                        }
                        prefs.edit().putLong(KEY_LAST_FETCH_MS, clockMs()).apply()
                        verified.index
                    }
                }
            }

            result.fold(
                onSuccess = { index ->
                    currentCatalog = index
                    catalogStatus = CatalogStatus.Idle
                    hostProvider()?.let { reconcileRevocations(it, index) }
                    publishNow()
                    maybeRunAutoUpdate(index)
                },
                onFailure = { error ->
                    Log.w(TAG, "Failed to fetch extension catalog: ${error.message}")
                    if (currentCatalog == null) {
                        loadCachedCatalogIfPresent()
                    }
                    hostProvider()?.let { reconcileRevocations(it, currentCatalog) }
                    catalogStatus = CatalogStatus.Offline(
                        error.message?.takeIf { it.isNotBlank() } ?: "Couldn't load the list.",
                    )
                    publishNow()
                },
            )
        }
    }

    override suspend fun install(id: String) {
        performInstallOrUpdate(id = id, isUpdate = false)
    }

    override suspend fun update(id: String) {
        performInstallOrUpdate(id = id, isUpdate = true)
    }

    private suspend fun performInstallOrUpdate(id: String, isUpdate: Boolean): Boolean {
        if (id == RETIRED_OCTAVE_ID) return false
        val host = hostProvider() ?: return false
        val catalog = currentCatalog ?: run {
            refreshCatalog(force = true)
            currentCatalog
        }
        val entry = catalog?.extensions?.firstOrNull { it.id == id }
        val bundled = preferredBundledExtension(id, catalog)
        if (bundled != null) {
            val installedVersion = host.bundleRepository.findInstalled(id)?.activeVersion
            if (id == BundledExtensions.YOUTUBE.id && installedVersion != null &&
                installedVersion !in BundledExtensions.previousYouTubeVersions
            ) return true
            return installBundledExtension(host, bundled, isUpdate)
        }
        if (catalog == null || entry == null || !entry.isAvailable) {
            if (catalog == null || entry == null) {
                reportFailure(id, "Extension was not found in the catalog.")
            } else {
                reportFailure(id, "This extension is not available yet.")
            }
            return false
        }
        if (catalog.isBundleRevoked(entry.signerKey, entry.sha256)) {
            reportFailure(id, "This extension version was revoked.")
            return false
        }
        if (!catalog.isEntryValid(entry, effectiveOfficialKeys(catalog.sourceBaseDir))) {
            reportFailure(id, "This extension isn't from obeliskbots.us")
            return false
        }

        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX) || entry.bundleUrl.endsWith(".zip", ignoreCase = true)) {
            inFlightPhases[id] = if (isUpdate) ExtensionPhase.Updating(null) else ExtensionPhase.Installing(null)
            brokenMessages.remove(id)
            publishNow()
            val orpheonOutcome = withContext(Dispatchers.IO) {
                runCatching {
                    val tempZip = File(appContext.cacheDir, "orpheon-catalog-${UUID.randomUUID()}.zip")
                    try {
                        val client = okhttp3.OkHttpClient.Builder().followRedirects(true).build()
                        val req = okhttp3.Request.Builder()
                            .url(entry.bundleUrl)
                            .header("User-Agent", "Spotishit/${BuildConfig.VERSION_NAME}")
                            .build()
                        client.newCall(req).execute().use { resp ->
                            require(resp.isSuccessful) { "Download failed (HTTP ${resp.code})" }
                            val body = resp.body ?: error("Empty download body")
                            tempZip.outputStream().use { out -> body.byteStream().copyTo(out) }
                        }
                        val expectedSha = entry.sha256.trim().lowercase(Locale.ROOT)
                        if (expectedSha.isNotEmpty()) {
                            val digest = java.security.MessageDigest.getInstance("SHA-256")
                            tempZip.inputStream().use { input ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    digest.update(buf, 0, n)
                                }
                            }
                            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                            require(actualSha == expectedSha) { "Downloaded package checksum mismatch." }
                        }
                        OrpheonRuntime.install(tempZip).getOrThrow()
                    } finally {
                        tempZip.delete()
                    }
                }
            }
            inFlightPhases.remove(id)
            return orpheonOutcome.fold(
                onSuccess = {
                    _lastError.value = null
                    publishNow()
                    true
                },
                onFailure = { error ->
                    reportFailure(id, error.message ?: "Couldn't install extension.")
                    false
                },
            )
        }

        val resolvedPublisher = catalog.publisherFor(entry)
        val pubId = resolvedPublisher?.id ?: entry.publisherId
        val pubName = resolvedPublisher?.name ?: CatalogIndex.OFFICIAL_PUBLISHER_NAME
        val pubKindToken = when (resolvedPublisher?.kind) {
            PublisherKind.COMMUNITY -> KIND_TOKEN_COMMUNITY
            PublisherKind.OFFICIAL, null -> KIND_TOKEN_OFFICIAL
        }

        val previousEnabled = host.catalog.findById(id)?.let { host.trustStore.isPluginEnabled(it) } ?: true
        inFlightPhases[id] = if (isUpdate) ExtensionPhase.Updating(null) else ExtensionPhase.Installing(null)
        brokenMessages.remove(id)
        revokedMessages.remove(id)
        publishNow()

        if (isUpdate) {
            host.bindingManager.unbind(id)
        }

        val allowedKeys = allowedKeysForEntry(catalog, entry)
        val installer = BundleInstaller(
            repository = host.bundleRepository,
            verifier = BundleVerifier(
                trustedSignerKeys = allowedKeys,
                compatibilityChecker = host.compatibilityChecker,
            ),
        )

        val outcome = withContext(Dispatchers.IO) {
            installer.install(
                entry = entry,
                localBaseDir = catalog.sourceBaseDir,
                publisherId = pubId,
                publisherName = pubName,
                publisherKind = pubKindToken,
            ) { progress ->
                inFlightPhases[id] = if (isUpdate) {
                    ExtensionPhase.Updating(progress)
                } else {
                    ExtensionPhase.Installing(progress)
                }
                publishNow()
            }
        }

        inFlightPhases.remove(id)

        return when (outcome) {
            is BundleInstallResult.Success -> {
                onBundleInstalledSuccess(host, outcome.bundle, enabled = if (isUpdate) previousEnabled else true)
                true
            }
            is BundleInstallResult.Failure -> {
                Log.w(TAG, "Refused bundle $id (${outcome.reasonCode}): ${outcome.plainMessage}")
                reportFailure(id, outcome.plainMessage)
                false
            }
        }
    }

    private fun preferredBundledExtension(id: String, catalog: CatalogIndex?): BundledExtensions.Spec? {
        val entry = catalog?.extensions?.firstOrNull { it.id == id && it.isAvailable }
        val bundled = BundledExtensions.findAvailable(appContext, id) ?: return null
        if (catalog?.isBundleRevoked("bundled:${bundled.sha256}", bundled.sha256) == true) return null
        return bundled.takeIf {
            entry == null || (id == BundledExtensions.YOUTUBE.id &&
                entry.version in BundledExtensions.previousYouTubeVersions)
        }
    }

    private suspend fun installBundledExtension(
        host: PluginHost,
        spec: BundledExtensions.Spec,
        isUpdate: Boolean,
    ): Boolean {
        val id = spec.id
        val previousEnabled = host.catalog.findById(id)?.let { host.trustStore.isPluginEnabled(it) } ?: true
        inFlightPhases[id] = if (isUpdate) ExtensionPhase.Updating(null) else ExtensionPhase.Installing(null)
        brokenMessages.remove(id)
        revokedMessages.remove(id)
        publishNow()

        if (isUpdate) {
            host.bindingManager.unbind(id)
        }

        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val (tempFile, verified) = BundledExtensions.stageAndVerify(
                    context = appContext,
                    spec = spec,
                    compatibilityChecker = host.compatibilityChecker,
                )
                try {
                    host.bundleRepository.installVerified(
                        bundleFile = tempFile,
                        verified = verified,
                        publisherId = "obeliskbots",
                        publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
                        publisherKind = KIND_TOKEN_OFFICIAL,
                    )
                } finally {
                    tempFile.delete()
                }
            }
        }

        inFlightPhases.remove(id)

        return outcome.fold(
            onSuccess = { bundle ->
                onBundleInstalledSuccess(host, bundle, enabled = if (isUpdate) previousEnabled else true)
                true
            },
            onFailure = { error ->
                Log.w(TAG, "Refused bundled extension $id: ${error.message}")
                reportFailure(id, error.message ?: "Couldn't install extension.")
                false
            },
        )
    }

    private suspend fun onBundleInstalledSuccess(
        host: PluginHost,
        installed: InstalledBundle,
        enabled: Boolean,
    ) {
        val id = installed.manifest.id
        _lastError.value = null
        brokenMessages.remove(id)
        revokedMessages.remove(id)
        host.trustStore.approvePlugin(
            packageName = installed.packageName,
            signingCertSha256 = installed.signerKeyHex,
            approvedCapabilities = installed.manifest.capabilitiesMask(),
            enabled = enabled,
        )
        host.bindingManager.clearStatus(id)
        withContext(Dispatchers.IO) { host.refreshDiscoveryAndReconcile() }
        Log.i(TAG, "Installed sandboxed extension $id v${installed.activeVersion}")
        publishNow()
        val discovered = host.catalog.findById(id)
        if (discovered != null && host.trustStore.isPluginEnabled(discovered)) {
            scope.launch {
                val warm = host.bindingManager.execute<PluginStatus>(
                    plugin = discovered,
                    operationName = "warm_start",
                    timeoutMs = 10_000L,
                ) { session ->
                    val status = session.root.status ?: session.initialStatus
                    host.bindingManager.recordStatus(id, status)
                    com.music.spotui.plugin.host.PluginHostResult.Success(status)
                }
                if (warm is com.music.spotui.plugin.host.PluginHostResult.Failure) {
                    Log.w(TAG, "Warm start failed for $id: $warm")
                }
                publishNow()
            }
        }
    }

    override suspend fun uninstall(id: String) {
        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            OrpheonRuntime.remove(id)
            publishNow()
            return
        }
        val host = hostProvider() ?: return
        val bundle = host.bundleRepository.findInstalled(id)
        if (bundle != null) {
            host.bindingManager.unbind(id)
            host.bindingManager.clearStatus(id)
            host.trustStore.revokeApproval(bundle.packageName)
            withContext(Dispatchers.IO) {
                host.bundleRepository.uninstall(id)
                host.refreshDiscoveryAndReconcile()
            }
            brokenMessages.remove(id)
            revokedMessages.remove(id)
            inFlightPhases.remove(id)
            Log.i(TAG, "Uninstalled sandboxed extension $id")
            publishNow()
            return
        }
        val plugin = host.catalog.findById(id) ?: return
        host.bindingManager.unbind(id)
        host.trustStore.setEnabled(plugin.packageName, false)
        publishNow()
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            OrpheonRuntime.setEnabled(id, enabled)
            publishNow()
            return
        }
        val host = hostProvider() ?: return
        val plugin = host.catalog.findById(id) ?: return
        if (enabled && isBundleCurrentlyRevoked(host, id)) {
            revokedMessages[id] = REVOKED_STATUS_MESSAGE
            host.trustStore.setEnabled(plugin.packageName, false)
            host.bindingManager.unbind(id)
            publishNow()
            return
        }
        val approval = host.trustStore.approvalStateFor(plugin)
        if (approval == PluginApprovalState.APPROVED_ENABLED ||
            approval == PluginApprovalState.APPROVED_DISABLED
        ) {
            host.trustStore.setEnabled(plugin.packageName, enabled)
            if (!enabled) {
                host.bindingManager.unbind(id)
            }
            publishNow()
        }
    }

    override suspend fun setAutoUpdate(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
        publishNow()
    }

    override suspend fun setDeveloperMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEVELOPER_MODE, enabled).apply()
        publishNow()
    }

    override suspend fun setAllowHostAccounts(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_HOST_ACCOUNTS, enabled).apply()
        publishNow()
    }

    override suspend fun openExternalExtensionLink(id: String) {
        cleanupExternalTempFiles()
        pendingExternalAction = null
        val cleanId = id.trim()
        if (cleanId.isEmpty() || cleanId == RETIRED_OCTAVE_ID) {
            _externalInstallState.value = ExternalInstallState.Refused(
                name = null,
                reason = "This extension link is invalid.",
            )
            return
        }
        _externalInstallState.value = ExternalInstallState.Loading

        if (currentCatalog == null || currentCatalog?.extensions?.none { it.id == cleanId } == true) {
            refreshCatalog(force = true)
        }
        val catalog = currentCatalog
        when (val decision = ExternalBundleVerifier.verifyCatalogLink(
            extensionId = cleanId,
            catalog = catalog,
            officialKeys = effectiveOfficialKeys(catalog?.sourceBaseDir),
        )) {
            is ExternalLinkDecision.Refused -> {
                _externalInstallState.value = ExternalInstallState.Refused(
                    name = decision.name,
                    reason = decision.reason,
                    iconUrl = decision.catalogEntry?.iconUrl,
                    brandColor = decision.catalogEntry?.brandColor,
                )
            }
            is ExternalLinkDecision.Allowed -> {
                val entry = decision.entry
                val publisherKind = when (decision.publisherKind) {
                    ResolvedPublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
                    ResolvedPublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
                    ResolvedPublisherKind.UNVERIFIED -> ExtensionPublisherKind.Unverified
                }
                val existing = hostProvider()?.bundleRepository?.findInstalled(entry.id)
                val preview = ExternalInstallPreview(
                    id = entry.id,
                    name = entry.name,
                    tagline = entry.tagline,
                    description = entry.description.ifBlank { entry.tagline },
                    iconUrl = entry.iconUrl,
                    brandColor = entry.brandColor,
                    version = entry.version,
                    installedVersion = existing?.activeVersion,
                    sizeBytes = entry.sizeBytes.takeIf { it > 0L },
                    features = featuresForTokens(entry.features),
                    sites = entry.sites,
                    publisherName = decision.publisherName,
                    publisherKind = publisherKind,
                    hostAccounts = entry.hostAccounts,
                    origin = entry.origin,
                )
                pendingExternalAction = ExternalPendingAction.CatalogEntryInstall(entry = entry)
                _externalInstallState.value = ExternalInstallState.Ready(preview)
            }
        }
    }

    override suspend fun openExternalBundleFile(
        file: File,
        displayName: String?,
        deleteFileOnDismiss: Boolean,
    ) {
        cleanupExternalTempFiles()
        pendingExternalAction = null
        val tempTracked = mutableListOf<File>()
        if (deleteFileOnDismiss) tempTracked += file
        pendingCleanupFiles = tempTracked
        _externalInstallState.value = ExternalInstallState.Loading

        if (currentCatalog == null) {
            refreshCatalog(force = false)
        }

        val state = withContext(Dispatchers.IO) {
            evaluateExternalBundleFile(
                file = file,
                displayName = displayName,
                tempTracked = tempTracked,
            )
        }
        pendingCleanupFiles = tempTracked.toList()
        _externalInstallState.value = state
    }

    private fun evaluateExternalBundleFile(
        file: File,
        displayName: String?,
        tempTracked: MutableList<File>,
    ): ExternalInstallState {
        val catalog = currentCatalog
        val compatChecker = hostProvider()?.compatibilityChecker ?: ApiCompatibilityChecker()
        val decision = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = file,
            displayName = displayName,
            catalog = catalog,
            officialKeys = effectiveOfficialKeys(catalog?.sourceBaseDir),
            developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
            compatibilityChecker = compatChecker,
        )

        fun writePreviewIcon(iconBytes: ByteArray?, catalogIconUrl: String?): String? {
            if (!catalogIconUrl.isNullOrBlank()) return catalogIconUrl
            if (iconBytes == null) return null
            val iconDir = File(appContext.cacheDir, EXTERNAL_CACHE_DIR).apply { mkdirs() }
            val iconFile = File(iconDir, "icon-${UUID.randomUUID()}.png")
            return runCatching {
                iconFile.writeBytes(iconBytes)
                tempTracked += iconFile
                iconFile.toURI().toString()
            }.getOrNull()
        }

        return when (decision) {
            is ExternalBundleDecision.Refused -> {
                ExternalInstallState.Refused(
                    name = decision.name,
                    reason = decision.reason,
                    iconUrl = writePreviewIcon(decision.iconBytes, decision.catalogEntry?.iconUrl),
                    brandColor = decision.catalogEntry?.brandColor,
                )
            }
            is ExternalBundleDecision.Allowed -> {
                val manifest = decision.inspection.manifest
                if (manifest.id == RETIRED_OCTAVE_ID) {
                    return ExternalInstallState.Refused(name = null, reason = "This extension is unavailable.")
                }
                val catalogEntry = decision.catalogEntry
                val iconUrl = writePreviewIcon(decision.inspection.iconBytes, catalogEntry?.iconUrl)
                val publisherKind = when (decision.publisherKind) {
                    ResolvedPublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
                    ResolvedPublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
                    ResolvedPublisherKind.UNVERIFIED -> ExtensionPublisherKind.Unverified
                }
                val existing = hostProvider()?.bundleRepository?.findInstalled(manifest.id)
                val preview = ExternalInstallPreview(
                    id = manifest.id,
                    name = manifest.name,
                    tagline = manifest.tagline.ifBlank { catalogEntry?.tagline.orEmpty() },
                    description = manifest.description.ifBlank { manifest.tagline },
                    iconUrl = iconUrl,
                    brandColor = catalogEntry?.brandColor,
                    version = manifest.version,
                    installedVersion = existing?.activeVersion,
                    sizeBytes = decision.inspection.sizeBytes,
                    features = featuresForMask(manifest.capabilitiesMask()),
                    sites = manifest.sites,
                    publisherName = decision.publisherName,
                    publisherKind = publisherKind,
                    hostAccounts = manifest.hostAccounts,
                    origin = catalogEntry?.origin ?: manifest.origin,
                )
                pendingExternalAction = ExternalPendingAction.LocalBundleInstall(
                    bundleFile = file,
                    verified = decision.verified,
                    publisherId = decision.publisherId,
                    publisherName = decision.publisherName,
                    publisherKind = publisherKind,
                    preview = preview,
                )
                ExternalInstallState.Ready(preview)
            }
        }
    }

    override fun reportExternalInstallFailure(name: String?, reason: String) {
        cleanupExternalTempFiles()
        pendingExternalAction = null
        _externalInstallState.value = ExternalInstallState.Refused(
            name = name,
            reason = reason.ifBlank { "Extension file could not be read." },
        )
    }

    override suspend fun confirmExternalInstall() {
        val action = pendingExternalAction ?: return
        val host = hostProvider()
        if (host == null) {
            _externalInstallState.value = ExternalInstallState.Refused(
                name = null,
                reason = "Extension runtime is not ready.",
            )
            return
        }

        when (action) {
            is ExternalPendingAction.CatalogEntryInstall -> {
                val readyState = _externalInstallState.value as? ExternalInstallState.Ready ?: return
                val preview = readyState.preview
                _externalInstallState.value = ExternalInstallState.Installing(preview, null)
                val isUpdate = preview.installedVersion != null
                val ok = performInstallOrUpdate(action.entry.id, isUpdate = isUpdate)
                if (ok) {
                    pendingExternalAction = null
                    cleanupExternalTempFiles()
                    _externalInstallState.value = ExternalInstallState.Installed(preview)
                } else {
                    _externalInstallState.value = ExternalInstallState.Refused(
                        name = preview.name,
                        reason = _lastError.value ?: "Couldn't install extension.",
                        iconUrl = preview.iconUrl,
                        brandColor = preview.brandColor,
                    )
                }
            }
            is ExternalPendingAction.LocalBundleInstall -> {
                val preview = action.preview
                if (action.publisherKind == ExtensionPublisherKind.Unverified &&
                    !prefs.getBoolean(KEY_DEVELOPER_MODE, false)
                ) {
                    _externalInstallState.value = ExternalInstallState.Refused(
                        name = preview.name,
                        reason = REFUSED_UNTRUSTED_MESSAGE,
                        iconUrl = preview.iconUrl,
                        brandColor = preview.brandColor,
                    )
                    return
                }
                _externalInstallState.value = ExternalInstallState.Installing(preview, null)
                val previousEnabled = host.catalog.findById(preview.id)
                    ?.let { host.trustStore.isPluginEnabled(it) } ?: true
                val isUpdate = preview.installedVersion != null
                if (isUpdate) {
                    host.bindingManager.unbind(preview.id)
                }
                val kindToken = when (action.publisherKind) {
                    ExtensionPublisherKind.Official -> KIND_TOKEN_OFFICIAL
                    ExtensionPublisherKind.Community -> KIND_TOKEN_COMMUNITY
                    ExtensionPublisherKind.Unverified -> KIND_TOKEN_UNVERIFIED
                }
                val installed = withContext(Dispatchers.IO) {
                    runCatching {
                        host.bundleRepository.installVerified(
                            bundleFile = action.bundleFile,
                            verified = action.verified,
                            publisherId = action.publisherId,
                            publisherName = action.publisherName,
                            publisherKind = kindToken,
                        )
                    }
                }
                installed.fold(
                    onSuccess = { bundle ->
                        onBundleInstalledSuccess(host, bundle, enabled = if (isUpdate) previousEnabled else true)
                        pendingExternalAction = null
                        cleanupExternalTempFiles()
                        _externalInstallState.value = ExternalInstallState.Installed(preview)
                    },
                    onFailure = { err ->
                        _externalInstallState.value = ExternalInstallState.Refused(
                            name = preview.name,
                            reason = err.message ?: "Couldn't install extension.",
                            iconUrl = preview.iconUrl,
                            brandColor = preview.brandColor,
                        )
                    },
                )
            }
        }
    }

    override fun dismissExternalInstall() {
        pendingExternalAction = null
        _externalInstallState.value = null
        cleanupExternalTempFiles()
    }

    private fun cleanupExternalTempFiles() {
        val toDelete = pendingCleanupFiles
        pendingCleanupFiles = emptyList()
        for (f in toDelete) {
            runCatching { if (f.exists()) f.delete() }
        }
    }

    override fun startSignIn(id: String): Boolean {
        val host = hostProvider() ?: return false
        val plugin = host.catalog.findById(id)
        if (plugin != null && plugin.isSandboxedBundle) {
            val catalogEntry = currentCatalog?.extensions?.firstOrNull { it.id == id }
            val url = plugin.signInUrl ?: catalogEntry?.signInUrl ?: return false
            val donePrefix = plugin.signInDoneUrlPrefix ?: catalogEntry?.signInDoneUrlPrefix
            val intent = ExtensionSignInActivity.createIntent(
                context = appContext,
                extensionId = id,
                extensionName = plugin.displayName,
                signInUrl = url,
                doneUrlPrefix = donePrefix,
            )
            return runCatching {
                appContext.startActivity(intent)
                true
            }.getOrDefault(false)
        }
        val action = plugin?.authActivityAction ?: return false
        return try {
            val intent = Intent(action).setPackage(plugin.packageName)
            if (appContext !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    override suspend fun signOut(id: String) {
        val host = hostProvider() ?: return
        host.bundleRepository.findInstalled(id) ?: return
        withContext(Dispatchers.IO) {
            val storage = host.bundleRepository.storageBrokerFor(id)
            storage.remove(ExtensionStorage.KEY_AUTH_COOKIES)
            storage.remove(ExtensionStorage.KEY_AUTH_ACCOUNT_NAME)
            storage.remove("yt_cookie")
            storage.remove("yt_visitor_data")
            storage.remove("yt_data_sync_id")
            storage.remove("yt_account_label")
            storage.reloadFromDisk()
        }
        host.bindingManager.recordStatus(
            id,
            PluginStatus(
                ready = true,
                authenticated = false,
            ),
        )
        host.bindingManager.notifyHostAuthenticationChanged(id, 0L, signedOut = true)
        publishNow()
    }

    private fun maybeRunAutoUpdate(index: CatalogIndex) {
        val host = hostProvider() ?: return
        if (!prefs.getBoolean(KEY_AUTO_UPDATE, true)) return
        val now = clockMs()
        val lastRun = prefs.getLong(KEY_LAST_AUTO_UPDATE_MS, 0L)
        if (now - lastRun < AUTO_UPDATE_INTERVAL_MS) return
        if (!isUnmeteredNetwork()) return
        val officialKeys = effectiveOfficialKeys(index.sourceBaseDir)
        val updatable = host.bundleRepository.listInstalled().filter { installed ->
            val entry = index.extensions.firstOrNull { it.id == installed.manifest.id }
            if (entry?.id == BundledExtensions.YOUTUBE.id &&
                entry.version in BundledExtensions.previousYouTubeVersions &&
                installed.activeVersion !in BundledExtensions.previousYouTubeVersions
            ) return@filter false
            val targetVersion = preferredBundledExtension(installed.manifest.id, index)?.version ?: entry?.version
            entry != null && entry.isAvailable && !targetVersion.isNullOrBlank() &&
                targetVersion != installed.activeVersion &&
                index.isEntryValid(entry, officialKeys)
        }
        prefs.edit().putLong(KEY_LAST_AUTO_UPDATE_MS, now).apply()
        if (updatable.isEmpty()) return
        scope.launch {
            for (bundle in updatable) {
                update(bundle.manifest.id)
            }
        }
    }

    private fun isUnmeteredNetwork(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return !cm.isActiveNetworkMetered
    }

    private fun reportFailure(id: String, plainMessage: String) {
        _lastError.value = plainMessage
        if (hostProvider()?.bundleRepository?.findInstalled(id) != null) {
            brokenMessages[id] = plainMessage
        }
        publishNow()
        mainHandler.post {
            runCatching {
                Toast.makeText(appContext, plainMessage, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun findLocalOverrideIndex(): File? {
        val internal = File(appContext.filesDir, LOCAL_INDEX_FILE)
        if (internal.isFile) return internal
        val external = appContext.getExternalFilesDir(null)?.let { File(it, LOCAL_INDEX_FILE) }
        if (external != null && external.isFile) return external
        return null
    }

    private fun loadAndVerifyLocalOverride(localFile: File): CatalogIndex {
        val bytes = localFile.readBytes()
        val baseDir = localFile.parentFile
        val sigFile = File(baseDir, "${localFile.name}.sig")
        val keyFile = File(baseDir, LOCAL_CATALOG_KEY_FILE)
        if (sigFile.isFile || keyFile.isFile) {
            if (!sigFile.isFile) {
                throw IOException("Local catalog signature missing.")
            }
            val sigText = sigFile.readText(StandardCharsets.UTF_8).trim()
            val keys = effectiveCatalogKeys(baseDir)
            if (!ExtensionCatalogClient.verifyCatalogSignature(bytes, sigText, keys)) {
                throw IOException("Local catalog signature verification failed.")
            }
        }
        return ExtensionCatalogClient.parseIndex(
            String(bytes, StandardCharsets.UTF_8),
            sourceBaseDir = baseDir,
        )
    }

    /**
     * Catalog keys trusted in this run. The development key joins the pinned catalog key only in a
     * debug build or while Developer mode is switched on.
     */
    private fun catalogKeysNow(): Set<String> =
        trustedCatalogKeysProvider() +
            TrustedExtensionKeys.catalogKeys(
                developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
                debugBuild = BuildConfig.DEBUG,
            )

    /**
     * Official bundle keys trusted in this run. The development key joins the pinned Official key
     * only in a debug build or while Developer mode is switched on.
     */
    private fun officialKeysNow(): Set<String> =
        trustedKeysProvider() +
            TrustedExtensionKeys.officialKeys(
                developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
                debugBuild = BuildConfig.DEBUG,
            )

    private fun effectiveCatalogKeys(localBaseDir: File?): Set<String> {
        val base = catalogKeysNow().map { it.trim().lowercase(Locale.ROOT) }.toMutableSet()
        if (localBaseDir != null) {
            val extra = File(localBaseDir, LOCAL_CATALOG_KEY_FILE)
            if (extra.isFile) {
                runCatching {
                    extra.readLines(StandardCharsets.UTF_8)
                        .map { it.trim().lowercase(Locale.ROOT) }
                        .filter { it.length == 64 }
                        .forEach { base += it }
                }
            }
        }
        return base
    }

    private fun effectiveOfficialKeys(localBaseDir: File?): Set<String> {
        val base = officialKeysNow().map { it.trim().lowercase(Locale.ROOT) }.toMutableSet()
        if (localBaseDir != null) {
            val extraKeys = File(localBaseDir, LOCAL_TRUSTED_KEYS_FILE)
            if (extraKeys.isFile) {
                runCatching {
                    extraKeys.readLines(StandardCharsets.UTF_8)
                        .map { it.trim().lowercase(Locale.ROOT) }
                        .filter { it.length == 64 }
                        .forEach { base += it }
                }
            }
        }
        return base
    }

    private fun allowedKeysForEntry(catalog: CatalogIndex, entry: CatalogEntry): Set<String> {
        val key = entry.signerKey.trim().lowercase(Locale.ROOT)
        if (key.isEmpty() || !catalog.isEntryValid(entry, effectiveOfficialKeys(catalog.sourceBaseDir))) {
            return emptySet()
        }
        return setOf(key)
    }

    private fun loadCachedCatalogIfPresent() {
        val local = findLocalOverrideIndex()
        if (local != null) {
            runCatching {
                currentCatalog = loadAndVerifyLocalOverride(local)
            }.onFailure { err ->
                Log.w(TAG, "Local override catalog rejected: ${err.message}")
            }
            return
        }
        if (cacheFile.isFile) {
            val verified = runCatching {
                if (!cacheSigFile.isFile) {
                    throw IOException("Cached catalog signature missing.")
                }
                val rawBytes = cacheFile.readBytes()
                val sigText = cacheSigFile.readText(StandardCharsets.UTF_8).trim()
                val keys = catalogKeysNow()
                val digest = verifiedDigest(rawBytes, sigText, keys)
                // A catalog whose bytes, signature and keys match the last successful check is not
                // checked again; the signature check is slow on low-end phones.
                if (prefs.getString(KEY_VERIFIED_CATALOG_DIGEST, null) != digest) {
                    if (!ExtensionCatalogClient.verifyCatalogSignature(rawBytes, sigText, keys)) {
                        throw IOException("Cached catalog signature verification failed.")
                    }
                    prefs.edit().putString(KEY_VERIFIED_CATALOG_DIGEST, digest).apply()
                }
                ExtensionCatalogClient.parseIndex(String(rawBytes, StandardCharsets.UTF_8), sourceBaseDir = null)
            }
            verified.fold(
                onSuccess = { currentCatalog = it },
                onFailure = { err ->
                    Log.w(TAG, "Discarding untrusted cached catalog: ${err.message}")
                    runCatching { cacheFile.delete() }
                    runCatching { cacheSigFile.delete() }
                },
            )
        }
    }

    /** SHA-256 over the catalog bytes, its signature and the trusted keys, as lowercase hex. */
    private fun verifiedDigest(rawBytes: ByteArray, signature: String, keys: Set<String>): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        sha.update(rawBytes)
        sha.update(0)
        sha.update(signature.toByteArray(StandardCharsets.UTF_8))
        keys.sorted().forEach { key ->
            sha.update(0)
            sha.update(key.toByteArray(StandardCharsets.UTF_8))
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isBundleCurrentlyRevoked(host: PluginHost, id: String): Boolean {
        val catalog = currentCatalog ?: return false
        val bundle = host.bundleRepository.findInstalled(id) ?: return false
        return catalog.isBundleRevoked(bundle.signerKeyHex, bundle.bundleSha256)
    }

    private fun reconcileRevocations(host: PluginHost, catalog: CatalogIndex?) {
        if (catalog == null) return
        val installed = host.bundleRepository.listInstalled()
        val currentlyRevokedIds = mutableSetOf<String>()
        for (bundle in installed) {
            val id = bundle.manifest.id
            if (catalog.isBundleRevoked(bundle.signerKeyHex, bundle.bundleSha256)) {
                currentlyRevokedIds += id
                revokedMessages[id] = REVOKED_STATUS_MESSAGE
                if (host.trustStore.getRecord(bundle.packageName)?.enabled == true) {
                    host.trustStore.setEnabled(bundle.packageName, false)
                    scope.launch { host.bindingManager.unbind(id) }
                    Log.w(TAG, "Disabled revoked extension $id (key=${bundle.signerKeyHex.take(12)}...)")
                }
            }
        }
        for (id in revokedMessages.keys.toList()) {
            if (id !in currentlyRevokedIds) {
                revokedMessages.remove(id)
            }
        }
    }

    private fun publishNow() {
        val host = hostProvider()
        if (host != null) {
            publish(host, host.catalog.plugins.value, host.bindingManager.latestStatuses.value)
        } else {
            val catalog = currentCatalog
            val officialKeys = effectiveOfficialKeys(catalog?.sourceBaseDir)
            val catalogEntries = catalog?.extensions.orEmpty().filter { it.id != RETIRED_OCTAVE_ID && catalog?.isEntryValid(it, officialKeys) == true }
            val discover = if (catalogEntries.isNotEmpty()) {
                catalogEntries.map {
                    catalogToListing(
                        catalog = catalog,
                        entry = it,
                        installedPlugin = null,
                        status = null,
                        enabled = false,
                    )
                }
            } else {
                PREVIEW_CATALOG
            }
            _state.value = _state.value.copy(
                discover = discover,
                catalogStatus = catalogStatus,
                autoUpdate = prefs.getBoolean(KEY_AUTO_UPDATE, true),
                developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
                allowHostAccounts = prefs.getBoolean(KEY_ALLOW_HOST_ACCOUNTS, false),
            )
        }
    }

    private fun publish(
        host: PluginHost,
        plugins: List<DiscoveredPlugin>,
        statuses: Map<String, PluginStatus>,
    ) {
        val catalog = currentCatalog
        val officialKeys = effectiveOfficialKeys(catalog?.sourceBaseDir)
        val validCatalogEntries = catalog?.extensions.orEmpty().filter { it.id != RETIRED_OCTAVE_ID && catalog?.isEntryValid(it, officialKeys) == true }
        val catalogById = validCatalogEntries.associateBy { it.id }
        val previewById = PREVIEW_CATALOG.associateBy { it.id }
        val installedBundlesById = host.bundleRepository.listInstalled().associateBy { it.manifest.id }

        val bundlePlugins = plugins.filter { it.isSandboxedBundle }
        val bundleIds = bundlePlugins.mapTo(mutableSetOf()) { it.pluginId }
        val apkPlugins = plugins.filter { !it.isSandboxedBundle && it.pluginId !in bundleIds }.distinctBy { it.pluginId }

        val bundleListings = bundlePlugins.map { plugin ->
            toBundleListing(
                host = host,
                plugin = plugin,
                installedBundle = installedBundlesById[plugin.pluginId],
                catalog = catalog,
                catalogEntry = catalogById[plugin.pluginId],
                previewEntry = previewById[plugin.pluginId],
                status = statuses[plugin.pluginId],
                officialKeys = officialKeys,
            )
        }
        val bundleById = bundleListings.associateBy { it.id }

        val apkListings = apkPlugins.map { plugin ->
            toApkListing(host, plugin, statuses[plugin.pluginId])
        }

        val orpheonListings = OrpheonRuntime.installedPackages().map { pkg ->
            toOrpheonListing(pkg)
        }
        val orpheonById = orpheonListings.associateBy { it.id }

        val installed = bundleListings + orpheonListings + apkListings.filter { it.enabled }

        val baseDiscover = if (validCatalogEntries.isNotEmpty()) {
            validCatalogEntries.map { entry ->
                bundleById[entry.id] ?: orpheonById[entry.id] ?: catalogToListing(
                    catalog = catalog,
                    entry = entry,
                    installedPlugin = null,
                    status = null,
                    enabled = false,
                )
            }
        } else {
            PREVIEW_CATALOG.map { preview -> bundleById[preview.id] ?: orpheonById[preview.id] ?: preview }
        }
        val discoverIds = baseDiscover.mapTo(mutableSetOf()) { it.id }
        val checker = host.compatibilityChecker
        val bundledExtras = BundledExtensions.available(appContext)
            .filter { it.id !in discoverIds }
            .map { spec ->
                bundleById[spec.id] ?: BundledExtensions.toDiscoverListing(
                    spec = spec,
                    inFlight = inFlightPhases[spec.id],
                    hostSupportsApi = checker.check(
                        pluginApiVersion = maxOf(checker.hostApiVersion, spec.minHostApi),
                        pluginMinHostApiVersion = spec.minHostApi,
                    ) is CompatibilityResult.Compatible,
                )
            }
        val discover = bundledExtras + baseDiscover

        ExtensionOverlays.reconcile(appContext, host, installedBundlesById.values.toList()) { id ->
            val p = bundleById[id]
            p?.enabled == true && p.phase !is ExtensionPhase.Broken
        }

        _state.value = ExtensionsState(
            installed = installed,
            discover = discover,
            advanced = apkListings,
            catalogStatus = catalogStatus,
            autoUpdate = prefs.getBoolean(KEY_AUTO_UPDATE, true),
            developerMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false),
            allowHostAccounts = prefs.getBoolean(KEY_ALLOW_HOST_ACCOUNTS, false),
        )
    }

    private fun toOrpheonListing(pkg: OrpheonPackage): ExtensionListing {
        val manifest = pkg.manifest
        val providerId = "${OrpheonRuntime.PROVIDER_PREFIX}${manifest.id}"
        val enabled = OrpheonRuntime.isEnabled(providerId)
        val loadError = OrpheonRuntime.engineFor(providerId)?.loadError()
        val features = buildSet {
            if (manifest.hasAction("audio.source")) add(ExtensionFeature.Play)
            if (manifest.hasAction("download.source")) add(ExtensionFeature.Download)
            if (manifest.hasAction("lyrics.provide")) add(ExtensionFeature.Lyrics)
        }
        val iconUri = OrpheonRuntime.iconFile(pkg)?.toURI()?.toString()
        val tagline = manifest.description.lineSequence().firstOrNull()?.take(90)
            ?.takeIf { it.isNotBlank() }
            ?: "Orpheon extension"
        return ExtensionListing(
            id = providerId,
            name = manifest.name,
            tagline = tagline,
            description = manifest.description.ifBlank { tagline },
            author = manifest.author.ifBlank { "Orpheon" },
            iconUrl = iconUri,
            brandColor = 0xFF2BB3A3L,
            version = manifest.version,
            latestVersion = manifest.version,
            sizeBytes = null,
            features = features,
            sites = manifest.networkHosts,
            kind = ExtensionKind.Sandboxed,
            phase = if (loadError != null) ExtensionPhase.Broken(loadError) else ExtensionPhase.Installed,
            enabled = enabled,
            account = ExtensionAccount.NotNeeded,
            statusText = when {
                loadError != null -> loadError
                !enabled -> "Off"
                else -> "Ready"
            },
            hasSettings = manifest.settings.isNotEmpty(),
            publisherName = manifest.author.ifBlank { "Orpheon" },
            publisherKind = ExtensionPublisherKind.Community,
            origin = "Orpheon extension (${manifest.id})",
        )
    }

    private fun toBundleListing(
        host: PluginHost,
        plugin: DiscoveredPlugin,
        installedBundle: InstalledBundle?,
        catalog: CatalogIndex?,
        catalogEntry: CatalogEntry?,
        previewEntry: ExtensionListing?,
        status: PluginStatus?,
        officialKeys: Set<String>,
    ): ExtensionListing {
        val revokedMsg = revokedMessages[plugin.pluginId]
        val enabled = if (revokedMsg != null) false else host.trustStore.isPluginEnabled(plugin)
        val inFlight = inFlightPhases[plugin.pluginId]
        val broken = brokenMessages[plugin.pluginId]
        val bundledUpdate = if (plugin.pluginId == BundledExtensions.YOUTUBE.id && installedBundle != null &&
            plugin.versionName in BundledExtensions.previousYouTubeVersions
        ) preferredBundledExtension(plugin.pluginId, catalog) else null
        val latestVersion = bundledUpdate?.version ?: catalogEntry?.version?.takeIf {
            it.isNotBlank() && !(plugin.pluginId == BundledExtensions.YOUTUBE.id &&
                plugin.versionName !in BundledExtensions.previousYouTubeVersions && it in BundledExtensions.previousYouTubeVersions)
        }
        val hasUpdate = revokedMsg == null &&
            (bundledUpdate != null || catalogEntry?.isAvailable == true) &&
            latestVersion != null && latestVersion != plugin.versionName

        val phase = when {
            revokedMsg != null -> ExtensionPhase.Broken(revokedMsg)
            inFlight != null -> inFlight
            broken != null -> ExtensionPhase.Broken(broken)
            !plugin.compatibility.isCompatible -> ExtensionPhase.Broken("Incompatible API version")
            !plugin.isValid -> ExtensionPhase.Broken("Couldn't start")
            hasUpdate -> ExtensionPhase.UpdateAvailable(latestVersion!!)
            else -> ExtensionPhase.Installed
        }

        val account = computeAccount(host, plugin, status)
        val statusText = when {
            revokedMsg != null -> revokedMsg
            phase is ExtensionPhase.Broken -> phase.message
            !enabled -> "Off"
            account is ExtensionAccount.SignedOut -> "Sign in needed"
            !status?.statusText.isNullOrBlank() -> status!!.statusText
            else -> "Ready"
        }

        val (publisherName, publisherKind) = resolveBundlePublisher(
            plugin = plugin,
            installedBundle = installedBundle,
            catalog = catalog,
            catalogEntry = catalogEntry,
            officialKeys = officialKeys,
        )

        val baseFeatures = catalogEntry?.features?.let { featuresForTokens(it) }
            ?: featuresForMask(plugin.capabilities)
        val manifestFeatures = installedBundle?.manifest?.features?.let { featuresForTokens(it) }.orEmpty()
        return ExtensionListing(
            id = plugin.pluginId,
            name = catalogEntry?.name ?: plugin.displayName,
            tagline = catalogEntry?.tagline?.ifBlank { null }
                ?: previewEntry?.tagline
                ?: plugin.description.ifBlank { plugin.author },
            description = catalogEntry?.description?.ifBlank { null }
                ?: plugin.description.ifBlank { previewEntry?.description.orEmpty() },
            author = publisherName,
            iconUrl = catalogEntry?.iconUrl ?: installedBundle?.iconFile?.toURI()?.toString(),
            brandColor = catalogEntry?.brandColor ?: previewEntry?.brandColor,
            version = plugin.versionName.ifBlank { null },
            latestVersion = latestVersion,
            sizeBytes = catalogEntry?.sizeBytes?.takeIf { it > 0L } ?: previewEntry?.sizeBytes,
            features = (baseFeatures + manifestFeatures).ifEmpty {
                if (installedBundle?.manifest?.uiStyle != null) setOf(ExtensionFeature.Look)
                else if (installedBundle?.manifest?.declarativeBlocks != null) setOf(ExtensionFeature.Blocks)
                else emptySet()
            },
            sites = plugin.allowedSites,
            kind = ExtensionKind.Sandboxed,
            phase = phase,
            enabled = enabled,
            account = account,
            statusText = statusText,
            hasSettings = plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA),
            publisherName = publisherName,
            publisherKind = publisherKind,
            screenshots = catalogEntry?.screenshots.orEmpty(),
            updatedAt = catalogEntry?.updatedAt,
            installs = catalogEntry?.installs ?: 0L,
            hostAccounts = plugin.hostAccounts.ifEmpty { catalogEntry?.hostAccounts.orEmpty() },
            origin = catalogEntry?.origin ?: installedBundle?.manifest?.origin,
            category = catalogEntry?.category ?: installedBundle?.manifest?.category,
        )
    }

    private fun resolveBundlePublisher(
        plugin: DiscoveredPlugin,
        installedBundle: InstalledBundle?,
        catalog: CatalogIndex?,
        catalogEntry: CatalogEntry?,
        officialKeys: Set<String>,
    ): Pair<String, ExtensionPublisherKind> {
        val signerKey = (installedBundle?.signerKeyHex ?: plugin.signingCertSha256).trim().lowercase(Locale.ROOT)
        if (signerKey.startsWith("unverified:") || installedBundle?.publisherKind == KIND_TOKEN_UNVERIFIED) {
            val name = installedBundle?.publisherName?.takeIf { it.isNotBlank() }
                ?: plugin.author.ifBlank { "Unverified" }
            return name to ExtensionPublisherKind.Unverified
        }
        val activeOfficial = catalog?.activeOfficialKeys(officialKeys) ?: officialKeys
        if (signerKey.isNotEmpty() && signerKey in activeOfficial) {
            return CatalogIndex.OFFICIAL_PUBLISHER_NAME to ExtensionPublisherKind.Official
        }
        if (catalog != null && signerKey.isNotEmpty()) {
            val pub = catalog.findPublisherByKey(signerKey)
            if (pub != null) {
                val kind = when (pub.kind) {
                    PublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
                    PublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
                }
                return pub.name to kind
            }
        }
        if (catalog != null && catalogEntry != null) {
            val pub = catalog.publisherFor(catalogEntry)
            if (pub != null) {
                val kind = when (pub.kind) {
                    PublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
                    PublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
                }
                return pub.name to kind
            }
        }
        return when (installedBundle?.publisherKind) {
            KIND_TOKEN_OFFICIAL -> (installedBundle.publisherName ?: CatalogIndex.OFFICIAL_PUBLISHER_NAME) to ExtensionPublisherKind.Official
            KIND_TOKEN_COMMUNITY -> (installedBundle.publisherName ?: plugin.author.ifBlank { "Community" }) to ExtensionPublisherKind.Community
            else -> (plugin.author.ifBlank { "Unverified" }) to ExtensionPublisherKind.Unverified
        }
    }

    private fun toApkListing(
        host: PluginHost,
        plugin: DiscoveredPlugin,
        status: PluginStatus?,
    ): ExtensionListing {
        val approval = host.trustStore.approvalStateFor(plugin)
        val enabled = host.trustStore.isPluginEnabled(plugin)
        val dangerousApproved = host.trustStore.isDangerousModeApproved(plugin)
        val kind = if (plugin.dangerousModeRequested && dangerousApproved) {
            ExtensionKind.Dangerous
        } else {
            ExtensionKind.Apk
        }
        val phase = when {
            !plugin.compatibility.isCompatible -> ExtensionPhase.Broken("Incompatible API version")
            !plugin.isValid -> ExtensionPhase.Broken("Couldn't start")
            approval == PluginApprovalState.REVOKED_CERT_CHANGED -> ExtensionPhase.Broken("Signature changed")
            else -> ExtensionPhase.Installed
        }
        val account = computeAccount(host, plugin, status)
        val statusText = when {
            approval == PluginApprovalState.PENDING_APPROVAL -> "Needs approval"
            approval == PluginApprovalState.REVOKED_CERT_CHANGED -> "Signature changed"
            !plugin.compatibility.isCompatible || !plugin.isValid -> "Couldn't start"
            !enabled -> "Off"
            account is ExtensionAccount.SignedOut -> "Sign in needed"
            !status?.statusText.isNullOrBlank() -> status!!.statusText
            else -> "Ready"
        }
        val publisherName = plugin.author.ifBlank { "Developer" }
        return ExtensionListing(
            id = plugin.pluginId,
            name = plugin.displayName,
            tagline = plugin.description.ifBlank { plugin.author },
            description = plugin.description,
            author = publisherName,
            iconUrl = null,
            brandColor = null,
            version = plugin.versionName.ifBlank { plugin.versionCode.toString() },
            latestVersion = null,
            sizeBytes = null,
            features = featuresForMask(plugin.capabilities),
            sites = emptyList(),
            kind = kind,
            phase = phase,
            enabled = enabled,
            account = account,
            statusText = statusText,
            hasSettings = plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA),
            publisherName = publisherName,
            publisherKind = ExtensionPublisherKind.Unverified,
        )
    }

    private fun catalogToListing(
        catalog: CatalogIndex?,
        entry: CatalogEntry,
        installedPlugin: DiscoveredPlugin?,
        status: PluginStatus?,
        enabled: Boolean,
    ): ExtensionListing {
        val preview = PREVIEW_CATALOG.firstOrNull { it.id == entry.id }
        val inFlight = inFlightPhases[entry.id]
        val checker = hostProvider()?.compatibilityChecker ?: compatibilityChecker
        val minApi = entry.minHostApi.coerceAtLeast(1)
        val hostSupportsApi = checker.check(
            pluginApiVersion = maxOf(checker.hostApiVersion, minApi),
            pluginMinHostApiVersion = minApi,
        ) is CompatibilityResult.Compatible
        val phase = inFlight ?: ExtensionPhase.NotInstalled(available = entry.isAvailable && hostSupportsApi)
        val pub = catalog?.publisherFor(entry)
        val publisherName = pub?.name ?: entry.author.ifBlank { CatalogIndex.OFFICIAL_PUBLISHER_NAME }
        val publisherKind = when (pub?.kind) {
            PublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
            PublisherKind.OFFICIAL, null -> ExtensionPublisherKind.Official
        }
        return ExtensionListing(
            id = entry.id,
            name = entry.name,
            tagline = entry.tagline.ifBlank { preview?.tagline.orEmpty() },
            description = entry.description.ifBlank { entry.tagline },
            author = publisherName,
            iconUrl = entry.iconUrl,
            brandColor = entry.brandColor ?: preview?.brandColor,
            version = installedPlugin?.versionName,
            latestVersion = entry.version.ifBlank { null },
            sizeBytes = entry.sizeBytes.takeIf { it > 0L } ?: preview?.sizeBytes,
            features = featuresForTokens(entry.features),
            sites = entry.sites,
            kind = ExtensionKind.Sandboxed,
            phase = phase,
            enabled = enabled,
            account = ExtensionAccount.NotNeeded,
            statusText = status?.statusText,
            hasSettings = false,
            publisherName = publisherName,
            publisherKind = publisherKind,
            screenshots = entry.screenshots,
            updatedAt = entry.updatedAt,
            installs = entry.installs,
            hostAccounts = entry.hostAccounts.ifEmpty { preview?.hostAccounts.orEmpty() },
            origin = entry.origin,
            category = entry.category,
        )
    }

    private fun computeAccount(
        host: PluginHost,
        plugin: DiscoveredPlugin,
        status: PluginStatus?,
    ): ExtensionAccount {
        if (plugin.signInRequirement == PluginContract.SignIn.NONE) {
            return ExtensionAccount.NotNeeded
        }
        val storedCookies = if (plugin.isSandboxedBundle) {
            host.bundleRepository.storageBrokerFor(plugin.pluginId)
                .getString(ExtensionStorage.KEY_AUTH_COOKIES, null)
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val storedName = if (plugin.isSandboxedBundle) {
            host.bundleRepository.storageBrokerFor(plugin.pluginId)
                .getString(ExtensionStorage.KEY_AUTH_ACCOUNT_NAME, null)
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val authenticated = when {
            status != null -> status.authenticated
            plugin.isSandboxedBundle -> storedCookies != null
            else -> false
        }
        val displayName = status?.extras?.getString(PluginContract.ExtraKeys.ACCOUNT_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: storedName
        return when {
            authenticated -> ExtensionAccount.SignedIn(displayName)
            plugin.signInRequirement == PluginContract.SignIn.REQUIRED -> ExtensionAccount.SignedOut
            // Optional sign-in extensions do not show an urgent "Sign in needed" banner while anonymous.
            else -> ExtensionAccount.NotNeeded
        }
    }

    private fun featuresForMask(mask: Int): Set<ExtensionFeature> = buildSet {
        if ((mask and (PluginContract.Capability.CAP_MEDIA_MATCH or PluginContract.Capability.CAP_MEDIA_STREAM)) != 0) {
            add(ExtensionFeature.Play)
        }
        if ((mask and PluginContract.Capability.CAP_DOWNLOAD) != 0) {
            add(ExtensionFeature.Download)
        }
        if ((mask and PluginContract.Capability.CAP_LYRICS) != 0) {
            add(ExtensionFeature.Lyrics)
        }
        if ((mask and PluginContract.Capability.CAP_CONNECT_DEVICES) != 0) {
            add(ExtensionFeature.Devices)
        }
    }

    private fun featuresForTokens(tokens: List<String>): Set<ExtensionFeature> = buildSet {
        for (token in tokens) {
            when (token.lowercase()) {
                "play" -> add(ExtensionFeature.Play)
                "download" -> add(ExtensionFeature.Download)
                "lyrics" -> add(ExtensionFeature.Lyrics)
                "devices" -> add(ExtensionFeature.Devices)
                "look" -> add(ExtensionFeature.Look)
                "blocks" -> add(ExtensionFeature.Blocks)
            }
        }
    }

    private sealed interface ExternalPendingAction {
        data class CatalogEntryInstall(val entry: CatalogEntry) : ExternalPendingAction
        data class LocalBundleInstall(
            val bundleFile: File,
            val verified: BundleVerificationResult.Valid,
            val publisherId: String?,
            val publisherName: String,
            val publisherKind: ExtensionPublisherKind,
            val preview: ExternalInstallPreview,
        ) : ExternalPendingAction
    }

    companion object {
        private const val TAG = "BundleExtensionStore"
        private const val PUBLISH_INTERVAL_VISIBLE_MS = 250L
        private const val PUBLISH_INTERVAL_HIDDEN_MS = 5_000L
        private const val PREFS_NAME = "spotishit_extensions"
        private const val KEY_AUTO_UPDATE = "auto_update"
        private const val KEY_DEVELOPER_MODE = "developer_mode"
        private const val KEY_ALLOW_HOST_ACCOUNTS = "allow_host_accounts"
        private const val KEY_INDEX_URL = "extensions_index_url"
        private const val KEY_LAST_FETCH_MS = "extensions_last_fetch_ms"
        private const val KEY_VERIFIED_CATALOG_DIGEST = "extensions_verified_catalog_digest"
        private const val KEY_LAST_AUTO_UPDATE_MS = "extensions_last_auto_update_ms"
        private const val CATALOG_CACHE_FILE = "extensions-catalog-cache.json"
        private const val CATALOG_CACHE_SIG_FILE = "extensions-catalog-cache.json.sig"
        private const val LOCAL_INDEX_FILE = "extensions-index.json"
        private const val LOCAL_TRUSTED_KEYS_FILE = "extensions-trusted-keys.txt"
        private const val LOCAL_CATALOG_KEY_FILE = "extensions-catalog-key.txt"
        private const val EXTERNAL_CACHE_DIR = "external-install"
        internal const val CATALOG_TTL_MS = 10L * 60L * 1_000L
        private const val AUTO_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1_000L
        private const val KIND_TOKEN_OFFICIAL = "official"
        private const val KIND_TOKEN_COMMUNITY = "community"
        private const val KIND_TOKEN_UNVERIFIED = "unverified"
        internal const val REVOKED_STATUS_MESSAGE = "Disabled: this extension was revoked"
        internal const val REFUSED_UNTRUSTED_MESSAGE = "This extension isn't from obeliskbots.us"

        /**
         * Offline fallback catalog shown only when no catalog index has been fetched or cached.
         * Preserves the brand colours, sizes, and IDs expected by the Discover screen.
         */
        internal val PREVIEW_CATALOG: List<ExtensionListing> = listOf(
            previewEntry(
                id = "com.music.spotui.plugin.monochrome",
                name = "Monochrome",
                tagline = "Lossless and hi-res FLAC streaming",
                brand = 0xFF2BB3A3,
                size = 1_267_295,
                features = setOf(ExtensionFeature.Play, ExtensionFeature.Download, ExtensionFeature.Lyrics),
                sites = listOf("tracks.monochrome.st", "lrc.red", "lyrics-api.binimum.org"),
            ),
            previewEntry(
                id = "com.music.spotui.plugin.youtube",
                name = "YouTube",
                tagline = "Streaming and downloads for any song",
                brand = 0xFFE5322D,
                size = 3_334_689,
                features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
                sites = listOf("youtube.com", "googlevideo.com", "ytimg.com"),
            ),
            previewEntry(
                id = "com.music.spotui.plugin.noteburner",
                name = "NoteBurner",
                tagline = "Offline downloads",
                brand = 0xFF6366F1,
                size = null,
                features = setOf(ExtensionFeature.Play, ExtensionFeature.Download),
                sites = listOf(
                    "spotify.com",
                    "scdn.co",
                    "spotifycdn.com",
                    "akamaized.net",
                    "cloudfront.net",
                    "fastly.net",
                    "noteburner.com",
                ),
                hostAccounts = listOf("spotify"),
            ),
        )

        private fun previewEntry(
            id: String,
            name: String,
            tagline: String,
            brand: Long,
            size: Long?,
            features: Set<ExtensionFeature>,
            sites: List<String>,
            hostAccounts: List<String> = emptyList(),
        ) = ExtensionListing(
            id = id,
            name = name,
            tagline = tagline,
            description = tagline,
            author = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
            iconUrl = null,
            brandColor = brand,
            version = null,
            latestVersion = null,
            sizeBytes = size,
            features = features,
            sites = sites,
            kind = ExtensionKind.Sandboxed,
            phase = ExtensionPhase.NotInstalled(available = false),
            enabled = false,
            account = ExtensionAccount.NotNeeded,
            statusText = null,
            hasSettings = false,
            publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
            publisherKind = ExtensionPublisherKind.Official,
            hostAccounts = hostAccounts,
        )
    }
}
