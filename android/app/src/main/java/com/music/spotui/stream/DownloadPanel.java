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
import android.content.ContextWrapper;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.di.SongPlayer;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.Unit;

/** Shows the shipped download panel and routes confirmed tracks through the framework. */
public final class DownloadPanel {
    private static final int QUEUED = 0;
    private static final int RUNNING = 1;
    private static final int DONE = 2;
    private static final int SKIPPED = 3;
    private static final int FAILED = 4;
    private static final int CANCELLED = 5;
    private static final int PARALLEL = 2;
    private static final ExecutorService SCAN = Executors.newSingleThreadExecutor();
    private static Batch current;

    private DownloadPanel() {}

    public static void show(Context context, List<SongsModel> tracks, Set<Integer> savedIds) {
        Activity activity = activityOf(context);
        if (activity == null || activity.isFinishing() || tracks.isEmpty()) return;
        if (current == null || ((!current.started || current.finished()) && !current.matches(tracks))) {
            current = new Batch(activity.getApplicationContext(), tracks);
            if (savedIds == null) current.scan();
            else current.applySaved(savedIds);
        }
        new Panel(activity, current).display();
    }

    private static Activity activityOf(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private static final class Item {
        final SongsModel song;
        final String title;
        final String artist;
        final String cover;
        final String query;
        int status = QUEUED;
        String error;

        Item(SongsModel song) {
            this.song = song;
            title = song.getTitle();
            artist = song.getSinger();
            cover = song.getCoverUri();
            query = song.getUrl();
        }
    }

    private static final class Batch {
        final Context app;
        final List<SongsModel> tracks;
        final List<Item> items = new ArrayList<>();
        final List<Item> recent = new ArrayList<>();
        final Handler main = new Handler(Looper.getMainLooper());
        boolean scanned;
        boolean started;
        boolean cancelled;
        int flying;
        int next;
        int recentStamp;

        Batch(Context app, List<SongsModel> tracks) {
            this.app = app;
            this.tracks = new ArrayList<>(tracks);
            Set<String> seen = new HashSet<>();
            for (SongsModel track : tracks) {
                if (!track.getUrl().isBlank() && seen.add(track.getUrl())) items.add(new Item(track));
            }
        }

        boolean matches(List<SongsModel> offered) {
            if (tracks.size() != offered.size()) return false;
            for (int i = 0; i < tracks.size(); i++) {
                if (!tracks.get(i).getUrl().equals(offered.get(i).getUrl())) return false;
            }
            return true;
        }

        void scan() {
            SCAN.execute(() -> {
                try {
                    Set<Integer> saved = DownloadCacheKt.downloadedTrackIds(app, tracks);
                    main.post(() -> applySaved(saved));
                } catch (RuntimeException error) {
                    android.util.Log.w("SpotishitDownloads", "Unable to check saved tracks", error);
                    main.post(() -> scanFailed = true);
                }
            });
        }

        boolean scanFailed;

        void applySaved(Set<Integer> saved) {
            for (Item item : items) {
                if (saved.contains(item.song.getId())) item.status = SKIPPED;
            }
            scanned = true;
        }

        int count(int status) {
            int count = 0;
            for (Item item : items) if (item.status == status) count++;
            return count;
        }

        boolean finished() {
            return scanned && flying == 0 && count(QUEUED) == 0;
        }

        void startNow() {
            if (!scanned || started) return;
            started = true;
            pump();
        }

        void pump() {
            while (!cancelled && flying < PARALLEL && next < items.size()) {
                Item item = items.get(next++);
                if (item.status != QUEUED) continue;
                item.status = RUNNING;
                flying++;
                SongPlayer.INSTANCE.downloadSong(item.song, app, false, saved -> {
                    main.post(() -> finish(item, saved));
                    return Unit.INSTANCE;
                });
            }
        }

        void finish(Item item, boolean saved) {
            if (item.status != RUNNING) return;
            flying--;
            if (saved) {
                item.status = DONE;
                recent.add(0, item);
                if (recent.size() > 3) recent.remove(recent.size() - 1);
                recentStamp++;
            } else {
                item.status = FAILED;
                item.error = SongPlayer.INSTANCE.downloadFailure(item.query);
            }
            pump();
        }

        void stop() {
            cancelled = true;
            for (Item item : items) if (item.status == QUEUED) item.status = CANCELLED;
        }

        void resume(boolean retryFailures) {
            if (flying > 0) return;
            for (Item item : items) {
                if (item.status == CANCELLED || (retryFailures && item.status == FAILED)) {
                    item.status = QUEUED;
                }
            }
            cancelled = false;
            next = 0;
            pump();
        }
    }

    private static final class Panel {
        final Activity activity;
        final Batch batch;
        DownloadPanelStyle.GlowButton close;
        final Dialog dialog;
        LinearLayout failedBox;
        final List<Item> failedItems = new ArrayList<>();
        TextView failedNote;
        ListView failedScroll;
        BaseAdapter failureAdapter;
        View failedStat;
        TextView failedValue;
        TextView kicker;
        TextView leftValue;
        TextView nowArtist;
        View nowBar;
        View nowBox;
        TextView nowLabel;
        DownloadPanelMeter nowMini;
        ImageView nowThumb;
        TextView nowTitle;
        View nowTrack;
        boolean open;
        DownloadPanelStyle.GlowButton primary;
        int primaryAction;
        LinearLayout recentList;
        View recentSection;
        DownloadPanelRing ring;
        TextView savedValue;
        View sheet;
        Item shownNow;
        TextView subtitle;
        TextView title;
        final Handler ui = new Handler(Looper.getMainLooper());
        int shownFailures = -1;
        int shownRecent = -1;
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!Panel.this.open) {
                    return;
                }
                Panel.this.refresh();
                Panel.this.ui.postDelayed(this, 100L);
            }
        };

        Panel(Activity activity, Batch batch) {
            this.activity = activity;
            this.batch = batch;
            this.dialog = new Dialog(activity);
        }

        void display() {
            this.dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            this.dialog.setContentView(build());
            Window window = this.dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(0));
                window.setLayout(-1, -2);
                window.addFlags(2);
                window.setDimAmount(0.62f);
                window.setGravity(android.view.Gravity.BOTTOM);
            }
            this.dialog.setCanceledOnTouchOutside(true);
            dialog.setOnDismissListener(ignored -> {
                open = false;
                ui.removeCallbacks(tick);
            });
            open = true;
            refresh();
            this.dialog.show();
            this.sheet.setTranslationY(DownloadPanelStyle.dp(this.activity, 640.0f));
            this.sheet.animate().translationY(0.0f).setDuration(420L).setInterpolator(new DecelerateInterpolator(2.2f)).start();
            this.ui.postDelayed(this.tick, 100L);
        }

        View build() {
            Activity activity = this.activity;
            FrameLayout root = new FrameLayout(activity);
            LinearLayout panel = new LinearLayout(activity);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setClipToPadding(false);
            panel.setClipChildren(false);
            root.setClipChildren(false);
            GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{-11922394, ThemeStore.map(DownloadPanelStyle.CARD), ThemeStore.map(DownloadPanelStyle.BG)});
            float cornerRadius = DownloadPanelStyle.dp(activity, 30.0f);
            background.setCornerRadii(new float[]{cornerRadius, cornerRadius, cornerRadius, cornerRadius, 0, 0, 0, 0});
            int borderWidth = DownloadPanelStyle.dp(activity, 1.0f);
            int accent = ThemeStore.map(DownloadPanelStyle.RED);
            background.setStroke(borderWidth, DownloadPanelStyle.alpha(accent, 70));
            panel.setBackground(background);
            panel.setPadding(DownloadPanelStyle.dp(activity, 20.0f), DownloadPanelStyle.dp(activity, 10.0f), DownloadPanelStyle.dp(activity, 20.0f), DownloadPanelStyle.dp(activity, 26.0f));
            root.addView(panel, new FrameLayout.LayoutParams(-1, -2));
            this.sheet = panel;
            View handle = new View(activity);
            int textColor = ThemeStore.map(DownloadPanelStyle.TEXT);
            handle.setBackground(DownloadPanelStyle.pill(DownloadPanelStyle.alpha(textColor, 70), DownloadPanelStyle.dp(activity, 3.0f), 0, 0));
            LinearLayout.LayoutParams handleLayout = new LinearLayout.LayoutParams(DownloadPanelStyle.dp(activity, 40.0f), DownloadPanelStyle.dp(activity, 4.0f));
            handleLayout.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            handleLayout.bottomMargin = DownloadPanelStyle.dp(activity, 14.0f);
            panel.addView(handle, handleLayout);
            LinearLayout summary = new LinearLayout(activity);
            summary.setGravity(16);
            this.ring = new DownloadPanelRing(activity);
            summary.addView(this.ring, new LinearLayout.LayoutParams(DownloadPanelStyle.dp(activity, 116.0f), DownloadPanelStyle.dp(activity, 116.0f)));
            LinearLayout summaryText = new LinearLayout(activity);
            summaryText.setOrientation(LinearLayout.VERTICAL);
            this.kicker = DownloadPanelStyle.text(activity, "DOWNLOAD", 11.5f, accent, true);
            this.kicker.setLetterSpacing(0.18f);
            DownloadPanelStyle.glowText(this.kicker, accent, 10.0f);
            this.title = DownloadPanelStyle.title(activity, "Ready to download", 24.0f, textColor);
            this.subtitle = DownloadPanelStyle.text(activity, "", 13.5f, ThemeStore.map(DownloadPanelStyle.MUTED), false);
            summaryText.addView(this.kicker);
            summaryText.addView(this.title, lp(0, 6, 0, 0));
            summaryText.addView(this.subtitle, lp(0, 4, 0, 0));
            LinearLayout stats = new LinearLayout(activity);
            this.savedValue = new TextView(activity);
            this.leftValue = new TextView(activity);
            this.failedValue = new TextView(activity);
            stats.addView(stat(activity, this.savedValue, "saved", accent), statParams(activity, 0));
            stats.addView(stat(activity, this.leftValue, "left", textColor), statParams(activity, 14));
            this.failedStat = stat(activity, this.failedValue, "failed", DownloadPanelStyle.AMBER);
            stats.addView(this.failedStat, statParams(activity, 14));
            summaryText.addView(stats, lp(0, 10, 0, 0));
            LinearLayout.LayoutParams summaryLayout = new LinearLayout.LayoutParams(0, -2, 1.0f);
            summaryLayout.leftMargin = DownloadPanelStyle.dp(activity, 16.0f);
            summary.addView(summaryText, summaryLayout);
            panel.addView(summary, lp(0, 0, 0, 16));
            LinearLayout currentCard = new LinearLayout(activity);
            this.nowBox = currentCard;
            currentCard.setOrientation(LinearLayout.VERTICAL);
            currentCard.setBackground(DownloadPanelStyle.pill(DownloadPanelStyle.alpha(-16777216, 60), DownloadPanelStyle.dp(activity, 20.0f), ThemeStore.map(DownloadPanelStyle.LINE), DownloadPanelStyle.dp(activity, 1.0f)));
            currentCard.setPadding(DownloadPanelStyle.dp(activity, 12.0f), DownloadPanelStyle.dp(activity, 12.0f), DownloadPanelStyle.dp(activity, 14.0f), DownloadPanelStyle.dp(activity, 14.0f));
            LinearLayout trackRow = new LinearLayout(activity);
            trackRow.setGravity(16);
            FrameLayout artFrame = roundFrame(activity, 14);
            this.nowThumb = cover(activity, 14);
            artFrame.addView(this.nowThumb, new FrameLayout.LayoutParams(-1, -1));
            this.nowMini = new DownloadPanelMeter(activity);
            artFrame.addView(this.nowMini, new FrameLayout.LayoutParams(-1, -1));
            trackRow.addView(artFrame, new LinearLayout.LayoutParams(DownloadPanelStyle.dp(activity, 60.0f), DownloadPanelStyle.dp(activity, 60.0f)));
            LinearLayout trackText = new LinearLayout(activity);
            trackText.setOrientation(LinearLayout.VERTICAL);
            this.nowLabel = DownloadPanelStyle.text(activity, "UP NEXT", 10.5f, ThemeStore.map(DownloadPanelStyle.MUTED), true);
            this.nowLabel.setLetterSpacing(0.16f);
            this.nowTitle = DownloadPanelStyle.text(activity, "", 16.0f, textColor, true);
            this.nowTitle.setSingleLine(true);
            this.nowTitle.setEllipsize(TextUtils.TruncateAt.END);
            this.nowArtist = DownloadPanelStyle.text(activity, "", 13.0f, ThemeStore.map(DownloadPanelStyle.MUTED), false);
            this.nowArtist.setSingleLine(true);
            this.nowArtist.setEllipsize(TextUtils.TruncateAt.END);
            trackText.addView(this.nowLabel);
            trackText.addView(this.nowTitle, lp(0, 3, 0, 0));
            trackText.addView(this.nowArtist, lp(0, 2, 0, 0));
            LinearLayout.LayoutParams trackTextLayout = new LinearLayout.LayoutParams(0, -2, 1.0f);
            trackTextLayout.leftMargin = DownloadPanelStyle.dp(activity, 14.0f);
            trackRow.addView(trackText, trackTextLayout);
            currentCard.addView(trackRow);
            FrameLayout progressBar = new FrameLayout(activity);
            this.nowTrack = new View(activity);
            this.nowTrack.setBackground(DownloadPanelStyle.pill(DownloadPanelStyle.alpha(textColor, 28), DownloadPanelStyle.dp(activity, 4.0f), 0, 0));
            progressBar.addView(this.nowTrack, new FrameLayout.LayoutParams(-1, DownloadPanelStyle.dp(activity, 4.0f)));
            this.nowBar = new View(activity);
            this.nowBar.setBackground(DownloadPanelStyle.pill(ThemeStore.map(DownloadPanelStyle.RED), DownloadPanelStyle.dp(activity, 4.0f), 0, 0));
            progressBar.addView(this.nowBar, new FrameLayout.LayoutParams(0, DownloadPanelStyle.dp(activity, 4.0f)));
            currentCard.addView(progressBar, lp(0, 12, 0, 0));
            panel.addView(currentCard, lp(0, 0, 0, 16));
            this.recentSection = new LinearLayout(activity);
            ((LinearLayout) this.recentSection).setOrientation(LinearLayout.VERTICAL);
            TextView recentLabel = DownloadPanelStyle.text(activity, "RECENTLY SAVED", 11.0f, ThemeStore.map(DownloadPanelStyle.MUTED), true);
            recentLabel.setLetterSpacing(0.16f);
            ((LinearLayout) this.recentSection).addView(recentLabel, lp(2, 0, 0, 6));
            this.recentList = new LinearLayout(activity);
            this.recentList.setOrientation(LinearLayout.VERTICAL);
            ((LinearLayout) this.recentSection).addView(this.recentList, lp(0, 0, 0, 8));
            this.recentSection.setVisibility(8);
            panel.addView(this.recentSection, lp(0, 0, 0, 0));
            this.failedBox = new LinearLayout(activity);
            this.failedBox.setOrientation(LinearLayout.VERTICAL);
            LinearLayout failureCard = this.failedBox;
            int failureColor = ThemeStore.map(DownloadPanelStyle.RED);
            failureCard.setBackground(DownloadPanelStyle.pill(DownloadPanelStyle.alpha(failureColor, 22), DownloadPanelStyle.dp(activity, 18.0f), DownloadPanelStyle.alpha(failureColor, 90), DownloadPanelStyle.dp(activity, 1.0f)));
            this.failedBox.setPadding(DownloadPanelStyle.dp(activity, 14.0f), DownloadPanelStyle.dp(activity, 11.0f), DownloadPanelStyle.dp(activity, 14.0f), DownloadPanelStyle.dp(activity, 6.0f));
            this.failedNote = DownloadPanelStyle.text(activity, "", 14.0f, textColor, true);
            this.failedBox.addView(this.failedNote, lp(0, 0, 0, 2));
            this.failedScroll = new ListView(activity);
            this.failedScroll.setDivider(null);
            this.failedScroll.setVerticalScrollBarEnabled(false);
            this.failedScroll.setOverScrollMode(2);
            failureAdapter = new BaseAdapter() {
                @Override public int getCount() { return failedItems.size(); }
                @Override public Item getItem(int position) { return failedItems.get(position); }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    Item item = getItem(position);
                    return trackRow(activity, item, 34,
                            item.error == null ? "The download did not finish" : item.error, -19525);
                }
            };
            this.failedScroll.setAdapter(failureAdapter);
            this.failedBox.addView(this.failedScroll, new LinearLayout.LayoutParams(-1, DownloadPanelStyle.dp(activity, 112.0f)));
            this.failedBox.setVisibility(8);
            panel.addView(this.failedBox, lp(0, 4, 0, 4));
            LinearLayout buttons = new LinearLayout(activity);
            buttons.setClipChildren(false);
            buttons.setClipToPadding(false);
            this.close = new DownloadPanelStyle.GlowButton(activity, "Hide", ThemeStore.map(DownloadPanelStyle.MUTED), false);
            this.close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view2) {
                    Panel.this.dialog.dismiss();
                }
            });
            this.primary = new DownloadPanelStyle.GlowButton(activity, "Start download", ThemeStore.map(DownloadPanelStyle.RED), true);
            this.primary.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view2) {
                    Panel.this.runPrimary();
                }
            });
            LinearLayout.LayoutParams closeLayout = new LinearLayout.LayoutParams(0, -2, 0.8f);
            LinearLayout.LayoutParams primaryLayout = new LinearLayout.LayoutParams(0, -2, 1.4f);
            buttons.addView(this.close, closeLayout);
            buttons.addView(this.primary, primaryLayout);
            panel.addView(buttons, lp(-9, 8, -9, -9));
            return root;
        }

        private void setLabel(TextView view, CharSequence text) {
            CharSequence translated = Lang.view(text);
            if (!TextUtils.equals(view.getText(), translated)) view.setText(translated);
        }

        void runPrimary() {
            if (this.primaryAction == RUNNING) {
                this.batch.stop();
            } else if (this.primaryAction == 2) {
                this.batch.resume(false);
            } else if (this.primaryAction == 3) {
                this.batch.resume(true);
            } else if (this.primaryAction == FAILED) {
                this.dialog.dismiss();
            } else if (this.primaryAction == CANCELLED) {
                this.batch.startNow();
            } else if (this.primaryAction == 6) {
                batch.scanFailed = false;
                batch.scan();
            }
            refresh();
        }

        void refresh() {
            if (batch.scanFailed) {
                setLabel(title, "Couldn't check library");
                setLabel(subtitle, "Close and try again");
                close.setTitle("Close");
                primary.setTitle("Retry");
                primary.setSolid(true);
                primaryAction = 6;
                return;
            }
            Item item;
            Item item2;
            Item item3;
            StringBuilder sbAppend;
            String str;
            int size = this.batch.items.size();
            int iCount = this.batch.count(2);
            int iCount2 = this.batch.count(3);
            int iCount3 = this.batch.count(FAILED);
            int iCount4 = this.batch.count(CANCELLED);
            int iCount5 = this.batch.count(QUEUED);
            int iCount6 = this.batch.count(RUNNING);
            boolean zFinished = this.batch.finished();
            boolean z = this.batch.scanned;
            boolean z2 = this.batch.started;
            int i = iCount + iCount2;
            int i2 = iCount5 + iCount6 + iCount4;
            
            synchronized (this.batch) {
                item = null;
                item2 = null;
                item3 = null;
                for (Item item4 : this.batch.items) {
                    if (item4.status == RUNNING) {
                        if (item == null && z2 && SongPlayer.INSTANCE.isDownloading(item4.query)) {
                            item = item4;
                        } else if (item3 == null) {
                            item3 = item4;
                        }
                    } else if ((item4.status == 0 || item4.status == CANCELLED) && item2 == null) {
                        item2 = item4;
                    }
                }
            }
            int iMax = item == null ? QUEUED : Math.max(QUEUED, Math.min(100, SongPlayer.INSTANCE.downloadProgress(item.query)));
            float f = size == 0 ? 0.0f : (i + (iMax / 100.0f)) / size;
            boolean z3 = (z2 || zFinished) ? false : true;
            boolean z4 = (z2 && zFinished && iCount4 > 0) ? true : false;
            boolean z5 = ((z2 || i2 == 0) && zFinished && iCount4 == 0) ? true : false;
            this.ring.update(f, z2 && !zFinished, (z5 && iCount3 == 0) ? true : false, z5 && iCount3 > 0);
            if (z3) {
                setLabel(this.kicker, "DOWNLOAD");
                setLabel(this.title, z ? "Ready to download" : "Checking library");
                setLabel(this.subtitle, z ? i2 + " to download · " + i + " already saved" : "Looking at " + size + " tracks…");
            } else if (z5) {
                setLabel(this.kicker, iCount3 == 0 ? "ALL DONE" : "FINISHED");
                setLabel(this.title, iCount3 == 0 ? "All saved" : "Finished with issues");
                TextView textView = this.subtitle;
                if (iCount3 == 0) {
                    sbAppend = new StringBuilder().append(i);
                    str = " tracks on your device";
                } else {
                    sbAppend = new StringBuilder().append(i).append(" of ").append(size);
                    str = " saved";
                }
                setLabel(textView, sbAppend.append(str).toString());
            } else if (z4) {
                setLabel(this.kicker, "PAUSED");
                setLabel(this.title, "Stopped");
                setLabel(this.subtitle, i + " of " + size + " saved");
            } else if (this.batch.cancelled) {
                setLabel(this.kicker, "STOPPING");
                setLabel(this.title, "Wrapping up");
                setLabel(this.subtitle, "Finishing the current track");
            } else {
                setLabel(this.kicker, "DOWNLOADING");
                setLabel(this.title, "In progress");
                setLabel(this.subtitle, i + " of " + size + " saved");
            }
            setLabel(this.savedValue, String.valueOf(i));
            setLabel(this.leftValue, String.valueOf(i2));
            setLabel(this.failedValue, String.valueOf(iCount3));
            this.failedStat.setAlpha(iCount3 > 0 ? 1.0f : 0.4f);
            Item item5 = item != null ? item : item3 != null ? item3 : item2;
            if (item5 == null || (z5 && i2 == 0)) {
                this.nowBox.setVisibility(8);
            } else {
                this.nowBox.setVisibility(QUEUED);
                if (item5 != this.shownNow) {
                    this.shownNow = item5;
                    setLabel(this.nowTitle, item5.title);
                    setLabel(this.nowArtist, item5.artist);
                    PlaybackArtwork.image(this.nowThumb, item5.cover, DownloadPanelStyle.dp(activity, 60));
                }
                setLabel(this.nowLabel, item != null ? "DOWNLOADING NOW" : item3 != null ? "STARTING" : "UP NEXT");
                this.nowLabel.setTextColor(item != null ? ThemeStore.map(DownloadPanelStyle.RED) : ThemeStore.map(DownloadPanelStyle.MUTED));
                this.nowBox.setAlpha(item == null ? 0.7f : 1.0f);
                this.nowMini.set(item != null, iMax);
                ViewGroup.LayoutParams layoutParams = this.nowBar.getLayoutParams();
                int width = Math.round(nowTrack.getWidth() * (iMax / 100.0f));
                if (layoutParams.width != width) {
                    layoutParams.width = width;
                    nowBar.setLayoutParams(layoutParams);
                }
            }
            if (this.batch.recentStamp != this.shownRecent) {
                this.shownRecent = this.batch.recentStamp;
                rebuildRecent();
            }
            if (iCount3 != this.shownFailures) {
                this.shownFailures = iCount3;
                rebuildFailures(iCount3);
            }
            if (z3) {
                boolean z6 = z && i2 > 0;
                this.primary.setTitle(z ? i2 > 0 ? "Start download" : "Nothing to download" : "Checking…");
                this.primary.setSolid(z6);
                this.primaryAction = z6 ? CANCELLED : QUEUED;
                this.close.setTitle("Close");
            } else if (z5) {
                this.primary.setTitle(iCount3 > 0 ? "Retry failed" : "Done");
                this.primary.setSolid(true);
                this.primaryAction = iCount3 > 0 ? 3 : FAILED;
                this.close.setTitle("Close");
            } else if (z4) {
                this.primary.setTitle("Resume");
                this.primary.setSolid(true);
                this.primaryAction = 2;
                this.close.setTitle("Close");
            } else if (this.batch.cancelled) {
                this.primary.setTitle("Stopping…");
                this.primary.setSolid(false);
                this.primaryAction = QUEUED;
                this.close.setTitle("Hide");
            } else {
                this.primary.setTitle("Stop");
                this.primary.setSolid(false);
                this.primaryAction = RUNNING;
                this.close.setTitle("Hide");
            }
        }

        void rebuildRecent() {
            List<Item> recent;
            Activity activity = this.activity;
            synchronized (this.batch) {
                recent = new ArrayList<>(this.batch.recent);
            }
            this.recentList.removeAllViews();
            if (recent.isEmpty()) {
                this.recentSection.setVisibility(8);
                return;
            }
            this.recentSection.setVisibility(QUEUED);
            int i = 0;
            for (Item entry : recent) {
                View viewTrackRow = trackRow(activity, entry, 44, "Saved", ThemeStore.map(DownloadPanelStyle.RED));
                this.recentList.addView(viewTrackRow);
                viewTrackRow.setTranslationY(-DownloadPanelStyle.dp(activity, 54.0f));
                viewTrackRow.setAlpha(i == 0 ? QUEUED : 1.0f);
                viewTrackRow.animate().translationY(0.0f).alpha(1.0f).setDuration(i == 0 ? 440L : 340L).start();
                i += RUNNING;
            }
        }

        void rebuildFailures(int i) {
            failedItems.clear();
            if (i == 0) {
                this.failedBox.setVisibility(8);
                return;
            }
            this.failedBox.setVisibility(QUEUED);
            setLabel(this.failedNote, i + (i == RUNNING ? " download failed" : " downloads failed"));
            Activity activity = this.activity;
            synchronized (this.batch) {
                for (int size = this.batch.items.size() - RUNNING; size >= 0; size--) {
                    Item item = this.batch.items.get(size);
                    if (item.status == FAILED) {
                        failedItems.add(item);
                    }
                }
            }
            failureAdapter.notifyDataSetChanged();
            ViewGroup.LayoutParams layoutParams = this.failedScroll.getLayoutParams();
            layoutParams.height = failedItems.size() > 2 ? DownloadPanelStyle.dp(activity, 112.0f) : -2;
            this.failedScroll.setLayoutParams(layoutParams);
        }

        View trackRow(Context context, Item item, int i, String str, int i2) {
            LinearLayout linearLayout = new LinearLayout(context);
            linearLayout.setGravity(16);
            linearLayout.setPadding(QUEUED, DownloadPanelStyle.dp(context, 4.0f), QUEUED, DownloadPanelStyle.dp(context, 4.0f));
            ImageView imageViewCreate = cover(context, 9);
            PlaybackArtwork.image(imageViewCreate, item.cover, DownloadPanelStyle.dp(context, i));
            float f = i;
            linearLayout.addView(imageViewCreate, new LinearLayout.LayoutParams(DownloadPanelStyle.dp(context, f), DownloadPanelStyle.dp(context, f)));
            LinearLayout linearLayout2 = new LinearLayout(context);
            linearLayout2.setOrientation(RUNNING);
            TextView textViewText = DownloadPanelStyle.text(context, item.title, 14.5f, ThemeStore.map(DownloadPanelStyle.TEXT), true);
            textViewText.setSingleLine(true);
            textViewText.setEllipsize(TextUtils.TruncateAt.END);
            TextView textViewText2 = DownloadPanelStyle.text(context, item.artist, 12.5f, ThemeStore.map(DownloadPanelStyle.MUTED), false);
            textViewText2.setSingleLine(true);
            textViewText2.setEllipsize(TextUtils.TruncateAt.END);
            linearLayout2.addView(textViewText);
            linearLayout2.addView(textViewText2, lp(QUEUED, RUNNING, QUEUED, QUEUED));
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(QUEUED, -2, 1.0f);
            layoutParams.leftMargin = DownloadPanelStyle.dp(context, 12.0f);
            linearLayout.addView(linearLayout2, layoutParams);
            if (str != null && str.length() > 0) {
                TextView textViewText3 = DownloadPanelStyle.text(context, str, 11.5f, i2, true);
                textViewText3.setSingleLine(true);
                textViewText3.setMaxWidth(DownloadPanelStyle.dp(context, i > 40 ? 70.0f : 150.0f));
                textViewText3.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams layoutParams2 = new LinearLayout.LayoutParams(-2, -2);
                layoutParams2.leftMargin = DownloadPanelStyle.dp(context, 8.0f);
                if (i <= 40) {
                    linearLayout2.addView(textViewText3, lp(QUEUED, RUNNING, QUEUED, QUEUED));
                } else {
                    linearLayout.addView(textViewText3, layoutParams2);
                }
            }
            return linearLayout;
        }

        ImageView cover(Context context, int radius) {
            ImageView image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(DownloadPanelStyle.pill(
                    DownloadPanelStyle.alpha(ThemeStore.map(DownloadPanelStyle.RED), 28),
                    DownloadPanelStyle.dp(context, radius), 0, 0));
            image.setClipToOutline(true);
            return image;
        }

        FrameLayout roundFrame(Context context, int i) {
            FrameLayout frameLayout = new FrameLayout(context);
            final float fDp = DownloadPanelStyle.dp(context, i);
            frameLayout.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(QUEUED, QUEUED, view.getWidth(), view.getHeight(), fDp);
                }
            });
            frameLayout.setClipToOutline(true);
            return frameLayout;
        }

        View stat(Context context, TextView textView, String str, int i) {
            LinearLayout linearLayout = new LinearLayout(context);
            linearLayout.setGravity(80);
            textView.setTextSize(17.0f);
            textView.setTextColor(i);
            textView.setTypeface(DownloadPanelStyle.font(context, "montserrat_bold", true));
            textView.setIncludeFontPadding(false);
            linearLayout.addView(textView);
            TextView textViewText = DownloadPanelStyle.text(context, str, 12.0f, ThemeStore.map(DownloadPanelStyle.MUTED), false);
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
            layoutParams.leftMargin = DownloadPanelStyle.dp(context, 4.0f);
            linearLayout.addView(textViewText, layoutParams);
            return linearLayout;
        }

        LinearLayout.LayoutParams statParams(Context context, int i) {
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
            layoutParams.leftMargin = DownloadPanelStyle.dp(context, i);
            return layoutParams;
        }

        LinearLayout.LayoutParams lp(int i, int i2, int i3, int i4) {
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
            layoutParams.setMargins(DownloadPanelStyle.dp(this.activity, i), DownloadPanelStyle.dp(this.activity, i2), DownloadPanelStyle.dp(this.activity, i3), DownloadPanelStyle.dp(this.activity, i4));
            return layoutParams;
        }
    }
}
