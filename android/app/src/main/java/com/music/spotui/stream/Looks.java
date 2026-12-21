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
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Stores and validates application appearance presets. */
public final class Looks {
    public static final int CHOICE = 0, RANGE = 1;
    public static final String NAV = "Tab bar", MINI = "Mini player", GLASS = "Glass", SHAPE = "Shape and type";
    public static final String[] SECTIONS = {NAV, MINI, GLASS, SHAPE};

    /** Defines the range and default for an appearance setting. */
    public static final class Key {
        public final String id, label, hint, section, unit;
        public final int kind;
        public final String[] options;
        public final float min, max, step, fallback;
        Key(String id, String section, String label, String hint, String[] options, float fallback) {
            this.id = id; this.section = section; this.label = label; this.hint = hint; this.options = options; this.kind = CHOICE;
            this.min = 0; this.max = options.length - 1; this.step = 1; this.fallback = fallback; this.unit = "";
        }
        Key(String id, String section, String label, String hint, float min, float max, float step, float fallback, String unit) {
            this.id = id; this.section = section; this.label = label; this.hint = hint; this.options = null; this.kind = RANGE;
            this.min = min; this.max = max; this.step = step; this.fallback = fallback; this.unit = unit;
        }
        public float clamp(float v) {
            if (Float.isNaN(v)) return fallback;
            v = Math.max(min, Math.min(max, v));
            if (step > 0) v = min + Math.round((v - min) / step) * step;
            if (kind == CHOICE) v = Math.round(v);
            return Math.round(v * 1000f) / 1000f;
        }
        public String format(float v) {
            if (kind == CHOICE) return options[Math.max(0, Math.min(options.length - 1, Math.round(v)))];
            if (unit.equals("%")) return Math.round(v * 100) + "%";
            if (unit.equals("x")) return String.format(Locale.ROOT, "%.2fx", v);
            if (unit.equals("±")) return v == 0 ? "Neutral" : (v < 0 ? "Dark " : "Light ") + Math.round(Math.abs(v) * 100) + "%";
            return Math.round(v) + " " + unit;
        }
    }

    public static final int NAV_LAYOUT = 0, NAV_MATERIAL = 1, NAV_INDICATOR = 2, NAV_LABELS = 3, NAV_HEIGHT = 4, NAV_MARGIN = 5, NAV_LIFT = 6, NAV_ROUND = 7,
        NAV_COLOR = 8, MOTION = 9, MINI_SHAPE = 10, MINI_MATERIAL = 11, MINI_HEIGHT = 12, MINI_MARGIN = 13, MINI_ART = 14, MINI_SWEEP = 15,
        GLASS_BLUR = 16, GLASS_REFRACT = 17, GLASS_DISPERSE = 18, GLASS_TINT = 19, GLASS_FROST = 20, GLASS_RIM = 21, GLASS_SHADOW = 22, GLASS_COVER = 23,
        CORNERS = 24, SURFACES = 25, FONT = 26, STRIP = 27;

    public static final int DOCKED = 0, FLOATING = 1, SPLIT = 2;
    public static final int CLEAR = 0, SOLID = 1, GLASSY = 2, TINTED = 3, OUTLINE = 4;
    public static final int NONE = 0, CAPSULE = 1, DOT = 2, LINE = 3, GLOW = 4;
    public static final int ALWAYS = 0, SELECTED = 1, HIDDEN = 2;
    public static final int CARD = 0, PILL = 1, DOCK = 2;
    public static final String[] MATERIALS = {"Classic", "Solid", "Glass", "Tinted", "Outline"};
    public static final String[] FONTS = {"Default", "Montserrat", "System", "Serif", "Mono", "Condensed"};

