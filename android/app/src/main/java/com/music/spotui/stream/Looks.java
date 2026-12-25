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
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The styles of the bottom bar, the mini player and the app's surfaces. A {@link Look} holds one
 * value for each {@link Key}; {@link LookUi} and {@link LookGlass} draw what it says.
 */
public final class Looks {
    /** The kinds of a setting: one of several names, or a number between two others. */
    public static final int CHOICE = 0;

    public static final int RANGE = 1;

    /** The groups of settings. */
    public static final String NAV = "Tab bar";

    public static final String MINI = "Mini player";
    public static final String GLASS = "Glass";
    public static final String SHAPE = "Shape and type";

    /** One setting of a look: its name, the values it can have, and the one it has at first. */
    public static final class Key {
        /** Its name in saved looks. */
        public final String id;

        public final String section;

        /** Its name on screen. */
        public final String label;

        public final int kind;

        /** The names of the values of a {@link #CHOICE}, else null. */
        public final String[] options;

        public final float min;
        public final float max;
        public final float step;
        public final float fallback;
        public final String unit;

        Key(String id, String section, String label, String[] options, float fallback) {
            this.id = id;
            this.section = section;
            this.label = label;
            this.options = options;
            this.fallback = fallback;
            kind = CHOICE;
            min = 0;
            max = options.length - 1;
            step = 1;
            unit = "";
        }

        Key(
                String id,
                String section,
                String label,
                float min,
                float max,
                float step,
                float fallback,
                String unit) {
            this.id = id;
            this.section = section;
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.fallback = fallback;
            this.unit = unit;
            kind = RANGE;
            options = null;
        }

        /** The value nearest to {@code v} that this setting can have. */
        public float clamp(float v) {
            if (Float.isNaN(v)) return fallback;
            v = Math.max(min, Math.min(max, v));
            if (step > 0) v = min + Math.round((v - min) / step) * step;
            if (kind == CHOICE) v = Math.round(v);
            return Math.round(v * 1000f) / 1000f;
        }

        /** The value as it is shown next to the setting. */
        public String format(float v) {
            if (kind == CHOICE) {
                return options[Math.max(0, Math.min(options.length - 1, Math.round(v)))];
            }
            return switch (unit) {
                case "%" -> Math.round(v * 100) + "%";
                case "x" -> String.format(Locale.ROOT, "%.2fx", v);
                case "±" -> {
                    if (v == 0) yield "Neutral";
                    yield (v < 0 ? "Dark " : "Light ") + Math.round(Math.abs(v) * 100) + "%";
                }
                default -> Math.round(v) + " " + unit;
            };
        }
    }

    // The places of the settings in KEYS and in Look.v.
    public static final int NAV_LAYOUT = 0;
    public static final int NAV_MATERIAL = 1;
    public static final int NAV_INDICATOR = 2;
    public static final int NAV_LABELS = 3;
    public static final int NAV_HEIGHT = 4;
    public static final int NAV_MARGIN = 5;
    public static final int NAV_LIFT = 6;
    public static final int NAV_ROUND = 7;
    public static final int NAV_COLOR = 8;
    public static final int MOTION = 9;
    public static final int MINI_SHAPE = 10;
    public static final int MINI_MATERIAL = 11;
    public static final int MINI_HEIGHT = 12;
    public static final int MINI_MARGIN = 13;
    public static final int MINI_ART = 14;
    public static final int MINI_SWEEP = 15;
    public static final int GLASS_BLUR = 16;
    public static final int GLASS_REFRACT = 17;
    public static final int GLASS_DISPERSE = 18;
    public static final int GLASS_TINT = 19;
    public static final int GLASS_FROST = 20;
    public static final int GLASS_RIM = 21;
    public static final int GLASS_SHADOW = 22;
    public static final int GLASS_COVER = 23;
    public static final int CORNERS = 24;
    public static final int SURFACES = 25;
    public static final int FONT = 26;
    public static final int STRIP = 27;
    public static final int MINI_COLOUR = 28;

