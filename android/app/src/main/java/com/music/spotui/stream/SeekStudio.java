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
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.SeekBar;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/**
 * Reads and changes the seek bar style for the Customize editor: the ready-made styles, styles
 * saved by earlier versions, each setting of the listener's own style, and Classic Winamp skins.
 * It also draws still pictures of a style. The styles themselves live in {@link SeekStyle}.
 */
public final class SeekStudio {
    private static final String SAVED = "saved";
    private static final float EXAMPLE = .42f;

    /** Settings of a style, for {@link #value} and {@link #set}. */
    public static final int MODE = SeekStyle.MODE, HEIGHT = SeekStyle.HEIGHT, DENSITY = SeekStyle.DENSITY,
        OPACITY = SeekStyle.OPACITY, HANDLE = SeekStyle.HANDLE, SIZE = SeekStyle.SIZE, COLOR = SeekStyle.COLOR,
        END_COLOR = SeekStyle.END_COLOR, END_DOT = SeekStyle.END_DOT;
    /** The track shape that has no marks, so the mark count does not apply. */
    public static final int LINE = SeekStyle.LINE;
    /** The handle shape that draws nothing, so the handle size does not apply. */
    public static final int NO_HANDLE = SeekStyle.NONE;

    private SeekStudio() { }

    /** Receives the result of {@link #importSkin}: [apply] makes the skin the style, or [error] says why it failed. */
    public interface SkinResult { void done(Runnable apply, String error); }

    /** Names of the track shapes, in the order of the {@link #MODE} values. */
    public static String[] modes() { return SeekStyle.MODES.clone(); }

    /** Names of the handle shapes, in the order of the {@link #HANDLE} values. */
    public static String[] handles() { return SeekStyle.HANDLES.clone(); }

    /** Names of the played colours, in the order of the {@link #COLOR} values. */
    public static String[] colours() { return SeekStyle.COLORS.clone(); }

    /** Draws colour [index] of {@link #colours}; 0 is the theme accent, drawn as [accent]. */
    public static int colour(int index, int accent) {
        return index <= 0 || index >= SeekStyle.PALETTE.length ? accent : SeekStyle.PALETTE[index];
    }

    /** The number of ready-made seek bar styles. */
    public static int presetCount() { return SeekStyle.PRESETS.length; }

    /** The name of ready-made style [index]. */
    public static String presetName(int index) { return SeekStyle.PRESETS[index].name; }

    /** The ready-made style in use, or -1 when the listener's own style or a skin is in use. */
    public static int presetInUse() {
        SeekStyle.Style current = SeekStyle.current();
        if (current.skin != null) return -1;
        for (int i = 0; i < SeekStyle.PRESETS.length; i++) {
            SeekStyle.Style preset = SeekStyle.PRESETS[i];
            if (preset.name.equals(current.name) && java.util.Arrays.equals(preset.v, current.v)) return i;
        }
        return -1;
    }

    /** Makes ready-made style [index] the seek bar style. */
    public static void applyPreset(Context c, int index) {
        if (index < 0 || index >= SeekStyle.PRESETS.length) return;
        SeekStyle.Style preset = SeekStyle.PRESETS[index];
        SeekStyle.apply(c, preset.copy(preset.name));
    }

    /**
     * Makes ready-made style [index] the seek bar style in the theme's accent colour, for a premade
     * design whose colours belong together. A white style and one that runs between two different
     * colours (Prism) keep their own.
     */
    public static void applyInAccent(Context c, int index) {
        if (index < 0 || index >= SeekStyle.PRESETS.length) return;
        SeekStyle.Style style = SeekStyle.PRESETS[index].copy(SeekStyle.PRESETS[index].name);
        boolean ownColour = style.v[COLOR] == 1 || style.name.equals("Prism");
        if (!ownColour) {
            style.set(COLOR, 0);
            style.set(END_COLOR, 0);
        }
        SeekStyle.apply(c, style);
    }

    /** A still drawing of ready-made style [index], or of the style in use when [index] is -1. */
    public static View styleView(Context c, int index) { return styleView(c, index, EXAMPLE); }

    /** Like {@link #styleView(Context, int)}, with the handle at [position] from 0 to 1. */
    public static View styleView(Context c, int index, float position) {
        SeekStyle.Style style = index < 0 || index >= SeekStyle.PRESETS.length ? SeekStyle.current() : SeekStyle.PRESETS[index];
        Preview view = new Preview(c, style);
        view.setPosition(position);
        return view;
    }

    /** Moves the handle of a view made by {@link #styleView} to [position] from 0 to 1. */
    public static void setPosition(View view, float position) {
        if (view instanceof Preview) ((Preview) view).setPosition(position);
    }

    /** The name of the style in use. */
    public static String styleName() { return SeekStyle.current().name; }

    /** True when the style in use is an imported skin, which has no settings of its own. */
    public static boolean skin() { return SeekStyle.current().skin != null; }

    /** Setting [key] of the style in use. */
    public static int value(int key) { return SeekStyle.current().v[key]; }

    /**
     * Changes setting [key] of the style in use to [value]. The result is the listener's own style
     * (named Custom), and a skin gives way to the plain style it was drawn over.
     */
    public static void set(Context c, int key, int value) {
        SeekStyle.Style current = SeekStyle.current();
        if (current.skin == null && current.v[key] == value) return;
        boolean named = current.skin != null || presetInUse() >= 0;
        SeekStyle.Style next = current.copy(named ? "Custom" : current.name);
        next.skin = null;
        next.set(key, value);
        SeekStyle.apply(c, next);
    }

