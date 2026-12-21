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
import android.content.SharedPreferences
import com.music.spotui.lyrics.LyricsTranslator
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Translates the texts an extension writes itself (its description, setup steps, settings and
 * welcome card) into the app language, so an extension written in another language can be read.
 *
 * Texts are sent in one batch through the lyrics translator's endpoint
 * ([LyricsTranslator.translateLines]), one line per row, and each answer is kept on the device
 * per target language, so a text is translated once. Spotishit's own strings are not sent; they
 * have their own translations. The listener can turn this off in the Installed tab's settings
 * ([PREF_ENABLED]) or show the original text on an extension's page.
 */
object ExtensionTexts {
    /** `settings_prefs` switch; on unless the listener turns it off. */
    const val PREF_ENABLED = "extension_translate"

    /** Name shown on an extension's page for translated texts. */
    const val SERVICE = LyricsTranslator.SERVICE

    private const val STORE = "extension_translations"
    private const val STORE_LIMIT = 3000

    private val memory = ConcurrentHashMap<String, String>()

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences("settings_prefs", 0).getBoolean(PREF_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences("settings_prefs", 0).edit().putBoolean(PREF_ENABLED, on).apply()
    }

    /** The app language as the translator names it. */
    fun target(): String {
        val app = runCatching { com.music.spotui.stream.Lang.tag() }.getOrNull().orEmpty()
        return LyricsTranslator.translatorTag(app.ifEmpty { Locale.getDefault().toLanguageTag() })
    }

    /**
     * Translations of [texts] into the app language, keyed by the original text. Texts already
     * translated come from the device; the rest are sent together. Blocking; call it off the main
     * thread. Texts the translator returned unchanged map to themselves; texts that could not be
     * translated are left out.
     */
    fun translate(context: Context, texts: Collection<String>): Map<String, String> {
        val target = target()
        val store = store(context)
        val out = HashMap<String, String>()
        val missing = ArrayList<String>()
        for (text in texts.filter { worthSending(it) }.distinct()) {
            val key = key(target, text)
            val known = memory[key] ?: store.getString(key, null)
            if (known != null) {
                memory[key] = known
                out[text] = known
            } else {
                missing += text
            }
        }
        if (missing.isEmpty()) return out
        val translated = translateRows(missing, target) { rows, lang ->
            LyricsTranslator.translateLines(rows, lang) { body, tl -> LyricsTranslator.translateText(body, tl) }?.lines
        } ?: return out
        val editor = store.edit()
        if (store.all.size + translated.size > STORE_LIMIT) editor.clear()
        for ((original, result) in translated) {
            val key = key(target, original)
            memory[key] = result
            editor.putString(key, result)
            out[original] = result
        }
        editor.apply()
        return out
    }

    /**
     * Splits each text into its lines, translates all lines in one call to [lines] and joins
     * each text's lines again. Returns null when the translation failed. Lines the translator
     * skipped keep their original wording.
     */
    internal fun translateRows(
        texts: List<String>,
        target: String,
        lines: (List<String>, String) -> List<String>?,
    ): Map<String, String>? {
        val rows = ArrayList<String>()
        val counts = ArrayList<Int>()
        for (text in texts) {
            val parts = text.split('\n')
            counts += parts.size
            rows += parts
        }
        val answer = lines(rows, target) ?: return null
        if (answer.size != rows.size) return null
        val out = HashMap<String, String>()
        var cursor = 0
        texts.forEachIndexed { index, text ->
            val joined = (0 until counts[index]).joinToString("\n") { offset ->
                val row = cursor + offset
                answer[row].ifBlank { rows[row] }
            }
            cursor += counts[index]
            out[text] = joined
        }
        return out
    }

    /** True for text with words in it; codes, numbers and addresses are not sent. */
    internal fun worthSending(text: String): Boolean {
        val t = text.trim()
        if (t.length < 3 || t.none { it.isLetter() }) return false
        if (t.startsWith("http://") || t.startsWith("https://")) return false
        // A list of identifiers such as "netease,tidal,qobuz" has no spaces.
        return t.contains(' ')
    }

    private fun store(context: Context): SharedPreferences = context.getSharedPreferences(STORE, 0)

    private fun key(target: String, text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        return target + ":" + digest.joinToString("") { "%02x".format(it) }
    }
}