    public static final Key[] KEYS = {
        new Key("nav_layout", NAV, "Layout", "Docked runs edge to edge. Floating hovers above the content. Split gives the last tab its own bubble.", new String[]{"Docked", "Floating", "Split"}, DOCKED),
        new Key("nav_material", NAV, "Material", "What the bar is made of. Glass bends and blurs whatever scrolls under it.", MATERIALS, CLEAR),
        new Key("nav_indicator", NAV, "Selected tab", "How the current tab is marked.", new String[]{"None", "Capsule", "Dot", "Line", "Glow"}, NONE),
        new Key("nav_labels", NAV, "Labels", "Show tab names always, only on the current tab, or never.", new String[]{"Always", "Selected", "Hidden"}, ALWAYS),
        new Key("nav_height", NAV, "Height", "Raised automatically when labels or the capsule need more room.", 52, 78, 1, 56, "dp"),
        new Key("nav_margin", NAV, "Side gap", "The mini player lines up with this gap.", 0, 32, 1, 18, "dp"),
        new Key("nav_lift", NAV, "Float above bottom", "", 0, 20, 1, 0, "dp"),
        new Key("nav_round", NAV, "Roundness", "", 0, 1, 0.05f, 1, "%"),
        new Key("nav_color", NAV, "Selected color", "Color for the current tab icon and name.", new String[]{"Text", "Accent", "Highlight", "On accent"}, 0),
        new Key("motion", NAV, "Motion", "Liquid stretches the marker like a drop of water when you switch tabs.", new String[]{"Smooth", "Liquid", "Instant"}, 1),
        new Key("mini_shape", MINI, "Shape", "", new String[]{"Card", "Pill", "Docked"}, CARD),
        new Key("mini_material", MINI, "Material", "", MATERIALS, CLEAR),
        new Key("mini_height", MINI, "Height", "", 54, 68, 1, 56, "dp"),
        new Key("mini_margin", MINI, "Side gap", "", 0, 32, 1, 13, "dp"),
        new Key("mini_art", MINI, "Cover glow", "How strongly the blurred cover art shines through.", 0, 1, 0.05f, 0.3f, "%"),
        // Kept so saved looks keep their key positions; the edge sweep is no longer drawn.
        new Key("mini_sweep", MINI, "Edge sweep", "The animated light that runs around the edge while music plays.", new String[]{"Off", "On"}, 1),
        new Key("glass_blur", GLASS, "Frost", "How much the content under the glass is blurred.", 0, 40, 1, 10, "dp"),
        new Key("glass_refract", GLASS, "Refraction", "How strongly the edges bend light, like a real lens.", 0, 1, 0.05f, 0.7f, "%"),
        new Key("glass_disperse", GLASS, "Rainbow edge", "Splits colors at the rim, the way thick glass does.", 0, 1, 0.05f, 0.35f, "%"),
        new Key("glass_tint", GLASS, "Tint", "", -1, 1, 0.05f, 0, "±"),
        new Key("glass_frost", GLASS, "Tint strength", "", 0, 1, 0.05f, 0.2f, "%"),
        new Key("glass_rim", GLASS, "Shine", "Specular highlight along the rim.", 0, 1, 0.05f, 0.8f, "%"),
        new Key("glass_shadow", GLASS, "Shadow", "", 0, 1, 0.05f, 0.5f, "%"),
        new Key("glass_cover", GLASS, "Album color", "Tints glass with the colors of the song that is playing.", 0, 1, 0.05f, 0, "%"),
        new Key("corners", SHAPE, "Corner roundness", "Scales the corners of cards, tiles, buttons and covers across the app.", 0.3f, 2.4f, 0.05f, 1, "x"),
        new Key("surfaces", SHAPE, "Cards and chips", "Solid fills, see-through glass, or thin outlines.", new String[]{"Solid", "Glass", "Outline"}, 0),
        new Key("font", SHAPE, "Font", "The font used for text across the app.", FONTS, 0),
        new Key("strip", SHAPE, "Bottom shade", "The dark fade behind the tab bar.", 0, 1, 0.05f, 1, "%"),
    };

    /** Stores the settings and palette for an appearance preset. */
    public static final class Look {
        public String name, palette, paletteName;
        public final float[] v = new float[KEYS.length];
        public Look(String name) { this.name = name; for (int i = 0; i < KEYS.length; i++) v[i] = KEYS[i].fallback; }
        public Look copy(String newName) { Look l = new Look(newName); System.arraycopy(v, 0, l.v, 0, v.length); l.palette = palette; l.paletteName = paletteName; return l; }
        public int i(int key) { return Math.round(v[key]); }
        public float f(int key) { return v[key]; }
        public Look set(int key, float value) { v[key] = KEYS[key].clamp(value); return this; }
        public boolean same(Look o) {
            if (o == null) return false;
            for (int k = 0; k < v.length; k++) if (Math.abs(v[k] - o.v[k]) > 1e-3f) return false;
            return eq(palette, o.palette);
        }
        public boolean classic() {
            Look c = new Look("");
            for (int k = 0; k < v.length; k++) if (Math.abs(v[k] - c.v[k]) > 1e-3f) return false;
            return true;
        }
        public boolean glass() { return i(NAV_MATERIAL) == GLASSY || i(MINI_MATERIAL) == GLASSY; }
    }

