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
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.music.spotui.downloads.KeptDownloadSync;
import com.music.spotui.downloads.KeptDownloads;
import com.music.spotui.downloads.KeptList;
import com.music.spotui.downloads.KeptSyncReport;
import com.music.spotui.update.AppNotice;
import com.music.spotui.update.AppNoticeKind;

import java.util.List;

/**
 * Settings > Data and storage > Downloaded playlists: whether new songs in kept lists download on
 * their own, whether that may use mobile data, the kept lists with their state, and a manual pass.
 */
final class KeptDownloadsSettings {
    private KeptDownloadsSettings() { }

    static final String TITLE = "Downloaded playlists";

    /** What the last sync the listener asked for came to; empty before the first one. */
    private static String outcome = "";

    /** Draws this page again; null while it is not shown. */
    private static Runnable redraw;

    /** The line under the Downloaded playlists row on the Data and storage page. */
    static String summary(Context c) {
        int count = KeptDownloads.INSTANCE.all(c).size();
        if (count == 0) return "None";
        return KeptDownloads.enabled(c) ? String.valueOf(count) : Lang.t("Off");
    }

    static void page(Context c, SoundSettings.Host host, String parent) {
        host.open(TITLE, parent, () -> {
            LinearLayout content = host.content();
            Runnable redo = () -> TuneUi.again(host, () -> page(c, host, parent));
            redrawWhileShown(content, redo);
            boolean on = KeptDownloads.enabled(c);
            SettingsRows.switchRow(c, content, SoundIcons.DOWNLOAD, "Download new songs automatically",
                    "", on, (b, value) -> {
                        KeptDownloads.setEnabled(c, value);
                        b.post(redo);
                    });
            android.widget.Switch wifi = SettingsRows.switchRow(c, content, SoundIcons.WIFI, "Only on Wi-Fi",
                    "",
                    KeptDownloads.wifiOnly(c), (b, value) -> {
                        KeptDownloads.setWifiOnly(c, value);
                        b.post(redo);
                    });
            wifi.setEnabled(on);

            List<KeptList> lists = KeptDownloads.INSTANCE.all(c);
            SettingsRows.group(c, content, "Kept downloaded");
            if (lists.isEmpty()) {
                SettingsRows.status(c, content, SoundIcons.DOWNLOAD, "Nothing kept yet", "Tap download on a playlist to keep it");
            } else {
                for (KeptList list : lists) listRow(c, content, list, redo);
                boolean busy = KeptDownloadSync.getSyncing();
                SettingsRows.navRow(c, SettingsKit.group(content), SoundIcons.RESET, "Sync now",
                        busy ? "Syncing…" : outcome, () -> {
                            if (KeptDownloadSync.getSyncing()) return;
                            if (!KeptDownloadSync.allowedNow(c)) {
                                AppNotice.show(c, Lang.t(KeptDownloads.wifiOnly(c) && KeptDownloads.enabled(c)
                                        ? "Connect to Wi-Fi to sync"
                                        : KeptDownloads.enabled(c) ? "You're offline" : "Turn on automatic downloads"), AppNoticeKind.WARNING);
                                return;
                            }
                            KeptDownloadSync.syncNow(c, report -> {
                                outcome = outcomeOf(report);
                                redrawShown();
                            });
                            content.postDelayed(KeptDownloadsSettings::redrawShown, 300L);
                        });
            }
            SettingsRows.hint(c, content, "Checked every six hours. Songs removed from a playlist stay on this phone.");
        });
    }

