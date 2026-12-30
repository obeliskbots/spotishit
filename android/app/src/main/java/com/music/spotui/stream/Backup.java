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

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import android.widget.Toast;
import com.music.spotui.cache.ThermalGuard;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.extensions.ExtensionTexts;
import com.music.spotui.ui.theme.AppFonts;
import com.music.spotui.vibes.PageStyles;
import com.music.spotui.vibes.Vibes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The listener's settings as one text: everything on the pages Sound, Playback, Appearance and so
 * on, and nothing that belongs to an account or a phone. The text is saved to a file or put on the
 * clipboard as a code, and restored from either. The activity itself shows no page of its own; it
 * opens the system's file picker and handles its answer.
 */
public final class Backup extends FilePage {
    /** What a code on the clipboard begins with. */
    private static final String CODE = "SPOTISHIT1:";

    private static final int MAX_SIZE = 8 * 1024 * 1024;

    private static final String SETTINGS_FILE = "settings_prefs";
    private static final String CACHE_FILE = "spotishit_cache";
    private static final String FONTS_FILE = "spotishit_fonts";

    /** The preference files that a backup holds as a whole. */
    static final String[] FILES = {
        "spotishit_sound",
        "spotishit_tune",
        "spotishit_controls",
        "spotishit_now",
        "spotishit_home_layout",
        "spotishit_themes",
        "spotishit_looks",
        "spotishit_seek_style",
        "spotishit_home_glow",
        "spotishit_vibes",
        "spotishit_podcasts",
        "spotishit_podcast_progress",
        FONTS_FILE,
        "spotishit_pages"
    };

    /**
     * What the files hold, as the page "What is included" names it. The page styles belong to the
     * looks and layouts.
     */
    static final String[] FILE_NAMES = {
        "Sound, equalizer and effects",
        "Skip rules and song settings",
        "Gestures, buttons and navigation",
        "Now Playing layout",
        "Home layout",
        "Themes",
        "Looks",
        "Font",
        "Seek bar",
        "Home glow",
        "Vibes",
        "Followed podcasts",
        "Podcast progress",
        "Pages"
    };

    /**
     * What is held of `settings_prefs` and `spotishit_cache`, as the page "What is included" names
     * it.
     */
    static final String[] SETTINGS_NAMES = {
        "Lyrics look", "Crossfade", "Playback", "Audio quality", "Data and storage"
    };

    /**
     * The layout of a backup. From format 2 on it also holds {@link #PLAYBACK}, {@link #QUALITY}
     * and {@link #CACHE}; restoring an older backup leaves those settings as they are.
     */
    private static final int FORMAT = 2;

    /** The keys of `settings_prefs` in every format. */
    private static final String[] SHARED = {
        "spicy_lyrics_", "crossfade_duration_ms", "preload_enabled", "play_alongside_other_audio"
    };

    private static final String[] PLAYBACK = {
        "autoplay_similar",
        "skip_unavailable",
        "thermal_cool_down",
        "crossfade_dj_mode",
        "extension_translate"
    };
    private static final String[] QUALITY = {
        "stream_quality_wifi", "stream_quality_cellular", "download_quality"
    };
    private static final String[] CACHE = {
        "spotify_playback_cache_enabled", "auto_download_after_play_enabled"
    };

    /** The switches of `spotishit_cache`. Its storage limit belongs to the phone and stays out. */
    private static final String[] CACHE_SWITCHES = {
        "smart_prefetch", "cellular_full_tracks", "deep_cache_favorites"
    };

    // What the file picker was opened for.
    private static final int SAVE = 1;
    private static final int RESTORE = 2;
    private static final int CHOOSE_AUTO = 3;

    /** The page a restore was started from; it is drawn again with the restored settings. */
    private static WeakReference<Context> opener = new WeakReference<>(null);

    /** The keys of `settings_prefs` that a backup of [format] holds, or what they begin with. */
    private static String[] settingsKeys(int format) {
        if (format < 2) {
            return SHARED;
        }
        List<String> keys = new ArrayList<>();
        for (String[] group : new String[][] {SHARED, PLAYBACK, QUALITY, CACHE}) {
            Collections.addAll(keys, group);
        }
        return keys.toArray(new String[0]);
    }

    /** Whether a backup holds [key]: always without [keys], or else if it begins with one. */
    private static boolean held(String key, String[] keys) {
        if (keys == null) {
            return true;
        }
        for (String start : keys) {
            if (key.startsWith(start)) {
                return true;
            }
        }
        return false;
    }

