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

package com.music.spotui.stream;

import android.content.Context;
import android.content.SharedPreferences;
import com.music.spotui.lyrics.LyricsMatch;
import com.music.spotui.lyrics.TtmlLyrics;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lyrics sources that are matched by song name, artist and length rather than by a track id:
 * LyricsPlus, BetterLyrics, KuGou, NetEase Cloud Music, PaxSenix, Megalobiz and BiniLyrics. Each one
 * can be switched off on the Sources page of the lyrics screen's settings. Their results are marked as
 * exact matches only when the source names the same recording code (ISRC), so a source that knows the
 * recording by its id wins when both have the same kind of timing.
 *
 * <p>The request shapes and the clean-up rules (dropping credit lines and "pure music" notices,
 * joining LyricsPlus syllables into words) follow BitChord's providers. PaxSenix, Megalobiz and
 * BiniLyrics were added after Laya's providers; see NOTICE.md. Megalobiz is asked through its own
 * public lyrics service rather than its pages, and Musixmatch is not included, because its app
 * address now asks automated clients to solve a captcha.
 */
public final class LyricsMoreSources {
    private LyricsMoreSources() { }

    /** The number of optional sources, for the lyrics screen's settings. */
    public static int count() { return IDS.length; }

    /** The name of the source at [index]. */
    public static String name(int index) { return NAMES[index]; }

    /** A short description of the source at [index]. */
    public static String detail(int index) { return DETAILS[index]; }

    /** Whether the listener allows the source at [index]. */
    public static boolean isOn(Context c, int index) { return prefs(c).getBoolean(PREFIX + IDS[index], true); }

    /** Allows or stops the source at [index]. */
    public static void setOn(Context c, int index, boolean on) {
        prefs(c).edit().putBoolean(PREFIX + IDS[index], on).apply();
        LyricsSwitches.changed();
    }

    /** The id of the optional source that lyrics with the source name [label] came from, or null. */
    static String sourceOf(String label) {
        for (int i = 0; i < IDS.length; i++) if (label.startsWith(LABELS[i])) return IDS[i];
        return null;
    }

    static final String LYRICS_PLUS = "lyricsplus", BETTER_LYRICS = "betterlyrics", KUGOU = "kugou", NETEASE = "netease",
            PAXSENIX = "paxsenix", MEGALOBIZ = "megalobiz", BINILYRICS = "binilyrics";
    static final String[] IDS = {LYRICS_PLUS, BETTER_LYRICS, KUGOU, NETEASE, PAXSENIX, MEGALOBIZ, BINILYRICS};
    static final String[] NAMES = {"LyricsPlus", "BetterLyrics", "KuGou", "NetEase Cloud Music", "PaxSenix", "Megalobiz", "BiniLyrics (lrc.red)"};
    /** What the source name written into the lyrics of each source begins with. */
    static final String[] LABELS = {"LyricsPlus", "BetterLyrics", "KuGou", "NetEase", "PaxSenix", "Megalobiz", "lrc.red · another release"};
    static final String[] DETAILS = {
            "Word timing gathered from several catalogues, through volunteer servers",
            "Word timing for songs other listeners already looked up",
            "Line timing from a large Chinese catalogue that also has many English songs",
            "Word timing and translations from a large Chinese catalogue",
            "Apple Music word timing with duets and backing vocals, through a volunteer server",
            "Line timing written by listeners, from Megalobiz's free lyrics service",
            "Word timing from lrc.red files listed under another release of the song, matched by name and length",
    };
    static final String PREFIX = "spicy_lyrics_source_";

    /** LyricsPlus runs on volunteer servers; the one that answered last is asked first. */
    static final String[] MIRRORS = {
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus.prjktla.workers.dev",
    };
    private static volatile String lastMirror;

