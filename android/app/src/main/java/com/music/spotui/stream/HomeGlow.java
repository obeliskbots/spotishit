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

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/**
 * Stores and edits the color of the mobile Home background. The editor opens full screen like the
 * other studios: a live preview of the Home header, preset swatches, and a custom color made from
 * separate hue, saturation and brightness controls. Nothing changes on Home until Done is pressed.
 */
public final class HomeGlow {
    public static final String PREFS = "spotishit_home_glow", KEY = "color";
    public static final int DEFAULT = 0xff7a1428;
    /** A Home without a glow: the plain page background from top to bottom. */
    public static final int DARK = 0xff182225;
    private static final int[] COLORS = {
        DEFAULT, 0xff9a1f3c, 0xff8c2f5e, 0xff7d1f86, 0xff714292, 0xff3b3f9a,
        0xff185d89, 0xff2a6db0, 0xff0f6f7f, 0xff176b63, 0xff3f7a2a, 0xff876027,
        0xff8a4a22, 0xff9a3a1f, 0xff555c70, 0xff3a3a3a, DARK,
    };

    private final Context context;
    private final Dialog dialog;
    private final Runnable onDone;
    private int draft;
    private boolean syncing;
    private View preview;
    private SwatchGrid swatches;
    private ThemePicker picker;
    private final SeekBar[] sliders = new SeekBar[3];
    private final TextView[] values = new TextView[3];

