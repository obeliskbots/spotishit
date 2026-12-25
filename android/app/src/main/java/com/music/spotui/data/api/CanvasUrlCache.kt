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

package com.music.spotui.data.api

/**
 * Canvas video URLs looked up for tracks, kept for the life of the process.
 *
 * An answer is kept whether it is a URL or a confirmed absence (null). A lookup that fails throws,
 * and nothing is kept for it, so the next request for that track asks again. At most [limit]
 * tracks are kept; the one used longest ago is dropped first.
 */
internal class CanvasUrlCache(private val limit: Int) {
    /** The [url] of a track's Canvas, or null for a track that has none. */
    class Answer(val url: String?)

    private val answers = object : LinkedHashMap<String, Answer>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Answer>?): Boolean = size > limit
    }

    /**
     * The kept answer for [trackId], or the result of [fetch], which is kept when it returns. An
     * exception from [fetch] reaches the caller and leaves nothing behind.
     */
    suspend fun lookup(trackId: String, fetch: suspend () -> String?): String? {
        kept(trackId)?.let { return it.url }
        val url = fetch()
        synchronized(answers) { answers[trackId] = Answer(url) }
        return url
    }

    /** The kept answer for [trackId], or null when nobody has asked yet. */
    fun kept(trackId: String): Answer? = synchronized(answers) { answers[trackId] }

    /** The number of tracks with a kept answer. */
    val size: Int get() = synchronized(answers) { answers.size }

    companion object {
        /** The process-wide cache used for Now Playing. */
        val shared = CanvasUrlCache(256)

        private val IMAGE_EXTENSION = Regex("\\.(jpe?g|png|webp|gif|heic|avif)$", RegexOption.IGNORE_CASE)

        /**
         * True when [url] names a Canvas video. The Canvas service also answers with still
         * pictures for some tracks (for example `https://i.scdn.co/image/<id>`, or an upload
         * under an `/image/` path). The video player cannot open those, so Now Playing would
         * wait for a first video frame that never comes; they are treated as no Canvas and the
         * album cover is shown.
         */
        fun isVideo(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
            val host = parsed.host?.lowercase().orEmpty()
            val path = parsed.path?.lowercase().orEmpty()
            if (host == "i.scdn.co" || host.startsWith("image-cdn")) return false
            if (path.contains("/image/") || path.startsWith("/image")) return false
            return !IMAGE_EXTENSION.containsMatchIn(path)
        }
    }
}
