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

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/** Framework component for seek studio. */
public final class SeekStudio {
    private static final String PAGE = "Seek bar";
    private static final String SAVED = "saved";
    private static final float EXAMPLE = .42f;
    private static final String[] PRESET_NAMES = presetNames();
    private final Context context;
    private final Dialog dialog;
    private SeekStyle.Style draft;
    private LinearLayout controls;
    private LinearLayout savedChips;
    private LinearLayout presets;
    private TextView name;
    private TextView customize;
    private TextView importButton;
    private ActivityResultLauncher<String[]> picker;
    private boolean importing;
    private Preview preview;
    private boolean editing;

    private SeekStudio(Context c) {
        context = c;
        SeekStyle.Style applied = SeekStyle.current();
        draft = applied.copy(applied.name);
        dialog = new Dialog(c, android.R.style.Theme_Material_NoActionBar);
    }

    public static void open(Context c) { new SeekStudio(c).show(); }

    public static String summary() { return SeekStyle.current().name; }

    /** A still preview of the current seek bar style, for the Settings home. */
    static View preview(Context c) { return new Preview(c, SeekStyle.current(), false); }

    public static void open(Context c, Runnable applied) {
        SeekStudio studio = new SeekStudio(c);
        studio.onApply = applied;
        studio.show();
    }

    private Runnable onApply = () -> { };

