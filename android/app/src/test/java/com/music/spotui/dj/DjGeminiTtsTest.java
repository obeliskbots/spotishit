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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Checks how DJ lines are prepared for the Gemini voice and how raw audio is wrapped. */
public class DjGeminiTtsTest {
    @Test
    public void firstDirectionBecomesTheStyleAndAllAreRemoved() {
        assertArrayEquals(new String[] {"Hey Sam, this is how I sound.", "cheerful"},
                DjGeminiTts.split("[cheerful] Hey Sam, this is how I sound."));
        assertArrayEquals(new String[] {"Up next a classic.", "excited"},
                DjGeminiTts.split("[excited] Up next [laughs] a classic."));
        assertArrayEquals(new String[] {"Plain line.", ""}, DjGeminiTts.split("Plain line."));
    }

    @Test
    public void rawPcmGetsAWavHeader() {
        byte[] pcm = new byte[2000];
        byte[] wav = DjGeminiTts.wav(pcm, 24000);
        assertEquals(2044, wav.length);
        assertTrue(DjGeminiTts.isWav(wav));
        assertFalse(DjGeminiTts.isWav(pcm));
    }

    @Test
    public void everyVoiceHasADescription() {
        assertEquals(30, DjGeminiTts.VOICES.length);
        for (String[] voice : DjGeminiTts.VOICES) {
            assertEquals(2, voice.length);
            assertFalse(voice[1].isEmpty());
        }
    }
}
