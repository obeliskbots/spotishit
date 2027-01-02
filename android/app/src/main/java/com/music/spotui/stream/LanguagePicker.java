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
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.ui.window.PageFrame;

/** Where the listener picks the app's language: on the first start, and later in Settings. */
public final class LanguagePicker {
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;

    private final Activity activity;
    private final List<String[]> languages;

    /** The tag of the phone's own language, or null. */
    private final String phone;

    private final int background = ThemeStore.map(PlaybackSetupUi.BACKGROUND);
    private final int accent = ThemeStore.map(PlaybackSettingsUi.BRAND);
    private final LinearLayout rows;
    private final TextView button;
    private String picked = Lang.DEFAULT;

    private LanguagePicker(Activity activity) {
        this.activity = activity;
        languages = Lang.languages(activity);
        phone = Lang.phoneLanguage(activity);
        rows = column();
        button = button();
    }

    /** Asks for the language on the first start; does nothing once one was chosen. */
    public static void welcome(Activity activity) {
        try {
            if (!Lang.chosen(activity)) new LanguagePicker(activity).show();
        } catch (Throwable ignored) {
            // The app starts in the default language, which Settings can change.
        }
    }

    /** Opens the language page of Settings; [parent] is the page that Back leads to. */
    static void settings(Context c, SoundSettings.Host host, String parent) {
        host.open(
                "Language",
                parent,
                () -> {
                    LinearLayout content = host.content();
                    String current = Lang.savedChoice(c);
                    SettingsRows.group(c, content, "App language");
                    addRows(
                            c,
                            content,
                            Lang.languages(c),
                            current,
                            Lang.phoneLanguage(c),
                            language -> {
                                if (!language[0].equals(current)) askToRestart(c, language);
                            });
                    SettingsRows.hint(c, content, "Song and artist names stay as they are.");
                });
    }

    private static void askToRestart(Context c, String[] language) {
        AppAlert.confirm(
                c,
                language[1],
                "Spotishit restarts to switch language. Your music stops for a moment.",
                "Restart",
                () -> Lang.choose(c, language[0], true));
    }

    /** One row for each language; the one with the tag [current] is marked. */
    private static void addRows(
            Context c,
            LinearLayout to,
            List<String[]> languages,
            String current,
            String phone,
            Consumer<String[]> onPick) {
        for (String[] language : languages) {
            SettingsRows.radioRow(
                    c,
                    to,
                    -1,
                    Lang.name(language[1]),
                    detail(c, language, phone),
                    language[0].equals(current),
                    true,
                    () -> onPick.accept(language));
        }
    }

    /** The line below a language's own name. */
    private static String detail(Context c, String[] language, String phone) {
        List<String> parts = new ArrayList<>();
        boolean isDefault = Lang.DEFAULT.equals(language[0]);
        if (isDefault) {
            parts.add("Default");
        } else if (!Lang.view(language[2]).equals(language[1])) {
            parts.add(language[2]);
        }
        if (language[0].equals(phone) && !isDefault) parts.add(CarDevice.isCar(c) ? "Your car's language" : "Your phone's language");
        return TextUtils.join(" · ", parts);
    }

    // ---- The page of the first start ----

    private void show() {
        LinearLayout page = column();
        page.addView(header());
        page.addView(list(), new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(MATCH, WRAP);
        buttonParams.setMargins(dp(20), dp(8), dp(20), dp(20));
        page.addView(button, buttonParams);

        FrameLayout middle = new PageFrame(activity);
        middle.addView(page, new FrameLayout.LayoutParams(MATCH, MATCH));
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackgroundColor(background);
        frame.addView(middle, new FrameLayout.LayoutParams(MATCH, MATCH));
        keepInsideBars(frame);

        Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.setCancelable(false);
        button.setOnClickListener(v -> {
            boolean restart = !Lang.DEFAULT.equals(picked);
            Lang.choose(activity, picked, restart);
            if (!restart) dialog.dismiss();
        });
        // With another language the app restarts, and what is new follows then.
        dialog.setOnDismissListener(closed -> WhatsNew.show(activity));
        moveUp(phone);
        pick(Lang.DEFAULT);

        dialog.setContentView(frame);
        Window window = dialog.getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setStatusBarColor(background);
        window.setNavigationBarColor(background);
        com.music.spotui.ui.window.EdgeToEdgeKt.barSignsOver(window, background);
        dialog.show();
        window.setLayout(MATCH, MATCH);
        frame.requestApplyInsets();
    }

    /** Marks a language and names it on the button. */
    private void pick(String tag) {
        picked = tag;
        rows.removeAllViews();
        addRows(activity, rows, languages, picked, phone, language -> pick(language[0]));
        button.setText(Lang.format("Continue in {}", Lang.language(picked)[1]));
        button.setContentDescription(button.getText());
    }

    /** Puts the phone's language right below the default one. */
    private void moveUp(String tag) {
        if (Lang.DEFAULT.equals(tag)) return;
        for (int i = 0; i < languages.size(); i++) {
            if (!languages.get(i)[0].equals(tag)) continue;
            languages.add(1, languages.remove(i));
            return;
        }
    }

    private View header() {
        LinearLayout header = column();
        header.setPadding(dp(24), dp(28), dp(24), dp(12));
        header.addView(globe(), new LinearLayout.LayoutParams(dp(60), dp(60)));
        int titleColor = ThemeStore.map(PlaybackSetupUi.TEXT);
        header.addView(
                PlaybackSettingsUi.text(activity, "Choose your language", 26, 2, titleColor),
                below(18));
        String explanation =
                "Spotishit and the music it shows from Spotify will use this language. You can change it any time in Settings.";
        int explanationColor = ThemeStore.map(PlaybackSetupUi.MUTED);
        header.addView(
                PlaybackSettingsUi.text(activity, explanation, 15, 0, explanationColor),
                below(8));
        return header;
    }

    private View globe() {
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor((accent & 0xffffff) | 0x2e000000);
        ImageView globe = new ImageView(activity);
        globe.setScaleType(ImageView.ScaleType.CENTER);
        globe.setImageDrawable(new SoundIcons(SoundIcons.ALL, accent, dp(30)));
        FrameLayout badge = new FrameLayout(activity);
        badge.setBackground(circle);
        badge.addView(globe, new FrameLayout.LayoutParams(MATCH, MATCH));
        return badge;
    }

    private View list() {
        rows.setPadding(0, dp(4), 0, dp(12));
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.addView(rows);
        return scroll;
    }

    private TextView button() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(accent);
        shape.setCornerRadius(dp(28));
        TextView button =
                PlaybackSettingsUi.text(activity, "", 16, 1, SettingsRows.ink(accent));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(56));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), shape, null));
        button.setFocusable(true);
        button.setClickable(true);
        return button;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout.LayoutParams below(float gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(gap);
        return params;
    }

    private static void keepInsideBars(View frame) {
        ViewCompat.setOnApplyWindowInsetsListener(
                frame,
                (view, insets) -> {
                    Insets bars = insets.getInsets(
                            WindowInsetsCompat.Type.systemBars()
                                    | WindowInsetsCompat.Type.displayCutout());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return insets;
                });
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
