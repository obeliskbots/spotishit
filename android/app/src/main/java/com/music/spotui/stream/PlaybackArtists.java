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
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.navigation.NavController;
import com.music.spotui.NewerAndroid;
import com.music.spotui.data.api.SpotifySync;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.library.FollowedArtists;
import com.music.spotui.play.CoverLoader;
import com.music.spotui.threads.Workers;
import com.music.spotui.ui.navigation.RoutesKt;
import com.music.spotui.ui.window.EdgeToEdgeKt;
import com.music.spotui.ui.window.PageViews;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * The sheet "Artists &amp; release" of a song: its artists and album, each with a button to follow
 * or save it. A tap on a row opens the page of the artist or album.
 */
public final class PlaybackArtists {
    private static final int TEXT = 0xffecf4f7;
    private static final int QUIET_TEXT = 0xffb3c3ca;
    private static final int OUTLINE = 0xff71848c;
    private static final int SHEET = 0xff202b2f;
    private static final String LOADING = "Loading artists…";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Workers.pool("Spotishit-artists", 3);
    private static WeakReference<NavController> navigation = new WeakReference<>(null);
    private static WeakReference<Dialog> active = new WeakReference<>(null);

    private PlaybackArtists() {}

    /** Notes the navigation that opens the pages when a caller of {@link #show} has none. */
    public static void bindNav(NavController controller) {
        navigation = new WeakReference<>(controller);
    }

