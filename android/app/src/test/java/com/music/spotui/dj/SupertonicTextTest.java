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

package com.music.spotui.dj;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

/** Checks the text preparation, chunking and character ids for the Supertonic voice. */
public class SupertonicTextTest {

    @Test
    public void preparesTextLikeTheReference() {
        assertEquals("<en>Up next: \"Dreams\" - Fleetwood Mac.</en>",
                SupertonicText.prepare("Up next:  “Dreams” — Fleetwood Mac", "en"));
        assertEquals("<en>Hello, world!</en>", SupertonicText.prepare("Hello , world !", "en"));
        assertEquals("<en>Mail me at home.</en>", SupertonicText.prepare("Mail me@home", "en").replace("  ", " "));
    }

    @Test
    public void removesEmojiAndAccentsBecomeBaseLettersWithMarks() {
        String prepared = SupertonicText.prepare("Great song 🔥❤", "en");
        assertEquals("<en>Great song.</en>", prepared);
        // NFKD splits an accented letter into the letter and a combining mark, as the reference does.
        assertTrue(SupertonicText.prepare("Beyoncé", "en").contains("é"));
    }

    @Test
    public void chunksAtSentencesAndKeepsAbbreviations() {
        List<String> chunks = SupertonicText.chunks("This is Dr. Dre. Next up is Mr. Brightside! Enjoy.", 30);
        assertEquals("This is Dr. Dre.", chunks.get(0));
        assertTrue(chunks.get(1).startsWith("Next up is Mr. Brightside!"));
        for (String chunk : chunks) assertTrue(chunk, chunk.length() <= 30);
    }

    @Test
    public void longSentencesBreakAtCommasThenWords() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 80; i++) text.append(i % 9 == 8 ? "word, " : "word ");
        List<String> chunks = SupertonicText.chunks(text.toString(), 60);
        assertTrue(chunks.size() > 5);
        for (String chunk : chunks) assertTrue(chunk, chunk.length() <= 60);
        assertEquals(80, String.join(" ", chunks).split("\\s+").length);
    }

    @Test
    public void shortTextIsOneChunk() {
        assertEquals(List.of("Hi there."), SupertonicText.chunks("Hi there.", 300));
        assertTrue(SupertonicText.chunks("   ", 300).isEmpty());
    }

    @Test
    public void unknownCharactersAreLeftOut() {
        short[] index = new short[65536];
        java.util.Arrays.fill(index, (short) -1);
        index['a'] = 5;
        index['b'] = 6;
        assertArrayEquals(new long[] {5, 6, 5}, SupertonicText.ids("a?b一a", index));
    }
}
