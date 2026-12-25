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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the parsers that read episode transcripts, chapters, comments and show data. */
class EpisodeParsersTest {

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun wordTimedTranscriptFollowsEachWord() {
        val body = """
            {"language":"en","timeSyncedStatus":"SYLLABLE_SYNCED","section":[
              {"startMs":"0","title":{"title":"Intro"}},
              {"startMs":"1000","text":{"sentence":{"startMs":"1000","text":"Hello there friend",
                "highlight":[{"startMs":"1000","numChars":6},{"startMs":"1500","numChars":6},{"startMs":"2000","numChars":6}]}}},
              {"startMs":"3000","musicClosedCaption":{"endMs":"5000","text":"Upbeat music"}},
              {"startMs":"5000","text":{"sentence":{"startMs":"5000","text":"Second line"}}}
            ]}
        """.trimIndent()
        val transcript = EpisodeParsers.transcript(body)!!
        assertEquals(TranscriptTiming.WORDS, transcript.timing)
        assertEquals("en", transcript.language)
        assertEquals(4, transcript.lines.size)
        assertEquals(3, transcript.spoken.size)
        assertEquals(TranscriptKind.MUSIC, transcript.spoken[1].kind)
        assertEquals(-1, transcript.activeIndex(500))
        assertEquals(0, transcript.activeIndex(1200))
        assertEquals(6, transcript.spokenChars(0, 1200))
        assertEquals(12, transcript.spokenChars(0, 1700))
        assertEquals(18, transcript.spokenChars(0, 2600))
        assertEquals(1, transcript.activeIndex(3100))
        assertEquals(2, transcript.activeIndex(99_000))
        // A line without word marks counts as spoken once it starts.
        assertEquals("Second line".length, transcript.spokenChars(2, 5100))
        assertEquals(0, transcript.spokenChars(2, 4900))
    }

    /** What the reader does not know must not cost the listener the rest of the transcript. */
    @Test
    fun sectionsThatAreNotUnderstoodAreLeftOut() {
        val body = """
            {"version":1,"timeSyncedStatus":2,"language":null,"section":[
              null, "a string", {"startMs":"10","title":"not an object"},
              {"startMs":"3000.0","fallback":true,"text":{"sentence":{"text":"Later","highlight":[{"numChars":2},{"startMs":3100,"numChars":"5"}]}}},
              {"startMs":2000,"text":{"sentence":{"text":"Earlier","highlight":null}}},
              {"startMs":4000,"text":{"sentence":{"text":"  "}}}
            ]}
        """.trimIndent()
        val transcript = EpisodeParsers.transcript(body)!!
        assertEquals(listOf("Earlier", "Later"), transcript.lines.map { it.text })
        assertEquals(TranscriptTiming.WORDS, transcript.timing)
        assertEquals(listOf(WordMark(3100, 5)), transcript.lines[1].marks)
        assertEquals("", transcript.language)
        for (nothing in listOf(null, "", "[]", "not json", "{}", """{"section":{}}""", """{"section":null}""")) {
            assertNull(nothing, EpisodeParsers.transcript(nothing))
        }
    }

    @Test
    fun lineTimedTranscriptMovesThroughWholeWords() {
        val body = """
            {"timeSyncedStatus":"SENTENCE_SYNCED","section":[
              {"startMs":0,"text":{"sentence":{"startMs":0,"text":"one two three four"}}},
              {"startMs":4000,"text":{"sentence":{"startMs":4000,"text":"next"}}}
            ]}
        """.trimIndent()
        val transcript = EpisodeParsers.transcript(body)!!
        assertEquals(TranscriptTiming.LINES, transcript.timing)
        // Halfway through the line the read part ends at the end of a word.
        val half = transcript.spokenChars(0, 2000)
        assertTrue(half in 9..13)
        assertTrue(half == 18 || transcript.spoken[0].text.getOrNull(half)?.isWhitespace() != false)
        assertEquals(0, transcript.spokenChars(0, 0))
        assertEquals(18, transcript.spokenChars(0, 3999))
    }

    @Test
    fun staticTranscriptIsShownWithoutTiming() {
        val body = """{"timeSyncedStatus":"STATIC","section":[{"text":{"sentence":{"text":"Just text"}}}]}"""
        val transcript = EpisodeParsers.transcript(body)!!
        assertEquals(TranscriptTiming.NONE, transcript.timing)
        assertEquals(-1, transcript.activeIndex(10_000))
    }

    @Test
    fun transcriptWithoutSpokenTextIsIgnored() {
        assertNull(EpisodeParsers.transcript(null))
        assertNull(EpisodeParsers.transcript("not json"))
        assertNull(EpisodeParsers.transcript("""{"section":[{"startMs":0,"title":{"title":"Only a title"}}]}"""))
    }

