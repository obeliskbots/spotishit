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
import android.os.Handler
import android.os.Looper
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleUiHomeCard
import com.music.spotui.plugin.host.bundle.BundleUiStyle
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.HomeLayout
import com.music.spotui.stream.ThemeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reconciles active declarative look overlays and safe block-surface state contributed by enabled
 * sandboxed extensions. Turning off or uninstalling an extension reverts every overlay at once.
 */
object ExtensionOverlays {

    data class HomeCardEntry(
        val extensionId: String,
        val extensionName: String,
        val card: BundleUiHomeCard,
    )

    data class CountedTrack(
        val uri: String,
        val title: String,
        val count: Int,
    )

    data class SongMenuAction(
        val extensionId: String,
        val extensionName: String,
        val label: String,
    )

    data class OverlaySnapshot(
        val accentArgb: Int? = null,
        val backgroundArgb: Int? = null,
        val surfaceArgb: Int? = null,
        val hiddenParts: Set<String> = emptySet(),
        val navOrder: List<String> = emptyList(),
        val textScale: Float = 1.0f,
        val homeCards: List<HomeCardEntry> = emptyList(),
        val blocksEnabled: Boolean = false,
        val blocksExtensionId: String? = null,
        val countedTracks: List<CountedTrack> = emptyList(),
        val songMenuActions: List<SongMenuAction> = emptyList(),
    )

    private const val BLOCK_KEY_RECORD = "blocks.record"
    private const val BLOCK_KEY_RESET = "blocks.reset"
    private const val SETTING_COUNTS_JSON = "blocks.counts_json"
    const val BLOCKS_EXTENSION_ID = "com.music.spotui.plugin.orpheon.blocks"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val _state = MutableStateFlow(OverlaySnapshot())
    val state: StateFlow<OverlaySnapshot> = _state.asStateFlow()

    @Volatile
    private var activeBundles: List<InstalledBundle> = emptyList()

    /**
     * Recomputes declarative look rules and block-surface state for currently enabled [bundles].
     */
    @JvmStatic
    fun reconcile(
        context: Context,
        host: PluginHost,
        bundles: List<InstalledBundle>,
        isEnabled: (String) -> Boolean,
    ) {
        val enabled = bundles.filter { isEnabled(it.manifest.id) }
        activeBundles = enabled

        var accentArgb: Int? = null
        var bgArgb: Int? = null
        var surfaceArgb: Int? = null
        val hidden = LinkedHashSet<String>()
        var navOrder: List<String> = emptyList()
        var textScale = 1.0f
        var scaleSet = false
        val homeCards = mutableListOf<HomeCardEntry>()
        val menuActions = mutableListOf<SongMenuAction>()
        var blocksId: String? = null

        for (bundle in enabled) {
            val ui = bundle.manifest.uiStyle
            if (ui != null) {
                if (accentArgb == null) {
                    accentArgb = BundleUiStyle.parseArgb(ui.accentHex)
                }
                if (bgArgb == null) {
                    val candidate = BundleUiStyle.parseArgb(ui.backgroundHex)
                    if (candidate != null &&
                        (candidate ushr 24) == 0xFF &&
                        BundleUiStyle.relativeLuminance(candidate) <= BundleUiStyle.MAX_BACKGROUND_LUMINANCE
                    ) {
                        bgArgb = candidate
                    }
                }
                if (surfaceArgb == null) {
                    val candidate = BundleUiStyle.parseArgb(ui.surfaceHex)
                    if (candidate != null &&
                        (candidate ushr 24) == 0xFF &&
                        BundleUiStyle.relativeLuminance(candidate) <= BundleUiStyle.MAX_BACKGROUND_LUMINANCE
                    ) {
                        surfaceArgb = candidate
                    }
                }
                hidden.addAll(ui.hide)
                if (navOrder.isEmpty() && ui.navOrder.size == 3) {
                    navOrder = ui.navOrder
                }
                if (!scaleSet && ui.textScale != null) {
                    textScale = ui.textScale!!.coerceIn(
                        BundleUiStyle.MIN_TEXT_SCALE,
                        BundleUiStyle.MAX_TEXT_SCALE,
                    )
                    scaleSet = true
                }
                for (card in ui.homeCards) {
                    homeCards += HomeCardEntry(bundle.manifest.id, bundle.manifest.name, card)
                }
            }

            val blocks = bundle.manifest.declarativeBlocks
            if (blocks != null || bundle.manifest.id == BLOCKS_EXTENSION_ID) {
                blocksId = bundle.manifest.id
                val menuLabel = blocks?.songMenuLabel ?: "Count a play"
                menuActions += SongMenuAction(bundle.manifest.id, bundle.manifest.name, menuLabel)
            }
        }

        if (accentArgb != null || bgArgb != null || surfaceArgb != null) {
            ThemeStore.setExtensionOverlay(context, bgArgb, surfaceArgb, accentArgb)
        } else {
            ThemeStore.clearExtensionOverlay(context)
        }
        HomeLayout.changed()

        val counts = if (blocksId != null) readCountsFromStorage(host, blocksId) else emptyList()
        _state.value = OverlaySnapshot(
            accentArgb = accentArgb,
            backgroundArgb = bgArgb,
            surfaceArgb = surfaceArgb,
            hiddenParts = hidden.toSet(),
            navOrder = navOrder,
            textScale = textScale,
            homeCards = homeCards,
            blocksEnabled = blocksId != null,
            blocksExtensionId = blocksId,
            countedTracks = counts,
            songMenuActions = menuActions,
        )
    }

