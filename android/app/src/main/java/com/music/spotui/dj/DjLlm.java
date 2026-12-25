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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class DjLlm {
    static volatile String lastError = "";
    static final java.util.Set<String> MISSING = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    static volatile long coolUntil;

    final String base;
    final String key;
    final String model;
    final String fastModel;
    private final DjSettings settings;
    private boolean healed;

    DjLlm(DjSettings settings) {
        this.settings = settings;
        String b = settings.base();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        base = b;
        key = settings.key();
        model = settings.model();
        String fast = settings.fastModel();
        fastModel = MISSING.contains(fast) ? model : fast;
    }

    boolean ready() {
        return base.startsWith("https://") || base.startsWith("http://localhost")
                || base.startsWith("http://127.0.0.1") || base.startsWith("http://10.");
    }

    boolean usable() {
        return ready() && (key.length() > 0 || !base.contains("api.groq.com")) && System.currentTimeMillis() >= coolUntil;
    }

    private HttpURLConnection open(String path, String method, int readMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(12000);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept", "application/json");
        if (key.length() > 0) {
            c.setRequestProperty("Authorization", "Bearer " + key);
        }
        return c;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = input.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 8 * 1024 * 1024) {
                    throw new IllegalStateException("response too large");
                }
            }
            return out.toByteArray();
        }
    }

    /** True when [message] says the requested model does not exist or was retired. */
    static boolean modelGone(String message) {
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return (message.startsWith("HTTP 404") || message.startsWith("HTTP 400"))
                && lower.contains("model")
                && (lower.contains("not exist") || lower.contains("not found") || lower.contains("decommission")
                || lower.contains("deprecated") || lower.contains("does not have access") || lower.contains("unknown"));
    }

    static String brief(String error) {
        if (error == null || error.length() == 0) {
            return "";
        }
        String lower = error.toLowerCase(java.util.Locale.ROOT);
        if (error.startsWith("HTTP 429")) {
            return "rate limited, slowing down";
        }
        if (error.startsWith("HTTP 401")) {
            return "API key rejected";
        }
        if (error.startsWith("HTTP 403")) {
            return "blocked on this network";
        }
        if (lower.contains("model") && error.startsWith("HTTP 404")) {
            return "model not found";
        }
        return error.length() > 60 ? error.substring(0, 60) + "…" : error;
    }

    private static String errorText(int code, byte[] body) {
        String message = "";
        try {
            JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject error = json.optJSONObject("error");
            message = error != null ? error.optString("message") : json.optString("message");
        } catch (Throwable ignored) {
        }
        if (message.length() > 160) {
            message = message.substring(0, 160);
        }
        return "HTTP " + code + (message.length() > 0 ? ": " + message : "");
    }

    private byte[] post(String path, JSONObject body, String accept, int readMs) throws Exception {
        if (!ready()) {
            throw new IllegalStateException("AI endpoint must use https");
        }
        HttpURLConnection c = open(path, "POST", readMs);
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            if (accept != null) {
                c.setRequestProperty("Accept", accept);
            }
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(payload);
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) {
                byte[] err = readAll(c.getErrorStream());
                if (code == 429) {
                    String retry = c.getHeaderField("retry-after");
                    long wait = 20000;
                    try {
                        wait = (long) (Double.parseDouble(retry) * 1000);
                    } catch (Throwable ignored) {
                    }
                    coolUntil = System.currentTimeMillis() + Math.max(5000, Math.min(120000, wait));
                }
                String text = errorText(code, err);
                lastError = text;
                throw new IllegalStateException(text);
            }
            lastError = "";
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    String chat(String useModel, String system, String user, boolean json, int maxTokens, double temperature) throws Exception {
        return chat(useModel, system, user, json, maxTokens, temperature, 45000);
    }

    String chat(String useModel, String system, String user, boolean json, int maxTokens, double temperature, int readMs) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", useModel);
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", system));
        messages.put(new JSONObject().put("role", "user").put("content", user));
        body.put("messages", messages);
        body.put("temperature", temperature);
        body.put("max_tokens", maxTokens);
        String lower = useModel.toLowerCase(java.util.Locale.ROOT);
        boolean reasoning = lower.contains("qwen3") || lower.contains("gpt-oss") || lower.contains("deepseek-r1") || lower.contains("reason");
        if (reasoning) {
            body.put("reasoning_effort", lower.contains("gpt-oss") ? "low" : "none");
        }
        if (json) {
            body.put("response_format", new JSONObject().put("type", "json_object"));
        }
        byte[] raw;
        try {
            raw = post("/chat/completions", body, null, readMs);
        } catch (IllegalStateException error) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            if (message.startsWith("HTTP 404") && !useModel.equals(model) && message.contains("model")) {
                MISSING.add(useModel);
                return chat(model, system, user, json, maxTokens, temperature, readMs);
            }
            if (useModel.equals(model) && modelGone(message) && settings != null && !healed) {
                // The saved main model is no longer offered (providers retire models). Choose a
                // new pair from the provider's model list once and retry with it.
                healed = true;
                java.util.List<String> chat = DjModels.discover(settings);
                if (chat != null && !chat.isEmpty() && !settings.model().equals(useModel)) {
                    return new DjLlm(settings).chat(settings.model(), system, user, json, maxTokens, temperature, readMs);
                }
                throw error;
            }
            if (message.startsWith("HTTP 400")) {
                body.remove("reasoning_effort");
                body.remove("response_format");
                raw = post("/chat/completions", body, null, readMs);
            } else {
                throw error;
            }
        }
        JSONObject response = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new IllegalStateException("empty AI reply");
        }
        JSONObject message = choices.getJSONObject(0).optJSONObject("message");
        String content = message == null ? "" : message.optString("content", "");
        return stripThinking(content).trim();
    }

    static String stripDirections(String text) {
        return text.replaceAll("\\[[^\\]]{1,32}\\]", "").replaceAll("\\s{2,}", " ").trim();
    }

    static String stripThinking(String text) {
        String out = text;
        int open = out.indexOf("<think>");
        while (open >= 0) {
            int close = out.indexOf("</think>", open);
            if (close < 0) {
                out = out.substring(0, open);
                break;
            }
            out = out.substring(0, open) + out.substring(close + 8);
            open = out.indexOf("<think>");
        }
        return out;
    }

    static JSONObject json(String text) throws Exception {
        String t = text.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            t = nl < 0 ? t : t.substring(nl + 1);
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3);
            }
        }
        int start = t.indexOf('{');
        int end = t.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("AI reply was not JSON");
        }
        return new JSONObject(t.substring(start, end + 1));
    }

    List<String> models() throws Exception {
        HttpURLConnection c = open("/models", "GET", 15000);
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) {
                String text = errorText(code, readAll(c.getErrorStream()));
                lastError = text;
                throw new IllegalStateException(text);
            }
            JSONObject json = new JSONObject(new String(readAll(c.getInputStream()), StandardCharsets.UTF_8));
            JSONArray data = json.optJSONArray("data");
            List<String> out = new ArrayList<String>();
            for (int i = 0; data != null && i < data.length(); i++) {
                String id = data.getJSONObject(i).optString("id");
                if (id.length() > 0) {
                    out.add(id);
                }
            }
            Collections.sort(out);
            lastError = "";
            return out;
        } finally {
            c.disconnect();
        }
    }

    private static final String TAG_SYSTEM = "You are a music analyst. Estimate how each recording sounds using your knowledge of the song and artist. "
            + "Reply only with JSON: {\"tracks\":[{\"i\":index,\"energy\":0-100,\"valence\":0-100,\"dance\":0-100,\"acoustic\":0-100,\"bpm\":number,"
            + "\"year\":release year or 0,\"tags\":[up to 5 short lowercase genre or mood tags],\"known\":true if you recognise this exact song}]}. "
            + "valence means musical positivity. Use the artist's typical sound when unsure and set known to false.";

    Map<String, DjFeatures> tag(List<DjTrack> tracks) throws Exception {
        StringBuilder user = new StringBuilder("Tracks:\n");
        for (int i = 0; i < tracks.size(); i++) {
            DjTrack t = tracks.get(i);
            user.append(i).append(". ").append(t.title).append(" — ").append(t.artist);
            if (t.album.length() > 0 && !t.album.equalsIgnoreCase(t.title)) {
                user.append(" (").append(t.album).append(')');
            }
            user.append('\n');
        }
        String reply = chat(model, TAG_SYSTEM, user.toString(), true, Math.min(1400, 70 * tracks.size() + 120), 0.2);
        JSONArray items = json(reply).optJSONArray("tracks");
        Map<String, DjFeatures> out = new HashMap<String, DjFeatures>();
        for (int k = 0; items != null && k < items.length(); k++) {
            JSONObject o = items.optJSONObject(k);
            if (o == null) {
                continue;
            }
            int i = o.optInt("i", -1);
            if (i < 0 || i >= tracks.size()) {
                continue;
            }
            double bpm = o.optDouble("bpm", 110);
            float tempo = (float) Math.max(0, Math.min(1, (bpm - 60) / 120.0));
            List<String> tags = new ArrayList<String>();
            JSONArray t = o.optJSONArray("tags");
            for (int j = 0; t != null && j < t.length(); j++) {
                tags.add(t.optString(j));
            }
            boolean known = o.optBoolean("known", false);
            float[] v = {
                pct(o, "energy"), pct(o, "valence"), pct(o, "dance"), pct(o, "acoustic"), tempo
            };
            out.put(tracks.get(i).sid, new DjFeatures(v, known ? 0.8f : 0.45f, tags, o.optInt("year", 0)));
        }
        return out;
    }

    private static float pct(JSONObject o, String key) {
        double v = o.optDouble(key, 50);
        if (Double.isNaN(v)) {
            v = 50;
        }
        return (float) Math.max(0, Math.min(1, v / 100.0));
    }

    static final class Suggestion {
        final String artist;
        final String title;
        final String why;

        Suggestion(String artist, String title, String why) {
            this.artist = artist;
            this.title = title;
            this.why = why;
        }
    }

    private static final String CURATE_SYSTEM = "You are Spotishit's personal DJ and music curator. You receive a listener's real taste profile and a requested vibe. "
            + "Suggest real, existing songs that this person is likely to love but probably has not played. Mix: about a third deeper cuts from artists they already love, "
            + "two thirds from closely related artists they have not listed. Avoid artists they often skip. Never invent songs. "
            + "Reply only with JSON: {\"songs\":[{\"artist\":\"...\",\"title\":\"...\",\"why\":\"max 8 words\"}]}";

    List<Suggestion> curate(String profile, DjMood mood, List<String> avoidTitles, int count) throws Exception {
        StringBuilder user = new StringBuilder();
        user.append("Taste profile:\n").append(profile).append("\nRequested vibe: ").append(mood.name);
        if (mood.prompt.length() > 0) {
            user.append(" (\"").append(mood.prompt).append("\")");
        }
        user.append("; ").append(mood.describe()).append(".\n");
        if (!avoidTitles.isEmpty()) {
            user.append("Do not suggest these, already queued or played: ").append(String.join("; ", avoidTitles)).append('\n');
        }
        user.append("Give ").append(count).append(" songs.");
        JSONArray items = json(chat(model, CURATE_SYSTEM, user.toString(), true, 1600, 0.8)).optJSONArray("songs");
        List<Suggestion> out = new ArrayList<Suggestion>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String artist = o.optString("artist").trim();
            String title = o.optString("title").trim();
            if (artist.length() > 0 && title.length() > 0) {
                out.add(new Suggestion(artist, title, o.optString("why").trim()));
            }
        }
        return out;
    }

    private static final String MOOD_SYSTEM = "Translate a music request into DJ settings. Reply only with JSON: {\"name\":\"2-4 word title\","
            + "\"energy\":0-100 or null,\"valence\":0-100 or null,\"dance\":0-100 or null,\"acoustic\":0-100 or null,\"tempo\":0-100 or null,"
            + "\"familiarity\":0-100 (100 = only songs they know, 0 = only new),\"tags\":[genres or moods wanted],\"avoid\":[genres or moods to avoid],"
            + "\"era_from\":year or 0,\"era_to\":year or 0,\"sets\":[which of on_repeat, recent, throwbacks, liked, deep_cuts, discover, ai_picks the listener asked for; empty if they did not ask for specific kinds of songs]}. "
            + "on_repeat means songs they have played many times lately, recent means what they played in the last few days. "
            + "Use null for anything the request does not imply.";

    DjMood interpret(String prompt, DjMood base) throws Exception {
        JSONObject o = json(chat(fastModel, MOOD_SYSTEM, prompt, true, 300, 0.2, 12000));
        DjMood m = DjMood.fromPrompt(prompt, base);
        String name = o.optString("name").trim();
        if (name.length() > 0) {
            m.name = DjMood.shortName(name);
        }
        String[] keys = {"energy", "valence", "dance", "acoustic", "tempo"};
        for (int i = 0; i < keys.length; i++) {
            if (o.has(keys[i]) && !o.isNull(keys[i])) {
                double v = o.optDouble(keys[i], Double.NaN);
                if (!Double.isNaN(v)) {
                    m.override(i, (float) (v / 100.0), 0.9f);
                }
            }
        }
        if (o.has("familiarity") && !o.isNull("familiarity")) {
            double f = o.optDouble("familiarity", Double.NaN);
            if (!Double.isNaN(f)) {
                m.familiarity = DjMood.clamp((float) (f / 100.0));
            }
        }
        JSONArray tags = o.optJSONArray("tags");
        for (int i = 0; tags != null && i < tags.length() && m.want.size() < 6; i++) {
            String t = DjFeatures.normTag(tags.optString(i));
            if (t.length() > 0 && !m.want.contains(t)) {
                m.want.add(t);
            }
        }
        JSONArray avoid = o.optJSONArray("avoid");
        for (int i = 0; avoid != null && i < avoid.length() && m.avoid.size() < 6; i++) {
            String t = DjFeatures.normTag(avoid.optString(i));
            if (t.length() > 0 && !m.avoid.contains(t)) {
                m.avoid.add(t);
            }
        }
        JSONArray sets = o.optJSONArray("sets");
        if (sets != null && sets.length() > 0) {
            m.focus.clear();
            for (int i = 0; i < sets.length(); i++) {
                String set = sets.optString(i).toLowerCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_');
                if (set.contains("repeat") || set.contains("rotation")) {
                    m.focus.add(DjPlanner.ROTATION);
                } else if (set.contains("recent")) {
                    m.focus.add(DjPlanner.RECENT);
                } else if (set.contains("throwback")) {
                    m.focus.add(DjPlanner.THROWBACK);
                } else if (set.contains("liked")) {
                    m.focus.add(DjPlanner.FORGOTTEN);
                    m.focus.add(DjPlanner.ROTATION);
                } else if (set.contains("deep")) {
                    m.focus.add(DjPlanner.DEEP);
                } else if (set.contains("discover")) {
                    m.focus.add(DjPlanner.DISCOVER);
                } else if (set.contains("ai")) {
                    m.focus.add(DjPlanner.AI);
                }
            }
            boolean familiarOnly = true;
            for (int lane : m.focus) {
                if (lane == DjPlanner.DISCOVER || lane == DjPlanner.AI || lane == DjPlanner.DEEP) {
                    familiarOnly = false;
                }
            }
            if (familiarOnly && !m.focus.isEmpty()) {
                m.familiarity = Math.max(m.familiarity, 0.9f);
            }
        }
        int from = o.optInt("era_from", 0);
        int to = o.optInt("era_to", 0);
        if (from > 1900 && from < 2100) {
            m.eraFrom = from;
            m.eraTo = to >= from ? to : from + 9;
        }
        return m;
    }

    private static final String VOICE_SYSTEM = "You are the voice of Spotishit DJ, a warm, witty radio DJ who knows this listener personally. "
            + "Write what you say out loud before the next songs play. Rules: one or two short sentences, at most 32 words, natural spoken English, "
            + "no emojis, no hashtags, no stage directions, no quotation marks. Mention at most two song or artist names exactly as given. "
            + "Only use facts given to you; never invent stats, release dates or trivia. Vary your openings. Reply with JSON {\"line\":\"...\"}.";

    private static final String TAGS = " Start the line with exactly one vocal direction in square brackets that fits the moment, chosen from [cheerful], [friendly], [casual], [warm], [excited], [confidently], [dramatic], [deadpan], [sarcastic], [whisper]. "
            + "You may add one more direction mid-line if the mood shifts. Keep the whole line under 190 characters including directions.";

    String narrate(String profile, String context) throws Exception {
        return narrate(profile, context, false);
    }

    String narrate(String profile, String context, boolean directions) throws Exception {
        String user = "What you know about the listener:\n" + profile + "\nMoment:\n" + context;
        String system = directions ? VOICE_SYSTEM.replace("no stage directions, ", "") + TAGS : VOICE_SYSTEM;
        String line = json(chat(fastModel, system, user, true, 180, 0.9, 9000)).optString("line").trim();
        line = line.replace("\"", "").replace("*", "");
        if (!directions) {
            line = stripDirections(line);
        }
        if (line.length() > 260) {
            line = line.substring(0, 260);
            int stop = line.lastIndexOf('.');
            if (stop > 80) {
                line = line.substring(0, stop + 1);
            }
        }
        return line;
    }

}
