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
package com.music.spotui.audiobook

import android.util.Log
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** An author of a LibriVox recording. */
data class LibriVoxAuthor(val first: String, val surname: String) {
    /** The author's full name, for display. */
    val name: String get() = listOf(first, surname).filter { it.isNotBlank() }.joinToString(" ")
}

/** One chapter (section) of a LibriVox recording with the address of its MP3 file. */
data class LibriVoxChapter(
    val number: Int,
    val title: String,
    val url: String,
    val durationMs: Long,
    val readers: List<String>,
)

/**
 * A LibriVox recording of a public-domain book. [chapters] is empty when only the summary was
 * requested (search results); [LibriVox.book] returns the full recording.
 */
data class LibriVoxBook(
    val id: String,
    val title: String,
    val authors: List<LibriVoxAuthor>,
    val description: String,
    val language: String,
    val totalSeconds: Long,
    val archiveUrl: String,
    val pageUrl: String,
    val textUrl: String,
    val chapters: List<LibriVoxChapter> = emptyList(),
) {
    /**
     * The Internet Archive item name, from [archiveUrl] or, when the catalog gave none, from the
     * chapter addresses.
     */
    val archiveItem: String get() =
        LibriVox.archiveItem(archiveUrl).ifBlank { chapters.firstNotNullOfOrNull { LibriVox.archiveItem(it.url).ifBlank { null } }.orEmpty() }

    /** The recording's cover picture as the Internet Archive serves it, or "" when unknown. */
    val cover: String get() = archiveItem.takeIf { it.isNotBlank() }?.let { "https://archive.org/services/img/$it" }.orEmpty()

    /** The distinct readers of the recording, in chapter order. */
    val readers: List<String> get() = chapters.flatMap { it.readers }.distinct()

    /** The authors' names joined for display. */
    val authorLine: String get() = authors.joinToString(", ") { it.name }
}

/**
 * Reads the LibriVox catalog (`librivox.org/api/feed/audiobooks`). LibriVox volunteers record
 * public-domain books and the recordings are hosted by the Internet Archive; both are free to
 * use without an account.
 */
object LibriVox {
    private const val TAG = "SpotishitAudiobooks"

    /**
     * Gives the chapters of one book distinct numbers. A chapter is found by its number when it
     * is played and when its progress is read, and the book page keys its rows by it, so two
     * chapters with one number would play the same file and stop the page. A section without a
     * readable number is read as 0, and some recordings repeat a number. When any number repeats,
     * the chapters are numbered 1, 2, 3 in their listed order; otherwise the catalog's numbers are
     * kept, so stored progress still matches.
     */
    internal fun uniqueNumbers(chapters: List<LibriVoxChapter>): List<LibriVoxChapter> {
        if (chapters.mapTo(HashSet()) { it.number }.size == chapters.size) return chapters
        return chapters.mapIndexed { index, chapter -> chapter.copy(number = index + 1) }
    }
    private const val API = "https://librivox.org/api/feed/audiobooks/"
    private const val USER_AGENT = "Spotishit audiobook player"
    private const val SUMMARY_FIELDS = "{id,title,description,language,totaltimesecs,authors,url_iarchive,url_zip_file,url_librivox,url_text_source}"

    private val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** Thrown when the catalog could not be reached or answered with an error. */
    class Unavailable(message: String) : Exception(message)

    /**
     * Recordings whose title starts with [titlePrefix]. An empty list means the catalog has
     * none; a network failure throws [Unavailable].
     */
    fun searchTitle(titlePrefix: String): List<LibriVoxBook> =
        if (titlePrefix.isBlank()) emptyList() else query("title=" + encode("^$titlePrefix") + "&limit=50")

    /** Recordings of books by the author with [surname]. */
    fun searchAuthor(surname: String): List<LibriVoxBook> =
        if (surname.isBlank()) emptyList() else query("author=" + encode(surname) + "&limit=100")

