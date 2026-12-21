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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chooses the DJ's AI models from what the configured OpenAI-compatible provider lists at
 * {@code GET /models}, so no model name has to be fixed in the app. Speech, transcription,
 * embedding and safety-classifier models are left out; the remaining chat models are ranked
 * for the main model (larger and stronger first) and the fast model used for short DJ lines.
 *
 * {@link #connect} checks a key: a key is accepted whenever the provider answers with anything
 * other than an authentication error, even when no listed model matches the saved one.
 */
final class DjModels {
    private static final Pattern SIZE = Pattern.compile("(?<![a-z0-9.])(\\d+(?:\\.\\d+)?)b(?![a-z])");
    private static final String[] NOT_CHAT = {"whisper", "orpheus", "tts", "speech", "audio", "transcrib", "guard",
            "safeguard", "embed", "moderation", "rerank", "image", "dall-e", "playai", "distil", "compound", "realtime",
            "search-preview", "sora", "clip", "vision-preview"};
    private static final String[] SMALL = {"mini", "nano", "small", "flash", "instant", "lite", "haiku", "tiny"};

    private DjModels() {
    }

    /** The outcome of {@link #connect}. */
    static final class Result {
        final boolean ok;
        final String message;
        final String model;
        final String fastModel;
        final List<String> models;

        Result(boolean ok, String message, String model, String fastModel, List<String> models) {
            this.ok = ok;
            this.message = message;
            this.model = model;
            this.fastModel = fastModel;
            this.models = models;
        }
    }

    /** True when [id] names a chat model rather than a speech, embedding or classifier model. */
    static boolean isChat(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        for (String word : NOT_CHAT) {
            if (lower.contains(word)) {
                return false;
            }
        }
        return true;
    }

    /** The chat models from [all], in the order the provider listed them. */
    static List<String> chatModels(List<String> all) {
        List<String> out = new ArrayList<String>();
        for (String id : all) {
            if (isChat(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /** The size in billions of parameters written in [id], or -1 when it gives none. */
    static double size(String id) {
        Matcher m = SIZE.matcher(id.toLowerCase(Locale.ROOT));
        double best = -1;
        while (m.find()) {
            try {
                best = Math.max(best, Double.parseDouble(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return best;
    }

    private static boolean small(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        for (String word : SMALL) {
            if (lower.contains(word)) {
                return true;
            }
        }
        double size = size(id);
        return size > 0 && size <= 32;
    }

    /** A ranking score for the main model: stronger families and larger sizes first. */
    static double mainScore(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        double size = size(id);
        double score = size > 0 ? Math.min(size, 400) / 4 : (small(id) ? 5 : 30);
        if (lower.contains("gpt-oss")) {
            score += 40;
        } else if (lower.contains("qwen3") || lower.contains("kimi") || lower.contains("deepseek")) {
            score += 32;
        } else if (lower.contains("llama-4") || lower.contains("llama-3.3")) {
            score += 22;
        } else if (lower.contains("gpt-5") || lower.contains("gpt-4") || lower.contains("claude") || lower.contains("gemini")) {
            score += 35;
        }
        if (small(id)) {
            score -= 25;
        }
        if (lower.contains("preview") || lower.contains("beta")) {
            score -= 4;
        }
        return score;
    }

    /** A ranking score for the fast model: small but capable chat models first. */
    static double fastScore(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        if (!small(id)) {
            return -100;
        }
        double size = size(id);
        double score = 20;
        if (lower.contains("gpt-oss")) {
            score += 40;
        } else if (lower.contains("instant") || lower.contains("mini") || lower.contains("flash")) {
            score += 30;
        } else if (lower.contains("qwen") || lower.contains("llama")) {
            score += 20;
        }
        if (size > 0) {
            score += Math.min(size, 32) / 4;
        }
        if (size > 0 && size < 3) {
            score -= 30;
        }
        return score;
    }

    /** The best main model in [models], or null when none is a chat model. */
    static String pickMain(List<String> models) {
        String best = null;
        double top = -1e9;
        for (String id : chatModels(models)) {
            double score = mainScore(id);
            if (score > top) {
                top = score;
                best = id;
            }
        }
        return best;
    }

    /** The best fast model in [models] other than [main], or [main] when none fits. */
    static String pickFast(List<String> models, String main) {
        String best = null;
        double top = 0;
        for (String id : chatModels(models)) {
            if (id.equals(main)) {
                continue;
            }
            double score = fastScore(id);
            if (score > top) {
                top = score;
                best = id;
            }
        }
        return best == null ? main : best;
    }

    /**
     * Lists the provider's models and, unless the listener chose models by hand, saves the best
     * main and fast models. Returns the chat models, or null when the list could not be read.
     */
    static List<String> discover(DjSettings settings) {
        try {
            List<String> all = new DjLlm(settings).models();
            List<String> chat = chatModels(all);
            if (!chat.isEmpty() && (!settings.modelsPinned() || !chat.contains(settings.model()))) {
                save(settings, chat);
            }
            return chat;
        } catch (Throwable error) {
            return null;
        }
    }

    private static void save(DjSettings settings, List<String> chat) {
        String main = pickMain(chat);
        if (main == null) {
            return;
        }
        settings.put("model", main);
        settings.put("fastModel", pickFast(chat, main));
        settings.put("modelsPinned", false);
        DjLlm.MISSING.clear();
    }

    /**
     * Saves [key] (unless it is null, which keeps the saved key) and checks it against the
     * provider: first by listing models, then, when the provider has no model list, with a
     * one-word chat request. Only an authentication or network failure rejects the key.
     * Runs network requests, so call it off the main thread.
     */
    static Result connect(DjSettings settings, String key) {
        if (key != null && !settings.setKey(key)) {
            return new Result(false, "Couldn't store the key on this phone. Try again.", "", "", new ArrayList<String>());
        }
        DjLlm.MISSING.clear();
        DjLlm.coolUntil = 0;
        DjLlm llm = new DjLlm(settings);
        if (!llm.ready()) {
            return new Result(false, "The endpoint must start with https://", "", "", new ArrayList<String>());
        }
        String listError;
        try {
            List<String> chat = chatModels(llm.models());
            if (!chat.isEmpty() && (!settings.modelsPinned() || !chat.contains(settings.model()))) {
                save(settings, chat);
            }
            return new Result(true, "", settings.model(), settings.fastModel(), chat);
        } catch (Throwable error) {
            listError = String.valueOf(error.getMessage());
        }
        if (rejected(listError)) {
            return new Result(false, DjLlm.brief(listError), "", "", new ArrayList<String>());
        }
        try {
            llm.chat(llm.model, "Reply with exactly one word: ready", "ping", false, 16, 0, 20000);
            return new Result(true, "", settings.model(), settings.fastModel(), new ArrayList<String>());
        } catch (Throwable error) {
            String message = String.valueOf(error.getMessage());
            if (rejected(message)) {
                return new Result(false, DjLlm.brief(message), "", "", new ArrayList<String>());
            }
            if (message.startsWith("HTTP ")) {
                // The provider answered and accepted the key; the model name may still need choosing.
                return new Result(true, "Key works. Pick a model under Advanced.", settings.model(), settings.fastModel(),
                        new ArrayList<String>());
            }
            return new Result(false, "No connection to the AI provider", "", "", new ArrayList<String>());
        }
    }

    private static boolean rejected(String message) {
        return message.startsWith("HTTP 401") || message.startsWith("HTTP 403");
    }
}
