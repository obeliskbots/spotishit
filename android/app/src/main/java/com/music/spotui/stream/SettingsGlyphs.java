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

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The line icons of the Settings screens, in the style of BitChord's icon set (GPL-3.0, credited in
 * NOTICE.md): one colour, round caps and joins, and outlines drawn on a 24 by 24 grid. The gauge,
 * star, chevron and clock follow the shapes in BitChord's BitChordIcons; the other shapes are drawn
 * for Spotishit in the same manner.
 *
 * <p>Each icon is a path in SVG path syntax, parsed once and kept. A few icons add small filled dots.
 * [forSound] maps the [SoundIcons] kinds that Settings rows use to these icons, so every row of the
 * Settings pages shares one style; kinds without a counterpart here keep their [SoundIcons] drawing.
 * The two arrows, back and chevron, point the other way in a layout that runs from right to left.
 */
public final class SettingsGlyphs extends Drawable {
    /** Line width on the 24 unit grid. */
    static final float STROKE = 1.8f;

    /** Every icon name, in the order of the drawings below. Used by the unit test. */
    static final String[] NAMES = {
            "palette", "layout", "sound", "playback", "controls", "storage", "account", "about", "language", "extensions",
            "tv", "spark", "glow", "seekbar", "widgets", "lockscreen", "appicon", "equalizer", "gauge", "balance",
            "crossfade", "quality", "cloud", "mic", "block", "eye", "eyeoff", "swipe", "tabs", "upload", "download",
            "chart", "clock", "history", "reset", "people", "sync", "broadcast", "bell", "lyrics", "toggle", "search",
            "heart", "gear", "star", "chevron", "home", "cards", "device", "timer", "trash", "headphones", "moon",
            "plus", "minus", "close", "check", "song", "playlist", "album", "textsize", "tap", "hold", "next",
            "previous", "play", "shuffle", "wifi", "cell", "up", "down", "save", "copy", "library", "back", "handle", "folder",
    };

    private static final Map<String, Path> PATHS = new HashMap<>();
    private static final Map<String, float[]> DOTS = new HashMap<>();

    private final String name;
    private final int size;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** An icon by [name] (see [NAMES]) in [color], [size] pixels square when it has no bounds of its own. */
    public SettingsGlyphs(String name, int color, int size) {
        this.name = name;
        this.size = size;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeWidth(STROKE);
        line.setColor(color);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(color);
    }

    /**
     * The Settings icon that stands for a [SoundIcons] kind, or null when there is none and the
     * [SoundIcons] drawing is used instead.
     */
    static Drawable forSound(int kind, int color, int size) {
        String name = soundName(kind);
        return name == null ? null : new SettingsGlyphs(name, color, size);
    }

    /** A [SoundIcons] kind's Settings icon when there is one, else the [SoundIcons] drawing. */
    static Drawable sound(int kind, int color, int size) {
        Drawable glyph = forSound(kind, color, size);
        return glyph != null ? glyph : new SoundIcons(kind, color, size);
    }