    static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    public static final String[] PRESETS = {"Classic", "Bubblegum", "Liquid Glass", "Halo", "Bubble"};
    static final int DEFAULT_PRESET = 1;
    public static final String[] BLURBS = {
        "The Spotishit you know. Clean bar, glowing mini player.",
        "Soft pastel outlines with a separate search bubble. Big round corners and a calm, rosy glow.",
        "Floating glass that bends the music behind it. A separate search bubble, shining rims and a tab marker that moves like liquid.",
        "Frosted glass lit by the colors of the song that is playing. Soft glow, rounded everything.",
        "Big, soft and playful. A chunky floating bar with a bright capsule and pastel colors.",
    };
    public static final String[] PALETTE_NAMES = {"Default", "Bubblegum", "Liquid", "Halo", "Bubblegum"};
    public static final String[] PALETTES = {
        "182225 202B2F 2B363A 344044 C8ECFA 829AA5 BEEBFF 405158 FF5364 A6BCC6",
        "17121F 211A2C 2C2339 382D48 FBF4FF C0B0D4 FFB4D9 4A3D5C 9EE6CF D6C8E6",
        "000000 0E0E10 1C1C1E 2C2C2E F5F5F7 A1A1A6 FFFFFF 3A3A3C FF375F B8B8BE",
        "0B0B12 14141E 1E1E2C 282838 F1F0FF A9A6C8 C9B8FF 3A3852 FF8FB1 C6C3E0",
        "17121F 211A2C 2C2339 382D48 FBF4FF C0B0D4 FFB4D9 4A3D5C 9EE6CF D6C8E6",
    };

    public static Look preset(int index) {
        Look l = new Look(PRESETS[index]);
        l.palette = PALETTES[index]; l.paletteName = PALETTE_NAMES[index];
        switch (PRESETS[index]) {
            case "Bubblegum":
                l.set(NAV_LAYOUT, SPLIT).set(NAV_MATERIAL, OUTLINE).set(NAV_INDICATOR, CAPSULE).set(NAV_LABELS, SELECTED).set(NAV_HEIGHT, 68).set(NAV_MARGIN, 18).set(NAV_LIFT, 8).set(NAV_ROUND, 1).set(NAV_COLOR, 3).set(MOTION, 0)
                    .set(MINI_SHAPE, CARD).set(MINI_MATERIAL, OUTLINE).set(MINI_HEIGHT, 62).set(MINI_MARGIN, 18).set(MINI_ART, 0.25f).set(MINI_SWEEP, 0)
                    .set(GLASS_SHADOW, 0.7f).set(CORNERS, 2.2f).set(SURFACES, 0).set(FONT, 1).set(STRIP, 0.55f);
                break;
            case "Liquid Glass":
                l.set(NAV_LAYOUT, SPLIT).set(NAV_MATERIAL, GLASSY).set(NAV_INDICATOR, CAPSULE).set(NAV_LABELS, ALWAYS).set(NAV_HEIGHT, 66).set(NAV_MARGIN, 16).set(NAV_LIFT, 6).set(NAV_ROUND, 1).set(NAV_COLOR, 2).set(MOTION, 1)
                    .set(MINI_SHAPE, PILL).set(MINI_MATERIAL, GLASSY).set(MINI_HEIGHT, 60).set(MINI_MARGIN, 16).set(MINI_ART, 0.2f).set(MINI_SWEEP, 0)
                    .set(GLASS_BLUR, 10).set(GLASS_REFRACT, 0.85f).set(GLASS_DISPERSE, 0.45f).set(GLASS_TINT, -0.35f).set(GLASS_FROST, 0.34f).set(GLASS_RIM, 0.9f).set(GLASS_SHADOW, 0.55f).set(GLASS_COVER, 0)
                    .set(CORNERS, 1.35f).set(SURFACES, 1).set(FONT, 0).set(STRIP, 0);
                break;
            case "Halo":
                l.set(NAV_LAYOUT, FLOATING).set(NAV_MATERIAL, GLASSY).set(NAV_INDICATOR, GLOW).set(NAV_LABELS, SELECTED).set(NAV_HEIGHT, 64).set(NAV_MARGIN, 20).set(NAV_LIFT, 8).set(NAV_ROUND, 1).set(NAV_COLOR, 0).set(MOTION, 0)
                    .set(MINI_SHAPE, CARD).set(MINI_MATERIAL, GLASSY).set(MINI_HEIGHT, 62).set(MINI_MARGIN, 20).set(MINI_ART, 0.6f).set(MINI_SWEEP, 0)
                    .set(GLASS_BLUR, 26).set(GLASS_REFRACT, 0.35f).set(GLASS_DISPERSE, 0.15f).set(GLASS_TINT, -0.35f).set(GLASS_FROST, 0.45f).set(GLASS_RIM, 0.6f).set(GLASS_SHADOW, 0.8f).set(GLASS_COVER, 0.6f)
                    .set(CORNERS, 1.6f).set(SURFACES, 1).set(FONT, 1).set(STRIP, 0.35f);
                break;
            case "Bubble":
                l.set(NAV_LAYOUT, FLOATING).set(NAV_MATERIAL, SOLID).set(NAV_INDICATOR, CAPSULE).set(NAV_LABELS, SELECTED).set(NAV_HEIGHT, 70).set(NAV_MARGIN, 20).set(NAV_LIFT, 10).set(NAV_ROUND, 1).set(NAV_COLOR, 3).set(MOTION, 1)
                    .set(MINI_SHAPE, CARD).set(MINI_MATERIAL, TINTED).set(MINI_HEIGHT, 62).set(MINI_MARGIN, 20).set(MINI_ART, 0.25f).set(MINI_SWEEP, 0)
                    .set(GLASS_SHADOW, 0.7f).set(CORNERS, 2.2f).set(SURFACES, 0).set(FONT, 1).set(STRIP, 0.55f);
                break;
            default:
                break;
        }
        return l;
    }

