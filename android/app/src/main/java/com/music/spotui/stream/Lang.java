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

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.LocaleList;
import android.text.Spanned;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Applies the selected application language. */
public final class Lang {
    static final String DEFAULT = "en-US";
    static final String[][] LANGS = {
        {"en-US", "English (US)", "English (US)"},
        {"es", "Español", "Spanish"},
        {"pt-BR", "Português (Brasil)", "Portuguese (Brazil)"},
        {"fr", "Français", "French"},
        {"de", "Deutsch", "German"},
        {"it", "Italiano", "Italian"},
        {"nl", "Nederlands", "Dutch"},
        {"pl", "Polski", "Polish"},
        {"sv", "Svenska", "Swedish"},
        {"tr", "Türkçe", "Turkish"},
        {"ru", "Русский", "Russian"},
        {"uk", "Українська", "Ukrainian"},
        {"ar", "العربية", "Arabic"},
        {"hi", "हिन्दी", "Hindi"},
        {"id", "Bahasa Indonesia", "Indonesian"},
        {"fil", "Filipino", "Filipino"},
        {"vi", "Tiếng Việt", "Vietnamese"},
        {"th", "ไทย", "Thai"},
        {"ja", "日本語", "Japanese"},
        {"ko", "한국어", "Korean"},
        {"zh-CN", "简体中文", "Chinese (Simplified)"},
        {"zh-TW", "繁體中文", "Chinese (Traditional)"},
    };
    static final String SEPARATOR = " · ";

    static final class Template {
        final Pattern pattern;
        final String value;
        Template(Pattern pattern, String value) { this.pattern = pattern; this.value = value; }
    }

    private static volatile String tag = DEFAULT;
    private static volatile Map<String, String> table = new HashMap<>();
    private static volatile List<Template> templates = new ArrayList<>();
    private static volatile boolean ready;
    /**
     * Serialises {@link #init} and {@link #load}, so only one of them decides the language state
     * at a time: the saved tag is read and its table loaded in one step, and an older read cannot
     * replace the tag a newer load has just set.
     */
    private static final Object INIT = new Object();

    /** Opens the string table of a language. */
    interface TableOpener { InputStream open(Context c, String tag) throws Exception; }

    /** Opens the bundled string tables; tests replace it, because they run without the app's assets. */
    static volatile TableOpener openTable = (c, next) -> c.getAssets().open("lang/" + next + ".json");

    /** Receives the application context after the language changed; see {@link #onScopeChanged}. */
    public interface ScopeListener { void languageChanged(Context app); }

