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
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.PlaybackTransitionGuard;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;

/** Framework component for tune. */
public final class Tune {
    static final String MONOCHROME = "monochrome", DIRECT = "direct", NOTEBURNER = "noteburner", WEB = "web";
    static final String[] SOURCES = {MONOCHROME, DIRECT, NOTEBURNER};
    static final String[] SOURCE_NAMES = {"Monochrome", "Direct", "NoteBurner"};
    static final int SLEEP_OFF = 0, SLEEP_TIMER = 1, SLEEP_SONG = 2;
    static final int[] GAPS = {0, 3, 5, 10, 20}, DAYS = {0, 1, 3, 7, 30}, SKIP_COUNTS = {2, 3, 5}, FADES = {0, 10, 20, 30, 60};
    static volatile int sleepMode;
    private static volatile long sleepEnd;
    private static volatile Object service;
    private static String lastKey, sleepKey;
    private static long startedAt;
    private static boolean startDone, endDone, internal;
    private static int chain;
    private static final List<String> LEADS = new ArrayList<>();
    private static boolean leadsLoaded;
    private static Handler main;

    private Tune() { }

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_tune", 0); }
    static SharedPreferences history(Context c) { return c.getSharedPreferences("spotishit_tune_history", 0); }

    static Object invoke(Object target, String name, Object... args) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == args.length) { method.setAccessible(true); return method.invoke(target, args); }
            }
        }
        throw new NoSuchMethodException(name);
    }

    static Object player() throws Exception { return Class.forName("com.music.spotui.di.SongPlayer").getField("INSTANCE").get(null); }

    static long position() { try { return ((Number) invoke(player(), "getCurrentPosition")).longValue(); } catch (Throwable e) { return -1; } }
    static long duration() { try { return ((Number) invoke(player(), "getDuration")).longValue(); } catch (Throwable e) { return -1; } }
    static boolean playing() { try { return Boolean.TRUE.equals(invoke(player(), "isPlaying")); } catch (Throwable e) { return false; } }
    static void seek(long ms) { try { invoke(player(), "seekTo", Long.valueOf(Math.max(0, ms))); } catch (Throwable ignored) { } }
    static void pause() { try { invoke(player(), "pause"); } catch (Throwable ignored) { } }
    static void toggle() { try { invoke(player(), "togglePlayback"); } catch (Throwable ignored) { } }

    public static void service(Object value) { service = value; }
    /** Forgets [value] when it is still the attached service, so a destroyed service is not kept. */
    public static void detachService(Object value) { if (service == value) service = null; }
    static Object service() { return service; }

    static boolean step(boolean forward) {
        Object target = service;
        if (target == null) return false;
        try { invoke(target, "advance", Boolean.valueOf(forward), null, Boolean.TRUE); return true; } catch (Throwable e) { return false; }
    }

    static String key(Object song) { SoundFx.Tag tag = SoundFx.tagOf(song); return tag == null ? null : tag.track; }

    static String label(Object song) {
        String title = SoundFx.text(song, "getTitle"), artist = SoundFx.text(song, "getSinger");
        return artist.isEmpty() ? title : title + " · " + artist;
    }

    static float gain(Context c, String track) { return track == null ? 0f : clampGain(prefs(c).getFloat("gain:" + track, 0f)); }
    static float clampGain(float v) { return Math.max(-12f, Math.min(12f, v)); }

    static void setGain(Context c, String track, float db) {
        if (track == null) return;
        SharedPreferences.Editor e = prefs(c).edit();
        if (Math.abs(db) < 0.05f) e.remove("gain:" + track); else e.putFloat("gain:" + track, clampGain(db));
        e.apply(); SoundFx.touch();
    }

    static long[] parseTrim(String text) {
        long[] out = new long[2];
        if (text == null) return out;
        try { String[] parts = text.split(","); out[0] = Math.max(0, Long.parseLong(parts[0])); out[1] = Math.max(0, Long.parseLong(parts[1])); } catch (Exception e) { out[0] = 0; out[1] = 0; }
        if (out[1] > 0 && out[1] <= out[0] + 3000) out[1] = 0;
        return out;
    }

    static long[] trim(Context c, String track) { return track == null ? new long[2] : parseTrim(prefs(c).getString("trim:" + track, null)); }

    static void setTrim(Context c, String track, long start, long end) {
        if (track == null) return;
        SharedPreferences.Editor e = prefs(c).edit();
        if (start <= 0 && end <= 0) e.remove("trim:" + track); else e.putString("trim:" + track, Math.max(0, start) + "," + Math.max(0, end));
        e.apply();
        if (track.equals(lastKey)) { startDone = true; endDone = false; }
        SoundFx.poke();
    }

    static String pin(Context c, String track) {
        return track == null ? "" : prefs(c).getString("pin:" + track, "");
    }

    /**
     * Returns whether the Spotify-captured playback cache may be used for [song]. A song pinned
     * to a source under This song does not use the cache; every other song may.
     */
    public static boolean cacheAllowed(Context c, Object song) {
        String pinned = pin(c, key(song));
        return pinned == null || pinned.isEmpty();
    }

    static void setPin(Context c, String track, String kind) {
        if (track == null) return;
        SharedPreferences.Editor e = prefs(c).edit();
        if (kind == null || kind.isEmpty()) e.remove("pin:" + track); else e.putString("pin:" + track, kind);
        e.apply();
    }

    static boolean custom(Context c, String track) {
        SharedPreferences p = prefs(c);
        return track != null && (p.contains("gain:" + track) || p.contains("trim:" + track) || p.contains("pin:" + track));
    }

    static int count(Context c, String prefix) { int n = 0; for (String k : prefs(c).getAll().keySet()) if (k.startsWith(prefix)) n++; return n; }

    static String artistKey(String name) { return name == null ? "" : name.trim().toLowerCase(Locale.ROOT); }

    static List<String> artists(String singer) {
        List<String> out = new ArrayList<>();
        if (singer == null) return out;
        for (String part : singer.split(",|&|;| feat\\.? | ft\\.? | x ")) { String k = artistKey(part); if (!k.isEmpty() && !out.contains(k)) out.add(k); }
        return out;
    }

    static boolean blockedTrack(Context c, String track) { return track != null && prefs(c).contains("no_t:" + track); }

    static boolean blockedArtist(Context c, String singer) {
        SharedPreferences p = prefs(c);
        for (String a : artists(singer)) if (p.contains("no_a:" + a)) return true;
        return false;
    }

    static void blockTrack(Context c, String track, String label, boolean on) {
        if (track == null) return;
        SharedPreferences.Editor e = prefs(c).edit();
        if (on) e.putString("no_t:" + track, label == null ? "" : label); else e.remove("no_t:" + track);
        e.apply();
    }

    static void blockArtist(Context c, String name, boolean on) {
        String k = artistKey(name);
        if (k.isEmpty()) return;
        SharedPreferences.Editor e = prefs(c).edit();
        if (on) e.putString("no_a:" + k, name.trim()); else e.remove("no_a:" + k);
        e.apply();
    }

    static List<String[]> blocked(Context c) {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            String k = e.getKey();
            if (k.startsWith("no_t:") || k.startsWith("no_a:")) out.add(new String[] {k, String.valueOf(e.getValue()), k.startsWith("no_a:") ? "artist" : "song"});
        }
        Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    static int skips(Context c, String track) { return track == null ? 0 : prefs(c).getInt("skip:" + track, 0); }
    static boolean autoSkip(Context c) { return prefs(c).getBoolean("auto_skip", false); }
    static int skipLimit(Context c) { return Math.max(2, prefs(c).getInt("auto_skip_n", 3)); }

    static List<String[]> skipped(Context c) {
        List<String[]> out = new ArrayList<>();
        int limit = skipLimit(c);
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            String k = e.getKey();
            if (k.startsWith("skip:") && e.getValue() instanceof Integer && (Integer) e.getValue() >= limit) out.add(new String[] {k, p.getString("skipname:" + k.substring(5), k.substring(5))});
        }
        Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    static void forgetSkips(Context c, String track) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (track != null) e.remove("skip:" + track).remove("skipname:" + track);
        else for (String k : prefs(c).getAll().keySet()) if (k.startsWith("skip:") || k.startsWith("skipname:")) e.remove(k);
        e.apply();
    }

    static boolean hard(String reason) { return "song".equals(reason) || "artist".equals(reason) || "skipped".equals(reason); }

    static String verdict(boolean song, boolean artist, int skips, boolean auto, int limit, boolean shuffled, int gap, boolean recentArtist, int days, long played, long now) {
        if (song) return "song";
        if (artist) return "artist";
        if (auto && skips >= limit) return "skipped";
        if (!shuffled) return null;
        if (gap > 0 && recentArtist) return "repeat";
        if (days > 0 && played > 0 && now - played < days * 86400000L) return "recent";
        return null;
    }

    static String reject(Context c, Object song, boolean shuffled) {
        if (song == null) return null;
        SharedPreferences p = prefs(c);
        String track = key(song), singer = SoundFx.text(song, "getSinger");
        int gap = p.getInt("artist_gap", 0), days = p.getInt("recent_days", 0);
        boolean recentArtist = false;
        if (shuffled && gap > 0) {
            String lead = artistKey(SoundFx.lead(singer));
            List<String> leads = leads(c);
            for (int i = Math.max(0, leads.size() - gap); i < leads.size(); i++) if (leads.get(i).equals(lead)) recentArtist = true;
        }
        long played = shuffled && days > 0 && track != null ? history(c).getLong(track, 0) : 0;
        return verdict(blockedTrack(c, track), blockedArtist(c, singer), skips(c, track), autoSkip(c), skipLimit(c), shuffled, gap, recentArtist, days, played, System.currentTimeMillis());
    }

    private static List<String> leads(Context c) {
        if (!leadsLoaded) {
            leadsLoaded = true;
            try { JSONArray a = new JSONArray(history(c).getString("#leads", "[]")); for (int i = 0; i < a.length(); i++) LEADS.add(a.getString(i)); } catch (Exception ignored) { }
        }
        return LEADS;
    }

    private static void remember(Context c, Object song, String track) {
        List<String> leads = leads(c);
        leads.add(artistKey(SoundFx.lead(SoundFx.text(song, "getSinger"))));
        while (leads.size() > 24) leads.remove(0);
        SharedPreferences h = history(c);
        SharedPreferences.Editor e = h.edit().putString("#leads", new JSONArray(leads).toString()).putLong(track, System.currentTimeMillis());
        if (h.getAll().size() > 4000) {
            long cut = System.currentTimeMillis() - 45L * 86400000L;
            for (Map.Entry<String, ?> old : h.getAll().entrySet()) if (old.getValue() instanceof Long && (Long) old.getValue() < cut) e.remove(old.getKey());
        }
        e.apply();
    }

    static boolean shuffled(Object state) {
        try { if (Boolean.TRUE.equals(SoundFx.value(SoundFx.call(state, "getShuffle")))) return true; } catch (Throwable ignored) { }
        try { return com.music.spotui.play.LocalShuffle.enabled(); } catch (Throwable e) { return false; }
    }

    private static int id(Object song) throws Exception { return ((Number) SoundFx.call(song, "getId")).intValue(); }

    private static void noteSkip(Context c, Object song) {
        String track = key(song);
        if (track == null) return;
        long pos = position(), dur = duration();
        if (pos < 0 || dur <= 0 || pos > dur / 2) return;
        SharedPreferences p = prefs(c);
        int next = p.getInt("skip:" + track, 0) + 1;
        p.edit().putInt("skip:" + track, next).putString("skipname:" + track, label(song)).apply();
        if (autoSkip(c) && next == skipLimit(c)) Lang.toast(c, "Skipped " + next + " times. It will be skipped automatically from now on.", Toast.LENGTH_LONG).show();
    }

    /**
     * Returns true when [song] is a queue row that navigation may start under [skip]. A blank row, or an
     * unavailable row while the "Skip unavailable tracks" switch is on, is not playable. Any other value is
     * refused, so an unexpected queue entry is never started.
     */
    static boolean playableRow(Object song, boolean skip) {
        return song instanceof SongsModel && PlaybackTransitionGuard.playable((SongsModel) song, skip);
    }

    public static boolean advance(Object target, boolean forward, Integer expected) {
        try {
            service = target;
            Context c = (Context) invoke(target, "getApplicationContext");
            Object state = invoke(target, "getCurrentSongState");
            Object current = SoundFx.song(state, 0);
            if (current == null) return false;
            String track = key(current);
            if (forward && expected == null && !internal) noteSkip(c, current);
            if (forward && expected != null && track != null && prefs(c).contains("skip:" + track) && skips(c, track) < skipLimit(c)) forgetSkips(c, track);
            if (!forward) return false;
            if (expected != null && id(current) != expected.intValue()) return false;
            boolean skip = PlaybackTransitionGuard.refresh(c);
            List<?> queue = (List<?>) SoundFx.value(SoundFx.call(state, "getQueue"));
            int index = -1;
            for (int i = 0; queue != null && i < queue.size(); i++) if (queue.get(i) == current) { index = i; break; }
            if (index < 0 || index + 1 >= queue.size()) return false;
            boolean shuffled = shuffled(state);
            if (reject(c, queue.get(index + 1), shuffled) == null) return false;
            int pick = -1, soft = -1;
            for (int i = index + 2; i < Math.min(queue.size(), index + 40); i++) {
                String reason = reject(c, queue.get(i), shuffled);
                boolean playable = playableRow(queue.get(i), skip);
                if (reason == null && playable) { pick = i; break; }
                if (soft < 0 && !hard(reason) && playable) soft = i;
            }
            if (pick < 0) pick = soft;
            if (pick < 0) return false;
            Object song = queue.get(pick);
            invoke(state, "updateSongState", SoundFx.text(song, "getCoverUri"), SoundFx.text(song, "getTitle"), SoundFx.text(song, "getSinger"), Boolean.TRUE, Integer.valueOf(id(song)), Integer.valueOf(pick), SoundFx.text(song, "getAlbum"));
            invoke(player(), "playSong", SoundFx.text(song, "getUrl"), c);
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    static void tick(Context c, Object state) {
        sleepTick(c);
        if (state == null) return;
        Object song = SoundFx.song(state, 0);
        String track = song == null ? null : key(song);
        long now = SystemClock.elapsedRealtime();
        if (track == null ? lastKey != null : !track.equals(lastKey)) {
            if (lastKey != null && now - startedAt > 8000) chain = 0;
            lastKey = track; startedAt = now; startDone = false; endDone = false;
            if (sleepMode == SLEEP_SONG && sleepKey != null && !sleepKey.equals(track)) { finishSleep(); return; }
            if (track == null) return;
            String reason = reject(c, song, false);
            if (reason != null && chain < 8) {
                chain++; internal = true;
                try { step(true); } finally { internal = false; }
                return;
            }
            remember(c, song, track);
        }
        if (track == null) return;
        long[] trim = trim(c, track);
        if (trim[0] <= 0 && trim[1] <= 0) return;
        long pos = position(), dur = duration();
        if (pos < 0 || dur <= 0) return;
        if (trim[0] > 0 && !startDone) {
            startDone = true;
            if (pos < trim[0] - 400 && now - startedAt < 20000 && trim[0] < dur - 2000) seek(trim[0]);
        }
        if (trim[1] > 0 && !endDone && pos >= trim[1] && pos < dur - 700 && playing()) {
            endDone = true; internal = true;
            try { step(true); } finally { internal = false; }
        }
    }

    /**
     * Returns the next periodic tick delay in milliseconds, or -1 when no active sleep timer or
     * per-track trim needs polling.
     */
    static long nextTickDelayMs(Context c, Object state, boolean anyPlaying) {
        if (sleepMode != SLEEP_OFF) {
            long left = sleepLeft();
            long fadeMs = c == null ? 0L : fadeSeconds(c) * 1000L;
            return (left >= 0L && left <= fadeMs + 1500L) ? 500L : 1000L;
        }
        if (!anyPlaying || c == null || state == null) return -1L;
        Object song = SoundFx.song(state, 0);
        String track = song == null ? null : key(song);
        if (track == null) return -1L;
        long[] t = trim(c, track);
        return (t[0] > 0 || t[1] > 0) ? 500L : -1L;
    }

    static boolean wifi(Context c) {
        try {
            ConnectivityManager manager = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities network = manager == null ? null : manager.getNetworkCapabilities(manager.getActiveNetwork());
            return network == null || !network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        } catch (Throwable e) { return true; }
    }

    static String sourceKey(boolean wifi, String kind) { return "src_" + (wifi ? "wifi_" : "cell_") + kind; }

    static boolean sourceEnabled(Context c, boolean wifi, String kind) {
        return prefs(c).getBoolean(sourceKey(wifi, kind), true);
    }


    static boolean decide(String pin, String kind, boolean enabled) { return pin == null || pin.isEmpty() ? enabled : pin.equals(kind); }

    static boolean allow(Context c, Object song, String kind) {
        try {
            return decide(pin(c, key(song)), kind, sourceEnabled(c, wifi(c), kind));
        } catch (Throwable e) { return true; }
    }

    public static boolean preferred(Context c, String query, Object song, long token) {
        if (c == null) return false;
        boolean direct = allow(c, song, DIRECT), engine = allow(c, song, NOTEBURNER);
        if (direct && PlaybackStart.tryResumeParkedDirectSession(c, query, song, token)) return true;
        if (direct && engine) return PlaybackStart.preferred(c, query, song, token);
        if (!direct || PlaybackStart.isInBackoff(c, query)) return false;
        PlaybackStart.beforeDirectBegin(c, query, song);
        return PlaybackStart.beginAtRestorePoint(c, query, song, token);
    }

    public static boolean noteburner(Context c, String query, Object song, long token) {
        return c != null && allow(c, song, NOTEBURNER) && ProviderBridge.current().begin(NOTEBURNER, c, query, song, token);
    }

    public static boolean direct(Context c, String query, Object song, long token) {
        if (c == null || !allow(c, song, DIRECT)) return false;
        if (PlaybackStart.tryResumeParkedDirectSession(c, query, song, token)) return true;
        if (PlaybackStart.isInBackoff(c, query)) return false;
        PlaybackStart.beforeDirectBegin(c, query, song);
        return PlaybackStart.beginAtRestorePoint(c, query, song, token);
    }

    public static void lyrics(org.json.JSONObject o) {
        try {
            Context c = SoundFx.context();
            if (c == null || o == null) return;
            SharedPreferences p = c.getSharedPreferences("settings_prefs", 0);
            com.music.spotui.lyrics.studio.StudioPrefs.migrateSize(p);
            o.put("size", p.getInt("spicy_lyrics_size", 100)).put("align", p.getInt("spicy_lyrics_align", 0)).put("spacing", p.getInt("spicy_lyrics_spacing", 1))
                    .put("dim", p.getInt("spicy_lyrics_dim", 1)).put("bold", p.getBoolean("spicy_lyrics_bold", true)).put("blur", p.getBoolean("spicy_lyrics_blur", true))
                    .put("glow", p.getBoolean("spicy_lyrics_glow", true)).put("lift", p.getBoolean("spicy_lyrics_lift", true)).put("dots", p.getBoolean("spicy_lyrics_dots", true))
                    .put("backing", p.getBoolean("spicy_lyrics_backing", true)).put("autoTiming", p.getBoolean("spicy_lyrics_auto_timing", true))
                    .put("style", p.getString("spicy_lyrics_style", "studio"));
            com.music.spotui.lyrics.studio.StudioPrefs.fill(p, o);
        } catch (Throwable ignored) { }
    }

    static int fadeSeconds(Context c) { return Math.max(0, prefs(c).getInt("sleep_fade", 20)); }

    static void sleep(Context c, int mode, int minutes) {
        sleepMode = mode;
        SoundFx.master = 1;
        if (mode == SLEEP_TIMER) sleepEnd = SystemClock.elapsedRealtime() + minutes * 60000L;
        if (mode == SLEEP_SONG) sleepKey = lastKey;
        if (mode != SLEEP_OFF) prefs(c).edit().putInt("sleep_last", mode == SLEEP_SONG ? -1 : minutes).apply();
        com.music.spotui.di.SongPlayer.refreshAudioOffload();
        SoundFx.poke();
    }

    static void sleepAdd(int minutes) { if (sleepMode == SLEEP_TIMER) { sleepEnd += minutes * 60000L; SoundFx.master = 1; } }

    static long sleepLeft() {
        if (sleepMode == SLEEP_TIMER) return Math.max(0, sleepEnd - SystemClock.elapsedRealtime());
        if (sleepMode == SLEEP_SONG) { long pos = position(), dur = duration(); return pos < 0 || dur <= 0 ? -1 : Math.max(0, dur - pos); }
        return 0;
    }

    static double fadeLevel(long left, long fade) {
        if (fade <= 0 || left >= fade) return 1;
        double x = Math.max(0, left) / (double) fade;
        return x * x;
    }

    private static void sleepTick(Context c) {
        int mode = sleepMode;
        if (mode == SLEEP_OFF) return;
        long left = sleepLeft();
        if (left < 0) return;
        if (mode == SLEEP_SONG && sleepKey == null) sleepKey = lastKey;
        SoundFx.master = fadeLevel(left, fadeSeconds(c) * 1000L);
        if (left <= (mode == SLEEP_SONG ? 650 : 0)) finishSleep();
    }

    private static void finishSleep() {
        sleepMode = SLEEP_OFF; sleepKey = null;
        pause();
        main().postDelayed(() -> { if (sleepMode == SLEEP_OFF) SoundFx.master = 1; }, 1500);
    }

    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
