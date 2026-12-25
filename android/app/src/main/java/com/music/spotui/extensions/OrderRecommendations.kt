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
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.dispatch.OrderAdvice
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import java.util.Locale

/**
 * The playback order Spotishit recommends from what it measured on this phone (see
 * [OrderAdvice] and [com.music.spotui.plugin.host.dispatch.SourceTimings]).
 *
 * Recommendations are made for the High tier and the Lossless tier. The Wi-Fi and Mobile data
 * quality pages of Settings offer them under the order, where the sources are swapped; no notice
 * is shown for them. Nothing is changed until the listener taps Use.
 */
object OrderRecommendations {

    /** One recommendation for one tier, with what the listener sees. */
    data class Recommendation(
        val tier: String,
        val tierLabel: String,
        val current: List<String>,
        val suggested: List<String>,
        val savingMs: Long,
        val currentExpectedMs: Long,
        val suggestedExpectedMs: Long,
        /** "SpotiFLAC · 1.2 s · has 9 in 10 songs" lines, fastest first. */
        val lines: List<SourceLine>,
    ) {
        /** Identifies this exact suggestion, so a dismissed one is not offered again. */
        val key: String get() = tier + "|" + suggested.joinToString(",")
    }

    /** What was measured for one source. */
    data class SourceLine(
        val providerId: String,
        val name: String,
        val servedMs: Long,
        val servedRate: Double,
        val samples: Int,
        val lossless: Boolean,
    )

    private const val PREFS = "spotishit_order_advice"
    private const val KEY_DISMISSED = "dismissed"

    /** Tiers with recommendations: High always, the lossless tier once a lossless source is installed. */
    fun tiers(): List<String> = buildList {
        add(PluginContract.Quality.HIGH)
        if (LosslessSources.anyActive()) add(PluginContract.Quality.LOSSLESS)
    }

    /** The current recommendation for [tier], or null when the order is already the fastest. */
    fun recommend(tier: String): Recommendation? {
        val host = SpotishitPlugins.host ?: return null
        val timings = host.dispatcher.sourceTimings ?: return null
        val losslessTier = ProviderDefaults.isLosslessTier(tier)
        val listed = host.registry.lineup(ProviderCapability.STREAM, tier).active.toSet()
        val current = host.registry.getOrderedProviders(ProviderCapability.STREAM, qualityTier = tier)
            .map { it.id }.filter { it in listed }
        if (current.size < 2) return null
        val measures = current.mapNotNull { id ->
            OrderAdvice.measureOf(timings.summary(id, losslessTier))?.let { id to it }
        }.toMap()
        val advice = OrderAdvice.advise(current, measures, losslessTier) { host.registry.returnsLossless(it) } ?: return null
        return Recommendation(
            tier = tier,
            tierLabel = tierLabel(tier),
            current = current,
            suggested = advice.suggested,
            savingMs = advice.savingMs,
            currentExpectedMs = advice.currentExpectedMs,
            suggestedExpectedMs = advice.suggestedExpectedMs,
            lines = advice.measures.sortedBy { it.servedMs }.map { m ->
                SourceLine(
                    providerId = m.providerId,
                    name = DownloadSources.nameOf(m.providerId),
                    servedMs = m.servedMs,
                    servedRate = m.servedRate,
                    samples = m.samples,
                    lossless = host.registry.returnsLossless(m.providerId),
                )
            },
        )
    }

    /** Every current recommendation, lossless tier first. */
    fun all(): List<Recommendation> = tiers().reversed().mapNotNull { recommend(it) }

    /**
     * Saves [recommendation]'s order for its tier. Sources the recommendation did not rank keep
     * their place in the saved order; the ranked ones take the places in their new order.
     */
    fun apply(recommendation: Recommendation) {
        val host = SpotishitPlugins.host ?: return
        val store = host.orderingStore
        val saved = store.getPreferredOrder(ProviderCapability.STREAM, recommendation.tier).orEmpty()
        store.setProviderOrder(
            ProviderCapability.STREAM,
            merge(saved, recommendation.suggested),
            recommendation.tier,
        )
    }

    /** Hides [recommendation] until the measurements suggest a different order. */
    fun dismiss(context: Context, recommendation: Recommendation) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dismissed = prefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty() + recommendation.key
        prefs.edit().putStringSet(KEY_DISMISSED, dismissed.toSet()).apply()
    }

    /** True when the listener dismissed [recommendation]. */
    fun isDismissed(context: Context, recommendation: Recommendation): Boolean =
        recommendation.key in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_DISMISSED, emptySet()).orEmpty()

    /** Times below this are shown as "under 0.1 s" or "at once" rather than as "0.0 s". */
    const val INSTANT_MS = 100L

    /** "1.2 s" for [ms]; "under 0.1 s" for times that would otherwise read as 0.0 s. */
    fun seconds(ms: Long): String =
        if (ms < INSTANT_MS) "under 0.1 s" else String.format(Locale.US, "%.1f s", ms / 1000.0)

    /** The listener-facing name of [tier]. */
    fun tierLabel(tier: String): String = when (tier) {
        PluginContract.Quality.LOSSLESS -> Lang.t("Lossless")
        PluginContract.Quality.HIRES -> Lang.t("Hi-Res")
        PluginContract.Quality.ATMOS -> Lang.t("Dolby Atmos")
        PluginContract.Quality.DATA_SAVER -> Lang.t("Data saver")
        else -> Lang.t("High")
    }

    /**
     * Places [ranked] into [saved]: every place in [saved] that holds a ranked source takes the
     * next source of [ranked]; ranked sources [saved] does not list are added after them.
     */
    internal fun merge(saved: List<String>, ranked: List<String>): List<String> {
        val rankedSet = ranked.toSet()
        val queue = ArrayDeque(ranked)
        val out = ArrayList<String>(saved.size + ranked.size)
        for (id in saved) {
            if (id in rankedSet) {
                queue.removeFirstOrNull()?.let { out += it }
            } else {
                out += id
            }
        }
        // Ranked sources the saved order does not list go right after the last ranked one.
        val missing = queue.toList()
        if (missing.isEmpty()) return out.distinct()
        val firstUnrankedAt = out.indexOfFirst { it !in rankedSet }.let { if (it < 0) out.size else it }
        val lastRankedAt = out.indexOfLast { it in rankedSet }
        val at = if (lastRankedAt >= 0) lastRankedAt + 1 else firstUnrankedAt
        out.addAll(at.coerceIn(0, out.size), missing)
        return out.distinct()
    }
}
