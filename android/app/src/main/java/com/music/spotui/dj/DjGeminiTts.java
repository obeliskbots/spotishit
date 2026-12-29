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
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The online DJ voice: sends each announcement's text to the Gemini API's text-to-speech models
 * ({@code POST /v1beta/interactions}, Gemini 3.8 Flash TTS by default) with the listener's own
 * Gemini API key and saves the returned 24 kHz WAV audio. A leading direction such as
 * {@code [cheerful]} becomes the line's speaking style, and other bracketed directions are
 * removed, because the model may read text inside the transcript aloud.
 *
 * Without a network connection no request is made. After a failed request the voice rests for a
 * short while; [DjVoice] then uses the on-device Supertonic voice when it is installed.
 */
final class DjGeminiTts {
    static final String API = "https://generativelanguage.googleapis.com/v1beta";
    /** Where listeners create a Gemini API key. */
    static final String KEYS_PAGE = "https://aistudio.google.com/apikey";

    /** The 30 prebuilt Gemini voices with Google's one-word descriptions. */
    static final String[][] VOICES = {
            {"Puck", "Upbeat"}, {"Zephyr", "Bright"}, {"Fenrir", "Excitable"}, {"Sadachbia", "Lively"},
            {"Laomedeia", "Upbeat"}, {"Achird", "Friendly"}, {"Aoede", "Breezy"}, {"Zubenelgenubi", "Casual"},
            {"Kore", "Firm"}, {"Charon", "Informative"}, {"Leda", "Youthful"}, {"Orus", "Firm"},
            {"Callirrhoe", "Easy-going"}, {"Autonoe", "Bright"}, {"Enceladus", "Breathy"}, {"Iapetus", "Clear"},
            {"Umbriel", "Easy-going"}, {"Algieba", "Smooth"}, {"Despina", "Smooth"}, {"Erinome", "Clear"},
            {"Algenib", "Gravelly"}, {"Rasalgethi", "Informative"}, {"Achernar", "Soft"}, {"Alnilam", "Firm"},
            {"Schedar", "Even"}, {"Gacrux", "Mature"}, {"Pulcherrima", "Forward"}, {"Vindemiatrix", "Gentle"},
            {"Sadaltager", "Knowledgeable"}, {"Sulafat", "Warm"},
    };

    private static final Pattern DIRECTION = Pattern.compile("\\[([^\\]]{1,32})\\]");
    private static volatile long restUntil;
    static volatile String lastError = "";

    private DjGeminiTts() {
    }

