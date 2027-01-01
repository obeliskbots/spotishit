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

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.LocaleManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.Handler;
import android.os.LocaleList;
import android.os.Looper;
import android.text.Spanned;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.device.PlayOnOpen;
import com.music.spotui.threads.Workers;
import com.music.spotui.update.AppNotice;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;

/**
 * The app's language: which one is chosen, and the translation of every text on screen. The
 * English text is the key of its translation; a text without one is shown as it is written.
 */
public final class Lang {
    /** The language that the app's texts are written in. */
    static final String DEFAULT = "en-US";

    /** How long the car's media screen gets to come back before the app restarts. */
    private static final long CAR_SCREEN_MS = 1_500L;

    /** The languages of the app, each as {tag, its own name, its English name}. */
    private static final String[][] LANGUAGES = {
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

    /** Names of the settings in {@link #prefs}. */
    private static final String TAG = "tag";

    private static final String CHOSEN = "chosen";

    /** The most translations that are kept, and how deep a text within a text is looked up. */
    private static final int CACHE_SIZE = 600;

    private static final int DEEPEST = 3;

    /**
     * The entry that says how a language separates the parts of a list, such as "、" in Japanese.
     */
    static final String LIST = "{}, {}";

    private static final String COMMA = ", ";

    /** What stands between two texts that are translated on their own. */
    private static final String[] SEPARATORS = {" · ", " • "};

    /** Stands before a text that is a name; see {@link #name}. The character is never shown. */
    private static final char NAME = '\u2060';

    /** The left-to-right mark: it has a direction as a letter has, and is never shown. */
    private static final char LEFT_TO_RIGHT = '\u200E';

    /** The same mark for the other direction. */
    private static final char RIGHT_TO_LEFT = '\u200F';

    /** Stands before the texts of Compose in {@link #CACHE}, which are looked up differently. */
    private static final char ANY_TEXT = '\u0001';

    /**
     * Names that come from the app, which are translated although they stand among names: its own
     * lists, and what it calls the artist and the album of a file that does not name them.
     */
    private static final Set<String> OWN_NAMES = Set.of(
            "Liked Songs",
            "Downloaded",
            "Cached",
            "Local Files",
            "Live radio",
            "Now Playing",
            "Unknown artist",
            "Unknown album");

    private static volatile String tag = DEFAULT;
    private static volatile TextTable table = TextTable.EMPTY;

    /** Whether the current language is written from right to left. */
    private static volatile boolean rightToLeft;

    private static volatile boolean ready;

    /**
     * Serialises {@link #init} and {@link #load}, so only one of them decides the language state at
     * a time: the saved tag is read and its table loaded in one step, and an older read cannot
     * replace the tag a newer load has just set.
     */
    private static final Object INIT = new Object();

    /** Reads the string table of a language, which maps English text to its translation. */
    interface TableReader {
        TextTable read(Context c, String tag) throws Exception;
    }

    /**
     * Reads the bundled string tables; tests replace it, because they run without the app's assets.
     */
    static volatile TableReader bundledTable = BundledTexts::read;

    /** Receives the application context after the language changed; see {@link #onScopeChanged}. */
    public interface ScopeListener {
        void languageChanged(Context app);
    }

    /**
     * Called after a load changed the language of an already initialised process, outside the
     * {@link #INIT} lock. The catalog memory cache registers it, so data loaded in the previous
     * language is dropped at once rather than at the next catalog request.
     */
    public static volatile ScopeListener onScopeChanged;

    private static final Map<String, String> CACHE =
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                    return size() > CACHE_SIZE;
                }
            };

    /**
     * The file that collects texts without a translation, or null. It is used while a folder named
     * "lang-collect" lies in the app's external files.
     */
    private static volatile File missesFile;

    private static final int MOST_MISSES = 5000;
    private static final int LONGEST_MISS = 300;
    private static final Set<String> MISSES = Collections.synchronizedSet(new HashSet<>());
    private static final ExecutorService WRITER = Workers.single("spotishit-lang-misses");

    private Lang() {}

    // ---- The chosen language ----

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_language", 0);
    }

    private static Context appOf(Context c) {
        Context app = c.getApplicationContext();
        return app == null ? c : app;
    }

    /** Applies the saved language, unless it is the current one already. */
    public static void init(Context c) {
        if (c == null) return;
        Context app = appOf(c);
        findMissesFile(app);
        boolean changed = false;
        synchronized (INIT) {
            // The saved tag is read under the lock, so a language saved and loaded by another
            // thread meanwhile is not replaced by an older value.
            String next = savedTag(app);
            if (!ready || !next.equals(tag)) changed = loadLocked(app, next);
        }
        if (changed) notifyScope(app);
        setDefaultLocale(tag);
    }

    /**
     * Makes the app's language the default for dates and numbers again. Android puts the phone's
     * language in its place with every change of the configuration, such as a resized window.
     */
    public static void keepLocale() {
        if (ready) setDefaultLocale(tag);
    }

    private static void setDefaultLocale(String tag) {
        try {
            Locale.setDefault(Locale.forLanguageTag(tag));
        } catch (Throwable ignored) {
            // The language of the phone stays the default for dates and numbers.
        }
    }

    /** The saved language tag when it names a supported language, else the default language. */
    private static String savedTag(Context app) {
        try {
            return supported(savedChoice(app));
        } catch (Throwable ignored) {
            return DEFAULT;
        }
    }

    /** {@code code} when it names a supported language, else the default language. */
    private static String supported(String code) {
        for (String[] language : LANGUAGES) {
            if (language[0].equals(code)) return code;
        }
        return DEFAULT;
    }

    private static void notifyScope(Context app) {
        ScopeListener listener = onScopeChanged;
        if (listener == null) return;
        try {
            listener.languageChanged(app);
        } catch (Throwable ignored) {
        }
    }

    /** Reads the saved language when nothing has done so yet. */
    private static void ensure() {
        if (ready) return;
        Context c = SoundFx.context();
        if (c != null) init(c);
    }

    /** Makes [next] the current language without saving it. */
    static void load(Context c, String next) {
        boolean changed;
        synchronized (INIT) {
            changed = loadLocked(c, next);
        }
        if (changed) notifyScope(appOf(c));
    }

    /**
     * Loads the string table of {@code next} (the default language when it is not supported or its
     * table cannot be read) and makes it current. Runs under {@link #INIT}. Returns true when an
     * initialised process changed its language, so the caller notifies {@link #onScopeChanged} once
     * the lock is released.
     */
    private static boolean loadLocked(Context c, String next) {
        boolean wasReady = ready;
        String previous = tag;
        next = supported(next);
        TextTable texts = readTable(c, next);
        if (texts == null) {
            next = DEFAULT;
            texts = TextTable.EMPTY;
        }
        rightToLeft =
                TextUtils.getLayoutDirectionFromLocale(Locale.forLanguageTag(next))
                        == View.LAYOUT_DIRECTION_RTL;
        synchronized (CACHE) {
            CACHE.clear();
            table = texts;
        }
        tag = next;
        ready = true;
        return wasReady && !previous.equals(next);
    }

    /**
     * The string table of {@code next}, or null when it is missing or cannot be read, in which case
     * the default language applies. The default language has an empty table.
     */
    private static TextTable readTable(Context c, String next) {
        if (DEFAULT.equals(next)) return TextTable.EMPTY;
        try {
            return bundledTable.read(c, next);
        } catch (Throwable error) {
            return null;
        }
    }

    /** The tag of the current language, such as "pt-BR". */
    public static String tag() {
        ensure();
        return tag;
    }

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

    /**
     * {@code identity} for the current language: data that a service gives in the listener's
     * language is stored under a key of its own for each of them.
     */
    public static String scope(String identity) {
        if (identity == null || identity.isEmpty()) return identity;
        String current = tag();
        return DEFAULT.equals(current) ? identity : identity + "-" + current;
    }

    /** The chosen language as the value of an Accept-Language header. */
    public static String acceptLanguage() {
        return acceptLanguage(tag());
    }

    static String acceptLanguage(String tag) {
        if (DEFAULT.equals(tag)) return "en-US,en;q=0.9";
        String base = tag.contains("-") ? tag.substring(0, tag.indexOf('-')) : tag;
        return base.equals(tag) ? tag + ",en;q=0.5" : tag + "," + base + ";q=0.9,en;q=0.5";
    }

    /** The tag of the default language. */
    public static String defaultTag() {
        return DEFAULT;
    }

    /** The languages with a bundled string table, as {tag, native name, English name}. */
    public static List<String[]> languages(Context c) {
        List<String[]> out = new ArrayList<>();
        for (String[] language : LANGUAGES) {
            if (DEFAULT.equals(language[0]) || hasTable(c, language[0])) out.add(language);
        }
        return out;
    }

    private static boolean hasTable(Context c, String tag) {
        try (InputStream in = c.getAssets().open("strings/" + tag)) {
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The entry of [code] in the list of languages, the default language when it has none. */
    static String[] language(String code) {
        for (String[] language : LANGUAGES) {
            if (language[0].equals(code)) return language;
        }
        return LANGUAGES[0];
    }

    /** The language tag that matches the phone's own language, or null when none matches. */
    public static String phoneLanguage(Context c) {
        try {
            return closest(phoneLocale(c), languages(c));
        } catch (Throwable ignored) {
            // Without the phone's language nothing is suggested.
            return null;
        }
    }

    /** The tag of the entry of {@code languages} that fits {@code phone}, or null. */
    static String closest(Locale phone, List<String[]> languages) {
        String tag = tagOf(phone);
        // The language as the tag has it: Locale.getLanguage can give an older code, such as "in"
        // for Indonesian.
        String base = tag.split("-")[0];
        String related = null;
        for (String[] language : languages) {
            String code = language[0];
            if (code.equalsIgnoreCase(tag)) return code;
            boolean fits = code.equalsIgnoreCase(base) || code.startsWith(base + "-");
            if (fits && related == null) related = code;
        }
        return related;
    }

    /** The tag of {@code locale}; for Chinese the one of its script, as the app has a table each. */
    private static String tagOf(Locale locale) {
        String tag = locale.toLanguageTag();
        if (!tag.startsWith("zh")) return tag;
        String script = locale.getScript();
        boolean traditional =
                script.isEmpty()
                        ? Set.of("TW", "HK", "MO").contains(locale.getCountry())
                        : script.equals("Hant");
        return traditional ? "zh-TW" : "zh-CN";
    }

    /**
     * The phone's own language. From Android 13 the system resources follow the language chosen for
     * the app.
     */
    private static Locale phoneLocale(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            return c.getSystemService(LocaleManager.class).getSystemLocales().get(0);
        }
        return Resources.getSystem().getConfiguration().getLocales().get(0);
    }

    /** True once a language was chosen, on the first start or in Settings. */
    public static boolean chosen(Context c) {
        return prefs(c).getBoolean(CHOSEN, false);
    }

    /**
     * The tag of the saved language as it is saved. When none was chosen it is English (US), and in
     * a car the car's own language: its media screen shows the app before the app was ever opened.
     */
    static String savedChoice(Context c) {
        String saved = prefs(c).getString(TAG, null);
        if (saved == null && CarDevice.isCar(c)) saved = closest(phoneLocale(c), List.of(LANGUAGES));
        return saved == null ? DEFAULT : saved;
    }

    /** The saved language in its own words. */
    static String currentName(Context c) {
        return language(savedChoice(c))[1];
    }

    /**
     * Saves [code] as the app language. A language other than the default needs a restart so every
     * screen reloads its strings; [restart] restarts the app process when true.
     */
    public static void choose(Context c, String code, boolean restart) {
        Context app = appOf(c);
        prefs(app).edit().putString(TAG, code).putBoolean(CHOSEN, true).commit();
        load(app, code);
        setDefaultLocale(code);
        tellAndroid(app, code);
        if (restart) restart(app);
    }

    /** From Android 13 the system's own page for the app's language shows the same choice. */
    private static void tellAndroid(Context app, String code) {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            app.getSystemService(LocaleManager.class)
                    .setApplicationLocales(LocaleList.forLanguageTags(code));
        } catch (Throwable ignored) {
            // The app reads its language from its own setting.
        }
    }

    /**
     * Lays {@code page} out in the reading direction of the app's language when the phone's language
     * has the other one; a page calls it once it has its {@code base}. From Android 13 the system
     * does the same when it was told the language, which a restored backup does not do.
     */
    public static void layOut(ContextThemeWrapper page, Context base) {
        Configuration change = new Configuration();
        change.fontScale = 0; // No value of its own: the size of texts stays the phone's.
        // A page takes one change only, so the larger pages of a car are part of it.
        boolean larger = CarDevice.enlarge(base, change);
        if (turn(base, change) || larger) page.applyOverrideConfiguration(change);
    }

    /** Writes the direction of the chosen language into {@code change} when the system's differs. */
    private static boolean turn(Context base, Configuration change) {
        if (!chosen(base)) return false;
        Locale language = Locale.forLanguageTag(savedTag(base));
        int direction = TextUtils.getLayoutDirectionFromLocale(language);
        if (base.getResources().getConfiguration().getLayoutDirection() == direction) return false;
        change.setLayoutDirection(language);
        return true;
    }

    private static void restart(Context app) {
        if (CarDevice.isCar(app)) {
            restartBehindCarScreen(app);
            return;
        }
        try {
            Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                app.startActivity(PlayOnOpen.startsAgain(launch));
            }
        } catch (Throwable ignored) {
            // The process still ends, and the next start uses the new language.
        }
        Runtime.getRuntime().exit(0);
    }

    /**
     * Closes the app's pages and ends the process once the car's own media screen is back, which
     * then starts the app again. That screen stays empty when the app ends while it is hidden.
     */
    private static void restartBehindCarScreen(Context app) {
        for (ActivityManager.AppTask task : app.getSystemService(ActivityManager.class).getAppTasks()) {
            task.finishAndRemoveTask();
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> Runtime.getRuntime().exit(0), CAR_SCREEN_MS);
    }

    // ---- Translation ----

    /**
     * Marks {@code s} as a name: a song, an artist, a playlist or a line of lyrics. It is shown as
     * it is written, also when it equals one of the app's own words, such as a song called "Home".
     */
    public static String name(String s) {
        if (s == null || s.isEmpty() || table.isEmpty() || OWN_NAMES.contains(s)) return s;
        return NAME + s;
    }

    private static boolean named(String s) {
        return !s.isEmpty() && s.charAt(0) == NAME;
    }

    /** Whether the current language is written from right to left. */
    public static boolean isRightToLeft() {
        return rightToLeft;
    }

    /**
     * {@code s} as it is shown within a language written from right to left. In a text without any
     * letter of such a language, the exclamation mark of "Happy Hits!" and the number of "1.4 GB"
     * would move to the other side of the letters; a mark at both ends keeps them in their places.
     */
    static String together(String s) {
        if (!rightToLeft || s.isEmpty()) return s;
        boolean letters = false;
        for (int i = 0; i < s.length(); i += Character.charCount(s.codePointAt(i))) {
            byte direction = Character.getDirectionality(s.codePointAt(i));
            if (direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                    || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) return numbersApart(s);
            letters |= direction == Character.DIRECTIONALITY_LEFT_TO_RIGHT;
        }
        return letters && !beginsAndEndsInWords(s) ? LEFT_TO_RIGHT + s + LEFT_TO_RIGHT : s;
    }

    /**
     * {@code s} with a mark before every number that follows a separator. After a name in Latin
     * letters, as in "Artist · 5 songs", the number would else run on in the direction of the name
     * and stand on its other side.
     */
    private static String numbersApart(String s) {
        StringBuilder out = null;
        for (String separator : SEPARATORS) {
            String text = out == null ? s : out.toString();
            for (int i = text.lastIndexOf(separator); i >= 0; i = text.lastIndexOf(separator, i - 1)) {
                int next = i + separator.length();
                if (next == text.length() || !Character.isDigit(text.charAt(next))) continue;
                if (out == null) out = new StringBuilder(s);
                out.insert(next, RIGHT_TO_LEFT);
            }
        }
        return out == null ? s : out.toString();
    }

    private static boolean beginsAndEndsInWords(String s) {
        return Character.isLetter(s.codePointAt(0))
                && Character.isLetterOrDigit(s.codePointBefore(s.length()));
    }

    /**
     * The translation of {@code template} with {@code values} filled into its "{}" places as they
     * are. Only the names that come from the app, such as "Liked Songs", are translated as well.
     */
    public static String format(String template, Object... values) {
        String[] texts = new String[values.length];
        for (int i = 0; i < texts.length; i++) {
            String value = String.valueOf(values[i]);
            texts[i] = OWN_NAMES.contains(value) ? t(value) : together(value);
        }
        return TextTemplate.fill(t(template), texts);
    }

    /**
     * The translation of a text on screen. Compose passes every text through this method, song
     * titles included, so a text with values is only recognised when it is certainly the app's own.
     */
    public static String t(String s) {
        return onScreen(s, true);
    }

    /** The translation of one of the app's own texts, which may hold any values. */
    public static String view(String s) {
        return onScreen(s, false);
    }

    static CharSequence view(CharSequence s) {
        return s instanceof String text ? view(text) : s;
    }

    /**
     * What stands on screen for {@code s}.
     *
     * @param anyText whether {@code s} can be something else than a text of the app
     */
    private static String onScreen(String s, boolean anyText) {
        if (s == null || s.isEmpty()) return s;
        if (named(s)) return together(s.substring(1));
        ensure();
        TextTable texts = table;
        if (texts.isEmpty() || !hasLetter(s)) return s;
        String key = anyText ? ANY_TEXT + s : s;
        String known;
        synchronized (CACHE) {
            known = CACHE.get(key);
        }
        if (known != null) return known;
        String found = translate(s, 0, anyText);
        if (found == s) noteMiss(s);
        found = together(found);
        synchronized (CACHE) {
            // Another thread may have changed the language meanwhile.
            if (table == texts) CACHE.put(key, found);
        }
        return found;
    }

    /**
     * Whether {@code s} has anything to translate; times and numbers, which change often, do not.
     */
    private static boolean hasLetter(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) return true;
        }
        return false;
    }

    /**
     * Translates {@code s} as a whole, else its parts, else the values of the template that it was
     * made from. Returns the same object when there is no translation.
     */
    private static String translate(String s, int depth, boolean anyText) {
        if (named(s)) return s.substring(1);
        String whole = entry(s);
        if (whole != s || depth > DEEPEST) return whole;
        for (String separator : SEPARATORS) {
            if (!s.contains(separator)) continue;
            String joined = translateParts(s, separator, depth, anyText);
            if (joined != null) return joined;
        }
        String filled = translateFilled(s, depth, anyText);
        if (filled != null) return filled;
        return !anyText && s.contains(COMMA) ? translateList(s, depth) : s;
    }

    /** The entry of {@code s} in the table, with the spaces around it kept, or {@code s}. */
    private static String entry(String s) {
        String found = table.get(s);
        if (found != null) return found;
        int start = 0;
        int end = s.length();
        while (start < end && Character.isWhitespace(s.charAt(start))) start++;
        while (end > start && Character.isWhitespace(s.charAt(end - 1))) end--;
        if (start == 0 && end == s.length()) return s;
        found = table.get(s.substring(start, end));
        return found == null ? s : s.substring(0, start) + found + s.substring(end);
    }

    /** Translates what stands between the separators; null when no part has a translation. */
    private static String translateParts(
            String s, String separator, int depth, boolean anyText) {
        String[] parts = s.split(Pattern.quote(separator), -1);
        StringBuilder out = new StringBuilder();
        boolean changed = false;
        for (int i = 0; i < parts.length; i++) {
            String part = together(translate(parts[i], depth + 1, anyText));
            changed |= part != parts[i];
            if (i > 0) out.append(separator);
            out.append(part);
        }
        return changed ? out.toString() : null;
    }

    /** Translates a template whose values are filled in already; null when none matches. */
    private static String translateFilled(String s, int depth, boolean anyText) {
        for (TextTemplate template : table.templates()) {
            String[] values = template.match(s);
            if (values == null || anyText && !template.certain(values)) continue;
            for (int i = 0; i < values.length; i++) {
                if (named(values[i]) || !template.quoted(i)) {
                    values[i] = translate(values[i], depth + 1, anyText);
                }
                values[i] = together(values[i]);
            }
            return template.fill(values);
        }
        return null;
    }

    /** Translates a list such as "Bass, Echo" when its first part has a translation. */
    private static String translateList(String s, int depth) {
        String[] parts = s.split(COMMA, -1);
        String first = translate(parts[0], depth + 1, false);
        if (first == parts[0]) return s;
        String comma = commaOf(table.get(LIST));
        StringBuilder out = new StringBuilder(first);
        for (int i = 1; i < parts.length; i++) {
            out.append(comma).append(translate(parts[i], depth + 1, false));
        }
        return out.toString();
    }

    /** The separator in {@code list}, the translation of {@link #LIST}. */
    private static String commaOf(String list) {
        if (list == null) return COMMA;
        int start = list.indexOf("{}");
        int end = list.lastIndexOf("{}");
        return start < 0 || end <= start ? COMMA : list.substring(start + 2, end);
    }

    private static void findMissesFile(Context app) {
        try {
            File dir = app.getExternalFilesDir(null);
            boolean wanted = dir != null && new File(dir, "lang-collect").exists();
            missesFile = wanted ? new File(dir, "lang-misses.txt") : null;
        } catch (Throwable ignored) {
            missesFile = null;
        }
    }

    /** Writes a text without a translation to {@link #missesFile}, once. */
    private static void noteMiss(String s) {
        File file = missesFile;
        if (file == null || s.length() > LONGEST_MISS) return;
        // The size is checked before adding, so the set stops growing at its limit.
        if (MISSES.size() >= MOST_MISSES || !MISSES.add(s)) return;
        WRITER.execute(() -> {
            try (FileWriter out = new FileWriter(file, true)) {
                out.write(s.replace("\n", "\\n") + "\n");
            } catch (Throwable ignored) {
                // The file is only a help for translators.
            }
        });
    }

    // ---- Views and dialogs with translated texts ----

    public static void setText(TextView v, CharSequence s) {
        if (v instanceof EditText || s instanceof Spanned) v.setText(s);
        else v.setText(view(s));
    }

    public static void setHint(TextView v, CharSequence s) {
        v.setHint(view(s));
    }

    public static void describe(View v, CharSequence s) {
        v.setContentDescription(view(s));
    }

    /**
     * Returns a toast whose show() posts the text to the app's notice pill, which translates it.
     */
    public static Toast toast(Context c, CharSequence s, int length) {
        return AppNotice.toast(c, s, length);
    }

    public static AlertDialog.Builder title(AlertDialog.Builder b, CharSequence s) {
        return b.setTitle(view(s));
    }

    public static AlertDialog.Builder message(AlertDialog.Builder b, CharSequence s) {
        return b.setMessage(view(s));
    }

    public static AlertDialog.Builder positive(
            AlertDialog.Builder b, CharSequence s, DialogInterface.OnClickListener l) {
        return b.setPositiveButton(view(s), l);
    }

    public static AlertDialog.Builder negative(
            AlertDialog.Builder b, CharSequence s, DialogInterface.OnClickListener l) {
        return b.setNegativeButton(view(s), l);
    }
}
