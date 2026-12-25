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
package com.music.spotui.scrobble

import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Checks the listen rules, the waiting-listen file and the two service clients. */
class ScrobbleTest {

    private val song = ScrobbleTrack("Artist", "Song", "Album")

    private fun ScrobbleSession.run(key: String, fromMs: Long, toMs: Long, durationMs: Long, startPos: Long = 0): List<ScrobbleSession.Event> {
        val events = ArrayList<ScrobbleSession.Event>()
        var t = fromMs
        var pos = startPos
        while (t <= toMs) {
            events += onSample(key, { song }, pos, durationMs, t)
            t += 5_000
            pos += 5_000
        }
        return events
    }

    @Test
    fun thresholdIsHalfOrFourMinutes() {
        assertEquals(90_000L, ScrobbleSession.threshold(180_000))
        assertEquals(240_000L, ScrobbleSession.threshold(600_000))
        assertNull(ScrobbleSession.threshold(30_000))
        assertEquals(240_000L, ScrobbleSession.threshold(0))
    }

    @Test
    fun nowPlayingFirstThenOneListenAtHalf() {
        val session = ScrobbleSession()
        val events = session.run("a", 0, 200_000, durationMs = 180_000)
        assertTrue(events.first() is ScrobbleSession.Event.NowPlaying)
        val listens = events.filterIsInstance<ScrobbleSession.Event.Listen>()
        assertEquals(1, listens.size)
        assertEquals(180_000L, listens[0].track.durationMs)
        // The listen counts once 90 seconds have played, on the sample at 90 s.
        assertTrue(session.played >= 90_000)
    }

    @Test
    fun shortTracksAreNeverSent() {
        val events = ScrobbleSession().run("a", 0, 60_000, durationMs = 25_000)
        assertTrue(events.none { it is ScrobbleSession.Event.Listen })
    }

    @Test
    fun seekingForwardDoesNotCountAsListening() {
        val session = ScrobbleSession()
        session.onSample("a", { song }, 0, 200_000, 0)
        // The position jumps to near the end, but only 5 seconds of clock time pass.
        val events = session.onSample("a", { song }, 190_000, 200_000, 5_000)
        assertTrue(events.none { it is ScrobbleSession.Event.Listen })
        assertEquals(5_000L, session.played)
    }

    @Test
    fun pausedTimeIsNotListening() {
        val session = ScrobbleSession()
        session.run("a", 0, 40_000, durationMs = 200_000)
        val before = session.played
        session.onStopped()
        // An hour later the same song resumes: the gap adds nothing, and now playing is sent again.
        val resumed = session.onSample("a", { song }, 45_000, 200_000, 3_600_000)
        assertEquals(before, session.played)
        assertTrue(resumed.single() is ScrobbleSession.Event.NowPlaying)
    }

    @Test
    fun aRepeatStartsANewListen() {
        val session = ScrobbleSession()
        val first = session.run("a", 0, 120_000, durationMs = 120_000)
        assertEquals(1, first.count { it is ScrobbleSession.Event.Listen })
        val second = session.run("a", 125_000, 250_000, durationMs = 120_000, startPos = 0)
        assertTrue(second.first() is ScrobbleSession.Event.NowPlaying)
        assertEquals(1, second.count { it is ScrobbleSession.Event.Listen })
    }

    @Test
    fun startTimeIsWhenTheSongBegan() {
        val session = ScrobbleSession()
        val events = session.onSample("a", { song }, 20_000, 200_000, 1_700_000_020_000)
        assertEquals(1_700_000_000L, events.single().track.startedAt)
    }

    @Test
    fun tracksWithoutAnArtistAreSkipped() {
        val events = ScrobbleSession().run("a", 0, 200_000, 180_000).let { it }
        assertTrue(events.isNotEmpty())
        val session = ScrobbleSession()
        val none = ArrayList<ScrobbleSession.Event>()
        var t = 0L
        while (t <= 200_000) {
            none += session.onSample("b", { ScrobbleTrack(ScrobbleTrack.UNKNOWN_ARTIST, "Field recording") }, t, 180_000, t)
            t += 5_000
        }
        assertTrue(none.isEmpty())
    }

    private fun tempQueue(): Pair<File, ScrobbleQueue> {
        val dir = Files.createTempDirectory("scrobble").toFile()
        val file = File(dir, "pending.json")
        return file to ScrobbleQueue(file)
    }

