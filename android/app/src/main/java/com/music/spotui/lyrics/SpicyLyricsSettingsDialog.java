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

package com.music.spotui.lyrics;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONObject;

/**
 * Native modal dialog matching the web renderer's in-lyrics settings sheet:
 * Spicy database client key, TTML import/remove, offset, early scroll, smooth scrolling,
 * horizontal lyric lines, romanization, and seek fade-in compensation.
 */
final class SpicyLyricsSettingsDialog extends Dialog {

    interface Host {
        SpicyNativeMotion.Config currentConfig();
        void onConfigEdited(SpicyNativeMotion.Config next);
        void onSaveCatalogKey(String key);
        void onOpenCatalogDashboard();
        void onClosed();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final SpicyLyrics.Bridge bridge;
    private final Host host;
    private final Typeface boldFont;
    private final Typeface regularFont;

    private TextView catalogStatus;
    private EditText catalogInput;
    private TextView ttmlStatus;
    private TextView ttmlImportBtn;
    private TextView ttmlRemoveBtn;
    private boolean polling;

    private final Runnable pollTtml = new Runnable() {
        @Override
        public void run() {
            if (!polling || !isShowing()) return;
            refreshTtmlStatus();
            main.postDelayed(this, 700L);
        }
    };

    SpicyLyricsSettingsDialog(
            Context context,
            SpicyLyrics.Bridge bridge,
            Host host,
            Typeface boldFont,
            Typeface regularFont) {
        super(context);
        this.bridge = bridge;
        this.host = host;
        this.boldFont = boldFont;
        this.regularFont = regularFont;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        buildUi(context);
    }