    static String soundName(int kind) {
        switch (kind) {
            case SoundIcons.EQ: return "equalizer";
            case SoundIcons.LEVEL: case SoundIcons.SPEED: case SoundIcons.PREAMP: return "gauge";
            case SoundIcons.BALANCE: return "balance";
            case SoundIcons.CROSSFADE: return "crossfade";
            case SoundIcons.HEADPHONES: return "headphones";
            case SoundIcons.SPEAKER: case SoundIcons.SOUND: return "sound";
            case SoundIcons.HOME: return "home";
            case SoundIcons.MOON: return "moon";
            case SoundIcons.RESET: return "reset";
            case SoundIcons.CHEVRON: return "chevron";
            case SoundIcons.UP: return "up";
            case SoundIcons.DOWN: return "down";
            case SoundIcons.EYE: return "eye";
            case SoundIcons.EYE_OFF: return "eyeoff";
            case SoundIcons.INFO: return "about";
            case SoundIcons.SHUFFLE: return "shuffle";
            case SoundIcons.ALBUM: return "album";
            case SoundIcons.TRASH: return "trash";
            case SoundIcons.CHECK: return "check";
            case SoundIcons.PLAYLIST: return "playlist";
            case SoundIcons.SONG: return "song";
            case SoundIcons.ALL: return "language";
            case SoundIcons.PLUS: return "plus";
            case SoundIcons.MINUS: return "minus";
            case SoundIcons.SAVE: return "save";
            case SoundIcons.GRID: return "widgets";
            case SoundIcons.DEVICE: return "device";
            case SoundIcons.SPARK: return "spark";
            case SoundIcons.TIMER: return "timer";
            case SoundIcons.BLOCK: return "block";
            case SoundIcons.NEXT: return "next";
            case SoundIcons.PREVIOUS: return "previous";
            case SoundIcons.PLAY: return "playback";
            case SoundIcons.HEART: return "heart";
            case SoundIcons.CLOUD: return "cloud";
            case SoundIcons.BACKUP: case SoundIcons.UPLOAD: return "upload";
            case SoundIcons.SWIPE: return "swipe";
            case SoundIcons.BELL: return "bell";
            case SoundIcons.TABS: return "tabs";
            case SoundIcons.LYRICS: return "lyrics";
            case SoundIcons.TEXT_SIZE: return "textsize";
            case SoundIcons.WIFI: return "wifi";
            case SoundIcons.CELL: return "cell";
            case SoundIcons.DOWNLOAD: return "download";
            case SoundIcons.HISTORY: return "history";
            case SoundIcons.SEARCH: return "search";
            case SoundIcons.LIBRARY: return "library";
            case SoundIcons.FOLDER: return "folder";
            case SoundIcons.CARDS: return "cards";
            case SoundIcons.COPY: case SoundIcons.PASTE: return "copy";
            case SoundIcons.TAP: return "tap";
            case SoundIcons.HOLD: return "hold";
            case SoundIcons.GEAR: return "gear";
            case SoundIcons.MIC: return "mic";
            case SoundIcons.CLOSE: return "close";
            case SoundIcons.STAR: return "star";
            case SoundIcons.WAVE: return "quality";
            case SoundIcons.GLOW: return "glow";
            default: return null;
        }
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int alpha) { line.setAlpha(alpha); dot.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { line.setColorFilter(filter); dot.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        float scale = Math.min(b.width(), b.height()) / 24f;
        if (scale <= 0) return;
        Path path = path(name);
        int save = canvas.save();
        canvas.translate(b.left + (b.width() - 24f * scale) / 2f, b.top + (b.height() - 24f * scale) / 2f);
        canvas.scale(scale, scale);
        if (getLayoutDirection() == View.LAYOUT_DIRECTION_RTL && (name.equals("back") || name.equals("chevron"))) canvas.scale(-1f, 1f, 12f, 12f);
        if (path != null) canvas.drawPath(path, line);
        float[] dots = DOTS.get(name);
        if (dots != null) for (int i = 0; i + 2 < dots.length; i += 3) canvas.drawCircle(dots[i], dots[i + 1], dots[i + 2], dot);
        canvas.restoreToCount(save);
    }

    /** The parsed outline of [name], or null for an unknown name. */
    static Path path(String name) {
        synchronized (PATHS) {
            if (PATHS.containsKey(name)) return PATHS.get(name);
            String data = data(name);
            Path path = null;
            if (data != null) {
                try { path = androidx.core.graphics.PathParser.createPathFromPathData(data); }
                catch (RuntimeException ignored) { }
            }
            PATHS.put(name, path);
            return path;
        }
    }

    /** The filled dots of [name] as x, y, radius triples, or null. */
    static float[] dots(String name) { return DOTS.get(name); }

    static {
        DOTS.put("palette", new float[] {7.7f, 11.6f, 1.2f, 9.5f, 7.8f, 1.2f, 13.9f, 7.2f, 1.2f, 17f, 10.2f, 1.2f});
        DOTS.put("about", new float[] {12f, 7.9f, 1.2f});
        DOTS.put("storage", new float[] {17.1f, 17.1f, 1.1f});
        DOTS.put("broadcast", new float[] {12f, 12f, 1.7f});
        DOTS.put("wifi", new float[] {12f, 19f, 1.25f});
        DOTS.put("tap", new float[] {12f, 12f, 2.4f});
    }

    private static String circle(float cx, float cy, float r) {
        return String.format(Locale.ROOT, "M%.2f %.2fa%.2f %.2f 0 1 0 %.2f 0a%.2f %.2f 0 1 0 %.2f 0z", cx - r, cy, r, r, 2 * r, r, r, -2 * r);
    }

    private static String box(float l, float t, float r, float b, float rad) {
        return String.format(Locale.ROOT, "M%.2f %.2fH%.2fa%.2f %.2f 0 0 1 %.2f %.2fV%.2fa%.2f %.2f 0 0 1 %.2f %.2fH%.2fa%.2f %.2f 0 0 1 %.2f %.2fV%.2fa%.2f %.2f 0 0 1 %.2f %.2fz",
                l + rad, t, r - rad, rad, rad, rad, rad, b - rad, rad, rad, -rad, rad, l + rad, rad, rad, -rad, -rad, t + rad, rad, rad, rad, -rad);
    }

    /** A cog with [teeth] square teeth around a hub, as path data. */
    private static String gear(int teeth, float outer, float inner, float hub) {
        StringBuilder out = new StringBuilder();
        double step = Math.PI * 2 / teeth;
        for (int i = 0; i < teeth; i++) {
            double a = i * step - Math.PI / 2;
            double[] angles = {a - step * 0.36, a - step * 0.2, a + step * 0.2, a + step * 0.36};
            float[] radii = {inner, outer, outer, inner};
            for (int k = 0; k < 4; k++) {
                float x = 12f + (float) Math.cos(angles[k]) * radii[k], y = 12f + (float) Math.sin(angles[k]) * radii[k];
                out.append(out.length() == 0 ? 'M' : 'L').append(String.format(Locale.ROOT, "%.2f %.2f", x, y));
            }
        }
        return out.append('z').append(circle(12f, 12f, hub)).toString();
    }

    private static final String EYE = "M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z";
    private static final String TURN_BACK = "M4 12a8 8 0 1 0 2.35-5.65L4 8.7M4 4.5v4.2h4.2";

    private static String data(String name) {
        switch (name) {
            case "palette":
                return "M12 3.4a8.6 8.6 0 1 0 0 17.2c1.15 0 1.85-.75 1.85-1.7 0-.47-.18-.86-.46-1.2-.27-.33-.45-.74-.45-1.2 "
                        + "0-.98.8-1.75 1.78-1.75h2.03c2.22 0 3.85-1.7 3.85-3.95C20.6 6.7 16.75 3.4 12 3.4z";
            case "layout": return box(3.5f, 4f, 20.5f, 10.5f, 2f) + box(3.5f, 13.5f, 10.5f, 20f, 2f) + box(13.5f, 13.5f, 20.5f, 20f, 2f);
            case "sound":
                return "M3.75 9.75h3l4.75-4v12.5l-4.75-4h-3a.75.75 0 0 1-.75-.75v-3a.75.75 0 0 1 .75-.75z"
                        + "M15.25 9.25a3.9 3.9 0 0 1 0 5.5M17.9 6.6a7.6 7.6 0 0 1 0 10.8";
            case "playback": return circle(12f, 12f, 8.6f) + "M10.3 8.6v6.8l5.6-3.4z";
            case "pause": return circle(12f, 12f, 8.6f) + "M10 9.25v5.5M14 9.25v5.5";
            case "controls":
                return "M9.5 15V5.25a1.5 1.5 0 0 1 3 0V11.5M12.5 10.25a1.5 1.5 0 0 1 3 0v1.25M15.5 11a1.5 1.5 0 0 1 3 0v3.25"
                        + "a6.25 6.25 0 0 1-6.25 6.25h-.4a5.75 5.75 0 0 1-4.6-2.3l-2.6-3.45a1.5 1.5 0 0 1 2.35-1.85L9.5 15";
            case "storage":
                return "M3.5 14.5l2.1-8.4A2 2 0 0 1 7.55 4.6h8.9a2 2 0 0 1 1.95 1.5l2.1 8.4" + box(3.5f, 14.5f, 20.5f, 19.75f, 2.25f) + "M6.75 17.1h5";
            case "battery": return box(3.5f, 7.25f, 18.5f, 16.75f, 2.25f) + "M21 10.5v3M8 12h5.5M10.75 9.25v5.5";
            case "account": return circle(12f, 12f, 8.6f) + circle(12f, 10f, 3.1f) + "M6.3 18.3a6.6 6.6 0 0 1 11.4 0";
            case "about": return circle(12f, 12f, 8.6f) + "M12 11v5.25";
            case "language":
                return circle(12f, 12f, 8.6f) + "M3.4 12h17.2M12 3.4c2.25 2.35 3.4 5.2 3.4 8.6s-1.15 6.25-3.4 8.6"
                        + "M12 3.4C9.75 5.75 8.6 8.6 8.6 12s1.15 6.25 3.4 8.6";
            case "extensions":
                // A puzzle piece: knobs on the top and right edges, a socket in the left edge.
                return "M6 6.5h3a2 2 0 1 1 4 0h3a1.5 1.5 0 0 1 1.5 1.5v3a2 2 0 1 1 0 4v3a1.5 1.5 0 0 1-1.5 1.5H6"
                        + "A1.5 1.5 0 0 1 4.5 18v-3a2 2 0 1 0 0-4V8A1.5 1.5 0 0 1 6 6.5z";
            case "tv": return box(3f, 4.75f, 21f, 16.25f, 2.25f) + "M8.5 19.75h7";
            case "spark":
                return "M11 3c.6 4.4 2.1 5.9 6.5 6.5-4.4.6-5.9 2.1-6.5 6.5-.6-4.4-2.1-5.9-6.5-6.5 4.4-.6 5.9-2.1 6.5-6.5z"
                        + "M18.25 15.25c.2 1.45.6 1.85 2 2-1.4.2-1.8.6-2 2-.2-1.4-.6-1.8-2-2 1.4-.15 1.8-.55 2-2z";
            case "glow":
                return circle(12f, 12f, 3.75f) + "M12 3v1.75M12 19.25V21M3 12h1.75M19.25 12H21M5.6 5.6l1.25 1.25"
                        + "M17.15 17.15l1.25 1.25M5.6 18.4l1.25-1.25M17.15 6.85l1.25-1.25";
            case "seekbar": return "M3.5 12h5M15.5 12h5" + circle(12f, 12f, 3.25f);
            case "widgets":
                return box(3.75f, 3.75f, 10.75f, 10.75f, 2.25f) + box(13.25f, 3.75f, 20.25f, 10.75f, 2.25f)
                        + box(3.75f, 13.25f, 10.75f, 20.25f, 2.25f) + box(13.25f, 13.25f, 20.25f, 20.25f, 2.25f);
            case "lockscreen":
                return box(6f, 2.75f, 18f, 21.25f, 2.75f) + box(9.25f, 12f, 14.75f, 16.5f, 1.1f) + "M10.5 12v-1.25a1.5 1.5 0 0 1 3 0V12M10.75 5.75h2.5";
            case "appicon": return box(3.75f, 3.75f, 20.25f, 20.25f, 5f) + circle(12f, 12f, 3.25f);
            case "equalizer":
                return "M4 7h9M17 7h3M4 12h3M11 12h9M4 17h11M19 17h1" + circle(15f, 7f, 2f) + circle(9f, 12f, 2f) + circle(17f, 17f, 2f);
            case "gauge":
                // BitChord's speed gauge: an open dial, a needle with its hub and a base line.
                return "M4.1 16.8a8.4 8.4 0 1 1 15.8 0M12 15.8l4.7-6.5M10.9 16.9a1.1 1.1 0 1 1 2.2 0a1.1 1.1 0 1 1-2.2 0M5.4 19.5h13.2";
            case "balance":
                return "M12 4.5v15M8 19.5h8M5 7.5h14M5 7.5l-2.5 6a2.5 2.5 0 0 0 5 0zM19 7.5l-2.5 6a2.5 2.5 0 0 0 5 0z";
            case "crossfade": return circle(9f, 12f, 5.75f) + circle(15f, 12f, 5.75f);
            case "quality": return "M4.5 10v4M8.25 7v10M12 4.5v15M15.75 8v8M19.5 10.5v3";
            case "cloud": return "M7 18.5h10.5a4.05 4.05 0 0 0 .4-8 5.5 5.5 0 0 0-10.6-1.5A4.75 4.75 0 0 0 7 18.5z";
            case "mic": return box(9f, 3.25f, 15f, 13.25f, 3f) + "M5.75 10.75a6.25 6.25 0 0 0 12.5 0M12 17v3.5M9 20.5h6";
            case "block": return circle(12f, 12f, 8.6f) + "M5.9 5.9l12.2 12.2";
            case "eye": return EYE + circle(12f, 12f, 2.75f);
            case "eyeoff": return EYE + circle(12f, 12f, 2.75f) + "M4 4l16 16";
            case "swipe": return "M4 8.5h12M12.5 5l3.5 3.5-3.5 3.5M20 15.5H8M11.5 12L8 15.5l3.5 3.5";
            case "tabs": return box(3.5f, 4.5f, 20.5f, 19.5f, 2.5f) + "M3.5 15h17M9.2 15v4.5M14.8 15v4.5";
            case "upload": return "M12 15.5V4.5M7.5 9L12 4.5 16.5 9M4.5 14.5v3a2.5 2.5 0 0 0 2.5 2.5h10a2.5 2.5 0 0 0 2.5-2.5v-3";
            case "download": return "M12 4.5v11M7.5 11l4.5 4.5 4.5-4.5M4.5 19.5h15";
            case "chart": return "M4 20h16M7 16.5v-5M12 16.5v-11M17 16.5v-7";
            case "clock":
                // BitChord's clock: a dial and two hands joined at the pivot.
                return circle(12f, 12f, 8.6f) + "M12 7.4V12l3.4 1.8";
            case "history": return TURN_BACK + "M12 8v4l2.8 1.6";
            case "reset": return TURN_BACK;
            case "people": return circle(9f, 8.5f, 3f) + "M3.5 18.5a5.5 5.5 0 0 1 11 0M15.5 5.6a3 3 0 0 1 0 5.8M17.5 13.6a5.5 5.5 0 0 1 3 4.9";
            case "sync": return "M19.5 9A8 8 0 0 0 5.3 7.2M4.5 15a8 8 0 0 0 14.2 1.8M5.3 3.6v3.6h3.6M18.7 20.4v-3.6h-3.6";
            case "broadcast": return "M8.5 8.5a5 5 0 0 0 0 7M15.5 8.5a5 5 0 0 1 0 7M5.6 5.6a9 9 0 0 0 0 12.8M18.4 5.6a9 9 0 0 1 0 12.8";
            case "bell": return "M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 2h-15zM10.2 20.8a2 2 0 0 0 3.6 0";
            case "lyrics":
                return "M5 4.5h14a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5h-6.5l-4.5 3.75V16.5H5A1.5 1.5 0 0 1 3.5 15V6A1.5 1.5 0 0 1 5 4.5z"
                        + "M7.5 8.75h9M7.5 12.25h5.5";
            case "toggle": return box(2.75f, 7f, 21.25f, 17f, 5f) + circle(16.25f, 12f, 2.6f);
            case "search": return circle(10.75f, 10.75f, 6.5f) + "M15.6 15.6L20 20";
            case "heart": return "M12 19.5s-7.5-4.6-7.5-10.1A4.15 4.15 0 0 1 12 7.1a4.15 4.15 0 0 1 7.5 2.3c0 5.5-7.5 10.1-7.5 10.1z";
            case "gear": return gear(8, 9f, 6.9f, 2.9f);
            case "star":
                // BitChord's star: outer radius 9, centred on its own bounds.
                return "M12 3.86L14.33 9.66 20.56 10.08 15.77 14.08 17.29 20.14 12 16.82 6.71 20.14 8.23 14.08 3.44 10.08 9.67 9.66z";
            case "key": return circle(8f, 15.5f, 4.25f) + "M11.1 12.4L19.5 4M16 7.5l2.75 2.75M13.6 9.9l1.9 1.9";
            case "pencil": return "M4.5 19.5l1-4.25L16 4.75a1.6 1.6 0 0 1 2.25 0l1 1a1.6 1.6 0 0 1 0 2.25L8.75 18.5zM14.25 6.5l3.25 3.25";
            case "chevron": return "M9.5 6.2L15.3 12 9.5 17.8";
            case "home": return "M4 10.25L12 3.75l8 6.5V19a1.25 1.25 0 0 1-1.25 1.25H14.5v-5.5h-5v5.5H5.25A1.25 1.25 0 0 1 4 19z";
            case "cards": return box(4f, 9f, 20f, 20.5f, 2.5f) + "M6 6h12M8.5 3.5h7";
            case "device": return box(6.5f, 2.75f, 17.5f, 21.25f, 2.6f) + "M10.5 18.25h3";
            case "timer": return circle(12f, 13.25f, 7.5f) + "M12 9.75v3.5l2.25 1.5M9.75 2.75h4.5M18.25 6.75l1.25-1.25";
            case "trash":
                return "M4.5 6.5h15M9.5 6.5V4.75a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1V6.5M6.5 6.5l.8 12.2a1.5 1.5 0 0 0 1.5 1.4h6.4"
                        + "a1.5 1.5 0 0 0 1.5-1.4l.8-12.2M10 10.5v6M14 10.5v6";
            case "headphones":
                return "M4.25 14v-1.5a7.75 7.75 0 0 1 15.5 0V14" + box(3.5f, 14f, 7.5f, 20.25f, 1.75f) + box(16.5f, 14f, 20.5f, 20.25f, 1.75f);
            case "moon": return "M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9z";
            case "plus": return "M12 5v14M5 12h14";
            case "minus": return "M5 12h14";
            case "close": return "M6 6l12 12M18 6L6 18";
            case "check": return "M5 12.5l4.5 4.5L19 7.5";
            case "song": return "M9 17.5V5.5l10-2v12" + circle(6.75f, 17.5f, 2.25f) + circle(16.75f, 15.5f, 2.25f);
            case "playlist": return "M4 6.5h12M4 11.5h12M4 16.5h7M17.5 19.5v-7l3-1" + circle(15.75f, 19.5f, 1.75f);
            case "album": return circle(12f, 12f, 8.6f) + circle(12f, 12f, 2.5f);
            case "textsize": return "M3.5 7V5.5h9V7M8 5.5v13M6 18.5h4M13.5 11.5v-1h7v1M17 10.5v8M15.5 18.5h3";
            case "tap": return circle(12f, 12f, 7.5f);
            case "hold": return circle(12f, 12f, 3f) + "M12 3.5v2M12 18.5v2M3.5 12h2M18.5 12h2";
            case "next": return "M6 6.5l8 5.5-8 5.5zM18 6v12";
            case "previous": return "M18 6.5l-8 5.5 8 5.5zM6 6v12";
            case "play": return "M8 5.5v13l10.5-6.5z";
            case "shuffle":
                return "M3.5 17c5.5 0 7-10 17-10M3.5 7c5.5 0 7 10 17 10M17.75 4.25L20.5 7l-2.75 2.75M17.75 14.25L20.5 17l-2.75 2.75";
            case "wifi": return "M2.75 9.25a13.5 13.5 0 0 1 18.5 0M5.75 12.5a9 9 0 0 1 12.5 0M8.75 15.75a4.5 4.5 0 0 1 6.5 0";
            case "cell": return "M5 18.5v-2M9.5 18.5v-5M14 18.5v-8M18.5 18.5V5.5";
            case "up": return "M6 14.5l6-6 6 6";
            case "down": return "M6 9.5l6 6 6-6";
            case "save": return "M5 4h11l3 3v12a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1zM8.5 4v4.5h6V4M8 20v-6h8v6";
            case "copy": return box(8.5f, 8.5f, 19.5f, 19.5f, 2f) + "M15.5 8.5V6a1.5 1.5 0 0 0-1.5-1.5H6A1.5 1.5 0 0 0 4.5 6v8A1.5 1.5 0 0 0 6 15.5h2.5";
            case "library": return "M5 4.5v15M9.5 4.5v15M14 5.5l4.5 13.5";
            case "folder": return "M3.5 7a2 2 0 0 1 2-2h3.7a2 2 0 0 1 1.45.62L12 7.05h6.5a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z";
            case "back": return "M19.5 12h-15M10.5 6l-6 6 6 6";
            case "handle": return "M5 9h14M5 15h14";
            default: return null;
        }
    }
}