    static boolean openArtist(String id, String name) {
        if (!PlaybackArtistsData.isId(id)) {
            return false;
        }
        try {
            navigate(null, new PlaybackArtistsData.Entry(id, name, "Artist", "", ""));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void navigate(
            Function1<String, Unit> callback, PlaybackArtistsData.Entry entry) {
        String route = entry.artist()
                ? RoutesKt.artistRoute(entry.name, entry.id)
                : RoutesKt.albumRoute(entry.name, entry.artists, "", entry.id);
        if (callback != null) {
            callback.invoke(route);
            return;
        }
        NavController controller = navigation.get();
        if (controller == null) {
            throw new IllegalStateException("Navigation unavailable");
        }
        controller.navigate(route);
    }

    /** Shows the sheet for a song. Returns false when that is not possible now. */
    public static boolean show(String trackId, String names, Function1<String, Unit> callback) {
        if (!PlaybackArtistsData.isId(trackId)) {
            return false;
        }
        Activity owner = PlaybackAccounts.foregroundActivity();
        if (owner == null || owner.isFinishing() || owner.isDestroyed()) {
            return false;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> show(trackId, names, callback));
            return true;
        }
        hideKeyboard(owner);
        Dialog previous = active.get();
        if (previous != null) {
            previous.dismiss();
        }
        new Sheet(owner, trackId, callback).show();
        return true;
    }

    private static void hideKeyboard(Activity owner) {
        try {
            View focused = owner.getCurrentFocus();
            InputMethodManager keyboard =
                    (InputMethodManager) owner.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (focused != null && keyboard != null) {
                keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int dp(Activity owner, float value) {
        return Math.round(owner.getResources().getDisplayMetrics().density * value);
    }

    private static GradientDrawable background(int color, int radius, boolean outlined) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        if (outlined) {
            shape.setStroke(2, OUTLINE);
        }
        return shape;
    }

    private static TextView text(Activity owner, String value, int size, int color, boolean bold) {
        TextView label = new TextView(owner);
        Lang.setText(label, value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setTypeface(PlaybackSettingsUi.font(owner, bold ? 1 : 0));
        return label;
    }

    private static final class Sheet {
        private final Activity owner;
        private final String trackId;
        private final Function1<String, Unit> callback;
        private final Dialog dialog;
        private final LinearLayout panel;
        private final ScrollView scroll;
        private final LinearLayout list;

        Sheet(Activity owner, String trackId, Function1<String, Unit> callback) {
            this.owner = owner;
            this.trackId = trackId;
            this.callback = callback;
            dialog = new Dialog(owner);
            panel = new LinearLayout(owner);
            scroll = new ScrollView(owner);
            list = new LinearLayout(owner);
        }

        private int dp(float value) {
            return PlaybackArtists.dp(owner, value);
        }

        void show() {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            fillPanel();
            dialog.setOnDismissListener(ignored -> {
                if (active.get() == dialog) {
                    active = new WeakReference<>(null);
                }
            });
            dialog.setContentView(panel);
            dialog.show();
            active = new WeakReference<>(dialog);
            Window window = dialog.getWindow();
            if (window != null) {
                placeAtBottom(window);
            }
            load();
        }

        private void fillPanel() {
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(16), dp(10), dp(16), dp(18));
            GradientDrawable fill = background(ThemeStore.map(SHEET), dp(26), false);
            float radius = dp(26);
            fill.setCornerRadii(new float[] {radius, radius, radius, radius, 0, 0, 0, 0});
            panel.setBackground(fill);
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(dp(38), dp(5));
            place.gravity = Gravity.CENTER_HORIZONTAL;
            place.bottomMargin = dp(16);
            panel.addView(handle(), place);
            panel.addView(text(owner, "Artists & release", 17, TEXT, true));
            scroll.setFillViewport(false);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            panel.addView(
                    scroll,
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            addMessage(LOADING, QUIET_TEXT);
        }

        /** The bar at the top: a tap or a pull down closes the sheet. */
        private View handle() {
            View handle = new View(owner);
            handle.setBackground(background(OUTLINE, dp(2), false));
            Lang.describe(handle, "Dismiss artists");
            handle.setOnClickListener(clicked -> dialog.dismiss());
            float[] start = {0};
            handle.setOnTouchListener((touched, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    start[0] = event.getRawY();
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (event.getRawY() - start[0] > dp(55)) {
                        dialog.dismiss();
                    } else {
                        touched.performClick();
                    }
                }
                return true;
            });
            return handle;
        }

        private TextView addMessage(String message, int color) {
            TextView view = text(owner, message, 15, color, false);
            view.setPadding(0, dp(22), 0, dp(22));
            list.addView(view);
            return view;
        }

        /** Lets the panel reach the bottom edge, behind the navigation bar. */
        private void placeAtBottom(Window window) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(
                    PageViews.sheetWidth(owner), ViewGroup.LayoutParams.WRAP_CONTENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.65f;
            if (Build.VERSION.SDK_INT >= 31) {
                NewerAndroid.blurBehind(params, dp(18));
            }
            window.setAttributes(params);
            EdgeToEdgeKt.reachBottomEdge(window, panel, ThemeStore.map(SHEET));
        }

        private void load() {
            WORK.execute(() -> {
                try {
                    List<PlaybackArtistsData.Entry> entries = PlaybackArtistsData.load(trackId);
                    MAIN.post(() -> showEntries(entries));
                } catch (Throwable error) {
                    MAIN.post(this::offerRetry);
                }
            });
        }

        private void showEntries(List<PlaybackArtistsData.Entry> entries) {
            if (!dialog.isShowing() || owner.isDestroyed()) {
                return;
            }
            list.removeAllViews();
            int screen = owner.getResources().getDisplayMetrics().heightPixels;
            scroll.getLayoutParams().height =
                    Math.min(dp(entries.size() * 86 + 12), Math.round(screen * 0.62f));
            scroll.requestLayout();
            List<String> artists = new ArrayList<>();
            for (PlaybackArtistsData.Entry entry : entries) {
                addRow(entry);
                if (entry.artist()) {
                    artists.add(entry.id);
                }
            }
            FollowedArtists.look(owner, artists);
        }

        private void offerRetry() {
            if (!dialog.isShowing()) {
                return;
            }
            list.removeAllViews();
            TextView retry =
                    addMessage("Couldn't load artists. Tap to retry.", ThemeStore.map(0xffc8ecfa));
            retry.setOnClickListener(clicked -> {
                Lang.setText(retry, LOADING);
                retry.setOnClickListener(null);
                load();
            });
        }

        /** A row with the picture, name and kind of an artist or album, and its button. */
        private void addRow(PlaybackArtistsData.Entry entry) {
            LinearLayout row = new LinearLayout(owner);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));
            ImageView image = new ImageView(owner);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(
                    background(ThemeStore.map(0xff405158), dp(entry.artist() ? 40 : 6), false));
            image.setClipToOutline(true);
            Lang.describe(image, Lang.name(entry.name));
            row.addView(image, new LinearLayout.LayoutParams(dp(58), dp(58)));
            LinearLayout.LayoutParams wordsPlace =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            wordsPlace.setMarginStart(dp(14));
            wordsPlace.setMarginEnd(dp(10));
            row.addView(words(entry), wordsPlace);
            row.addView(
                    button(entry),
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
            list.addView(row);
            row.setOnClickListener(clicked -> open(entry));
            loadPicture(entry, image);
        }

        private LinearLayout words(PlaybackArtistsData.Entry entry) {
            LinearLayout words = new LinearLayout(owner);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView name = text(owner, Lang.name(entry.name), 17, TEXT, false);
            name.setMaxLines(2);
            words.addView(name);
            TextView kind = text(owner, entry.kind, 13, QUIET_TEXT, false);
            kind.setPadding(0, dp(5), 0, 0);
            words.addView(kind);
            return words;
        }

        private TextView button(PlaybackArtistsData.Entry entry) {
            TextView button = text(owner, "", 14, TEXT, true);
            button.setMaxLines(1);
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(15), 0, dp(15), 0);
            button.setBackground(background(Color.TRANSPARENT, dp(24), true));
            if (entry.artist()) {
                follow(button, entry);
            } else {
                save(button, entry);
            }
            return button;
        }

        private void open(PlaybackArtistsData.Entry entry) {
            try {
                navigate(callback, entry);
                dialog.dismiss();
            } catch (Throwable error) {
                Lang.toast(owner, "Couldn't open this page", Toast.LENGTH_SHORT).show();
            }
        }

        private void loadPicture(PlaybackArtistsData.Entry entry, ImageView image) {
            WORK.execute(() -> {
                PlaybackArtistsData.portrait(entry);
                MAIN.post(() -> {
                    if (dialog.isShowing() && !entry.image.isEmpty()) {
                        CoverLoader.load(image, entry.image, dp(58));
                    }
                });
            });
        }
    }

    /** Makes {@code button} follow the artist of {@code entry}, or stop following it. */
    private static void follow(TextView button, PlaybackArtistsData.Entry entry) {
        FollowedArtists.watch(button, entry.id, following -> {
            Lang.setText(button, following ? "Following" : "Follow");
            button.setContentDescription(
                    Lang.format(following ? "Unfollow {}" : "Follow {}", entry.name));
        });
        button.setOnClickListener(
                view -> FollowedArtists.set(
                        button.getContext(), entry.id, entry.name,
                        !FollowedArtists.follows(entry.id)));
    }

    /**
     * Makes {@code button} save the album of {@code entry} to the library, or remove it. It changes
     * once Spotify confirmed.
     */
    private static void save(TextView button, PlaybackArtistsData.Entry entry) {
        boolean[] saved = {Boolean.TRUE.equals(SpotifySync.INSTANCE.isAlbumSaved(entry.id))};
        Runnable label = () -> {
            Lang.setText(button, saved[0] ? "Saved" : "Save");
            button.setContentDescription(
                    Lang.format(saved[0] ? "Remove {}" : "Save {}", entry.name));
        };
        label.run();
        SpotifySync.INSTANCE.lookUpAlbum(button.getContext(), entry.id, known -> {
            if (button.isEnabled()) {
                saved[0] = known;
                label.run();
            }
            return Unit.INSTANCE;
        });
        button.setOnClickListener(view -> {
            boolean target = !saved[0];
            button.setEnabled(false);
            Lang.setText(button, "…");
            LibraryEntry album = entry.libraryEntry();
            SpotifySync.INSTANCE.setAlbumSaved(button.getContext(), album, target, done -> {
                if (done) {
                    saved[0] = target;
                } else {
                    Lang.toast(
                                    button.getContext(), "Couldn't update your library",
                                    Toast.LENGTH_SHORT)
                            .show();
                }
                button.setEnabled(true);
                label.run();
                return Unit.INSTANCE;
            });
        });
    }
}
