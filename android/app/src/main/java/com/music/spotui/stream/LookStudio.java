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
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import org.json.JSONArray;

/** Framework component for look studio. */
public final class LookStudio {
    private static final int BG = 0xff182225, SURFACE = 0xff202b2f, RAISED = 0xff2b363a, SOFT = 0xff344044, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, ACCENT = 0xffbeebff, OUTLINE = 0xff405158, HIGH = 0xffff5364, MUTED = 0xffa6bcc6;
    private final Context context;
    private final Typeface regular, bold;
    private Dialog dialog;
    private Looks.Look picked, active, working;
    private int pickedSaved = -1;
    private boolean useColors = true;
    private String section = Looks.NAV;
    private LookPreview hero, live;
    private LinearLayout controls, sectionTabs;
    private TextView undoButton, snack;
    private final ArrayList<Looks.Look> history = new ArrayList<>();
    private boolean inEditor, advanced;
    private TextView titleView;
    private Runnable hideSnack;

    private LookStudio(Context c) { context = c; regular = PlaybackSettingsUi.font(c, 0); bold = PlaybackSettingsUi.font(c, 1); }

    public static void open(Context c) { new LookStudio(c).show(); }

    static int[] currentColors() { int[] p = new int[ThemeStore.DEFAULT.length]; for (int i = 0; i < p.length; i++) p[i] = ThemeStore.map(ThemeStore.DEFAULT[i]); return p; }

