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
import android.view.View;
import android.widget.LinearLayout;
import java.lang.reflect.Constructor;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;

/** Framework component for home layout. */
public final class HomeLayout {
    static final String PAGE = "Home layout";
    private static final String GREETING = "greeting";
    static final int[] GRID_SIZES = {2, 4, 6, 8};
    private static volatile int version;
    private static List<?> lastIn, lastOut;
    private static int lastVersion = -1;

    private HomeLayout() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_home_layout", 0); }

    static String greetingForHour(int hour) {
        if (hour >= 5 && hour < 12) return "Good morning";
        if (hour >= 12 && hour < 17) return "Good afternoon";
        return "Good evening";
    }

    public static boolean greetingEnabled() {
        Context c = SoundFx.context();
        return c != null && prefs(c).getBoolean(GREETING, true);
    }

    public static String greeting() { return greetingEnabled() ? greetingForHour(LocalTime.now().getHour()) : null; }

    static List<String> read(SharedPreferences p, String key) {
        List<String> out = new ArrayList<>();
        try { JSONArray a = new JSONArray(p.getString(key, "[]")); for (int i = 0; i < a.length(); i++) out.add(a.getString(i)); } catch (Exception ignored) { }
        return out;
    }

    static void write(SharedPreferences.Editor e, String key, List<String> values) {
        JSONArray a = new JSONArray(); for (String v : values) a.put(v); e.putString(key, a.toString());
    }

    static List<String> arrange(List<String> natural, List<String> saved) {
        List<String> known = new ArrayList<>();
        for (String s : saved) if (natural.contains(s) && !known.contains(s)) known.add(s);
        List<double[]> ranks = new ArrayList<>();
        List<String> out = new ArrayList<>();
        double previous = -1;
        for (int i = 0; i < natural.size(); i++) {
            String title = natural.get(i);
            int at = known.indexOf(title);
            double rank;
            if (at >= 0) { rank = at * 1000.0; previous = rank; }
            else rank = (previous < 0 ? -1000.0 : previous) + 1 + i;
            ranks.add(new double[] {rank, i});
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < natural.size(); i++) order.add(i);
        Collections.sort(order, (a, b) -> Double.compare(ranks.get(a)[0], ranks.get(b)[0]));
        for (int i : order) out.add(natural.get(i));
        return out;
    }

    static String title(Object section) {
        try { Object t = SoundFx.call(section, "getTitle"); return t == null ? "" : String.valueOf(t); } catch (Throwable e) { return ""; }
    }

    static List<?> items(Object section) {
        try { return (List<?>) SoundFx.call(section, "getItems"); } catch (Throwable e) { return null; }
    }

    public static List<?> sections(List<?> in) {
        if (in == null || in.isEmpty()) return in;
        Context c = SoundFx.context();
        if (c == null) return in;
        synchronized (HomeLayout.class) { if (in == lastIn && lastVersion == version && lastOut != null) return lastOut; }
        try {
            SharedPreferences p = prefs(c);
            Object grid = title(in.get(0)).trim().isEmpty() ? in.get(0) : null;
            List<Object> carousels = new ArrayList<>(in.subList(grid == null ? 0 : 1, in.size()));
            List<String> natural = new ArrayList<>();
            for (Object s : carousels) natural.add(title(s));
            if (!natural.equals(read(p, "seen")) || p.getBoolean("grid_seen", false) != (grid != null)) {
                SharedPreferences.Editor e = p.edit(); write(e, "seen", natural); e.putBoolean("grid_seen", grid != null); e.apply();
            }
            Set<String> hidden = new HashSet<>(read(p, "hidden"));
            boolean hideDj = com.music.spotui.extensions.ExtensionOverlays.isHidden("home.dj");
            List<String> order = arrange(natural, read(p, "order"));
            List<Object> out = new ArrayList<>();
            if (grid != null && p.getBoolean("grid", true)) {
                int size = p.getInt("grid_size", 8);
                List<?> items = items(grid);
                if (size < 8 && items != null && items.size() > size) {
                    Constructor<?> make = grid.getClass().getConstructor(String.class, List.class);
                    out.add(make.newInstance(title(grid), new ArrayList<>(items.subList(0, size))));
                } else out.add(grid);
            }
            List<Object> pool = new ArrayList<>(carousels);
            for (String t : order) {
                for (int i = 0; i < pool.size(); i++) {
                    if (title(pool.get(i)).equals(t)) {
                        Object s = pool.remove(i);
                        boolean isDj = hideDj && t.toLowerCase(java.util.Locale.ROOT).contains("dj");
                        if (!hidden.contains(t) && !isDj) out.add(s);
                        break;
                    }
                }
            }
            synchronized (HomeLayout.class) { lastIn = in; lastOut = out; lastVersion = version; }
            return out;
        } catch (Throwable error) {
            return in;
        }
    }

