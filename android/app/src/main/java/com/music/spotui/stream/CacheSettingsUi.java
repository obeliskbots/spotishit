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
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.cache.CacheSettings;
import com.music.spotui.cache.ListeningSignals;
import com.music.spotui.cache.PlaybackCache;
import java.util.ArrayList;
import java.util.List;

/**
 * The "Playback cache" section of Settings > Data and storage: current usage, the size limit
 * (5 GB by default, up to what the device has room for), the predictive cache switches and a
 * button that clears the cache. Downloaded songs are not part of the cache and are never shown,
 * counted or removed here.
 */
final class CacheSettingsUi {

    private CacheSettingsUi() { }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static void append(Context context, LinearLayout content) {
        PlaybackSettingsUi.section(context, content, "Playback cache");
        LinearLayout card = PlaybackSettingsUi.card(context);

        TextView usage = PlaybackSettingsUi.text(context, "Checking cache size…", 16, 2, ThemeStore.map(PlaybackSetupUi.TEXT));
        usage.setPadding(0, PlaybackSetupUi.dp(context, 14), 0, PlaybackSetupUi.dp(context, 8));
        card.addView(usage, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout bar = new FrameLayout(context);
        GradientDrawable track = new GradientDrawable();
        track.setColor(ThemeStore.map(PlaybackSetupUi.SURFACE));
        track.setCornerRadius(PlaybackSetupUi.dp(context, 4));
        bar.setBackground(track);
        View fill = new View(context);
        GradientDrawable fillShape = new GradientDrawable();
        fillShape.setColor(ThemeStore.map(PlaybackSettingsUi.BRAND));
        fillShape.setCornerRadius(PlaybackSetupUi.dp(context, 4));
        fill.setBackground(fillShape);
        bar.addView(fill, new FrameLayout.LayoutParams(0, -1));
        card.addView(bar, new LinearLayout.LayoutParams(-1, PlaybackSetupUi.dp(context, 8)));

        TextView detail = PlaybackSettingsUi.text(context, "", 13, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        detail.setPadding(0, PlaybackSetupUi.dp(context, 8), 0, PlaybackSetupUi.dp(context, 12));
        card.addView(detail, new LinearLayout.LayoutParams(-1, -2));

        PlaybackSettingsUi.divider(context, card);
        TextView limitValue = clickRow(card, context, "Cache limit", "", () -> { });
        View limitRow = (View) limitValue.getParent().getParent();
        limitRow.setOnClickListener(view -> chooseLimit(context, () -> refresh(context, usage, fill, bar, detail, limitValue)));

        PlaybackSettingsUi.divider(context, card);
        PlaybackSettingsUi.toggle(context, card, "Smart caching",
                "Cache ahead the songs you are likely to play: the next songs in the queue, what is on screen and the playlists you open most",
                CacheSettings.INSTANCE.smartPrefetch(context),
                (button, checked) -> CacheSettings.INSTANCE.setSmartPrefetch(context, checked));
        PlaybackSettingsUi.toggle(context, card, "Keep favourites whole on Wi-Fi",
                "Keep complete copies of your most played songs while on an unmetered network",
                CacheSettings.INSTANCE.deepCacheFavorites(context),
                (button, checked) -> CacheSettings.INSTANCE.setDeepCacheFavorites(context, checked));
        PlaybackSettingsUi.toggle(context, card, "Whole songs on mobile data",
                "Off: on mobile data only the opening seconds are cached ahead, enough to start at once",
                CacheSettings.INSTANCE.cellularFullTracks(context),
                (button, checked) -> CacheSettings.INSTANCE.setCellularFullTracks(context, checked));

        PlaybackSettingsUi.place(context, card,
                PlaybackSettingsUi.button(context, "Clear playback cache", false,
                        () -> confirmClear(context, () -> refresh(context, usage, fill, bar, detail, limitValue))),
                8);
        PlaybackSettingsUi.add(context, content, card);
        refresh(context, usage, fill, bar, detail, limitValue);
    }

    /** Adds a tappable two-line row and returns its value text. */
    private static TextView clickRow(LinearLayout card, Context context, String heading, String value, Runnable action) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(PlaybackSetupUi.dp(context, 64));
        row.setPadding(0, PlaybackSetupUi.dp(context, 12), 0, PlaybackSetupUi.dp(context, 12));
        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(PlaybackSettingsUi.text(context, heading, 19, 2, ThemeStore.map(PlaybackSetupUi.TEXT)));
        TextView sub = PlaybackSettingsUi.text(context, value, 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = PlaybackSetupUi.dp(context, 4);
        labels.addView(sub, gap);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        row.setOnClickListener(view -> action.run());
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return sub;
    }

    private static void refresh(Context context, TextView usage, View fill, FrameLayout bar, TextView detail, TextView limitValue) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            PlaybackCache.Usage used = PlaybackCache.INSTANCE.usage(app);
            long total = used.getTotalBytes();
            long limit = CacheSettings.INSTANCE.limitBytes(app);
            long effective = CacheSettings.INSTANCE.effectiveLimitBytes(app, total);
            boolean automatic = CacheSettings.INSTANCE.isAutomatic(app);
            CacheSettings.Volume volume = CacheSettings.INSTANCE.volume(app);
            kotlin.Pair<Integer, Integer> size = ListeningSignals.INSTANCE.size();
            int[] known = new int[] {size.getFirst(), size.getSecond()};
            MAIN.post(() -> {
                usage.setText(Lang.t("Using") + " " + CacheSettings.INSTANCE.format(total) + " " + Lang.t("of") + " "
                        + CacheSettings.INSTANCE.format(effective) + " · " + used.getSongs() + " " + Lang.t("songs"));
                float share = effective > 0 ? Math.min(1f, (float) total / (float) effective) : 0f;
                bar.post(() -> {
                    FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) fill.getLayoutParams();
                    params.width = Math.max(PlaybackSetupUi.dp(context, 4), Math.round(bar.getWidth() * share));
                    fill.setLayoutParams(params);
                });
                StringBuilder text = new StringBuilder();
                text.append(CacheSettings.INSTANCE.format(volume.getFreeBytes())).append(" ").append(Lang.t("free on this phone"));
                if (effective < limit) {
                    text.append(" · ").append(Lang.t("limit lowered to fit the free space"));
                }
                text.append("\n").append(Lang.t("Learned from")).append(" ").append(known[0]).append(" ")
                        .append(Lang.t("songs and")).append(" ").append(known[1]).append(" ").append(Lang.t("playlists, albums and artists"));
                text.append("\n").append(Lang.t("When the cache is full, the songs you are least likely to play soon are removed first; their opening seconds are kept longest so they still start at once."));
                text.append("\n").append(Lang.t("Downloads are kept separately and are never removed by the cache."));
                detail.setText(text.toString());
                String value = CacheSettings.INSTANCE.format(limit);
                if (automatic) value = Lang.t("Automatic") + " · " + value;
                limitValue.setText(value);
            });
        }, "spotishit-cache-usage").start();
    }

    private static void chooseLimit(Context context, Runnable done) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            long used = PlaybackCache.INSTANCE.usage(app).getTotalBytes();
            long max = CacheSettings.INSTANCE.maxSelectableBytes(app, used);
            long current = CacheSettings.INSTANCE.limitBytes(app);
            boolean automatic = CacheSettings.INSTANCE.isAutomatic(app);
            long suggested = CacheSettings.INSTANCE.automaticLimitBytes(CacheSettings.INSTANCE.volume(app), used);
            MAIN.post(() -> showLimitDialog(context, max, current, automatic, suggested, done));
        }, "spotishit-cache-limit").start();
    }

    /**
     * Offers "Automatic" first (the limit follows the free space, see CacheSettings), then the
     * fixed limits that fit on the device, plus the current one if it no longer fits.
     */
    private static void showLimitDialog(Context context, long max, long current, boolean automatic, long suggested, Runnable done) {
        List<Long> values = new ArrayList<>();
        for (long gb : CacheSettings.INSTANCE.getCHOICES_GB()) {
            long bytes = gb * CacheSettings.GB;
            if (bytes <= max || (!automatic && bytes == current)) values.add(bytes);
        }
        if (!automatic && !values.contains(current)) values.add(current);
        java.util.Collections.sort(values);
        String[] labels = new String[values.size() + 1];
        labels[0] = Lang.t("Automatic") + " (" + CacheSettings.INSTANCE.format(suggested) + " " + Lang.t("now") + ")";
        int checked = 0;
        for (int i = 0; i < values.size(); i++) {
            long bytes = values.get(i);
            String label = CacheSettings.INSTANCE.format(bytes);
            if (bytes > max) label += " · " + Lang.t("more than fits now");
            labels[i + 1] = label;
            if (!automatic && bytes == current) checked = i + 1;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(context);
        Lang.title(dialog, "Cache limit");
        dialog.setSingleChoiceItems(labels, checked, (d, which) -> {
            if (which == 0) {
                CacheSettings.INSTANCE.useAutomaticLimit(context);
            } else {
                CacheSettings.INSTANCE.setLimitBytes(context, values.get(which - 1));
            }
            d.dismiss();
            done.run();
        });
        Lang.positive(dialog, "Cancel", null);
        dialog.show();
    }

    private static void confirmClear(Context context, Runnable done) {
        CheckBox history = new CheckBox(context);
        history.setText(Lang.t("Also forget what the cache learned about my listening"));
        int pad = PlaybackSetupUi.dp(context, 20);
        history.setPadding(pad / 2, pad / 2, pad, 0);
        AlertDialog.Builder dialog = new AlertDialog.Builder(context);
        Lang.title(dialog, "Clear playback cache?");
        Lang.message(dialog, "Cached songs are removed and will stream again when played. Downloaded songs are kept.");
        dialog.setView(history);
        Lang.positive(dialog, "Clear", (d, which) -> {
            Context app = context.getApplicationContext();
            boolean forget = history.isChecked();
            new Thread(() -> {
                PlaybackCache.INSTANCE.clear(app, forget);
                MAIN.post(done);
            }, "spotishit-cache-clear").start();
        });
        dialog.setNegativeButton(Lang.t("Cancel"), null);
        dialog.show();
    }
}
