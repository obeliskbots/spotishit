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
package com.music.spotui.podcast.npv

import com.metrolist.spotify.HtmlEntities
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** How the lines of a [Transcript] are timed. */
enum class TranscriptTiming {
    /** Each line has the time of every word or syllable, so the read-along follows each word. */
    WORDS,

    /** Each line has only its start time; words are lit in proportion to the time the line lasts. */
    LINES,

    /** No times: the text is shown without following the episode. */
    NONE,
}

/** What a [TranscriptLine] holds. */
enum class TranscriptKind { TEXT, TITLE, MUSIC }

/** One timed part of a line: from [startMs], [chars] more characters are spoken. */
data class WordMark(val startMs: Long, val chars: Int)

/**
 * One line of an episode transcript: a spoken sentence, a section title, or a caption for music
 * playing in the episode. [marks] are the word times of a sentence when the transcript has them.
 */
data class TranscriptLine(
    val startMs: Long,
    val text: String,
    val kind: TranscriptKind = TranscriptKind.TEXT,
    val marks: List<WordMark> = emptyList(),
)

/** The read-along transcript of an episode, in order of time. */
data class Transcript(
    val lines: List<TranscriptLine>,
    val timing: TranscriptTiming,
    val language: String = "",
) {
    /** The spoken lines and music captions, without section titles. */
    val spoken: List<TranscriptLine> = lines.filter { it.kind != TranscriptKind.TITLE }

    /** The index in [spoken] of the line playing at [positionMs], or -1 before the first line. */
    fun activeIndex(positionMs: Long): Int {
        if (timing == TranscriptTiming.NONE || spoken.isEmpty()) return -1
        var lo = 0
        var hi = spoken.lastIndex
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (spoken[mid].startMs <= positionMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    /**
     * How many characters of the line at [index] in [spoken] are already spoken at [positionMs].
     * With word times this follows them; with line times it moves through the line at an even
     * pace until the next line starts, stopping at word ends.
     */
    fun spokenChars(index: Int, positionMs: Long): Int {
        val line = spoken.getOrNull(index) ?: return 0
        if (positionMs < line.startMs) return 0
        return when (timing) {
            TranscriptTiming.NONE -> 0
            TranscriptTiming.WORDS -> if (line.marks.isEmpty()) line.text.length else {
                var count = 0
                for (mark in line.marks) {
                    if (positionMs < mark.startMs) break
                    count += mark.chars
                }
                count.coerceAtMost(line.text.length)
            }
            TranscriptTiming.LINES -> {
                val end = spoken.getOrNull(index + 1)?.startMs ?: (line.startMs + line.text.length * 60L)
                val span = (end - line.startMs).coerceAtLeast(1L)
                val raw = (line.text.length * (positionMs - line.startMs) / span).toInt().coerceIn(0, line.text.length)
                wordEnd(line.text, raw)
            }
        }
    }

    private fun wordEnd(text: String, at: Int): Int {
        if (at <= 0 || at >= text.length) return at
        var end = at
        while (end < text.length && !text[end].isWhitespace()) end++
        return end
    }
}

/** One chapter of an episode, from [startMs] until [endMs]. */
data class Chapter(val title: String, val startMs: Long, val endMs: Long)

/** The author of a comment or reply: a listener or the show itself. */
data class CommentAuthor(val name: String, val image: String, val isShow: Boolean, val uri: String)

/** A reply to a comment. */
data class CommentReply(
    val uri: String,
    val text: String,
    val author: CommentAuthor,
    val createdIso: String,
    val reactions: Int,
    val myReaction: String?,
)

/** A listener comment on an episode, with the first replies. */
data class EpisodeComment(
    val uri: String,
    val text: String,
    val author: CommentAuthor,
    val createdIso: String,
    val pinned: Boolean,
    val reactions: Int,
    val myReaction: String?,
    val replies: List<CommentReply>,
    val replyCount: Int,
    val sensitive: Boolean,
)

/**
 * Whether the account may comment on an episode, as the comments page reports it. [HIDDEN]
 * means the show has no comments section; the restricted values come with a reason.
 */
enum class CommentAccess { OPEN, HIDDEN, DISABLED, NEW_ACCOUNT, ALREADY_COMMENTED, RESTRICTED }

/** One page of comments on an episode. */
data class CommentPage(
    val comments: List<EpisodeComment>,
    val total: Int,
    val nextToken: String?,
    val access: CommentAccess,
)

/** One page of replies to a comment. */
data class ReplyPage(val replies: List<CommentReply>, val total: Int, val nextToken: String?)

/**
 * Turns the service's JSON for episode transcripts, chapters and comments into the models above.
 * Every parser returns null or an empty list for data it does not recognise, so a missing part
 * hides its section instead of failing the whole page.
 */
object EpisodeParsers {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
    private fun JsonObject.at(path: String): JsonElement? {
        var node: JsonElement? = this
        for (key in path.split('.')) node = (node as? JsonObject)?.get(key) ?: return null
        return node?.takeIf { it !is JsonNull }
    }
    private fun JsonObject.str(path: String): String? = (at(path) as? JsonPrimitive)?.takeIf { it.isString || it.longOrNull != null }?.content
    private fun JsonObject.long(path: String): Long? = (at(path) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.content.toLongOrNull() }
    private fun JsonObject.bool(path: String): Boolean = (at(path) as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.list(path: String): List<JsonObject> = at(path).arr()?.mapNotNull { it.obj() }.orEmpty()

    /** A value stored under [key] itself, for keys that contain dots, as list attributes do. */
    private fun JsonObject.literalLong(key: String): Long? =
        (get(key) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.content.toLongOrNull() }
    private fun JsonObject.literalStr(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun parse(text: String?): JsonObject? = text?.let { runCatching { json.parseToJsonElement(it).obj() }.getOrNull() }

    /** The parts of the transcript's JSON that are used. */
    @Serializable
    private class TranscriptBody(
        @Serializable(with = Sections::class) val section: List<TranscriptLine>? = null,
        val timeSyncedStatus: JsonPrimitive? = null,
        val language: JsonPrimitive? = null,
    )

    /**
     * Turns each section into its line as soon as it is read. The transcript of a long episode names
     * the time of every word, tens of thousands of them, and its whole JSON as a tree takes many
     * times the memory of the lines.
     */
    private object Sections : KSerializer<List<TranscriptLine>> {
        override val descriptor: SerialDescriptor = ListSerializer(JsonElement.serializer()).descriptor

        override fun deserialize(decoder: Decoder): List<TranscriptLine> = decoder.decodeStructure(descriptor) {
            val lines = ArrayList<TranscriptLine>()
            while (true) {
                val index = decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                decodeSerializableElement(descriptor, index, JsonElement.serializer()).obj()?.let(::line)?.let(lines::add)
            }
            lines
        }

        override fun serialize(encoder: Encoder, value: List<TranscriptLine>) = error("Transcripts are only read")
    }

    /** The line that [section] of a transcript describes, or null when it has no text. */
    private fun line(section: JsonObject): TranscriptLine? {
        val start = section.long("startMs") ?: section.long("text.sentence.startMs") ?: 0L
        val sentence = section.at("text.sentence").obj()
        val title = section.str("title.title")
        val music = section.str("musicClosedCaption.text")
        return when {
            sentence != null -> {
                val text = sentence.str("text").orEmpty().trim()
                if (text.isEmpty()) return null
                val marks = sentence.list("highlight").mapNotNull { mark ->
                    val at = mark.long("startMs") ?: return@mapNotNull null
                    WordMark(at, (mark.long("numChars") ?: 0L).toInt().coerceAtLeast(0))
                }
                TranscriptLine(sentence.long("startMs")?.takeIf { it > 0 } ?: start, text, TranscriptKind.TEXT, marks)
            }
            !title.isNullOrBlank() -> TranscriptLine(start, title.trim(), TranscriptKind.TITLE)
            !music.isNullOrBlank() -> TranscriptLine(start, music.trim(), TranscriptKind.MUSIC)
            else -> null
        }
    }

    /**
     * The read-along transcript from `transcript-read-along/v2` JSON: a `section` list in which
     * each entry has a `startMs` and one of `text.sentence` (with `text` and `highlight` word
     * marks), `title.title` or `musicClosedCaption.text`. `timeSyncedStatus` names the timing.
     */
    fun transcript(body: String?): Transcript? {
        val root = body?.let { runCatching { json.decodeFromString(TranscriptBody.serializer(), it) }.getOrNull() } ?: return null
        val lines = root.section.orEmpty().sortedBy { it.startMs }
        if (lines.none { it.kind == TranscriptKind.TEXT }) return null
        val status = root.timeSyncedStatus?.content.orEmpty()
        val timing = when (status) {
            "SYLLABLE_SYNCED", "2" -> TranscriptTiming.WORDS
            "SENTENCE_SYNCED", "3" -> TranscriptTiming.LINES
            "STATIC", "1" -> TranscriptTiming.NONE
            else -> when {
                lines.any { it.marks.isNotEmpty() } -> TranscriptTiming.WORDS
                lines.map { it.startMs }.distinct().size > 1 -> TranscriptTiming.LINES
                else -> TranscriptTiming.NONE
            }
        }
        return Transcript(lines, timing, root.language?.contentOrNull.orEmpty())
    }

    /**
     * Chapters from the context resolver's JSON for an episode's chapter list. Each entry carries
     * `chapter.start_position_in_milliseconds` and `chapter.end_position_in_milliseconds` in its
     * `metadata` (the web player reads the same keys as list attributes) and a title.
     */
    fun chaptersFromList(body: String?, durationMs: Long): List<Chapter> {
        val root = parse(body) ?: return emptyList()
        // Context pages list their entries as `tracks`; other list responses use `items`.
        val items = root.list("pages").flatMap { it.list("tracks") + it.list("items") }
            .ifEmpty { root.list("tracks") + root.list("items") }
        val found = items.mapNotNull { item ->
            val attrs = item.at("metadata").obj() ?: item.at("formatListAttributes").obj() ?: item.at("attributes").obj() ?: item
            val start = attrs.literalLong("chapter.start_position_in_milliseconds") ?: return@mapNotNull null
            val end = attrs.literalLong("chapter.end_position_in_milliseconds")
            val title = attrs.literalStr("title") ?: attrs.literalStr("chapter.title") ?: attrs.literalStr("name")
                ?: item.literalStr("title") ?: item.literalStr("name")
            Triple(start, end, title?.trim().orEmpty())
        }.sortedBy { it.first }
        return close(found, durationMs)
    }

    private val stamp = Regex("""\(?\b((?:\d{1,2}:)?\d{1,2}:\d{2})\b\)?""")

    /**
     * Chapters from timestamps in an episode description, such as "00:00 Intro" or
     * "Topic - 12:34", one per line. At least three timestamps in rising order are needed, and
     * none may lie past the end of the episode, so a time mentioned in passing is not taken for a
     * list of chapters.
     */
    fun chaptersFromDescription(description: String, durationMs: Long): List<Chapter> {
        val text = HtmlEntities.decode(
            description.replace(Regex("(?i)<br\\s*/?>|</p>"), "\n").replace(Regex("<[^>]+>"), ""),
        )
        val found = mutableListOf<Triple<Long, Long?, String>>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val match = stamp.find(line) ?: continue
            val atStart = match.range.first <= 2
            val atEnd = match.range.last >= line.length - 2
            if (!atStart && !atEnd) continue
            val ms = clockMs(match.groupValues[1]) ?: continue
            val title = (if (atStart) line.substring(match.range.last + 1) else line.substring(0, match.range.first))
                .trim().trim('-', '–', '—', '|', ':', '.', ')', '(', '•', ' ').trim()
            if (title.isEmpty()) continue
            found += Triple(ms, null, title)
        }
        if (found.size < 3) return emptyList()
        if (found.zipWithNext().any { (a, b) -> b.first <= a.first }) return emptyList()
        if (durationMs > 0 && found.last().first >= durationMs) return emptyList()
        return close(found, durationMs)
    }

    /** "1:02:03" or "12:34" in milliseconds, or null when it is not a time. */
    internal fun clockMs(value: String): Long? {
        val parts = value.split(':').map { it.toIntOrNull() ?: return null }
        if (parts.drop(1).any { it >= 60 }) return null
        val seconds = parts.fold(0L) { acc, p -> acc * 60 + p }
        return seconds * 1000
    }

    private fun close(found: List<Triple<Long, Long?, String>>, durationMs: Long): List<Chapter> =
        found.mapIndexed { i, (start, end, title) ->
            val next = found.getOrNull(i + 1)?.first
            val stop = end?.takeIf { it > start } ?: next ?: durationMs.takeIf { it > start } ?: start
            Chapter(title.ifEmpty { "Chapter ${i + 1}" }, start, stop)
        }

    private fun author(node: JsonObject?): CommentAuthor {
        val data = node?.at("data").obj()
        val show = node?.str("__typename") == "PodcastResponseWrapper" || data?.str("__typename") == "Podcast"
        val sources = (data?.list("avatar.sources").orEmpty() + data?.list("coverArt.sources").orEmpty())
        val image = sources.maxByOrNull { it.long("width") ?: 0L }?.str("url").orEmpty()
        return CommentAuthor(data?.str("name").orEmpty(), image, show, data?.str("uri").orEmpty())
    }

    private fun reply(node: JsonObject): CommentReply? {
        val uri = node.str("uri") ?: return null
        return CommentReply(
            uri = uri,
            text = node.str("replyString").orEmpty(),
            author = author(node.at("author").obj()),
            createdIso = node.str("createDate.isoString").orEmpty(),
            reactions = (node.long("reactionsMetadata.numberOfReactions") ?: 0L).toInt(),
            myReaction = node.str("reactionsMetadata.usersReactionUnicode")?.takeIf { it.isNotEmpty() },
        )
    }

    private fun access(value: String?): CommentAccess = when (value) {
        null, "", "ELIGIBILITY_STATUS_UNRESTRICTED", "ELIGIBILITY_STATUS_UNSPECIFIED" -> CommentAccess.OPEN
        "ELIGIBILITY_STATUS_HIDDEN" -> CommentAccess.HIDDEN
        "ELIGIBILITY_STATUS_DISABLED" -> CommentAccess.DISABLED
        "ELIGIBILITY_STATUS_NEW_USER_ACCOUNT" -> CommentAccess.NEW_ACCOUNT
        "ELIGIBILITY_STATUS_ALREADY_COMMENTED" -> CommentAccess.ALREADY_COMMENTED
        else -> CommentAccess.RESTRICTED
    }

    /** A page of comments from `getCommentsForEntity`: `data.comments[0]` of type `CommentPage`. */
    fun comments(root: JsonObject?): CommentPage? {
        val page = root?.at("data.comments").arr()?.firstOrNull().obj() ?: return null
        if (page.str("__typename") != "CommentPage") return null
        val items = page.list("items").mapNotNull { item ->
            val uri = item.str("uri") ?: return@mapNotNull null
            EpisodeComment(
                uri = uri,
                text = item.str("commentString").orEmpty(),
                author = author(item.at("author").obj()),
                createdIso = item.str("createDate.isoString").orEmpty(),
                pinned = item.bool("isPinned"),
                reactions = (item.long("reactionsMetadata.numberOfReactions") ?: 0L).toInt(),
                myReaction = item.str("reactionsMetadata.usersReactionUnicode")?.takeIf { it.isNotEmpty() },
                replies = item.list("replies").mapNotNull(::reply),
                replyCount = (item.long("numberOfRepliesWithThreads") ?: item.list("replies").size.toLong()).toInt(),
                sensitive = item.bool("isSensitive"),
            )
            // The comment list keys its rows by uri, so a comment named twice (for example
            // pinned and also listed) is kept once.
        }.distinctBy { it.uri }
        return CommentPage(
            comments = items,
            total = (page.long("totalCount") ?: items.size.toLong()).toInt(),
            nextToken = page.str("nextPageToken")?.takeIf { it.isNotEmpty() },
            access = access(page.str("eligibilityStatus")),
        )
    }

    /** A page of replies from `getReplies`: `data.commentReplies[0]` of type `CommentReplyPage`. */
    fun replies(root: JsonObject?): ReplyPage? {
        val page = root?.at("data.commentReplies").arr()?.firstOrNull().obj() ?: return null
        if (page.str("__typename") != "CommentReplyPage") return null
        val items = page.list("items").mapNotNull(::reply)
        return ReplyPage(items, (page.long("totalCount") ?: items.size.toLong()).toInt(), page.str("nextPageToken")?.takeIf { it.isNotEmpty() })
    }

    /** The show of an episode from `queryNpvEpisode`: `data.episodeUnionV2.podcastV2.data`. */
    fun npvShow(root: JsonObject?): NpvShow? {
        val episode = root?.at("data.episodeUnionV2").obj() ?: return null
        val show = episode.at("podcastV2.data").obj() ?: return null
        val uri = show.str("uri") ?: return null
        val cover = show.list("coverArt.sources").maxByOrNull { it.long("width") ?: 0L }?.str("url").orEmpty()
        return NpvShow(
            id = uri.substringAfterLast(':'),
            name = show.str("name").orEmpty(),
            publisher = show.str("publisher.name").orEmpty(),
            description = plain(show.str("htmlDescription").orEmpty()),
            cover = cover,
            episodeDescription = plain(episode.str("htmlDescription").orEmpty()),
            episodeHtml = episode.str("htmlDescription").orEmpty(),
        )
    }

    /** Plain text from a short HTML description: line breaks kept, tags removed, entities decoded. */
    fun plain(html: String): String {
        if (html.isEmpty()) return ""
        val text = html.replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("(?i)</p>\\s*"), "\n\n").replace(Regex("<[^>]+>"), "")
        return HtmlEntities.decode(text).replace(Regex("\n{3,}"), "\n\n").trim()
    }
}

/** The show of the playing episode, as the Now Playing query reports it. */
data class NpvShow(
    val id: String,
    val name: String,
    val publisher: String,
    val description: String,
    val cover: String,
    val episodeDescription: String,
    /** The episode's description as the service sends it, with its links. */
    val episodeHtml: String = "",
)
