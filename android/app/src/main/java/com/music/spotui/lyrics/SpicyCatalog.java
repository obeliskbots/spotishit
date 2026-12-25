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

import static java.net.HttpURLConnection.HTTP_NOT_FOUND;
import static java.net.HttpURLConnection.HTTP_OK;
import static java.net.HttpURLConnection.HTTP_UNAVAILABLE;

import android.content.Context;
import android.content.SharedPreferences;
import com.music.spotui.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Configures Spicy Lyrics access and decodes catalog lyrics for the player. */
public final class SpicyCatalog {
    public static final int LOOKUP_VERSION = 5;
    static final long RETRY_DELAY_MS = 60_000L;
    static final int MAX_LYRICS_BYTES = 4 * 1024 * 1024;
    private static final long CACHE_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000;
    private static final String KEY_PREFERENCE = "spicy_client_key";
    private static final Pattern CLIENT_KEY = Pattern.compile("sl_pk_[A-Za-z0-9_-]{8,480}");
    private static final Pattern TRACK_ID =
            Pattern.compile("(?:spotify:track:|/track/|^)([A-Za-z0-9]{22})(?:[?/:|\\s]|$)");

    private static volatile String bundledClientKey;
    private static volatile long retryAt;

    private SpicyCatalog() {}

    public static String clientKey(Context context) {
        String personalKey = personalKey(context);
        if (!personalKey.isEmpty()) return personalKey;
        if (!BuildConfig.SPICY_LYRICS_CLIENT_KEY.isEmpty()) return BuildConfig.SPICY_LYRICS_CLIENT_KEY;

        String key = bundledClientKey;
        if (key != null) return key;
        synchronized (SpicyCatalog.class) {
            if (bundledClientKey == null) {
                try (InputStream input = context.getAssets().open("spicy/provider.json")) {
                    String value = readJson(input, 4096).optString("publishableClientKey");
                    bundledClientKey = CLIENT_KEY.matcher(value).matches() ? value : "";
                } catch (IOException | JSONException ignored) {
                    bundledClientKey = "";
                }
            }
            return bundledClientKey;
        }
    }

    static boolean savePersonalKey(Context context, String value) {
        if (!value.isEmpty() && !CLIENT_KEY.matcher(value).matches()) return false;
        SharedPreferences.Editor editor = settings(context).edit();
        if (value.isEmpty()) editor.remove(KEY_PREFERENCE);
        else editor.putString(KEY_PREFERENCE, value);
        editor.apply();
        return true;
    }

    public static boolean usesSharedKey(Context context) {
        return personalKey(context).isEmpty();
    }

