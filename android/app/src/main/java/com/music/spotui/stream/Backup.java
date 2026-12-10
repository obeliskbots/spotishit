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
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for backup. */
public final class Backup extends Activity {
    static final String CODE = "SPOTISHIT1:";
    static final String[] FILES = {"spotishit_sound", "spotishit_tune", "spotishit_controls", "spotishit_now", "spotishit_home_layout", "spotishit_themes", "spotishit_looks", "spotishit_seek_style", "spotishit_home_glow"};
    static final String[] FILE_NAMES = {"Sound, equalizer and effects", "Skip rules and song settings", "Gestures, buttons and navigation", "Now Playing layout", "Home layout", "Themes", "Looks", "Seek bar", "Home glow"};
    static final String[] SHARED = {"spicy_lyrics_", "crossfade_duration_ms", "preload_enabled"};

    static boolean shared(String key) { for (String s : SHARED) if (key.startsWith(s)) return true; return false; }

    static JSONObject pack(Map<String, ?> all, boolean filter) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (filter && !shared(e.getKey())) continue;
            Object v = e.getValue();
            JSONObject item = new JSONObject();
            if (v instanceof Boolean) item.put("t", "b").put("v", v);
            else if (v instanceof Integer) item.put("t", "i").put("v", v);
            else if (v instanceof Long) item.put("t", "l").put("v", v);
            else if (v instanceof Float) item.put("t", "f").put("v", (double) (Float) v);
            else if (v instanceof String) item.put("t", "s").put("v", v);
            else if (v instanceof Set) { JSONArray a = new JSONArray(); for (Object o : (Set<?>) v) a.put(String.valueOf(o)); item.put("t", "x").put("v", a); }
            else continue;
            out.put(e.getKey(), item);
        }
        return out;
    }

    static void unpack(SharedPreferences prefs, JSONObject data, boolean filter) throws Exception {
        SharedPreferences.Editor e = prefs.edit();
        if (filter) { for (String k : prefs.getAll().keySet()) if (shared(k)) e.remove(k); } else e.clear();
        for (Iterator<String> it = data.keys(); it.hasNext(); ) {
            String k = it.next();
            if (filter && !shared(k)) continue;
            JSONObject item = data.getJSONObject(k);
            switch (item.optString("t")) {
                case "b": e.putBoolean(k, item.getBoolean("v")); break;
                case "i": e.putInt(k, item.getInt("v")); break;
                case "l": e.putLong(k, item.getLong("v")); break;
                case "f": e.putFloat(k, (float) item.getDouble("v")); break;
                case "s": e.putString(k, item.getString("v")); break;
                case "x": { Set<String> set = new HashSet<>(); JSONArray a = item.getJSONArray("v"); for (int i = 0; i < a.length(); i++) set.add(a.getString(i)); e.putStringSet(k, set); break; }
                default: break;
            }
        }
        e.commit();
    }

    static String export(Context c) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "spotishit").put("format", 1).put("saved", System.currentTimeMillis());
        JSONObject files = new JSONObject();
        for (String name : FILES) files.put(name, pack(c.getSharedPreferences(name, 0).getAll(), false));
        files.put("settings_prefs", pack(c.getSharedPreferences("settings_prefs", 0).getAll(), true));
        root.put("files", files);
        return root.toString();
    }

    static int restore(Context c, String text) throws Exception {
        JSONObject root = new JSONObject(text);
        if (!"spotishit".equals(root.optString("app")) || root.optJSONObject("files") == null) throw new IllegalArgumentException("not a backup");
        JSONObject files = root.getJSONObject("files");
        int restored = 0;
        for (String name : FILES) {
            JSONObject data = files.optJSONObject(name);
            if (data == null) continue;
            unpack(c.getSharedPreferences(name, 0), data, false); restored++;
        }
        JSONObject shared = files.optJSONObject("settings_prefs");
        if (shared != null) { unpack(c.getSharedPreferences("settings_prefs", 0), shared, true); restored++; }
        SoundFx.changed(); SoundFx.touch(); HomeLayout.changed(); NowLayout.version++; Controls.refreshButtons();
        return restored;
    }

    static String encode(String json) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(bytes)) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
        return CODE + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP | Base64.URL_SAFE);
    }

    static String decode(String code) throws Exception {
        String text = code == null ? "" : code.trim();
        if (text.startsWith("{")) return text;
        if (!text.startsWith(CODE)) throw new IllegalArgumentException("not a code");
        byte[] raw = Base64.decode(text.substring(CODE.length()), Base64.NO_WRAP | Base64.URL_SAFE);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InflaterInputStream in = new InflaterInputStream(new java.io.ByteArrayInputStream(raw))) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) > 0) { out.write(buffer, 0, n); if (out.size() > 8 * 1024 * 1024) throw new IllegalArgumentException("too large"); }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static void copy(Context c) {
        try {
            ClipboardManager board = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            board.setPrimaryClip(ClipData.newPlainText("Spotishit settings", encode(export(c))));
            Lang.toast(c, "Settings code copied. Paste it on another phone to use the same setup.", Toast.LENGTH_LONG).show();
        } catch (Throwable error) {
            Lang.toast(c, "Couldn't copy your settings", Toast.LENGTH_SHORT).show();
        }
    }

    static String clipboard(Context c) {
        try {
            ClipboardManager board = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = board.getPrimaryClip();
            return clip == null || clip.getItemCount() == 0 ? "" : String.valueOf(clip.getItemAt(0).coerceToText(c));
        } catch (Throwable error) { return ""; }
    }

    static void open(Context c, boolean save) {
        Intent intent = new Intent(c, Backup.class).putExtra("save", save);
        if (!(c instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(intent);
    }

    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) return;
        boolean save = getIntent().getBooleanExtra("save", true);
        Intent intent = new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(save ? "application/json" : "*/*");
        if (save) intent.putExtra(Intent.EXTRA_TITLE, "spotishit-settings.json");
        try { startActivityForResult(intent, save ? 1 : 2); } catch (Throwable error) { Lang.toast(this, "No file picker is available on this phone", Toast.LENGTH_LONG).show(); finish(); }
    }

    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri uri = data == null ? null : data.getData();
        if (result == RESULT_OK && uri != null) {
            try {
                if (request == 1) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) { out.write(export(this).getBytes(StandardCharsets.UTF_8)); }
                    Lang.toast(this, "Settings saved to a file", Toast.LENGTH_LONG).show();
                } else {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = in.read(buffer)) > 0) { bytes.write(buffer, 0, n); if (bytes.size() > 8 * 1024 * 1024) throw new IllegalArgumentException("too large"); }
                    }
                    restore(this, decode(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
                    Lang.toast(this, "Settings restored. Restart Spotishit to see every change.", Toast.LENGTH_LONG).show();
                }
            } catch (Throwable error) {
                Lang.toast(this, request == 1 ? "Couldn't save the file" : "That file isn't a Spotishit settings backup", Toast.LENGTH_LONG).show();
            }
        }
        finish();
    }
}