    /**
     * Keeps {@code again} as {@link #redraw} for as long as this page is shown. A sync can take
     * minutes, and its end must not open this page over the one the listener has gone to since.
     */
    private static void redrawWhileShown(LinearLayout content, Runnable again) {
        View marker = new View(content.getContext());
        marker.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {
                redraw = again;
            }

            @Override public void onViewDetachedFromWindow(View detached) {
                if (redraw == again) redraw = null;
            }
        });
        content.addView(marker, new LinearLayout.LayoutParams(0, 0));
    }

    /** Draws this page again if it is the one that is shown. */
    static void redrawShown() {
        if (redraw != null) redraw.run();
    }

    /** One kept list: its cover, name and state, and a button that stops keeping it. */
    private static void listRow(Context c, LinearLayout parent, KeptList list, Runnable redo) {
        LinearLayout row = SettingsRows.baseRow(c, -1);
        int size = SettingsRows.dp(c, 48);
        LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(size, size);
        art.setMarginEnd(SettingsRows.dp(c, 14));
        row.addView(cover(c, list, size), art);
        boolean liked = KeptDownloads.LIKED.equals(list.getKind());
        String name = liked ? Lang.t("Liked Songs") : list.getName().isEmpty() ? Lang.t("Playlist") : Lang.name(list.getName());
        row.addView(SettingsRows.labels(c, name, state(list), null), new LinearLayout.LayoutParams(0, -2, 1));
        ImageView remove = SettingsRows.icon(c, SoundIcons.CLOSE, SettingsRows.muted(), 20);
        remove.setScaleType(ImageView.ScaleType.CENTER);
        remove.setBackground(SettingsKit.pressRound(c));
        remove.setClickable(true);
        remove.setFocusable(true);
        Lang.describe(remove, Lang.format("Stop keeping {} downloaded", name));
        remove.setOnClickListener(v -> AppAlert.confirm(c, Lang.format("Stop keeping {} downloaded?", name),
                Lang.t("New songs won't download on their own. Songs already saved stay on this phone."), "Stop", () -> {
                    KeptDownloads.INSTANCE.decline(c, list.getKind(), list.getId());
                    redo.run();
                }));
        row.addView(remove, new LinearLayout.LayoutParams(SettingsRows.dp(c, 44), SettingsRows.dp(c, 44)));
        Lang.describe(row, name + ", " + state(list));
        SettingsKit.slot(parent).add(row, false);
    }

    /** "120 of 124 songs saved · checked 2 hours ago", or a note that no check has run. */
    static String state(KeptList list) {
        if (list.getLastSync() <= 0) return Lang.t("Waiting for the first check");
        StringBuilder text = new StringBuilder();
        if (list.getTotal() > 0 && list.getSaved() >= list.getTotal()) {
            text.append(list.getTotal() == 1 ? Lang.t("1 song, all saved") : Lang.format("{} songs, all saved", list.getTotal()));
        } else {
            text.append(Lang.t("{} of {} songs saved").replaceFirst("\\{\\}", String.valueOf(list.getSaved()))
                    .replaceFirst("\\{\\}", String.valueOf(list.getTotal())));
        }
        long now = System.currentTimeMillis();
        text.append(" · ").append(Lang.t("checked")).append(' ').append(now - list.getLastSync() < DateUtils.MINUTE_IN_MILLIS
                ? Lang.t("just now")
                : DateUtils.getRelativeTimeSpanString(list.getLastSync(), now, DateUtils.MINUTE_IN_MILLIS));
        if (list.getLastError() != null) text.append(" · ").append(Lang.t(list.getLastError()));
        return text.toString();
    }

    private static View cover(Context c, KeptList list, int size) {
        FrameLayout frame = new FrameLayout(c);
        int radius = SettingsRows.dp(c, 8);
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        frame.setClipToOutline(true);
        GradientDrawable fill = new GradientDrawable();
        fill.setColor((SettingsRows.brand() & 0xffffff) | 0x40000000);
        frame.setBackground(fill);
        if (KeptDownloads.LIKED.equals(list.getKind()) || list.getCover().isEmpty()) {
            int kind = KeptDownloads.LIKED.equals(list.getKind()) ? SoundIcons.HEART : SoundIcons.PLAYLIST;
            ImageView mark = SettingsRows.icon(c, kind, SettingsRows.brand(), 24);
            mark.setScaleType(ImageView.ScaleType.CENTER);
            frame.addView(mark, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        } else {
            ImageView art = new ImageView(c);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(art, new FrameLayout.LayoutParams(-1, -1));
            PlaybackArtwork.image(art, list.getCover(), size);
        }
        return frame;
    }

    /** The result of a sync the listener asked for, in a few words for its row. */
    private static String outcomeOf(KeptSyncReport report) {
        int added = report.getAdded();
        int failed = report.getFailed();
        if (added > 0) return added == 1 ? Lang.t("Downloaded 1 new song") : Lang.format("Downloaded {} new songs", added);
        if (failed > 0) return failed == 1 ? Lang.t("1 song couldn't be downloaded") : Lang.format("{} songs couldn't be downloaded", failed);
        return Lang.t(report.getStopped() ? "Stopped: the connection changed" : "Everything is downloaded");
    }
}