    private int color(int c) { return ThemeStore.map(c); }
    private int dp(float n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }
    private TextView label(String s, float size, boolean heavy, int color) { TextView t = new TextView(context); Lang.setText(t, s); t.setTextSize(size); t.setTextColor(color); t.setTypeface(heavy ? bold : regular); t.setIncludeFontPadding(false); return t; }
    private LinearLayout column() { LinearLayout l = new LinearLayout(context); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(context); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private GradientDrawable shape(int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private Drawable ripple(Drawable content) { return new RippleDrawable(ColorStateList.valueOf(0x24ffffff), content, content == null ? new ColorDrawable(-1) : null); }
    private LinearLayout.LayoutParams margins(int w, int h, int l, int t, int r, int b) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMargins(dp(l), dp(t), dp(r), dp(b)); return p; }
    private TextView action(String text, float size, String description, Runnable run) {
        TextView t = label(text, size, true, color(TEXT)); t.setGravity(17); t.setMinWidth(dp(48)); t.setMinHeight(dp(48)); t.setFocusable(true); Lang.describe(t, description); t.setBackground(ripple(null)); t.setOnClickListener(v -> run.run()); return t;
    }
    private TextView button(String text, boolean primary, Runnable run) {
        TextView t = label(text, 15, true, primary ? color(BG) : color(TEXT)); t.setGravity(17); t.setMinHeight(dp(52)); t.setPadding(dp(18), 0, dp(18), 0); t.setFocusable(true);
        GradientDrawable d;
        if (primary) { d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{color(ACCENT), LookGlass.mix(color(ACCENT), color(HIGH), 0.35f)}); d.setCornerRadius(dp(26)); }
        else d = shape(color(RAISED), 26);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), d, null)); t.setOnClickListener(v -> run.run()); return t;
    }

    private void show() {
        active = Looks.active(context);
        picked = active.copy(active.name);
        pickedSaved = savedIndex(active);
        dialog = new Dialog(context, android.R.style.Theme_Material_NoActionBar) { @Override public void onBackPressed() { back(); } };
        dialog.show(); dialog.getWindow().setLayout(-1, -1); androidx.core.view.WindowCompat.setDecorFitsSystemWindows(dialog.getWindow(), false);
        gallery();
    }

    private int savedIndex(Looks.Look l) {
        if (Looks.presetIndex(l) >= 0) return -1;
        JSONArray all = Looks.saved(context);
        for (int i = 0; i < all.length(); i++) { Looks.Look s = Looks.savedAt(context, i); if (s != null && s.same(l)) return i; }
        return -1;
    }

    private void back() {
        if (!inEditor) { dialog.dismiss(); return; }
        if (!history.isEmpty()) {
            Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Leave without saving?"), "Your changes to this look are not applied yet."), "Keep editing", null), "Leave", (d, w) -> gallery()).show();
        } else gallery();
    }

    private LinearLayout chrome(String title, boolean editor) {
        FrameLayout frame = new FrameLayout(context); frame.setBackgroundColor(color(BG));
        LinearLayout root = column(); frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout barRow = row(); barRow.setBackgroundColor(color(BG));
        barRow.addView(action("‹", 28, editor ? "Back to looks" : "Close looks", this::back), new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView t = label(title, 18, true, color(TEXT)); t.setGravity(17); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); barRow.addView(t, new LinearLayout.LayoutParams(0, dp(56), 1));
        titleView = editor ? t : null;
        if (editor) { t.setFocusable(true); Lang.describe(t, "Rename this look"); t.setOnClickListener(v -> rename(working, -1, true)); }
        if (editor) { undoButton = action("↶", 22, "Undo", this::undo); barRow.addView(undoButton, new LinearLayout.LayoutParams(dp(56), dp(56))); refreshUndo(); }
        else { undoButton = null; TextView done = action("Done", 15, "Use the selected look and close", this::done); done.setTextColor(color(ACCENT)); barRow.addView(done, new LinearLayout.LayoutParams(dp(72), dp(56))); }
        root.addView(barRow);
        snack = label("", 14, false, color(TEXT)); snack.setPadding(dp(16), dp(14), dp(16), dp(14)); snack.setBackground(shape(color(SOFT), 14)); snack.setElevation(dp(6)); snack.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM); sp.setMargins(dp(16), 0, dp(16), dp(16)); frame.addView(snack, sp);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, i) -> { androidx.core.graphics.Insets b = i.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()); androidx.core.graphics.Insets k = i.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()); v.setPadding(b.left, b.top, b.right, Math.max(b.bottom, k.bottom)); return i; });
        dialog.setContentView(frame);
        dialog.getWindow().setStatusBarColor(color(BG)); dialog.getWindow().setNavigationBarColor(color(BG));
        frame.requestApplyInsets();
        return root;
    }

    private void message(String text) {
        if (snack == null) return;
        Lang.setText(snack, text); snack.setVisibility(View.VISIBLE); snack.announceForAccessibility(text);
        if (hideSnack != null) snack.removeCallbacks(hideSnack);
        TextView current = snack; hideSnack = () -> current.setVisibility(View.GONE); snack.postDelayed(hideSnack, 3200);
    }

    private int[] colorsFor(Looks.Look l, boolean withColors) { return withColors && l.palette != null ? ThemeStore.palette(l.palette) : currentColors(); }

    private void gallery() {
        inEditor = false; history.clear(); live = null;
        LinearLayout root = chrome("Style", false);
        ScrollView scroll = new ScrollView(context); LinearLayout body = column(); body.setPadding(0, dp(4), 0, dp(40)); scroll.addView(body); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout stage = new FrameLayout(context);
        GradientDrawable glow = new GradientDrawable(); glow.setGradientType(GradientDrawable.RADIAL_GRADIENT); glow.setGradientRadius(dp(260));
        glow.setColors(new int[]{LookGlass.alpha(color(ACCENT), 0.22f), LookGlass.alpha(color(BG), 0f)}); glow.setGradientCenter(0.5f, 0.45f);
        stage.setBackground(glow);
        hero = new LookPreview(context, picked, colorsFor(picked, useColors), true, 1.62f, regular, bold);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(dp(250), -2, Gravity.CENTER_HORIZONTAL); hp.setMargins(0, dp(10), 0, dp(14));
        stage.addView(hero, hp);
        body.addView(stage, new LinearLayout.LayoutParams(-1, -2));
        HorizontalScrollView strip = new HorizontalScrollView(context); strip.setHorizontalScrollBarEnabled(false); strip.setClipToPadding(false); strip.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout chips = row();
        View selectedChip = null;
        for (int i = 0; i < Looks.PRESETS.length; i++) { Looks.Look l = Looks.preset(i); View c = chip(l, -1); if (isPicked(l)) selectedChip = c; chips.addView(c, margins(-2, dp(46), 4, 0, 4, 0)); }
        JSONArray saved = Looks.saved(context);
        for (int i = 0; i < saved.length(); i++) { Looks.Look l = Looks.savedAt(context, i); if (l == null) continue; View c = chip(l, i); if (isPicked(l)) selectedChip = c; chips.addView(c, margins(-2, dp(46), 4, 0, 4, 0)); }
        chips.addView(newChip(), margins(-2, dp(46), 4, 0, 4, 0));
        strip.addView(chips); body.addView(strip);
        if (selectedChip != null) { View target = selectedChip; strip.post(() -> strip.scrollTo(Math.max(0, target.getLeft() - dp(40)), 0)); }
        LinearLayout info = column(); info.setPadding(dp(22), dp(18), dp(22), 0);
        LinearLayout titleRow = row();
        TextView name = label(picked.name, 24, true, color(TEXT)); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        boolean inUse = isActive(picked) && (!useColors || picked.palette == null || picked.palette.equals(ThemeStore.current(context)));
        TextView badge = label(inUse ? "In use" : "Preview", 12, true, inUse ? color(BG) : color(TEXT));
        badge.setPadding(dp(10), dp(4), dp(10), dp(4)); badge.setBackground(shape(inUse ? color(ACCENT) : color(RAISED), 12));
        titleRow.addView(badge);
        info.addView(titleRow);
        int preset = Looks.presetIndex(picked);
        TextView blurb = label(preset >= 0 ? Looks.BLURBS[preset] : describe(picked), 14, false, color(MUTED)); blurb.setLineSpacing(dp(3), 1f); blurb.setPadding(0, dp(8), 0, 0);
        info.addView(blurb);
        if (!inUse) { TextView tip = label("Tap Done to use it.", 13, true, color(ACCENT)); tip.setPadding(0, dp(8), 0, 0); info.addView(tip); }
        body.addView(info);
        if (picked.palette != null) {
            LinearLayout colorRow = row(); colorRow.setPadding(dp(22), dp(18), dp(14), dp(4));
            LinearLayout texts = column();
            texts.addView(label("Use its colors", 15, true, color(TEXT)));
            TextView sub = label((picked.paletteName == null ? picked.name : picked.paletteName) + " palette. Off keeps your theme colors.", 12, false, color(MUTED)); sub.setPadding(0, dp(4), 0, 0); texts.addView(sub);
            colorRow.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
            colorRow.addView(dots(ThemeStore.palette(picked.palette), 16), margins(-2, -2, 8, 0, 8, 0));
            android.widget.Switch toggle = new android.widget.Switch(context); toggle.setChecked(useColors);
            toggle.setThumbTintList(ColorStateList.valueOf(useColors ? color(ACCENT) : color(TEXT2))); toggle.setTrackTintList(ColorStateList.valueOf(LookGlass.alpha(color(ACCENT), 0.4f)));
            toggle.setOnCheckedChangeListener((b, on) -> { useColors = on; gallery(); });
            colorRow.addView(toggle);
            body.addView(colorRow);
        }
        LinearLayout actions = row(); actions.setPadding(dp(18), dp(18), dp(18), 0);
        boolean mine = pickedSaved >= 0;
        actions.addView(pill("✎", "Customize", () -> editor(picked)), weighted(0, 0, 4, 0));
        if (mine) actions.addView(pill("Aa", "Rename", () -> rename(picked, pickedSaved, false)), weighted(4, 0, 4, 0));
        actions.addView(pill("↗", "Share", () -> share(picked)), weighted(4, 0, 4, 0));
        actions.addView(pill("⤓", "Import", this::importCode), weighted(4, 0, 0, 0));
        body.addView(actions);
        if (mine) {
            TextView del = label("Delete " + picked.name, 13, true, color(TEXT2)); del.setPadding(dp(22), dp(16), dp(22), 0); del.setFocusable(true);
            Looks.Look target = picked; int at = pickedSaved;
            del.setOnClickListener(v -> confirmDelete(target, at));
            body.addView(del);
        }
        body.addView(themesCard(), margins(-1, -2, 16, 22, 16, 0));
        TextView note = label("Glass needs Android 12 or newer. Refraction and rainbow edges need Android 13.", 12, false, color(TEXT2)); note.setPadding(dp(22), dp(14), dp(22), 0); body.addView(note);
    }

    private boolean isPicked(Looks.Look l) { return picked != null && picked.name.equals(l.name) && picked.same(l); }
    private boolean isActive(Looks.Look l) { return active != null && active.name.equals(l.name) && Looks.sane(active).same(Looks.sane(l)); }

    private LinearLayout dots(int[] p, int size) {
        LinearLayout sw = row();
        int[] roles = {0, 2, 6, 8};
        for (int i = 0; i < roles.length; i++) {
            View dot = new View(context); GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(p[roles[i]]); g.setStroke(dp(1), 0x40ffffff); dot.setBackground(g);
            sw.addView(dot, margins(dp(size), dp(size), i == 0 ? 0 : -size / 3, 0, 0, 0));
        }
        return sw;
    }

    private View pill(String glyph, String text, Runnable run) {
        LinearLayout tile = column(); tile.setGravity(17); tile.setMinimumHeight(dp(68)); tile.setPadding(dp(4), dp(8), dp(4), dp(8));
        TextView g = label(glyph, 19, true, color(ACCENT)); g.setGravity(17); tile.addView(g, new LinearLayout.LayoutParams(-1, -2));
        TextView n = label(text, 12.5f, true, color(TEXT)); n.setGravity(17); n.setSingleLine(true); n.setEllipsize(TextUtils.TruncateAt.END); n.setPadding(0, dp(6), 0, 0);
        tile.addView(n, new LinearLayout.LayoutParams(-1, -2));
        tile.setFocusable(true); Lang.describe(tile, text);
        tile.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), shape(color(SURFACE), 18), null)); tile.setOnClickListener(v -> run.run());
        return tile;
    }

    private View themesCard() {
        LinearLayout card = row(); card.setPadding(dp(16), dp(14), dp(12), dp(14));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{LookGlass.mix(color(SURFACE), color(ACCENT), 0.12f), LookGlass.mix(color(SURFACE), color(HIGH), 0.10f)});
        bg.setCornerRadius(dp(18)); bg.setStroke(dp(1), LookGlass.alpha(color(OUTLINE), 0.8f));
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff), bg, null));
        View swatch = new View(context);
        GradientDrawable sg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{color(ACCENT), color(HIGH), LookGlass.mix(color(ACCENT), 0xff7b2ff7, 0.5f)}); sg.setShape(GradientDrawable.OVAL);
        swatch.setBackground(sg);
        card.addView(swatch, margins(dp(38), dp(38), 0, 0, 14, 0));
        LinearLayout texts = column();
        texts.addView(label("Just the colors?", 15, true, color(TEXT)));
        TextView sub = label("Pick or make a palette in Themes", 12, false, color(MUTED)); sub.setPadding(0, dp(3), 0, 0); texts.addView(sub);
        card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(label("›", 26, false, color(TEXT)));
        card.setFocusable(true); Lang.describe(card, "Open Themes");
        card.setOnClickListener(v -> { dialog.dismiss(); ThemeStudio.open(context); });
        return card;
    }

    private LinearLayout.LayoutParams weighted(int l, int t, int r, int b) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); p.setMargins(dp(l), dp(t), dp(r), dp(b)); return p; }

    private String describe(Looks.Look l) {
        String nav = Looks.KEYS[Looks.NAV_LAYOUT].format(l.f(Looks.NAV_LAYOUT)) + " " + Looks.MATERIALS[l.i(Looks.NAV_MATERIAL)].toLowerCase(java.util.Locale.ROOT) + " tab bar";
        String mini = Looks.KEYS[Looks.MINI_SHAPE].format(l.f(Looks.MINI_SHAPE)).toLowerCase(java.util.Locale.ROOT) + " " + Looks.MATERIALS[l.i(Looks.MINI_MATERIAL)].toLowerCase(java.util.Locale.ROOT) + " mini player";
        return "Your look. " + nav + ", " + mini + ", " + Looks.FONTS[l.i(Looks.FONT)] + " font.";
    }

    private View chip(Looks.Look l, int savedAt) {
        boolean on = isPicked(l), using = isActive(l);
        LinearLayout c = row(); c.setPadding(dp(12), 0, dp(16), 0);
        GradientDrawable bg = shape(on ? color(ACCENT) : color(SURFACE), 23);
        if (!on) bg.setStroke(dp(using ? 2 : 1), using ? color(ACCENT) : LookGlass.alpha(color(OUTLINE), 0.9f));
        c.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), bg, null));
        c.addView(dots(l.palette == null ? currentColors() : ThemeStore.palette(l.palette), 14), margins(-2, -2, 0, 0, 10, 0));
        TextView n = label(l.name, 14, true, on ? color(BG) : color(TEXT)); n.setSingleLine(true); n.setMaxWidth(dp(170)); n.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(n);
        c.setFocusable(true); Lang.describe(c, l.name + (on ? ", selected" : "") + (using ? ", in use" : ""));
        c.setOnClickListener(v -> { if (on) return; picked = l.copy(l.name); pickedSaved = savedAt; gallery(); });
        if (savedAt >= 0) c.setOnLongClickListener(v -> { menu(l, savedAt); return true; });
        return c;
    }

    private View newChip() {
        TextView t = label("+  New look", 14, true, color(ACCENT)); t.setGravity(17); t.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable bg = shape(color(SURFACE), 23); bg.setStroke(dp(1.5f), color(OUTLINE), dp(6), dp(5));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), bg, null));
        t.setFocusable(true); Lang.describe(t, "Make your own look, starting from " + picked.name);
        t.setOnClickListener(v -> editor(picked));
        return t;
    }

    private void menu(Looks.Look l, int at) {
        String[] items = {"Edit", "Rename", "Share look code", "Delete"};
        Lang.title(new AlertDialog.Builder(context), l.name).setItems(items, (d, w) -> {
            if (w == 0) { picked = l.copy(l.name); pickedSaved = at; editor(l); }
            else if (w == 1) rename(l, at, false);
            else if (w == 2) share(l);
            else confirmDelete(l, at);
        }).show();
    }

    private void confirmDelete(Looks.Look l, int at) {
        Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Delete " + l.name + "?"), "If it is in use, it stays on until you pick another look."), "Cancel", null), "Delete", (x, y) -> { Looks.forget(context, at); if (pickedSaved == at) { picked = active.copy(active.name); pickedSaved = savedIndex(active); } gallery(); message(l.name + " deleted"); }).show();
    }

    private void rename(Looks.Look l, int at, boolean inEditorNow) {
        LinearLayout box = column(); box.setPadding(dp(22), dp(4), dp(22), 0);
        EditText input = new EditText(context); input.setSingleLine(true); input.setText(l.name); input.setSelectAllOnFocus(true); input.setTypeface(regular);
        box.addView(input);
        AlertDialog d = Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(context), "Name this look").setView(box), "Cancel", null), "Save", null).create();
        d.show();
        input.requestFocus();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = input.getText().toString().trim();
            String problem = nameProblem(n, l.name);
            if (problem != null) { input.setError(problem); return; }
            d.dismiss();
            if (inEditorNow) { working.name = n; if (titleView != null) Lang.setText(titleView, n + "  ✎"); return; }
            boolean wasActive = isActive(l);
            Looks.forget(context, at);
            l.name = n;
            int now = Looks.keep(context, l);
            if (wasActive) { Looks.save(context, l); active = Looks.active(context); }
            picked = l.copy(n); pickedSaved = now;
            gallery(); message("Renamed to " + n);
        });
    }

    private String nameProblem(String n, String current) {
        if (n.isEmpty()) return "Give it a name";
        if (n.length() > 40) return "Keep it under 40 characters";
        for (String p : Looks.PRESETS) if (p.equalsIgnoreCase(n)) return "That name belongs to a built-in look";
        if (!n.equalsIgnoreCase(current)) {
            JSONArray all = Looks.saved(context);
            for (int i = 0; i < all.length(); i++) { org.json.JSONObject o = all.optJSONObject(i); if (o != null && o.optString("n").equalsIgnoreCase(n)) return "You already have a look with that name"; }
        }
        return null;
    }

    private void done() {
        boolean colorsChange = useColors && picked.palette != null && !picked.palette.equals(ThemeStore.current(context));
        if (isActive(picked) && !colorsChange) { dialog.dismiss(); return; }
        apply(picked, useColors);
    }

    private void apply(Looks.Look l, boolean withColors) {
        Looks.Look chosen = Looks.sane(l.copy(l.name));
        if (!Looks.save(context, chosen)) { Lang.toast(context, "Could not save the look", Toast.LENGTH_SHORT).show(); return; }
        if (withColors && chosen.palette != null) ThemeStore.apply(context, chosen.paletteName == null ? chosen.name : chosen.paletteName, chosen.palette);
        LookUi.init(context);
        active = chosen;
        dialog.dismiss();
        Context c = context; while (c instanceof android.content.ContextWrapper && !(c instanceof Activity)) c = ((android.content.ContextWrapper) c).getBaseContext();
        if (c instanceof Activity) { Activity a = (Activity) c; a.getWindow().getDecorView().postDelayed(a::recreate, 120); }
    }

    private void share(Looks.Look l) {
        String code = Looks.share(l);
        try { ClipboardManager clip = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE); clip.setPrimaryClip(ClipData.newPlainText("Spotishit look", code)); } catch (Throwable ignored) { }
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Spotishit look \"" + l.name + "\"\n" + code);
        Intent chooser = Intent.createChooser(send, "Share " + l.name);
        if (!(context instanceof Activity)) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { context.startActivity(chooser); } catch (Throwable e) { message("Look code copied"); }
    }

    private void importCode() {
        LinearLayout box = column(); box.setPadding(dp(22), dp(4), dp(22), 0);
        EditText input = new EditText(context); input.setMinLines(3); input.setGravity(Gravity.TOP); Lang.setHint(input, "Paste a Spotishit look code"); input.setTypeface(regular);
        try {
            ClipboardManager clip = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            CharSequence text = clip.hasPrimaryClip() ? clip.getPrimaryClip().getItemAt(0).coerceToText(context) : null;
            if (text != null && text.toString().contains(Looks.CODE)) input.setText(text);
        } catch (Throwable ignored) { }
        box.addView(input);
        AlertDialog d = Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(context), "Import a look").setView(box), "Cancel", null), "Preview", null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try { Looks.Look l = Looks.shared(input.getText().toString()); d.dismiss(); l.name = Looks.unique(context, l.name); int at = Looks.keep(context, l); picked = l; pickedSaved = at; gallery(); message(l.name + " added to your looks"); }
            catch (Exception e) { input.setError(e.getMessage()); }
        });
    }

    private void editor(Looks.Look base) {
        inEditor = true; history.clear();
        working = Looks.sane(base.copy(Looks.presetIndex(base) >= 0 ? Looks.unique(context, "My " + base.name) : base.name));
        if (working.palette == null) { working.palette = ThemeStore.current(context); working.paletteName = ThemeStore.currentName(context); }
        LinearLayout root = chrome(working.name + "  ✎", true);
        advanced = false;
        FrameLayout stage = new FrameLayout(context);
        GradientDrawable glow = new GradientDrawable(); glow.setGradientType(GradientDrawable.RADIAL_GRADIENT); glow.setGradientRadius(dp(200));
        glow.setColors(new int[]{LookGlass.alpha(color(ACCENT), 0.18f), LookGlass.alpha(color(BG), 0f)}); stage.setBackground(glow);
        live = new LookPreview(context, working, ThemeStore.palette(working.palette), true, 1.62f, regular, bold);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(168), -2, Gravity.CENTER_HORIZONTAL); lp.setMargins(0, dp(4), 0, dp(10));
        stage.addView(live, lp);
        root.addView(stage, new LinearLayout.LayoutParams(-1, -2));
        HorizontalScrollView tabScroll = new HorizontalScrollView(context); tabScroll.setHorizontalScrollBarEnabled(false); tabScroll.setPadding(dp(12), 0, dp(12), dp(6)); tabScroll.setClipToPadding(false);
        sectionTabs = row(); tabScroll.addView(sectionTabs); root.addView(tabScroll);
        ScrollView scroll = new ScrollView(context); controls = column(); controls.setPadding(dp(20), dp(4), dp(20), dp(24)); scroll.addView(controls);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bottom = row(); bottom.setPadding(dp(16), dp(10), dp(16), dp(10)); bottom.setBackgroundColor(color(SURFACE));
        bottom.addView(button("Save", false, this::saveAs), weighted(0, 0, 6, 0));
        bottom.addView(button("Save and use", true, () -> { String problem = nameProblem(working.name, working.name); if (problem != null) { rename(working, -1, true); return; } working = Looks.sane(working); int at = Looks.keep(context, working); pickedSaved = at; apply(working, true); }), weighted(6, 0, 0, 0));
        root.addView(bottom);
        section = Looks.NAV;
        tabs();
        fill();
    }

    private void tabs() {
        sectionTabs.removeAllViews();
        ArrayList<String> all = new ArrayList<>(); for (String s : Looks.SECTIONS) all.add(s); all.add("Colors");
        for (String s : all) {
            boolean on = s.equals(section);
            TextView t = label(s, 14, true, on ? color(BG) : color(TEXT));
            t.setGravity(17); t.setMinHeight(dp(40)); t.setPadding(dp(16), 0, dp(16), 0);
            t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), shape(on ? color(ACCENT) : color(RAISED), 20), null));
            t.setFocusable(true); Lang.describe(t, s + (on ? ", selected" : ""));
            t.setOnClickListener(v -> { section = s; advanced = false; tabs(); fill(); });
            sectionTabs.addView(t, margins(-2, -2, 4, 0, 4, 0));
        }
    }

    private void fill() {
        controls.removeAllViews();
        if (section.equals("Colors")) { colors(); return; }
        if (section.equals(Looks.GLASS) && !working.glass()) {
            TextView hint = label("Glass settings show when the tab bar or mini player uses the Glass material.", 13, false, color(MUTED));
            hint.setPadding(dp(14), dp(12), dp(14), dp(12)); hint.setBackground(shape(color(SURFACE), 14));
            controls.addView(hint, margins(-1, -2, 0, 8, 0, 4));
            TextView make = button("Make the tab bar and mini player glass", false, () -> { push(); working.set(Looks.NAV_MATERIAL, Looks.GLASSY).set(Looks.MINI_MATERIAL, Looks.GLASSY); changed(); fill(); });
            controls.addView(make, margins(-1, -2, 0, 10, 0, 4));
        }
        boolean more = false;
        for (int k = 0; k < Looks.KEYS.length; k++) {
            Looks.Key key = Looks.KEYS[k];
            if (!key.section.equals(section) || Looks.HIDDEN_KEYS.contains(key.id)) continue;
            if (Looks.ADVANCED.contains(key.id)) { more = true; if (!advanced) continue; }
            if (key.kind == Looks.CHOICE) choice(k); else range(k);
        }
        if (more) {
            TextView toggle = label(advanced ? "Fewer options" : "More options", 14, true, color(TEXT));
            toggle.setGravity(17); toggle.setMinHeight(dp(44)); toggle.setFocusable(true);
            toggle.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), shape(color(SURFACE), 22), null));
            toggle.setOnClickListener(v -> { advanced = !advanced; fill(); });
            controls.addView(toggle, margins(-1, -2, 0, 18, 0, 0));
        }
        TextView reset = label("Reset this section", 13, true, color(ACCENT)); reset.setPadding(0, dp(18), 0, dp(4)); reset.setFocusable(true);
        reset.setOnClickListener(v -> resetSection());
        controls.addView(reset);
    }

    private void resetSection() {
        push();
        Looks.Look base = new Looks.Look("");
        int preset = -1;
        for (int i = 0; i < Looks.PRESETS.length; i++) if (working.name.startsWith(Looks.PRESETS[i])) preset = i;
        if (preset > 0) base = Looks.preset(preset);
        for (int k = 0; k < Looks.KEYS.length; k++) if (Looks.KEYS[k].section.equals(section)) working.v[k] = base.v[k];
        changed(); fill();
    }

    private TextView heading(String text, String value) {
        LinearLayout r = row(); r.setPadding(0, dp(18), 0, dp(8));
        TextView t = label(text, 15, true, color(TEXT)); r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView v = label(value, 13, true, color(ACCENT)); r.addView(v);
        controls.addView(r);
        return v;
    }

    private void hint(String text) {
        if (text == null || text.isEmpty()) return;
        TextView h = label(text, 12, false, color(MUTED)); h.setLineSpacing(dp(2), 1f); h.setPadding(0, 0, 0, dp(10)); controls.addView(h);
    }

    private void choice(int k) {
        Looks.Key key = Looks.KEYS[k];
        heading(key.label, "");
        hint(key.hint);
        FlowRow flow = new FlowRow(context, dp(8));
        for (int i = 0; i < key.options.length; i++) {
            final int value = i;
            boolean on = working.i(k) == i;
            TextView chip = label(key.options[i], 14, on, on ? color(BG) : color(TEXT));
            chip.setGravity(17); chip.setMinHeight(dp(40)); chip.setPadding(dp(16), 0, dp(16), 0);
            GradientDrawable d = shape(on ? color(ACCENT) : color(SURFACE), 20); if (!on) d.setStroke(dp(1), LookGlass.alpha(color(OUTLINE), 0.9f));
            chip.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), d, null));
            chip.setFocusable(true); Lang.describe(chip, key.label + " " + key.options[i] + (on ? ", selected" : ""));
            chip.setOnClickListener(v -> { if (working.i(k) == value) return; push(); working.set(k, value); changed(); fill(); });
            flow.addView(chip);
        }
        controls.addView(flow, new LinearLayout.LayoutParams(-1, -2));
    }

    private void range(int k) {
        Looks.Key key = Looks.KEYS[k];
        TextView value = heading(key.label, key.format(working.f(k)));
        hint(key.hint);
        SeekBar bar = new SeekBar(context);
        int steps = Math.round((key.max - key.min) / key.step);
        bar.setMax(steps);
        if (k == Looks.NAV_HEIGHT) bar.setMin(Math.round((Looks.navFloor(working) - key.min) / key.step));
        bar.setProgress(Math.round((working.f(k) - key.min) / key.step));
        bar.setProgressTintList(ColorStateList.valueOf(color(ACCENT))); bar.setThumbTintList(ColorStateList.valueOf(color(ACCENT))); bar.setProgressBackgroundTintList(ColorStateList.valueOf(color(OUTLINE)));
        Lang.describe(bar, key.label);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            boolean pushed;
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (!user) return; if (!pushed) { push(); pushed = true; } working.set(k, key.min + p * key.step); Lang.setText(value, key.format(working.f(k))); changed(); }
            @Override public void onStartTrackingTouch(SeekBar s) { pushed = false; }
            @Override public void onStopTrackingTouch(SeekBar s) { pushed = false; }
        });
        controls.addView(bar, margins(-1, dp(36), -8, 0, -8, 4));
    }

    private void colors() {
        TextView intro = label("Colors travel with the look. Pick a palette, or keep the colors you have now.", 13, false, color(MUTED)); intro.setPadding(0, dp(8), 0, dp(8)); intro.setLineSpacing(dp(2), 1f);
        controls.addView(intro);
        ArrayList<String[]> options = new ArrayList<>();
        options.add(new String[]{"Your current colors", ThemeStore.current(context)});
        for (int i = 0; i < Looks.PALETTES.length; i++) options.add(new String[]{Looks.PALETTE_NAMES[i], Looks.PALETTES[i]});
        for (int i = 1; i < ThemeStore.NAMES.length; i++) options.add(new String[]{ThemeStore.NAMES[i], ThemeStore.PALETTES[i]});
        JSONArray mine = ThemeStore.saved(context);
        for (int i = 0; i < mine.length(); i++) { try { options.add(new String[]{mine.getJSONObject(i).getString("name"), mine.getJSONObject(i).getString("colors")}); } catch (Exception ignored) { } }
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (String[] o : options) {
            String pal; try { pal = ThemeStore.encode(ThemeStore.palette(o[1])); } catch (Exception e) { continue; }
            if (!seen.add(pal + "|" + o[0])) continue;
            boolean on = pal.equals(working.palette);
            LinearLayout r = row(); r.setPadding(dp(14), dp(10), dp(14), dp(10)); r.setMinimumHeight(dp(56));
            GradientDrawable bg = shape(color(SURFACE), 16); if (on) bg.setStroke(dp(2), color(ACCENT));
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), bg, null));
            int[] p = ThemeStore.palette(pal);
            LinearLayout sw = row();
            for (int k : new int[]{0, 2, 4, 6, 8}) { View dot = new View(context); GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(p[k]); g.setStroke(dp(1), 0x40ffffff); dot.setBackground(g); sw.addView(dot, margins(dp(20), dp(20), 0, 0, -5, 0)); }
            r.addView(sw, margins(-2, -2, 0, 0, 14, 0));
            TextView n = label(o[0], 14, true, color(TEXT)); r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
            if (on) r.addView(label("✓", 16, true, color(ACCENT)));
            r.setFocusable(true); Lang.describe(r, o[0] + (on ? ", selected" : ""));
            r.setOnClickListener(v -> { push(); working.palette = pal; working.paletteName = o[0].equals("Your current colors") ? ThemeStore.currentName(context) : o[0]; changed(); fill(); });
            controls.addView(r, margins(-1, -2, 0, 4, 0, 4));
        }
        TextView studio = button("Make a palette in Themes", false, () -> { dialog.dismiss(); ThemeStudio.open(context); });
        controls.addView(studio, margins(-1, -2, 0, 14, 0, 0));
    }

    private void push() {
        history.add(working.copy(working.name));
        if (history.size() > 60) history.remove(0);
        refreshUndo();
    }

    private void undo() {
        if (history.isEmpty()) return;
        working = history.remove(history.size() - 1);
        refreshUndo(); changed(); tabs(); fill();
    }

    private void refreshUndo() { if (undoButton != null) { undoButton.setAlpha(history.isEmpty() ? 0.35f : 1f); undoButton.setEnabled(!history.isEmpty()); } }

    private void changed() {
        Looks.Look fixed = Looks.sane(working);
        String note = null;
        if (Math.abs(fixed.f(Looks.NAV_HEIGHT) - working.f(Looks.NAV_HEIGHT)) > 0.01f) note = "Tab bar raised to " + Math.round(fixed.f(Looks.NAV_HEIGHT)) + " dp so the labels fit";
        else if (fixed.i(Looks.NAV_INDICATOR) != working.i(Looks.NAV_INDICATOR)) note = "Added a marker so you can see the current tab";
        else if (Math.abs(fixed.f(Looks.NAV_MARGIN) - working.f(Looks.NAV_MARGIN)) > 0.01f) note = "Floating bars keep a small gap from the edge";
        working = fixed;
        if (note != null) message(note);
        if (live != null) live.setLook(working, ThemeStore.palette(working.palette));
    }

    private void saveAs() {
        LinearLayout box = column(); box.setPadding(dp(22), dp(4), dp(22), 0);
        EditText input = new EditText(context); input.setSingleLine(true); input.setText(working.name); input.setSelectAllOnFocus(true); input.setTypeface(regular);
        box.addView(input);
        AlertDialog d = Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(context), "Name your look").setView(box), "Cancel", null), "Save", null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = input.getText().toString().trim();
            if (n.isEmpty()) { input.setError("Give it a name"); return; }
            for (String p : Looks.PRESETS) if (p.equalsIgnoreCase(n)) { input.setError("That name belongs to a built-in look"); return; }
            if (n.length() > 40) n = n.substring(0, 40);
            working.name = n;
            int at = Looks.keep(context, working);
            d.dismiss();
            picked = working.copy(n); pickedSaved = at; history.clear();
            gallery();
            message(n + " saved to your looks");
        });
    }

    static final class FlowRow extends ViewGroup {
        final int gap;
        FlowRow(Context c, int gap) { super(c); this.gap = gap; }
        @Override protected void onMeasure(int ws, int hs) {
            int max = MeasureSpec.getSize(ws), x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i); v.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                if (x > 0 && x + v.getMeasuredWidth() > max) { x = 0; y += line + gap; line = 0; }
                x += v.getMeasuredWidth() + gap; line = Math.max(line, v.getMeasuredHeight());
            }
            setMeasuredDimension(max, y + line);
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l, x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (x > 0 && x + v.getMeasuredWidth() > max) { x = 0; y += line + gap; line = 0; }
                v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
                x += v.getMeasuredWidth() + gap; line = Math.max(line, v.getMeasuredHeight());
            }
        }
    }
}
