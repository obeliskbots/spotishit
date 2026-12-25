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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.Log;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * What the home screen widgets need from the DJ: starting and stopping it with a vibe, and a
 * short list of songs that fit the current time of day.
 *
 * The picks are computed on the device from the play history the DJ already keeps (the
 * {@code nbplay/history.tsv} file and the DJ's own plays). Songs that were finished at this time of
 * day in the last few weeks score highest; songs that were skipped score lower. Nothing is sent
 * anywhere.
 */
public final class DjWidgetBridge {
    private static final String TAG = "DjWidgetBridge";

    /** Plays older than this many days are ignored for the picks. */
    private static final double HALF_LIFE_DAYS = 18.0;
    /** Songs played this recently are left out so the picks do not repeat what just played. */
    private static final long RECENT_GAP_MS = 90L * 60L * 1000L;
    /** Most songs one artist can have among the picks. */
    private static final int PER_ARTIST = 2;

    /** One suggested song: its Spotify track id, title and artist, and its score. */
    public static final class Pick {
        public final String trackId;
        public final String title;
        public final String artist;
        public final double score;

        Pick(String trackId, String title, String artist, double score) {
            this.trackId = trackId;
            this.title = title;
            this.artist = artist;
            this.score = score;
        }
    }

    private DjWidgetBridge() { }

    /** The part of the day at [now], such as "morning" or "late night", as the DJ names it. */
    public static String partName(long now) {
        return DjTaste.PART_NAMES[DjTaste.partOf(now, TimeZone.getDefault())];
    }

    /**
     * The DJ vibe that suits the time of day: calm early and late, upbeat in the morning, focused
     * in the afternoon, and the personal mix in the evening. The names are DJ presets.
     */
    public static String presetForNow(long now) {
        switch (DjTaste.partOf(now, TimeZone.getDefault())) {
            case 0: return "Late night";
            case 1: return "Chill";
            case 2: return "Feel good";
            case 3: return "Focus";
            case 4: return "For you";
            default: return "Chill";
        }
    }

    /** True while the DJ is choosing the music. */
    public static boolean active() {
        DjEngine engine = DjEngine.peek();
        return engine != null && (engine.active || engine.starting);
    }

    /**
     * Starts the DJ with the named preset, or with the last vibe when [preset] is null or unknown.
     * The DJ takes over the queue once its first songs are planned.
     */
    public static void start(Context context, String preset) {
        DjEngine engine = DjEngine.get(context);
        DjMood mood = null;
        if (preset != null) {
            for (String name : DjMood.PRESETS) {
                if (name.equals(preset)) {
                    mood = DjMood.preset(name);
                    break;
                }
            }
        }
        engine.start(mood);
    }

    /** True while the DJ is talking between songs; not while its line waits for the paused music. */
    public static boolean talking() {
        DjEngine engine = DjEngine.peek();
        return engine != null && (engine.active || engine.starting) && engine.talking && !DjVoice.waits();
    }

    /** What the DJ says now, or an empty string. */
    public static String caption() {
        DjEngine engine = DjEngine.peek();
        String text = engine == null ? "" : engine.caption;
        return text == null ? "" : text;
    }

    /** Ends the DJ's current talk; the song it introduced plays on. */
    public static void skipTalk() {
        DjEngine engine = DjEngine.peek();
        if (engine != null && engine.talking) engine.skipTalk();
    }

    /** Runs on the main thread whenever the DJ starts, stops, talks or changes what it says. Set by the widgets. */
    private static volatile Runnable watcher;

    /** Sets the code that runs when the DJ's state changes; see {@link #watcher}. */
    public static void watch(Runnable onChange) {
        watcher = onChange;
    }

    /** Called by the DJ on the main thread after each change of its state. */
    static void engineChanged() {
        Runnable target = watcher;
        if (target == null) return;
        try {
            target.run();
        } catch (Throwable error) {
            android.util.Log.w(TAG, "The DJ change was not passed on", error);
        }
    }

    /** Stops the DJ. The current song keeps playing. */
    public static void stop() {
        DjEngine engine = DjEngine.peek();
        if (engine != null) engine.stop();
    }

    /**
     * Up to [limit] songs for the current part of the day, best first. A play scores by how much
     * of the song was heard (negative for skips), halves in weight every {@link #HALF_LIFE_DAYS}
     * days, and counts fully at the same part of the day, partly in the neighbouring parts and a
     * little otherwise. Reads files, so it must not run on the main thread.
     */
    public static List<Pick> picks(Context context, int limit) {
        List<Pick> out = new ArrayList<Pick>();
        try {
            List<DjPlay> plays = new DjStore(context.getApplicationContext()).plays();
            long now = System.currentTimeMillis();
            TimeZone zone = TimeZone.getDefault();
            int part = DjTaste.partOf(now, zone);
            Map<String, double[]> scores = new HashMap<String, double[]>();
            Map<String, DjPlay> latest = new HashMap<String, DjPlay>();
            for (DjPlay play : plays) {
                if (play.sid.length() != 22) continue;
                long age = now - play.ts;
                if (age < 0) continue;
                double decay = Math.pow(0.5, age / (HALF_LIFE_DAYS * DjTaste.DAY));
                if (decay < 0.02) continue;
                int distance = Math.abs(DjTaste.partOf(play.ts, zone) - part);
                distance = Math.min(distance, DjTaste.PARTS - distance);
                double timeFit = distance == 0 ? 1.0 : distance == 1 ? 0.45 : 0.15;
                double[] entry = scores.get(play.sid);
                if (entry == null) {
                    entry = new double[2];
                    scores.put(play.sid, entry);
                }
                entry[0] += play.weight() * decay * timeFit;
                entry[1] += 1;
                DjPlay known = latest.get(play.sid);
                if (known == null || known.ts < play.ts) latest.put(play.sid, play);
            }
            List<Pick> ranked = new ArrayList<Pick>();
            for (Map.Entry<String, double[]> entry : scores.entrySet()) {
                DjPlay last = latest.get(entry.getKey());
                if (last == null || now - last.ts < RECENT_GAP_MS) continue;
                double score = entry.getValue()[0];
                if (score <= 0.2) continue;
                ranked.add(new Pick(entry.getKey(), last.title, last.artist, score));
            }
            Collections.sort(ranked, (a, b) -> Double.compare(b.score, a.score));
            Map<String, Integer> perArtist = new HashMap<String, Integer>();
            for (Pick pick : ranked) {
                String lead = DjTrack.leadOf(pick.artist);
                Integer count = perArtist.get(lead);
                if (count != null && count >= PER_ARTIST) continue;
                perArtist.put(lead, count == null ? 1 : count + 1);
                out.add(pick);
                if (out.size() >= limit) break;
            }
        } catch (Throwable error) {
            Log.w(TAG, "Picks for the widget could not be computed", error);
        }
        return out;
    }

    /**
     * The AI DJ mark for the widgets: the DJ ring the app shows in its mini player, on a dark
     * disc with a thin red edge, drawn at [px] square. While the DJ is [active] the ring is drawn
     * with more energy and a red glow fills the disc. When [bare] is true the disc is left out and
     * only the ring is drawn, for buttons that bring their own background.
     */
    public static Bitmap badge(int px, boolean active, boolean bare) {
        int size = Math.max(16, px);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float c = size / 2f;
        float r = c - size * 0.02f;
        if (!bare) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff14080a);
            canvas.drawCircle(c, c, r, paint);
            if (active) {
                paint.setShader(new RadialGradient(c, c, r, new int[] {0x88ff3b4a, 0x00ff3b4a}, null, Shader.TileMode.CLAMP));
                canvas.drawCircle(c, c, r, paint);
                paint.setShader(null);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, size * 0.035f));
            paint.setColor(active ? 0xffff3b4a : 0xaaff3b4a);
            canvas.drawCircle(c, c, r - size * 0.02f, paint);
        }
        float ring = bare ? r * 0.78f : r * 0.56f;
        DjArt.ring(canvas, paint, c, c, ring, 1.3f, active ? 0.95f : 0.45f, DjArt.RED);
        return bitmap;
    }
}
