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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Checks which provider models the DJ treats as chat models and which it picks. */
public class DjModelsTest {
    private static final List<String> GROQ = Arrays.asList(
            "canopylabs/orpheus-arabic-saudi", "canopylabs/orpheus-v1-english",
            "meta-llama/llama-prompt-guard-2-22m", "meta-llama/llama-prompt-guard-2-86m",
            "openai/gpt-oss-120b", "openai/gpt-oss-20b", "openai/gpt-oss-safeguard-20b",
            "qwen/qwen3.8-27b", "whisper-large-v3", "whisper-large-v3-turbo");

    @Test
    public void speechAndSafetyModelsAreNotChatModels() {
        assertEquals(Arrays.asList("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b"), DjModels.chatModels(GROQ));
        assertFalse(DjModels.isChat("whisper-large-v3-turbo"));
        assertTrue(DjModels.isChat("llama-3.3-70b-versatile"));
    }

    @Test
    public void picksTheLargestStrongModelAndASmallFastOne() {
        String main = DjModels.pickMain(GROQ);
        assertEquals("openai/gpt-oss-120b", main);
        assertEquals("openai/gpt-oss-20b", DjModels.pickFast(GROQ, main));
    }

    @Test
    public void olderGroqListStillWorks() {
        List<String> old = Arrays.asList("llama-3.1-8b-instant", "llama-3.3-70b-versatile", "whisper-large-v3");
        String main = DjModels.pickMain(old);
        assertEquals("llama-3.3-70b-versatile", main);
        assertEquals("llama-3.1-8b-instant", DjModels.pickFast(old, main));
    }

    @Test
    public void fallsBackToTheMainModelWithoutASmallOne() {
        List<String> one = Arrays.asList("gpt-4.1");
        assertEquals("gpt-4.1", DjModels.pickFast(one, DjModels.pickMain(one)));
    }

    @Test
    public void readsSizesFromNames() {
        assertEquals(120, DjModels.size("openai/gpt-oss-120b"), 0.01);
        assertEquals(27, DjModels.size("qwen/qwen3.8-27b"), 0.01);
        assertEquals(-1, DjModels.size("gpt-4.1"), 0.01);
    }

    @Test
    public void retiredModelErrorsAreRecognised() {
        assertTrue(DjLlm.modelGone("HTTP 400: The model `llama-3.3-70b-versatile` has been decommissioned"));
        assertTrue(DjLlm.modelGone("HTTP 404: The model `x` does not exist or you do not have access to it."));
        assertFalse(DjLlm.modelGone("HTTP 401: Invalid API Key"));
    }
}
