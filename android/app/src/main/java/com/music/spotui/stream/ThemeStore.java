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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for theme store. */
public final class ThemeStore {
    public static final String[] ROLES = {"Background", "Surface", "Raised surface", "Soft surface", "Primary text", "Secondary text", "Accent", "Outline", "Highlight", "Muted text"};
    public static final String[] USES = {
        "Behind Home, Library, playlists and the tab bar",
        "Now playing screen, mini player and song menus",
        "Cards, buttons, menus and Settings rows",
        "Search bar, filter chips and text fields",
        "Titles, song names and icons",
        "Artist names, subtitles and inactive tabs",
        "Switches, sliders, progress and main buttons",
        "Dividers and borders",
        "Liked heart, playing bars and alerts",
        "Hints and descriptions"
    };
    /** Name of the black and green palette, which the Customize editor offers first. */
    public static final String OG_SPOTIFY = "OG Spotify";
    /** The palette a new install starts with: Midnight Iris. */
    public static final String DEFAULT_NAME = "Midnight Iris";
    public static final String DEFAULT_PALETTE = "10101C 191928 25253B 303048 F2EEFF B2ACCC BBA5FF 49435F F397CB C7C0DD";
    /** The name the teal palette was saved under before it was renamed. */
    private static final String OLD_TEAL_NAME = "Default";
    public static final int[] DEFAULT = {0xff182225,0xff202b2f,0xff2b363a,0xff344044,0xffc8ecfa,0xff829aa5,0xffbeebff,0xff405158,0xffff5364,0xffa6bcc6};
    public static final String[] NAMES = {"Teal", "Midnight Iris", "Forest Glass", "Warm Vinyl", "Pure Black", "Deep Ocean", "Rose Noir", "Neon Arcade", "Ember", "Aurora", "Graphite", "Cherry Cola", "Matcha",
        "Candy Cane", "Frostbite", "Synthwave", "Pumpkin Night", "Valentine", "Sakura", "Galaxy", "Lo-fi Café", "Champagne", "Sunset", "Lavender",
        "Catppuccin", "Dracula", "Nord", OG_SPOTIFY};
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
        // Black and green, in the colours of the classic Spotify client: near-black pages, white and
        // grey text and a green accent.
        "121212 181818 282828 333333 FFFFFF B3B3B3 1DB954 3E3E3E 1ED760 A7A7A7"
    };

    /** The palette of the preset called [name], or null when there is no such preset. */
    public static String paletteNamed(String name) {
        if (OLD_TEAL_NAME.equals(name)) name = NAMES[0];
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) return PALETTES[i];
        return null;
    }
    private static int[] active = DEFAULT.clone();
    private static Integer overlayBg, overlaySurface, overlayAccent;
    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_themes", 0); }
    public static int parse(String s) {
        s = s.trim(); if (s.startsWith("#")) s = s.substring(1);
        if (!s.matches("[a-fA-F0-9]{6}")) throw new IllegalArgumentException("Use six hex digits, like #BBA5FF");
        return (int)(0xff000000L | Long.parseLong(s, 16));
    }
    public static int[] palette(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != DEFAULT.length) throw new IllegalArgumentException("Incomplete palette");
        int[] result = new int[parts.length]; for (int i=0;i<parts.length;i++) result[i]=parse(parts[i]); return result;
    }
    public static String encode(int[] colors) {
        StringBuilder b = new StringBuilder(); for (int c : colors) { if(b.length()>0)b.append(' '); b.append(String.format(java.util.Locale.ROOT,"%06X",c & 0xffffff)); } return b.toString();
    }
    private static boolean plain;
    public static void init(Context c) {
        try { active = palette(prefs(c).getString("palette", DEFAULT_PALETTE)); } catch (Exception e) { active=DEFAULT.clone(); }
        plain = java.util.Arrays.equals(active, DEFAULT) && overlayBg == null && overlaySurface == null && overlayAccent == null;
        if (overlayBg != null) { active[0] = overlayBg; }
        if (overlaySurface != null) {
            active[1] = overlaySurface;
            active[2] = shade(overlaySurface, 1);
            active[3] = shade(overlaySurface, 2);
            active[7] = shade(overlaySurface, 3);
        }
        if (overlayAccent != null) {
            active[6] = overlayAccent;
        }
        if (c != null && (amoled(c) || com.music.spotui.power.PowerMode.extreme(c))) active = black(active);
    }
    public static void setExtensionOverlay(Context c, Integer bg, Integer surface, Integer accent) {
        overlayBg = bg;
        overlaySurface = surface;
        overlayAccent = accent;
        if (c != null) { init(c); }
    }
    public static void clearExtensionOverlay(Context c) {
        if (overlayBg == null && overlaySurface == null && overlayAccent == null) return;
        overlayBg = null;
        overlaySurface = null;
        overlayAccent = null;
        if (c != null) { init(c); }
    }
    public static boolean amoled(Context c) { return prefs(c).getBoolean("amoled", false); }
    public static void amoled(Context c, boolean on) { prefs(c).edit().putBoolean("amoled", on).commit(); init(c); }
    public static int dim(int c, float keep) {
        int r=Math.round(((c>>16)&255)*keep), g=Math.round(((c>>8)&255)*keep), b=Math.round((c&255)*keep);
        return 0xff000000 | r<<16 | g<<8 | b;
    }
    public static int[] black(int[] p) {
        int[] r = p.clone();
        r[0] = 0xff000000; r[1] = dim(p[1], 0.45f); r[2] = dim(p[2], 0.6f); r[3] = dim(p[3], 0.7f);
        return r;
    }
    /** The palette in use; Midnight Iris until the listener picks another. */
    public static String current(Context c) { return prefs(c).getString("palette", DEFAULT_PALETTE); }
    /** The name of the palette in use. The teal palette, once called Default, is reported as Teal. */
    public static String currentName(Context c) {
        SharedPreferences p = prefs(c);
        String name = p.getString("name", p.contains("palette") ? NAMES[0] : DEFAULT_NAME);
        return OLD_TEAL_NAME.equals(name) ? NAMES[0] : name;
    }
    public static boolean apply(Context c, String name, String palette) {
        boolean ok = prefs(c).edit().putString("name", name).putString("palette", palette).commit(); init(c); return ok;
    }
    public static int map(int color) { for(int i=0;i<DEFAULT.length;i++) if(color==DEFAULT[i]) return active[i]; return color; }
    public static long packed(long color) { return ((long)map((int)(color >>> 32)) & 0xffffffffL) << 32 | (color & 0xffffffffL); }
    public static long raw(long color) { return (long)map((int)color) & 0xffffffffL; }
    public static long cardText(long color) {
        if(plain || java.util.Arrays.equals(active,DEFAULT)) return color;
        int c=(int)(color >>> 32);
        if(c==0xffffffff) return ((long)active[4] & 0xffffffffL)<<32;
        if(c==0xffb3b3b3) return ((long)active[5] & 0xffffffffL)<<32;
        return color;
    }
    public static JSONArray saved(Context c) { try { return new JSONArray(prefs(c).getString("saved", "[]")); } catch(Exception e) { return new JSONArray(); } }
    public static boolean save(Context c, String name, int[] colors, int index) {
        try { JSONArray all=saved(c); JSONObject item=new JSONObject(); item.put("name",name); item.put("colors",encode(colors)); all.put(index<0?all.length():index,item); return prefs(c).edit().putString("saved",all.toString()).commit(); } catch(Exception e) { return false; }
    }
    public static boolean remove(Context c, int index) {
        JSONArray all=saved(c); if(index<0||index>=all.length()) return false; all.remove(index); return prefs(c).edit().putString("saved",all.toString()).commit();
    }

    public static float clamp(float v) { return v<0?0:v>1?1:v; }
    public static float[] hsv(int c) {
        float r=((c>>16)&255)/255f, g=((c>>8)&255)/255f, b=(c&255)/255f;
        float max=Math.max(r,Math.max(g,b)), min=Math.min(r,Math.min(g,b)), d=max-min, h=0;
        if(d>0) { if(max==r) h=60*(((g-b)/d)%6); else if(max==g) h=60*((b-r)/d+2); else h=60*((r-g)/d+4); }
        if(h<0) h+=360;
        return new float[]{h, max==0?0:d/max, max};
    }
    public static int color(float h, float s, float v) {
        h=((h%360)+360)%360; s=clamp(s); v=clamp(v);
        float c=v*s, x=c*(1-Math.abs((h/60)%2-1)), m=v-c, r, g, b;
        switch((int)(h/60)) { case 0: r=c;g=x;b=0;break; case 1: r=x;g=c;b=0;break; case 2: r=0;g=c;b=x;break; case 3: r=0;g=x;b=c;break; case 4: r=x;g=0;b=c;break; default: r=c;g=0;b=x; }
        return 0xff000000 | (Math.round((r+m)*255)<<16) | (Math.round((g+m)*255)<<8) | Math.round((b+m)*255);
    }
    public static int[] generate(int seed, float depth, float tint, float contrast, int highlight) {
        float[] k=hsv(seed); float h=k[0]; float chroma=k[1]<0.04f?0:Math.min(1,k[1]*2.5f+0.1f);
        float sb=tint*0.6f*chroma, vb=0.015f+depth*0.21f, step=0.04f+contrast*0.025f;
        int[] p=new int[DEFAULT.length];
        p[0]=color(h,sb,vb); p[1]=color(h,sb*0.95f,vb+step); p[2]=color(h,sb*0.9f,vb+step*2); p[3]=color(h,sb*0.85f,vb+step*3);
        p[4]=color(h,(0.03f+0.10f*tint)*chroma,0.9f+0.1f*contrast);
        p[5]=color(h,(0.08f+0.16f*tint)*chroma,0.5f+0.22f*contrast);
        p[6]=color(h,chroma>0?Math.max(k[1],0.22f):0,Math.max(k[2],0.8f));
        p[7]=color(h,sb*0.8f,vb+step*3+0.05f+0.06f*contrast);
        p[8]=highlight!=0?highlight:color(h+160,0.62f,1);
        p[9]=color(h,(0.06f+0.12f*tint)*chroma,0.64f+0.18f*contrast);
        return p;
    }
    public static int shade(int c, int step) {
        float[] q=hsv(c); float v=q[2]+step*0.1f;
        if(v>1) { q[1]=clamp(q[1]-(v-1)); v=1; }
        return color(q[0],q[1],v);
    }
    private static double channel(int v) { double c=v/255.0; return c<=0.03928?c/12.92:Math.pow((c+0.055)/1.055,2.4); }
    public static double luminance(int c) { return 0.2126*channel((c>>16)&255)+0.7152*channel((c>>8)&255)+0.0722*channel(c&255); }
    public static double contrast(int a, int b) { double x=luminance(a), y=luminance(b); return (Math.max(x,y)+0.05)/(Math.min(x,y)+0.05); }
    public static int readable(int c, int against, double target) {
        float[] q=hsv(c); boolean up=contrast(0xffffffff,against)>=contrast(0xff000000,against); int out=c;
        for(int i=0;i<120&&contrast(out,against)<target;i++) {
            if(up) { if(q[2]<1) q[2]=Math.min(1,q[2]+0.02f); else if(q[1]>0) q[1]=Math.max(0,q[1]-0.03f); else break; }
            else { if(q[2]>0) q[2]=Math.max(0,q[2]-0.02f); else break; }
            out=color(q[0],q[1],q[2]);
        }
        return out;
    }
    /** Type tag written into theme files. */
    public static final String FILE_FORMAT = "spotishit-theme";

    /** A theme as a small JSON document that other Spotishit installs can open. */
    public static String file(String name, int[] colors) {
        try {
            JSONObject o = new JSONObject();
            o.put("format", FILE_FORMAT);
            o.put("version", 1);
            o.put("name", name);
            JSONObject roles = new JSONObject();
            JSONArray list = new JSONArray();
            for (int i = 0; i < colors.length; i++) {
                String hex = String.format(java.util.Locale.ROOT, "#%06X", colors[i] & 0xffffff);
                list.put(hex);
                roles.put(ROLES[i], hex);
            }
            o.put("colors", list);
            o.put("roles", roles);
            return o.toString(2);
        } catch (Exception e) {
            return share(name, colors);
        }
    }

    /**
     * Reads a theme file or a shared theme code. Returns the name in [name][0] and the colours,
     * or throws when the text holds no complete theme.
     */
    public static int[] fromFile(String text, String[] name) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(trimmed);
                JSONArray list = o.optJSONArray("colors");
                if (list != null && list.length() == DEFAULT.length) {
                    int[] out = new int[DEFAULT.length];
                    for (int i = 0; i < out.length; i++) out[i] = parse(list.getString(i));
                    String n = o.optString("name", "").trim();
                    if (name != null && name.length > 0) name[0] = n.isEmpty() ? "Imported theme" : n.length() > 40 ? n.substring(0, 40) : n;
                    return out;
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception ignored) { }
            throw new IllegalArgumentException("That file isn't a Spotishit theme");
        }
        int[] out = shared(trimmed);
        if (name != null && name.length > 0) name[0] = sharedName(trimmed);
        return out;
    }

    public static String share(String name, int[] colors) {
        StringBuilder b=new StringBuilder("Spotishit theme \"").append(name.replace('"','\'')).append("\"\n");
        for(int i=0;i<colors.length;i++) { if(i>0) b.append(' '); b.append(String.format(java.util.Locale.ROOT,"#%06X",colors[i]&0xffffff)); }
        return b.toString();
    }
    public static String sharedName(String text) {
        Matcher m=Pattern.compile("[\"“]([^\"“”]{1,40})[\"”]").matcher(text);
        return m.find()?m.group(1).trim():"Imported theme";
    }
    public static int[] shared(String text) {
        String rest=text.replaceAll("[\"“][^\"“”]{0,40}[\"”]"," ");
        Matcher m=Pattern.compile("(?<![0-9A-Za-z])#?([0-9A-Fa-f]{6})(?![0-9A-Za-z])").matcher(rest);
        int[] out=new int[DEFAULT.length]; int n=0;
        while(n<out.length&&m.find()) out[n++]=parse(m.group(1));
        if(n<out.length) throw new IllegalArgumentException("A theme code has 10 colors");
        return out;
    }
}