    /** The stored seek bar style as text, so the Customize editor can put it back. */
    public static String state(Context c) { return SeekStyle.prefs(c).getString("active", ""); }

    /** Puts back a style returned by {@link #state}. */
    public static void restore(Context c, String state) {
        if (state == null || state.equals(state(c))) return;
        SeekStyle.Style style = SeekStyle.DEFAULT;
        try { if (!state.isEmpty()) style = SeekStyle.parse(new org.json.JSONObject(state)); } catch (Exception ignored) { }
        SeekStyle.apply(c, style);
        if (state.isEmpty()) SeekStyle.prefs(c).edit().remove("active").apply();
    }

    // ---- Styles saved by earlier versions --------------------------------------------------------

    /** The number of styles the listener saved with the old seek bar studio. */
    public static int savedCount(Context c) { return saved(c).size(); }

    /** The name of saved style [index]. */
    public static String savedName(Context c, int index) { return saved(c).get(index).name; }

    /** The saved style in use, or -1. */
    public static int savedInUse(Context c) {
        SeekStyle.Style current = SeekStyle.current();
        List<SeekStyle.Style> styles = saved(c);
        for (int i = 0; i < styles.size(); i++) {
            SeekStyle.Style style = styles.get(i);
            boolean sameSkin = style.skin == null ? current.skin == null : current.skin != null && style.skin.encoded.equals(current.skin.encoded);
            if (style.name.equals(current.name) && java.util.Arrays.equals(style.v, current.v) && sameSkin) return i;
        }
        return -1;
    }

    /** Makes saved style [index] the seek bar style. */
    public static void applySaved(Context c, int index) {
        List<SeekStyle.Style> styles = saved(c);
        if (index < 0 || index >= styles.size()) return;
        SeekStyle.apply(c, styles.get(index));
    }

    /** A still drawing of saved style [index]. */
    public static View savedView(Context c, int index) {
        List<SeekStyle.Style> styles = saved(c);
        Preview view = new Preview(c, index >= 0 && index < styles.size() ? styles.get(index) : SeekStyle.current());
        view.setPosition(EXAMPLE);
        return view;
    }

    private static List<SeekStyle.Style> saved(Context c) {
        List<SeekStyle.Style> list = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(SeekStyle.prefs(c).getString(SAVED, "[]"));
            for (int i = 0; i < data.length() && i < 32; i++) list.add(SeekStyle.parse(data.getJSONObject(i)));
        } catch (Exception ignored) { }
        return list;
    }

    // ---- Winamp skins ----------------------------------------------------------------------------

    /** Opens the Winamp Skin Museum in the browser, where Classic skins can be downloaded. */
    public static void browseSkins(Context c) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://skins.webamp.org/"));
            if (!(c instanceof android.app.Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(intent);
        } catch (RuntimeException unavailable) {
            SettingsRows.toast(c, "Could not open the Skin Museum");
        }
    }

    /**
     * Reads the position bar of a Classic Winamp skin (a .wsz file) from [uri] on a background
     * thread. [result] runs on the main thread with an action that applies it, or with an error.
     */
    public static void importSkin(Context c, Uri uri, SkinResult result) {
        Context app = c.getApplicationContext();
        new Thread(() -> {
            SeekStyle.Style imported = null;
            String error = null;
            try (InputStream input = app.getContentResolver().openInputStream(uri)) {
                SeekSkin skin = SeekSkin.importArchive(input);
                imported = SeekStyle.DEFAULT.copy(skinName(app, uri));
                imported.skin = skin;
            } catch (java.io.IOException invalid) {
                error = invalid.getMessage();
            } catch (RuntimeException invalid) {
                error = "Could not read the skin";
            }
            final SeekStyle.Style style = imported;
            final String failure = style == null ? (error == null ? "Could not read the skin" : error) : null;
            new Handler(Looper.getMainLooper()).post(() ->
                    result.done(style == null ? null : () -> SeekStyle.apply(app, style), failure));
        }, "Spotishit-seek-skin").start();
    }

    private static String skinName(Context c, Uri uri) {
        try (Cursor cursor = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0).replaceFirst("(?i)\\.(wsz|zip)$", "").replaceAll("\\p{Cntrl}", "").trim();
                if (!name.isEmpty()) return name;
            }
        } catch (RuntimeException ignored) { }
        return "Imported skin";
    }

    /** A still seek bar drawn in a given style, with its handle at a chosen position. */
    private static final class Preview extends SeekBar {
        final SeekStyle.Painter painter = new SeekStyle.Painter();
        final SeekStyle.Style style;

        Preview(Context c, SeekStyle.Style initial) {
            super(c);
            style = initial;
            setMax(1000);
            int side = Math.round(15 * c.getResources().getDisplayMetrics().density);
            setPadding(side, 0, side, 0);
            setBackground(null);
            setFocusable(false);
            setEnabled(false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setPosition(float position) {
            int next = Math.round(Math.max(0f, Math.min(1f, position)) * 1000);
            if (next != getProgress()) { setProgress(next); invalidate(); }
        }

        @Override protected synchronized void onDraw(Canvas canvas) {
            float width = getWidth() - getPaddingLeft() - getPaddingRight();
            float dp = getResources().getDisplayMetrics().density, position = getProgress() / 1000f;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            int saved = canvas.save();
            canvas.translate(getPaddingLeft(), 0);
            painter.track(canvas, style, width, getHeight() / 2f, position, dp, rtl);
            painter.thumb(canvas, style, width * (rtl ? 1 - position : position), getHeight() / 2f, dp, false);
            canvas.restoreToCount(saved);
        }
    }
}
