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

package com.music.spotui.update

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.threads.Workers
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Shows text that extensions write themselves in the app's language.
 *
 * Extensions pass their own messages to the notice pill, often in their authors' language (for
 * example Italian). Before such a message is shown, it is sent once to the public translation
 * endpoint that lyrics translation also uses ([LyricsTranslator]). The answer is kept per text and
 * target language in `files/notice-translations.json`, so each message is translated only once.
 * The original text is shown when it is already in the app's language, when the request fails, or
 * when no answer arrives within [WAIT_MS]; a late answer is still stored for the next time.
 */
object NoticeTranslator {
    private const val TAG = "NoticeTranslate"
    private const val FILE = "notice-translations.json"
    private const val LIMIT = 300

    /** Longest time a notice waits for its translation before the original text is shown. */
    internal const val WAIT_MS = 3_500L

    private val worker = Workers.single("NoticeTranslate")
    private val requests = Workers.single("NoticeTranslateRequest")
    private val memory = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > LIMIT
    }

    @Volatile
    private var loaded = false

    /**
     * Shows [text] in the notice pill like [AppNotice.show], translated into the app's language
     * when it is written in another one.
     */
    @JvmStatic
    @JvmOverloads
    fun show(
        context: Context,
        text: CharSequence?,
        kind: AppNoticeKind = AppNoticeKind.INFO,
        durationMs: Long = AppNotice.SHORT_MS,
        actionLabel: String? = null,
        action: Runnable? = null,
    ) {
        val original = text?.toString()?.trim().orEmpty()
        if (original.isEmpty()) return
        val app = context.applicationContext ?: context
        val target = LyricsTranslator.translatorTag(appLanguage())
        if (!worthAsking(original, target)) {
            post(app, original, kind, durationMs, actionLabel, action)
            return
        }
        worker.execute {
            val shown = runCatching { translated(app, original, target) }
                .onFailure { Log.w(TAG, "Notice translation failed: ${it.javaClass.simpleName}") }
                .getOrNull() ?: original
            post(app, shown, kind, durationMs, actionLabel, action)
        }
    }

    private fun post(app: Context, text: String, kind: AppNoticeKind, durationMs: Long, actionLabel: String?, action: Runnable?) {
        if (action == null && actionLabel == null) AppNotice.show(app, text, kind, durationMs)
        else AppNotice.show(text, kind, durationMs, actionLabel, action)
    }

    private fun appLanguage(): String =
        runCatching { com.music.spotui.stream.Lang.tag() }.getOrNull().orEmpty()
            .ifEmpty { Locale.getDefault().toLanguageTag() }

    /** The text to show for [text] in [target], or null when no answer came in time. */
    private fun translated(app: Context, text: String, target: String): String? {
        load(app)
        val key = target + '\u0000' + text
        synchronized(memory) { memory[key] }?.let { return it }
        val pending = requests.submit(Callable {
            val answer = LyricsTranslator.translateText(text, target) ?: return@Callable null
            val result = if (LyricsTranslator.sameLanguage(answer.sourceLanguage, target) ||
                !LyricsTranslator.differs(text, answer.text)
            ) text else answer.text.trim()
            remember(app, key, result)
            result
        })
        return try {
            pending.get(WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            null
        }
    }

    private fun load(app: Context) {
        if (loaded) return
        synchronized(memory) {
            if (loaded) return
            val saved = runCatching {
                JSONObject(String(AtomicFile(file(app)).readFully(), Charsets.UTF_8))
            }.getOrNull()
            if (saved != null) saved.keys().forEach { key -> memory[key] = saved.optString(key) }
            loaded = true
        }
    }

    private fun remember(app: Context, key: String, value: String) {
        val snapshot = synchronized(memory) {
            memory[key] = value
            JSONObject(memory as Map<*, *>)
        }
        val target = AtomicFile(file(app))
        runCatching {
            val out = target.startWrite()
            try {
                out.write(snapshot.toString().toByteArray(Charsets.UTF_8))
                target.finishWrite(out)
            } catch (error: Exception) {
                target.failWrite(out)
                throw error
            }
        }
    }

    private fun file(app: Context) = File(app.filesDir, FILE)

    /**
     * True when [text] may need a translation into [target]. Text without letters never does, and
     * for an English target text that reads as English is shown as it is without a request.
     */
    internal fun worthAsking(text: String, target: String): Boolean {
        if (text.none { it.isLetter() }) return false
        return !(target == "en" && looksEnglish(text))
    }

    /** A rough check: Latin letters only and enough common English words for the text's length. */
    internal fun looksEnglish(text: String): Boolean {
        if (text.any { it.isLetter() && it.code > 0x24F }) return false
        val words = text.lowercase(Locale.ROOT).split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val hits = words.count { it in ENGLISH }
        return if (words.size <= 5) hits >= 1 else hits >= 2
    }

    private val ENGLISH = setOf(
        "the", "to", "of", "and", "is", "are", "your", "you", "this", "that", "for", "with", "not",
        "can", "can't", "could", "couldn't", "please", "has", "have", "was", "it", "from", "by",
        "needs", "need", "try", "again", "doesn't", "isn't", "don't", "sign", "check",
        "song", "track", "source", "wait", "later", "now", "here", "into", "out", "will", "be",
    )
}