    private static String personalKey(Context context) {
        String value = settings(context).getString(KEY_PREFERENCE, "").trim();
        return CLIENT_KEY.matcher(value).matches() ? value : "";
    }

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE);
    }

    static String trackId(String value) {
        if (value == null) return "";
        Matcher match = TRACK_ID.matcher(value);
        return match.find() ? match.group(1) : "";
    }

    static long retryAt() {
        return retryAt;
    }

    static boolean hasLyrics(int status) throws HttpError {
        if (status == HTTP_OK) return true;
        if (status == HTTP_NOT_FOUND) return false;
        if (status == 429 || status == HTTP_UNAVAILABLE) {
            retryAt = System.currentTimeMillis() + RETRY_DELAY_MS;
        }
        throw new HttpError(status);
    }

    static final class HttpError extends IOException {
        HttpError(int status) {
            super("Spicy Lyrics returned HTTP " + status);
        }
    }

    static JSONObject parseResponse(JSONObject response, String track) throws IOException, JSONException {
        if (!hasLyrics(response.getInt("Status"))) return null;

        JSONObject body = response.getJSONObject("Body");
        JSONObject data = normalize(body, track);
        if (data == null) return null;
        if ("lrc-red".equals(body.optString("source_via"))) {
            data.put("source", data.optString("source") + " via lrc.red")
                    .put("sourceUrl", "https://lrc.red/");
        }
        return data.put("catalog", true)
                .put("catalogRemote", true)
                .put("exactMatch", true)
                .put("providerVersion", LOOKUP_VERSION);
    }

    /** Whether a stored response is to be asked for again. One from the future was stored under a wrong date. */
    static boolean expired(JSONObject data, long now) {
        if (data == null || !data.optBoolean("catalogRemote")) return false;
        long age = now - data.optLong("savedAt");
        return age < 0 || age >= CACHE_LIFETIME_MS;
    }

    public static int quality(JSONObject data) {
        JSONArray lines = data == null ? null : data.optJSONArray("lines");
        if (lines == null || lines.length() == 0) return 0;

        boolean words = false;
        boolean opposite = false;
        boolean backing = false;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            JSONArray syllables = line.optJSONArray("words");
            words |= syllables != null && syllables.length() > 0;
            opposite |= line.optBoolean("opposite");
            JSONArray background = line.optJSONArray("background");
            backing |= background != null && background.length() > 0;
        }
        String mode = data.optString("mode");
        int rank = "Static".equals(mode) ? 100 : 200;
        if ("Syllable".equals(mode) && words) rank = 300;
        return rank + (data.optBoolean("catalog") ? 10 : 0) + (opposite ? 1 : 0) + (backing ? 1 : 0);
    }

    /** Whether [first] and [second] have the same lines at the same times. */
    static boolean sameLines(JSONObject first, JSONObject second) {
        JSONArray a = first == null ? null : first.optJSONArray("lines"), b = second == null ? null : second.optJSONArray("lines");
        if (a == null || b == null || a.length() != b.length()) return a == b;
        for (int i = 0; i < a.length(); i++) {
            JSONObject one = a.optJSONObject(i), other = b.optJSONObject(i);
            if (one == null || other == null) {
                if (one != other) return false;
                continue;
            }
            if (one.optLong("start") != other.optLong("start") || !one.optString("text").equals(other.optString("text"))) return false;
        }
        return true;
    }

    public static boolean needsLookup(JSONObject data, long now, long forceAfter) {
        return quality(data) == 0 || expired(data, now)
                || data.optInt("providerVersion") < LOOKUP_VERSION
                || now >= data.optLong("lookupAfter")
                || data.optLong("lookupAt") < forceAfter;
    }

    static long lookupAfter(JSONObject data, long now) {
        long refreshInterval = quality(data) >= 300 ? 3 * 24 * 60 * 60_000L : 15 * 60_000L;
        return now + refreshInterval;
    }

    public static JSONObject local(Context context, String track) {
        if (!track.matches("[A-Za-z0-9]{22}")) return null;
        try (InputStream input = context.getAssets().open("spicy/catalog/" + track + ".json")) {
            JSONObject data = normalize(readJson(input, MAX_LYRICS_BYTES), track);
            if (data == null) return null;
            long now = System.currentTimeMillis();
            return data.put("catalog", true)
                    .put("catalogLocal", true)
                    .put("providerVersion", LOOKUP_VERSION)
                    .put("lookupAt", now)
                    .put("lookupAfter", lookupAfter(data, now));
        } catch (IOException | JSONException ignored) {
            return null;
        }
    }

    static JSONObject readJson(InputStream input, int maxBytes) throws IOException, JSONException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > maxBytes) throw new IOException("Lyrics response too large");
            output.write(buffer, 0, count);
        }
        return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
    }

    private static JSONObject normalize(JSONObject raw, String track) throws IOException, JSONException {
        String id = trackId(raw.optString("id"));
        String uri = trackId(raw.optString("uri"));
        if ((!id.isEmpty() && !id.equals(track)) || (!uri.isEmpty() && !uri.equals(track))) {
            throw new IOException("Wrong exact lyric track");
        }

        String mode = raw.optString("Type", "Static");
        JSONArray content = raw.optJSONArray("Content");
        if (content == null && "Static".equals(raw.optString("Type"))) content = raw.optJSONArray("Lines");
        if (content == null) return null;

        JSONArray lines = new JSONArray();
        for (int i = 0; i < content.length(); i++) {
            Object item = content.get(i);
            JSONObject line = item instanceof JSONObject ? (JSONObject) item
                    : new JSONObject().put("Text", String.valueOf(item));
            JSONObject lead = line.optJSONObject("Lead");
            JSONObject normalized = group(lead == null ? line : lead, mode);
            if (normalized.optString("text").trim().isEmpty()) continue;

            normalized.put("opposite", line.optBoolean("OppositeAligned"));
            JSONArray background = line.optJSONArray("Background");
            if (background != null) {
                JSONArray groups = new JSONArray();
                for (int b = 0; b < background.length(); b++) {
                    groups.put(group(background.getJSONObject(b), mode));
                }
                normalized.put("background", groups);
            }
            lines.put(normalized);
        }
        if (lines.length() == 0) return null;

        String provider = raw.optString("source");
        String source;
        switch (provider) {
            case "spotify":
            case "spt":
                source = "Spotify";
                break;
            case "apple_music":
            case "aml":
                source = "Apple Music";
                break;
            case "spicy_lyrics":
            case "spl":
                source = "Spicy Lyrics";
                break;
            default:
                source = "Unknown source";
        }
        JSONObject attribution = raw.optJSONObject("TTMLUploadMetadata");
        return new JSONObject().put("mode", mode)
                .put("source", source)
                .put("provider", provider)
                .put("attribution", attribution == null ? raw.opt("UploadAttribution") : attribution)
                .put("credits", raw.opt("SongWriters"))
                .put("lines", lines);
    }

    /**
     * Whether a space belongs between the Latin forms of [before] and [after]. Japanese and
     * Chinese are written without spaces, so their parts count as one word, and their Latin
     * letters would otherwise run together along the whole line. In Japanese a word mostly begins
     * where hiragana ends; in Chinese every character is a syllable of its own.
     */
    static boolean separateInLatin(String before, String after, boolean japanese) {
        if (before.isEmpty() || after.isEmpty()) return false;
        Character.UnicodeScript last = Character.UnicodeScript.of(before.codePointBefore(before.length()));
        Character.UnicodeScript first = Character.UnicodeScript.of(after.codePointAt(0));
        if (!japanese) return last == Character.UnicodeScript.HAN && first == Character.UnicodeScript.HAN;
        return last == Character.UnicodeScript.HIRAGANA && first == Character.UnicodeScript.KATAKANA
                || kana(last) && first == Character.UnicodeScript.HAN;
    }

    private static boolean kana(Character.UnicodeScript script) {
        return script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA;
    }

    private static boolean hasKana(JSONArray syllables) {
        for (int i = 0; i < syllables.length(); i++) {
            JSONObject syllable = syllables.optJSONObject(i);
            if (syllable != null && syllable.optString("Text").codePoints().anyMatch(letter -> kana(Character.UnicodeScript.of(letter)))) return true;
        }
        return false;
    }

    private static JSONObject group(JSONObject raw, String mode) throws JSONException {
        JSONArray syllables = raw.optJSONArray("Syllables");
        JSONArray words = new JSONArray();
        StringBuilder text = new StringBuilder();
        StringBuilder roman = new StringBuilder();
        if (syllables == null) {
            text.append(raw.optString("Text"));
            roman.append(raw.optString("TransliteratedText", text.toString()));
        } else {
            boolean japanese = hasKana(syllables);
            for (int i = 0; i < syllables.length(); i++) {
                JSONObject syllable = syllables.getJSONObject(i);
                String part = syllable.optString("Text");
                if (part.isEmpty()) continue;
                int from = text.length();
                int romanFrom = roman.length();
                text.append(part);
                roman.append(syllable.optString("TransliteratedText", part));
                words.put(new JSONObject().put("from", from).put("to", text.length())
                        .put("romanFrom", romanFrom).put("romanTo", roman.length())
                        .put("start", millis(syllable, "StartTime")).put("end", millis(syllable, "EndTime")));
                if (i + 1 >= syllables.length()) continue;
                if (!syllable.optBoolean("IsPartOfWord")) {
                    text.append(' ');
                    roman.append(' ');
                } else if (syllable.has("TransliteratedText")
                        && separateInLatin(part, syllables.getJSONObject(i + 1).optString("Text"), japanese)) {
                    roman.append(' ');
                }
            }
        }

        long start = "Static".equals(mode) ? -1 : millis(raw, "StartTime");
        long end = "Static".equals(mode) ? -1 : millis(raw, "EndTime");
        if (words.length() > 0) {
            if (!raw.has("StartTime")) start = words.getJSONObject(0).optLong("start");
            if (!raw.has("EndTime")) end = words.getJSONObject(words.length() - 1).optLong("end");
        }
        return new JSONObject().put("text", text.toString()).put("roman", roman.toString())
                .put("start", start).put("end", Math.max(start, end)).put("words", words);
    }

    private static long millis(JSONObject object, String key) {
        return Math.max(0L, Math.round(object.optDouble(key, 0) * 1000));
    }
}
