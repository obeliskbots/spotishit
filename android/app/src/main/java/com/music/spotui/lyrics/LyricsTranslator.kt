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

package com.music.spotui.lyrics

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.stream.Lang
import com.music.spotui.threads.Workers
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Translations shown under each lyric line.
 *
 * Two sources are used, in this order:
 * 1. Translations carried by the lyric file itself (TTML `x-translation` spans, the translation
 *    blocks of Apple-style TTML heads, and bilingual LRC files). These are kept by the parsers
 *    as a `translation` entry on each line and a `translationLang` entry on the file.
 * 2. Machine translation: the whole song is sent in one request to Google's public translation
 *    endpoint, one line per row, and the answer is stored per track and target language in the
 *    app's files, so a song is translated once.
 *
 * The batching approach (whole song, one line per row, rejecting answers whose row count
 * differs) is adapted from Revera's `LyricTranslate` (GPL-3.0, see NOTICE.md).
 *
 * Settings live in `settings_prefs`: [PREF_ENABLED], [PREF_ONLINE] and [PREF_TARGET]
 * (an empty target follows the app language).
 */
object LyricsTranslator {
    private const val TAG = "LyricsTranslate"

    const val PREF_ENABLED = "spicy_lyrics_translate"
    const val PREF_ONLINE = "spicy_lyrics_translate_online"
    const val PREF_TARGET = "spicy_lyrics_translate_to"

    /** Name shown in the credits for machine translations. */
    const val SERVICE = "Google Translate"

    /** Largest request body; a longer song is sent in several requests split at line ends. */
    internal const val MAX_REQUEST_CHARS = 4500

    private const val CACHE_DIR = "lyrics-translations"
    private const val CACHE_LIMIT = 600
    private const val RETRY_AFTER_FAILURE_MS = 2 * 60 * 1000L
    private const val SCHEMA = 1

    /**
     * Languages offered as translation targets: the tag sent to the translator, the name in that
     * language and the English name. The app's own languages come first.
     */
    @JvmField
    val TARGETS: List<Array<String>> = listOf(
        arrayOf("en", "English", "English"),
        arrayOf("es", "Español", "Spanish"),
        arrayOf("pt", "Português", "Portuguese"),
        arrayOf("fr", "Français", "French"),
        arrayOf("de", "Deutsch", "German"),
        arrayOf("it", "Italiano", "Italian"),
        arrayOf("nl", "Nederlands", "Dutch"),
        arrayOf("pl", "Polski", "Polish"),
        arrayOf("sv", "Svenska", "Swedish"),
        arrayOf("tr", "Türkçe", "Turkish"),
        arrayOf("ru", "Русский", "Russian"),
        arrayOf("uk", "Українська", "Ukrainian"),
        arrayOf("ar", "العربية", "Arabic"),
        arrayOf("hi", "हिन्दी", "Hindi"),
        arrayOf("id", "Bahasa Indonesia", "Indonesian"),
        arrayOf("fil", "Filipino", "Filipino"),
        arrayOf("vi", "Tiếng Việt", "Vietnamese"),
        arrayOf("th", "ไทย", "Thai"),
        arrayOf("ja", "日本語", "Japanese"),
        arrayOf("ko", "한국어", "Korean"),
        arrayOf("zh-CN", "简体中文", "Chinese (Simplified)"),
        arrayOf("zh-TW", "繁體中文", "Chinese (Traditional)"),
        arrayOf("cs", "Čeština", "Czech"),
        arrayOf("da", "Dansk", "Danish"),
        arrayOf("el", "Ελληνικά", "Greek"),
        arrayOf("fi", "Suomi", "Finnish"),
        arrayOf("he", "עברית", "Hebrew"),
        arrayOf("hu", "Magyar", "Hungarian"),
        arrayOf("ms", "Bahasa Melayu", "Malay"),
        arrayOf("no", "Norsk", "Norwegian"),
        arrayOf("ro", "Română", "Romanian"),
        arrayOf("fa", "فارسی", "Persian"),
        arrayOf("bn", "বাংলা", "Bengali"),
        arrayOf("ur", "اردو", "Urdu"),
    )

    /** The outcome of one translation request: one translated row per requested row. */
    data class Result(val lines: List<String>, val sourceLanguage: String?)

