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

package com.music.spotui.desk;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for desk volume. */
public final class DeskVolume {
    private static final String PREFS = "spotishit_desk";
    private static final String KEY = "volume";
    private static final String MUTED = "muted";
    private static final Map<Object, Float> BASE = new WeakHashMap<Object, Float>();
    private static float gain = -1f;
    private static boolean muted;
    private static Method setVolume;
    private static Class<?> exoType;

    private DeskVolume() {
    }

    public static void exo(Object player, float volume) {
        if (player == null) {
            return;
        }
        synchronized (BASE) {
            BASE.put(player, Float.valueOf(volume));
        }
        apply(player, volume * effective());
    }

    public static boolean intercept(Object target, String name, Object[] args) {
        if (target == null || !"setVolume".equals(name) || args == null || args.length != 1 || !(args[0] instanceof Float)) {
            return false;
        }
        if (!isExo(target)) {
            return false;
        }
        exo(target, ((Float) args[0]).floatValue());
        return true;
    }

    private static boolean isExo(Object target) {
        try {
            if (exoType == null) {
                exoType = Class.forName("androidx.media3.exoplayer.ExoPlayer");
            }
            return exoType.isInstance(target);
        } catch (Throwable error) {
            return false;
        }
    }

    private static void apply(Object player, float value) {
        try {
            if (setVolume == null) {
                setVolume = Class.forName("androidx.media3.common.Player").getMethod("setVolume", float.class);
            }
            setVolume.invoke(player, Float.valueOf(Math.max(0f, Math.min(1f, value))));
        } catch (Throwable error) {
            Log.w(Desk.TAG, "volume apply failed: " + error);
        }
    }

    private static SharedPreferences prefs() {
        try {
            Context c = Desk.activity();
            if (c == null) {
                Object app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
                c = (Context) app;
            }
            return c == null ? null : c.getSharedPreferences(PREFS, 0);
        } catch (Throwable error) {
            return null;
        }
    }

    static float gain() {
        if (gain < 0f) {
            SharedPreferences p = prefs();
            gain = p == null ? 1f : p.getFloat(KEY, 1f);
            muted = p != null && p.getBoolean(MUTED, false);
        }
        return gain;
    }

    static boolean muted() {
        gain();
        return muted;
    }

    private static float effective() {
        float g = gain();
        return muted ? 0f : g * g;
    }

    static void setGain(float value) {
        gain = Math.max(0f, Math.min(1f, value));
        if (gain > 0f) {
            muted = false;
        }
        save();
        reapply();
    }

    static void toggleMute() {
        gain();
        muted = !muted;
        if (!muted && gain <= 0.01f) {
            gain = 0.5f;
        }
        save();
        reapply();
    }

    private static long lastSave;

    private static void save() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastSave < 400L) {
            Desk.MAIN.removeCallbacks(SAVE);
            Desk.MAIN.postDelayed(SAVE, 450L);
            return;
        }
        lastSave = now;
        persist();
    }

    private static final Runnable SAVE = new Runnable() {
        public void run() {
            lastSave = android.os.SystemClock.uptimeMillis();
            persist();
        }
    };

    private static void persist() {
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putFloat(KEY, gain).putBoolean(MUTED, muted).apply();
        }
    }

    static void reapply() {
        Object sp = Desk.songPlayer();
        for (String name : new String[]{"player", "secondaryPlayer"}) {
            Object player = DeskKit.field(sp, "com.music.spotui.di.SongPlayer", name);
            if (player != null) {
                synchronized (BASE) {
                    if (!BASE.containsKey(player)) {
                        BASE.put(player, Float.valueOf(1f));
                    }
                }
            }
        }
        ArrayList<Map.Entry<Object, Float>> entries;
        synchronized (BASE) {
            entries = new ArrayList<Map.Entry<Object, Float>>(BASE.entrySet());
        }
        float e = effective();
        for (Map.Entry<Object, Float> entry : entries) {
            if (entry.getKey() != null) {
                apply(entry.getKey(), entry.getValue().floatValue() * e);
            }
        }
    }

    static void ensure() {
        if (gain() >= 0.999f && !muted) {
            return;
        }
        Object player = DeskKit.field(Desk.songPlayer(), "com.music.spotui.di.SongPlayer", "player");
        if (player == null) {
            return;
        }
        boolean known;
        synchronized (BASE) {
            known = BASE.containsKey(player);
        }
        if (!known) {
            exo(player, 1f);
        }
    }
}
