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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val switch = MutableStateFlow(true)

    /** Whether texts are translated, once [load] has read the switch. */
    val on: StateFlow<Boolean> = switch.asStateFlow()

    /** Reads the switch. */
    fun load(context: Context) {
        switch.value = settings(context).getBoolean(PREF_ENABLED, true)
    }

    fun setEnabled(context: Context, on: Boolean) {
        settings(context).edit().putBoolean(PREF_ENABLED, on).apply()
        switch.value = on
    }

    private fun settings(context: Context) = context.getSharedPreferences("settings_prefs", 0)

    /** The app language as the translator names it. */
    fun target(): String {
        val app = runCatching { com.music.spotui.stream.Lang.tag() }.getOrNull().orEmpty()
        return LyricsTranslator.translatorTag(app.ifEmpty { Locale.getDefault().toLanguageTag() })
    }

    /** The translations of [texts] that were used since the app started; the main thread may ask. */
    fun inMemory(texts: Collection<String>): Map<String, String> = known(texts) { memory[it] }

    /** The translations of [texts] that are kept on the phone. */
    fun stored(context: Context, texts: Collection<String>): Map<String, String> {
        val store = store(context)
        return known(texts) { key -> memory[key] ?: store.getString(key, null)?.also { memory[key] = it } }
    }

    private inline fun known(texts: Collection<String>, read: (String) -> String?): Map<String, String> {
        val target = target()
        val out = HashMap<String, String>()
        for (text in texts) if (worthSending(text)) read(key(target, text))?.let { out[text] = it }
        return out
    }

    /**
     * Translations of [texts] into the app language, keyed by the original text. Texts already
     * translated come from the device; the rest are sent together. Blocking; call it off the main
     * thread. Texts the translator returned unchanged map to themselves; texts that could not be
     * translated are left out. [names], such as the extension's own, and web addresses stay as
     * they are.
     */
    fun translate(context: Context, texts: Collection<String>, names: Collection<String>): Map<String, String> {
        val out = HashMap(stored(context, texts))
        val missing = texts.filter { worthSending(it) && it !in out }.distinct()
        if (missing.isEmpty()) return out
        val target = target()
        val translated = translateRows(missing, target, names) { rows, lang ->
            LyricsTranslator.translateLines(rows, lang) { body, tl -> LyricsTranslator.translateText(body, tl) }?.lines
        } ?: return out
        val store = store(context)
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
     * skipped, or in which it changed one of the [KeptWords], keep their original wording.
     */
    internal fun translateRows(
        texts: List<String>,
        target: String,
        names: Collection<String> = emptyList(),
        lines: (List<String>, String) -> List<String>?,
    ): Map<String, String>? {
        val rows = ArrayList<String>()
        val counts = ArrayList<Int>()
        for (text in texts) {
            val parts = text.split('\n')
            counts += parts.size
            rows += parts
        }
        val kept = KeptWords(names)
        val sent = rows.map(kept::hide)
        val answer = lines(sent, target) ?: return null
        if (answer.size != rows.size) return null
        val out = HashMap<String, String>()
        var cursor = 0
        texts.forEachIndexed { index, text ->
            val joined = (0 until counts[index]).joinToString("\n") { offset ->
                val row = cursor + offset
                kept.show(sent[row], answer[row]).ifBlank { rows[row] }
            }
            cursor += counts[index]
            out[text] = joined
        }
        return out
    }

    /**
     * Names and web addresses, which a translator would translate like any other word ("Monochrome"
     * as the colour). Each is sent as a made-up word, which translators take for a name.
     */
    private class KeptWords(names: Collection<String>) {
        private val pattern = names.filter { it.isNotBlank() }.sortedByDescending { it.length }
            .map { "(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])" }
            .plus(ADDRESS).joinToString("|").toRegex()
        private val words = ArrayList<String>()

        fun hide(row: String): String = pattern.replace(row) { found ->
            if (found.value !in words) words += found.value
            "XQ${words.indexOf(found.value)}Z"
        }

        /** [translated] with the words of [sent] in their places again, or "" when one of them is missing. */
        fun show(sent: String, translated: String): String =
            if (codes(sent) != codes(translated)) "" else CODE.replace(translated) { words[it.groupValues[1].toInt()] }

        private fun codes(row: String): Set<String> = CODE.findAll(row).map { it.value }.toSet()

        private companion object {
            const val ADDRESS = "(?:https?://)?(?:[\\w-]+\\.)+[a-z]{2,}(?:/[^\\s,;)]*[^\\s,;).:])?"
            val CODE = Regex("XQ(\\d+)Z")
        }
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
        // The number changes when texts are sent in another way, so that they are translated again.
        return target + "2:" + digest.joinToString("") { "%02x".format(it) }
    }
}
