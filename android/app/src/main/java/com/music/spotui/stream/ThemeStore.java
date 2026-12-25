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
import com.music.spotui.power.PowerMode;
import com.music.spotui.vibes.ColourMatch;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The colours of the app: the palettes it comes with, the one in use, and the calculations that
 * make and check a palette. A palette is ten colours in the order of {@link #ROLES}.
 *
 * <p>The app's own code names the ten colours of {@link #DEFAULT}; {@link #map} replaces each of
 * them with the colour of the same role in the palette in use.
 */
public final class ThemeStore {
    public static final String[] ROLES = {
        "Background",
        "Surface",
        "Raised surface",
        "Soft surface",
        "Primary text",
        "Secondary text",
        "Accent",
        "Outline",
        "Highlight",
        "Muted text"
    };

    // The places of the roles in a palette.
    private static final int BACKGROUND = 0;
    private static final int SURFACE = 1;
    private static final int RAISED = 2;
    private static final int SOFT = 3;
    private static final int TEXT = 4;
    private static final int SECOND_TEXT = 5;
    private static final int ACCENT = 6;
    private static final int OUTLINE = 7;
    private static final int HIGHLIGHT = 8;
    private static final int MUTED_TEXT = 9;

    /** Name of the black and green palette, which the Customize editor offers first. */
    public static final String OG_SPOTIFY = "OG Spotify";

    /** The palette a new install starts with: Midnight Iris. */
    public static final String DEFAULT_NAME = "Midnight Iris";

    public static final String DEFAULT_PALETTE =
            "10101C 191928 25253B 303048 F2EEFF B2ACCC BBA5FF 49435F F397CB C7C0DD";

    /** The name the teal palette was saved under before it was renamed. */
    private static final String OLD_TEAL_NAME = "Default";

    /** The colours that the app's code names, which are also the palette called Teal. */
    public static final int[] DEFAULT = {
        0xff182225,
        0xff202b2f,
        0xff2b363a,
        0xff344044,
        0xffc8ecfa,
        0xff829aa5,
        0xffbeebff,
        0xff405158,
        0xffff5364,
        0xffa6bcc6
    };

    /** The names of the palettes that come with the app, in the order of {@link #PALETTES}. */
    public static final String[] NAMES = {
        "Teal",
        "Midnight Iris",
        "Forest Glass",
        "Warm Vinyl",
        "Pure Black",
        "Deep Ocean",
        "Rose Noir",
        "Neon Arcade",
        "Ember",
        "Aurora",
        "Graphite",
        "Cherry Cola",
        "Matcha",
        "Candy Cane",
        "Frostbite",
        "Synthwave",
        "Pumpkin Night",
        "Valentine",
        "Sakura",
        "Galaxy",
        "Lo-fi Café",
        "Champagne",
        "Sunset",
        "Lavender",
        "Catppuccin",
        "Dracula",
        "Nord",
        OG_SPOTIFY
    };

    public static final String[] PALETTES = {
        "182225 202B2F 2B363A 344044 C8ECFA 829AA5 BEEBFF 405158 FF5364 A6BCC6",
        "10101C 191928 25253B 303048 F2EEFF B2ACCC BBA5FF 49435F F397CB C7C0DD",
        "0C1815 14251F 20362C 2A4438 E7F5EB 9EBDAA 87DBAD 3E5C4B EABF85 B6CFC0",
        "1C1513 291F1B 382B24 48362C FBEBDD C7AA94 EDB781 68503E E99785 D7BDAB",
        "000000 0E0E10 18181B 222226 F4F4F5 A1A1AA FFFFFF 2E2E33 FF4D6A B8B8C0",
        "0A1424 102038 182C4A 213858 E4F0FF 8FA8C8 6CB8FF 2C4466 FF7A90 B0C4DE",
        "1A1216 251A20 33232B 402C36 FBE9F0 C4A0B0 FF8FB8 5A3D4A FFC36B DDB8C7",
        "0D0B1A 16132A 211C3D 2B2550 F0EDFF 9E97C8 3DF5D0 3B3466 FF3D9A C2BCE6",
        "1A0F0A 26170F 362116 452B1C FFEDE2 CCA08A FF8A4C 63402C FFD25C E0BBA6",
        "0B1518 112126 192F35 213C44 E3FAF6 8FBAB4 7BF1C8 2F5058 C79BFF B3D6D1",
        "161616 1F1F1F 2A2A2A 343434 EDEDED 9A9A9A D6D6D6 444444 FF6B6B BDBDBD",
        "1C0D10 2A1418 3A1D23 4A262E FFE8EC D19AA5 FF5C7A 66323D FFB547 E4B5BE",
        "141A10 1D2618 283421 33422B EEF5E4 A9BB98 B8E07A 495C3C F2A66B C6D4B8",
        // Seasonal colours.
        "0F1A14 16241C 1F3127 283D31 F4FFF6 A7C2B0 FF5A6E 3A5444 FFD166 BCD3C3",
        "0B1622 112033 1A2C42 233852 EAF6FF 94B4CF 9FE3FF 2C4560 C5B4FF B4CCE0",
        "120A1F 1C1030 281744 331D57 FDF0FF B79BD6 FF4FD8 432A6B 2DE2E6 D3BFEA",
        "140D18 1E1424 2A1C33 352441 FFF1E6 C2A8C9 FF8A1E 4A3358 9BFF5C D6C1DB",
        "1C0D14 2A1420 381B2B 462336 FFE9F1 D59AB2 FF6B9D 5E2F45 FF3D6E E7B9CB",
        "1A1418 261D23 33272F 40313B FFF0F5 CFAFBE FFB7D0 554350 9ED9B5 E2C6D3",
        "07071A 0F0F28 181839 22224A EEF0FF 9DA1D6 8C7CFF 2E2E5E 5CE1FF BFC2EA",
        "1B1714 26201C 322A25 3E352E F5EBDD B8A794 E0B58A 54483E 8FC7B5 D2C3B0",
        "0E0D0A 191712 24211A 2F2B22 FFF8E7 C9BB97 F2C14E 4A4334 FF5D73 DED2B4",
        "1C0F14 2A161D 3A1F28 482833 FFEDE5 D6A39A FF9A5A 603642 FF5D8F E8BFB5",
        "15121F 1F1A2D 2A243C 352E4B F3EEFF B3A8D1 C3A6FF 4A4166 7EE0C3 D0C7E8",
        // Palettes after popular editor colour schemes: Catppuccin Mocha, Dracula and Nord.
        "181825 1E1E2E 313244 45475A CDD6F4 A6ADC8 CBA6F7 585B70 F38BA8 9399B2",
        "21222C 282A36 343746 44475A F8F8F2 B6B9D3 BD93F9 4A4D63 FF79C6 8C95C2",
        "2E3440 3B4252 434C5E 4C566A ECEFF4 C2CAD8 88C0D0 566178 BF616A 9AA5B8",
        // Black and green, in the colours of the classic Spotify client: near-black pages, white
        // and grey text and a green accent.
        "121212 181818 282828 333333 FFFFFF B3B3B3 1DB954 3E3E3E 1ED760 A7A7A7"
    };

    /** Type tag written into theme files. */
    public static final String FILE_FORMAT = "spotishit-theme";

    private static final String IMPORTED = "Imported theme";
    private static final int LONGEST_NAME = 40;
    private static final int BLACK = 0xff000000;

    /** The contrast below which something can hardly be told from what is behind it. */
    private static final double LEAST_CONTRAST = 3;

    // The names of the settings.
    private static final String NAME_KEY = "name";
    private static final String PALETTE_KEY = "palette";
    private static final String AMOLED_KEY = "amoled";
    private static final String SAVED_KEY = "saved";

    /** The palette in use. It is replaced as a whole and never changed, as every thread reads it. */
    private static volatile int[] active = DEFAULT.clone();

    /** Whether the saved palette is {@link #DEFAULT} and no extension changes it. */
    private static volatile boolean plain;

    // Colours that an extension sets, or null.
    private static Integer extensionBackground;
    private static Integer extensionSurface;
    private static Integer extensionAccent;

    private ThemeStore() {}

    // ---- The palette in use ----

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_themes", 0);
    }

    /** Reads the saved palette and draws the app again when its colours changed. */
    public static void init(Context c) {
        int[] before = active;
        read(c);
        if (!Arrays.equals(before, active)) Restyle.changed();
    }

    private static void read(Context c) {
        int[] colors;
        try {
            colors = palette(prefs(c).getString(PALETTE_KEY, DEFAULT_PALETTE));
        } catch (Exception e) {
            colors = DEFAULT.clone();
        }
        plain = Arrays.equals(colors, DEFAULT) && !hasExtensionColors();
        if (extensionBackground != null) {
            colors = turns(colors, extensionBackground)
                    ? turned(colors, extensionBackground)
                    : withBackground(colors, extensionBackground);
        }
        // Cards on which the text could not be read keep their own colour.
        if (extensionSurface != null
                && contrast(colors[TEXT], extensionSurface) >= LEAST_CONTRAST) {
            colors[SURFACE] = extensionSurface;
            colors[RAISED] = shade(extensionSurface, 1);
            colors[SOFT] = shade(extensionSurface, 2);
            colors[OUTLINE] = shade(extensionSurface, 3);
        }
        if (extensionAccent != null) {
            colors[ACCENT] = extensionAccent;
        }
        active = c != null && (amoled(c) || PowerMode.extreme(c)) ? black(colors) : colors;
    }

    private static boolean hasExtensionColors() {
        return extensionBackground != null || extensionSurface != null || extensionAccent != null;
    }

    /** Shows an extension's colours in place of the listener's; null leaves a colour as it is. */
    public static void setExtensionOverlay(
            Context c, Integer background, Integer surface, Integer accent) {
        extensionBackground = background;
        extensionSurface = surface;
        extensionAccent = accent;
        if (c != null) init(c);
    }

    public static void clearExtensionOverlay(Context c) {
        if (hasExtensionColors()) setExtensionOverlay(c, null, null, null);
    }

    /** Whether the background is black, for screens that switch black pixels off. */
    public static boolean amoled(Context c) {
        return prefs(c).getBoolean(AMOLED_KEY, false);
    }

    public static void amoled(Context c, boolean on) {
        prefs(c).edit().putBoolean(AMOLED_KEY, on).commit();
        init(c);
    }

    /** The palette in use; Midnight Iris until the listener picks another. */
    public static String current(Context c) {
        return prefs(c).getString(PALETTE_KEY, DEFAULT_PALETTE);
    }

    /**
     * The name of the palette in use. The teal palette, once called Default, is reported as Teal.
     */
    public static String currentName(Context c) {
        SharedPreferences prefs = prefs(c);
        String unnamed = prefs.contains(PALETTE_KEY) ? NAMES[0] : DEFAULT_NAME;
        String name = prefs.getString(NAME_KEY, unnamed);
        return OLD_TEAL_NAME.equals(name) ? NAMES[0] : name;
    }

    /** Saves [palette] under [name] and shows it. */
    public static boolean apply(Context c, String name, String palette) {
        boolean saved = prefs(c)
                .edit()
                .putString(NAME_KEY, name)
                .putString(PALETTE_KEY, palette)
                .commit();
        init(c);
        return saved;
    }

    /**
     * Colours shown in place of the saved ones while the listener is still choosing, or null. They
     * are not stored; the next {@link #init} or a null puts the saved colours back.
     */
    public static void draft(Context c, int[] colors) {
        if (colors == null) {
            init(c);
            return;
        }
        if (Arrays.equals(active, colors)) return;
        active = colors.clone();
        plain = false;
        Restyle.changed();
    }

    /** The colour in the palette in use for [color], a colour of {@link #DEFAULT}. */
    public static int map(int color) {
        Restyle.read();
        for (int i = 0; i < DEFAULT.length; i++) {
            if (color == DEFAULT[i]) return active[i];
        }
        return color;
    }

    /** {@link #map} for a colour as Compose packs it: the colour stands in the upper half. */
    public static long packed(long color) {
        return pack(map((int) (color >>> 32))) | (color & 0xffffffffL);
    }

    /** White and grey text on a card, packed as for Compose, in the colours of the palette. */
    public static long cardText(long color) {
        Restyle.read();
        if (plain || Arrays.equals(active, DEFAULT)) return color;
        return switch ((int) (color >>> 32)) {
            case 0xffffffff -> pack(active[TEXT]);
            case 0xffb3b3b3 -> pack(active[SECOND_TEXT]);
            default -> color;
        };
    }

    private static long pack(int color) {
        return ((long) color & 0xffffffffL) << 32;
    }

    // ---- Palettes ----

    /** The palettes that were saved before they moved to the Customize editor. */
    public static JSONArray saved(Context c) {
        try {
            return new JSONArray(prefs(c).getString(SAVED_KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** The palette of the preset called [name], or null when there is no such preset. */
    public static String paletteNamed(String name) {
        if (OLD_TEAL_NAME.equals(name)) name = NAMES[0];
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equals(name)) return PALETTES[i];
        }
        return null;
    }

    /** The colour written as six hex digits, with or without a "#" in front. */
    public static int parse(String text) {
        String digits = text.trim();
        if (digits.startsWith("#")) digits = digits.substring(1);
        if (!digits.matches("[a-fA-F0-9]{6}")) {
            throw new IllegalArgumentException("Use six hex digits, like #BBA5FF");
        }
        return 0xff000000 | Integer.parseInt(digits, 16);
    }

    /** The palette written as ten colours with spaces between them. */
    public static int[] palette(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != DEFAULT.length) {
            throw new IllegalArgumentException("Incomplete palette");
        }
        int[] colors = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            colors[i] = parse(parts[i]);
        }
        return colors;
    }

    /** The opposite of {@link #palette}. */
    public static String encode(int[] colors) {
        return join(colors, "%06X");
    }

    private static String join(int[] colors, String format) {
        StringBuilder out = new StringBuilder();
        for (int color : colors) {
            if (out.length() > 0) out.append(' ');
            out.append(hex(color, format));
        }
        return out.toString();
    }

    private static String hex(int color, String format) {
        return String.format(Locale.ROOT, format, color & 0xffffff);
    }

    /**
     * Whether the text of [palette] stood darker than its background and stands lighter than
     * [background], or the other way round, or can hardly be seen on it.
     */
    private static boolean turns(int[] palette, int background) {
        double text = luminance(palette[TEXT]);
        boolean darkText = text < luminance(palette[BACKGROUND]);
        return darkText != text < luminance(background)
                || contrast(palette[TEXT], background) < LEAST_CONTRAST;
    }

    /** The palette on [background], with cards and texts that go with it. */
    private static int[] turned(int[] palette, int background) {
        int[] out = ColourMatch.INSTANCE.background(palette, background);
        out[HIGHLIGHT] = readable(out[HIGHLIGHT], background, LEAST_CONTRAST);
        return out;
    }

    private static int[] withBackground(int[] palette, int background) {
        int[] out = palette.clone();
        out[BACKGROUND] = background;
        return out;
    }

    /**
     * The palette with a black background and darker surfaces. The dark text of a light palette
     * turns light.
     */
    public static int[] black(int[] palette) {
        if (turns(palette, BLACK)) return turned(palette, BLACK);
        int[] out = withBackground(palette, BLACK);
        out[SURFACE] = dim(palette[SURFACE], 0.45f);
        out[RAISED] = dim(palette[RAISED], 0.6f);
        out[SOFT] = dim(palette[SOFT], 0.7f);
        return out;
    }

    private static int dim(int color, float keep) {
        int red = Math.round(red(color) * keep);
        int green = Math.round(green(color) * keep);
        int blue = Math.round(blue(color) * keep);
        return rgb(red, green, blue);
    }

    /**
     * A palette around one colour.
     *
     * @param depth how light the background is, from 0 to 1
     * @param tint how much of the colour the surfaces take on, from 0 to 1
     * @param contrast how far the surfaces and texts stand out, from 0 to 1
     * @param highlight the highlight colour, or 0 for one that goes with [seed]
     */
    public static int[] generate(int seed, float depth, float tint, float contrast, int highlight) {
        float[] seedParts = hsv(seed);
        float hue = seedParts[0];
        float saturation = seedParts[1];
        // A grey seed gives a grey palette.
        float chroma = saturation < 0.04f ? 0 : Math.min(1, saturation * 2.5f + 0.1f);
        float ground = tint * 0.6f * chroma;
        float dark = 0.015f + depth * 0.21f;
        float step = 0.04f + contrast * 0.025f;
        int[] out = new int[DEFAULT.length];
        out[BACKGROUND] = color(hue, ground, dark);
        out[SURFACE] = color(hue, ground * 0.95f, dark + step);
        out[RAISED] = color(hue, ground * 0.9f, dark + step * 2);
        out[SOFT] = color(hue, ground * 0.85f, dark + step * 3);
        out[TEXT] = color(hue, (0.03f + 0.10f * tint) * chroma, 0.9f + 0.1f * contrast);
        out[SECOND_TEXT] = color(hue, (0.08f + 0.16f * tint) * chroma, 0.5f + 0.22f * contrast);
        out[ACCENT] = color(
                hue, chroma > 0 ? Math.max(saturation, 0.22f) : 0, Math.max(seedParts[2], 0.8f));
        out[OUTLINE] = color(hue, ground * 0.8f, dark + step * 3 + 0.05f + 0.06f * contrast);
        out[HIGHLIGHT] = highlight != 0 ? highlight : color(hue + 160, 0.62f, 1);
        out[MUTED_TEXT] = color(hue, (0.06f + 0.12f * tint) * chroma, 0.64f + 0.18f * contrast);
        return out;
    }

    // ---- Colours ----

    private static int red(int color) {
        return (color >> 16) & 255;
    }

    private static int green(int color) {
        return (color >> 8) & 255;
    }

    private static int blue(int color) {
        return color & 255;
    }

    private static int rgb(int red, int green, int blue) {
        return 0xff000000 | red << 16 | green << 8 | blue;
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    /** The hue in degrees, the saturation and the value of a colour, the last two from 0 to 1. */
    public static float[] hsv(int color) {
        float r = red(color) / 255f;
        float g = green(color) / 255f;
        float b = blue(color) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float range = max - min;
        float hue = 0;
        if (range > 0) {
            if (max == r) hue = 60 * (((g - b) / range) % 6);
            else if (max == g) hue = 60 * ((b - r) / range + 2);
            else hue = 60 * ((r - g) / range + 4);
        }
        if (hue < 0) hue += 360;
        return new float[] {hue, max == 0 ? 0 : range / max, max};
    }

    /** The colour of a hue in degrees, a saturation and a value; the opposite of {@link #hsv}. */
    public static int color(float hue, float saturation, float value) {
        hue = ((hue % 360) + 360) % 360;
        saturation = clamp(saturation);
        value = clamp(value);
        float strong = value * saturation;
        float middle = strong * (1 - Math.abs((hue / 60) % 2 - 1));
        float base = value - strong;
        int sector = (int) (hue / 60);
        float red = switch (sector) {
            case 1, 4 -> middle;
            case 2, 3 -> 0;
            default -> strong;
        };
        float green = switch (sector) {
            case 0, 3 -> middle;
            case 1, 2 -> strong;
            default -> 0;
        };
        float blue = switch (sector) {
            case 0, 1 -> 0;
            case 3, 4 -> strong;
            default -> middle;
        };
        return rgb(
                Math.round((red + base) * 255),
                Math.round((green + base) * 255),
                Math.round((blue + base) * 255));
    }

    /** The colour made lighter by [step] tenths; past white it loses saturation instead. */
    private static int shade(int color, int step) {
        float[] parts = hsv(color);
        float value = parts[2] + step * 0.1f;
        if (value > 1) {
            parts[1] = clamp(parts[1] - (value - 1));
            value = 1;
        }
        return color(parts[0], parts[1], value);
    }

    /** The relative luminance of a colour as WCAG defines it. */
    public static double luminance(int color) {
        return 0.2126 * linear(red(color))
                + 0.7152 * linear(green(color))
                + 0.0722 * linear(blue(color));
    }

    private static double linear(int channel) {
        double v = channel / 255.0;
        return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    /** The contrast between two colours as WCAG defines it, from 1 to 21. */
    public static double contrast(int one, int other) {
        double a = luminance(one);
        double b = luminance(other);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /** [color] made lighter or darker until its contrast to [against] reaches [target]. */
    public static int readable(int color, int against, double target) {
        float[] parts = hsv(color);
        boolean lighter = contrast(0xffffffff, against) >= contrast(0xff000000, against);
        int out = color;
        for (int i = 0; i < 120 && contrast(out, against) < target; i++) {
            if (!(lighter ? lighten(parts) : darken(parts))) break;
            out = color(parts[0], parts[1], parts[2]);
        }
        return out;
    }

    /** One step nearer to white; false when nothing is left to change. */
    private static boolean lighten(float[] parts) {
        if (parts[2] < 1) {
            parts[2] = Math.min(1, parts[2] + 0.02f);
        } else if (parts[1] > 0) {
            parts[1] = Math.max(0, parts[1] - 0.03f);
        } else {
            return false;
        }
        return true;
    }

    /** One step nearer to black; false when nothing is left to change. */
    private static boolean darken(float[] parts) {
        if (!(parts[2] > 0)) return false;
        parts[2] = Math.max(0, parts[2] - 0.02f);
        return true;
    }

    // ---- Themes to share ----

    /** A theme as a small JSON document that other Spotishit installs can open. */
    public static String file(String name, int[] colors) {
        try {
            JSONArray list = new JSONArray();
            JSONObject roles = new JSONObject();
            for (int i = 0; i < colors.length; i++) {
                String hex = hex(colors[i], "#%06X");
                list.put(hex);
                roles.put(ROLES[i], hex);
            }
            JSONObject theme = new JSONObject();
            theme.put("format", FILE_FORMAT);
            theme.put("version", 1);
            theme.put("name", name);
            theme.put("colors", list);
            theme.put("roles", roles);
            return theme.toString(2);
        } catch (Exception e) {
            return share(name, colors);
        }
    }

    /**
     * Reads a theme file or a shared theme code. Returns the name in [name][0] and the colours, or
     * throws when the text holds no complete theme.
     */
    public static int[] fromFile(String text, String[] name) {
        String trimmed = text == null ? "" : text.trim();
        boolean isFile = trimmed.startsWith("{");
        int[] colors = isFile ? fromJson(trimmed, name) : shared(trimmed);
        if (!isFile) setName(name, sharedName(trimmed));
        return colors;
    }

    private static int[] fromJson(String text, String[] name) {
        try {
            JSONObject theme = new JSONObject(text);
            JSONArray list = theme.optJSONArray("colors");
            if (list != null && list.length() == DEFAULT.length) {
                int[] colors = new int[DEFAULT.length];
                for (int i = 0; i < colors.length; i++) {
                    colors[i] = parse(list.getString(i));
                }
                String own = theme.optString("name", "").trim();
                if (own.isEmpty()) own = IMPORTED;
                setName(name, own.substring(0, Math.min(LONGEST_NAME, own.length())));
                return colors;
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception ignored) {
            // Text that is no JSON document is no theme either.
        }
        throw new IllegalArgumentException("That file isn't a Spotishit theme");
    }

    private static void setName(String[] holder, String name) {
        if (holder != null && holder.length > 0) holder[0] = name;
    }

    /** A theme as text that can be sent in a message. */
    public static String share(String name, int[] colors) {
        String quoted = name.replace('"', '\'');
        return "Spotishit theme \"" + quoted + "\"\n" + join(colors, "#%06X");
    }

    /** The name in a text of {@link #share}. */
    private static String sharedName(String text) {
        Matcher quoted = Pattern.compile("[\"“]([^\"“”]{1,40})[\"”]").matcher(text);
        return quoted.find() ? quoted.group(1).trim() : IMPORTED;
    }

    /** The colours in a text of {@link #share}; throws when it holds fewer than ten. */
    private static int[] shared(String text) {
        String withoutName = text.replaceAll("[\"“][^\"“”]{0,40}[\"”]", " ");
        Matcher codes = Pattern.compile("(?<![0-9A-Za-z])#?([0-9A-Fa-f]{6})(?![0-9A-Za-z])")
                .matcher(withoutName);
        int[] colors = new int[DEFAULT.length];
        for (int i = 0; i < colors.length; i++) {
            if (!codes.find()) throw new IllegalArgumentException("A theme code has 10 colors");
            colors[i] = parse(codes.group(1));
        }
        return colors;
    }
}