    @JvmStatic
    fun isHidden(partKey: String): Boolean = partKey in _state.value.hiddenParts

    @JvmStatic
    fun navTabOrder(): List<String> = _state.value.navOrder

    @JvmStatic
    fun textScale(): Float = _state.value.textScale

    @JvmStatic
    fun creditLineFor(trackUriOrId: String?): String? {
        val snapshot = _state.value
        if (!snapshot.blocksEnabled) return null
        val key = normalizeUri(trackUriOrId) ?: return null
        val match = snapshot.countedTracks.firstOrNull { normalizeUri(it.uri) == key }
        return if (match != null) {
            "Counted ${match.count} time(s) with Blocks Demo."
        } else {
            "Not counted yet."
        }
    }

    /** Records a counted play inside the blocks extension's sandboxed storage. */
    fun recordPlay(context: Context, extensionId: String, uri: String, title: String, onDone: (Int) -> Unit = {}) {
        val host = SpotishitPlugins.host ?: return
        val normalized = normalizeUri(uri) ?: return
        scope.launch {
            val payload = JSONObject().apply {
                put("uri", normalized)
                put("title", title.ifBlank { "Untitled" })
            }.toString()
            host.dispatcher.updateSettingString(extensionId, BLOCK_KEY_RECORD, payload)
            val refreshed = readCountsFromStorage(host, extensionId)
            _state.value = _state.value.copy(countedTracks = refreshed)
            val newCount = refreshed.firstOrNull { it.uri == normalized }?.count ?: 1
            mainHandler.post { onDone(newCount) }
        }
    }

    /** Clears all counted plays inside the blocks extension's sandboxed storage. */
    fun resetCounts(extensionId: String = _state.value.blocksExtensionId ?: BLOCKS_EXTENSION_ID) {
        val host = SpotishitPlugins.host ?: return
        scope.launch {
            host.dispatcher.invokeSettingAction(extensionId, BLOCK_KEY_RESET)
            val refreshed = readCountsFromStorage(host, extensionId)
            _state.value = _state.value.copy(countedTracks = refreshed)
        }
    }

    /** Re-reads stored play counts after an extension setting action updates storage directly. */
    fun refreshBlockCounts(extensionId: String = _state.value.blocksExtensionId ?: BLOCKS_EXTENSION_ID) {
        if (extensionId != BLOCKS_EXTENSION_ID && extensionId != _state.value.blocksExtensionId) return
        val host = SpotishitPlugins.host ?: return
        val refreshed = readCountsFromStorage(host, extensionId)
        _state.value = _state.value.copy(countedTracks = refreshed)
    }

    private fun readCountsFromStorage(host: PluginHost, extensionId: String): List<CountedTrack> {
        val raw = runCatching {
            host.bundleRepository.storageBrokerFor(extensionId).getString(SETTING_COUNTS_JSON, null)
        }.getOrNull() ?: return emptyList()
        return parseCountsJson(raw)
    }

    internal fun parseCountsJson(raw: String): List<CountedTrack> {
        return runCatching {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val out = mutableListOf<CountedTrack>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val uri = item.optString("uri").trim()
                val title = item.optString("title").trim()
                val count = item.optInt("count", 0)
                if (uri.isNotEmpty() && count > 0) {
                    out += CountedTrack(uri = uri, title = title.ifEmpty { uri }, count = count)
                }
            }
            out.take(10)
        }.getOrDefault(emptyList())
    }

    private fun normalizeUri(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (clean.startsWith("spotify:track:")) return clean
        return if (clean.matches(Regex("^[A-Za-z0-9]{22}$"))) "spotify:track:$clean" else clean
    }
}