    /** The raw answer of the translation endpoint. */
    internal data class Response(val text: String, val sourceLanguage: String?)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val work = Workers.single("LyricsTranslate", Thread.NORM_PRIORITY - 1)
    private val memory = object : LinkedHashMap<String, JSONObject>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?): Boolean = size > 48
    }
    private val inFlight = HashSet<String>()
    private val failures = HashMap<String, Long>()

    // ---- settings -------------------------------------------------------------------------

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("settings_prefs", 0)

    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(PREF_ENABLED, false)

    @JvmStatic
    fun onlineAllowed(context: Context): Boolean = prefs(context).getBoolean(PREF_ONLINE, true)

    /** The chosen target language as stored: empty when it follows the app language. */
    @JvmStatic
    fun storedTarget(context: Context): String = prefs(context).getString(PREF_TARGET, "").orEmpty()

    /** The language the lyrics are translated into, as the translator names it. */
    @JvmStatic
    fun target(context: Context): String {
        val stored = storedTarget(context)
        if (stored.isNotEmpty()) return translatorTag(stored)
        val app = runCatching { com.music.spotui.stream.Lang.tag() }.getOrNull().orEmpty()
        return translatorTag(app.ifEmpty { Locale.getDefault().toLanguageTag() })
    }

    /** A short key that changes whenever a setting that affects the shown translation changes. */
    @JvmStatic
    fun signature(context: Context): String =
        if (!enabled(context)) "off" else target(context) + "|" + onlineAllowed(context)

    /** The English name of [tag], or the tag itself when it is not in [TARGETS]. */
    @JvmStatic
    fun languageName(tag: String?): String {
        if (tag.isNullOrBlank()) return ""
        val wanted = translatorTag(tag)
        TARGETS.firstOrNull { translatorTag(it[0]) == wanted }?.let { return it[2] }
        val base = wanted.substringBefore('-')
        TARGETS.firstOrNull { translatorTag(it[0]).substringBefore('-') == base }?.let { return it[2] }
        return runCatching { Locale.forLanguageTag(wanted).getDisplayLanguage(Locale.ENGLISH) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: wanted
    }

    /** The name of [tag] in the app's language, such as "Japanisch" for Japanese in German. */
    fun shownName(tag: String?): String {
        if (tag.isNullOrBlank()) return ""
        val english = languageName(tag)
        val app = Lang.tag()
        val shown = Lang.t(english)
        if (shown != english || app.startsWith("en")) return shown
        return Locale.forLanguageTag(translatorTag(tag)).getDisplayLanguage(Locale.forLanguageTag(app)).ifBlank { english }
    }

    // ---- pure logic (unit tested) ---------------------------------------------------------

    /**
     * The target as the translator names it: the app's languages carry regions ("pt-BR",
     * "en-US", "zh-TW") it mostly does not take; only Chinese and Portuguese keep theirs.
     */
    @JvmStatic
    fun translatorTag(tag: String): String {
        val t = tag.trim().replace('_', '-')
        if (t.isEmpty()) return "en"
        val lang = t.substringBefore('-').lowercase(Locale.ROOT)
        val region = t.substringAfter('-', "").uppercase(Locale.ROOT)
        return when (lang) {
            "zh" -> if (region == "TW" || region == "HK" || region == "HANT" || region == "MO") "zh-TW" else "zh-CN"
            "pt" -> if (region == "PT") "pt-PT" else "pt"
            "in" -> "id"
            "iw" -> "he"
            "nb", "nn" -> "no"
            "tl" -> "fil"
            else -> lang
        }
    }

    /** True when two language tags name the same language, ignoring regions except for Chinese. */
    @JvmStatic
    fun sameLanguage(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val x = translatorTag(a)
        val y = translatorTag(b)
        if (x.startsWith("zh") || y.startsWith("zh")) return x == y
        return x.substringBefore('-') == y.substringBefore('-')
    }

    /** True for a row that is not worth sending: empty, a note symbol or a placeholder. */
    internal fun skippable(line: String): Boolean {
        val t = line.trim()
        return t.isEmpty() || t == "♪" || t == "//" || t.all { !it.isLetterOrDigit() }
    }

    /**
     * Translates [lines] into [targetLang] with as few requests as possible: the rows worth
     * translating are joined with newlines and sent together, split into several requests only
     * when the text is longer than [MAX_REQUEST_CHARS]. Returns one entry per input line (empty
     * for skipped lines), or null when the translator lost the row boundaries or failed.
     */
    internal fun translateLines(
        lines: List<String>,
        targetLang: String,
        request: (String, String) -> Response?,
    ): Result? {
        if (lines.isEmpty()) return Result(emptyList(), null)
        val index = lines.indices.filter { !skippable(lines[it]) }
        if (index.isEmpty()) return Result(lines.map { "" }, null)
        val out = MutableList(lines.size) { "" }
        var detected: String? = null
        var cursor = 0
        for (chunk in chunks(index.map { lines[it].trim().replace('\n', ' ') })) {
            val response = request(chunk.joinToString("\n"), targetLang) ?: return null
            val parts = response.text.trimEnd('\r', '\n').split("\n").map { it.trim() }
            // A response with lost boundaries cannot be placed safely under timed lyric lines.
            if (parts.size != chunk.size || parts.any { it.isBlank() }) return null
            if (detected == null) detected = response.sourceLanguage
            for (part in parts) {
                out[index[cursor]] = part
                cursor++
            }
        }
        return Result(out, detected)
    }

    /** Splits [rows] into groups whose joined length stays under [MAX_REQUEST_CHARS]. */
    internal fun chunks(rows: List<String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        var current = ArrayList<String>()
        var length = 0
        for (row in rows) {
            if (current.isNotEmpty() && length + row.length + 1 > MAX_REQUEST_CHARS) {
                out += current
                current = ArrayList()
                length = 0
            }
            current += row
            length += row.length + 1
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** True when [translated] differs from [original]; identical rows are not shown twice. */
    @JvmStatic
    fun differs(original: String, translated: String?): Boolean {
        if (translated.isNullOrBlank()) return false
        val a = original.trim().lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        val b = translated.trim().lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        return a.isNotEmpty() && a != b
    }

    /** The lead line texts of [data] in order, as sent to the translator. */
    @JvmStatic
    fun leadTexts(data: JSONObject?): List<String> {
        val lines = data?.optJSONArray("lines") ?: return emptyList()
        return (0 until lines.length()).map { lines.optJSONObject(it)?.optString("text").orEmpty() }
    }

    /** A digest of [texts], so a stored translation is used only for the same lyrics. */
    @JvmStatic
    fun digest(texts: List<String>): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(texts.joinToString("\n").toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.substring(0, 20)
    }

    /** True when [data] carries a translation of its own in at least a third of its lines. */
    @JvmStatic
    fun hasFileTranslation(data: JSONObject?): Boolean {
        val lines = data?.optJSONArray("lines") ?: return false
        var text = 0
        var translated = 0
        for (i in 0 until lines.length()) {
            val line = lines.optJSONObject(i) ?: continue
            if (line.optString("text").isBlank()) continue
            text++
            if (line.optString("translation").isNotBlank()) translated++
        }
        return text > 0 && translated * 3 >= text
    }

    /**
     * Returns a copy of [shown] prepared for display: every line's `translation` is set from the
     * file's own translation when it is in [target] (or of unknown language), otherwise from
     * [stored] (a machine translation for these lyrics), and removed when translation is off.
     * A `translationInfo` entry tells the renderer where the translation came from.
     */
    @JvmStatic
    fun decorate(shown: JSONObject?, enabled: Boolean, target: String, stored: JSONObject?, state: String): JSONObject? {
        if (shown == null) return null
        val copy = LyricsJson.copyToLines(shown)
        val lines = copy.optJSONArray("lines") ?: return copy
        if (!enabled) {
            strip(lines)
            return copy
        }
        val fileLang = copy.optString("translationLang")
        val useFile = hasFileTranslation(copy) && (fileLang.isEmpty() || sameLanguage(fileLang, target))
        val info = JSONObject().put("to", target)
        if (useFile) {
            for (i in 0 until lines.length()) {
                val line = lines.optJSONObject(i) ?: continue
                if (!differs(line.optString("text"), line.optString("translation"))) line.remove("translation")
            }
            info.put("state", "file").put("from", "").put("service", copy.optString("source"))
            if (fileLang.isNotEmpty()) info.put("to", fileLang)
            return copy.put("translationInfo", info)
        }
        strip(lines)
        if (stored != null && stored.optString("digest") == digest(leadTexts(shown))) {
            val from = stored.optString("from")
            if (stored.optBoolean("same") || sameLanguage(from, target)) {
                info.put("state", "same").put("from", from)
                return copy.put("translationInfo", info)
            }
            val rows = stored.optJSONArray("lines") ?: JSONArray()
            for (i in 0 until lines.length()) {
                val line = lines.optJSONObject(i) ?: continue
                val translated = rows.optString(i)
                if (differs(line.optString("text"), translated)) line.put("translation", translated)
            }
            info.put("state", "machine").put("from", from).put("service", SERVICE)
            return copy.put("translationInfo", info)
        }
        info.put("state", state)
        return copy.put("translationInfo", info)
    }

    /**
     * A short sentence for the lyrics credits describing [info] (the `translationInfo` entry
     * added by [decorate]), or an empty string when there is nothing to say.
     */
    @JvmStatic
    fun note(info: JSONObject?): String {
        if (info == null) return ""
        val from = shownName(info.optString("from"))
        val to = shownName(info.optString("to"))
        return when (info.optString("state")) {
            "machine" -> if (from.isNotEmpty()) Lang.format("Translated from {} by {}", from, SERVICE) else Lang.format("Translated by {}", SERVICE)
            "file" -> info.optString("service").let { if (it.isNotEmpty()) "Translation from $it" else "Translation from the lyrics file" }
            "same" -> if (to.isNotEmpty()) Lang.format("These lyrics are already in {}", to) else ""
            "loading" -> "Translating the lyrics…"
            "failed" -> "Translation is unavailable right now. It will be tried again."
            "off" -> "Online translation is off in Lyrics settings › Text"
            else -> ""
        }
    }

    private fun strip(lines: JSONArray) {
        for (i in 0 until lines.length()) lines.optJSONObject(i)?.remove("translation")
    }

    /** Parses the JSON array answer of the translation endpoint. */
    internal fun parseResponse(body: String): Response? {
        val root = runCatching { JSONArray(body) }.getOrNull() ?: return null
        val chunks = root.optJSONArray(0) ?: return null
        val text = buildString {
            for (i in 0 until chunks.length()) {
                val piece = chunks.optJSONArray(i)?.opt(0)
                if (piece is String) append(piece)
            }
        }
        if (text.isBlank()) return null
        val source = root.opt(2) as? String
        return Response(text, source?.takeIf { it.isNotBlank() })
    }

    // ---- storage and requests -------------------------------------------------------------

    private fun cacheFile(context: Context, key: String, target: String): File {
        val name = MessageDigest.getInstance("SHA-1").digest("$key|$target".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, CACHE_DIR), "$name.json")
    }

    /** The stored machine translation of [key] into [target], or null. Reads from disk once. */
    @JvmStatic
    fun stored(context: Context, key: String, target: String): JSONObject? {
        if (key.isEmpty()) return null
        val memoryKey = "$key|$target"
        synchronized(memory) { memory[memoryKey]?.let { return it } }
        val file = cacheFile(context, key, target)
        if (!file.exists()) return null
        val json = runCatching { JSONObject(String(AtomicFile(file).readFully(), StandardCharsets.UTF_8)) }.getOrNull()
            ?.takeIf { it.optInt("schema") == SCHEMA } ?: return null
        synchronized(memory) { memory[memoryKey] = json }
        return json
    }

    /** True while a translation of [key] into [target] is being requested. */
    @JvmStatic
    fun pending(key: String, target: String): Boolean = synchronized(inFlight) { "$key|$target" in inFlight }

    /** True when the last request for [key] failed recently. */
    @JvmStatic
    fun failedRecently(key: String, target: String): Boolean = synchronized(failures) {
        val at = failures["$key|$target"] ?: return false
        System.currentTimeMillis() - at < RETRY_AFTER_FAILURE_MS
    }

    /**
     * The lyrics of [key] prepared for display (see [decorate]), reading the stored machine
     * translation and the settings from [context].
     */
    @JvmStatic
    fun shown(context: Context, key: String, data: JSONObject?): JSONObject? {
        if (data == null) return null
        val on = enabled(context)
        if (!on) return decorate(data, false, "", null, "")
        val target = target(context)
        val stored = stored(context, key, target)
        val state = when {
            pending(key, target) -> "loading"
            failedRecently(key, target) -> "failed"
            !onlineAllowed(context) -> "off"
            else -> "none"
        }
        return decorate(data, true, target, stored, state)
    }

    /**
     * Requests a machine translation of [data] for [key] when translation is on, online
     * translation is allowed, the file has no usable translation and none is stored yet. Runs
     * [ready] on the main thread when the state changed (a translation arrived or failed).
     */
    @JvmStatic
    fun ensure(context: Context, key: String, data: JSONObject?, ready: Runnable?) {
        if (data == null || key.isEmpty() || !enabled(context) || !onlineAllowed(context)) return
        val target = target(context)
        val fileLang = data.optString("translationLang")
        if (hasFileTranslation(data) && (fileLang.isEmpty() || sameLanguage(fileLang, target))) return
        val texts = leadTexts(data)
        if (texts.none { !skippable(it) }) return
        val digest = digest(texts)
        val existing = stored(context, key, target)
        if (existing != null && existing.optString("digest") == digest) return
        if (failedRecently(key, target) || !online(context)) return
        val flight = "$key|$target"
        synchronized(inFlight) { if (!inFlight.add(flight)) return }
        val app = context.applicationContext
        main.post { ready?.run() }
        work.execute {
            var ok = false
            try {
                val result = translateLines(texts, target, ::request)
                if (result != null) {
                    val same = sameLanguage(result.sourceLanguage, target)
                    val json = JSONObject().put("schema", SCHEMA).put("key", key).put("to", target)
                        .put("from", result.sourceLanguage.orEmpty()).put("same", same).put("digest", digest)
                        .put("lines", JSONArray(result.lines)).put("savedAt", System.currentTimeMillis())
                    save(app, key, target, json)
                    synchronized(memory) { memory[flight] = json }
                    ok = true
                    Log.i(TAG, "Translated ${texts.size} lines into $target from ${result.sourceLanguage} same=$same")
                }
            } catch (error: Throwable) {
                Log.w(TAG, "Translation failed: ${error.javaClass.simpleName}")
            } finally {
                synchronized(inFlight) { inFlight.remove(flight) }
                if (!ok) synchronized(failures) { failures[flight] = System.currentTimeMillis() }
                main.post { ready?.run() }
            }
        }
    }

    /** Forgets recent failures so the next [ensure] tries again. */
    @JvmStatic
    fun retry() = synchronized(failures) { failures.clear() }

    private fun save(context: Context, key: String, target: String, json: JSONObject) {
        val file = cacheFile(context, key, target)
        val dir = file.parentFile ?: return
        if (!dir.exists() && !dir.mkdirs()) return
        val atomic = AtomicFile(file)
        val out = runCatching { atomic.startWrite() }.getOrNull() ?: return
        try {
            out.write(json.toString().toByteArray(StandardCharsets.UTF_8))
            atomic.finishWrite(out)
        } catch (error: Throwable) {
            atomic.failWrite(out)
        }
        trim(dir)
    }

    private fun trim(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= CACHE_LIMIT) return
        files.sortedBy { it.lastModified() }.take(files.size - CACHE_LIMIT).forEach { it.delete() }
    }

    /** Removes every stored translation and returns the number of files deleted. */
    @JvmStatic
    fun clear(context: Context): Int {
        synchronized(memory) { memory.clear() }
        val files = File(context.filesDir, CACHE_DIR).listFiles() ?: return 0
        return files.count { it.delete() }
    }

    private fun online(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = com.music.spotui.net.ActiveNetwork.capabilities(manager)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    /** Translates one piece of text into [targetLang]; used for short texts such as notices. */
    internal fun translateText(text: String, targetLang: String): Response? = request(text, targetLang)

    /** Sends [text] to the public translation endpoint with a form body, as UTF-8. */
    private fun request(text: String, targetLang: String): Response? {
        val address = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&tl=" +
            URLEncoder.encode(translatorTag(targetLang), "UTF-8")
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 15_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        return try {
            connection.outputStream.use { it.write(("q=" + URLEncoder.encode(text, "UTF-8")).toByteArray(StandardCharsets.UTF_8)) }
            if (connection.responseCode !in 200..299) {
                Log.w(TAG, "Translator answered HTTP ${connection.responseCode}")
                return null
            }
            parseResponse(connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }
}