    /** Values of {@link #NAV_LAYOUT}. */
    public static final int DOCKED = 0;

    public static final int FLOATING = 1;
    public static final int SPLIT = 2;

    /** Values of {@link #NAV_MATERIAL} and {@link #MINI_MATERIAL}. */
    public static final int CLEAR = 0;

    public static final int SOLID = 1;
    public static final int GLASSY = 2;
    public static final int TINTED = 3;
    public static final int OUTLINE = 4;

    /** Values of {@link #NAV_INDICATOR}. */
    public static final int NONE = 0;

    public static final int CAPSULE = 1;
    public static final int DOT = 2;
    public static final int LINE = 3;
    public static final int GLOW = 4;

    /** Values of {@link #NAV_LABELS}. */
    public static final int ALWAYS = 0;

    public static final int SELECTED = 1;
    public static final int HIDDEN = 2;

    /** Values of {@link #MINI_SHAPE}. */
    public static final int CARD = 0;

    public static final int PILL = 1;
    public static final int DOCK = 2;

    /** Values of {@link #NAV_COLOR}: the colour of the open tab. */
    static final int TEXT_COLOR = 0;

    static final int ACCENT_COLOR = 1;
    static final int HIGHLIGHT_COLOR = 2;
    static final int ON_ACCENT_COLOR = 3;

    /** Values of {@link #SURFACES}. */
    static final int FILLED_SURFACES = 0;

    static final int GLASS_SURFACES = 1;
    static final int OUTLINED_SURFACES = 2;

    /** Values of {@link #MINI_COLOUR}: how the mini player takes the colour of the song's cover. */
    public static final int SONG_OFF = 0;

    public static final int SONG_SOFT = 1;
    public static final int SONG_FULL = 2;
    public static final int SONG_GLOW = 3;

    public static final String[] MATERIALS = {"Classic", "Solid", "Glass", "Tinted", "Outline"};
    public static final String[] FONTS = {
        "Default", "Montserrat", "System", "Serif", "Mono", "Condensed"
    };

    public static final Key[] KEYS = {
        new Key("nav_layout", NAV, "Layout", new String[] {"Docked", "Floating", "Split"}, DOCKED),
        new Key("nav_material", NAV, "Material", MATERIALS, CLEAR),
        new Key(
                "nav_indicator", NAV, "Selected tab",
                new String[] {"None", "Capsule", "Dot", "Line", "Glow"}, NONE),
        new Key("nav_labels", NAV, "Labels", new String[] {"Always", "Selected", "Hidden"}, ALWAYS),
        new Key("nav_height", NAV, "Height", 52, 78, 1, 56, "dp"),
        new Key("nav_margin", NAV, "Side gap", 0, 32, 1, 18, "dp"),
        new Key("nav_lift", NAV, "Float above bottom", 0, 20, 1, 0, "dp"),
        new Key("nav_round", NAV, "Roundness", 0, 1, 0.05f, 1, "%"),
        new Key(
                "nav_color", NAV, "Selected color",
                new String[] {"Text", "Accent", "Highlight", "On accent"}, 0),
        new Key("motion", NAV, "Motion", new String[] {"Smooth", "Liquid", "Instant"}, 1),
        new Key("mini_shape", MINI, "Shape", new String[] {"Card", "Pill", "Docked"}, CARD),
        new Key("mini_material", MINI, "Material", MATERIALS, CLEAR),
        new Key("mini_height", MINI, "Height", 54, 68, 1, 56, "dp"),
        new Key("mini_margin", MINI, "Side gap", 0, 32, 1, 13, "dp"),
        new Key("mini_art", MINI, "Cover glow", 0, 1, 0.05f, 0.3f, "%"),
        // Kept so saved looks keep their key positions; the edge sweep is no longer drawn.
        new Key("mini_sweep", MINI, "Edge sweep", new String[] {"Off", "On"}, 1),
        new Key("glass_blur", GLASS, "Frost", 0, 40, 1, 10, "dp"),
        new Key("glass_refract", GLASS, "Refraction", 0, 1, 0.05f, 0.7f, "%"),
        new Key("glass_disperse", GLASS, "Rainbow edge", 0, 1, 0.05f, 0.35f, "%"),
        new Key("glass_tint", GLASS, "Tint", -1, 1, 0.05f, 0, "±"),
        new Key("glass_frost", GLASS, "Tint strength", 0, 1, 0.05f, 0.2f, "%"),
        new Key("glass_rim", GLASS, "Shine", 0, 1, 0.05f, 0.8f, "%"),
        new Key("glass_shadow", GLASS, "Shadow", 0, 1, 0.05f, 0.5f, "%"),
        new Key("glass_cover", GLASS, "Album color", 0, 1, 0.05f, 0, "%"),
        new Key("corners", SHAPE, "Corner roundness", 0.3f, 2.4f, 0.05f, 1, "x"),
        new Key(
                "surfaces", SHAPE, "Cards and chips",
                new String[] {"Solid", "Glass", "Outline"}, 0),
        // Kept so saved looks keep their key positions; the font is chosen in AppFonts, which reads
        // this value once when a listener who had picked a font here opens the app after an update.
        new Key("font", SHAPE, "Font", FONTS, 0),
        new Key("strip", SHAPE, "Bottom shade", 0, 1, 0.05f, 1, "%"),
        new Key(
                "mini_colour", MINI, "Song colour",
                new String[] {"Off", "Soft", "Full", "Glow"}, SONG_SOFT),
    };

