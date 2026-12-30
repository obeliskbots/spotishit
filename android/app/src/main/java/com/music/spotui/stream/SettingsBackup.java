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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/**
 * The settings backup of {@link Backup} for the Google Drive connection, in two groups that can be
 * restored one without the other: how the app looks, and everything else.
 */
public final class SettingsBackup {
    /** The preference files that shape how the app looks. */
    private static final Set<String> LOOK_FILES = new HashSet<>(Arrays.asList(
            "spotishit_now", "spotishit_home_layout", "spotishit_themes", "spotishit_looks", "spotishit_seek_style",
            "spotishit_home_glow", "spotishit_vibes", "spotishit_fonts", "spotishit_pages"));
    /** The file that holds settings of both groups, and what the names of those for the look begin with. */
    private static final String SHARED = "settings_prefs";
    private static final String LOOK_KEYS = "spicy_lyrics_";
    /** What {@link Backup} calls the parts of the look on the page "What is included". */
    private static final Set<String> LOOK_NAMES = new HashSet<>(Arrays.asList(
            "Now Playing layout", "Home layout", "Themes", "Looks", "Font", "Seek bar", "Home glow", "Vibes", "Lyrics look", "Pages"));

    private SettingsBackup() { }

    /** The settings of one group as the text of a backup file. */
    public static String export(Context context, boolean look) throws Exception {
        JSONObject backup = new JSONObject(Backup.export(context));
        return backup.put("files", group(backup.getJSONObject("files"), look)).toString();
    }

    /** Restores one group from the backup [text]. One that cannot be read changes nothing and throws. */
    public static void restore(Context context, String text, boolean look) throws Exception {
        JSONObject saved = group(new JSONObject(Backup.decode(text)).getJSONObject("files"), look);
        JSONObject backup = new JSONObject(Backup.export(context));
        JSONObject files = backup.getJSONObject("files");
        // Where a file holds settings of both groups, the other group keeps the values of this phone.
        JSONObject others = group(files, !look);
        for (Iterator<String> names = saved.keys(); names.hasNext(); ) {
            String name = names.next();
            JSONObject values = saved.getJSONObject(name);
            JSONObject kept = others.optJSONObject(name);
            if (kept != null) for (Iterator<String> keys = kept.keys(); keys.hasNext(); ) {
                String key = keys.next();
                values.put(key, kept.get(key));
            }
            files.put(name, values);
        }
        Backup.restore(context, backup.toString());
        ThemeStore.init(context);
        LookUi.init(context);
    }

    /** A digest of one group, which stays the same while none of its settings changes. */
    public static String fingerprint(Context context, boolean look) throws Exception {
        return AutoBackup.fingerprint(new JSONObject(export(context, look)).getJSONObject("files"));
    }

    /** What one group holds, as the page "What is included" names it. */
    static List<String> names(boolean look) {
        List<String> names = new ArrayList<>(Arrays.asList(Backup.FILE_NAMES));
        names.addAll(Arrays.asList(Backup.SETTINGS_NAMES));
        names.removeIf(name -> LOOK_NAMES.contains(name) != look);
        return names;
    }

    /** The part of the preference files [files] that belongs to one group. */
    private static JSONObject group(JSONObject files, boolean look) throws Exception {
        JSONObject out = new JSONObject();
        for (Iterator<String> names = files.keys(); names.hasNext(); ) {
            String name = names.next();
            if (!name.equals(SHARED)) {
                if (LOOK_FILES.contains(name) == look) out.put(name, files.get(name));
                continue;
            }
            JSONObject all = files.getJSONObject(name);
            JSONObject values = new JSONObject();
            for (Iterator<String> keys = all.keys(); keys.hasNext(); ) {
                String key = keys.next();
                if (key.startsWith(LOOK_KEYS) == look) values.put(key, all.get(key));
            }
            out.put(name, values);
        }
        return out;
    }

    /** All values of the preference files [names], in the form a backup holds them in. */
    public static JSONObject pack(Context context, String... names) throws Exception {
        JSONObject files = new JSONObject();
        for (String name : names) files.put(name, Backup.pack(context.getSharedPreferences(name, 0).getAll(), null));
        return files;
    }

    /** Puts the values from {@link #pack} in place of those the preference files [names] hold. */
    public static void unpack(Context context, JSONObject files, String... names) throws Exception {
        for (String name : names) {
            JSONObject values = files.optJSONObject(name);
            if (values != null && values.length() > 0) Backup.unpack(context.getSharedPreferences(name, 0), values, null).commit();
        }
    }
}
