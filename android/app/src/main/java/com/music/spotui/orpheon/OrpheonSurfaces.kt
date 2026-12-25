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
package com.music.spotui.orpheon

import android.os.SystemClock
import android.util.Log
import com.music.spotui.plugin.host.debug.ExtensionDebug
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Asks the enabled Orpheon extensions for the blocks of a screen place ([OrpheonSurface]) and
 * forwards taps on those blocks to the extension that drew them.
 *
 * Every extension that declares the surface's action is asked at once, each within its time
 * limit; the answers are kept in the extensions' order (installation order). The Orpheon
 * quotas apply: per extension 2 Home sections, 4 blocks in search and song details, 2 menu
 * entries and 1 player button; in all 6 Home sections, 4 menu entries and 3 player buttons. An
 * item, card or menu entry that a higher extension already gave (same uri, same label) is left
 * out. Answers are kept for [CACHE_MS] per surface and context, and asked again sooner after the
 * extension calls `myspoti.ui.refresh`, after a tap, or after [RETRY_MS] when an extension did
 * not answer in time (its previous blocks are shown meanwhile).
 */
object OrpheonSurfaces {
    private const val TAG = "OrpheonSurfaces"

    /** How long an answer is reused for the same surface and context. */
    private const val CACHE_MS = 5 * 60_000L

    /** How many last answers are kept: those of several dozen songs and pages. */
    private const val MAX_LAST_GOOD = 256

    /** How soon an answer that missed an extension is asked again. */
    const val RETRY_MS = 15_000L

    /** One extension's blocks for a surface. */
    data class Contribution(
        val extensionId: String,
        val extensionName: String,
        val blocks: List<OrpheonBlock>,
    )

    /** [incomplete]: an extension did not answer in time, so the answer is asked again sooner. */
    private data class Cached(
        val at: Long,
        val revision: Long,
        val contributions: List<Contribution>,
        val incomplete: Boolean = false,
    )

    private val cache = ConcurrentHashMap<String, Cached>()