    public static float miniMargin(Look l) {
        if (l.i(MINI_SHAPE) == DOCK) return 0;
        if (l.i(NAV_LAYOUT) == DOCKED) return 12;
        return Math.max(8, l.f(NAV_MARGIN));
    }

    public static float navFloor(Look l) {
        int labels = l.i(NAV_LABELS), indicator = l.i(NAV_INDICATOR);
        if (labels == HIDDEN) return 52;
        if (indicator == CAPSULE) return 66;
        return labels == ALWAYS ? 60 : 58;
    }

    public static Look sane(Look in) {
        Look l = in.copy(in.name);
        if (l.classic()) return l;
        if (l.f(NAV_HEIGHT) < navFloor(l)) l.set(NAV_HEIGHT, navFloor(l));
        if (l.i(NAV_LAYOUT) == DOCKED) { l.set(NAV_LIFT, 0); if (l.i(NAV_INDICATOR) == GLOW && l.i(NAV_MATERIAL) == OUTLINE) l.set(NAV_INDICATOR, LINE); }
        else if (l.f(NAV_MARGIN) < 8) l.set(NAV_MARGIN, 8);
        if (l.i(NAV_LABELS) == HIDDEN && l.i(NAV_INDICATOR) == NONE) l.set(NAV_INDICATOR, DOT);
        l.set(MINI_MARGIN, miniMargin(l));
        if (l.i(MINI_SHAPE) == PILL && l.f(MINI_HEIGHT) < 58) l.set(MINI_HEIGHT, 58);
        if (l.glass() && l.f(GLASS_FROST) < 0.15f) l.set(GLASS_FROST, 0.15f);
        return l;
    }

    public static final java.util.Set<String> ADVANCED = new java.util.HashSet<>(java.util.Arrays.asList(
        "nav_lift", "nav_round", "motion", "nav_color", "glass_disperse", "glass_tint", "glass_shadow", "glass_cover", "strip"));
    public static final java.util.Set<String> HIDDEN_KEYS = new java.util.HashSet<>(java.util.Arrays.asList("mini_margin"));

    public static int presetIndex(Look l) {
        for (int i = 0; i < PRESETS.length; i++) { Look p = preset(i); if (l.name != null && l.name.equals(p.name)) { for (int k = 0; k < KEYS.length; k++) if (Math.abs(p.v[k] - l.v[k]) > 1e-3f) return -1; return i; } }
        return -1;
    }