    @Test
    fun chaptersComeFromListAttributesWithDottedNames() {
        val body = """
            {"pages":[{"items":[
              {"uri":"spotify:chapter:1","metadata":{"title":"Opening","chapter.start_position_in_milliseconds":"0","chapter.end_position_in_milliseconds":"60000"}},
              {"uri":"spotify:chapter:2","metadata":{"title":"Main part","chapter.start_position_in_milliseconds":"60000"}},
              {"uri":"spotify:chapter:3","metadata":{"chapter.start_position_in_milliseconds":"300000"}}
            ]}]}
        """.trimIndent()
        val chapters = EpisodeParsers.chaptersFromList(body, 600_000)
        assertEquals(3, chapters.size)
        assertEquals(Chapter("Opening", 0, 60_000), chapters[0])
        assertEquals(Chapter("Main part", 60_000, 300_000), chapters[1])
        assertEquals(Chapter("Chapter 3", 300_000, 600_000), chapters[2])
    }

    @Test
    fun chaptersComeFromContextPageTracks() {
        val body = """
            {"uri":"spotify:list:podcast-chapters:x","pages":[{"tracks":[
              {"uri":"spotify:chapter:a","metadata":{"title":"First","chapter.start_position_in_milliseconds":"0"}},
              {"uri":"spotify:chapter:b","metadata":{"title":"Second","chapter.start_position_in_milliseconds":"90000"}}
            ]}]}
        """.trimIndent()
        val chapters = EpisodeParsers.chaptersFromList(body, 200_000)
        assertEquals(listOf(Chapter("First", 0, 90_000), Chapter("Second", 90_000, 200_000)), chapters)
        assertTrue(EpisodeParsers.chaptersFromList("""{"pages":[{"tracks":[]}]}""", 200_000).isEmpty())
    }

    @Test
    fun chaptersAreReadFromDescriptionTimestamps() {
        val description = "Today on the show.<br>00:00 Intro<br>(05:30) Interview starts<br>Questions from listeners - 1:02:03<br>Thanks for listening"
        val chapters = EpisodeParsers.chaptersFromDescription(description, 4_000_000)
        assertEquals(listOf("Intro", "Interview starts", "Questions from listeners"), chapters.map { it.title })
        assertEquals(listOf(0L, 330_000L, 3_723_000L), chapters.map { it.startMs })
        assertEquals(330_000L, chapters[0].endMs)
        assertEquals(4_000_000L, chapters[2].endMs)
    }

    @Test
    fun chapterTitlesFromADescriptionAreDecoded() {
        val description = "<p>00:00&nbsp;Q&amp;A</p><p>05:00 The &#34;Hound&#34;</p><p>10:00 It&#39;s over</p>"
        val chapters = EpisodeParsers.chaptersFromDescription(description, 1_000_000)
        assertEquals(listOf("Q&A", "The \"Hound\"", "It's over"), chapters.map { it.title })
    }

    @Test
    fun timesMentionedInPassingAreNotChapters() {
        // Too few times.
        assertTrue(EpisodeParsers.chaptersFromDescription("00:00 Intro\n10:00 End", 3_600_000).isEmpty())
        // A time in the middle of a sentence.
        assertTrue(EpisodeParsers.chaptersFromDescription("We meet at 10:30 today\nSee you at 11:30 then\nOr 12:30 maybe", 0).isEmpty())
        // Not rising.
        assertTrue(EpisodeParsers.chaptersFromDescription("00:00 A\n20:00 B\n10:00 C", 3_600_000).isEmpty())
        // Past the end of the episode.
        assertTrue(EpisodeParsers.chaptersFromDescription("00:00 A\n10:00 B\n50:00 C", 1_800_000).isEmpty())
        assertNull(EpisodeParsers.clockMs("12:75"))
        assertEquals(754_000L, EpisodeParsers.clockMs("12:34"))
    }

    @Test
    fun commentsPageReadsAuthorsRepliesAndReactions() {
        val root = obj(
            """
            {"data":{"comments":[{"__typename":"CommentPage","totalCount":74,"nextPageToken":"abc",
              "eligibilityStatus":"ELIGIBILITY_STATUS_UNRESTRICTED","items":[
                {"uri":"spotify:comment:1","commentString":"Great episode","isPinned":true,"isSensitive":false,
                 "createDate":{"isoString":"2026-12-01T10:00:00Z","precision":"SECOND"},
                 "author":{"__typename":"UserResponseWrapper","data":{"__typename":"User","uri":"spotify:user:x","name":"Sam",
                   "avatar":{"sources":[{"url":"https://img/small","width":64},{"url":"https://img/large","width":300}]}}},
                 "reactionsMetadata":{"numberOfReactions":12,"usersReactionUnicode":"❤️"},
                 "numberOfRepliesWithThreads":3,
                 "replies":[{"uri":"spotify:reply:1","replyString":"Agreed","createDate":{"isoString":"2026-12-02T10:00:00Z"},
                   "author":{"__typename":"PodcastResponseWrapper","data":{"__typename":"Podcast","uri":"spotify:show:s","name":"The Show",
                     "coverArt":{"sources":[{"url":"https://img/show","width":640}]}}},
                   "reactionsMetadata":{"numberOfReactions":1}}]},
                {"commentString":"No uri, skipped"}
              ]}]}}
            """.trimIndent()
        )
        val page = EpisodeParsers.comments(root)!!
        assertEquals(74, page.total)
        assertEquals("abc", page.nextToken)
        assertEquals(CommentAccess.OPEN, page.access)
        assertEquals(1, page.comments.size)
        val comment = page.comments[0]
        assertEquals("Great episode", comment.text)
        assertEquals("Sam", comment.author.name)
        assertEquals("https://img/large", comment.author.image)
        assertEquals(false, comment.author.isShow)
        assertTrue(comment.pinned)
        assertEquals(12, comment.reactions)
        assertEquals("❤️", comment.myReaction)
        assertEquals(3, comment.replyCount)
        assertEquals(1, comment.replies.size)
        assertTrue(comment.replies[0].author.isShow)
        assertEquals("https://img/show", comment.replies[0].author.image)
        assertNull(comment.replies[0].myReaction)
    }