    /** Settings that follow from others and are not shown. */
    public static final Set<String> HIDDEN_KEYS = Set.of("mini_margin");

    /** The names of the looks that come with the app. */
    public static final String[] PRESETS = {
        "Classic", "Bubblegum", "Liquid Glass", "Halo", "Bubble"
    };

    private static final int DEFAULT_PRESET = 1;
    private static final String[] PALETTE_NAMES = {
        "Default", "Bubblegum", "Liquid", "Halo", "Bubblegum"
    };
    private static final String[] PALETTES = {
        "182225 202B2F 2B363A 344044 C8ECFA 829AA5 BEEBFF 405158 FF5364 A6BCC6",
        "17121F 211A2C 2C2339 382D48 FBF4FF C0B0D4 FFB4D9 4A3D5C 9EE6CF D6C8E6",
        "000000 0E0E10 1C1C1E 2C2C2E F5F5F7 A1A1A6 FFFFFF 3A3A3C FF375F B8B8BE",
        "0B0B12 14141E 1E1E2C 282838 F1F0FF A9A6C8 C9B8FF 3A3852 FF8FB1 C6C3E0",
        "17121F 211A2C 2C2339 382D48 FBF4FF C0B0D4 FFB4D9 4A3D5C 9EE6CF D6C8E6",
    };

    private static final String UNNAMED = "Imported look";
    private static final int LONGEST_NAME = 40;

    /** The name of the setting that holds the look in use. */
    private static final String ACTIVE = "active";

    /** Two values that differ by less are the same. */
    private static final float SAME = 1e-3f;

    private Looks() {}

    /** One look: a value for every setting, and a palette when it brings one. */
    public static final class Look {
        public String name;

        /** Ten colours as {@link ThemeStore#palette} reads them, or null. */
        public String palette;

        public String paletteName;

        /** The values, in the order of {@link #KEYS}. */
        public final float[] v = new float[KEYS.length];

        public Look(String name) {
            this.name = name;
            for (int i = 0; i < KEYS.length; i++) {
                v[i] = KEYS[i].fallback;
            }
        }

        public Look copy(String newName) {
            Look copy = new Look(newName);
            System.arraycopy(v, 0, copy.v, 0, v.length);
            copy.palette = palette;
            copy.paletteName = paletteName;
            return copy;
        }