    private void buildUi(Context context) {
        if (getWindow() != null) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            getWindow().setDimAmount(0.45f);
        }

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2211C27);
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(1, dp(1)), 0x20FFFFFF);
        card.setBackground(bg);
        card.setPadding(dp(24), dp(24), dp(24), dp(24));

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(card, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView heading = label("Lyrics settings", 23f, 0xFFFFFFFF, true);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.bottomMargin = dp(18);
        card.addView(heading, hp);

        // Spicy Lyrics database section.
        LinearLayout catalogSection = sectionBox(context);
        catalogSection.addView(sectionTitle("Spicy Lyrics database"));
        catalogStatus = noteLabel("The shared native connection fetches the best available sync. A personal key is optional.");
        LinearLayout.LayoutParams csp = new LinearLayout.LayoutParams(-1, -2);
        csp.topMargin = dp(8);
        csp.bottomMargin = dp(10);
        catalogSection.addView(catalogStatus, csp);

        catalogInput = new EditText(context);
        catalogInput.setHint("Publishable client key (sl_pk_…)");
        catalogInput.setHintTextColor(0x70FFFFFF);
        catalogInput.setTextColor(0xFFFFFFFF);
        catalogInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        catalogInput.setTypeface(regularFont);
        catalogInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        catalogInput.setSingleLine(true);
        catalogInput.setContentDescription("Spicy Lyrics publishable client key");
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0x0AFFFFFF);
        inputBg.setCornerRadius(dp(10));
        inputBg.setStroke(Math.max(1, dp(1)), 0x35FFFFFF);
        catalogInput.setBackground(inputBg);
        catalogInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        catalogSection.addView(catalogInput, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout catalogActions = actionRow(context);
        catalogActions.addView(pillButton("Use my key", 12f, false, v -> {
            String value = catalogInput.getText() == null ? "" : catalogInput.getText().toString();
            host.onSaveCatalogKey(value);
        }), actionButtonParams());
        catalogActions.addView(pillButton("Use shared", 12f, false, v -> {
            host.onSaveCatalogKey("");
        }), actionButtonParams());
        catalogActions.addView(pillButton("Get my key", 12f, false, v -> {
            host.onOpenCatalogDashboard();
        }), actionButtonParams());
        catalogSection.addView(catalogActions);

        TextView catalogNote = noteLabel(
                "The shared public connection can reach its rate limit. Add Spicy Player from its app catalog to get a personal native key with a separate quota.");
        LinearLayout.LayoutParams cnp = new LinearLayout.LayoutParams(-1, -2);
        cnp.topMargin = dp(10);
        catalogSection.addView(catalogNote, cnp);
        card.addView(catalogSection);

        // Your TTML section.
        LinearLayout ttmlSection = sectionBox(context);
        ttmlSection.addView(sectionTitle("Your TTML"));
        ttmlStatus = noteLabel("Import a .ttml file for this track.");
        LinearLayout.LayoutParams tsp = new LinearLayout.LayoutParams(-1, -2);
        tsp.topMargin = dp(8);
        ttmlSection.addView(ttmlStatus, tsp);

        LinearLayout ttmlActions = actionRow(context);
        ttmlImportBtn = pillButton("Import TTML", 12f, false, v -> {
            LyricsImport.pick(bridge);
            main.postDelayed(this::refreshTtmlStatus, 300L);
        });
        ttmlRemoveBtn = pillButton("Remove", 12f, false, v -> {
            LyricsImport.remove(bridge);
            main.postDelayed(this::refreshTtmlStatus, 300L);
        });
        ttmlRemoveBtn.setVisibility(View.GONE);
        ttmlActions.addView(ttmlImportBtn, actionButtonParams());
        ttmlActions.addView(ttmlRemoveBtn, actionButtonParams());
        ttmlSection.addView(ttmlActions);

        TextView ttmlNote = noteLabel(
                "Your file is checked against this exact Spotify track, replaces other lyrics for it, and is saved inside downloads of this track.");
        LinearLayout.LayoutParams tnp = new LinearLayout.LayoutParams(-1, -2);
        tnp.topMargin = dp(10);
        ttmlSection.addView(ttmlNote, tnp);
        card.addView(ttmlSection);

        final SpicyNativeMotion.Config cfg = host.currentConfig();

        // Playback offset slider (-2000..2000, step 25).
        final TextView offsetReadout = valueLabel(cfg.offsetMs + " ms");
        card.addView(sliderHeader(context, "Playback offset", offsetReadout));
        SeekBar offsetBar = slider(context, 160, (cfg.offsetMs + 2000) / 25, "Playback offset",
                (progress, fromUser) -> {
                    int value = progress * 25 - 2000;
                    offsetReadout.setText(value + " ms");
                    if (fromUser) {
                        SpicyNativeMotion.Config next = host.currentConfig();
                        next.offsetMs = value;
                        host.onConfigEdited(next);
                    }
                });
        card.addView(offsetBar);
        card.addView(noteWithBottom("Negative values show lyrics earlier. Positive values delay them.", 14));

        // Early scroll slider (0..800, step 50).
        final TextView leadReadout = valueLabel(cfg.scrollLeadMs + " ms");
        card.addView(sliderHeader(context, "Early scroll", leadReadout));
        SeekBar leadBar = slider(context, 16, cfg.scrollLeadMs / 50, "Early scroll",
                (progress, fromUser) -> {
                    int value = progress * 50;
                    leadReadout.setText(value + " ms");
                    if (fromUser) {
                        SpicyNativeMotion.Config next = host.currentConfig();
                        next.scrollLeadMs = value;
                        host.onConfigEdited(next);
                    }
                });
        card.addView(leadBar);

        card.addView(toggleRow(context, "Smooth scrolling", cfg.smoothScroll, checked -> {
            SpicyNativeMotion.Config next = host.currentConfig();
            next.smoothScroll = checked;
            host.onConfigEdited(next);
        }));
        card.addView(toggleRow(context, "Horizontal lyric lines", cfg.horizontal, checked -> {
            SpicyNativeMotion.Config next = host.currentConfig();
            next.horizontal = checked;
            host.onConfigEdited(next);
        }));
        card.addView(toggleRow(context, "Romanized lyrics", cfg.romanized, checked -> {
            SpicyNativeMotion.Config next = host.currentConfig();
            next.romanized = checked;
            host.onConfigEdited(next);
        }));
        card.addView(noteWithBottom("Romanization appears when supplied with these lyrics.", 10));

        card.addView(toggleRow(context, "Seek fade-in compensation", cfg.seekCompensation, checked -> {
            SpicyNativeMotion.Config next = host.currentConfig();
            next.seekCompensation = checked;
            host.onConfigEdited(next);
        }));
        card.addView(noteWithBottom("Start 300 ms before a tapped lyric line.", 14));

        TextView done = pillButton("Done", 14f, true, v -> dismiss());
        LinearLayout.LayoutParams dpDone = new LinearLayout.LayoutParams(-2, -2);
        dpDone.gravity = Gravity.END;
        dpDone.topMargin = dp(8);
        card.addView(done, dpDone);

        setContentView(scroll);
        if (getWindow() != null) {
            int maxWidth = Math.min(dp(420), Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.90f));
            int maxHeight = Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.85f);
            getWindow().setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            card.setMinimumWidth(maxWidth);
            View root = (View) scroll.getParent();
            if (root != null) root.setPadding(0, 0, 0, 0);
            scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v.getHeight() > maxHeight && getWindow() != null) {
                    getWindow().setLayout(maxWidth, maxHeight);
                }
            });
        }

        updateCatalogState(
                cfg.catalogConfigured
                        ? (cfg.catalogShared
                                ? "Shared native connection active. A personal key is optional."
                                : "Own client key configured. New tracks check the live Spicy database.")
                        : "The shared native connection fetches the best available sync. A personal key is optional.");
        setOnDismissListener(d -> {
            polling = false;
            main.removeCallbacks(pollTtml);
            host.onClosed();
        });
    }

    @Override
    public void show() {
        super.show();
        polling = true;
        refreshTtmlStatus();
        main.removeCallbacks(pollTtml);
        main.postDelayed(pollTtml, 700L);
    }

    void updateCatalogState(String note) {
        if (catalogStatus != null && note != null && !note.isEmpty()) {
            catalogStatus.setText(note);
        }
        if (catalogInput != null) {
            catalogInput.setText("");
        }
    }

    private void refreshTtmlStatus() {
        try {
            JSONObject state = new JSONObject(LyricsImport.status(bridge));
            if (ttmlStatus != null) {
                ttmlStatus.setText(state.optString("message", ""));
            }
            boolean imported = state.optBoolean("imported", false);
            boolean busy = state.optBoolean("busy", false);
            if (ttmlRemoveBtn != null) {
                ttmlRemoveBtn.setVisibility(imported ? View.VISIBLE : View.GONE);
            }
            if (ttmlImportBtn != null) {
                ttmlImportBtn.setText(imported ? "Replace TTML" : "Import TTML");
                ttmlImportBtn.setEnabled(!busy);
                ttmlImportBtn.setAlpha(busy ? 0.5f : 1f);
            }
        } catch (Throwable ignored) { }
    }

    private LinearLayout sectionBox(Context context) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, 0, 0, dp(18));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(20);
        box.setLayoutParams(lp);
        GradientDrawable underline = new GradientDrawable();
        underline.setColor(0x00000000);
        box.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] {
                underline,
                bottomDividerDrawable()
        }));
        return box;
    }

    private android.graphics.drawable.Drawable bottomDividerDrawable() {
        GradientDrawable line = new GradientDrawable();
        line.setColor(0x20FFFFFF);
        android.graphics.drawable.InsetDrawable inset =
                new android.graphics.drawable.InsetDrawable(line, 0, 0, 0, 0);
        return new android.graphics.drawable.ScaleDrawable(inset, Gravity.BOTTOM, 1f, 0f) {
            @Override
            public void draw(android.graphics.Canvas canvas) {
                android.graphics.Rect b = getBounds();
                android.graphics.Paint p = new android.graphics.Paint();
                p.setColor(0x20FFFFFF);
                canvas.drawRect(b.left, b.bottom - Math.max(1, dp(1)), b.right, b.bottom, p);
            }
        };
    }

    private TextView sectionTitle(String text) {
        return label(text, 16f, 0xFFFFFFFF, true);
    }

    private TextView noteLabel(String text) {
        TextView view = label(text, 13f, 0x8CFFFFFF, false);
        view.setLineSpacing(0f, 1.35f);
        return view;
    }

    private TextView noteWithBottom(String text, int bottomDp) {
        TextView view = noteLabel(text);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(bottomDp);
        view.setLayoutParams(lp);
        return view;
    }

    private TextView valueLabel(String text) {
        TextView view = label(text, 14f, 0xB3FFFFFF, false);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    private TextView label(String text, float sizeDp, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        view.setTextColor(color);
        view.setTypeface(bold ? boldFont : regularFont);
        view.setIncludeFontPadding(false);
        return view;
    }

    private LinearLayout actionRow(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout.LayoutParams actionButtonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(8);
        return lp;
    }

    private TextView pillButton(String text, float sizeDp, boolean bold, View.OnClickListener click) {
        TextView btn = label(text, sizeDp, 0xFFFFFFFF, bold);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x16FFFFFF);
        bg.setCornerRadius(dp(20));
        btn.setBackground(bg);
        btn.setPadding(dp(16), dp(10), dp(16), dp(10));
        btn.setMinHeight(dp(44));
        btn.setGravity(Gravity.CENTER);
        btn.setOnClickListener(click);
        return btn;
    }

    private LinearLayout sliderHeader(Context context, String title, TextView readout) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        row.addView(label(title, 15f, 0xFFFFFFFF, false), new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(readout);
        return row;
    }

    private interface SliderChange {
        void changed(int progress, boolean fromUser);
    }

    private SeekBar slider(Context context, int max, int current, String description, SliderChange listener) {
        SeekBar bar = new SeekBar(context);
        bar.setMax(max);
        bar.setProgress(Math.max(0, Math.min(max, current)));
        bar.setContentDescription(description);
        bar.setProgressTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x4DFFFFFF));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                listener.changed(progress, fromUser);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        bar.setLayoutParams(lp);
        return bar;
    }

    private interface ToggleChange {
        void changed(boolean checked);
    }

    private LinearLayout toggleRow(Context context, String title, boolean checked, ToggleChange listener) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        TextView text = label(title, 15f, 0xFFFFFFFF, false);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch toggle = new Switch(context);
        toggle.setChecked(checked);
        toggle.setContentDescription(title);
        toggle.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        toggle.setTrackTintList(new ColorStateList(
                new int[][] { new int[] { android.R.attr.state_checked }, new int[0] },
                new int[] { 0x99FFFFFF, 0x33FFFFFF }));
        toggle.setOnCheckedChangeListener((CompoundButton b, boolean isChecked) -> listener.changed(isChecked));
        row.addView(toggle);
        row.setOnClickListener(v -> toggle.performClick());
        return row;
    }

    private int dp(int value) {
        return Math.round(value * getContext().getResources().getDisplayMetrics().density);
    }
}
