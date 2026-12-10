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
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Framework component for playback artists. */
public final class PlaybackArtists {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newFixedThreadPool(3, runnable -> { Thread thread = new Thread(runnable, "Spotishit-artists"); thread.setDaemon(true); return thread; });
    private static WeakReference<Object> navigation = new WeakReference<>(null);
    private static WeakReference<Dialog> active = new WeakReference<>(null);
    private static Object searchSong;
    private PlaybackArtists() { }
    public static void bindNav(Object controller) { navigation = new WeakReference<>(controller); }
    private static Activity activity() {
        try { Object value = ((WeakReference<?>) PlaybackReflect.field(Class.forName("com.music.spotui.stream.PlaybackAccounts"), "foreground")).get(); return value instanceof Activity ? (Activity) value : null; }
        catch (Throwable ignored) { return null; }
    }
    public static Object singer(Object song, Object modifier) {
        try {
            if (modifier == null) { modifier = PlaybackReflect.field(Class.forName("androidx.compose.ui.Modifier"), "Companion"); }
            if (song == null || PlaybackArtistsData.string(song, "getUrl").startsWith("episode:") || !PlaybackArtistsData.id(PlaybackArtistsData.string(song, "getSpotifyTrackId"))) { return modifier; }
            Object action = PlaybackReflect.function("Function0", (self, method, args) -> { show(PlaybackArtistsData.string(song, "getSpotifyTrackId"), PlaybackArtistsData.string(song, "getSinger"), null); return PlaybackReflect.unit(); });
            return PlaybackReflect.stat("androidx.compose.foundation.ClickableKt", "clickable-oSLSa3U$default", modifier, false, "Choose artist", null, null, action, 13, null);
        } catch (Throwable ignored) { return modifier; }
    }
    public static void caption(TextView view, Object row) {
        try {
            Object hit = PlaybackReflect.field(row, "hit");
            Object recent = PlaybackReflect.field(row, "recent");
            boolean track = hit != null && ((Number) PlaybackReflect.field(hit, "type")).intValue() == 1 || recent != null && "song".equals(PlaybackArtistsData.string(recent, "getType"));
            if (!track) { view.setOnClickListener(null); view.setClickable(false); return; }
            Object song = PlaybackReflect.stat("com.music.spotui.play.SearchOverlay", "songFor", row);
            if (song == null || PlaybackArtistsData.string(song, "getUrl").startsWith("episode:") || !PlaybackArtistsData.id(PlaybackArtistsData.string(song, "getSpotifyTrackId"))) { view.setOnClickListener(null); view.setClickable(false); return; }
            view.setOnClickListener(clicked -> show(PlaybackArtistsData.string(song, "getSpotifyTrackId"), PlaybackArtistsData.string(song, "getSinger"), null));
        } catch (Throwable ignored) { view.setOnClickListener(null); view.setClickable(false); }
    }
    public static void searchSelection(Object row) {
        try { searchSong = PlaybackReflect.stat("com.music.spotui.play.SearchOverlay", "songFor", row); }
        catch (Throwable ignored) { searchSong = null; }
    }
    public static boolean searchMenu(String singer, String artistId) {
        Object song = searchSong;
        if (song == null || !singer.equals(PlaybackArtistsData.string(song, "getSinger"))) { return false; }
        try { PlaybackReflect.stat("com.music.spotui.play.SearchOverlay", "dismissSheet"); } catch (Throwable ignored) { }
        return show(PlaybackArtistsData.string(song, "getSpotifyTrackId"), singer, null);
    }
    private static int dp(Activity owner, float value) { return Math.round(owner.getResources().getDisplayMetrics().density * value); }
    private static GradientDrawable background(int color, int radius, boolean outline) {
        GradientDrawable value = new GradientDrawable(); value.setColor(color); value.setCornerRadius(radius); if (outline) { value.setStroke(2, 0xff71848c); } return value;
    }
    private static TextView text(Activity owner, String value, int size, int color, boolean bold) {
        TextView label = new TextView(owner); Lang.setText(label, value); label.setTextSize(size); label.setTextColor(color); label.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL)); return label;
    }
    private static void navigate(Object callback, PlaybackArtistsData.Entry entry) throws Exception {
        String name = entry.name; if (!entry.artist() && name.matches(".*[/?#%&].*")) { name = Uri.encode(name); }
        String route = String.valueOf(PlaybackReflect.stat("com.music.spotui.ui.navigation.RoutesKt", entry.artist() ? "artistRoute" : "albumRoute", name, entry.artist() ? entry.id : entry.artists));
        if (callback != null) { PlaybackReflect.call(callback, "invoke", route); return; }
        Object nav = navigation.get(); if (nav == null) { throw new IllegalStateException("Navigation unavailable"); }
        PlaybackReflect.stat("androidx.navigation.NavController", "navigate$default", nav, route, null, null, 6, null);
    }
    static boolean openArtist(String id, String name) {
        if (!PlaybackArtistsData.id(id)) { return false; }
        try { navigate(null, new PlaybackArtistsData.Entry(id, name, "Artist", "", "")); return true; }
        catch (Throwable ignored) { return false; }
    }
    public static boolean show(String trackId, String names, Object callback) {
        if (!PlaybackArtistsData.id(trackId)) { return false; }
        Activity owner = activity(); if (owner == null || owner.isFinishing() || owner.isDestroyed()) { return false; }
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> show(trackId, names, callback)); return true; }
        try { View focused = owner.getCurrentFocus(); android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager) owner.getSystemService(android.content.Context.INPUT_METHOD_SERVICE); if (focused != null && keyboard != null) { keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0); } } catch (Throwable ignored) { }
        Dialog previous = active.get(); if (previous != null) { previous.dismiss(); }
        if (com.music.spotui.desk.Desk.artistPopup(names, callback)) { return true; }
        Dialog dialog = new Dialog(owner); dialog.requestWindowFeature(Window.FEATURE_NO_TITLE); dialog.setCanceledOnTouchOutside(true);
        LinearLayout panel = new LinearLayout(owner); panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(owner, 16), dp(owner, 10), dp(owner, 16), dp(owner, 18));
        GradientDrawable fill = background(ThemeStore.map(0xff202b2f), dp(owner, 26), false); float radius = dp(owner, 26); fill.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0}); panel.setBackground(fill);
        View handle = new View(owner); handle.setBackground(background(0xff71848c, dp(owner, 2), false)); Lang.describe(handle, "Dismiss artists"); handle.setOnClickListener(view -> dialog.dismiss());
        LinearLayout.LayoutParams handleSize = new LinearLayout.LayoutParams(dp(owner, 38), dp(owner, 5)); handleSize.gravity = Gravity.CENTER_HORIZONTAL; handleSize.bottomMargin = dp(owner, 16); panel.addView(handle, handleSize);
        panel.addView(text(owner, "Artists & release", 17, 0xffecf4f7, true));
        ScrollView scroll = new ScrollView(owner); scroll.setFillViewport(false); LinearLayout list = new LinearLayout(owner); list.setOrientation(LinearLayout.VERTICAL); scroll.addView(list);
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView loading = text(owner, "Loading artists…", 15, 0xffb3c3ca, false); loading.setPadding(0, dp(owner, 22), 0, dp(owner, 22)); list.addView(loading);
        dialog.setOnDismissListener(ignored -> { if (active.get() == dialog) { active = new WeakReference<>(null); } });
        dialog.setContentView(panel); dialog.show(); active = new WeakReference<>(dialog);
        Window window = dialog.getWindow(); if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); window.setGravity(Gravity.BOTTOM); window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); WindowManager.LayoutParams params = window.getAttributes(); params.dimAmount = 0.65f;
            if (Build.VERSION.SDK_INT >= 31) { params.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND; params.setBlurBehindRadius(dp(owner, 18)); }
            window.setAttributes(params); window.setNavigationBarColor(Color.TRANSPARENT); if (Build.VERSION.SDK_INT >= 29) { window.setNavigationBarContrastEnforced(false); } if (Build.VERSION.SDK_INT >= 30) { window.setDecorFitsSystemWindows(false); WindowManager.LayoutParams edge = window.getAttributes(); edge.setFitInsetsTypes(0); edge.setFitInsetsSides(0); window.setAttributes(edge); } else { window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION); } panel.setOnApplyWindowInsetsListener((view, insets) -> { int bottom = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom : insets.getSystemWindowInsetBottom(); panel.setPadding(dp(owner, 16), dp(owner, 10), dp(owner, 16), dp(owner, 18) + bottom); return insets; }); panel.requestApplyInsets();
        }
        float[] start = {0}; handle.setOnTouchListener((view, event) -> { if (event.getActionMasked() == MotionEvent.ACTION_DOWN) { start[0] = event.getRawY(); } if (event.getActionMasked() == MotionEvent.ACTION_UP) { if (event.getRawY() - start[0] > dp(owner, 55)) { dialog.dismiss(); } else { view.performClick(); } } return true; });
        load(owner, dialog, list, scroll, trackId, callback); return true;
    }
    private static void load(Activity owner, Dialog dialog, LinearLayout list, ScrollView scroll, String trackId, Object callback) {
        WORK.execute(() -> {
            try {
                List<PlaybackArtistsData.Entry> entries = PlaybackArtistsData.load(trackId);
                MAIN.post(() -> { if (dialog.isShowing() && !owner.isDestroyed()) { list.removeAllViews(); int height = Math.min(dp(owner, entries.size() * 86 + 12), Math.round(owner.getResources().getDisplayMetrics().heightPixels * 0.62f)); scroll.getLayoutParams().height = height; scroll.requestLayout(); java.util.Map<PlaybackArtistsData.Entry, TextView> buttons = new java.util.HashMap<>(); for (PlaybackArtistsData.Entry entry : entries) { buttons.put(entry, row(owner, dialog, list, entry, callback)); } WORK.execute(() -> { try { PlaybackArtistsData.status(entries); } catch (Throwable ignored) { } MAIN.post(() -> { if (!dialog.isShowing()) { return; } for (PlaybackArtistsData.Entry entry : entries) { TextView button = buttons.get(entry); if (button.isEnabled()) { Lang.setText(button, label(entry)); } } }); }); } });
            } catch (Throwable error) {
                MAIN.post(() -> { if (!dialog.isShowing()) { return; } list.removeAllViews(); TextView retry = text(owner, "Couldn't load artists. Tap to retry.", 15, ThemeStore.map(0xffc8ecfa), false); retry.setPadding(0, dp(owner, 22), 0, dp(owner, 22)); list.addView(retry); retry.setOnClickListener(view -> { Lang.setText(retry, "Loading artists…"); retry.setOnClickListener(null); load(owner, dialog, list, scroll, trackId, callback); }); });
            }
        });
    }
    private static String label(PlaybackArtistsData.Entry entry) { return Boolean.TRUE.equals(entry.saved) ? (entry.artist() ? "Following" : "Saved") : (entry.artist() ? "Follow" : "Save"); }
    private static TextView row(Activity owner, Dialog dialog, LinearLayout list, PlaybackArtistsData.Entry entry, Object callback) {
        LinearLayout row = new LinearLayout(owner); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, dp(owner, 10), 0, dp(owner, 10));
        ImageView image = new ImageView(owner); image.setScaleType(ImageView.ScaleType.CENTER_CROP); image.setBackground(background(ThemeStore.map(0xff405158), entry.artist() ? dp(owner, 40) : dp(owner, 6), false)); image.setClipToOutline(true); Lang.describe(image, entry.name); row.addView(image, new LinearLayout.LayoutParams(dp(owner, 58), dp(owner, 58)));
        LinearLayout words = new LinearLayout(owner); words.setOrientation(LinearLayout.VERTICAL); TextView name = text(owner, entry.name, 17, 0xffecf4f7, false); name.setMaxLines(2); words.addView(name); TextView kind = text(owner, entry.kind, 13, 0xffb3c3ca, false); kind.setPadding(0, dp(owner, 5), 0, 0); words.addView(kind);
        LinearLayout.LayoutParams wordSize = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); wordSize.setMargins(dp(owner, 14), 0, dp(owner, 10), 0); row.addView(words, wordSize);
        TextView follow = text(owner, entry.artist() ? "Follow" : "Save", 14, 0xffecf4f7, true); follow.setMaxLines(1); follow.setGravity(Gravity.CENTER); follow.setPadding(dp(owner, 15), 0, dp(owner, 15), 0); follow.setBackground(background(Color.TRANSPARENT, dp(owner, 24), true)); Lang.describe(follow, (entry.artist() ? "Follow " : "Save ") + entry.name); row.addView(follow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(owner, 48))); list.addView(row);
        row.setOnClickListener(view -> { try { navigate(callback, entry); dialog.dismiss(); } catch (Throwable error) { Lang.toast(owner, "Couldn't open this page", Toast.LENGTH_SHORT).show(); } });
        follow.setOnClickListener(view -> {
            boolean save = !Boolean.TRUE.equals(entry.saved); entry.pending = true; entry.revision++; follow.setEnabled(false); Lang.setText(follow, "…");
            WORK.execute(() -> { boolean success = false; try { success = PlaybackArtistsData.save(entry, save); } catch (Throwable ignored) { } final boolean accepted = success; MAIN.post(() -> { if (!dialog.isShowing()) { return; } entry.pending = false; follow.setEnabled(true); Lang.setText(follow, label(entry)); if (!accepted) { Lang.toast(owner, "Couldn't update your Spotify library. Try again.", Toast.LENGTH_SHORT).show(); } }); });
        });
        WORK.execute(() -> {
            PlaybackArtistsData.portrait(entry);
            MAIN.post(() -> { if (!dialog.isShowing()) { return; } if (follow.isEnabled()) { Lang.setText(follow, label(entry)); } if (!entry.image.isEmpty()) { try { PlaybackReflect.stat("com.music.spotui.play.SearchOverlay", "loadImage", image, entry.image, dp(owner, 58)); } catch (Throwable ignored) { } } });
        });
        return follow;
    }
}