        /** The value of a setting as a whole number, for a {@link #CHOICE}. */
        public int i(int key) {
            return Math.round(v[key]);
        }

        public float f(int key) {
            return v[key];
        }

        public Look set(int key, float value) {
            v[key] = KEYS[key].clamp(value);
            return this;
        }

        /** Whether the other look has the same values and the same palette. */
        public boolean same(Look other) {
            return other != null
                    && sameValues(other, Set.of())
                    && Objects.equals(palette, other.palette);
        }

        /** Whether every value but those of the settings {@code except} is the same. */
        private boolean sameValues(Look other, Set<Integer> except) {
            for (int key = 0; key < v.length; key++) {
                if (Math.abs(v[key] - other.v[key]) > SAME && !except.contains(key)) return false;
            }
            return true;
        }

        /** Whether the bars are the ones the app draws without a look. */
        public boolean classic() {
            // The song colour and the font apply to the classic bars as well, so they do not count
            // here.
            return sameValues(new Look(""), Set.of(FONT, MINI_COLOUR));
        }

        /** Whether a bar is made of glass. */
        public boolean glass() {
            return i(NAV_MATERIAL) == GLASSY || i(MINI_MATERIAL) == GLASSY;
        }
    }

    // ---- The looks that come with the app ----

    /** The look at the place {@code index} of {@link #PRESETS}. */
    public static Look preset(int index) {
        Look look = new Look(PRESETS[index]);
        look.palette = PALETTES[index];
        look.paletteName = PALETTE_NAMES[index];
        switch (PRESETS[index]) {
            case "Bubblegum" -> setBubblegum(look);
            case "Liquid Glass" -> setLiquidGlass(look);
            case "Halo" -> setHalo(look);
            case "Bubble" -> setBubble(look);
            default -> {}
        }
        return look;
    }

    private static void setBubblegum(Look look) {
        look.set(NAV_LAYOUT, SPLIT);
        look.set(NAV_MATERIAL, OUTLINE);
        look.set(NAV_INDICATOR, CAPSULE);
        look.set(NAV_LABELS, SELECTED);
        look.set(NAV_HEIGHT, 68);
        look.set(NAV_MARGIN, 18);
        look.set(NAV_LIFT, 8);
        look.set(NAV_ROUND, 1);
        look.set(NAV_COLOR, 3);
        look.set(MOTION, 0);
        look.set(MINI_SHAPE, CARD);
        look.set(MINI_MATERIAL, OUTLINE);
        look.set(MINI_HEIGHT, 62);
        look.set(MINI_MARGIN, 18);
        look.set(MINI_ART, 0.25f);
        look.set(MINI_SWEEP, 0);
        look.set(GLASS_SHADOW, 0.7f);
        look.set(CORNERS, 2.2f);
        look.set(SURFACES, 0);
        look.set(FONT, 1);
        look.set(STRIP, 0.55f);
    }

    private static void setLiquidGlass(Look look) {
        look.set(NAV_LAYOUT, SPLIT);
        look.set(NAV_MATERIAL, GLASSY);
        look.set(NAV_INDICATOR, CAPSULE);
        look.set(NAV_LABELS, ALWAYS);
        look.set(NAV_HEIGHT, 66);
        look.set(NAV_MARGIN, 16);
        look.set(NAV_LIFT, 6);
        look.set(NAV_ROUND, 1);
        look.set(NAV_COLOR, 2);
        look.set(MOTION, 1);
        look.set(MINI_SHAPE, PILL);
        look.set(MINI_MATERIAL, GLASSY);
        look.set(MINI_HEIGHT, 60);
        look.set(MINI_MARGIN, 16);
        look.set(MINI_ART, 0.2f);
        look.set(MINI_SWEEP, 0);
        look.set(GLASS_BLUR, 10);
        look.set(GLASS_REFRACT, 0.85f);
        look.set(GLASS_DISPERSE, 0.45f);
        look.set(GLASS_TINT, -0.35f);
        look.set(GLASS_FROST, 0.34f);
        look.set(GLASS_RIM, 0.9f);
        look.set(GLASS_SHADOW, 0.55f);
        look.set(GLASS_COVER, 0);
        look.set(CORNERS, 1.35f);
        look.set(SURFACES, 1);
        look.set(FONT, 0);
        look.set(STRIP, 0);
    }

