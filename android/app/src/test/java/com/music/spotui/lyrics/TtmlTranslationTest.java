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

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Checks that translations carried by lyric files are kept instead of being discarded. */
public final class TtmlTranslationTest {

    @Test
    public void inlineTranslationSpansBecomeLineTranslations() throws Exception {
        String ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\"><body><div>"
                + "<p begin=\"0:01.000\" end=\"0:03.000\"><span begin=\"0:01.000\" end=\"0:02.000\">君</span><span begin=\"0:02.000\" end=\"0:03.000\">が好き</span>"
                + "<span ttm:role=\"x-translation\" xml:lang=\"en\">I like you</span></p>"
                + "<p begin=\"0:04.000\" end=\"0:05.000\"><span begin=\"0:04.000\" end=\"0:05.000\">さよなら</span>"
                + "<span ttm:role=\"x-translation\" xml:lang=\"en\">Goodbye</span></p>"
                + "</div></body></tt>";
        JSONObject data = TtmlLyrics.parse(ttml).data;
        JSONArray lines = data.getJSONArray("lines");
        assertEquals("君が好き", lines.getJSONObject(0).getString("text"));
        assertEquals("I like you", lines.getJSONObject(0).getString("translation"));
        assertEquals("Goodbye", lines.getJSONObject(1).getString("translation"));
        assertEquals("en", data.getString("translationLang"));
    }

    @Test
    public void headTranslationsAreMatchedByParagraphKey() throws Exception {
        String ttml = "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\">"
                + "<head><metadata><iTunesMetadata xmlns=\"http://music.apple.com/lyric-ttml-internal\"><translations>"
                + "<translation type=\"replacement\" xml:lang=\"en\"><text for=\"L1\">Hello</text><text for=\"L2\">World</text></translation>"
                + "</translations></iTunesMetadata></metadata></head>"
                + "<body><div><p begin=\"1s\" end=\"2s\" itunes:key=\"L1\">Hola</p><p begin=\"2s\" end=\"3s\" itunes:key=\"L2\">Mundo</p></div></body></tt>";
        JSONObject data = TtmlLyrics.parse(ttml).data;
        JSONArray lines = data.getJSONArray("lines");
        assertEquals("Hello", lines.getJSONObject(0).getString("translation"));
        assertEquals("World", lines.getJSONObject(1).getString("translation"));
        assertEquals("en", data.getString("translationLang"));
    }

    @Test
    public void lrcBackingVocalsAreKeptWithTheirLine() throws Exception {
        String lrc = "[bg:(before any line)]\n[ti:Praise]\n[00:18.20]<00:18.20>Praise <00:18.90>the Lord\n"
                + "[bg:<00:19.29><00:19.29>(Let <00:19.584><00:19.584>eve<00:19.822><00:19.822>ry<00:20.10>)]\n"
                + "[00:21.00]Next\n[00:25.00][00:45.00]Chorus\n[bg:(Oh)]\n[bg:<00:46.00>(Yeah)]\n[00:50.00]Last\n";
        JSONArray lines = TtmlLyrics.parseLrc(lrc, "Test").getJSONArray("lines");
        assertEquals(5, lines.length());
        JSONObject first = lines.getJSONObject(0);
        assertEquals("Praise the Lord", first.getString("text"));
        JSONObject backing = first.getJSONArray("background").getJSONObject(0);
        assertEquals("a word sung in syllables stays one word", "(Let every)", backing.getString("text"));
        assertEquals(19_290L, backing.getLong("start"));
        assertEquals(21_000L, backing.getLong("end"));
        assertFalse(lines.getJSONObject(1).has("background"));
        assertEquals("(Oh)", lines.getJSONObject(2).getJSONArray("background").getJSONObject(0).getString("text"));
        assertEquals(1, lines.getJSONObject(2).getJSONArray("background").length());
        assertEquals("the timed one belongs to the second chorus", 2, lines.getJSONObject(3).getJSONArray("background").length());
        assertEquals("(Yeah)", lines.getJSONObject(3).getJSONArray("background").getJSONObject(1).getString("text"));
    }

    @Test
    public void bilingualLrcKeepsTheSecondLineAsTranslation() throws Exception {
        String lrc = "[00:01.00]Hola\n[00:01.00]Hello\n[00:03.00]Amor\n[00:03.00]Love\n[00:05.00]Adiós\n[00:05.00]Goodbye\n";
        JSONArray lines = TtmlLyrics.parseLrc(lrc, "Test").getJSONArray("lines");
        assertEquals(3, lines.length());
        assertEquals("Hola", lines.getJSONObject(0).getString("text"));
        assertEquals("Hello", lines.getJSONObject(0).getString("translation"));
        assertEquals("Goodbye", lines.getJSONObject(2).getString("translation"));
    }

    @Test
    public void ordinaryLrcIsLeftAlone() throws Exception {
        String lrc = "[00:01.00]One\n[00:02.00]Two\n[00:03.00]Three\n[00:03.00]Three again\n[00:05.00]Four\n";
        JSONArray lines = TtmlLyrics.parseLrc(lrc, "Test").getJSONArray("lines");
        assertEquals(5, lines.length());
        assertFalse(lines.getJSONObject(2).has("translation"));
    }
}