    /** The values of [all]; with [keys], only those whose name starts with one of them. */
    static JSONObject pack(Map<String, ?> all, String[] keys) throws Exception {
        JSONObject packed = new JSONObject();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            JSONObject item = held(entry.getKey(), keys) ? packValue(entry.getValue()) : null;
            if (item != null) {
                packed.put(entry.getKey(), item);
            }
        }
        return packed;
    }

    /** [value] with a letter for its type, or null for a type that preferences do not have. */
    private static JSONObject packValue(Object value) throws Exception {
        if (value instanceof Boolean) {
            return typed("b", value);
        }
        if (value instanceof Integer) {
            return typed("i", value);
        }
        if (value instanceof Long) {
            return typed("l", value);
        }
        if (value instanceof Float number) {
            return typed("f", (double) number);
        }
        if (value instanceof String) {
            return typed("s", value);
        }
        if (value instanceof Set<?> texts) {
            JSONArray array = new JSONArray();
            for (Object text : texts) {
                array.put(String.valueOf(text));
            }
            return typed("x", array);
        }
        return null;
    }

    private static JSONObject typed(String type, Object value) throws Exception {
        return new JSONObject().put("t", type).put("v", value);
    }

    /**
     * An edit, not yet committed, that replaces the values of [prefs] by [data]; with [keys], only
     * those whose name starts with one of them.
     */
    static SharedPreferences.Editor unpack(SharedPreferences prefs, JSONObject data, String[] keys)
            throws Exception {
        SharedPreferences.Editor edit = prefs.edit();
        if (keys == null) {
            edit.clear();
        } else {
            for (String key : prefs.getAll().keySet()) {
                if (held(key, keys)) {
                    edit.remove(key);
                }
            }
        }
        for (Iterator<String> names = data.keys(); names.hasNext(); ) {
            String key = names.next();
            if (held(key, keys)) {
                unpackValue(edit, key, data.getJSONObject(key));
            }
        }
        return edit;
    }

    private static void unpackValue(SharedPreferences.Editor edit, String key, JSONObject item)
            throws Exception {
        switch (item.optString("t")) {
            case "b" -> edit.putBoolean(key, item.getBoolean("v"));
            case "i" -> edit.putInt(key, item.getInt("v"));
            case "l" -> edit.putLong(key, item.getLong("v"));
            case "f" -> edit.putFloat(key, (float) item.getDouble("v"));
            case "s" -> edit.putString(key, item.getString("v"));
            case "x" -> {
                Set<String> texts = new HashSet<>();
                JSONArray array = item.getJSONArray("v");
                for (int i = 0; i < array.length(); i++) {
                    texts.add(array.getString(i));
                }
                edit.putStringSet(key, texts);
            }
            default -> {
                // A type that a later version added.
            }
        }
    }

    private static SharedPreferences prefs(Context c, String name) {
        return c.getSharedPreferences(name, MODE_PRIVATE);
    }

    /** All settings that a backup holds, as JSON. */
    static String export(Context c) throws Exception {
        JSONObject files = new JSONObject();
        for (String name : FILES) {
            files.put(name, pack(prefs(c, name).getAll(), null));
        }
        files.put(SETTINGS_FILE, pack(prefs(c, SETTINGS_FILE).getAll(), settingsKeys(FORMAT)));
        files.put(CACHE_FILE, pack(prefs(c, CACHE_FILE).getAll(), CACHE_SWITCHES));
        return new JSONObject()
                .put("app", "spotishit")
                .put("format", FORMAT)
                .put("saved", System.currentTimeMillis())
                .put("files", files)
                .toString();
    }

    /**
     * Restores the backup [text] and returns how many groups it held. One that cannot be read
     * changes nothing.
     */
    static int restore(Context c, String text) throws Exception {
        JSONObject root = new JSONObject(text);
        JSONObject files = root.optJSONObject("files");
        if (!"spotishit".equals(root.optString("app")) || files == null) {
            throw new IllegalArgumentException("not a backup");
        }
        // The whole backup is read before the first setting is replaced.
        List<SharedPreferences.Editor> edits = new ArrayList<>();
        for (String name : FILES) {
            addEdit(edits, c, files, name, null);
        }
        addEdit(edits, c, files, SETTINGS_FILE, settingsKeys(root.optInt("format", 1)));
        addEdit(edits, c, files, CACHE_FILE, CACHE_SWITCHES);
        for (SharedPreferences.Editor edit : edits) {
            edit.commit();
        }
        applyRestored(c, files.has(FONTS_FILE));
        return edits.size();
    }

    /** Adds the edit that restores the file [name], if the backup holds it. */
    private static void addEdit(
            List<SharedPreferences.Editor> edits,
            Context c,
            JSONObject files,
            String name,
            String[] keys)
            throws Exception {
        JSONObject data = files.optJSONObject(name);
        if (data != null) {
            edits.add(unpack(prefs(c, name), data, keys));
        }
    }

    /** Tells the parts of the app that keep their settings in memory to read them again. */
    private static void applyRestored(Context c, boolean withFonts) {
        PlaybackTransitionGuard.refresh(c);
        ThermalGuard.invalidate();
        ExtensionTexts.INSTANCE.load(c);
        AppFonts.restored(c, withFonts);
        PageStyles.restored(c);
        Vibes.restored(c);
        SoundFx.changed();
        SoundFx.touch();
        HomeLayout.changed();
        NowLayout.version++;
        Controls.refreshButtons();
    }

    /** The backup [json] as a code of letters and digits, which any message can carry. */
    static String encode(String json) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(bytes)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return CODE + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP | Base64.URL_SAFE);
    }

    /** The JSON of a backup from [code], which is a code or already the JSON itself. */
    static String decode(String code) throws Exception {
        // Some editors put a byte order mark in front of a file they save.
        String text = code == null ? "" : code.replace("\uFEFF", "").trim();
        if (text.startsWith("{")) {
            return text;
        }
        if (!text.startsWith(CODE)) {
            throw new IllegalArgumentException("not a code");
        }
        byte[] raw = Base64.decode(text.substring(CODE.length()), Base64.NO_WRAP | Base64.URL_SAFE);
        try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(raw))) {
            return readText(in);
        }
    }

    private static String readText(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) > 0) {
            out.write(buffer, 0, count);
            if (out.size() > MAX_SIZE) {
                throw new IllegalArgumentException("too large");
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Puts the settings on the clipboard as a code. Returns whether it worked. */
    static boolean copy(Context c) {
        try {
            ClipData clip = ClipData.newPlainText("Spotishit settings", encode(export(c)));
            c.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            return true;
        } catch (Throwable error) {
            Lang.toast(c, "Couldn't copy your settings", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    /** The text on the clipboard, or "" when there is none. */
    static String clipboard(Context c) {
        try {
            ClipData clip = c.getSystemService(ClipboardManager.class).getPrimaryClip();
            boolean empty = clip == null || clip.getItemCount() == 0;
            return empty ? "" : String.valueOf(clip.getItemAt(0).coerceToText(c));
        } catch (Throwable error) {
            return "";
        }
    }

    /** Opens the system file picker to save the settings, or to restore them from a file. */
    static void open(Context c, boolean save) {
        opener = new WeakReference<>(c);
        start(c, new Intent(c, Backup.class).putExtra("save", save));
    }

    /** Opens the system file picker to choose the file that {@link AutoBackup} keeps up to date. */
    static void chooseAuto(Context c) {
        start(c, new Intent(c, Backup.class).putExtra("auto", true));
    }

    @Override
    void openPicker() {
        if (getIntent().getBooleanExtra("auto", false)) {
            pick(newFile(AutoBackup.FILE_NAME), CHOOSE_AUTO);
        } else if (getIntent().getBooleanExtra("save", true)) {
            pick(newFile("spotishit-settings.json"), SAVE);
        } else {
            pick(existingFile(), RESTORE);
        }
    }

    @Override
    void noPicker() {
        Lang.toast(this, "No file picker available", Toast.LENGTH_LONG).show();
    }

    @Override
    void chosen(int request, Uri file, Intent answer) {
        switch (request) {
            case CHOOSE_AUTO -> {
                AutoBackup.chosen(this, file, answer.getFlags());
                finish();
            }
            case SAVE -> save(file);
            default -> restore(file);
        }
    }

    private void save(Uri file) {
        Context app = getApplicationContext();
        work(() -> {
            String message;
            try {
                byte[] settings = export(app).getBytes(StandardCharsets.UTF_8);
                AutoBackup.writeFully(app.getContentResolver(), file, settings);
                message = "Settings saved to a file";
            } catch (Throwable error) {
                message = "Couldn't save the file";
            }
            String shown = message;
            return () -> Lang.toast(app, shown, Toast.LENGTH_LONG).show();
        });
    }

    private void restore(Uri file) {
        Context app = getApplicationContext();
        work(() -> {
            String json = readBackup(app, file);
            return () -> restoreAndTell(app, json);
        });
    }

    /** The JSON of the backup in [file], or null when the file holds none. */
    private static String readBackup(Context app, Uri file) {
        try (InputStream in = app.getContentResolver().openInputStream(file)) {
            return decode(readText(in));
        } catch (Throwable error) {
            return null;
        }
    }

    /** Restores the backup [json], which is null when it could not be read. */
    private static void restoreAndTell(Context app, String json) {
        try {
            restore(app, json);
            Lang.toast(app, "Settings restored", Toast.LENGTH_LONG).show();
            Context page = opener.get();
            if (page != null) {
                SettingsRows.recreate(page);
            }
        } catch (Throwable error) {
            Lang.toast(app, "Not a Spotishit backup", Toast.LENGTH_LONG).show();
        }
    }
}