    @Test
    fun queueSurvivesARestartAndBacksOff() {
        val (file, queue) = tempQueue()
        val track = song.copy(startedAt = 1_700_000_000, durationMs = 200_000)
        queue.add(track, listOf("lastfm", "listenbrainz"))
        assertEquals(2, queue.count())
        val due = queue.due("lastfm", 0, 50)
        queue.postpone(due.map { it.id }, nowMs = 1_000)
        assertTrue(queue.due("lastfm", 1_000, 50).isEmpty())
        assertEquals(61_000L, queue.nextAttempt("lastfm", 1_000))

        val reopened = ScrobbleQueue(file)
        assertEquals(2, reopened.count())
        assertEquals(1, reopened.count("listenbrainz"))
        assertEquals(1, reopened.all().first { it.service == "lastfm" }.attempts)
        reopened.releaseAll()
        assertEquals(1, reopened.due("lastfm", 1_000, 50).size)
        reopened.remove(reopened.all().map { it.id })
        assertEquals(0, ScrobbleQueue(file).count())
    }

    @Test
    fun aListenIsNotHeldBackByAClockThatWasSetBack() {
        val (_, queue) = tempQueue()
        queue.add(song.copy(startedAt = 1_700_000_000, durationMs = 200_000), listOf("lastfm"))
        val aYearAhead = 365L * 24 * 60 * 60_000
        queue.postpone(queue.all().map { it.id }, nowMs = aYearAhead)
        assertTrue(queue.due("lastfm", aYearAhead, 50).isEmpty())
        assertEquals(1, queue.due("lastfm", 1_000, 50).size)
        assertEquals(1_000L, queue.nextAttempt("lastfm", 1_000))
    }

    @Test
    fun backoffDoublesUpToSixHours() {
        assertEquals(60_000L, ScrobbleQueue.backoffMs(1))
        assertEquals(120_000L, ScrobbleQueue.backoffMs(2))
        assertEquals(6 * 60 * 60_000L, ScrobbleQueue.backoffMs(30))
    }

    @Test
    fun lastFmSignatureMatchesTheDocumentedRecipe() {
        val params = mapOf(
            "method" to "track.scrobble", "api_key" to "abc", "sk" to "sess",
            "artist[0]" to "Artist", "track[0]" to "Song", "timestamp[0]" to "1700000000",
            "format" to "json",
        )
        assertEquals("2d4f10deab14cdb1fbf71ffe93d3c38f", LastFmService.signature(params, "secret"))
    }

    /** A client whose every call gets [body] with [code], recording the requests made. */
    private fun canned(code: Int, body: String, seen: MutableList<Request>, headers: Map<String, String> = emptyMap()) =
        OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            seen += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()

    private fun pending(n: Int, service: String) = (0 until n).map {
        PendingListen("id$it", service, song.copy(title = "Song $it", startedAt = 1_700_000_000L + it * 300, durationMs = 200_000))
    }

    @Test
    fun lastFmScrobbleSendsSignedBatchAndReadsIgnoredListens() {
        val seen = ArrayList<Request>()
        val answer = """{"scrobbles":{"@attr":{"accepted":1,"ignored":1},"scrobble":[
            {"ignoredMessage":{"code":"0","#text":""}},{"ignoredMessage":{"code":"3","#text":"Timestamp too old"}}]}}"""
        val service = LastFmService("abc", "secret", { "sess" }, canned(200, answer, seen))
        val result = service.submit(pending(2, "lastfm")) as SendResult.Done
        assertEquals(listOf("id0"), result.accepted)
        assertEquals(listOf("id1"), result.refused)
        val form = seen.single().body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("track.scrobble", fields["method"])
        assertEquals("Song 1", fields["track[1]"])
        assertEquals("200", fields["duration[0]"])
        assertEquals("json", fields["format"])
        assertEquals(LastFmService.signature(fields - "api_sig", "secret"), fields["api_sig"])
    }

    @Test
    fun lastFmErrorsMapToRetryOrSignOut() {
        val seen = ArrayList<Request>()
        val expired = LastFmService("abc", "secret", { "sess" }, canned(403, """{"error":9,"message":"Invalid session key"}""", seen))
        assertTrue(expired.submit(pending(1, "lastfm")) is SendResult.SignedOut)
        val busy = LastFmService("abc", "secret", { "sess" }, canned(200, """{"error":16,"message":"Try again"}""", seen))
        assertTrue(busy.submit(pending(1, "lastfm")) is SendResult.Retry)
        val down = LastFmService("abc", "secret", { "sess" }, canned(503, "", seen))
        assertTrue(down.submit(pending(1, "lastfm")) is SendResult.Retry)
        val noSession = LastFmService("abc", "secret", { "" }, canned(200, "{}", seen))
        assertTrue(noSession.submit(pending(1, "lastfm")) is SendResult.SignedOut)
    }