    /** Renders [raw] to [out] as WAV. Returns false without a key or connection, or on failure. */
    static boolean render(Context context, DjSettings settings, String raw, File out) {
        String key = settings.ttsKey();
        if (key.isEmpty() || System.currentTimeMillis() < restUntil || !online(context)) {
            return false;
        }
        String[] parts = split(raw == null ? "" : raw);
        if (parts[0].isEmpty()) {
            return false;
        }
        File temporary = null;
        HttpURLConnection c = null;
        try {
            JSONObject text = new JSONObject().put("type", "text").put("text", parts[0]);
            String style = parts[1].isEmpty() ? "warm, upbeat radio DJ" : parts[1] + ", radio DJ";
            text.put("annotations", new JSONArray().put(new JSONObject().put("type", "speech_metadata").put("style", style)));
            JSONObject body = new JSONObject();
            body.put("model", settings.ttsModel());
            body.put("input", new JSONArray().put(new JSONObject().put("type", "user_input").put("content", new JSONArray().put(text))));
            body.put("response_format", new JSONObject().put("type", "audio").put("mime_type", "audio/wav").put("sample_rate", 24000));
            body.put(
                    "generation_config",
                    new JSONObject().put("speech_config", new JSONArray().put(new JSONObject().put("voice", settings.ttsVoice()))));
            body.put("stream", false);
            c = open("/interactions", "POST", key, 20000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(payload.length);
            try (OutputStream o = c.getOutputStream()) {
                o.write(payload);
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) {
                String error = errorText(code, read(c.getErrorStream()));
                lastError = error;
                restUntil = System.currentTimeMillis() + (code == 429 ? 60_000L : 20_000L);
                Log.w(DjSource.TAG, "Online DJ voice failed: " + error);
                return false;
            }
            byte[] audio = audio(new JSONObject(new String(read(c.getInputStream()), StandardCharsets.UTF_8)));
            if (audio == null || audio.length < 1024) {
                lastError = "no audio in the reply";
                return false;
            }
            if (!isWav(audio)) {
                audio = wav(audio, 24000);
            }
            File dir = out.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            temporary = File.createTempFile("dj-online-", ".wav", dir);
            try (FileOutputStream file = new FileOutputStream(temporary)) {
                file.write(audio);
            }
            if (!temporary.renameTo(out)) {
                return false;
            }
            temporary = null;
            lastError = "";
            return true;
        } catch (Throwable error) {
            lastError = String.valueOf(error.getMessage());
            restUntil = System.currentTimeMillis() + 20_000L;
            Log.w(DjSource.TAG, "Online DJ voice failed", error);
            return false;
        } finally {
            if (c != null) {
                c.disconnect();
            }
            if (temporary != null) {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
            }
        }
    }

    /**
     * Splits a DJ line into the spoken text and a style: the first bracketed direction becomes
     * the style, and every bracketed direction is removed from the text.
     */
    static String[] split(String raw) {
        Matcher m = DIRECTION.matcher(raw);
        String style = m.find() ? m.group(1).trim() : "";
        String text = DIRECTION.matcher(raw).replaceAll("").replaceAll("\\s{2,}", " ").trim();
        return new String[] {text, style};
    }

    /** Finds the base64 audio in an Interactions reply: the first part whose type is audio. */
    static byte[] audio(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String data = o.optString("data", "");
            if ("audio".equals(o.optString("type")) && !data.isEmpty()) {
                return Base64.decode(data, Base64.DEFAULT);
            }
            JSONObject inline = o.optJSONObject("inlineData");
            if (inline != null && inline.optString("mimeType").startsWith("audio") && !inline.optString("data").isEmpty()) {
                return Base64.decode(inline.optString("data"), Base64.DEFAULT);
            }
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                byte[] found = audio(o.opt(keys.next()));
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                byte[] found = audio(a.opt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    static boolean isWav(byte[] audio) {
        return audio.length > 12 && audio[0] == 'R' && audio[1] == 'I' && audio[2] == 'F' && audio[3] == 'F';
    }

    /** Wraps 16-bit mono PCM at [rate] Hz in a WAV header. */
    static byte[] wav(byte[] pcm, int rate) {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length).put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm);
        return b.array();
    }

    /**
     * Checks [key] by listing the API's models. Returns null when the key works, or a short
     * reason when it does not.
     */
    static String check(String key) {
        HttpURLConnection c = null;
        try {
            c = open("/models?pageSize=1", "GET", key, 15000);
            int code = c.getResponseCode();
            if (code / 100 == 2) {
                restUntil = 0;
                return null;
            }
            if (code == 400 || code == 401 || code == 403) {
                return "API key rejected";
            }
            return errorText(code, read(c.getErrorStream()));
        } catch (Throwable error) {
            return "No connection to the Gemini API";
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** True when the phone has a network connection that reaches the internet. */
    static boolean online(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities caps = cm == null ? null : com.music.spotui.net.ActiveNetwork.capabilities(cm);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable error) {
            return true;
        }
    }

    private static HttpURLConnection open(String path, String method, String key, int readMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(6000);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("x-goog-api-key", key);
        return c;
    }

    private static byte[] read(InputStream in) throws Exception {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (n == 0 || n > 16 * 1024 * 1024 - out.size())
                    throw new java.io.IOException("Invalid or oversized audio response");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String errorText(int code, byte[] body) {
        String message = "";
        try {
            JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject error = json.optJSONObject("error");
            message = error != null ? error.optString("message") : json.optString("message");
        } catch (Throwable ignored) {
        }
        if (code == 429) {
            return "Gemini rate limit reached";
        }
        if (message.length() > 120) {
            message = message.substring(0, 120);
        }
        return "HTTP " + code + (message.isEmpty() ? "" : ": " + message);
    }
}