    /**
     * Each extension's last answer that arrived, per surface and context. When the extension is
     * busy (for example with its own `online` work, which runs on the same script thread), its
     * blocks stay on screen instead of disappearing until the next answer. The answers for songs
     * shown long ago make room for newer ones.
     */
    private val lastGood: MutableMap<String, Contribution> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Contribution>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Contribution>) = size > MAX_LAST_GOOD
        },
    )
    private val _revisions = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Per hook name (`home`, `search`, `menu`, `player`, `trackinfo`), a number that grows each
     * time those blocks should be asked again. Screens key their requests on it.
     */
    val revisions: StateFlow<Map<String, Long>> = _revisions.asStateFlow()

    /** The current revision for [surface], combined with the runtime's extension revision. */
    fun revision(surface: OrpheonSurface): Long =
        (_revisions.value[surface.hook] ?: 0L) * 1_000_003L + OrpheonRuntime.revision.value

    /** Asks the blocks of [hook] again; called for `myspoti.ui.refresh` and after taps. */
    fun refresh(hook: String) {
        val current = _revisions.value
        _revisions.value = current + (hook to ((current[hook] ?: 0L) + 1L))
    }

    /** Forgets every kept answer, after the set of extensions changed. */
    fun clear() {
        cache.clear()
        lastGood.clear()
    }

    /** Drops the answers that are too old to be shown again. */
    private fun dropExpired(now: Long) {
        cache.values.removeIf { now - it.at > CACHE_MS }
    }

    /** True when an enabled extension may add blocks to [surface]. */
    fun anyFor(surface: OrpheonSurface): Boolean =
        OrpheonRuntime.mainEngines().any { it.pkg.manifest.hasAction(surface.action) }

    /** The answers kept for [surface] and [contextKey], when they are still current. */
    fun cached(surface: OrpheonSurface, contextKey: String): List<Contribution>? {
        val cacheKey = surface.key + "|" + contextKey
        val entry = cache[cacheKey] ?: return null
        val age = SystemClock.elapsedRealtime() - entry.at
        if (entry.revision != revision(surface) || age > CACHE_MS) {
            cache.remove(cacheKey, entry)
            return null
        }
        if (entry.incomplete && age > RETRY_MS) return null
        return entry.contributions
    }

    /** True when the kept answer for [surface] and [contextKey] missed an extension that did not answer in time. */
    fun needsRetry(surface: OrpheonSurface, contextKey: String): Boolean =
        cache[surface.key + "|" + contextKey]?.incomplete == true

    /**
     * Asks every extension that may add to [surface], with [argument] as the hook's input, and
     * returns their blocks after the quotas. [contextKey] names the context for the cache (for
     * example the search text or the song's uri).
     */
    suspend fun ask(surface: OrpheonSurface, contextKey: String, argument: Map<String, Any?>): List<Contribution> {
        cached(surface, contextKey)?.let { return it }
        val revision = revision(surface)
        val engines = OrpheonRuntime.mainEngines().filter { it.pkg.manifest.hasAction(surface.action) }
        if (engines.isEmpty()) return emptyList()
        val timeout = timeoutFor(surface)
        val answers = withContext(Dispatchers.IO) {
            coroutineScope {
                engines.map { engine ->
                    async {
                        val startedAt = SystemClock.elapsedRealtime()
                        val raw = engine.callHookValue(surface.hook, argument, timeout, OrpheonEngine.PRIORITY_INTERACTIVE)
                        val failure = engine.lastCallFailure()
                        Log.d(
                            TAG,
                            "${engine.pkg.manifest.id}: ${surface.key} answered in ${SystemClock.elapsedRealtime() - startedAt} ms " +
                                "(outcome $failure, ${describe(raw)})",
                        )
                        val goodKey = surface.key + "|" + contextKey + "|" + engine.pkg.manifest.id
                        if (failure != OrpheonEngine.CALL_OK) {
                            // No answer in time (or the call threw): keep what it showed before.
                            return@async (lastGood[goodKey] ?: Contribution(engine.pkg.manifest.id, engine.pkg.manifest.name, emptyList())) to false
                        }
                        val blocks = try {
                            OrpheonBlocks.parse(raw, surface)
                        } catch (error: OrpheonBlockException) {
                            Log.w(TAG, "${engine.pkg.manifest.id}: ${surface.key} answer refused: ${error.message}")
                            ExtensionDebug.record(
                                "orpheon.${engine.pkg.manifest.id}",
                                ExtensionDebug.Kind.NOTE,
                                ExtensionDebug.Level.WARN,
                                "${surface.key} answer refused: ${error.message}",
                            )
                            emptyList()
                        }
                        val contribution = Contribution(engine.pkg.manifest.id, engine.pkg.manifest.name, blocks)
                        lastGood[goodKey] = contribution
                        contribution to true
                    }
                }.awaitAll()
            }
        }
        val limited = applyQuotas(surface, answers.map { it.first })
        Log.d(TAG, "${surface.key}: showing ${limited.joinToString { it.extensionId + "=" + it.blocks.size }}")
        val complete = answers.all { it.second }
        val now = SystemClock.elapsedRealtime()
        dropExpired(now)
        cache[surface.key + "|" + contextKey] = Cached(now, revision, limited, incomplete = !complete)
        return limited
    }

    /** A short description of a hook's raw answer for the log: its kind and size, never its text. */
    private fun describe(raw: Any?): String = when (raw) {
        null -> "no answer"
        is List<*> -> "list of ${raw.size}"
        is Map<*, *> -> "object with ${raw.size} field(s)"
        else -> raw.javaClass.simpleName
    }

    /**
     * Applies the per-extension and total quotas of [surface] and drops items, cards and entries
     * that a higher extension already gave.
     */
    fun applyQuotas(surface: OrpheonSurface, answers: List<Contribution>): List<Contribution> {
        val perExtension: Int
        val total: Int
        when {
            surface == OrpheonSurface.HOME -> { perExtension = 2; total = 6 }
            surface.isMenu -> { perExtension = 2; total = 4 }
            surface == OrpheonSurface.PLAYER -> { perExtension = 1; total = 3 }
            else -> { perExtension = 4; total = Int.MAX_VALUE }
        }
        val seenUris = HashSet<String>()
        val seenLabels = HashSet<String>()
        var used = 0
        val out = ArrayList<Contribution>()
        for (answer in answers) {
            if (used >= total) break
            val kept = ArrayList<OrpheonBlock>()
            for (block in answer.blocks) {
                if (kept.size >= perExtension || used >= total) break
                val deduped = dedupe(block, seenUris, seenLabels) ?: continue
                kept += deduped
                used++
            }
            if (kept.isNotEmpty()) out += answer.copy(blocks = kept)
        }
        return out
    }

    private fun dedupe(block: OrpheonBlock, uris: MutableSet<String>, labels: MutableSet<String>): OrpheonBlock? = when (block) {
        is OrpheonBlock.Section -> {
            val inner = block.blocks.mapNotNull { dedupe(it, uris, labels) }
            if (inner.isEmpty()) null else block.copy(blocks = inner)
        }
        is OrpheonBlock.Items -> {
            val items = block.items.filter { uris.add(it.uri) }
            if (items.isEmpty()) null else block.copy(items = items)
        }
        is OrpheonBlock.Card -> {
            val key = block.target?.open ?: ("card:" + block.title)
            if (uris.add(key)) block else null
        }
        is OrpheonBlock.MenuEntry -> if (labels.add(block.label.lowercase())) block else null
        is OrpheonBlock.Button -> if (labels.add("button:" + block.label.lowercase())) block else null
        else -> block
    }

    /**
     * Sends a tap on a block with [action] to [extensionId]'s `tap` hook, with the surface and
     * its context, then asks that surface's blocks again.
     */
    suspend fun tap(extensionId: String, action: String, surface: OrpheonSurface, context: Map<String, Any?>) {
        val engine = OrpheonRuntime.engineFor(extensionId) ?: return
        withContext(Dispatchers.IO) {
            engine.callHookValue(
                "tap",
                mapOf("action" to action, "surface" to surface.hook, "context" to context),
                TAP_TIMEOUT_MS,
                OrpheonEngine.PRIORITY_INTERACTIVE,
            )
        }
        refresh(surface.hook)
    }

    private fun timeoutFor(surface: OrpheonSurface): Long = when {
        surface.isMenu || surface == OrpheonSurface.PLAYER -> 2_500L
        else -> 6_000L
    }

    private const val TAP_TIMEOUT_MS = 10_000L
}