    /** The full recording [id] with its chapters, or null when the catalog has no such recording. */
    fun book(id: String): LibriVoxBook? {
        val url = API + "?id=" + encode(id) + "&format=json&extended=1"
        return get(url)?.let { parseBooks(it).firstOrNull() }
    }

    private fun query(params: String): List<LibriVoxBook> {
        val url = API + "?" + params + "&format=json&fields=" + encode(SUMMARY_FIELDS)
        return get(url)?.let(::parseBooks).orEmpty()
    }

    /** The answer body, or null when the catalog has no result (it answers 404 then). */
    private fun get(url: String): String? {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 404) return null
                if (!response.isSuccessful) throw Unavailable("LibriVox HTTP ${response.code}")
                return response.body.string()
            }
        } catch (error: java.io.IOException) {
            Log.w(TAG, "LibriVox request failed: ${error.message}")
            throw Unavailable(error.message ?: "network error")
        }
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Parses a catalog answer. Unknown or malformed entries are skipped. */
    internal fun parseBooks(json: String): List<LibriVoxBook> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val books = root.optJSONArray("books") ?: return emptyList()
        return (0 until books.length()).mapNotNull { i -> books.optJSONObject(i)?.let(::parseBook) }
    }

    private fun parseBook(o: JSONObject): LibriVoxBook? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val title = o.optString("title").trim().takeIf { it.isNotBlank() } ?: return null
        val authors = o.optJSONArray("authors").objects().map {
            LibriVoxAuthor(it.optString("first_name").trim(), it.optString("last_name").trim())
        }
        val chapters = o.optJSONArray("sections").objects().mapNotNull { section ->
            val url = secure(section.optString("listen_url"))
            if (url.isBlank()) return@mapNotNull null
            LibriVoxChapter(
                number = section.optString("section_number").toIntOrNull() ?: 0,
                title = section.optString("title").trim(),
                url = url,
                durationMs = (section.optString("playtime").toLongOrNull() ?: 0L) * 1000L,
                readers = section.optJSONArray("readers").objects().mapNotNull {
                    it.optString("display_name").trim().takeIf { name -> name.isNotBlank() }
                },
            )
        }.sortedBy { it.number }.let(::uniqueNumbers)
        return LibriVoxBook(
            id = id,
            title = title,
            authors = authors,
            description = plainText(o.optString("description")),
            language = o.optString("language").trim(),
            totalSeconds = o.optLong("totaltimesecs", 0L),
            // The catalog no longer fills url_iarchive for most recordings; the item name is also
            // part of the address of the recording's ZIP file.
            archiveUrl = secure(o.optString("url_iarchive")).takeIf { archiveItem(it).isNotBlank() }
                ?: archiveItem(o.optString("url_zip_file")).takeIf { it.isNotBlank() }?.let { "https://archive.org/details/$it" }
                ?: "",
            pageUrl = secure(o.optString("url_librivox")),
            textUrl = secure(o.optString("url_text_source")),
            chapters = chapters,
        )
    }

    /**
     * The Internet Archive item name in an archive.org address: the part after `/details/`,
     * `/download/` or `/compress/`. Empty for any other address.
     */
    internal fun archiveItem(url: String): String {
        val path = url.trim().substringAfter("archive.org/", "")
        for (prefix in listOf("details/", "download/", "compress/")) {
            if (path.startsWith(prefix)) return path.removePrefix(prefix).substringBefore('/').substringBefore('?').trim()
        }
        return ""
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /**
     * [url] over HTTPS, with the Internet Archive's `www.` host shortened (it redirects there
     * anyway).
     */
    internal fun secure(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isBlank() || trimmed == "null") return ""
        return trimmed.replaceFirst(Regex("^http://"), "https://")
            .replaceFirst("https://www.archive.org/", "https://archive.org/")
    }

    /** [html] as plain text: tags removed and common entities decoded. */
    internal fun plainText(html: String): String =
        html.replace(Regex("(?i)<br\\s*/?>|</p>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            .replace(Regex("[ \t]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
}
