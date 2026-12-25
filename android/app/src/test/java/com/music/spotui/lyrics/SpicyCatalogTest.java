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

package com.music.spotui.lyrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.json.JSONObject;
import org.junit.Test;

/** Checks the Spicy Lyrics response format and catalog cache rules. */
public final class SpicyCatalogTest {
    private static final String TRACK = "0123456789abcdefghijkl";

    @Test
    public void parsesExactWordSyncAndKeepsAttribution() throws Exception {
        JSONObject response = new JSONObject("""
                {"Status":200,"Body":{
                  "uri":"spotify:track:0123456789abcdefghijkl",
                  "Type":"Syllable","source":"spl","source_via":"lrc-red",
                  "TTMLUploadMetadata":{"name":"Example"},
                  "Content":[{"Lead":{"Syllables":[{"Text":"Hello","StartTime":1.25,"EndTime":2.5}]}}]
                }}
                """);
        JSONObject lyrics = SpicyCatalog.parseResponse(response, TRACK);

        assertTrue(lyrics.getBoolean("exactMatch"));
        assertTrue(lyrics.getBoolean("catalogRemote"));
        assertEquals(310, SpicyCatalog.quality(lyrics));
        assertEquals("Spicy Lyrics via lrc.red", lyrics.getString("source"));
        assertEquals("Example", lyrics.getJSONObject("attribution").getString("name"));
        JSONObject line = lyrics.getJSONArray("lines").getJSONObject(0);
        assertEquals("Hello", line.getString("text"));
        assertEquals(1250L, line.getLong("start"));
        assertEquals(2500L, line.getLong("end"));

        response.getJSONObject("Body").put("id", "0123456789abcdefghijkm");
        assertThrows(IOException.class, () -> SpicyCatalog.parseResponse(response, TRACK));
    }

    @Test
    public void latinLettersOfJapaneseKeepTheirWordsApart() throws Exception {
        JSONObject response = new JSONObject("""
                {"Status":200,"Body":{
                  "uri":"spotify:track:0123456789abcdefghijkl","Type":"Syllable","source":"spl",
                  "Content":[{"Lead":{"Syllables":[
                    {"Text":"フェ","TransliteratedText":"fue","IsPartOfWord":true,"StartTime":0,"EndTime":1},
                    {"Text":"ンス","TransliteratedText":"nsu","IsPartOfWord":true,"StartTime":1,"EndTime":2},
                    {"Text":"越し","TransliteratedText":"goshi","IsPartOfWord":true,"StartTime":2,"EndTime":3},
                    {"Text":"に","TransliteratedText":"ni","IsPartOfWord":false,"StartTime":3,"EndTime":4}
                  ]}}]
                }}
                """);
        JSONObject line = SpicyCatalog.parseResponse(response, TRACK).getJSONArray("lines").getJSONObject(0);
        assertEquals("フェンス越しに", line.getString("text"));
        assertEquals("fuensu goshini", line.getString("roman"));
        JSONObject third = line.getJSONArray("words").getJSONObject(2);
        assertEquals("goshi", line.getString("roman").substring(third.getInt("romanFrom"), third.getInt("romanTo")));

        assertTrue(SpicyCatalog.separateInLatin("月", "亮", false));
        assertFalse(SpicyCatalog.separateInLatin("空", "気", true));
        assertFalse(SpicyCatalog.separateInLatin("사", "랑", false));
    }

    @Test
    public void treatsMissingLyricsAsAMissAndAppliesCooldownToBusyResponses() throws Exception {
        assertNull(SpicyCatalog.parseResponse(new JSONObject().put("Status", 404), TRACK));

        long previousRetry = SpicyCatalog.retryAt();
        SpicyCatalog.HttpError unauthorized = assertThrows(SpicyCatalog.HttpError.class,
                () -> SpicyCatalog.parseResponse(new JSONObject().put("Status", 401), TRACK));
        assertEquals("Spicy Lyrics returned HTTP 401", unauthorized.getMessage());
        assertEquals(previousRetry, SpicyCatalog.retryAt());

        long now = System.currentTimeMillis();
        assertThrows(SpicyCatalog.HttpError.class, () -> SpicyCatalog.hasLyrics(429));
        assertTrue(SpicyCatalog.retryAt() >= now + SpicyCatalog.RETRY_DELAY_MS);
        assertThrows(SpicyCatalog.HttpError.class,
                () -> SpicyCatalog.parseResponse(new JSONObject().put("Status", 503), TRACK));
    }

    @Test
    public void expiresStoredSpicyCatalogResponsesOnly() throws Exception {
        long receivedAt = 1_700_000_000_000L;
        long expiresAt = receivedAt + 30L * 24 * 60 * 60 * 1000;
        JSONObject lyrics = new JSONObject().put("savedAt", receivedAt).put("catalogRemote", true);
        assertFalse(SpicyCatalog.expired(lyrics, expiresAt - 1));
        assertTrue(SpicyCatalog.expired(lyrics, expiresAt));
        // A file saved while the clock was ahead does not last until that date.
        assertTrue(SpicyCatalog.expired(lyrics, lyrics.getLong("savedAt") - 60_000L));
        assertFalse(SpicyCatalog.expired(lyrics.put("catalogRemote", false), expiresAt));
    }
}