    private HomeGlow(Context c, Runnable onDone) {
        context = c;
        this.onDone = onDone;
        draft = color(c);
        dialog = new Dialog(c, android.R.style.Theme_Material_NoActionBar);
    }

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, 0); }
    public static int color(Context c) { return prefs(c).getInt(KEY, DEFAULT); }

    /** Opens the Home glow editor from Settings > Appearance. */
    static void page(Context c, SoundSettings.Host host) { new HomeGlow(c, () -> { }).show(); }

    /** Short description for the Home glow row in Settings > Appearance. */
    static String summary(Context c) {
        int value = color(c);
        if (value == DARK) return "Dark, no glow";
        for (int preset : COLORS) if (preset == value) return "Preset";
        return "Your own color";
    }

    private int dp(float v) { return SoundSettings.dp(context, v); }

    private TextView button(String text, boolean main, Runnable action) {
        int fill = main ? SoundSettings.brand() : SoundSettings.raised();
        TextView view = SoundSettings.label(context, text, 14, 1, main ? SoundSettings.ink(fill) : SoundSettings.text());
        view.setGravity(Gravity.CENTER); view.setMinHeight(dp(48)); view.setPadding(dp(18), 0, dp(18), 0);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25ffffff), SoundSettings.shape(context, fill, 23), null));
        view.setFocusable(true); view.setOnClickListener(v -> action.run());
        return view;
    }

    private void show() {
        Context c = context;
        LinearLayout root = new LinearLayout(c); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SoundSettings.background());
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        LinearLayout toolbar = new LinearLayout(c); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(6)); toolbar.setBackgroundColor(SoundSettings.surface());
        toolbar.addView(button("Cancel", false, dialog::dismiss));
        TextView title = SoundSettings.label(c, "Home glow", 18, 2, SoundSettings.text()); title.setGravity(Gravity.CENTER);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, dp(52), 1));
        toolbar.addView(button("Done", true, this::done));
        root.addView(toolbar);

        preview = new View(c);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(176));
        pp.setMargins(dp(16), dp(14), dp(16), dp(6));
        FrameLayout hero = new FrameLayout(c);
        hero.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        hero.addView(mockHeader(), new FrameLayout.LayoutParams(-1, -1));
        hero.setClipToOutline(true); hero.setBackground(SoundSettings.shape(c, SoundSettings.surface(), 22));
        root.addView(hero, pp);

        ScrollView scroll = new ScrollView(c); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(c); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(0, 0, 0, dp(28));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        SoundSettings.group(c, body, "Presets");
        swatches = new SwatchGrid(c, dp(48), dp(12));
        swatches.setPadding(dp(20), dp(4), dp(20), dp(8));
        body.addView(swatches, new LinearLayout.LayoutParams(-1, -2));

        SoundSettings.group(c, body, "Create your own");
        LinearLayout pickerCard = SoundSettings.card(c, body);
        picker = new ThemePicker(c, draft, value -> { if (!syncing) { draft = value; refresh(false); } });
        pickerCard.addView(picker, new LinearLayout.LayoutParams(-1, dp(190)));
        String[] names = {"Hue", "Saturation", "Brightness"};
        for (int i = 0; i < 3; i++) body.addView(slider(i, names[i]));

        refresh(true);
        dialog.setContentView(root);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(dialog.getWindow(), false);
        dialog.getWindow().setStatusBarColor(SoundSettings.surface());
        dialog.getWindow().setNavigationBarColor(SoundSettings.background());
        dialog.show(); dialog.getWindow().setLayout(-1, -1); root.requestApplyInsets();
    }

    /** A small picture of the top of Home (greeting, avatar and filter pills) drawn over the glow. */
    private View mockHeader() {
        Context c = context;
        LinearLayout column = new LinearLayout(c); column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(18), dp(22), dp(18), dp(14));
        LinearLayout top = new LinearLayout(c); top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(SoundSettings.label(c, "Good evening", 22, 2, 0xffffffff), new LinearLayout.LayoutParams(0, -2, 1));
        View avatar = new View(c); GradientDrawable dot = new GradientDrawable(); dot.setShape(GradientDrawable.OVAL); dot.setColor(0x55ffffff);
        avatar.setBackground(dot); top.addView(avatar, new LinearLayout.LayoutParams(dp(30), dp(30)));
        column.addView(top);
        LinearLayout pills = new LinearLayout(c);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.topMargin = dp(16);
        String[] labels = {"All", "Music", "Podcasts"};
        for (int i = 0; i < labels.length; i++) {
            TextView pill = SoundSettings.label(c, labels[i], 13, 1, i == 0 ? 0xff101418 : 0xffffffff);
            pill.setPadding(dp(14), dp(6), dp(14), dp(6));
            pill.setBackground(SoundSettings.shape(c, i == 0 ? SoundSettings.brand() : 0x33ffffff, 16));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2); lp.rightMargin = dp(8);
            pills.addView(pill, lp);
        }
        column.addView(pills, rp);
        LinearLayout tiles = new LinearLayout(c);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(40)); tp.topMargin = dp(14);
        for (int i = 0; i < 2; i++) {
            View tile = new View(c); tile.setBackground(SoundSettings.shape(c, 0x26ffffff, 6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1); if (i == 0) lp.rightMargin = dp(8);
            tiles.addView(tile, lp);
        }
        column.addView(tiles, tp);
        column.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return column;
    }

    private View slider(int part, String name) {
        Context c = context;
        LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(14), dp(18), dp(10));
        card.setBackground(SoundSettings.shape(c, SoundSettings.surface(), 18));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2); cp.setMargins(dp(16), dp(10), dp(16), 0);
        card.setLayoutParams(cp);
        LinearLayout line = new LinearLayout(c); line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(SoundSettings.label(c, name, 15, 1, SoundSettings.text()), new LinearLayout.LayoutParams(0, -2, 1));
        values[part] = SoundSettings.label(c, "", 14, 1, SoundSettings.muted());
        line.addView(values[part]);
        card.addView(line);
        SeekBar bar = new SeekBar(c); sliders[part] = bar;
        bar.setMax(part == 0 ? 360 : 100);
        bar.setThumbTintList(ColorStateList.valueOf(0xffffffff));
        bar.setSplitTrack(false);
        bar.setMinHeight(dp(12)); bar.setMaxHeight(dp(12));
        Lang.describe(bar, "Glow " + name.toLowerCase(Locale.ROOT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (!user || syncing) return;
                picker.setComponent(part, part == 0 ? value : value / 100f);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(40)); bp.topMargin = dp(4);
        card.addView(bar, bp);
        return card;
    }

    /** Redraws the preview, the swatches and the sliders for the draft color. */
    private void refresh(boolean movePicker) {
        syncing = true;
        if (movePicker) picker.setColor(draft);
        int top = draft == DARK ? SoundSettings.background() : draft;
        int middle = draft == DARK ? SoundSettings.background() : blend(draft, SoundSettings.background(), 0.48f);
        GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, middle, SoundSettings.background()});
        glow.setCornerRadius(dp(22));
        preview.setBackground(glow);

        float[] hsv = new float[3]; Color.colorToHSV(draft, hsv);
        sliders[0].setProgress(Math.round(hsv[0])); sliders[1].setProgress(Math.round(hsv[1] * 100)); sliders[2].setProgress(Math.round(hsv[2] * 100));
        Lang.setText(values[0], Math.round(hsv[0]) + "°");
        Lang.setText(values[1], Math.round(hsv[1] * 100) + "%");
        Lang.setText(values[2], Math.round(hsv[2] * 100) + "%");
        int[] rainbow = new int[7];
        for (int i = 0; i < rainbow.length; i++) rainbow[i] = Color.HSVToColor(new float[]{i * 60f, 1f, 1f});
        track(sliders[0], rainbow);
        track(sliders[1], new int[]{Color.HSVToColor(new float[]{hsv[0], 0f, Math.max(0.35f, hsv[2])}), Color.HSVToColor(new float[]{hsv[0], 1f, Math.max(0.35f, hsv[2])})});
        track(sliders[2], new int[]{0xff000000, Color.HSVToColor(new float[]{hsv[0], hsv[1], 1f})});

        swatches.removeAllViews();
        for (int i = 0; i < COLORS.length; i++) swatches.addView(swatch(COLORS[i], i), new android.view.ViewGroup.LayoutParams(dp(48), dp(48)));
        syncing = false;
    }

    private void track(SeekBar bar, int[] colors) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        d.setCornerRadius(dp(6));
        bar.setProgressDrawable(d);
    }

    private View swatch(int value, int index) {
        Context c = context;
        FrameLayout frame = new FrameLayout(c);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                value == DARK ? new int[]{SoundSettings.background(), SoundSettings.background()} : new int[]{value, blend(value, SoundSettings.background(), 0.55f)});
        fill.setShape(GradientDrawable.OVAL);
        boolean on = value == draft;
        if (on) fill.setStroke(dp(3), 0xffffffff);
        else if (value == DARK) fill.setStroke(Math.max(1, dp(1)), 0x55ffffff);
        frame.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), fill, null));
        if (on) {
            ImageView check = SoundSettings.icon(c, SoundIcons.CHECK, 0xffffffff, 20);
            frame.addView(check, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        }
        frame.setFocusable(true); frame.setClickable(true);
        String label = value == DARK ? "Dark, no glow" : "Glow color " + (index + 1);
        Lang.describe(frame, label + (on ? ", selected" : ""));
        frame.setOnClickListener(v -> { draft = value; refresh(true); });
        return frame;
    }

    private void done() {
        SharedPreferences.Editor edit = prefs(context).edit().putInt(KEY, draft);
        boolean preset = false;
        for (int value : COLORS) if (value == draft) preset = true;
        if (!preset) edit.putInt("custom", draft);
        edit.apply();
        dialog.dismiss();
        onDone.run();
    }

    /** Lays out equal round swatches in rows, spread across the width. */
    private static final class SwatchGrid extends android.view.ViewGroup {
        private final int cell, gap;
        SwatchGrid(Context c, int cell, int gap) { super(c); this.cell = cell; this.gap = gap; }
        private int columns(int width) { return Math.max(1, (width - getPaddingLeft() - getPaddingRight() + gap) / (cell + gap)); }
        @Override protected void onMeasure(int ws, int hs) {
            int width = MeasureSpec.getSize(ws);
            int spec = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(spec, spec);
            int rows = (getChildCount() + columns(width) - 1) / columns(width);
            setMeasuredDimension(width, getPaddingTop() + getPaddingBottom() + Math.max(0, rows * cell + (rows - 1) * gap));
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int width = r - l, cols = columns(width);
            int inner = width - getPaddingLeft() - getPaddingRight();
            float step = cols > 1 ? (inner - cell) / (float) (cols - 1) : 0;
            for (int i = 0; i < getChildCount(); i++) {
                int x = getPaddingLeft() + Math.round((i % cols) * step), y = getPaddingTop() + (i / cols) * (cell + gap);
                getChildAt(i).layout(x, y, x + cell, y + cell);
            }
        }
    }

    private static int blend(int from, int to, float amount) {
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * amount);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * amount);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount);
        return Color.rgb(r, g, b);
    }
}