    public static void changed() { version++; }

    static String summary(Context c) {
        SharedPreferences p = prefs(c);
        int hidden = read(p, "hidden").size();
        boolean custom = !read(p, "order").isEmpty() || hidden > 0 || !p.getBoolean("grid", true) || p.getInt("grid_size", 8) != 8;
        if (!custom) return "Reorder or hide Home sections";
        return hidden > 0 ? "Custom order · " + hidden + " hidden" : "Custom order";
    }

    static void page(Context c, SoundSettings.Host host, String parent) {
        host.open(PAGE, parent, () -> {
            LinearLayout content = host.content();
            SharedPreferences p = prefs(c);
            // Drag blocks into any order, presets and the Minimal Home live in the Customize editor.
            SettingsKit.action(SettingsKit.group(content), null, "Customize Home", SettingsKit.ACCENT,
                    () -> com.music.spotui.vibes.VibeStudioActivity.open(c, "home-layout"));
            SoundSettings.switchRow(c, content, SoundIcons.SPARK, "Home greeting", "", p.getBoolean(GREETING, true), (button, on) -> p.edit().putBoolean(GREETING, on).apply());
            boolean gridOn = p.getBoolean("grid", true);
            SoundSettings.switchRow(c, content, SoundIcons.GRID, "Show shortcut tiles", p.getBoolean("grid_seen", true) ? "" : "Appears when Spotify sends a shortcut grid", gridOn, (b, on) -> {
                p.edit().putBoolean("grid", on).apply(); changed(); rerender(c, host, parent);
            });
            if (gridOn) {
                int size = p.getInt("grid_size", 8), at = 3;
                for (int i = 0; i < GRID_SIZES.length; i++) if (GRID_SIZES[i] == size) at = i;
                String[] names = new String[GRID_SIZES.length];
                for (int i = 0; i < names.length; i++) names[i] = GRID_SIZES[i] + " tiles";
                SoundSettings.chips(c, content, names, at, i -> { p.edit().putInt("grid_size", GRID_SIZES[i]).apply(); changed(); rerender(c, host, parent); }, null);
            }
            SoundSettings.group(c, content, "Sections");
            List<String> seen = read(p, "seen");
            if (seen.isEmpty()) {
                SoundSettings.hint(c, content, "Open Home once, then come back here.");
                return;
            }
            List<String> order = arrange(seen, read(p, "order"));
            Set<String> hidden = new HashSet<>(read(p, "hidden"));
            for (int i = 0; i < order.size(); i++) row(c, content, host, parent, order, hidden, i);
            SoundSettings.hint(c, content, "New sections appear in their usual place.");
            SettingsKit.action(SettingsKit.group(content), null, "Reset Home layout", SettingsKit.DANGER, () ->
                    SoundSettings.confirm(c, "Reset Home layout?", "Home goes back to Spotify's own order with every section showing.", "Reset", () -> {
                        p.edit().clear().putString("seen", new JSONArray(seen).toString()).putBoolean("grid_seen", p.getBoolean("grid_seen", true)).apply(); changed(); page(c, host, parent);
                    }));
        });
    }

    private static void row(Context c, LinearLayout content, SoundSettings.Host host, String parent, List<String> order, Set<String> hidden, int index) {
        String t = order.get(index);
        boolean off = hidden.contains(t);
        SharedPreferences p = prefs(c);
        TuneUi.orderRow(c, content, -1, t, off ? "Hidden" : "", index + 1, off, index > 0, index < order.size() - 1,
                () -> move(c, host, parent, order, index, -1),
                () -> move(c, host, parent, order, index, 1),
                () -> {
                    Set<String> next = new HashSet<>(read(p, "hidden"));
                    if (off) next.remove(t); else next.add(t);
                    SharedPreferences.Editor e = p.edit(); write(e, "hidden", new ArrayList<>(next)); e.apply(); changed(); rerender(c, host, parent);
                });
    }

    private static void move(Context c, SoundSettings.Host host, String parent, List<String> order, int index, int step) {
        List<String> next = new ArrayList<>(order);
        int to = index + step;
        if (to < 0 || to >= next.size()) return;
        Collections.swap(next, index, to);
        SharedPreferences.Editor e = prefs(c).edit(); write(e, "order", next); e.apply(); changed();
        rerender(c, host, parent);
    }

    private static void rerender(Context c, SoundSettings.Host host, String parent) {
        View scroller = (View) host.content().getParent();
        int y = scroller.getScrollY();
        page(c, host, parent);
        scroller.post(() -> scroller.scrollTo(0, y));
    }
}