    public static int key(String id) { for (int i = 0; i < KEYS.length; i++) if (KEYS[i].id.equals(id)) return i; return -1; }

    public static JSONObject json(Look l) {
        try {
            JSONObject o = new JSONObject(); o.put("n", l.name);
            JSONObject v = new JSONObject();
            for (int i = 0; i < KEYS.length; i++) v.put(KEYS[i].id, (double) l.v[i]);
            o.put("v", v);
            if (l.palette != null) { o.put("p", l.palette); o.put("pn", l.paletteName == null ? l.name : l.paletteName); }
            return o;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static Look parse(JSONObject o) {
        String name = o.optString("n", "Imported look").trim();
        if (name.isEmpty()) name = "Imported look";
        if (name.length() > 40) name = name.substring(0, 40);
        Look l = new Look(name);
        JSONObject v = o.optJSONObject("v");
        if (v != null) for (int i = 0; i < KEYS.length; i++) if (v.has(KEYS[i].id)) l.v[i] = KEYS[i].clamp((float) v.optDouble(KEYS[i].id, KEYS[i].fallback));
        String p = o.optString("p", "");
        if (!p.isEmpty()) { ThemeStore.palette(p); l.palette = ThemeStore.encode(ThemeStore.palette(p)); l.paletteName = o.optString("pn", name); }
        return l;
    }

    public static final String CODE = "SPOTISHIT-LOOK1:";

    public static String share(Look l) {
        byte[] raw = json(l).toString().getBytes(StandardCharsets.UTF_8);
        return CODE + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public static Look shared(String text) {
        if (text == null) throw new IllegalArgumentException("Paste a look code");
        int at = text.indexOf(CODE);
        if (at < 0) throw new IllegalArgumentException("That is not a Spotishit look code");
        String rest = text.substring(at + CODE.length()).trim();
        int end = 0; while (end < rest.length() && (Character.isLetterOrDigit(rest.charAt(end)) || rest.charAt(end) == '-' || rest.charAt(end) == '_')) end++;
        try {
            byte[] raw = java.util.Base64.getUrlDecoder().decode(rest.substring(0, end));
            return parse(new JSONObject(new String(raw, StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException e) { throw new IllegalArgumentException("That look code is damaged"); }
        catch (Exception e) { throw new IllegalArgumentException("That look code is damaged"); }
    }

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_looks", 0); }

    public static Look active(Context c) {
        try { String s = prefs(c).getString("active", null); if (s != null) return parse(new JSONObject(s)); } catch (Throwable ignored) { }
        return preset(DEFAULT_PRESET);
    }

    public static boolean save(Context c, Look l) { return prefs(c).edit().putString("active", json(l).toString()).commit(); }

    public static JSONArray saved(Context c) { try { return new JSONArray(prefs(c).getString("saved", "[]")); } catch (Throwable e) { return new JSONArray(); } }

    public static Look savedAt(Context c, int i) { try { return parse(saved(c).getJSONObject(i)); } catch (Throwable e) { return null; } }

    public static int keep(Context c, Look l) {
        JSONArray all = saved(c); int at = -1;
        for (int i = 0; i < all.length(); i++) if (l.name.equalsIgnoreCase(all.optJSONObject(i) == null ? "" : all.optJSONObject(i).optString("n"))) at = i;
        try { if (at < 0) { all.put(json(l)); at = all.length() - 1; } else all.put(at, json(l)); } catch (Exception e) { return -1; }
        prefs(c).edit().putString("saved", all.toString()).commit();
        return at;
    }

    public static void forget(Context c, int i) { JSONArray all = saved(c); if (i >= 0 && i < all.length()) { all.remove(i); prefs(c).edit().putString("saved", all.toString()).commit(); } }

    public static String unique(Context c, String base) {
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (String p : PRESETS) used.add(p.toLowerCase(Locale.ROOT));
        JSONArray all = saved(c);
        for (int i = 0; i < all.length(); i++) { JSONObject o = all.optJSONObject(i); if (o != null) used.add(o.optString("n").toLowerCase(Locale.ROOT)); }
        String name = base; int n = 2;
        while (used.contains(name.toLowerCase(Locale.ROOT))) name = base + " " + n++;
        return name;
    }
}