    private static void setHalo(Look look) {
        look.set(NAV_LAYOUT, FLOATING);
        look.set(NAV_MATERIAL, GLASSY);
        look.set(NAV_INDICATOR, GLOW);
        look.set(NAV_LABELS, SELECTED);
        look.set(NAV_HEIGHT, 64);
        look.set(NAV_MARGIN, 20);
        look.set(NAV_LIFT, 8);
        look.set(NAV_ROUND, 1);
        look.set(NAV_COLOR, 0);
        look.set(MOTION, 0);
        look.set(MINI_SHAPE, CARD);
        look.set(MINI_MATERIAL, GLASSY);
        look.set(MINI_HEIGHT, 62);
        look.set(MINI_MARGIN, 20);
        look.set(MINI_ART, 0.6f);
        look.set(MINI_SWEEP, 0);
        look.set(GLASS_BLUR, 26);
        look.set(GLASS_REFRACT, 0.35f);
        look.set(GLASS_DISPERSE, 0.15f);
        look.set(GLASS_TINT, -0.35f);
        look.set(GLASS_FROST, 0.45f);
        look.set(GLASS_RIM, 0.6f);
        look.set(GLASS_SHADOW, 0.8f);
        look.set(GLASS_COVER, 0.6f);
        look.set(CORNERS, 1.6f);
        look.set(SURFACES, 1);
        look.set(FONT, 1);
        look.set(STRIP, 0.35f);
    }

    private static void setBubble(Look look) {
        look.set(NAV_LAYOUT, FLOATING);
        look.set(NAV_MATERIAL, SOLID);
        look.set(NAV_INDICATOR, CAPSULE);
        look.set(NAV_LABELS, SELECTED);
        look.set(NAV_HEIGHT, 70);
        look.set(NAV_MARGIN, 20);
        look.set(NAV_LIFT, 10);
        look.set(NAV_ROUND, 1);
        look.set(NAV_COLOR, 3);
        look.set(MOTION, 1);
        look.set(MINI_SHAPE, CARD);
        look.set(MINI_MATERIAL, TINTED);
        look.set(MINI_HEIGHT, 62);
        look.set(MINI_MARGIN, 20);
        look.set(MINI_ART, 0.25f);
        look.set(MINI_SWEEP, 0);
        look.set(GLASS_SHADOW, 0.7f);
        look.set(CORNERS, 2.2f);
        look.set(SURFACES, 0);
        look.set(FONT, 1);
        look.set(STRIP, 0.55f);
    }

    // ---- Values that go together ----

    /**
     * A copy of {@code in} without values that do not go together: a bar too low for its labels, a
     * marker that cannot be seen, or glass without any tint.
     */
    public static Look sane(Look in) {
        Look look = in.copy(in.name);
        if (look.classic()) return look;
        raise(look, NAV_HEIGHT, lowestNavHeight(look));
        if (look.i(NAV_LAYOUT) == DOCKED) {
            look.set(NAV_LIFT, 0);
            if (look.i(NAV_INDICATOR) == GLOW && look.i(NAV_MATERIAL) == OUTLINE) {
                look.set(NAV_INDICATOR, LINE);
            }
        } else {
            raise(look, NAV_MARGIN, 8);
        }
        if (look.i(NAV_LABELS) == HIDDEN && look.i(NAV_INDICATOR) == NONE) {
            look.set(NAV_INDICATOR, DOT);
        }
        look.set(MINI_MARGIN, miniMargin(look));
        if (look.i(MINI_SHAPE) == PILL) raise(look, MINI_HEIGHT, 58);
        if (look.glass()) raise(look, GLASS_FROST, 0.15f);
        return look;
    }