    private static int dp(Context c, float n) { return SoundSettings.dp(c, n); }
    private static LinearLayout column(Context c) { LinearLayout view = new LinearLayout(c); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private static TextView label(Context c, String text, int size, int weight, int color) { return SoundSettings.label(c, text, size, weight, color); }

    private static TextView button(Context c, String text, boolean main, Runnable action) {
        int fill = main ? SoundSettings.brand() : SoundSettings.raised();
        TextView button = label(c, text, 14, 1, main ? SoundSettings.ink(fill) : SoundSettings.text());
        button.setGravity(Gravity.CENTER); button.setMinHeight(dp(c, 48)); button.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25ffffff), SoundSettings.shape(c, fill, 23), null));
        button.setFocusable(true); button.setOnClickListener(v -> action.run());
        return button;
    }

    private void show() {
        Context c = context;
        LinearLayout root = column(c);
        root.setBackgroundColor(SoundSettings.background());
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        LinearLayout toolbar = new LinearLayout(c); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6)); toolbar.setBackgroundColor(SoundSettings.surface());
        toolbar.addView(button(c, "Cancel", false, dialog::dismiss));
        TextView title = label(c, PAGE, 18, 2, SoundSettings.text()); title.setGravity(Gravity.CENTER);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, dp(c, 52), 1));
        toolbar.addView(button(c, "Apply", true, () -> {
            if (SeekStyle.apply(context, draft)) { dialog.dismiss(); onApply.run(); }
            else SoundSettings.toast(context, "Could not save the seek bar");
        }));
        root.addView(toolbar);
        ScrollView scroll = new ScrollView(c); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column(c); body.setPadding(0, 0, 0, dp(c, 24)); scroll.addView(body);
        LinearLayout hero = SoundSettings.card(c, root);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{ThemeStore.map(ThemeStore.DEFAULT[3]), SoundSettings.surface()});
        fill.setCornerRadius(dp(c, 22)); hero.setBackground(fill);
        name = label(c, draft.name, 20, 2, SoundSettings.text()); hero.addView(name);
        preview = new Preview(c, draft, true);
        hero.addView(preview, new LinearLayout.LayoutParams(-1, dp(c, 54)));
        LinearLayout clock = new LinearLayout(c); clock.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        TextView elapsed = label(c, "1:19", 12, 0, SoundSettings.muted());
        clock.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1)); clock.addView(label(c, "3:07", 12, 0, SoundSettings.muted()));
        hero.addView(clock);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        preview.onChange = () -> Lang.setText(elapsed, Tune.clock(Math.round(preview.getProgress() * 1870f)));

        SoundSettings.group(c, body, "Presets");
        presets = SoundSettings.chips(c, body, PRESET_NAMES, -1, this::pickPreset, null);
        savedChips = column(c); body.addView(savedChips);
        SoundSettings.group(c, body, "Winamp skins");
        SoundSettings.navRow(c, body, -1, "Browse skins", "Winamp Skin Museum", this::browseSkins);
        importButton = SoundSettings.navRow(c, body, -1, "Import skin", "Choose a Classic .wsz file", this::chooseSkin);
        customize = button(c, "Customize", false, () -> {
            editing = !editing;
            buildControls();
        });
        LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(-1, -2);
        spacer.setMargins(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 4));
        body.addView(customize, spacer);
        controls = column(c); body.addView(controls);
        refresh();
        dialog.setContentView(root);
        dialog.setOnDismissListener(closed -> unregisterPicker());
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(dialog.getWindow(), false);
        dialog.getWindow().setStatusBarColor(SoundSettings.surface());
        dialog.getWindow().setNavigationBarColor(SoundSettings.background());
        dialog.show(); dialog.getWindow().setLayout(-1, -1); root.requestApplyInsets();
    }

    private static String[] presetNames() {
        String[] names = new String[SeekStyle.PRESETS.length];
        for (int i = 0; i < names.length; i++) names[i] = SeekStyle.PRESETS[i].name;
        return names;
    }

    private void pickPreset(int at) {
        SeekStyle.Style style = SeekStyle.PRESETS[at];
        draft = style.copy(style.name);
        refresh();
    }

    private void refresh() {
        updatePreview();
        int selected = -1;
        for (int i = 0; i < SeekStyle.PRESETS.length; i++) {
            SeekStyle.Style preset = SeekStyle.PRESETS[i];
            if (draft.skin == null && preset.name.equals(draft.name) && java.util.Arrays.equals(preset.v, draft.v)) selected = i;
        }
        SoundSettings.fillChips(context, presets, PRESET_NAMES, selected, this::pickPreset, null);
        savedChips.removeAllViews();
        List<SeekStyle.Style> styles = saved();
        if (!styles.isEmpty()) {
            SoundSettings.group(context, savedChips, "Saved styles");
            String[] names = new String[styles.size()];
            int at = -1;
            for (int i = 0; i < names.length; i++) {
                SeekStyle.Style style = styles.get(i); names[i] = style.name;
                if (style.name.equals(draft.name) && java.util.Arrays.equals(style.v, draft.v)) at = i;
            }
            SoundSettings.chips(context, savedChips, names, at, i -> { draft = styles.get(i).copy(names[i]); refresh(); }, i ->
                    SoundSettings.confirm(context, "Delete saved style?", names[i], "Delete", () -> { styles.remove(i); persist(styles); refresh(); }));
        }
        buildControls();
    }

    private void buildControls() {
        Lang.setText(customize, editing ? "Hide customization" : "Customize");
        controls.removeAllViews();
        customize.setVisibility(draft.skin == null ? View.VISIBLE : View.GONE);
        if (draft.skin != null) {
            saveButton("Save imported style");
            return;
        }
        if (!editing) return;
        SoundSettings.group(context, controls, "Track");
        choices("Shape", SeekStyle.MODES, SeekStyle.MODE);
        slider("Thickness", SeekStyle.HEIGHT, 2, 22, " dp");
        if (draft.v[SeekStyle.MODE] != SeekStyle.LINE) slider("Mark count", SeekStyle.DENSITY, 10, 64, "");
        slider("Inactive opacity", SeekStyle.OPACITY, 15, 85, "%");
        SoundSettings.switchRow(context, controls, -1, "End marker", "", draft.v[SeekStyle.END_DOT] != 0,
                (button, on) -> change(SeekStyle.END_DOT, on ? 1 : 0));
        SoundSettings.group(context, controls, "Handle");
        choices("Shape", SeekStyle.HANDLES, SeekStyle.HANDLE);
        if (draft.v[SeekStyle.HANDLE] != SeekStyle.NONE) slider("Handle size", SeekStyle.SIZE, 6, 24, " dp");
        SoundSettings.group(context, controls, "Colors");
        choices("Played color", SeekStyle.COLORS, SeekStyle.COLOR);
        String[] ends = new String[SeekStyle.COLORS.length + 1];
        ends[0] = "Solid";
        System.arraycopy(SeekStyle.COLORS, 0, ends, 1, SeekStyle.COLORS.length);
        choices("Gradient end color", ends, SeekStyle.END_COLOR);
        saveButton("Save custom style");
    }

    private void saveButton(String title) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 4));
        controls.addView(button(context, title, false, this::saveName), params);
    }

    private void browseSkins() {
        try { context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://skins.webamp.org/"))); }
        catch (RuntimeException unavailable) { SoundSettings.toast(context, "Could not open the Skin Museum"); }
    }

    private void chooseSkin() {
        if (picker != null || importing) return;
        Context owner = context;
        while (owner instanceof ContextWrapper && !(owner instanceof ComponentActivity)) owner = ((ContextWrapper) owner).getBaseContext();
        try {
            ComponentActivity activity = (ComponentActivity) owner;
            picker = activity.getActivityResultRegistry().register("spotishit-seek-skin-" + System.nanoTime(),
                    new ActivityResultContracts.OpenDocument(), this::receivedSkin);
            picker.launch(new String[]{"*/*"});
        } catch (RuntimeException unavailable) {
            unregisterPicker();
            SoundSettings.toast(context, "Could not open the file picker");
        }
    }

    private void unregisterPicker() {
        if (picker != null) { picker.unregister(); picker = null; }
    }

    private void receivedSkin(Uri uri) {
        unregisterPicker();
        if (uri == null || !dialog.isShowing()) return;
        importing = true;
        Lang.setText(importButton, "Reading skin…");
        new Thread(() -> {
            SeekStyle.Style imported = null;
            String error = null;
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                SeekSkin skin = SeekSkin.importArchive(input);
                imported = SeekStyle.DEFAULT.copy(skinName(uri));
                imported.skin = skin;
            } catch (java.io.IOException invalid) { error = invalid.getMessage(); }
            catch (RuntimeException invalid) { error = "Could not read the skin"; }
            final SeekStyle.Style result = imported;
            final String feedback = error;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (!dialog.isShowing()) return;
                importing = false;
                Lang.setText(importButton, "Choose a Classic .wsz file");
                if (result == null) { SoundSettings.toast(context, feedback == null ? "Could not read the skin" : feedback); return; }
                draft = result;
                refresh();
            });
        }, "Spotishit-seek-skin").start();
    }

    private String skinName(Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0).replaceFirst("(?i)\\.(wsz|zip)$", "").replaceAll("\\p{Cntrl}", "").trim();
                if (!name.isEmpty()) return name;
            }
        } catch (RuntimeException ignored) { }
        return "Imported skin";
    }

    private void choices(String title, String[] names, int key) {
        TextView heading = label(context, title, 13, 1, SoundSettings.muted());
        heading.setPadding(dp(context, 20), dp(context, 8), 0, dp(context, 4)); controls.addView(heading);
        SoundSettings.chips(context, controls, names, draft.v[key], at -> {
            change(key, at);
            buildControls();
        }, null);
    }

    private void slider(String title, int key, int min, int max, String suffix) {
        SoundSettings.slider(context, controls, -1, title, max - min, draft.v[key] - min, value -> (value + min) + suffix,
                (value, user) -> { if (user) change(key, value + min); }, null);
    }

    private void change(int key, int value) {
        if (java.util.Arrays.asList(PRESET_NAMES).contains(draft.name)) {
            draft = draft.copy("Custom");
            SoundSettings.fillChips(context, presets, PRESET_NAMES, -1, this::pickPreset, null);
        }
        draft.set(key, value);
        updatePreview();
    }

    private void updatePreview() { Lang.setText(name, draft.name); preview.style = draft; preview.invalidate(); }

    private List<SeekStyle.Style> saved() {
        List<SeekStyle.Style> list = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(SeekStyle.prefs(context).getString(SAVED, "[]"));
            for (int i = 0; i < data.length() && i < 32; i++) list.add(SeekStyle.parse(data.getJSONObject(i)));
        } catch (Exception ignored) { }
        return list;
    }

    private boolean persist(List<SeekStyle.Style> styles) {
        JSONArray data = new JSONArray();
        for (SeekStyle.Style style : styles) data.put(style.json());
        return SeekStyle.prefs(context).edit().putString(SAVED, data.toString()).commit();
    }

    private void saveName() {
        EditText input = new EditText(context);
        input.setSingleLine(); input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        input.setText(draft.name); input.setSelectAllOnFocus(true);
        LinearLayout box = column(context); box.setPadding(dp(context, 20), 0, dp(context, 20), 0); box.addView(input);
        AlertDialog prompt = Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(context), draft.skin == null ? "Save custom style" : "Save imported style").setView(box), "Cancel", null), "Save", null).create();
        prompt.show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty() || java.util.Arrays.asList(PRESET_NAMES).stream().anyMatch(n -> n.equalsIgnoreCase(value))) {
                input.setError(Lang.view("Choose a different name")); return;
            }
            List<SeekStyle.Style> styles = saved();
            SeekStyle.Style next = draft.copy(value);
            int existing = -1;
            for (int i = 0; i < styles.size(); i++) if (styles.get(i).name.equalsIgnoreCase(value)) existing = i;
            if (existing >= 0) styles.set(existing, next);
            else if (styles.size() < 32) styles.add(next);
            else { input.setError(Lang.view("Delete a saved style first")); return; }
            if (!persist(styles)) { input.setError(Lang.view("Could not save the style")); return; }
            draft = next; refresh(); prompt.dismiss();
        });
    }

    private static final class Preview extends SeekBar {
        final SeekStyle.Painter painter = new SeekStyle.Painter();
        SeekStyle.Style style;
        Runnable onChange = () -> { };

        Preview(Context c, SeekStyle.Style initial, boolean interactive) {
            super(c);
            style = initial;
            setMax(100); setProgress(Math.round(EXAMPLE * 100));
            setPadding(dp(c, 15), 0, dp(c, 15), 0);
            setBackground(null);
            setFocusable(interactive); setEnabled(interactive);
            Lang.describe(this, "Preview position");
            if (!interactive) setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) { onChange.run(); invalidate(); }
                public void onStartTrackingTouch(SeekBar bar) { }
                public void onStopTrackingTouch(SeekBar bar) { }
            });
        }

        @Override protected synchronized void onDraw(Canvas canvas) {
            float width = getWidth() - getPaddingLeft() - getPaddingRight();
            float dp = getResources().getDisplayMetrics().density, position = getProgress() / 100f;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            int saved = canvas.save();
            canvas.translate(getPaddingLeft(), 0);
            painter.track(canvas, style, width, getHeight() / 2f, position, dp, rtl);
            painter.thumb(canvas, style, width * (rtl ? 1 - position : position), getHeight() / 2f, dp, isPressed());
            canvas.restoreToCount(saved);
        }
    }
}
