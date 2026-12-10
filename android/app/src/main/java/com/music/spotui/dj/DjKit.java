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

package com.music.spotui.dj;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

final class DjKit {
    final Activity activity;
    final float density;
    final int bg;
    final int card;
    final int raised;
    final int soft;
    final int text;
    final int muted;
    final int accent;
    final int outline;
    final Typeface titleFont;
    final Typeface bodyFont;
    static final int RED = 0xffcc1631;
    static final int INK = 0xff210911;

    DjKit(Activity activity) {
        this.activity = activity;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.bg = 0xff0b0507;
        this.card = 0xff1a0b10;
        this.raised = 0xff2e111a;
        this.soft = 0xff45232c;
        this.text = 0xfffff5f6;
        this.muted = 0xffd9bcc3;
        this.accent = 0xffffa2af;
        this.outline = 0xff663541;
        this.titleFont = DjArt.title(activity);
        this.bodyFont = DjArt.body(activity);
    }

    int dp(float value) {
        return (int) (value * density + 0.5f);
    }

    TextView title(String value, float size, int color) {
        TextView t = new TextView(activity);
        com.music.spotui.stream.Lang.setText(t, value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(titleFont);
        t.setIncludeFontPadding(false);
        return t;
    }

    TextView bold(String value, float size, int color) {
        TextView t = new TextView(activity);
        com.music.spotui.stream.Lang.setText(t, value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(bodyFont);
        return t;
    }

    TextView plain(String value, float size, int color) {
        TextView t = new TextView(activity);
        com.music.spotui.stream.Lang.setText(t, value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    GradientDrawable stroke(int fill, int line, float radius) {
        GradientDrawable d = round(fill, radius);
        d.setStroke(dp(1), line);
        return d;
    }

    TextView button(String value, int fill, int ink) {
        TextView b = bold(value, 15, ink);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        action(b, round(fill, 24));
        return b;
    }

    TextView chip(String value, boolean on) {
        TextView c = bold(value, 13, text);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(6), dp(8), dp(6), dp(8));
        select(c, on);
        return c;
    }

    void select(TextView chip, boolean selected) {
        chip.setSelected(selected);
        chip.setTextColor(selected ? INK : text);
        action(chip, selected ? round(accent, 16) : stroke(raised, outline, 16));
    }

    void action(View view, Drawable surface) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x42ffffff), surface, null));
        view.setMinimumHeight(dp(48));
        view.setClickable(true);
        view.setFocusable(true);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
    }

    void disclosureState(TextView button, String label, boolean expanded) {
        com.music.spotui.stream.Lang.setText(button, label + (expanded ? "  ⌃" : "  ⌄"));
        com.music.spotui.stream.Lang.describe(button, (expanded ? "Hide " : "Show ") + label);
    }

    void reveal(View view) {
        view.animate().cancel();
        view.setAlpha(ValueAnimator.areAnimatorsEnabled() ? 0.5f : 1f);
        view.setVisibility(View.VISIBLE);
        if (view.getAlpha() < 1f) {
            view.animate().alpha(1f).setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    LinearLayout.LayoutParams wide(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        return lp;
    }

    LinearLayout.LayoutParams gap(int right) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(right);
        return lp;
    }

    LinearLayout column() {
        LinearLayout c = new LinearLayout(activity);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(activity);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(stroke(card, 0xff3a1d25, 22));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    TextView section(String value) {
        TextView t = title(value, 20, text);
        t.setPadding(dp(2), dp(20), 0, dp(10));
        t.setAccessibilityHeading(true);
        return t;
    }

    EditText field(LinearLayout parent, String name, String value, boolean secret) {
        TextView label = plain(name, 13, muted);
        parent.addView(label, wide(12));
        EditText e = new EditText(activity);
        e.setId(View.generateViewId());
        label.setLabelFor(e.getId());
        e.setText(value);
        e.setTextColor(text);
        e.setHintTextColor(muted);
        e.setTextSize(14);
        e.setSingleLine(true);
        e.setMinimumHeight(dp(48));
        e.setBackground(round(raised, 12));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (secret) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        parent.addView(e, wide(4));
        return e;
    }

    Switch toggle(LinearLayout parent, String name, boolean value) {
        Switch s = new Switch(activity);
        com.music.spotui.stream.Lang.setText(s, name);
        s.setTextColor(text);
        s.setTextSize(14);
        s.setChecked(value);
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[] {accent, muted}));
        s.setTrackTintList(new ColorStateList(states, new int[] {RED, soft}));
        s.setMinimumHeight(dp(48));
        s.setPadding(0, dp(8), 0, dp(8));
        parent.addView(s, wide(2));
        return s;
    }

    SeekBar slider() {
        SeekBar bar = new SeekBar(activity);
        bar.setMax(100);
        bar.setMinimumHeight(dp(48));
        bar.setProgressTintList(ColorStateList.valueOf(accent));
        bar.setThumbTintList(ColorStateList.valueOf(accent));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(outline));
        return bar;
    }

    View meter(String name, float value, String left, String right) {
        LinearLayout box = column();
        LinearLayout head = row();
        head.addView(bold(name, 13, text), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(plain(value < 0.36f ? left : value > 0.64f ? right : "in between", 12, muted));
        box.addView(head);
        FrameLayout track = new FrameLayout(activity);
        track.setBackground(round(soft, 4));
        View fill = new View(activity);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xffff6b78, RED});
        g.setCornerRadius(dp(4));
        fill.setBackground(g);
        track.addView(fill, new FrameLayout.LayoutParams(0, dp(7)));
        track.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            ViewGroup.LayoutParams lp = fill.getLayoutParams();
            int target = Math.max(dp(7), (int) ((r - l) * Math.max(0.02f, Math.min(1f, value))));
            if (lp.width != target) {
                lp.width = target;
                fill.setLayoutParams(lp);
            }
        });
        box.addView(track, wide(6));
        return box;
    }

    ImageView cover(int size, int radius) {
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(round(raised, radius));
        final float r = dp(radius);
        image.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        image.setClipToOutline(true);
        image.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return image;
    }

    void load(ImageView image, String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        try {
            com.bumptech.glide.Glide.with(activity).load(url).into(image);
        } catch (Throwable ignored) {
        }
    }

    Dialog page(String title, View right, View content, View footer) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(bg));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            window.setStatusBarColor(0xff38101d);
            window.setNavigationBarColor(bg);
        }
        LinearLayout frame = column();
        frame.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xff38101d, 0xff190910, bg, bg}));
        frame.setFocusableInTouchMode(true);
        frame.addView(topBar(title, dialog, right), wide(0));
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        frame.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        if (footer != null) {
            frame.addView(footer, wide(0));
        }
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            frame.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        dialog.setContentView(frame);
        frame.requestFocus();
        return dialog;
    }

    private LinearLayout topBar(String name, Dialog dialog, View right) {
        LinearLayout bar = row();
        bar.setPadding(dp(12), dp(4), dp(16), dp(4));
        TextView back = button("‹", raised, text);
        back.setTextSize(26);
        back.setMinimumWidth(dp(48));
        back.setPadding(dp(4), 0, dp(4), dp(3));
        com.music.spotui.stream.Lang.describe(back, "Back");
        back.setOnClickListener(v -> dialog.dismiss());
        bar.addView(back);
        TextView t = title(name, 20, text);
        t.setAccessibilityHeading(true);
        LinearLayout.LayoutParams heading = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        heading.setMarginStart(dp(10));
        heading.setMarginEnd(dp(8));
        bar.addView(t, heading);
        if (right != null) {
            bar.addView(right);
        }
        return bar;
    }
}