    /**
     * Called after a load changed the language of an already initialised process, outside the
     * {@link #INIT} lock. The catalog memory cache registers it, so data loaded in the previous
     * language is dropped at once rather than at the next catalog request.
     */
    public static volatile ScopeListener onScopeChanged;
    private static final Map<String, String> CACHE = new LinkedHashMap<String, String>(256, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 3000; }
    };
    private static Method header;

    private Lang() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_language", 0); }

    private static volatile java.io.File collect;
    private static final java.util.Set<String> MISSES = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor();

    static void miss(String s) {
        java.io.File file = collect;
        // The size is checked before adding, so the set stops growing at its limit.
        if (file == null || s.length() > 300 || MISSES.size() >= 5000 || !MISSES.add(s)) return;
        WRITER.execute(() -> {
            try (java.io.FileWriter w = new java.io.FileWriter(file, true)) { w.write(s.replace("\n", "\\n") + "\n"); } catch (Throwable ignored) { }
        });
    }

    public static void init(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
        try {
            java.io.File dir = app.getExternalFilesDir(null);
            collect = dir != null && new java.io.File(dir, "lang-collect").exists() ? new java.io.File(dir, "lang-misses.txt") : null;
        } catch (Throwable ignored) { collect = null; }
        boolean changed = false;
        synchronized (INIT) {
            // The saved tag is read under the lock, so a language saved and loaded by another
            // thread meanwhile is not replaced by an older value.
            String next = savedTag(app);
            if (!ready || !next.equals(tag)) changed = loadLocked(app, next);
        }
        if (changed) notifyScope(app);
        try { Locale.setDefault(Locale.forLanguageTag(tag)); } catch (Throwable ignored) { }
    }

    /** The saved language tag when it names a supported language, else the default language. */
    private static String savedTag(Context app) {
        try { return supported(prefs(app).getString("tag", DEFAULT)); } catch (Throwable ignored) { return DEFAULT; }
    }

    /** {@code code} when it names a supported language, else the default language. */
    private static String supported(String code) {
        if (code != null) for (String[] l : LANGS) if (l[0].equals(code)) return code;
        return DEFAULT;
    }

    private static void notifyScope(Context app) {
        ScopeListener listener = onScopeChanged;
        if (listener == null) return;
        try { listener.languageChanged(app); } catch (Throwable ignored) { }
    }

    private static void ensure() {
        if (ready) return;
        Context c = SoundFx.context();
        if (c != null) init(c);
    }

    static void load(Context c, String next) {
        boolean changed;
        synchronized (INIT) { changed = loadLocked(c, next); }
        if (changed) notifyScope(c.getApplicationContext() == null ? c : c.getApplicationContext());
    }

    /**
     * Loads the string table of {@code next} (the default language when it is not supported or
     * its table cannot be read) and makes it current. Runs under {@link #INIT}. Returns true when
     * an initialised process changed its language, so the caller notifies
     * {@link #onScopeChanged} once the lock is released.
     */
    private static boolean loadLocked(Context c, String next) {
        boolean wasReady = ready;
        String previous = tag;
        next = supported(next);
        Map<String, String> map = new HashMap<>();
        List<Template> list = new ArrayList<>();
        if (!readTable(c, next, map, list)) { next = DEFAULT; map.clear(); list.clear(); }
        synchronized (CACHE) { CACHE.clear(); }
        table = map; templates = list; tag = next; ready = true;
        return wasReady && !previous.equals(next);
    }

    /**
     * Reads the string table of {@code next} into {@code map} and {@code list}. Returns false when
     * the table is missing or cannot be read, in which case the default language applies. The
     * default language has no table and always succeeds.
     */
    private static boolean readTable(Context c, String next, Map<String, String> map, List<Template> list) {
        if (DEFAULT.equals(next)) return true;
        try (InputStream in = openTable.open(c, next)) {
            read(new JSONObject(text(in)), map, list);
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    static void read(JSONObject json, Map<String, String> map, List<Template> list) throws Exception {
        for (Iterator<String> it = json.keys(); it.hasNext(); ) {
            String key = it.next(), value = json.getString(key);
            if (value.isEmpty()) continue;
            if (key.equals(LIST)) map.put(COMMA, joiner(value));
            else if (key.contains("{}")) list.add(template(key, value));
            else map.put(key, value);
        }
        java.util.Collections.sort(list, (a, b) -> b.pattern.pattern().length() - a.pattern.pattern().length());
    }

    static final String LIST = "{}, {}";
    static final String COMMA = "\u0002,";

    static String joiner(String value) {
        int start = value.indexOf("{}"), end = value.lastIndexOf("{}");
        return start < 0 || end <= start ? ", " : value.substring(start + 2, end);
    }

    static String list(String s, int depth) {
        String[] parts = s.split(", ", -1);
        String first = translate(parts[0], depth + 1, false);
        if (first == parts[0]) return s;
        String comma = table.get(COMMA);
        StringBuilder out = new StringBuilder(first);
        for (int i = 1; i < parts.length; i++) out.append(comma == null ? ", " : comma).append(translate(parts[i], depth + 1, false));
        return out.toString();
    }

    static Template template(String key, String value) {
        StringBuilder regex = new StringBuilder("^");
        String[] parts = key.split("\\{\\}", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) regex.append("(.+?)");
            regex.append(Pattern.quote(parts[i]));
        }
        regex.append("$");
        return new Template(Pattern.compile(regex.toString(), Pattern.DOTALL), value);
    }

    static String fill(String value, Matcher m) {
        StringBuilder out = new StringBuilder();
        int next = 1;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '{' && i + 1 < value.length()) {
                int close = value.indexOf('}', i);
                if (close > i) {
                    String inside = value.substring(i + 1, close);
                    int group = -1;
                    if (inside.isEmpty()) group = next++;
                    else if (inside.matches("[0-9]")) group = Integer.parseInt(inside) + 1;
                    if (group > 0 && group <= m.groupCount()) { out.append(m.group(group)); i = close; continue; }
                }
            }
            out.append(ch);
        }
        return out.toString();
    }

    static String text(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return new String(out.toByteArray(), "UTF-8");
    }

    public static String tag() { ensure(); return tag; }
    /**
     * Initialises the language from the saved choice (see {@link #init}) when nothing has done so
     * yet. A process started in the background (a widget, the media service or a scheduled job)
     * then requests catalog data, and scopes the offline catalog key, in the listener's language
     * rather than the default one. The string table is read once and kept, so later reads do no
     * disk work. Does nothing once the language was initialised.
     */
    public static void prime(Context c) {
        if (ready || c == null) return;
        init(c);
    }
    public static String scope(String identity) {
        if (identity == null || identity.isEmpty()) return identity;
        String current = tag();
        return DEFAULT.equals(current) ? identity : identity + "-" + current;
    }
    static boolean english() { return DEFAULT.equals(tag); }

    public static String t(String s) {
        if (s == null || s.isEmpty()) return s;
        ensure();
        if (table.isEmpty()) return s;
        String key = "\u0001" + s, cached;
        synchronized (CACHE) { cached = CACHE.get(key); }
        if (cached != null) return cached;
        String out = translate(s, 0, true);
        if (out == s && collect != null) miss(s);
        synchronized (CACHE) { CACHE.put(key, out); }
        return out;
    }

    static boolean numeric(String s) { return NUMBER.matcher(s).matches(); }
    static final Pattern NUMBER = Pattern.compile("[0-9][0-9.,:×%+ -]*");
    static final String[] SEPARATORS = {" · ", " • "};

    static String exact(String s) {
        String hit = table.get(s);
        if (hit != null) return hit;
        int start = 0, end = s.length();
        while (start < end && Character.isWhitespace(s.charAt(start))) start++;
        while (end > start && Character.isWhitespace(s.charAt(end - 1))) end--;
        if (start == 0 && end == s.length()) return s;
        hit = table.get(s.substring(start, end));
        return hit == null ? s : s.substring(0, start) + hit + s.substring(end);
    }

    public static String view(String s) {
        if (s == null || s.isEmpty()) return s;
        ensure();
        if (table.isEmpty() && templates.isEmpty()) return s;
        String cached;
        synchronized (CACHE) { cached = CACHE.get(s); }
        if (cached != null) return cached;
        String result = translate(s, 0, false);
        if (result == s && collect != null) miss(s);
        synchronized (CACHE) { CACHE.put(s, result); }
        return result;
    }

    static String translate(String s, int depth) { return translate(s, depth, false); }

    static String translate(String s, int depth, boolean compose) {
        String hit = exact(s);
        if (hit != s || depth > 3) return hit;
        for (String separator : SEPARATORS) {
            if (!s.contains(separator)) continue;
            String[] parts = s.split(Pattern.quote(separator), -1);
            StringBuilder out = new StringBuilder();
            boolean changed = false;
            for (int i = 0; i < parts.length; i++) {
                String p = translate(parts[i], depth + 1, compose);
                changed |= p != parts[i];
                if (i > 0) out.append(separator);
                out.append(p);
            }
            if (changed) return out.toString();
        }
        for (Template template : templates) {
            Matcher m = template.pattern.matcher(s);
            if (!m.matches()) continue;
            boolean safe = true;
            for (int g = 1; g <= m.groupCount() && compose; g++) safe &= numeric(m.group(g).trim());
            if (!safe) continue;
            String filled = fill(template.value, m);
            for (int g = 1; g <= m.groupCount(); g++) {
                String part = m.group(g), done = translate(part, depth + 1, compose);
                if (done != part && !part.isEmpty()) filled = filled.replace(part, done);
            }
            return filled;
        }
        if (!compose && s.contains(", ")) return list(s, depth);
        return s;
    }

    static CharSequence view(CharSequence s) {
        if (!(s instanceof String)) return s;
        return view((String) s);
    }

    public static void setText(TextView v, CharSequence s) {
        if (v instanceof EditText || s instanceof Spanned) v.setText(s);
        else v.setText(view(s));
    }

    public static void setHint(TextView v, CharSequence s) { v.setHint(view(s)); }

    public static void describe(View v, CharSequence s) { v.setContentDescription(view(s)); }

    /** Returns a toast whose show() posts the translated text to the app's notice pill. */
    public static Toast toast(Context c, CharSequence s, int length) { return com.music.spotui.update.AppNotice.toast(c, view(s), length); }

    public static AlertDialog.Builder title(AlertDialog.Builder b, CharSequence s) { return b.setTitle(view(s)); }
    public static AlertDialog.Builder message(AlertDialog.Builder b, CharSequence s) { return b.setMessage(view(s)); }
    public static AlertDialog.Builder positive(AlertDialog.Builder b, CharSequence s, DialogInterface.OnClickListener l) { return b.setPositiveButton(view(s), l); }
    public static AlertDialog.Builder negative(AlertDialog.Builder b, CharSequence s, DialogInterface.OnClickListener l) { return b.setNegativeButton(view(s), l); }
    public static AlertDialog.Builder neutral(AlertDialog.Builder b, CharSequence s, DialogInterface.OnClickListener l) { return b.setNeutralButton(view(s), l); }

    static String acceptLanguage(String tag) {
        if (DEFAULT.equals(tag)) return "en-US,en;q=0.9";
        String base = tag.contains("-") ? tag.substring(0, tag.indexOf('-')) : tag;
        return base.equals(tag) ? tag + ",en;q=0.5" : tag + "," + base + ";q=0.9,en;q=0.5";
    }

    public static void headers(Object builder) {
        try {
            if (header == null) {
                Class<?> message = Class.forName("io.ktor.http.HttpMessageBuilder");
                header = Class.forName("io.ktor.client.request.UtilsKt").getMethod("header", message, String.class, Object.class);
            }
            header.invoke(null, builder, "Accept-Language", acceptLanguage(tag()));
        } catch (Throwable ignored) { }
    }

    static List<String[]> available(Context c) {
        List<String[]> out = new ArrayList<>();
        for (String[] l : LANGS) {
            if (DEFAULT.equals(l[0])) { out.add(l); continue; }
            try (InputStream in = c.getAssets().open("lang/" + l[0] + ".json")) { out.add(l); } catch (Throwable ignored) { }
        }
        return out;
    }

    static String[] info(String code) {
        for (String[] l : LANGS) if (l[0].equals(code)) return l;
        return LANGS[0];
    }

    static String suggested(Context c, List<String[]> list) {
        try {
            Locale system = android.content.res.Resources.getSystem().getConfiguration().getLocales().get(0);
            String full = system.toLanguageTag(), base = system.getLanguage();
            for (String[] l : list) if (l[0].equalsIgnoreCase(full)) return l[0];
            for (String[] l : list) if (l[0].equalsIgnoreCase(base) || l[0].startsWith(base + "-")) return l[0];
        } catch (Throwable ignored) { }
        return null;
    }

    static void apply(Context c, String code, boolean restart) {
        Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
        prefs(app).edit().putString("tag", code).putBoolean("chosen", true).commit();
        load(app, code);
        try { Locale.setDefault(Locale.forLanguageTag(code)); } catch (Throwable ignored) { }
        if (Build.VERSION.SDK_INT >= 33) {
            try { app.getSystemService(android.app.LocaleManager.class).setApplicationLocales(LocaleList.forLanguageTags(code)); } catch (Throwable ignored) { }
        }
        if (!restart) return;
        try {
            Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                app.startActivity(launch);
            }
        } catch (Throwable ignored) { }
        Runtime.getRuntime().exit(0);
    }

    /** Languages with a bundled string table, as {tag, native name, English name}. */
    public static List<String[]> languages(Context c) { return available(c); }

    /** The language tag that matches the phone's own language, or null when none matches. */
    public static String phoneLanguage(Context c) { return suggested(c, available(c)); }

    /** The saved language tag, English (US) when none was chosen. */
    public static String currentTag(Context c) { return prefs(c).getString("tag", DEFAULT); }

    /** True once a language was chosen, on the first start or in Settings. */
    public static boolean chosen(Context c) { return prefs(c).getBoolean("chosen", false); }

    /** The tag of the default language. */
    public static String defaultTag() { return DEFAULT; }

    /**
     * Saves [code] as the app language. A language other than the default needs a restart so
     * every screen reloads its strings; [restart] restarts the app process when true.
     */
    public static void choose(Context c, String code, boolean restart) { apply(c, code, restart); }

    public static void welcome(Activity activity) {
        try {
            if (prefs(activity).getBoolean("chosen", false)) return;
            picker(activity, true);
        } catch (Throwable ignored) { }
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static void picker(Activity activity, boolean first) {
        List<String[]> list = available(activity);
        String current = prefs(activity).getString("tag", DEFAULT);
        String[] chosen = {first ? DEFAULT : current};
        String suggestion = suggested(activity, list);
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.setCancelable(!first);
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackgroundColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND));
        LinearLayout root = new LinearLayout(activity); root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = new LinearLayout(activity); head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(activity, 24), dp(activity, 28), dp(activity, 24), dp(activity, 12));
        FrameLayout badge = new FrameLayout(activity);
        GradientDrawable circle = new GradientDrawable(); circle.setShape(GradientDrawable.OVAL); circle.setColor((ThemeStore.map(PlaybackSettingsUi.BRAND) & 0xffffff) | 0x2e000000);
        badge.setBackground(circle);
        ImageView globe = new ImageView(activity); globe.setScaleType(ImageView.ScaleType.CENTER);
        globe.setImageDrawable(new SoundIcons(SoundIcons.ALL, ThemeStore.map(PlaybackSettingsUi.BRAND), dp(activity, 30)));
        badge.addView(globe, new FrameLayout.LayoutParams(-1, -1));
        head.addView(badge, new LinearLayout.LayoutParams(dp(activity, 60), dp(activity, 60)));
        TextView title = PlaybackSettingsUi.text(activity, "Choose your language", 26, 2, ThemeStore.map(PlaybackSetupUi.TEXT));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2); tp.topMargin = dp(activity, 18); head.addView(title, tp);
        TextView sub = PlaybackSettingsUi.text(activity, "Spotishit and the music it shows from Spotify will use this language. You can change it any time in Settings.", 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2); sp.topMargin = dp(activity, 8); head.addView(sub, sp);
        root.addView(head);
        ScrollView scroll = new ScrollView(activity); scroll.setVerticalScrollBarEnabled(false); scroll.setClipToPadding(false);
        LinearLayout column = new LinearLayout(activity); column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(0, dp(activity, 4), 0, dp(activity, 12));
        scroll.addView(column);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView go = PlaybackSettingsUi.text(activity, "", 16, 1, SoundSettings.ink(ThemeStore.map(PlaybackSettingsUi.BRAND)));
        go.setGravity(Gravity.CENTER); go.setMinHeight(dp(activity, 56));
        go.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), shape(activity, ThemeStore.map(PlaybackSettingsUi.BRAND), 28), null));
        go.setFocusable(true); go.setClickable(true);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2); gp.setMargins(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 20));
        root.addView(go, gp);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            column.removeAllViews();
            List<String[]> ordered = new ArrayList<>(list);
            if (suggestion != null && !DEFAULT.equals(suggestion)) {
                for (int i = 0; i < ordered.size(); i++) if (ordered.get(i)[0].equals(suggestion)) { ordered.add(1, ordered.remove(i)); break; }
            }
            for (String[] l : ordered) {
                boolean on = l[0].equals(chosen[0]);
                String detail = detail(l, suggestion);
                SoundSettings.radioRow(activity, column, -1, l[1], detail, on, true, () -> { chosen[0] = l[0]; render[0].run(); });
            }
            String[] pick = info(chosen[0]);
            go.setText(first ? "Continue in " + pick[1] : chosen[0].equals(current) ? "Done" : "Switch to " + pick[1]);
            go.setContentDescription(go.getText());
        };
        render[0].run();
        go.setOnClickListener(v -> {
            String pick = chosen[0];
            if (first) {
                if (DEFAULT.equals(pick)) { apply(activity, pick, false); dialog.dismiss(); } else apply(activity, pick, true);
                return;
            }
            if (pick.equals(current)) { dialog.dismiss(); return; }
            String[] info = info(pick);
            new AlertDialog.Builder(activity).setTitle(info[1]).setMessage("Spotishit restarts to switch language. Your music stops for a moment.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Restart", (d, w) -> apply(activity, pick, true)).show();
        });
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); return insets;
        });
        dialog.setContentView(frame);
        android.view.Window window = dialog.getWindow();
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false); window.setStatusBarColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND)); window.setNavigationBarColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND));
        dialog.show(); window.setLayout(-1, -1); frame.requestApplyInsets();
    }

    static GradientDrawable shape(Context c, int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(c, radius)); return d; }

    static void settings(Context c, SoundSettings.Host host, String parent) {
        host.open("Language", parent, () -> {
            LinearLayout content = host.content();
            String current = prefs(c).getString("tag", DEFAULT);
            List<String[]> list = available(c);
            String suggestion = suggested(c, list);
            SoundSettings.group(c, content, "App language");
            for (String[] l : list) {
                boolean on = l[0].equals(current);
                String detail = detail(l, suggestion);
                SoundSettings.radioRow(c, content, -1, l[1], detail, on, true, () -> {
                    if (on) return;
                    new AlertDialog.Builder(c).setTitle(l[1]).setMessage("Spotishit restarts to switch language. Your music stops for a moment.")
                            .setNegativeButton("Cancel", null).setPositiveButton("Restart", (d, w) -> apply(c, l[0], true)).show();
                });
            }
            SoundSettings.hint(c, content, "Song and artist names stay as they are.");
        });
    }

    static String detail(String[] l, String suggestion) {
        List<String> parts = new ArrayList<>();
        if (DEFAULT.equals(l[0])) parts.add("Default");
        else if (!view(l[2]).equals(l[1])) parts.add(l[2]);
        if (l[0].equals(suggestion) && !DEFAULT.equals(l[0])) parts.add("Your phone's language");
        return android.text.TextUtils.join(SEPARATOR, parts);
    }

    static String currentName(Context c) { return info(prefs(c).getString("tag", DEFAULT))[1]; }
}