    @Test
    fun lastFmSessionWaitsUntilAllowed() {
        val seen = ArrayList<Request>()
        val waiting = LastFmService("abc", "secret", { "" }, canned(200, """{"error":14,"message":"Unauthorized Token"}""", seen))
        assertEquals(LastFmService.SessionAnswer.NotYet, waiting.requestSession("tok"))
        val ok = LastFmService("abc", "secret", { "" }, canned(200, """{"session":{"name":"listener","key":"k1","subscriber":0}}""", seen))
        assertEquals(LastFmService.SessionAnswer.Session("listener", "k1"), ok.requestSession("tok"))
        assertTrue(seen.last().url.queryParameter("api_sig")!!.length == 32)
    }

    @Test
    fun listenBrainzBodyUsesImportForBatches() {
        val single = ListenBrainzService.body(pending(1, "listenbrainz"))
        assertEquals("single", single.getString("listen_type"))
        val many = ListenBrainzService.body(pending(3, "listenbrainz").map {
            it.copy(track = it.track.copy(spotifyId = "0VjIjW4GlUZAMYd2vXMi3b"))
        })
        assertEquals("import", many.getString("listen_type"))
        val first = many.getJSONArray("payload").getJSONObject(0)
        assertEquals(1_700_000_000L, first.getLong("listened_at"))
        val meta = first.getJSONObject("track_metadata")
        assertEquals("Artist", meta.getString("artist_name"))
        assertEquals("Album", meta.getString("release_name"))
        assertEquals(
            "https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b",
            meta.getJSONObject("additional_info").getString("spotify_id"),
        )
    }

    @Test
    fun listenBrainzStatusCodes() {
        val seen = ArrayList<Request>()
        val ok = ListenBrainzService({ "tok" }, canned(200, """{"status":"ok"}""", seen))
        assertEquals(listOf("id0", "id1"), (ok.submit(pending(2, "listenbrainz")) as SendResult.Done).accepted)
        assertEquals("Token tok", seen.last().header("Authorization"))
        val body = Buffer().also { seen.last().body!!.writeTo(it) }.readUtf8()
        assertEquals("import", JSONObject(body).getString("listen_type"))

        val limited = ListenBrainzService({ "tok" }, canned(429, "{}", seen, mapOf("X-RateLimit-Reset-In" to "7")))
        assertEquals(7_000L, (limited.submit(pending(1, "listenbrainz")) as SendResult.Retry).waitMs)
        val revoked = ListenBrainzService({ "tok" }, canned(401, "{}", seen))
        assertTrue(revoked.submit(pending(1, "listenbrainz")) is SendResult.SignedOut)
        val invalid = ListenBrainzService({ "tok" }, canned(400, """{"error":"bad"}""", seen))
        assertEquals(listOf("id0"), (invalid.submit(pending(1, "listenbrainz")) as SendResult.Done).refused)
        assertFalse(ListenBrainzService({ "" }, canned(200, "{}", seen)).submit(pending(1, "listenbrainz")) is SendResult.Done)
    }

    /** Each request of 50 listens found out by itself that the service had asked to wait. */
    @Test
    fun aServiceThatAsksToWaitGetsNoneOfItsListens() {
        val (_, queue) = tempQueue()
        for (n in 1..120) queue.add(song.copy(title = "Song $n", startedAt = 1_700_000_000L + n), listOf("listenbrainz", "lastfm"))
        val now = 1_700_100_000_000L
        queue.postponeDue("listenbrainz", now, 90_000L)
        assertEquals(now + 90_000L, queue.nextAttempt("listenbrainz", now))
        assertTrue(queue.due("listenbrainz", now + 89_000L, 50).isEmpty())
        assertEquals("the other service is not concerned", 50, queue.due("lastfm", now, 50).size)
    }

    /** One listen from a phone whose clock was wrong took 49 others with it. */
    @Test
    fun anInvalidListenDoesNotTakeOthersWithIt() {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            val code = if ("Song 3\"" in body) 400 else 200
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }).build()
        val result = ListenBrainzService({ "tok" }, http).submit(pending(7, "listenbrainz")) as SendResult.Done
        assertEquals(listOf("id3"), result.refused)
        assertEquals(listOf("id0", "id1", "id2", "id4", "id5", "id6"), result.accepted)
    }

    @Test
    fun listenBrainzTokenCheck() {
        val seen = ArrayList<Request>()
        val valid = ListenBrainzService({ "" }, canned(200, """{"valid":true,"user_name":"listener"}""", seen))
        assertEquals(ListenBrainzService.TokenAnswer.Valid("listener"), valid.validate(" tok "))
        assertEquals("Token tok", seen.last().header("Authorization"))
        val invalid = ListenBrainzService({ "" }, canned(200, """{"valid":false,"message":"Invalid token"}""", seen))
        assertTrue(invalid.validate("x") is ListenBrainzService.TokenAnswer.Invalid)
    }
}