    private static void raise(Look look, int key, float least) {
        if (look.f(key) < least) look.set(key, least);
    }

    private static float lowestNavHeight(Look look) {
        int labels = look.i(NAV_LABELS);
        if (labels == HIDDEN) return 52;
        if (look.i(NAV_INDICATOR) == CAPSULE) return 66;
        return labels == ALWAYS ? 60 : 58;
    }

    /** The mini player lines up with the bottom bar. */
    private static float miniMargin(Look look) {
        if (look.i(MINI_SHAPE) == DOCK) return 0;
        if (look.i(NAV_LAYOUT) == DOCKED) return 12;
        return Math.max(8, look.f(NAV_MARGIN));
    }

    // ---- Saved looks ----

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_looks", 0);
    }

    /** The look in use. */
    public static Look active(Context c) {
        try {
            String saved = prefs(c).getString(ACTIVE, null);
            if (saved != null) return parse(new JSONObject(saved));
        } catch (Throwable ignored) {
            // A look that cannot be read is replaced by the default one.
        }
        return preset(DEFAULT_PRESET);
    }

    /** Saves the look in use; {@link LookUi#init} shows it. */
    public static boolean save(Context c, Look look) {
        return prefs(c).edit().putString(ACTIVE, json(look).toString()).commit();
    }

    /** The looks that were saved under a name with earlier versions. */
    public static JSONArray saved(Context c) {
        try {
            return new JSONArray(prefs(c).getString("saved", "[]"));
        } catch (Throwable e) {
            return new JSONArray();
        }
    }

    /** The look at the place {@code i} of {@link #saved}, or null. */
    public static Look savedAt(Context c, int i) {
        try {
            return parse(saved(c).getJSONObject(i));
        } catch (Throwable e) {
            return null;
        }
    }

    /** The look as it is saved. */
    public static JSONObject json(Look look) {
        try {
            JSONObject values = new JSONObject();
            for (int i = 0; i < KEYS.length; i++) {
                values.put(KEYS[i].id, (double) look.v[i]);
            }
            JSONObject out = new JSONObject();
            out.put("n", look.name);
            out.put("v", values);
            if (look.palette != null) {
                out.put("p", look.palette);
                out.put("pn", look.paletteName == null ? look.name : look.paletteName);
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The opposite of {@link #json}. Settings that are missing have their first value. */
    public static Look parse(JSONObject saved) {
        String name = saved.optString("n", UNNAMED).trim();
        if (name.isEmpty()) name = UNNAMED;
        if (name.length() > LONGEST_NAME) name = name.substring(0, LONGEST_NAME);
        Look look = new Look(name);
        JSONObject values = saved.optJSONObject("v");
        if (values == null) values = new JSONObject();
        for (int i = 0; i < KEYS.length; i++) {
            if (values.has(KEYS[i].id)) {
                look.set(i, (float) values.optDouble(KEYS[i].id, KEYS[i].fallback));
            }
        }
        if (!values.has(KEYS[MINI_COLOUR].id)) look.v[MINI_COLOUR] = earlierSongColour(look);
        String palette = saved.optString("p", "");
        if (!palette.isEmpty()) {
            look.palette = ThemeStore.encode(ThemeStore.palette(palette));
            look.paletteName = saved.optString("pn", name);
        }
        return look;
    }

    /**
     * The song colour of a look saved before that setting existed: what the ready-made look has
     * when {@code look} is an unchanged one, otherwise what the app drew then, which was the song's
     * colour on the classic mini player and none on the other materials.
     */
    private static float earlierSongColour(Look look) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (!PRESETS[i].equals(look.name)) continue;
            Look preset = preset(i);
            if (preset.sameValues(look, Set.of(MINI_COLOUR, FONT))) return preset.v[MINI_COLOUR];
        }
        return look.i(MINI_MATERIAL) == CLEAR ? SONG_SOFT : SONG_OFF;
    }
}
