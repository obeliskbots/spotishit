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
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;

/** Framework component for sound settings. */
public final class SoundSettings {
    /** Provides the settings navigation and content container. */
    public interface Host {
        void open(String title, String parent, Runnable build);
        LinearLayout content();
    }

    interface Pick { void pick(int index); }
    interface Move { void move(int value, boolean user); }
    interface Label { String label(int value); }

    static final String SOUND = "Sound", EQUALIZER = "Equalizer", DEVICES = "Equalizer devices", LEVELLING = "Volume levelling",
            SPEED = "Speed and pitch", BALANCE = "Balance and mono", TRANSITIONS = "Crossfade and transitions";
    static final String[] SPEED_NAMES = {"Normal", "Slowed", "Sped up", "Nightcore", "Practice", "Quick"};
    static final float[] SPEED_VALUES = {1f, 0.85f, 1.15f, 1.3f, 0.75f, 1.25f};
    static final boolean[] SPEED_LINKED = {false, true, true, true, false, false};
    static final String[] CURVE_NAMES = {"Smooth", "Even", "Quick swap"};
    static final String[] CURVE_HINTS = {"Steady loudness through the blend", "A simple straight fade", "Each song stays full, then they swap"};

    private SoundSettings() { }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }
    static int text() { return ThemeStore.map(PlaybackSetupUi.TEXT); }
    static int muted() { return ThemeStore.map(PlaybackSetupUi.MUTED); }
    static int brand() { return ThemeStore.map(PlaybackSettingsUi.BRAND); }
    static int surface() { return ThemeStore.map(PlaybackSetupUi.SURFACE); }
    static int raised() { return ThemeStore.map(0xff2b363a); }
    static int outline() { return ThemeStore.map(PlaybackSetupUi.OUTLINE); }
    static int background() { return ThemeStore.map(PlaybackSetupUi.BACKGROUND); }

    static int ink(int color) {
        double l = 0.2126 * channel((color >> 16) & 255) + 0.7152 * channel((color >> 8) & 255) + 0.0722 * channel(color & 255);
        return l > 0.4 ? 0xff101418 : 0xffffffff;
    }
    private static double channel(int v) { double c = v / 255.0; return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); }

    static Drawable ripple() { return new RippleDrawable(ColorStateList.valueOf(0x16ffffff), null, new ColorDrawable(-1)); }
    static GradientDrawable shape(Context c, int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(c, radius)); return d; }

    static ImageView icon(Context c, int kind, int color, int size) {
        ImageView image = new ImageView(c); image.setScaleType(ImageView.ScaleType.CENTER);
        image.setImageDrawable(new SoundIcons(kind, color, dp(c, size)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    static TextView label(Context c, String s, int size, int weight, int color) { return PlaybackSettingsUi.text(c, s, size, weight, color); }

    static void group(Context c, LinearLayout parent, String label) { PlaybackSettingsUi.section(c, parent, label); }

    static LinearLayout labels(Context c, String heading, String detail, TextView[] out) {
        LinearLayout labels = new LinearLayout(c); labels.setOrientation(LinearLayout.VERTICAL);
        TextView head = label(c, heading, 16, 0, text()); labels.addView(head);
        TextView sub = label(c, detail == null ? "" : detail, 12, 0, muted());
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.topMargin = dp(c, 4);
        labels.addView(sub, gap);
        if (detail == null || detail.isEmpty()) sub.setVisibility(View.GONE);
        if (out != null) { out[0] = head; out[1] = sub; }
        return labels;
    }

    static LinearLayout baseRow(Context c, int kind) {
        LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 20), dp(c, 11), dp(c, 16), dp(c, 11)); row.setMinimumHeight(dp(c, 58));
        if (kind >= 0) {
            LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 32)); mark.rightMargin = dp(c, 16);
            row.addView(icon(c, kind, text(), 25), mark);
        }
        return row;
    }

    static TextView navRow(Context c, LinearLayout parent, int kind, String heading, String detail, Runnable action) {
        LinearLayout row = baseRow(c, kind);
        TextView[] out = new TextView[2];
        row.addView(labels(c, heading, detail, out), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(icon(c, SoundIcons.CHEVRON, text(), 18), new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
        row.setBackground(ripple()); row.setFocusable(true); row.setClickable(true);
        Lang.describe(row, heading + (detail == null || detail.isEmpty() ? "" : ", " + detail));
        row.setOnClickListener(v -> action.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return out[1];
    }

    static Switch switchRow(Context c, LinearLayout parent, int kind, String heading, String detail, boolean checked, android.widget.CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = baseRow(c, kind);
        row.addView(labels(c, heading, detail, null), new LinearLayout.LayoutParams(0, -2, 1));
        Switch control = new Switch(c);
        control.setChecked(checked);
        int[][] states = {{-android.R.attr.state_enabled, android.R.attr.state_checked}, {-android.R.attr.state_enabled}, {android.R.attr.state_checked}, {}};
        int b = brand();
        control.setThumbTintList(new ColorStateList(states, new int[] {0xffc9d2d6, 0xff4a5a61, 0xffffffff, ThemeStore.map(0xff829aa5)}));
        control.setTrackTintList(new ColorStateList(states, new int[] {(b & 0xffffff) | 0x88000000, 0xff1b2427, (b & 0xffffff) | 0xcc000000, 0xff2c393e}));
        Lang.describe(control, heading);
        control.setOnCheckedChangeListener(listener);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2); gap.leftMargin = dp(c, 12);
        row.addView(control, gap);
        row.setBackground(ripple());
        row.setOnClickListener(v -> { if (control.isEnabled()) control.toggle(); });
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    static View radioRow(Context c, LinearLayout parent, int kind, String heading, String detail, boolean selected, boolean enabled, Runnable action) {
        LinearLayout row = baseRow(c, kind);
        row.addView(labels(c, heading, detail, null), new LinearLayout.LayoutParams(0, -2, 1));
        ImageView mark = new ImageView(c); mark.setScaleType(ImageView.ScaleType.CENTER);
        if (selected) {
            GradientDrawable dot = new GradientDrawable(); dot.setShape(GradientDrawable.OVAL); dot.setColor(brand()); dot.setSize(dp(c, 24), dp(c, 24));
            mark.setImageDrawable(new android.graphics.drawable.LayerDrawable(new Drawable[] {dot, new SoundIcons(SoundIcons.CHECK, ink(brand()), dp(c, 24))}));
        } else {
            GradientDrawable ring = new GradientDrawable(); ring.setShape(GradientDrawable.OVAL); ring.setSize(dp(c, 22), dp(c, 22)); ring.setStroke(dp(c, 2), outline());
            mark.setImageDrawable(ring);
        }
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(mark, new LinearLayout.LayoutParams(dp(c, 32), dp(c, 32)));
        row.setBackground(ripple()); row.setFocusable(true); row.setClickable(true);
        row.setAlpha(enabled ? 1f : 0.45f);
        Lang.describe(row, heading + ", " + detail + (selected ? ", selected" : ""));
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.setClassName("android.widget.RadioButton"); info.setCheckable(true); info.setChecked(selected);
            }
        });
        row.setOnClickListener(v -> action.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    static TextView hint(Context c, LinearLayout parent, String message) {
        LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.TOP);
        row.setPadding(dp(c, 20), dp(c, 12), dp(c, 20), dp(c, 12));
        LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)); mark.rightMargin = dp(c, 12); mark.topMargin = dp(c, 1);
        row.addView(icon(c, SoundIcons.INFO, muted(), 16), mark);
        TextView view = label(c, message, 13, 0, muted());
        row.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    static LinearLayout card(Context c, LinearLayout parent) {
        LinearLayout card = new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(shape(c, surface(), 20)); card.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 4));
        parent.addView(card, p);
        return card;
    }

    static TextView[] hero(Context c, LinearLayout parent, int kind, String title, String subtitle) {
        LinearLayout card = card(c, parent);
        LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout badge = new FrameLayout(c);
        GradientDrawable circle = new GradientDrawable(); circle.setShape(GradientDrawable.OVAL); circle.setColor((brand() & 0xffffff) | 0x2e000000);
        badge.setBackground(circle);
        ImageView image = icon(c, kind, brand(), 28);
        badge.addView(image, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52)); b.rightMargin = dp(c, 16);
        row.addView(badge, b);
        LinearLayout col = new LinearLayout(c); col.setOrientation(LinearLayout.VERTICAL);
        TextView head = label(c, title, 17, 1, text()); col.addView(head);
        TextView sub = label(c, subtitle, 13, 0, muted());
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.topMargin = dp(c, 5); col.addView(sub, gap);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(row);
        card.setTag(image);
        return new TextView[] {head, sub};
    }

    static LinearLayout chips(Context c, LinearLayout parent, String[] names, int selected, Pick pick, Pick hold) {
        HorizontalScrollView scroll = new HorizontalScrollView(c); scroll.setHorizontalScrollBarEnabled(false); scroll.setClipToPadding(false);
        scroll.setPadding(dp(c, 16), dp(c, 4), dp(c, 16), dp(c, 8));
        LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
        fillChips(c, row, names, selected, pick, hold);
        scroll.addView(row);
        parent.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        if (selected > 2) scroll.post(() -> { View chip = row.getChildAt(selected); if (chip != null) scroll.scrollTo(Math.max(0, chip.getLeft() - dp(c, 40)), 0); });
        return row;
    }

    static void fillChips(Context c, LinearLayout row, String[] names, int selected, Pick pick, Pick hold) {
        row.removeAllViews();
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            boolean on = i == selected;
            TextView chip = label(c, names[i], 14, on ? 1 : 0, on ? ink(brand()) : text());
            chip.setGravity(Gravity.CENTER); chip.setMinHeight(dp(c, 40)); chip.setPadding(dp(c, 16), 0, dp(c, 16), 0);
            GradientDrawable bg = shape(c, on ? brand() : surface(), 20);
            if (!on) bg.setStroke(dp(c, 1), outline());
            chip.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), bg, null));
            chip.setFocusable(true); chip.setClickable(true);
            Lang.describe(chip, names[i] + (on ? ", selected" : ""));
            chip.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); pick.pick(index); });
            if (hold != null) chip.setOnLongClickListener(v -> { hold.pick(index); return true; });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.rightMargin = dp(c, 8);
            row.addView(chip, p);
        }
    }

    static SeekBar slider(Context c, LinearLayout parent, int kind, String heading, int max, int value, Label format, Move move, Runnable done) {
        LinearLayout block = new LinearLayout(c); block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(c, 20), dp(c, 12), dp(c, 16), dp(c, 4));
        LinearLayout top = new LinearLayout(c); top.setGravity(Gravity.CENTER_VERTICAL);
        if (kind >= 0) { LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)); mark.rightMargin = dp(c, 16); top.addView(icon(c, kind, text(), 24), mark); }
        top.addView(label(c, heading, 16, 0, text()), new LinearLayout.LayoutParams(0, -2, 1));
        TextView readout = label(c, format.label(value), 14, 1, brand());
        top.addView(readout);
        block.addView(top);
        SeekBar bar = new SeekBar(c); bar.setMax(max); bar.setProgress(value);
        style(bar);
        Lang.describe(bar, heading);
        androidx.core.view.ViewCompat.setStateDescription(bar, format.label(value));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) { Lang.setText(readout, format.label(v)); androidx.core.view.ViewCompat.setStateDescription(s, format.label(v)); move.move(v, user); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { if (done != null) done.run(); }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(c, 44)); p.leftMargin = kind >= 0 ? dp(c, 30) : 0;
        block.addView(bar, p);
        parent.addView(block, new LinearLayout.LayoutParams(-1, -2));
        return bar;
    }

    static void style(SeekBar bar) {
        bar.setProgressTintList(ColorStateList.valueOf(brand()));
        bar.setThumbTintList(ColorStateList.valueOf(brand()));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(outline()));
    }

    static void confirm(Context c, String title, String message, String yes, Runnable action) {
        Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(c), title), message), "Cancel", null), yes, (d, w) -> action.run()).show();
    }

    static void toast(Context c, String message) { Lang.toast(c, message, Toast.LENGTH_SHORT).show(); }

    static String db(float v) { return v == 0 ? "0 dB" : String.format(Locale.ROOT, "%+.1f dB", v); }

    static void live(View view, Runnable update) {
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            final Runnable posted = () -> view.post(update);
            public void onViewAttachedToWindow(View v) { SoundFx.listen(posted); }
            public void onViewDetachedFromWindow(View v) { SoundFx.unlisten(posted); }
        });
    }

    public static void playback(Context c, LinearLayout parent, Host host) {
        navRow(c, parent, SoundIcons.CROSSFADE, "Crossfade and transitions", transitionSummary(c), () -> transitions(c, host, "Playback"));
    }

    static void recreate(Context c) {
        Context x = c;
        while (x instanceof android.content.ContextWrapper && !(x instanceof Activity)) x = ((android.content.ContextWrapper) x).getBaseContext();
        if (x instanceof Activity) ((Activity) x).recreate();
    }

    static String summary(Context c) {
        SoundFx.Config k = SoundFx.config;
        List<String> parts = new ArrayList<>();
        SoundFx.Profile p = SoundFx.profile(c);
        parts.add(p.on ? "EQ " + p.preset : "Equalizer");
        parts.add(k.level != 0 ? "Levelling on" : "Volume");
        SoundFx.Now now = SoundFx.now();
        float[] s = SoundFx.speedFor(c, now.track, now.context);
        parts.add(Math.abs(s[0] - 1) > 0.001f || Math.abs(s[1] - 1) > 0.001f ? speedText(s[0]) : "Speed");
        parts.add(k.mono ? "Mono" : "Balance");
        return android.text.TextUtils.join(" · ", parts);
    }

    static String transitionSummary(Context c) {
        int ms = c.getSharedPreferences("settings_prefs", 0).getInt("crossfade_duration_ms", 0);
        SharedPreferences p = SoundFx.prefs(c);
        String fade = ms <= 0 ? "Crossfade off" : "Crossfade " + ms / 1000 + " s · " + CURVE_NAMES[Math.max(0, Math.min(2, p.getInt("xf_curve", 0)))];
        return fade + (p.getBoolean("trim", false) ? " · Skip silence" : "");
    }

    static String speedText(float s) { return String.format(Locale.ROOT, "%.2f×", s); }

    static void sound(Context c, Host host, String parent) {
        host.open(SOUND, parent, () -> {
            LinearLayout content = host.content();
            SoundFx.reroute();
            SoundFx.Route r = SoundFx.route();
            TextView[] hero = hero(c, content, SoundIcons.forRoute(r.kind), "Playing on " + r.name, routeDetail(c));
            View heroCard = (View) hero[0].getParent().getParent().getParent();
            live(heroCard, () -> {
                SoundFx.Route now = SoundFx.route();
                Lang.setText(hero[0], "Playing on " + now.name); Lang.setText(hero[1], routeDetail(c));
                Object image = heroCard.getTag();
                if (image instanceof ImageView) ((ImageView) image).setImageDrawable(new SoundIcons(SoundIcons.forRoute(now.kind), brand(), dp(c, 28)));
            });
            group(c, content, "Shape your sound");
            SoundFx.Profile p = SoundFx.profile(c);
            navRow(c, content, SoundIcons.EQ, "Equalizer", p.on ? "On · " + p.preset : "Off · Presets and your own curve", () -> equalizer(c, host));
            SoundFx.Config k = SoundFx.config;
            navRow(c, content, SoundIcons.LEVEL, "Volume levelling", k.level == 0 ? "Off · Keep every song at the same volume" : "On · " + (k.level == 2 ? "Whole albums" : "Each song") + " · " + SoundFx.LOUDNESS[SoundFx.prefs(c).getInt("loudness", 1)], () -> levelling(c, host));
            SoundFx.Now now = SoundFx.now();
            float[] s = SoundFx.speedFor(c, now.track, now.context);
            navRow(c, content, SoundIcons.SPEED, "Speed and pitch", speedText(s[0]) + " · " + (Math.abs(s[1] - 1) < 0.001f ? "Natural pitch" : Math.abs(s[1] - s[0]) < 0.001f ? "Pitch follows speed" : "Custom pitch") + (SoundFx.speedScope(c, now.track, now.context) > 0 ? " · Saved for this music" : ""), () -> speed(c, host));
            navRow(c, content, SoundIcons.BALANCE, "Balance and mono", (k.mono ? "Mono" : "Stereo") + " · " + balanceText(Math.round(k.balance * 100)), () -> balance(c, host));
            navRow(c, content, SoundIcons.SPARK, "Sound effects", TuneUi.effectsSummary(c), () -> TuneUi.effects(c, host, SOUND));
            group(c, content, "Between songs");
            navRow(c, content, SoundIcons.CROSSFADE, "Crossfade and transitions", transitionSummary(c), () -> transitions(c, host, SOUND));
            group(c, content, "Start fresh");
            navRow(c, content, SoundIcons.RESET, "Reset sound settings", "Equalizer, levelling, speed, balance and transitions", () ->
                    confirm(c, "Reset sound settings?", "Every sound setting goes back to normal. Your saved equalizer presets are kept.", "Reset", () -> { SoundFx.resetAll(c); sound(c, host, parent); toast(c, "Sound settings reset"); }));
            hint(c, content, "Works with native playback and downloads.");
        });
    }

    static String routeDetail(Context c) {
        if (!SoundFx.perDevice(c)) return "Same sound on every device";
        return SoundFx.ownProfile(c) ? "This device has its own equalizer" : "Using your default equalizer";
    }

    static void equalizer(Context c, Host host) {
        host.open(EQUALIZER, SOUND, () -> {
            LinearLayout content = host.content();
            SoundFx.Profile p = SoundFx.profile(c);
            Graph graph = new Graph(c);
            Switch[] master = new Switch[1];
            LinearLayout[] chipRow = new LinearLayout[1];
            SeekBar[] bandBars = new SeekBar[SoundFx.BANDS.length];
            boolean[] syncing = new boolean[1];
            Runnable[] refresh = new Runnable[1];
            Runnable save = () -> { SoundFx.saveProfile(c, p); };
            Runnable enable = () -> { if (!p.on) { p.on = true; syncing[0] = true; master[0].setChecked(true); syncing[0] = false; graph.set(p); } };
            master[0] = switchRow(c, content, SoundIcons.EQ, "Equalizer", "Shape the sound with a preset or your own curve", p.on, (b, on) -> {
                if (syncing[0]) return; p.on = on; graph.set(p); save.run();
            });
            SoundFx.Route r = SoundFx.route();
            String device = SoundFx.perDevice(c) ? "Saved for " + r.name : "Same equalizer on every device";
            navRow(c, content, SoundIcons.forRoute(r.kind), device, SoundFx.perDevice(c) ? "Each device remembers its own sound · Manage devices" : "Turn on separate settings per device", () -> devices(c, host));
            LinearLayout graphCard = card(c, content);
            graph.set(p);
            graph.listener = new Graph.Listener() {
                public void moved(int band, float value) {
                    enable.run(); p.bands[band] = value; p.preset = SoundFx.matchPreset(c, p.bands); SoundFx.preview(c, p);
                    if (bandBars[band] != null) { syncing[0] = true; bandBars[band].setProgress(Math.round((value + 12) * 2)); syncing[0] = false; }
                }
                public void done() { save.run(); refresh[0].run(); }
            };
            graphCard.addView(graph, new LinearLayout.LayoutParams(-1, dp(c, 230)));
            TextView tip = label(c, "Drag the dots up or down to shape your sound", 12, 0, muted()); tip.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2); tp.topMargin = dp(c, 8); graphCard.addView(tip, tp);
            group(c, content, "Presets");
            refresh[0] = () -> {
                String[] names = presetNames(c, p.preset);
                int at = java.util.Arrays.asList(names).indexOf(p.preset);
                fillChips(c, chipRow[0], names, at, i -> pickPreset(c, p, names[i], graph, bandBars, syncing, enable, save, refresh[0]), i -> holdPreset(c, names[i], refresh[0]));
            };
            String[] names = presetNames(c, p.preset);
            chipRow[0] = chips(c, content, names, java.util.Arrays.asList(names).indexOf(p.preset), i -> pickPreset(c, p, names[i], graph, bandBars, syncing, enable, save, refresh[0]), i -> holdPreset(c, names[i], refresh[0]));
            TextView presetHint = label(c, hintFor(p.preset), 12, 0, muted()); presetHint.setPadding(dp(c, 20), 0, dp(c, 20), dp(c, 4));
            content.addView(presetHint);
            Runnable chipsRefresh = refresh[0];
            refresh[0] = () -> { chipsRefresh.run(); Lang.setText(presetHint, hintFor(p.preset)); };
            navRow(c, content, SoundIcons.SAVE, "Save as my preset", "Keep this curve to use again. Long-press your preset to delete it.", () -> {
                EditText input = new EditText(c); input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS); Lang.setHint(input, "My sound"); input.setSingleLine(true);
                FrameLayout box = new FrameLayout(c); box.setPadding(dp(c, 20), dp(c, 8), dp(c, 20), 0); box.addView(input);
                Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(c), "Name your preset").setView(box), "Cancel", null), "Save", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "My sound";
                    for (String builtIn : SoundFx.PRESETS) if (builtIn.equalsIgnoreCase(name)) name = name + " (mine)";
                    if (name.equals("Custom")) name = "My custom";
                    SoundFx.saveUserPreset(c, name, p.bands); p.preset = name; enable.run(); save.run(); refresh[0].run(); toast(c, "Saved " + name);
                }).show();
            });
            group(c, content, "Boost");
            slider(c, content, SoundIcons.BASS, "Bass boost", 24, Math.round(p.bass * 2), v -> v == 0 ? "Off" : String.format(Locale.ROOT, "+%.1f dB", v / 2f), (v, user) -> {
                if (!user) return; enable.run(); p.bass = v / 2f; graph.set(p); SoundFx.preview(c, p);
            }, save);
            slider(c, content, SoundIcons.PREAMP, "Overall level", 36, Math.round((p.preamp + 12) * 2), v -> db(v / 2f - 12), (v, user) -> {
                if (!user) return; enable.run(); p.preamp = v / 2f - 12; graph.set(p); SoundFx.preview(c, p);
            }, save);
            hint(c, content, "Loud peaks are limited smoothly, so boosts never crackle. Lower Overall level if a strong curve feels too loud.");
            group(c, content, "Fine-tune");
            LinearLayout bands = new LinearLayout(c); bands.setOrientation(LinearLayout.VERTICAL); bands.setVisibility(View.GONE);
            TextView[] expandDetail = new TextView[1];
            expandDetail[0] = navRow(c, content, SoundIcons.GRID, "Adjust each band", "Sliders for all 10 bands, handy with a screen reader", () -> {
                boolean show = bands.getVisibility() != View.VISIBLE;
                bands.setVisibility(show ? View.VISIBLE : View.GONE);
                Lang.setText(expandDetail[0], show ? "Tap to hide the band sliders" : "Sliders for all 10 bands, handy with a screen reader");
            });
            content.addView(bands, new LinearLayout.LayoutParams(-1, -2));
            for (int i = 0; i < SoundFx.BANDS.length; i++) {
                final int band = i;
                String hz = SoundFx.BANDS[i] >= 1000 ? SoundFx.BANDS[i] / 1000 + " kHz" : SoundFx.BANDS[i] + " Hz";
                bandBars[i] = slider(c, bands, -1, hz, 48, Math.round((p.bands[i] + 12) * 2), v -> db(v / 2f - 12), (v, user) -> {
                    if (syncing[0] || !user) return; enable.run(); p.bands[band] = v / 2f - 12; p.preset = SoundFx.matchPreset(c, p.bands); graph.set(p); SoundFx.preview(c, p);
                }, () -> { save.run(); refresh[0].run(); });
            }
            navRow(c, content, SoundIcons.RESET, "Reset equalizer", "Flat curve, no bass boost, normal level", () -> {
                p.bands = new float[SoundFx.BANDS.length]; p.bass = 0; p.preamp = 0; p.preset = "Flat"; save.run(); equalizer(c, host); toast(c, "Equalizer reset");
            });
        });
    }

    static String hintFor(String preset) {
        for (int i = 0; i < SoundFx.PRESETS.length; i++) if (SoundFx.PRESETS[i].equals(preset)) return SoundFx.PRESET_HINTS[i];
        return preset.equals("Custom") ? "Your own curve" : "Your saved preset";
    }

    static String[] presetNames(Context c, String current) {
        List<String> out = new ArrayList<>(java.util.Arrays.asList(SoundFx.PRESETS));
        JSONArray user = SoundFx.userPresets(c);
        for (int i = 0; i < user.length(); i++) if (user.optJSONObject(i) != null) out.add(user.optJSONObject(i).optString("name"));
        if ("Custom".equals(current)) out.add(0, "Custom");
        return out.toArray(new String[0]);
    }

    static void pickPreset(Context c, SoundFx.Profile p, String name, Graph graph, SeekBar[] bars, boolean[] syncing, Runnable enable, Runnable save, Runnable refresh) {
        float[] bands = SoundFx.presetBands(c, name);
        if (bands == null) return;
        enable.run();
        p.bands = bands; p.preset = name; graph.set(p);
        syncing[0] = true;
        for (int i = 0; i < bars.length; i++) if (bars[i] != null) bars[i].setProgress(Math.round((bands[i] + 12) * 2));
        syncing[0] = false;
        save.run(); refresh.run();
    }

    static void holdPreset(Context c, String name, Runnable refresh) {
        for (String builtIn : SoundFx.PRESETS) if (builtIn.equals(name)) { toast(c, "Built-in presets can't be deleted"); return; }
        if (name.equals("Custom")) return;
        confirm(c, "Delete " + name + "?", "This removes the saved preset. Devices using it keep their current sound.", "Delete", () -> { SoundFx.deleteUserPreset(c, name); refresh.run(); });
    }

    static void devices(Context c, Host host) {
        host.open(DEVICES, EQUALIZER, () -> {
            LinearLayout content = host.content();
            SoundFx.Route r = SoundFx.route();
            hero(c, content, SoundIcons.forRoute(r.kind), "Playing on " + r.name, routeDetail(c));
            switchRow(c, content, SoundIcons.DEVICE, "Separate equalizer for each device", "Headphones, speakers and your car each remember their own sound", SoundFx.perDevice(c), (b, on) -> {
                SoundFx.prefs(c).edit().putBoolean("per_device", on).apply(); SoundFx.changed(); devices(c, host);
            });
            group(c, content, "Saved devices");
            List<String[]> saved = SoundFx.savedDevices(c);
            if (saved.isEmpty()) hint(c, content, "No device has its own equalizer yet. Change the equalizer while a device is connected and it is saved here automatically.");
            for (String[] d : saved) {
                int kind = SoundIcons.forRoute(Integer.parseInt(d[2]));
                navRow(c, content, kind, d[1] + (d[0].equals(r.key) ? " (now)" : ""), "Equalizer: " + d[3] + " · Tap to forget", () ->
                        confirm(c, "Forget " + d[1] + "?", "This device goes back to your default equalizer.", "Forget", () -> { SoundFx.forgetDevice(c, d[0]); devices(c, host); }));
            }
            group(c, content, "Everything else");
            SoundFx.Profile def = SoundFx.Profile.parse(SoundFx.prefs(c).getString("eq:all", null));
            navRow(c, content, SoundIcons.ALL, "Default equalizer", (def.on ? def.preset : "Off") + " · Used by devices without their own settings", () -> {
                if (SoundFx.ownProfile(c)) toast(c, "Disconnect or forget this device to edit the default"); else equalizer(c, host);
            });
        });
    }

    static void levelling(Context c, Host host) {
        host.open(LEVELLING, SOUND, () -> {
            LinearLayout content = host.content();
            SharedPreferences prefs = SoundFx.prefs(c);
            int level = prefs.getInt("level", 0), loud = prefs.getInt("loudness", 1);
            hero(c, content, SoundIcons.LEVEL, "Same volume, every song", "Tracks can be mastered at different volumes. Levelling evens them out.");
            switchRow(c, content, SoundIcons.LEVEL, "Volume levelling", level == 0 ? "Off" : "On", level != 0, (b, on) -> {
                prefs.edit().putInt("level", on ? Math.max(1, prefs.getInt("level_mode", 1)) : 0).apply(); SoundFx.changed(); levelling(c, host);
            });
            group(c, content, "How to level");
            radioRow(c, content, SoundIcons.SONG, "Each song", "Every song plays equally loud", level == 1, level != 0, () -> {
                prefs.edit().putInt("level", 1).putInt("level_mode", 1).apply(); SoundFx.changed(); levelling(c, host);
            });
            radioRow(c, content, SoundIcons.ALBUM, "Whole albums", "Keeps an album's quiet and loud moments as the artist intended", level == 2, level != 0, () -> {
                prefs.edit().putInt("level", 2).putInt("level_mode", 2).apply(); SoundFx.changed(); levelling(c, host);
            });
            group(c, content, "Loudness");
            String[] details = {"Calm listening with the most headroom", "Balanced, like most streaming apps", "Punchier, good for noisy places"};
            int[] icons = {SoundIcons.MINUS, SoundIcons.LEVEL, SoundIcons.PLUS};
            for (int i = 0; i < 3; i++) {
                final int pick = i;
                radioRow(c, content, icons[i], SoundFx.LOUDNESS[i], details[i], loud == i, level != 0, () -> {
                    SharedPreferences.Editor e = prefs.edit().putInt("loudness", pick);
                    if (prefs.getInt("level", 0) == 0) e.putInt("level", Math.max(1, prefs.getInt("level_mode", 1)));
                    e.apply(); SoundFx.changed(); levelling(c, host);
                });
            }
            group(c, content, "Learned songs");
            int learned = SoundFx.learned(c);
            hint(c, content, (learned == 0 ? "No songs measured yet." : "Spotishit has measured " + learned + (learned == 1 ? " song." : " songs.")) + " The first time a song plays it settles within a couple of seconds. After that it starts at the right volume.");
            if (learned > 0) navRow(c, content, SoundIcons.TRASH, "Forget measured volumes", "Songs are measured again as you listen", () ->
                    confirm(c, "Forget measured volumes?", "Spotishit measures each song again the next time it plays.", "Forget", () -> { SoundFx.forgetLearned(c); levelling(c, host); }));
        });
    }

    static void speed(Context c, Host host) {
        host.open(SPEED, SOUND, () -> {
            LinearLayout content = host.content();
            SharedPreferences prefs = SoundFx.prefs(c);
            SoundFx.Now now = SoundFx.now();
            int[] scope = {SoundFx.speedScope(c, now.track, now.context)};
            float[] value = SoundFx.speedFor(c, now.track, now.context);
            boolean[] linked = {prefs.getBoolean("pitch_link", false)};
            if (Math.abs(value[0] - 1) > 0.001f && Math.abs(value[0] - value[1]) < 0.001f) linked[0] = true;
            if (Math.abs(value[1] - 1) > 0.001f && Math.abs(value[0] - value[1]) > 0.001f) linked[0] = false;
            LinearLayout dial = card(c, content);
            LinearLayout line = new LinearLayout(c); line.setGravity(Gravity.CENTER_VERTICAL);
            TextView minus = roundButton(c, SoundIcons.MINUS, "Slower");
            TextView big = label(c, speedText(value[0]), 44, 2, text()); big.setGravity(Gravity.CENTER);
            TextView plus = roundButton(c, SoundIcons.PLUS, "Faster");
            line.addView(minus, new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52)));
            line.addView(big, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(plus, new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52)));
            dial.addView(line);
            TextView mood = label(c, "", 13, 0, muted()); mood.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2); mp.topMargin = dp(c, 6); dial.addView(mood, mp);
            SeekBar bar = new SeekBar(c); bar.setMax(30); bar.setProgress(Math.round((value[0] - 0.5f) / 0.05f)); style(bar); Lang.describe(bar, "Speed");
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(c, 44)); bp.topMargin = dp(c, 10); dial.addView(bar, bp);
            LinearLayout ends = new LinearLayout(c);
            ends.addView(label(c, "0.5×", 12, 0, muted()), new LinearLayout.LayoutParams(0, -2, 1));
            TextView one = label(c, "1×", 12, 0, muted()); one.setGravity(Gravity.CENTER); ends.addView(one, new LinearLayout.LayoutParams(0, -2, 1));
            TextView two = label(c, "2×", 12, 0, muted()); two.setGravity(Gravity.END); ends.addView(two, new LinearLayout.LayoutParams(0, -2, 1));
            dial.addView(ends);
            LinearLayout[] presetRow = new LinearLayout[1];
            Switch[] link = new Switch[1];
            SeekBar[] pitchBar = new SeekBar[1];
            View[] pitchBlock = new View[1];
            boolean[] syncing = new boolean[1];
            Runnable[] render = new Runnable[1];
            Runnable store = () -> SoundFx.setSpeed(c, scope[0], now.track, now.context, value[0], value[1]);
            render[0] = () -> {
                syncing[0] = true;
                Lang.setText(big, speedText(value[0]));
                bar.setProgress(Math.round((value[0] - 0.5f) / 0.05f)); androidx.core.view.ViewCompat.setStateDescription(bar, speedText(value[0]));
                int preset = presetIndex(value[0], value[1]);
                Lang.setText(mood, preset >= 0 ? SPEED_NAMES[preset] + (preset == 0 ? " speed" : "") + " · " + pitchText(value[0], value[1]) : pitchText(value[0], value[1]));
                fillChips(c, presetRow[0], SPEED_NAMES, preset, i -> {
                    value[0] = SPEED_VALUES[i]; linked[0] = SPEED_LINKED[i]; value[1] = linked[0] ? value[0] : 1f;
                    prefs.edit().putBoolean("pitch_link", linked[0]).apply(); store.run(); render[0].run();
                }, null);
                if (link[0] != null) link[0].setChecked(linked[0]);
                if (pitchBlock[0] != null) pitchBlock[0].setVisibility(linked[0] ? View.GONE : View.VISIBLE);
                if (pitchBar[0] != null) pitchBar[0].setProgress(Math.round(SoundFx.semitones(value[1])) + 12);
                minus.setEnabled(value[0] > 0.5f); minus.setAlpha(value[0] > 0.5f ? 1f : 0.4f);
                plus.setEnabled(value[0] < 2f); plus.setAlpha(value[0] < 2f ? 1f : 0.4f);
                syncing[0] = false;
            };
            Runnable apply = () -> { if (linked[0]) value[1] = value[0]; store.run(); render[0].run(); };
            minus.setOnClickListener(v -> { value[0] = SoundFx.clampSpeed(value[0] - 0.05f); apply.run(); });
            plus.setOnClickListener(v -> { value[0] = SoundFx.clampSpeed(value[0] + 0.05f); apply.run(); });
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int v, boolean user) {
                    if (syncing[0] || !user) return;
                    float next = SoundFx.clampSpeed(0.5f + v * 0.05f);
                    if (Math.abs(next - 1f) < 0.001f) s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    value[0] = next; apply.run();
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            group(c, content, "Quick picks");
            presetRow[0] = chips(c, content, SPEED_NAMES, -1, i -> { }, null);
            group(c, content, "Pitch");
            link[0] = switchRow(c, content, SoundIcons.PITCH, "Pitch follows speed", "Like a record: slower sounds deeper, faster sounds higher", linked[0], (b, on) -> {
                if (syncing[0]) return;
                linked[0] = on; value[1] = on ? value[0] : 1f; prefs.edit().putBoolean("pitch_link", on).apply(); store.run(); render[0].run();
            });
            LinearLayout pitchHolder = new LinearLayout(c); pitchHolder.setOrientation(LinearLayout.VERTICAL);
            content.addView(pitchHolder, new LinearLayout.LayoutParams(-1, -2));
            pitchBlock[0] = pitchHolder;
            pitchBar[0] = slider(c, pitchHolder, SoundIcons.PITCH, "Pitch", 24, Math.round(SoundFx.semitones(value[1])) + 12, v -> v == 12 ? "Natural" : String.format(Locale.ROOT, "%+d semitones", v - 12), (v, user) -> {
                if (syncing[0] || !user) return;
                if (v == 12) pitchBar[0].performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                value[1] = SoundFx.pitchOf(v - 12); store.run(); render[0].run();
            }, null);
            group(c, content, "Remember this speed for");
            LinearLayout scopes = new LinearLayout(c); scopes.setOrientation(LinearLayout.VERTICAL);
            content.addView(scopes, new LinearLayout.LayoutParams(-1, -2));
            Runnable[] scopeRender = new Runnable[1];
            scopeRender[0] = () -> {
                scopes.removeAllViews();
                String contextName = now.contextKind == null ? "This playlist" : now.contextKind;
                String[] heads = {"All music", contextName, "This song"};
                String[] details = {"Used unless a playlist or song has its own speed",
                        now.context == null ? "Play a playlist, album or Liked Songs first" : "Only while playing from here",
                        now.track == null ? "Play a song first" : now.title + (now.artist.isEmpty() ? "" : " · " + now.artist)};
                boolean[] enabled = {true, now.context != null, now.track != null};
                int[] icons = {SoundIcons.ALL, SoundIcons.PLAYLIST, SoundIcons.SONG};
                for (int i = 0; i < 3; i++) {
                    final int pick = i;
                    radioRow(c, scopes, icons[i], heads[i], details[i], scope[0] == i, enabled[i], () -> {
                        if (!enabled[pick]) { toast(c, details[pick]); return; }
                        if (pick < 2 && now.track != null) SoundFx.clearSpeed(c, 2, now.track, now.context);
                        if (pick < 1 && now.context != null) SoundFx.clearSpeed(c, 1, now.track, now.context);
                        scope[0] = pick; store.run(); scopeRender[0].run(); render[0].run();
                    });
                }
            };
            scopeRender[0].run();
            group(c, content, "Start fresh");
            navRow(c, content, SoundIcons.RESET, "Back to normal speed", "1× with natural pitch", () -> {
                if (scope[0] > 0) SoundFx.clearSpeed(c, scope[0], now.track, now.context);
                SoundFx.setSpeed(c, 0, null, null, 1f, 1f);
                speed(c, host); toast(c, "Normal speed");
            });
            int saved = SoundFx.savedSpeeds(c);
            if (saved > 0) navRow(c, content, SoundIcons.TRASH, "Clear saved speeds", saved + (saved == 1 ? " song or playlist has" : " songs and playlists have") + " their own speed", () ->
                    confirm(c, "Clear saved speeds?", "Songs and playlists go back to your All music speed.", "Clear", () -> { SoundFx.clearSavedSpeeds(c); speed(c, host); }));
            hint(c, content, "Changes apply right away and lyrics stay in sync. The Web player always plays at normal speed.");
            render[0].run();
        });
    }

    static TextView roundButton(Context c, int kind, String description) {
        TextView view = new TextView(c);
        GradientDrawable bg = new GradientDrawable(); bg.setShape(GradientDrawable.OVAL); bg.setColor(raised());
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), bg, null));
        Drawable glyph = new SoundIcons(kind, text(), dp(c, 24)); glyph.setBounds(0, 0, dp(c, 24), dp(c, 24));
        view.setCompoundDrawables(glyph, null, null, null); view.setGravity(Gravity.CENTER);
        view.setPadding(dp(c, 14), 0, 0, 0);
        Lang.describe(view, description); view.setFocusable(true); view.setClickable(true);
        return view;
    }

    static int presetIndex(float speed, float pitch) {
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            float p = SPEED_LINKED[i] ? SPEED_VALUES[i] : 1f;
            if (Math.abs(SPEED_VALUES[i] - speed) < 0.001f && Math.abs(p - pitch) < 0.001f) return i;
        }
        return -1;
    }

    static String pitchText(float speed, float pitch) {
        if (Math.abs(pitch - 1) < 0.001f) return "natural pitch";
        if (Math.abs(pitch - speed) < 0.001f) return pitch > 1 ? "higher pitch" : "deeper pitch";
        int semis = Math.round(SoundFx.semitones(pitch));
        return String.format(Locale.ROOT, "pitch %+d", semis);
    }

    static String balanceText(int v) {
        if (v == 0) return "Centered";
        return Math.abs(v) + "% " + (v < 0 ? "left" : "right");
    }

    static void balance(Context c, Host host) {
        host.open(BALANCE, SOUND, () -> {
            LinearLayout content = host.content();
            SharedPreferences prefs = SoundFx.prefs(c);
            switchRow(c, content, SoundIcons.MONO, "Mono audio", "Hear the whole song in each ear. Great with one earbud.", prefs.getBoolean("mono", false), (b, on) -> {
                prefs.edit().putBoolean("mono", on).apply(); SoundFx.changed();
            });
            group(c, content, "Left and right balance");
            LinearLayout card = card(c, content);
            int start = Math.round(prefs.getFloat("balance", 0f) * 100);
            TextView readout = label(c, balanceText(start), 20, 1, text()); readout.setGravity(Gravity.CENTER);
            card.addView(readout);
            LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
            TextView l = label(c, "L", 16, 1, muted()); l.setGravity(Gravity.CENTER);
            TextView r = label(c, "R", 16, 1, muted()); r.setGravity(Gravity.CENTER);
            SeekBar bar = new SeekBar(c); bar.setMax(200); bar.setProgress(start + 100); style(bar); Lang.describe(bar, "Balance");
            row.addView(l, new LinearLayout.LayoutParams(dp(c, 24), -2));
            row.addView(bar, new LinearLayout.LayoutParams(0, dp(c, 48), 1));
            row.addView(r, new LinearLayout.LayoutParams(dp(c, 24), -2));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.topMargin = dp(c, 8); card.addView(row, rp);
            boolean[] syncing = new boolean[1];
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int p, boolean user) {
                    if (syncing[0]) return;
                    int v = p - 100;
                    if (user && Math.abs(v) <= 5 && v != 0) { syncing[0] = true; s.setProgress(100); syncing[0] = false; v = 0; s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); }
                    Lang.setText(readout, balanceText(v)); androidx.core.view.ViewCompat.setStateDescription(s, balanceText(v));
                    l.setTextColor(v < 0 ? brand() : muted()); r.setTextColor(v > 0 ? brand() : muted());
                    prefs.edit().putFloat("balance", v / 100f).apply(); SoundFx.changed();
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            l.setTextColor(start < 0 ? brand() : muted()); r.setTextColor(start > 0 ? brand() : muted());
            navRow(c, content, SoundIcons.RESET, "Center balance", "Same volume in both ears", () -> bar.setProgress(100));
            hint(c, content, "These only change Spotishit. Your phone's own sound settings stay the same.");
        });
    }

    static void transitions(Context c, Host host, String parent) {
        host.open(TRANSITIONS, parent, () -> {
            LinearLayout content = host.content();
            SharedPreferences settings = c.getSharedPreferences("settings_prefs", 0);
            SharedPreferences prefs = SoundFx.prefs(c);
            List<View> dependents = new ArrayList<>();
            Runnable[] dim = new Runnable[1];
            slider(c, content, SoundIcons.CROSSFADE, "Crossfade", 12, settings.getInt("crossfade_duration_ms", 0) / 1000, v -> v == 0 ? "Off" : v + (v == 1 ? " second" : " seconds"), (v, user) -> {
                if (!user) return; settings.edit().putInt("crossfade_duration_ms", v * 1000).apply(); dim[0].run();
            }, null);
            hint(c, content, "Blend the end of one song into the start of the next.");
            group(c, content, "When to crossfade");
            int before = content.getChildCount();
            switchRow(c, content, SoundIcons.SHUFFLE, "Only when shuffling", "Albums and playlists in order play back to back", prefs.getBoolean("xf_shuffle_only", false), (b, on) -> prefs.edit().putBoolean("xf_shuffle_only", on).apply());
            switchRow(c, content, SoundIcons.ALBUM, "Keep albums seamless", "No crossfade between songs from the same album", prefs.getBoolean("xf_album", false), (b, on) -> prefs.edit().putBoolean("xf_album", on).apply());
            group(c, content, "Fade style");
            LinearLayout styles = new LinearLayout(c); styles.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 8));
            content.addView(styles, new LinearLayout.LayoutParams(-1, -2));
            Runnable[] drawStyles = new Runnable[1];
            drawStyles[0] = () -> {
                styles.removeAllViews();
                int current = Math.max(0, Math.min(2, prefs.getInt("xf_curve", 0)));
                for (int i = 0; i < 3; i++) {
                    final int pick = i;
                    LinearLayout box = new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 12));
                    GradientDrawable bg = shape(c, surface(), 16); bg.setStroke(dp(c, current == i ? 2 : 1), current == i ? brand() : outline());
                    box.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff), bg, null));
                    ImageView curve = new ImageView(c); curve.setImageDrawable(new SoundIcons.Curve(i, muted(), brand()));
                    box.addView(curve, new LinearLayout.LayoutParams(-1, dp(c, 56)));
                    TextView name = label(c, CURVE_NAMES[i], 14, 1, text()); name.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2); np.topMargin = dp(c, 6); box.addView(name, np);
                    TextView desc = label(c, CURVE_HINTS[i], 11, 0, muted()); desc.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams dpm = new LinearLayout.LayoutParams(-1, -2); dpm.topMargin = dp(c, 4); box.addView(desc, dpm);
                    box.setFocusable(true); box.setClickable(true);
                    Lang.describe(box, CURVE_NAMES[i] + ", " + CURVE_HINTS[i] + (current == i ? ", selected" : ""));
                    box.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); prefs.edit().putInt("xf_curve", pick).apply(); SoundFx.changed(); drawStyles[0].run(); });
                    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, -1, 1); bp.setMargins(dp(c, 4), 0, dp(c, 4), 0);
                    styles.addView(box, bp);
                }
            };
            drawStyles[0].run();
            for (int i = before; i < content.getChildCount(); i++) dependents.add(content.getChildAt(i));
            dim[0] = () -> {
                boolean on = settings.getInt("crossfade_duration_ms", 0) > 0;
                for (View v : dependents) v.setAlpha(on ? 1f : 0.5f);
            };
            dim[0].run();
            group(c, content, "Silence");
            switchRow(c, content, SoundIcons.SILENCE, "Skip silence", "Trim long quiet gaps at the start and end of songs", prefs.getBoolean("trim", false), (b, on) -> {
                prefs.edit().putBoolean("trim", on).apply(); SoundFx.changed();
            });
            hint(c, content, "For the smoothest blends, keep Preload upcoming songs on in Playback.");
        });
    }

    static final class Graph extends View {
        interface Listener { void moved(int band, float value); void done(); }
        Listener listener;
        private final float[] bands = new float[SoundFx.BANDS.length];
        private float bass, preamp;
        private boolean on;
        private int dragging = -1;
        private float last;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                dot = new Paint(Paint.ANTI_ALIAS_FLAG), labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG), bubble = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path curve = new Path(), area = new Path();
        private final double[][] k = new double[SoundFx.BANDS.length + 1][5];

        Graph(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(dp(c, 2.5f)); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND);
            grid.setStyle(Paint.Style.STROKE); grid.setStrokeWidth(Math.max(1, dp(c, 1))); grid.setColor(outline());
            fill.setStyle(Paint.Style.FILL);
            labelPaint.setTextSize(dp(c, 10)); labelPaint.setColor(muted()); labelPaint.setTypeface(PlaybackSettingsUi.font(c, 0));
            bubble.setTextSize(dp(c, 12)); bubble.setTypeface(PlaybackSettingsUi.font(c, 1));
            Lang.describe(this, "Equalizer curve. Use Adjust each band below for sliders.");
            setFocusable(false);
        }

        void set(SoundFx.Profile p) {
            System.arraycopy(p.bands, 0, bands, 0, bands.length);
            bass = p.bass; preamp = p.preamp; on = p.on;
            invalidate();
        }

        private float left() { return dp(getContext(), 30); }
        private float right() { return getWidth() - dp(getContext(), 10); }
        private float top() { return dp(getContext(), 22); }
        private float bottom() { return getHeight() - dp(getContext(), 24); }
        private float x(double f) { return (float) (left() + (right() - left()) * Math.log(f / 20.0) / Math.log(1000.0)); }
        private float y(double db) { double v = Math.max(-15, Math.min(15, db)); return (float) (top() + (bottom() - top()) * (15 - v) / 30.0); }
        private float dbAt(float yy) { return (float) (15 - (yy - top()) / (bottom() - top()) * 30.0); }

        protected void onDraw(Canvas c) {
            int accent = on ? brand() : muted();
            for (int v = -12; v <= 12; v += 6) {
                float yy = y(v);
                grid.setAlpha(v == 0 ? 255 : 110);
                c.drawLine(left(), yy, right(), yy, grid);
                String t = v > 0 ? "+" + v : String.valueOf(v);
                c.drawText(t, dp(getContext(), 2), yy + dp(getContext(), 3.5f), labelPaint);
            }
            int count = 0;
            for (int i = 0; i < SoundFx.BANDS.length; i++) SoundProcessor.peaking(SoundFx.BANDS[i], bands[i], 1.41, 48000, k[count++]);
            SoundProcessor.shelf(105, bass, 48000, k[count++]);
            curve.reset(); area.reset();
            int steps = 120;
            for (int s = 0; s <= steps; s++) {
                double f = 20 * Math.pow(1000, s / (double) steps);
                double total = on ? preamp : 0;
                for (int i = 0; i < count; i++) total += SoundProcessor.response(k[i], f, 48000);
                if (!on) total = 0;
                float xx = x(f), yy = y(total);
                if (s == 0) { curve.moveTo(xx, yy); area.moveTo(xx, y(0)); area.lineTo(xx, yy); } else { curve.lineTo(xx, yy); area.lineTo(xx, yy); }
            }
            area.lineTo(right(), y(0)); area.close();
            fill.setColor((accent & 0xffffff) | 0x30000000);
            c.drawPath(area, fill);
            line.setColor(accent);
            c.drawPath(curve, line);
            float radius = dp(getContext(), 7);
            for (int i = 0; i < SoundFx.BANDS.length; i++) {
                float xx = x(SoundFx.BANDS[i]), yy = y(bands[i]);
                dot.setStyle(Paint.Style.FILL); dot.setColor(background());
                c.drawCircle(xx, yy, (i == dragging ? radius * 1.5f : radius) + dp(getContext(), 2), dot);
                dot.setColor(on ? brand() : raised());
                c.drawCircle(xx, yy, i == dragging ? radius * 1.5f : radius, dot);
                dot.setStyle(Paint.Style.STROKE); dot.setStrokeWidth(dp(getContext(), 1.5f)); dot.setColor(accent);
                c.drawCircle(xx, yy, i == dragging ? radius * 1.5f : radius, dot);
                String name = SoundFx.BAND_NAMES[i];
                c.drawText(name, xx - labelPaint.measureText(name) / 2, getHeight() - dp(getContext(), 6), labelPaint);
            }
            if (dragging >= 0) {
                String t = db(bands[dragging]) + " · " + (SoundFx.BANDS[dragging] >= 1000 ? SoundFx.BANDS[dragging] / 1000 + " kHz" : SoundFx.BANDS[dragging] + " Hz");
                float w = bubble.measureText(t) + dp(getContext(), 20), h = dp(getContext(), 26);
                float xx = Math.max(left(), Math.min(right() - w, x(SoundFx.BANDS[dragging]) - w / 2)), yy = Math.max(0, y(bands[dragging]) - h - dp(getContext(), 16));
                dot.setStyle(Paint.Style.FILL); dot.setColor(raised());
                c.drawRoundRect(xx, yy, xx + w, yy + h, h / 2, h / 2, dot);
                bubble.setColor(text());
                c.drawText(t, xx + dp(getContext(), 10), yy + h / 2 + dp(getContext(), 4), bubble);
            }
        }

        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float best = Float.MAX_VALUE; int pick = -1;
                    for (int i = 0; i < SoundFx.BANDS.length; i++) { float d = Math.abs(x(SoundFx.BANDS[i]) - e.getX()); if (d < best) { best = d; pick = i; } }
                    if (pick < 0 || best > dp(getContext(), 28)) return false;
                    dragging = pick; last = bands[pick];
                    getParent().requestDisallowInterceptTouchEvent(true);
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragging < 0) return false;
                    float v = Math.max(-12f, Math.min(12f, Math.round(dbAt(e.getY()) * 2) / 2f));
                    if (Math.abs(v) <= 0.5f) v = 0f;
                    if (v != bands[dragging]) {
                        if (v == 0f || Math.abs(v) == 12f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        bands[dragging] = v;
                        if (listener != null) listener.moved(dragging, v);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: {
                    if (dragging < 0) return false;
                    dragging = -1; invalidate();
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (listener != null) listener.done();
                    return true;
                }
                default: return dragging >= 0;
            }
        }
    }
}