    @Test
    fun commentAccessAndErrorsAreRecognised() {
        fun access(status: String) = EpisodeParsers.comments(
            obj("""{"data":{"comments":[{"__typename":"CommentPage","items":[],"eligibilityStatus":"$status"}]}}""")
        )!!.access
        assertEquals(CommentAccess.HIDDEN, access("ELIGIBILITY_STATUS_HIDDEN"))
        assertEquals(CommentAccess.DISABLED, access("ELIGIBILITY_STATUS_DISABLED"))
        assertEquals(CommentAccess.NEW_ACCOUNT, access("ELIGIBILITY_STATUS_NEW_USER_ACCOUNT"))
        assertEquals(CommentAccess.ALREADY_COMMENTED, access("ELIGIBILITY_STATUS_ALREADY_COMMENTED"))
        assertEquals(CommentAccess.RESTRICTED, access("ACCESS_RESTRICTED"))
        assertNull(EpisodeParsers.comments(obj("""{"data":{"comments":[{"__typename":"GenericError"}]}}""")))
        assertNull(EpisodeParsers.comments(null))
    }

    @Test
    fun repliesPageIsRead() {
        val page = EpisodeParsers.replies(
            obj(
                """{"data":{"commentReplies":[{"__typename":"CommentReplyPage","totalCount":2,"nextPageToken":"",
                  "items":[{"uri":"r1","replyString":"a"},{"uri":"r2","replyString":"b"}]}]}}"""
            )
        )!!
        assertEquals(2, page.total)
        assertNull(page.nextToken)
        assertEquals(listOf("a", "b"), page.replies.map { it.text })
    }

    @Test
    fun nowPlayingShowAndPlainText() {
        val show = EpisodeParsers.npvShow(
            obj(
                """{"data":{"episodeUnionV2":{"htmlDescription":"<p>Episode &amp; more</p><p>Line two</p>",
                  "podcastV2":{"data":{"uri":"spotify:show:abc","name":"Show","publisher":{"name":"Pub"},
                    "htmlDescription":"About<br/>the show &#8212; here",
                    "coverArt":{"sources":[{"url":"s","width":64},{"url":"l","width":640}]}}}}}}"""
            )
        )!!
        assertEquals("abc", show.id)
        assertEquals("Pub", show.publisher)
        assertEquals("l", show.cover)
        assertEquals("About\nthe show — here", show.description)
        assertEquals("Episode & more\n\nLine two", show.episodeDescription)
        assertNull(EpisodeParsers.npvShow(obj("""{"data":{}}""")))
    }

    @Test
    fun timeAgoUsesShortUnits() {
        val now = java.time.Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()
        assertEquals("5m", timeAgo("2026-12-13T11:55:00Z", now))
        assertEquals("3h", timeAgo("2026-12-13T09:00:00Z", now))
        assertEquals("2d", timeAgo("2026-12-11T12:00:00Z", now))
        assertEquals("2w", timeAgo("2026-11-29T12:00:00Z", now))
        assertEquals("1y", timeAgo("2025-12-01T12:00:00Z", now))
        assertEquals("", timeAgo("garbage", now))
    }

    @Test
    fun chapterAtFindsThePlayingChapter() {
        val chapters = listOf(Chapter("A", 0, 10_000), Chapter("B", 10_000, 20_000), Chapter("C", 20_000, 30_000))
        assertEquals("A", chapterAt(chapters, 0)?.title)
        assertEquals("B", chapterAt(chapters, 15_000)?.title)
        assertEquals("C", chapterAt(chapters, 31_000)?.title)
        assertNull(chapterAt(listOf(Chapter("Late", 5_000, 9_000)), 1_000))
        assertNull(chapterAt(emptyList(), 1_000))
    }

    @Test
    fun aCharacterNumberThatDoesNotExistStaysAsText() {
        assertEquals("A &#9999999; B", EpisodeParsers.plain("&#65; &#9999999; B"))
    }
}