    /** Whether the listener allows the source; every source is on until switched off. */
    static boolean enabled(String id) {
        try {
            Context app = com.music.spotui.MyApplication.getInstance();
            return prefs(app).getBoolean(PREFIX + id, true);
        } catch (Throwable unavailable) {
            return true;
        }
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE);
    }

    /** Asks the source at {@code index} of {@link #IDS}. */
    static JSONObject fetch(int index, LyricsProviders.Meta meta, String isrc) throws Exception {
        switch (IDS[index]) {
            case LYRICS_PLUS: return lyricsPlus(meta, isrc);
            case BETTER_LYRICS: return betterLyrics(meta);
            case KUGOU: return kugou(meta);
            case NETEASE: return netease(meta);
            case PAXSENIX: return paxSenix(meta);
            case MEGALOBIZ: return megalobiz(meta);
            case BINILYRICS: return biniLyrics(meta, isrc);
            default: return null;
        }
    }

    // ---- LyricsPlus ------------------------------------------------------------------------

    static JSONObject lyricsPlus(LyricsProviders.Meta meta, String isrc) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty()) return null;
        String query = "/v2/lyrics/get?title=" + encode(meta.title) + "&artist=" + encode(primary(meta.artist))
                + (meta.duration > 0 ? "&duration=" + Math.round(meta.duration / 1000.0) : "")
                + (meta.album.isEmpty() ? "" : "&album=" + encode(meta.album))
                + (isrc == null ? "" : "&isrc=" + encode(isrc));
        List<String> order = new ArrayList<>();
        String last = lastMirror;
        if (last != null) order.add(last);
        for (String mirror : MIRRORS) if (!order.contains(mirror)) order.add(mirror);
        int tried = 0;
        IOException failure = null;
        for (String mirror : order) {
            if (tried++ >= 2) break;
            String body;
            try {
                body = LyricsProviders.http.get(mirror + query);
            } catch (IOException unavailable) {
                failure = unavailable;
                continue;
            }
            if (body == null) { lastMirror = mirror; return null; }
            JSONObject response;
            try { response = new JSONObject(body); } catch (Exception notJson) { continue; }
            lastMirror = mirror;
            return parseLyricsPlus(response, meta, isrc);
        }
        if (failure != null) throw failure;
        return null;
    }

    static JSONObject parseLyricsPlus(JSONObject response, LyricsProviders.Meta meta, String isrc) throws Exception {
        JSONArray rows = response.optJSONArray("lyrics");
        if (rows == null || rows.length() == 0) return null;
        JSONObject metadata = response.optJSONObject("metadata");
        boolean exact = false;
        if (metadata != null) {
            String title = metadata.optString("title"), artist = metadata.optString("artist");
            if (!title.isEmpty() && (!LyricsProviders.sameTitle(stripVersion(title), stripVersion(meta.title)) || !LyricsMatch.sameVersion(title, meta.title))) return null;
            if (!artist.isEmpty() && !LyricsProviders.sameArtist(artist, meta.artist)) return null;
            String url = metadata.optString("sourceUrl");
            Matcher code = Pattern.compile("/s/([A-Z0-9]{12})").matcher(url);
            exact = isrc != null && code.find() && isrc.equalsIgnoreCase(code.group(1));
        }
        String lead = null;
        JSONObject agents = metadata == null ? null : metadata.optJSONObject("agents");
        JSONArray lines = new JSONArray();
        boolean words = false;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !row.has("time")) continue;
            long start = row.optLong("time"), length = Math.max(0, row.optLong("duration"));
            JSONArray syllables = row.optJSONArray("syllabus");
            StringBuilder text = new StringBuilder();
            JSONArray parts = new JSONArray();
            if (syllables != null) for (int s = 0; s < syllables.length(); s++) {
                JSONObject syllable = syllables.optJSONObject(s);
                if (syllable == null || !syllable.has("time")) continue;
                String raw = syllable.optString("text");
                if (raw.trim().isEmpty()) { if (text.length() > 0 && text.charAt(text.length() - 1) != ' ') text.append(' '); continue; }
                int from = text.length();
                text.append(raw);
                int to = from + raw.replaceAll("\\s+$", "").length();
                long begin = syllable.optLong("time"), end = begin + Math.max(0, syllable.optLong("duration"));
                parts.put(part(from, to, begin, end));
            }
            String line = text.toString().trim();
            if (parts.length() > 0) words = true;
            else line = row.optString("text").trim();
            if (line.isEmpty()) continue;
            long end = start + length;
            if (parts.length() > 0) {
                start = Math.min(start, parts.getJSONObject(0).getLong("start"));
                end = Math.max(end, parts.getJSONObject(parts.length() - 1).getLong("end"));
            }
            String singer = singer(row.opt("element"));
            boolean opposite = false;
            if (singer != null && isPerson(agents, singer)) {
                if (lead == null) lead = singer;
                opposite = !singer.equals(lead);
            }
            lines.put(new JSONObject().put("text", line).put("roman", line).put("start", start).put("end", Math.max(start, end))
                    .put("words", parts).put("opposite", opposite));
        }
        if (lines.length() == 0) return null;
        if (!words) for (int i = 0; i < lines.length(); i++) lines.getJSONObject(i).put("words", new JSONArray());
        String origin = metadata == null ? "" : metadata.optString("source");
        String name = origin.isEmpty() ? "LyricsPlus" : "LyricsPlus · " + origin;
        return LyricsProviders.label(new JSONObject().put("mode", words ? "Syllable" : "Line").put("lines", lines), name, exact);
    }

    private static String singer(Object element) {
        if (element instanceof JSONObject) {
            String value = ((JSONObject) element).optString("singer");
            return value.isEmpty() ? null : value;
        }
        return null;
    }

    private static boolean isPerson(JSONObject agents, String id) {
        if (agents == null) return true;
        for (java.util.Iterator<String> it = agents.keys(); it.hasNext(); ) {
            String key = it.next();
            JSONObject agent = agents.optJSONObject(key);
            if (agent == null) continue;
            if (key.equals(id) || id.equals(agent.optString("alias"))) return !"group".equalsIgnoreCase(agent.optString("type"));
        }
        return true;
    }

    // ---- BetterLyrics ----------------------------------------------------------------------

    static JSONObject betterLyrics(LyricsProviders.Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String url = "https://lyrics-api.boidu.dev/getLyrics?s=" + encode(meta.title) + "&a=" + encode(primary(meta.artist))
                + "&d=" + Math.round(meta.duration / 1000.0) + (meta.album.isEmpty() ? "" : "&al=" + encode(meta.album));
        String body;
        try {
            body = LyricsProviders.http.get(url);
        } catch (IOException refused) {
            // The service answers 401 for songs nobody has looked up yet unless a key is sent.
            return null;
        }
        if (body == null) return null;
        String ttml = new JSONObject(body).optString("ttml");
        return parseBetterLyrics(ttml, meta);
    }

    static JSONObject parseBetterLyrics(String ttml, LyricsProviders.Meta meta) throws Exception {
        if (ttml == null || !ttml.contains("<tt")) return null;
        TtmlLyrics.Parsed parsed = TtmlLyrics.parse(ttml);
        // The file names no song, so the recording's length is the check that it is this version.
        if (parsed.declaredDuration > 0 && !LyricsMatch.sameLength(parsed.declaredDuration, meta.duration)) return null;
        if (parsed.declaredDuration <= 0 && LyricsMatch.tempoVersion(meta.title)) return null;
        return LyricsProviders.label(parsed.data, "BetterLyrics", false);
    }

    // ---- KuGou ---------------------------------------------------------------------------

    static JSONObject kugou(LyricsProviders.Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String keyword = stripBrackets(meta.title) + " - " + stripBrackets(primary(meta.artist));
        String body = LyricsProviders.http.get("https://mobileservice.kugou.com/api/v3/search/song?version=9108&plat=0&pagesize=8&showtype=0&keyword=" + encode(keyword));
        if (body == null) return null;
        String hash = kugouHash(new JSONObject(body), meta);
        if (hash == null) return null;
        body = LyricsProviders.http.get("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=" + encode(hash));
        if (body == null) return null;
        JSONArray candidates = new JSONObject(body).optJSONArray("candidates");
        JSONObject best = null;
        for (int i = 0; candidates != null && i < candidates.length(); i++) {
            JSONObject candidate = candidates.optJSONObject(i);
            if (candidate == null || candidate.optString("id").isEmpty() || candidate.optString("accesskey").isEmpty()) continue;
            long length = candidate.optLong("duration");
            if (length > 0 && !LyricsMatch.sameLength(length, meta.duration)) continue;
            best = candidate;
            break;
        }
        if (best == null) return null;
        body = LyricsProviders.http.get("https://lyrics.kugou.com/download?fmt=lrc&charset=utf8&client=pc&ver=1&id="
                + encode(best.optString("id")) + "&accesskey=" + encode(best.optString("accesskey")));
        if (body == null) return null;
        String content = new JSONObject(body).optString("content");
        if (content.isEmpty()) return null;
        String lrc = new String(java.util.Base64.getDecoder().decode(content), StandardCharsets.UTF_8);
        JSONObject data = TtmlLyrics.parseLrc(lrc, "KuGou");
        if (data == null || !"Line".equals(data.optString("mode"))) return null;
        return LyricsProviders.label(clean(data, meta), "KuGou", false);
    }

    /** The song in a KuGou search that has the same name, artist, version and length. */
    static String kugouHash(JSONObject response, LyricsProviders.Meta meta) {
        JSONObject data = response.optJSONObject("data");
        JSONArray info = data == null ? null : data.optJSONArray("info");
        String best = null;
        long bestGap = Long.MAX_VALUE;
        for (int i = 0; info != null && i < info.length(); i++) {
            JSONObject song = info.optJSONObject(i);
            if (song == null || song.optString("hash").isEmpty()) continue;
            long length = song.optLong("duration") * 1000;
            String title = song.optString("songname");
            if (!LyricsMatch.sameLength(length, meta.duration) || !matchesTitle(title, meta.title)
                    || !LyricsProviders.sameArtist(song.optString("singername").replace("、", ", "), meta.artist)) continue;
            long gap = Math.abs(length - meta.duration);
            if (gap < bestGap) { best = song.optString("hash"); bestGap = gap; }
        }
        return best;
    }

    // ---- NetEase Cloud Music ----------------------------------------------------------------

    static JSONObject netease(LyricsProviders.Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String body = LyricsProviders.http.get("https://music.163.com/api/search/get?type=1&limit=10&s="
                + encode(stripBrackets(meta.title) + " " + stripBrackets(primary(meta.artist))));
        if (body == null) return null;
        long id = neteaseSong(new JSONObject(body), meta);
        if (id <= 0) return null;
        body = LyricsProviders.http.get("https://music.163.com/api/song/lyric?id=" + id + "&lv=1&tv=-1&yv=1&ytv=-1");
        if (body == null) return null;
        return parseNetease(new JSONObject(body), meta);
    }

    /** The song in a NetEase search that has the same name, artist, version and length. */
    static long neteaseSong(JSONObject response, LyricsProviders.Meta meta) {
        JSONObject result = response.optJSONObject("result");
        JSONArray songs = result == null ? null : result.optJSONArray("songs");
        long best = 0, bestGap = Long.MAX_VALUE;
        for (int i = 0; songs != null && i < songs.length(); i++) {
            JSONObject song = songs.optJSONObject(i);
            if (song == null) continue;
            long length = song.optLong("duration");
            if (!LyricsMatch.sameLength(length, meta.duration) || !matchesTitle(song.optString("name"), meta.title)) continue;
            JSONArray artists = song.optJSONArray("artists");
            StringBuilder names = new StringBuilder();
            for (int a = 0; artists != null && a < artists.length(); a++) {
                JSONObject artist = artists.optJSONObject(a);
                if (artist == null) continue;
                if (names.length() > 0) names.append(", ");
                names.append(artist.optString("name"));
            }
            if (!LyricsProviders.sameArtist(names.toString(), meta.artist)) continue;
            long gap = Math.abs(length - meta.duration);
            if (gap < bestGap) { best = song.optLong("id"); bestGap = gap; }
        }
        return best;
    }

    static JSONObject parseNetease(JSONObject response, LyricsProviders.Meta meta) throws Exception {
        if (response.optBoolean("nolyric") || response.optBoolean("uncollected") || response.optBoolean("pureMusic")) return null;
        String yrc = lyric(response, "yrc"), lrc = lyric(response, "lrc");
        JSONObject data = yrc.isEmpty() ? null : parseYrc(yrc);
        Map<Long, String> translation = translations(lyric(response, yrc.isEmpty() || data == null ? "tlyric" : "ytlrc"));
        if (translation.isEmpty() && data != null) translation = translations(lyric(response, "tlyric"));
        if (data == null) {
            data = TtmlLyrics.parseLrc(lrc, "NetEase");
            if (data == null || !"Line".equals(data.optString("mode"))) return null;
        }
        data = clean(data, meta);
        if (data == null) return null;
        if (!translation.isEmpty()) {
            JSONArray lines = data.getJSONArray("lines");
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.getJSONObject(i);
                String text = near(translation, line.optLong("start"));
                if (text != null && !line.has("translation")) line.put("translation", text);
            }
        }
        return LyricsProviders.label(data, "NetEase", false);
    }

    private static String lyric(JSONObject response, String key) {
        JSONObject block = response.optJSONObject(key);
        return block == null ? "" : block.optString("lyric").trim();
    }

    private static final Pattern YRC_LINE = Pattern.compile("^\\[(\\d{1,8}),(\\d{1,8})](.*)$");
    private static final Pattern YRC_WORD = Pattern.compile("\\((\\d{1,8}),(\\d{1,8})(?:,-?\\d{1,8})?\\)([^()]*)");

    /** NetEase's word-timed format: {@code [start,length](start,length,0)word(start,length,0)word}. */
    static JSONObject parseYrc(String yrc) throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        for (String raw : yrc.split("\\r?\\n")) {
            String source = raw.trim();
            if (source.startsWith("{")) continue;
            Matcher line = YRC_LINE.matcher(source);
            if (!line.matches()) continue;
            long start = Long.parseLong(line.group(1)), length = Long.parseLong(line.group(2));
            StringBuilder text = new StringBuilder();
            JSONArray parts = new JSONArray();
            Matcher word = YRC_WORD.matcher(line.group(3));
            while (word.find()) {
                String piece = word.group(3);
                if (piece.isEmpty()) continue;
                long begin = Long.parseLong(word.group(1)), end = begin + Long.parseLong(word.group(2));
                int from = text.length();
                text.append(piece);
                String trimmed = piece.replaceAll("\\s+$", "");
                if (trimmed.trim().isEmpty()) continue;
                int lead = trimmed.length() - trimmed.replaceAll("^\\s+", "").length();
                parts.put(part(from + lead, from + trimmed.length(), begin, end));
            }
            String value = text.toString();
            String trimmed = value.trim();
            if (trimmed.isEmpty()) continue;
            int shift = value.indexOf(trimmed);
            if (shift > 0) for (int p = 0; p < parts.length(); p++) {
                JSONObject entry = parts.getJSONObject(p);
                int from = Math.max(0, entry.getInt("from") - shift), to = Math.max(from, entry.getInt("to") - shift);
                entry.put("from", from).put("to", to).put("romanFrom", from).put("romanTo", to);
            }
            rows.add(new JSONObject().put("text", trimmed).put("roman", trimmed).put("start", start).put("end", start + length)
                    .put("words", parts).put("opposite", false));
        }
        if (rows.isEmpty()) return null;
        rows.sort((a, b) -> Long.compare(a.optLong("start"), b.optLong("start")));
        JSONArray lines = new JSONArray();
        boolean words = false;
        for (JSONObject row : rows) { lines.put(row); if (row.getJSONArray("words").length() > 0) words = true; }
        return new JSONObject().put("mode", words ? "Syllable" : "Line").put("lines", lines);
    }

    static Map<Long, String> translations(String lrc) {
        Map<Long, String> out = new HashMap<>();
        if (lrc == null || lrc.isEmpty()) return out;
        Pattern stamp = Pattern.compile("^\\[(\\d{1,3}):(\\d{1,2}(?:[.:]\\d{1,3})?)](.*)$");
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher match = stamp.matcher(raw.trim());
            if (!match.matches()) continue;
            String text = match.group(3).trim();
            if (text.isEmpty() || text.equals("//") || CREDIT.matcher(text).find()) continue;
            long time = Math.round((Long.parseLong(match.group(1)) * 60 + Double.parseDouble(match.group(2).replace(':', '.'))) * 1000);
            out.put(time, text);
        }
        return out;
    }

    private static String near(Map<Long, String> translation, long start) {
        String best = null;
        long gap = 150;
        for (Map.Entry<Long, String> entry : translation.entrySet()) {
            long distance = Math.abs(entry.getKey() - start);
            if (distance <= gap) { best = entry.getValue(); gap = distance; }
        }
        return best;
    }

    // ---- PaxSenix ---------------------------------------------------------------------------

    /**
     * Apple Music lyrics through PaxSenix's public lyrics server. The song is found with Apple's
     * public iTunes Search service, whose track ids are the catalogue ids the server takes; the
     * answer carries the Apple TTML file, which keeps word timing, duet sides and backing vocals.
     */
    static JSONObject paxSenix(LyricsProviders.Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String body = LyricsProviders.http.get("https://itunes.apple.com/search?entity=song&limit=10&country=us&term="
                + encode(stripBrackets(meta.title) + " " + stripBrackets(primary(meta.artist))));
        if (body == null) return null;
        long id = appleSong(new JSONObject(body), meta);
        if (id <= 0) return null;
        String address = "https://lyrics.paxsenix.org/apple-music/lyrics?id=" + id;
        String lyrics;
        try {
            lyrics = LyricsProviders.http.get(address);
        } catch (IOException busy) {
            // The server answers 503 while it is busy; one more try a moment later usually works.
            Thread.sleep(PAXSENIX_RETRY_MS);
            lyrics = LyricsProviders.http.get(address);
        }
        if (lyrics == null) return null;
        return parsePaxSenix(new JSONObject(lyrics), meta);
    }

    static final long PAXSENIX_RETRY_MS = 1200;

    /** The song in an iTunes search that has the same name, artist, version and length. */
    static long appleSong(JSONObject response, LyricsProviders.Meta meta) {
        JSONArray results = response.optJSONArray("results");
        long best = 0, bestGap = Long.MAX_VALUE;
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject song = results.optJSONObject(i);
            if (song == null || !"song".equals(song.optString("kind", "song"))) continue;
            long length = song.optLong("trackTimeMillis");
            if (!LyricsMatch.sameLength(length, meta.duration) || !matchesTitle(song.optString("trackName"), meta.title)
                    || !LyricsProviders.sameArtist(song.optString("artistName").replace(" & ", ", "), meta.artist)) continue;
            long gap = closeness(song.optString("trackName"), meta.title, length, meta.duration);
            if (gap < bestGap) { best = song.optLong("trackId"); bestGap = gap; }
        }
        return best;
    }

    static JSONObject parsePaxSenix(JSONObject response, LyricsProviders.Meta meta) throws Exception {
        String ttml = response.optString("ttmlContent");
        if (!ttml.contains("<tt")) return null;
        JSONObject metadata = response.optJSONObject("metadata");
        long length = metadata == null ? 0 : metadata.optLong("duration");
        if (length > 0 && !LyricsMatch.sameLength(length, meta.duration)) return null;
        TtmlLyrics.Parsed parsed = TtmlLyrics.parse(ttml);
        if (length <= 0 && parsed.declaredDuration > 0 && !LyricsMatch.sameLength(parsed.declaredDuration, meta.duration)) return null;
        return LyricsProviders.label(parsed.data, "PaxSenix · Apple Music", false);
    }

    // ---- Megalobiz --------------------------------------------------------------------------

    private static final String MEGALOBIZ_API = "https://api.megalobiz.com/api/public/v1";

    /**
     * Line-timed lyric sheets that listeners wrote on Megalobiz, from its free public lyrics
     * service. Each sheet records the length of the recording it was timed against, which is
     * what picks the sheet for this version. The sheet's page address is kept with the lyrics,
     * because the service asks that the lyrics link back to it.
     */
    static JSONObject megalobiz(LyricsProviders.Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String body = LyricsProviders.http.get(MEGALOBIZ_API + "/search?limit=10&title=" + encode(stripBrackets(meta.title))
                + "&artist=" + encode(primary(meta.artist)) + "&duration=" + Math.round(meta.duration / 1000.0));
        if (body == null) return null;
        JSONObject sheet = megalobizSheet(new JSONObject(body), meta);
        if (sheet == null) return null;
        body = LyricsProviders.http.get(MEGALOBIZ_API + "/lrc/" + sheet.optLong("id"));
        if (body == null) return null;
        return parseMegalobiz(new JSONObject(body), meta);
    }

    /** The sheet with the same name, artist, version and length; sheets timed by hand win over automatic ones. */
    static JSONObject megalobizSheet(JSONObject response, LyricsProviders.Meta meta) {
        JSONArray results = response.optJSONArray("results");
        JSONObject best = null;
        long bestGap = Long.MAX_VALUE;
        boolean bestManual = false;
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject sheet = results.optJSONObject(i);
            if (sheet == null || sheet.optLong("id") <= 0) continue;
            long length = Math.round(sheet.optDouble("duration", 0) * 1000);
            if (!LyricsMatch.sameLength(length, meta.duration) || !matchesTitle(sheet.optString("title"), meta.title)
                    || !LyricsProviders.sameArtist(sheet.optString("artist"), meta.artist)) continue;
            boolean manual = "manual".equalsIgnoreCase(sheet.optString("sync"));
            long gap = closeness(sheet.optString("title"), meta.title, length, meta.duration);
            if (best == null || manual && !bestManual || manual == bestManual && gap < bestGap) {
                best = sheet;
                bestGap = gap;
                bestManual = manual;
            }
        }
        return best;
    }

    static JSONObject parseMegalobiz(JSONObject sheet, LyricsProviders.Meta meta) throws Exception {
        long length = Math.round(sheet.optDouble("duration", 0) * 1000);
        if (length > 0 && !LyricsMatch.sameLength(length, meta.duration)) return null;
        String lrc = sheet.optString("lrc");
        if (lrc.isEmpty()) {
            JSONArray rows = sheet.optJSONArray("lines");
            StringBuilder built = new StringBuilder();
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !row.has("time_ms")) continue;
                long time = Math.max(0, row.optLong("time_ms"));
                built.append(String.format(java.util.Locale.ROOT, "[%02d:%02d.%02d]", time / 60000, time / 1000 % 60, time % 1000 / 10))
                        .append(row.optString("text")).append('\n');
            }
            lrc = built.toString();
        }
        JSONObject data = TtmlLyrics.parseLrc(lrc, "Megalobiz");
        if (data == null || !"Line".equals(data.optString("mode"))) return null;
        data = clean(data, meta);
        if (data == null) return null;
        String page = sheet.optString("url");
        if (page.startsWith("https://")) data.put("sourceUrl", page);
        return LyricsProviders.label(data, "Megalobiz", false);
    }

    // ---- BiniLyrics -------------------------------------------------------------------------

    /**
     * The name matcher that BiniLyrics offered, which now answers from lrc.red's own address
     * (the BiniLyrics address forwards there). Spotishit already asks lrc.red by recording code, so
     * a match with that same code is left to that lookup; this finds the files the catalogue lists
     * under another release of the song, such as the single when the album copy is playing.
     */
    static JSONObject biniLyrics(LyricsProviders.Meta meta, String isrc) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String body = LyricsProviders.http.get("https://lrc.red/api/v1?track=" + encode(meta.title)
                + "&artist=" + encode(primary(meta.artist)) + (meta.album.isEmpty() ? "" : "&album=" + encode(meta.album))
                + "&duration=" + Math.round(meta.duration / 1000.0));
        if (body == null) return null;
        JSONObject hit = biniHit(new JSONObject(body), meta);
        if (hit == null) return null;
        String code = hit.optString("isrc");
        if (isrc != null && isrc.equalsIgnoreCase(code)) return null;
        String address = hit.optString("lyricsUrl");
        if (!address.startsWith("https://")) return null;
        String ttml = LyricsProviders.http.get(address);
        if (ttml == null || !ttml.contains("<tt")) return null;
        JSONObject data = LyricsProviders.label(TtmlLyrics.parse(ttml).data, "lrc.red · another release", false);
        if (code.matches("[A-Z0-9]{12}")) data.put("sourceUrl", "https://lrc.red/s/" + code);
        return data;
    }

    /** The result with the same name, artist, version and length, closest in length first. */
    static JSONObject biniHit(JSONObject response, LyricsProviders.Meta meta) {
        JSONArray results = response.optJSONArray("results");
        JSONObject best = null;
        long bestGap = Long.MAX_VALUE;
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject hit = results.optJSONObject(i);
            if (hit == null) continue;
            long length = hit.optLong("duration") * 1000;
            if (!LyricsMatch.sameLength(length, meta.duration) || !matchesTitle(hit.optString("track_name"), meta.title)
                    || !LyricsProviders.sameArtist(hit.optString("artist_name"), meta.artist)) continue;
            long gap = closeness(hit.optString("track_name"), meta.title, length, meta.duration);
            if (gap < bestGap) { best = hit; bestGap = gap; }
        }
        return best;
    }

    // ---- Shared clean-up ------------------------------------------------------------------

    /** A short label followed by a colon, such as "Lyrics by:" or "作词 :". */
    static final Pattern CREDIT = Pattern.compile("^[\\p{L}\\p{M}\\s.'’&/-]{1,24}\\s*[:：]");
    private static final Pattern INSTRUMENTAL = Pattern.compile("纯音乐.*欣赏|此歌曲为没有填词的纯音乐");

    /**
     * Drops the credit lines and the "title - artist" line that KuGou and NetEase put before and
     * after the words, and refuses a file that only says the song is instrumental.
     */
    static JSONObject clean(JSONObject data, LyricsProviders.Meta meta) throws Exception {
        JSONArray lines = data.optJSONArray("lines");
        if (lines == null) return null;
        List<JSONObject> kept = new ArrayList<>();
        for (int i = 0; i < lines.length(); i++) kept.add(lines.getJSONObject(i));
        int head = 0;
        while (head < kept.size() && head < 12 && extra(kept.get(head).optString("text"), meta)) head++;
        int tail = kept.size();
        while (tail > head && kept.size() - tail < 12 && CREDIT.matcher(kept.get(tail - 1).optString("text")).find()) tail--;
        kept = new ArrayList<>(kept.subList(head, tail));
        boolean sung = false;
        for (JSONObject line : kept) if (!INSTRUMENTAL.matcher(line.optString("text")).find()) { sung = true; break; }
        if (kept.isEmpty() || !sung) return null;
        JSONArray out = new JSONArray();
        for (JSONObject line : kept) out.put(line);
        return data.put("lines", out);
    }

    private static boolean extra(String text, LyricsProviders.Meta meta) {
        if (CREDIT.matcher(text).find()) return true;
        int dash = text.indexOf(" - ");
        if (dash > 0) {
            String left = text.substring(0, dash), right = text.substring(dash + 3);
            return LyricsProviders.sameTitle(stripBrackets(left), stripBrackets(meta.title)) || LyricsProviders.sameTitle(stripBrackets(right), stripBrackets(meta.title));
        }
        return false;
    }

    // ---- Helpers ----------------------------------------------------------------------------

    /**
     * How far a candidate is from the song: the length difference, plus a large step when only the
     * names without brackets agree, so "Blinding Lights" is chosen over "Blinding Lights (Mixed)".
     */
    static long closeness(String theirs, String ours, long theirLength, long ourLength) {
        long gap = Math.abs(theirLength - ourLength);
        return LyricsProviders.sameTitle(theirs, ours) ? gap : gap + 1_000_000L;
    }

    static boolean matchesTitle(String theirs, String ours) {
        return LyricsProviders.sameTitle(stripVersion(theirs), stripVersion(ours)) && LyricsMatch.sameVersion(theirs, ours);
    }

    /** The title without brackets and without a " - " suffix, for comparing names. */
    static String stripVersion(String title) {
        String text = stripBrackets(title);
        int dash = text.indexOf(" - ");
        return dash > 0 ? text.substring(0, dash).trim() : text;
    }

    static String stripBrackets(String value) {
        String text = value == null ? "" : value.replaceAll("[(（\\[][^)）\\]]*[)）\\]]", " ").replaceAll("\\s+", " ").trim();
        return text.isEmpty() && value != null ? value : text;
    }

    private static JSONObject part(int from, int to, long start, long end) throws Exception {
        return new JSONObject().put("from", from).put("to", to).put("romanFrom", from).put("romanTo", to).put("start", start).put("end", Math.max(start, end));
    }

    private static String primary(String artist) {
        return artist.split(",", 2)[0].trim();
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }
}
