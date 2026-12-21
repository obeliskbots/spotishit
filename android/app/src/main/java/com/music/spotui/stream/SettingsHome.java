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
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.ui.plugins.PluginsActivity;

/**
 * The Settings screen. Every page has a large title, then short rows in rounded groups on a true
 * black background ({@link SettingsKit}); a row shows its current value on the right and opens a
 * page, a studio or a choice. The home lists Appearance, Sound, Playback, Controls and Data and
 * storage, then Language and About. The account page, Extensions and Spotishit TV are reached from
 * the profile sidebar. Each page remembers how far it was scrolled, so Back returns to the same
 * place in the list, and every page change uses the same short slide.
 *
 * <p>The home has a search field under its title. Typing replaces the rows with matching pages and
 * settings from {@link SettingsIndex}, ranked by {@link SettingsSearch}; a result opens its page and
 * briefly highlights the row. Back from that page returns to the results, and Back or clearing the
 * field returns to the normal home.
 *
 * <p>Settings is an opaque window over the app. Once it has opened, the app window underneath is
 * hidden so it stops drawing and releases its display buffers, and the decoded images and drawing
 * caches that only that window used are released too ({@link #trimCovered}).
 */
public final class SettingsHome {
    /** Pages whose rows show the state of a studio window; they are rebuilt when it closes. */
    private static final java.util.Set<String> STUDIO_PAGES = new java.util.HashSet<>(java.util.Arrays.asList("Settings", "Appearance"));
    /** Scroll position of each page, kept for the process so a reopened Settings home returns to its place. */
    private static final java.util.HashMap<String, Integer> SCROLLS = new java.util.HashMap<>();
    /** A page to show instead of the home the next time Settings opens, set by the profile sidebar. */
    private static volatile String startPage;

    /**
     * Makes the next Settings screen open straight at [page] ("Account", "About", "Appearance", "Widgets", "Speed
     * and pitch", "Sound effects", "Podcasts" or one of the three quality pages). Back from that page leaves
     * Settings instead of showing the home.
     */
    public static void startAt(String page) { startPage = page; }

    /**
     * Opens Settings straight at [page] from outside Settings, for example from a Now Playing card. Back from that
     * page closes Settings and returns to the screen that opened it. Returns false when the app's navigation is not
     * available, in which case nothing opens.
     */
    public static boolean openAt(String page) {
        Object nav = com.music.spotui.ui.AppWindow.nav();
        if (nav == null) return false;
        startAt(page);
        try { PlaybackReflect.call(nav, "navigate", com.music.spotui.ui.navigation.Routes.Settings.INSTANCE.getRoute()); return true; }
        catch (Exception error) { startPage = null; return false; }
    }

    /**
     * Opens the podcast settings page (speed, headset buttons, captions, comments, episode order, inserted ads and
     * sponsor segments) from the podcast player menu or a show page. Back closes Settings again. Returns false when
     * the app's navigation is not available.
     */
    public static boolean openPodcastSettings() { return openAt(PodcastSettings.TITLE); }

    /** Titles of the quality pages, which also hold the source order of the chosen quality. */
    static final String WIFI_QUALITY = "Wi-Fi quality", CELL_QUALITY = "Mobile data quality", DOWNLOAD_QUALITY = "Download quality";

    /** The most results shown for one query. */
    private static final int RESULT_LIMIT = 40;
    /** The search index and the app language it was translated for, shared by every Settings screen. */
    private static volatile SettingsSearch.Index searchIndex;
    private static volatile String searchIndexTag;

    private final Context context;
    private final Runnable player, logout;
    private final LinearLayout root, page, content;
    private final TextView title, bigTitle;
    private final View hairline;
    private LinearLayout searchBar;
    private android.widget.EditText field;
    private ImageView clear;
    /** Whether the search index is being built on a background thread. Read and written on the main thread. */
    private boolean indexing;
    /** The page opened from a search result; Back from it returns to the results. */
    private String searchReturn;
    private final ScrollView scroll;
    private final Object nav;
    private android.app.Dialog dialog;
    private String current = "Settings";
    private boolean closing, lostFocus;
    /** Direction of the next page change: 1 when a page is opened, -1 when Back returns to its parent. */
    private int motion = 1;
    /** The page Settings was opened at when it was not the home; Back from it leaves Settings. */
    private String entry;
    private final java.util.HashMap<String, String> parents = new java.util.HashMap<>();
    private final java.util.HashMap<String, Runnable> builders = new java.util.HashMap<>();
    private final SoundSettings.Host host = new SoundSettings.Host() {
        public void open(String name, String parent, Runnable build) { parents.put(name, parent); builders.put(name, build); page(name); build.run(); }
        public LinearLayout content() { return content; }
    };

    private SettingsHome(Context context, Runnable player, Runnable logout, Object nav) {
        this.context = context; this.player = player; this.logout = logout; this.nav = nav;
        root = new LinearLayout(context); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SettingsKit.BACKGROUND);
        // The keyboard counts as a bottom inset, so search results stay above it.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    | androidx.core.view.WindowInsetsCompat.Type.displayCutout() | androidx.core.view.WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); return insets;
        });
        // The toolbar: a round back button and the page name, which shows once the large title has
        // scrolled under it.
        FrameLayout toolbar = new FrameLayout(context);
        ImageView back = new ImageView(context); back.setScaleType(ImageView.ScaleType.CENTER);
        back.setImageDrawable(new SettingsGlyphs("back", SettingsKit.TEXT, dp(22)));
        back.setBackground(SettingsKit.pressRound(context)); Lang.describe(back, "Back");
        back.setFocusable(true); back.setClickable(true); back.setOnClickListener(view -> back());
        FrameLayout.LayoutParams backSize = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER_VERTICAL | Gravity.START);
        backSize.setMarginStart(dp(6));
        toolbar.addView(back, backSize);
        title = SettingsKit.text(context, "Settings", 17, 1, SettingsKit.TEXT);
        title.setGravity(Gravity.CENTER); title.setSingleLine(true); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAlpha(0f); title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams titleSize = new FrameLayout.LayoutParams(-1, -1);
        titleSize.setMargins(dp(60), 0, dp(60), 0);
        toolbar.addView(title, titleSize);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(52)));
        hairline = new View(context); hairline.setBackgroundColor(SettingsKit.LINE); hairline.setAlpha(0f);
        root.addView(hairline, new LinearLayout.LayoutParams(-1, Math.max(1, context.getResources().getDisplayMetrics().densityDpi / 320)));
        scroll = new ScrollView(context); scroll.setFillViewport(true); scroll.setClipToPadding(false); scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setPadding(0, 0, 0, dp(36));
        page = new LinearLayout(context); page.setOrientation(LinearLayout.VERTICAL);
        bigTitle = SettingsKit.pageTitle(context, "Settings");
        page.addView(bigTitle, new LinearLayout.LayoutParams(-1, -2));
        searchBar = searchBar();
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(-1, dp(40));
        barSize.setMargins(dp(SettingsKit.INSET), 0, dp(SettingsKit.INSET), dp(4));
        page.addView(searchBar, barSize);
        content = new LinearLayout(context); content.setOrientation(LinearLayout.VERTICAL);
        page.addView(content, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> updateTitle());
        bigTitle.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> updateTitle());
        String start = startPage; startPage = null;
        if ("Account".equals(start)) { entry = start; accounts(); }
        else if ("About".equals(start)) { entry = start; about(); }
        else if ("Appearance".equals(start)) { entry = start; appearance(); }
        else if (WidgetsPage.TITLE.equals(start)) { entry = start; WidgetsPage.page(context, host); }
        else if (SoundSettings.SPEED.equals(start)) { entry = start; SoundSettings.speed(context, host); }
        else if (TuneUi.EFFECTS.equals(start)) { entry = start; TuneUi.effects(context, host, SoundSettings.SOUND); }
        else if (PodcastSettings.TITLE.equals(start)) { entry = start; PodcastSettings.page(context, host, "Settings"); }
        else if (HomeLayout.PAGE.equals(start)) { entry = start; HomeLayout.page(context, host, "Appearance"); }
        else if (DATA_PAGE.equals(start)) { entry = start; dataMode("Settings"); }
        else if (WIFI_QUALITY.equals(start)) { entry = start; qualityChoices("wifi_quality", WIFI_QUALITY); }
        else if (CELL_QUALITY.equals(start)) { entry = start; qualityChoices("cell_quality", CELL_QUALITY); }
        else if (DOWNLOAD_QUALITY.equals(start)) { entry = start; qualityChoices("download_quality", DOWNLOAD_QUALITY); }
        else { home(); restoreScroll("Settings"); }
        // The Customize editor opens as its own window; when it closes, the page that opened it is
        // rebuilt in place so its rows show the new choice.
        root.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            // Back in front (for example after the app was in the background, which shows the
            // activity window again): hide the window underneath once more.
            if (focused) scheduleCover();
            // Only a return of focus counts; the first focus when Settings opens does not.
            if (!focused) { lostFocus = true; return; }
            if (!lostFocus || !STUDIO_PAGES.contains(current)) return;
            lostFocus = false;
            motion = 0;
            if ("Settings".equals(current)) home();
            else {
                Runnable build = builders.get(current);
                if (build != null) { page(current); build.run(); }
            }
        });
    }

    public static View build(Context context, Runnable player, Runnable logout, Object nav) {
        SettingsHome settings = new SettingsHome(context, player, logout, nav);
        View anchor = new View(context);
        anchor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { anchor.post(() -> { if (anchor.isAttachedToWindow()) settings.show(); }); }
            public void onViewDetachedFromWindow(View view) { settings.dismiss(); }
        });
        return anchor;
    }

    private void show() {
        if (dialog != null && dialog.isShowing()) return;
        dialog = new android.app.Dialog(context, android.R.style.Theme_Material_NoActionBar) {
            public void onBackPressed() { back(); }
        };
        // Leaving for another screen (Extensions, Spotishit TV) keeps the place in the list.
        dialog.setOnDismissListener(d -> { if (!closing) SCROLLS.put(current, scroll.getScrollY()); uncoverNow(); });
        dialog.setContentView(root); dialog.setCanceledOnTouchOutside(false);
        android.view.Window window = dialog.getWindow();
        // The keyboard opens only when the search field is tapped, and resizes the page instead of covering it.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setStatusBarColor(SettingsKit.BACKGROUND);
        window.setNavigationBarColor(SettingsKit.BACKGROUND); window.setNavigationBarContrastEnforced(false);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(SettingsKit.BACKGROUND));
        SettingsKit.motion(window);
        dialog.show(); window.setLayout(-1, -1); root.requestApplyInsets();
        scheduleCover();
    }

    /** How long after Settings opens the activity window underneath is hidden, so the opening animation has finished. */
    private static final long COVER_DELAY_MS = 600L;
    /** How long after the window underneath is hidden its images and drawing caches are released. */
    private static final long TRIM_DELAY_MS = 1500L;
    /** The activity's window while Settings hides it; null while it is shown. Main thread only. */
    private View coveredHost;
    /** Whether the memory of the hidden window was released during this cover. Main thread only. */
    private boolean trimmed;
    private final Runnable coverHost = this::coverHost;
    private final Runnable trimCovered = this::trimCovered;
    /** True while Settings waits for the activity window's first frame before it closes. */
    private boolean closePending;
    /** The close that runs once the activity window has drawn, while [closePending] is true. */
    private Runnable pendingClose;
    private void scheduleCover() { root.removeCallbacks(coverHost); root.postDelayed(coverHost, COVER_DELAY_MS); }
    /**
     * Settings fills the screen with an opaque window, so the activity window underneath cannot be
     * seen. Once Settings has opened, that window is set invisible, which is how Android itself
     * hides the window of a stopped activity: it releases its display buffers (about 40 MB on a
     * 1080x2400 screen) and stops drawing frames. [dismiss] shows it again before Settings closes.
     */
    private void coverHost() {
        if (dialog == null || !dialog.isShowing() || closing || closePending || !root.isAttachedToWindow() || root.getWidth() == 0) return;
        android.app.Activity activity = activity(context);
        if (activity == null || activity.isFinishing() || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor.getVisibility() != View.VISIBLE) return;
        decor.setVisibility(View.INVISIBLE);
        coveredHost = decor;
        if (!trimmed) root.postDelayed(trimCovered, TRIM_DELAY_MS);
    }
    /**
     * Releases memory that only the hidden app window used: the image loader's cache of decoded
     * covers that are not on any screen (covers shown when Settings closes are read back from the
     * disk cache), the drawing caches of the render thread, and then the garbage those leave.
     * It runs once per opening of Settings.
     */
    private void trimCovered() {
        if (coveredHost == null || dialog == null || !dialog.isShowing() || closing || trimmed) return;
        trimmed = true;
        try { com.bumptech.glide.Glide.get(context).clearMemory(); } catch (Throwable ignored) { }
        try { com.music.spotui.lyrics.CoveredTrim.release(); } catch (Throwable ignored) { }
        Thread collect = new Thread(() -> Runtime.getRuntime().gc(), "settings-trim");
        collect.setDaemon(true);
        collect.start();
    }
    private static android.app.Activity activity(Context context) {
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof android.app.Activity) return (android.app.Activity) context;
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return null;
    }
    /** Shows the activity window again at once, if Settings hid it. */
    private void uncoverNow() {
        root.removeCallbacks(coverHost);
        root.removeCallbacks(trimCovered);
        View decor = coveredHost; coveredHost = null;
        if (decor != null && decor.getVisibility() != View.VISIBLE) decor.setVisibility(View.VISIBLE);
    }
    /**
     * Closes Settings. When the activity window underneath was hidden, it is shown first and
     * Settings closes once that window has drawn a frame (at most 300 ms later), so no empty frame
     * appears between the two.
     */
    private void dismiss() {
        android.app.Dialog shown = dialog;
        if (shown == null) return;
        android.app.Activity activity = activity(context);
        boolean leaving = activity == null || activity.isFinishing() || activity.isDestroyed() || activity.isChangingConfigurations();
        if (closePending) {
            // Settings already waits for the activity window's next frame. An activity that is going
            // away draws no further frame, so Settings closes now rather than outliving it.
            Runnable pending = pendingClose;
            if (leaving && pending != null) pending.run();
            return;
        }
        View decor = coveredHost;
        boolean hidden = decor != null && decor.getVisibility() != View.VISIBLE;
        uncoverNow();
        boolean[] done = {false};
        Runnable close = () -> {
            if (done[0]) return;
            done[0] = true;
            closePending = false;
            pendingClose = null;
            try { if (shown.isShowing()) shown.dismiss(); } catch (RuntimeException ignored) { }
        };
        if (!hidden || leaving || decor.getWindowToken() == null || !shown.isShowing()) { close.run(); return; }
        closePending = true;
        pendingClose = close;
        decor.getViewTreeObserver().registerFrameCommitCallback(close);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(close, 300L);
    }
    private int dp(int value) { return SettingsKit.dp(context, value); }
    private void back() {
        String page = current;
        if (searchReturn != null && page.equals(searchReturn)) {
            // A page opened from a search result goes back to the results.
            motion = -1;
            home(); restoreScroll("Settings");
            return;
        }
        if (page.equals("Settings") && !query().isEmpty()) {
            // Back with a query clears it and shows the normal home.
            hideKeyboard(); field.setText("");
            return;
        }
        if (page.equals("Settings") || page.equals(entry)) {
            // Leaving Settings altogether: the next visit starts at the top.
            closing = true; SCROLLS.clear();
            dismiss(); try { PlaybackReflect.call(nav, "popBackStack"); } catch (Exception ignored) { }
            return;
        }
        String parent = parents.get(page);
        Runnable build = parent == null ? null : builders.get(parent);
        motion = -1;
        if (build != null) { page(parent); build.run(); }
        else { parent = "Settings"; home(); }
        restoreScroll(parent);
    }
    /** Scrolls back to where [name] was left, once the rebuilt page has been laid out. */
    private void restoreScroll(String name) {
        Integer saved = SCROLLS.get(name);
        if (saved != null && saved > 0) scrollAfterLayout(saved);
    }
    private void scrollAfterLayout(int y) {
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                scroll.scrollTo(0, y);
                updateTitle();
                return true;
            }
        });
    }
    /** Shows the small toolbar title and the hairline once the large title has scrolled under the toolbar. */
    private void updateTitle() {
        float shown = 0f;
        if (bigTitle.getHeight() > 0) {
            float start = bigTitle.getBottom() - dp(30);
            shown = Math.max(0f, Math.min(1f, (scroll.getScrollY() - start) / dp(14)));
        }
        if (title.getAlpha() != shown) title.setAlpha(shown);
        if (hairline.getAlpha() != shown) hairline.setAlpha(shown);
    }

    /** The Settings line icon [name] in the text colour, at row size. */
    private Drawable line(String name) { return new SettingsGlyphs(name, SettingsKit.TEXT, dp(SettingsKit.ICON)); }
    /** The row icon for a [SoundIcons] kind. */
    private Drawable sound(int kind) { return SoundSettings.glyph(context, kind); }

    /**
     * Draws one of the Settings icons for the profile sidebar, so both share one icon style. Names:
     * palette, grid, spark, history, heart, download, search, gear, cloud, tv, account; anything else draws
     * the info icon.
     */
    public static Drawable glyph(String name, int color, int px) {
        switch (name) {
            case "palette": case "tv": case "account": case "spark": case "history": case "heart":
            case "download": case "search": case "gear": case "cloud":
                return new SettingsGlyphs(name, color, px);
            case "grid": return new SettingsGlyphs("widgets", color, px);
            default: return new SettingsGlyphs("about", color, px);
        }
    }

    /**
     * Shows the page [name]. Moving to another page saves the scroll position of the one left and
     * slides the new page in; rebuilding the page already shown (after a change on it) keeps its
     * position and does not move.
     */
    private void page(String name) {
        int y = scroll.getScrollY();
        boolean same = name.equals(current);
        SCROLLS.put(current, y);
        current = name;
        Lang.setText(title, name); Lang.setText(bigTitle, name);
        boolean home = "Settings".equals(name);
        searchBar.setVisibility(home ? View.VISIBLE : View.GONE);
        if (!home) hideKeyboard();
        content.removeAllViews();
        if (same) scrollAfterLayout(y);
        else { scroll.scrollTo(0, 0); SettingsKit.enter(page, motion); }
        motion = 1;
        updateTitle();
    }

    private void home() {
        searchReturn = null;
        page("Settings");
        String query = query();
        if (!query.isEmpty()) { showResults(query); return; }
        SettingsKit.row(content, line("palette"), "Appearance", com.music.spotui.vibes.Vibes.themeSummary(context), this::appearance);
        SoundFx.Profile eq = SoundFx.profile(context);
        SettingsKit.row(content, line("sound"), "Sound", eq.on ? eq.preset : "", () -> SoundSettings.sound(context, host, "Settings"));
        SettingsKit.row(content, line("playback"), "Playback", qualityName("wifi_quality"), this::playback);
        // Online, Data saver or Offline; the same choices as the profile panel's Data saver row.
        SettingsKit.row(content, line("cell"), "Data saver", dataSummary(), () -> dataMode("Settings"));
        SettingsKit.row(content, line("controls"), "Controls", "", this::controls);
        SettingsKit.row(content, line("storage"), "Data and storage", "", this::storage);
        SettingsKit.row(content, line("battery"), "Battery",
                com.music.spotui.power.PowerMode.NAMES[com.music.spotui.power.PowerMode.mode(context)], this::battery);
        SettingsKit.group(content);
        SettingsKit.row(content, line("language"), "Language", Lang.currentName(context), () -> Lang.settings(context, host, "Settings"));
        SettingsKit.row(content, line("about"), "About", versionName(), this::about);
    }

    /**
     * Appearance: the Customize editor (colours, the Home glow, decorations, the tab bar, the mini
     * player, the seek bar and the player buttons, edited on a live preview) and the app icon, then
     * how Home and Now Playing are arranged, then the home screen widgets and the lock screen.
     */
    private void appearance() {
        host.open("Appearance", "Settings", () -> {
            SettingsKit.row(content, line("palette"), "Customize", com.music.spotui.vibes.Vibes.themeSummary(context),
                    () -> com.music.spotui.vibes.VibeStudioActivity.open(context));
            SettingsKit.row(content, line("appicon"), "App icon", AppIcons.summary(context), () -> AppIcons.page(context, host));
            SettingsKit.header(content, "Layout");
            SettingsKit.row(content, line("home"), "Home layout", HomeLayout.summary(context), () -> HomeLayout.page(context, host, "Appearance"));
            SettingsKit.row(content, line("cards"), TuneUi.NOW, NowLayout.custom(context) ? "Custom" : "Default", () -> TuneUi.now(context, host, "Appearance"));
            SettingsKit.header(content, "Outside the app");
            SettingsKit.row(content, line("widgets"), WidgetsPage.TITLE, WidgetsPage.summary(context), () -> WidgetsPage.page(context, host));
            SettingsKit.row(content, line("lockscreen"), LockScreenPage.TITLE, LockScreenPage.summary(context), () -> LockScreenPage.page(context, host));
        });
    }

    /** The release name from the bundled release file, or an empty string. */
    private String versionName() {
        try (java.io.BufferedReader release = new java.io.BufferedReader(new java.io.InputStreamReader(context.getAssets().open("spotishit-release"), java.nio.charset.StandardCharsets.UTF_8))) {
            String line = release.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    /** The Spotify and Local switches. At least one of them stays on. */
    private void appendMusicSources() {
        com.music.spotui.modes.Modes modes = com.music.spotui.modes.AppModes.ensure(context);
        SettingsKit.switchRow(content, null, "Spotify", "Playlists, likes and Home", modes.getSpotify(), (button, checked) -> {
            if (!checked && !com.music.spotui.modes.AppModes.localEnabled(context)) {
                button.setChecked(true);
                Lang.toast(context, "At least one music source must stay on.", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            com.music.spotui.modes.AppModes.setSpotify(context, checked);
            if (checked && com.music.spotui.data.api.SpotifySession.INSTANCE.spDc(context).isBlank()) {
                dismiss();
                try { PlaybackReflect.call(nav, "navigate", "login"); } catch (Exception ignored) { }
            }
        });
        SettingsKit.switchRow(content, null, "Local", "Music files on this phone", modes.getLocal(), (button, checked) -> {
            if (!checked && !com.music.spotui.modes.AppModes.spotifyEnabled(context)) {
                button.setChecked(true);
                Lang.toast(context, "At least one music source must stay on.", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            com.music.spotui.modes.AppModes.setLocal(context, checked);
            if (checked) com.music.spotui.local.LocalLibraryStore.ensureStarted(context);
        });
    }

    private void controls() {
        host.open("Controls", "Settings", () -> {
            SoundSettings.navRow(context, content, SoundIcons.SWIPE, TuneUi.GESTURES, "", () -> TuneUi.gestures(context, host, "Controls"));
            SoundSettings.navRow(context, content, SoundIcons.TABS, TuneUi.NAVIGATION, Controls.tabNames(context).size() + " " + Lang.t("tabs"), () -> TuneUi.navigation(context, host, "Controls"));
            TextView[] tile = new TextView[1];
            tile[0] = SoundSettings.navRow(context, content, SoundIcons.PLAY, "Quick Settings tile", com.music.spotui.qs.PlaybackTile.summary(context),
                    () -> com.music.spotui.qs.PlaybackTile.requestAdd(context, () -> { if (tile[0] != null) Lang.setText(tile[0], com.music.spotui.qs.PlaybackTile.summary(context)); }));
        });
    }

    private void accounts() {
        host.open("Account", "Settings", () -> {
            SettingsKit.header(content, "Music sources");
            appendMusicSources();
            SettingsKit.header(content, "Spotify");
            int added = com.music.spotui.accounts.SpotifyAccountPool.addedCount();
            SettingsKit.row(content, line("people"), "Spotify accounts", added == 0 ? "" : added == 1 ? Lang.t("1 extra") : added + " " + Lang.t("extra"),
                    () -> com.music.spotui.accounts.SpotifyAccountsActivity.open(context));
            SettingsKit.row(content, line("spark"), "Spotify Catchup", com.music.spotui.playcount.SpotifyCatchup.summary(), this::openCatchup);
            SettingsKit.row(content, line("sync"), "Spotify Sync", ConnectSettingsUi.summary(context), this::sync);
            SettingsKit.header(content, "Services");
            SoundSettings.navRow(context, content, SoundIcons.WAVE, ScrobbleSettings.TITLE, ScrobbleSettings.summary(context), () -> ScrobbleSettings.page(context, host, "Account"));
            SoundSettings.navRow(context, content, SoundIcons.BELL, NewReleaseSettings.TITLE, NewReleaseSettings.summary(context), () -> NewReleaseSettings.page(context, host, "Account"));
            SoundSettings.navRow(context, content, SoundIcons.SPARK, TuneUi.REPLAY, "", () -> TuneUi.replay(context, host, "Account", this::openReplay));
            SettingsKit.group(content);
            SettingsKit.action(content, null, "Log out", SettingsKit.DANGER, () -> Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Log out of Spotify?"), "Your saved downloads stay on this device."), "Cancel", null), "Log out", (dialog, which) -> { dialog.dismiss(); dismiss(); logout.run(); }).show());
        });
    }

    private void sync() {
        host.open("Spotify Sync", "Account", () -> ConnectSettingsUi.append(context, content));
    }

    private void playback() {
        host.open("Playback", "Settings", () -> {
            // Each quality page also holds the source order of the chosen quality.
            SettingsKit.header(content, "Quality");
            SoundSettings.navRow(context, content, SoundIcons.WIFI, "Wi-Fi quality", qualitySummary("wifi_quality"), () -> qualityChoices("wifi_quality", WIFI_QUALITY));
            SoundSettings.navRow(context, content, SoundIcons.CELL, "Mobile data quality", qualitySummary("cell_quality"), () -> qualityChoices("cell_quality", CELL_QUALITY));
            SoundSettings.navRow(context, content, SoundIcons.DOWNLOAD, "Download quality", qualitySummary("download_quality"), () -> qualityChoices("download_quality", DOWNLOAD_QUALITY));
            SoundSettings.navRow(context, content, SoundIcons.CELL, DATA_PAGE, dataSummary(), () -> dataMode("Playback"));
            // The two Spotify playback switches ("Stream from Spotify", "Spotify before other sources").
            ProtectedSettings.append(context, content);
            SettingsKit.header(content, "Between songs");
            SoundSettings.playback(context, content, host);
            SoundSettings.navRow(context, content, SoundIcons.BLOCK, TuneUi.RULES, TuneUi.rulesSummary(context), () -> TuneUi.rules(context, host, "Playback"));
            SettingsKit.group(content);
            SharedPreferences prefs = context.getSharedPreferences("settings_prefs", 0);
            toggle(prefs, "preload_enabled", "Preload upcoming songs", "Prepare the next song in the background", true);
            // Off by default: when a list ends with Repeat list off, playback stops with the first
            // song selected. When on, recommended songs are added and play on (see ListEnd).
            SettingsKit.switchRow(content, null, "Autoplay similar songs", "When your music ends",
                    com.music.spotui.play.ListEnd.autoplay(context),
                    (button, checked) -> com.music.spotui.play.ListEnd.setAutoplay(context, checked));
            SettingsKit.switchRow(content, null, "Skip unavailable tracks", "",
                    prefs.getBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, true), (button, checked) -> {
                        prefs.edit().putBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, checked).apply();
                        PlaybackTransitionGuard.refresh(context);
                    });
            // Off by default. When on, Spotishit plays without asking other apps to pause and does not
            // pause or lower its volume for them; the change applies to the playing song at once.
            SettingsKit.switchRow(content, null, "Play alongside other audio", "Don't pause for other apps",
                    com.music.spotui.audio.PlayAlongside.enabled(context),
                    (button, checked) -> com.music.spotui.audio.PlayAlongside.set(context, checked));
            // On by default. While Android reports that the phone is hot, caching ahead pauses and
            // moving backgrounds stay still; the playing song is not affected.
            SettingsKit.switchRow(content, null, "Cool down when the phone is hot", "Pause caching ahead while hot",
                    com.music.spotui.cache.ThermalGuard.enabled(context), (button, checked) -> {
                        prefs.edit().putBoolean(com.music.spotui.cache.ThermalGuard.KEY, checked).apply();
                        com.music.spotui.cache.ThermalGuard.invalidate();
                    });
        });
    }
    /**
     * Battery: the three battery modes ({@link com.music.spotui.power.PowerMode}). A change applies
     * at once; a change into or out of Extreme recreates the activity so every screen picks up
     * the black theme.
     */
    void battery() {
        host.open("Battery", "Settings", () -> {
            int current = com.music.spotui.power.PowerMode.mode(context);
            int[] icons = {SoundIcons.SPARK, SoundIcons.SNAIL, SoundIcons.MOON};
            SoundSettings.group(context, content, "Battery mode");
            for (int i = 0; i < com.music.spotui.power.PowerMode.NAMES.length; i++) {
                final int pick = i;
                SoundSettings.radioRow(context, content, icons[i], com.music.spotui.power.PowerMode.NAMES[i],
                        com.music.spotui.power.PowerMode.DETAILS[i], current == i, true, () -> {
                            int before = com.music.spotui.power.PowerMode.mode(context);
                            if (before == pick && com.music.spotui.power.PowerMode.chosen(context)) return;
                            com.music.spotui.power.PowerMode.set(context, pick);
                            if (context instanceof Activity) {
                                Activity activity = (Activity) context;
                                com.music.spotui.power.PowerMode.applyWindow(activity);
                                if ((before == com.music.spotui.power.PowerMode.EXTREME) != (pick == com.music.spotui.power.PowerMode.EXTREME)) {
                                    content.post(activity::recreate);
                                    return;
                                }
                            }
                            content.post(this::battery);
                        });
            }
            SoundSettings.group(context, content, "Automatically");
            SoundSettings.switchRow(context, content, SoundIcons.SNAIL, "Follow Android's battery saver",
                    "Still visuals when the phone saves battery", com.music.spotui.power.PowerMode.followsSystem(context),
                    (b, on) -> com.music.spotui.power.PowerMode.setFollowsSystem(context, on));
            SoundSettings.switchRow(context, content, SoundIcons.MOON, "Let the screen sleep",
                    "Lyrics release the screen after 30 min idle", com.music.spotui.power.PowerMode.idleScreenSleeps(context),
                    (b, on) -> com.music.spotui.power.PowerMode.setIdleScreenSleeps(context, on));
            SoundSettings.hint(context, content, "While charging, lyrics keep the screen on as you chose.");
            boolean defaultSaver = !com.music.spotui.power.PowerMode.chosen(context)
                    && com.music.spotui.power.PowerMode.defaultMode(context) == com.music.spotui.power.PowerMode.SAVER;
            SoundSettings.hint(context, content, !defaultSaver
                    ? "Sound quality is the same in every mode."
                    : "Battery saver is on because this phone has little memory. Sound quality is the same in every mode.");
        });
    }

    private static final String[] QUALITY_VALUES = {"128", "320", "lossless"};
    private static final String[] QUALITY_NAMES = {"Data saver", "High", "Lossless"};
    private static final String[] QUALITY_DETAILS = {"", "320 kbps", "FLAC"};

    /** Whether [key] is the Download quality setting rather than a streaming one. */
    private static boolean isDownloadKey(String key) { return "download_quality".equals(key); }

    /**
     * The stored setting behind [key]: `stream_quality_wifi`, `stream_quality_cellular` or
     * `download_quality` in `settings_prefs`. Streaming defaults to High and downloads to Lossless
     * until the listener picks another value (see `SettingsPref`).
     */
    private String storedQuality(String key) {
        String preference = isDownloadKey(key) ? "download_quality"
                : key.equals("wifi_quality") ? "stream_quality_wifi" : "stream_quality_cellular";
        return context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
                .getString(preference, isDownloadKey(key) ? "LOSSLESS" : "HIGH");
    }

    private String qualityName(String key) {
        int index = java.util.Arrays.asList(QUALITY_VALUES).indexOf(qualityValue(key));
        return QUALITY_NAMES[index < 0 ? 1 : index];
    }

    /** The value of a Quality row: the quality and the source asked first at it. */
    private String qualitySummary(String key) {
        String name = qualityName(key);
        try {
            String first = QualityOrder.first(context, isDownloadKey(key), QualityOrder.tierFor(storedQuality(key)));
            if (first != null) return Lang.t(name) + " · " + Lang.t("{} first").replace("{}", first);
        } catch (Throwable ignored) { }
        return name;
    }

    private String qualityValue(String key) {
        String played = storedQuality(key);
        if ("LOSSLESS".equals(played)) return "lossless";
        if ("NORMAL".equals(played) || "LOW".equals(played)) return "128";
        return "320";
    }

    /** Saves [value] ("128", "320" or "lossless") for the setting behind [key]. */
    private void saveQuality(String key, String value) {
        String preference = isDownloadKey(key) ? "download_quality"
                : key.equals("wifi_quality") ? "stream_quality_wifi" : "stream_quality_cellular";
        // Data saver keeps its stored value for streaming ("NORMAL"); for downloads it asks for the
        // smallest files ("LOW", the Data saver tier).
        String stored = "lossless".equals(value) ? "LOSSLESS" : !"128".equals(value) ? "HIGH" : isDownloadKey(key) ? "LOW" : "NORMAL";
        context.getSharedPreferences("settings_prefs", 0).edit().putString(preference, stored).apply();
    }

    /**
     * A quality page: the three qualities, then the order of sources asked at the chosen quality
     * ({@link SourceOrganizer}), then one switch: Follow my order exactly on the Wi-Fi and Mobile
     * data pages, Find the best quality on the Download page at Lossless.
     */
    static final String DATA_PAGE = "Data use";

    /** The Data use row's value: the mode, and "Starts offline" when that is on. */
    private String dataSummary() {
        String mode = Lang.t(com.music.spotui.net.DataMode.name(com.music.spotui.net.DataMode.mode()));
        return com.music.spotui.net.DataMode.startOffline(context) ? mode + " · " + Lang.t("Starts offline") : mode;
    }

    /**
     * Data use: Online, Data saver or Offline, and Start offline. The same choices are on the
     * Data saver row of the profile panel and the data tag beside the Home profile picture
     * ({@link com.music.spotui.net.DataModeTag}).
     */
    private void dataMode(String parent) {
        host.open(DATA_PAGE, parent, () -> {
            int mode = com.music.spotui.net.DataMode.mode();
            String[] names = {"Online", "Data saver", "Offline"};
            String[] details = {"Everything as usual", "Light on mobile data", "No internet, downloads play"};
            int[] values = {com.music.spotui.net.DataMode.NORMAL, com.music.spotui.net.DataMode.SAVER, com.music.spotui.net.DataMode.OFFLINE};
            for (int i = 0; i < values.length; i++) {
                final int value = values[i];
                SettingsKit.choice(content, null, names[i], details[i], value == mode, true, () -> {
                    com.music.spotui.net.DataMode.set(context, value);
                    motion = 0;
                    dataMode(parent);
                });
            }
            SettingsKit.switchRow(SettingsKit.group(content), null, "Start offline",
                    "Every time the app opens",
                    com.music.spotui.net.DataMode.startOffline(context),
                    (button, checked) -> com.music.spotui.net.DataMode.setStartOffline(context, checked));
            SoundSettings.hint(context, content, "Data saver changes nothing on Wi-Fi.");
        });
    }

    private void qualityChoices(String key, String heading) {
        host.open(heading, "Playback", () -> {
            boolean downloads = isDownloadKey(key);
            String selected = qualityValue(key);
            Runnable rebuild = () -> { motion = 0; qualityChoices(key, heading); };
            for (int i = 0; i < QUALITY_VALUES.length; i++) {
                final String value = QUALITY_VALUES[i];
                SettingsKit.choice(content, null, QUALITY_NAMES[i], QUALITY_DETAILS[i], value.equals(selected), true, () -> {
                    if (!downloads && "lossless".equals(value) && !ProviderBridge.current().available(value, context)) {
                        // No installed extension returns lossless audio, so Lossless would change
                        // nothing. The store opens on its Lossless filter instead, and once a
                        // lossless source is installed it offers to switch this setting.
                        com.music.spotui.extensions.LosslessPrompt.remember(context, key);
                        navigateOut("extensions?filter=lossless",
                                () -> PluginsActivity.open(context, PluginsActivity.ROUTE_LOSSLESS));
                        return;
                    }
                    boolean turnsOnLossless = !downloads && "lossless".equals(value) && !"lossless".equals(selected);
                    Runnable apply = () -> {
                        saveQuality(key, value);
                        rebuild.run();
                        // Lossless sources that still need an account or an API key are named
                        // right away, so the listener knows why they do not play yet.
                        if (turnsOnLossless) com.music.spotui.ui.extensions.LosslessSetupNotice.afterLosslessOn(context);
                    };
                    if (!downloads && "lossless".equals(value) && !"lossless".equals(selected)) {
                        // Lossless streams start later than High, so the listener confirms it.
                        com.music.spotui.ui.extensions.BitNotice.losslessStreaming(context,
                                key.equals("wifi_quality"), qualityName(key), apply);
                        return;
                    }
                    apply.run();
                });
            }
            String tier = QualityOrder.tierFor(storedQuality(key));
            SourceOrganizer.append(context, content, downloads, tier, downloads ? null : key, rebuild);
            if (!downloads) {
                boolean losslessOrder = QualityOrder.losslessTier(tier);
                SettingsKit.switchRow(SettingsKit.group(content), null, "Follow my order exactly", "",
                        com.music.spotui.extensions.SourceRules.strict(context),
                        (button, checked) -> {
                            com.music.spotui.extensions.SourceRules.setStrict(context, checked);
                            // At Lossless the sources are slower and refuse more often, so asking
                            // them one at a time delays songs; the listener is told once, briefly.
                            if (checked && losslessOrder) {
                                com.music.spotui.update.AppNotice.show(context,
                                        Lang.t("Not recommended with Lossless: songs may start slower."),
                                        com.music.spotui.update.AppNoticeKind.WARNING);
                            }
                        });
            } else if (QualityOrder.losslessTier(tier)) {
                if (!com.music.spotui.extensions.LosslessSources.INSTANCE.anyActive(com.music.spotui.extensions.LosslessSources.Use.DOWNLOAD)) {
                    SoundSettings.navRow(context, SettingsKit.group(content), SoundIcons.STAR, "Get a lossless source", "",
                            () -> navigateOut("extensions?filter=lossless", () -> PluginsActivity.open(context, PluginsActivity.ROUTE_LOSSLESS)));
                } else {
                    // Every lossless source is asked for each download and the best file is kept.
                    SettingsKit.switchRow(SettingsKit.group(content), SoundSettings.glyph(context, SoundIcons.STAR), "Find the best quality", "",
                            com.music.spotui.extensions.SourceRules.bestQuality(context),
                            (button, checked) -> com.music.spotui.extensions.SourceRules.setBestQuality(context, checked));
                }
            }
        });
    }
    /**
     * Leaves Settings for the app screen [route]. Without a navigation controller, or when it
     * refuses the route, [fallback] runs instead when there is one.
     */
    private void navigateOut(String route, Runnable fallback) {
        if (nav != null) {
            dismiss();
            try { PlaybackReflect.call(nav, "navigate", route); return; } catch (Exception ignored) { }
        }
        if (fallback != null) fallback.run();
    }
    /** Leaves Settings for the Spotify Catchup page. */
    private void openCatchup() {
        navigateOut(com.music.spotui.ui.navigation.Routes.Catchup.INSTANCE.getRoute(), null);
    }
    /** Leaves Settings for the Replay page. */
    private void openReplay() {
        navigateOut(com.music.spotui.ui.navigation.Routes.Replay.INSTANCE.getRoute(), null);
    }
    private void toggle(SharedPreferences prefs, String key, String heading, String detail, boolean fallback) {
        SettingsKit.switchRow(content, null, heading, detail, prefs.getBoolean(key, fallback), (button, checked) -> prefs.edit().putBoolean(key, checked).apply());
    }
    private void storage() {
        host.open("Data and storage", "Settings", this::buildStorage);
    }
    /**
     * Data and storage: the playback cache (a meter, the limit and its switches), then downloads,
     * then the settings backup and Replay.
     */
    private void buildStorage() {
        CacheSettingsUi.append(context, content, host);
        SettingsKit.header(content, "Downloads");
        SoundSettings.navRow(context, content, SoundIcons.DOWNLOAD, KeptDownloadsSettings.TITLE, KeptDownloadsSettings.summary(context),
                () -> KeptDownloadsSettings.page(context, host, "Data and storage"));
        SoundSettings.navRow(context, content, SoundIcons.LIBRARY, MusicFolder.TITLE, MusicFolder.folder(context), () -> MusicFolder.page(context, host, "Data and storage"));
        toggle(context.getSharedPreferences("settings_prefs", 0), "auto_download_after_play_enabled", "Auto-download after play", "Save songs after they play", false);
        // Off by default. Gives each download source longer to accept and to send a file before the
        // next one is asked, for sources (often lossless ones) that start slowly.
        SettingsKit.switchRow(content, null, "Wait for slow extensions", "Longer waits before the next source",
                com.music.spotui.downloads.DownloadPatience.enabled(context),
                (button, checked) -> com.music.spotui.downloads.DownloadPatience.set(context, checked));
        SettingsKit.header(content, "Your data");
        SoundSettings.navRow(context, content, SoundIcons.BACKUP, TuneUi.BACKUP, "", () -> TuneUi.backup(context, host, "Data and storage"));
    }

    private void about() {
        page("About");
        String version = versionName();
        if (!version.isEmpty()) SettingsKit.row(content, null, "Version", version, false, () -> { });
        SettingsKit.row(content, null, "Website", "obeliskbots.us", () -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://obeliskbots.us/"))));
        SettingsKit.row(content, null, "GitHub", "obeliskbots", () -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/obeliskbots"))));
        SettingsKit.row(content, null, "Discord", "Join the community", () -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GithubNudge.DISCORD_URL))));
        SettingsKit.group(content);
        SettingsKit.row(content, null, "Share log", "", () -> com.music.spotui.diag.DiagnosticLog.share(context));
        SettingsKit.footer(content, "Made by O.B.L.");
    }

    /**
     * The search field under the home title: a rounded field with a magnifier, the text and a clear
     * button that shows while there is text.
     */
    private LinearLayout searchBar() {
        LinearLayout bar = new LinearLayout(context); bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(SettingsKit.round(context, SettingsKit.GROUP, 12));
        ImageView glass = new ImageView(context); glass.setScaleType(ImageView.ScaleType.CENTER);
        glass.setImageDrawable(new SettingsGlyphs("search", SettingsKit.MUTED, dp(18)));
        glass.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams glassSize = new LinearLayout.LayoutParams(dp(20), dp(20)); glassSize.leftMargin = dp(10);
        bar.addView(glass, glassSize);
        field = new android.widget.EditText(context);
        field.setBackground(null); field.setSingleLine(true); field.setIncludeFontPadding(false);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_FILTER);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setTextSize(16); field.setTypeface(PlaybackSettingsUi.font(context, 0));
        field.setTextColor(SettingsKit.TEXT); field.setHintTextColor(SettingsKit.MUTED);
        field.setHighlightColor(0x55ffffff);
        android.graphics.drawable.GradientDrawable caret = new android.graphics.drawable.GradientDrawable();
        caret.setColor(SettingsKit.ACCENT); caret.setSize(dp(2), dp(20));
        field.setTextCursorDrawable(caret);
        field.setPadding(dp(8), 0, dp(4), 0);
        Lang.setHint(field, "Search settings");
        Lang.describe(field, "Search settings");
        field.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(android.text.Editable s) { queryChanged(); }
        });
        field.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        // The index is built the first time the field is used, not when Settings opens.
        field.setOnFocusChangeListener((view, focused) -> { if (focused) prepareIndex(); });
        bar.addView(field, new LinearLayout.LayoutParams(0, -1, 1));
        clear = new ImageView(context); clear.setScaleType(ImageView.ScaleType.CENTER);
        clear.setImageDrawable(new SettingsGlyphs("close", SettingsKit.MUTED, dp(16)));
        clear.setBackground(SettingsKit.pressRound(context));
        Lang.describe(clear, "Clear search");
        clear.setFocusable(true); clear.setVisibility(View.GONE);
        clear.setOnClickListener(view -> field.setText(""));
        LinearLayout.LayoutParams clearSize = new LinearLayout.LayoutParams(dp(36), dp(36)); clearSize.rightMargin = dp(2);
        bar.addView(clear, clearSize);
        bar.setOnClickListener(view -> showKeyboard());
        return bar;
    }

    /** The text in the search field without surrounding spaces. */
    private String query() { return field == null ? "" : field.getText().toString().trim(); }

    /** Shows the results for the new text, or the normal home when the field is empty. */
    private void queryChanged() {
        String query = query();
        clear.setVisibility(field.getText().length() == 0 ? View.GONE : View.VISIBLE);
        if (!"Settings".equals(current)) return;
        if (query.isEmpty()) { motion = 0; home(); return; }
        showResults(query);
    }

    /** The search index for the current app language, or null while it has not been built. */
    private static SettingsSearch.Index readyIndex() {
        SettingsSearch.Index index = searchIndex;
        return index != null && Lang.tag().equals(searchIndexTag) ? index : null;
    }

    /**
     * Builds the search index on a background thread, translating every title and page name once.
     * When it is ready, the results for the text typed so far are shown.
     */
    private void prepareIndex() {
        if (indexing || readyIndex() != null) return;
        indexing = true;
        String tag = Lang.tag();
        Thread worker = new Thread(() -> {
            SettingsSearch.Index built = null;
            try {
                built = new SettingsSearch.Index(SettingsIndex.entries(), Lang::view);
            } catch (Throwable error) {
                android.util.Log.w("SettingsSearch", "Settings search index failed", error);
            }
            SettingsSearch.Index done = built;
            root.post(() -> {
                indexing = false;
                if (done == null) return;
                searchIndex = done; searchIndexTag = tag;
                String query = query();
                if (!query.isEmpty() && "Settings".equals(current)) showResults(query);
            });
        }, "settings-search-index");
        worker.setDaemon(true);
        worker.start();
    }

    /** Replaces the home rows with the results for [query], or a short note when nothing matches. */
    private void showResults(String query) {
        SettingsSearch.Index index = readyIndex();
        if (index == null) { prepareIndex(); return; }
        content.removeAllViews();
        SettingsSearch.Results results = index.search(query, RESULT_LIMIT);
        if (results.hits.isEmpty()) {
            emptyResults(query);
        } else {
            for (SettingsSearch.Hit hit : results.hits) resultRow(hit);
            if (results.total > results.hits.size()) SettingsKit.footer(content, "Keep typing to narrow the list.");
        }
        scroll.scrollTo(0, 0);
    }

    /**
     * One search result: the icon of the section it belongs to, the name with the typed words in
     * the accent colour, and the pages that lead to it.
     */
    private void resultRow(SettingsSearch.Hit hit) {
        String section = hit.entry.root();
        LinearLayout row = SettingsKit.frame(context, sectionMark(section));
        LinearLayout labels = new LinearLayout(context); labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = SettingsKit.text(context, "", 16, 0, SettingsKit.TEXT);
        android.text.SpannableString marked = new android.text.SpannableString(hit.title);
        for (int i = 0; i + 1 < hit.ranges.length; i += 2) {
            int start = Math.max(0, hit.ranges[i]), end = Math.min(hit.title.length(), hit.ranges[i + 1]);
            if (start < end) marked.setSpan(new android.text.style.ForegroundColorSpan(SettingsKit.ACCENT), start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        name.setText(marked);
        labels.addView(name);
        String where = hit.path.isEmpty() ? Lang.t("Settings") : hit.path;
        TextView path = SettingsKit.text(context, "", 13, 0, SettingsKit.MUTED);
        path.setText(where); path.setSingleLine(true); path.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.topMargin = dp(3);
        labels.addView(path, gap);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams chevron = new LinearLayout.LayoutParams(dp(18), dp(22)); chevron.setMarginStart(dp(4));
        row.addView(SettingsKit.chevron(context), chevron);
        SettingsKit.tappable(row, hit.title, () -> openResult(hit.entry));
        row.setContentDescription(hit.title + ", " + where);
        SettingsKit.slot(content).add(row, true);
    }

    /** The note shown when no setting matches [query], with a few words to try instead. */
    private void emptyResults(String query) {
        TextView heading = SettingsKit.text(context, "No settings found", 17, 1, SettingsKit.TEXT);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(dp(24), dp(36), dp(24), dp(6));
        content.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        TextView line = SettingsKit.text(context, "", 13, 0, SettingsKit.MUTED);
        line.setText(Lang.t("Nothing matches") + " “" + query + "”.");
        line.setGravity(Gravity.CENTER);
        line.setPadding(dp(24), 0, dp(24), dp(8));
        content.addView(line, new LinearLayout.LayoutParams(-1, -2));
        String[] words = SettingsIndex.SUGGESTIONS;
        LinearLayout chips = SoundSettings.chips(context, content, words, -1, pick -> {
            String word = Lang.t(words[pick]);
            field.setText(word); field.setSelection(word.length());
        }, null);
        if (chips.getParent() instanceof android.widget.HorizontalScrollView) ((android.widget.HorizontalScrollView) chips.getParent()).setFillViewport(true);
        chips.setGravity(Gravity.CENTER);
    }

    /** The icon of the Settings section [name]. */
    private Drawable sectionMark(String name) {
        switch (name) {
            case "Appearance": return line("palette");
            case "Sound": return line("sound");
            case "Now Playing": return line("cards");
            case "Playback": return line("playback");
            case "Controls": return line("controls");
            case "Data and storage": return line("storage");
            case "Account": return line("account");
            case "Language": return line("language");
            case "Extensions": return line("extensions");
            case "Spotishit TV": return line("tv");
            default: return line("about");
        }
    }

    /**
     * Opens the page that holds [entry]. When that is a Settings page, Back from it returns to the
     * results and the matching row is pointed out; studios and other screens open over Settings.
     */
    private void openResult(SettingsSearch.Entry entry) {
        hideKeyboard();
        try {
            open(entry.target);
        } catch (RuntimeException error) {
            android.util.Log.w("SettingsSearch", "Could not open " + entry.target, error);
            return;
        }
        if ("Settings".equals(current)) return;
        searchReturn = current;
        if (entry.row != null) point(entry.row);
    }

    /** Opens the page for the search target [target], the same way the Settings rows open it. */
    private void open(String target) {
        switch (target) {
            case SettingsIndex.APPEARANCE: appearance(); break;
            case SettingsIndex.SOUND: SoundSettings.sound(context, host, "Settings"); break;
            case SettingsIndex.PLAYBACK: playback(); break;
            case SettingsIndex.CONTROLS: controls(); break;
            case SettingsIndex.STORAGE: storage(); break;
            case SettingsIndex.BATTERY: battery(); break;
            case SettingsIndex.ACCOUNT: accounts(); break;
            case SettingsIndex.ABOUT: about(); break;
            case SettingsIndex.LANGUAGE: Lang.settings(context, host, "Settings"); break;
            case SettingsIndex.EXTENSIONS:
                navigateOut(com.music.spotui.ui.navigation.Routes.Extensions.INSTANCE.getRoute(), () -> PluginsActivity.open(context, PluginsActivity.ROUTE_INSTALLED));
                break;
            case SettingsIndex.TV: navigateOut(com.music.spotui.ui.navigation.Routes.TvCompanion.INSTANCE.getRoute(), null); break;
            case SettingsIndex.VIBES: com.music.spotui.vibes.VibeStudioActivity.open(context); break;
            case SettingsIndex.STYLE: com.music.spotui.vibes.VibeStudioActivity.open(context, "style"); break;
            case SettingsIndex.COLOURS: com.music.spotui.vibes.VibeStudioActivity.open(context, "colours"); break;
            case SettingsIndex.GLOW: com.music.spotui.vibes.VibeStudioActivity.open(context, "glow"); break;
            case SettingsIndex.SEEK_BAR: com.music.spotui.vibes.VibeStudioActivity.open(context, "seek-bar"); break;
            case SettingsIndex.APP_ICON: AppIcons.page(context, host); break;
            case SettingsIndex.WIDGETS: WidgetsPage.page(context, host); break;
            case SettingsIndex.LOCK_SCREEN: LockScreenPage.page(context, host); break;
            case SettingsIndex.HOME_LAYOUT: HomeLayout.page(context, host, "Appearance"); break;
            case SettingsIndex.NOW_LAYOUT: TuneUi.now(context, host, "Appearance"); break;
            case SettingsIndex.EQUALIZER: SoundSettings.equalizer(context, host); break;
            case SettingsIndex.EQ_DEVICES: SoundSettings.devices(context, host); break;
            case SettingsIndex.LEVELLING: SoundSettings.levelling(context, host); break;
            case SettingsIndex.SPEED: SoundSettings.speed(context, host); break;
            case SettingsIndex.BALANCE: SoundSettings.balance(context, host); break;
            case SettingsIndex.EFFECTS: TuneUi.effects(context, host, SoundSettings.SOUND); break;
            case SettingsIndex.TRANSITIONS: SoundSettings.transitions(context, host, SoundSettings.SOUND); break;
            case SettingsIndex.QUALITY: playback(); break;
            case SettingsIndex.DATA_USE: dataMode("Settings"); break;
            case SettingsIndex.SOURCES: case SettingsIndex.ORDER:
                if (Tune.wifi(context)) qualityChoices("wifi_quality", WIFI_QUALITY); else qualityChoices("cell_quality", CELL_QUALITY);
                break;
            case SettingsIndex.DOWNLOAD_QUALITY: qualityChoices("download_quality", DOWNLOAD_QUALITY); break;
            case SettingsIndex.RULES: TuneUi.rules(context, host, "Playback"); break;
            case SettingsIndex.PODCASTS: PodcastSettings.page(context, host, "Settings"); break;
            case SettingsIndex.NEVER: TuneUi.never(context, host); break;
            case SettingsIndex.GESTURES: TuneUi.gestures(context, host, "Controls"); break;
            case SettingsIndex.NAVIGATION: TuneUi.navigation(context, host, "Controls"); break;
            case SettingsIndex.BACKUP: TuneUi.backup(context, host, "Data and storage"); break;
            case SettingsIndex.REPLAY: TuneUi.replay(context, host, "Account", this::openReplay); break;
            case SettingsIndex.MUSIC_FOLDER: MusicFolder.page(context, host, "Data and storage"); break;
            case SettingsIndex.SCROBBLING: ScrobbleSettings.page(context, host, "Account"); break;
            case SettingsIndex.NEW_RELEASES: NewReleaseSettings.page(context, host, "Account"); break;
            case SettingsIndex.KEPT_DOWNLOADS: KeptDownloadsSettings.page(context, host, "Data and storage"); break;
            case SettingsIndex.ACCOUNTS: com.music.spotui.accounts.SpotifyAccountsActivity.open(context); break;
            case SettingsIndex.SYNC: sync(); break;
            case SettingsIndex.CATCHUP: openCatchup(); break;
            default: android.util.Log.w("SettingsSearch", "No page for search target " + target); break;
        }
    }

    /**
     * Once the opened page is laid out, scrolls the row headed [heading] into view and pulses a
     * highlight over it. Nothing happens when the page does not show that row at the moment.
     */
    private void point(String heading) {
        java.util.Set<String> names = new java.util.HashSet<>(java.util.Arrays.asList(heading, Lang.view(heading), Lang.t(heading)));
        String shownPage = current;
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (!shownPage.equals(current)) return true;
                TextView label = findText(content, names);
                if (label == null) return true;
                View row = rowOf(label);
                int top = offsetIn(row, content) + content.getTop();
                int y = Math.max(0, top - Math.max(0, (scroll.getHeight() - row.getHeight()) / 3));
                if (SettingsKit.animations()) scroll.smoothScrollTo(0, y); else scroll.scrollTo(0, y);
                flash(row);
                return true;
            }
        });
    }

    /** The first visible text view under [view] whose text is one of [names]. */
    private static TextView findText(View view, java.util.Set<String> names) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView && !(view instanceof android.widget.EditText)) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && names.contains(text.toString().trim())) return (TextView) view;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), names);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * The row that holds [label]: the nearest tappable view above it, or the block that sits
     * directly in the page or its group when there is none (a slider or a section header).
     */
    private View rowOf(View label) {
        View view = label;
        while (true) {
            if (view != label && view.isClickable()) return view;
            if (!(view.getParent() instanceof View) || view.getParent() == content || view.getParent() instanceof SettingsKit.Group) return view;
            view = (View) view.getParent();
        }
    }

    /** The distance from the top of [ancestor] to the top of [view]. */
    private static int offsetIn(View view, View ancestor) {
        int y = 0;
        for (View step = view; step != null && step != ancestor; step = step.getParent() instanceof View ? (View) step.getParent() : null) y += step.getTop();
        return y;
    }

    /** Pulses a soft highlight over [row] twice, then removes it. */
    private void flash(View row) {
        android.graphics.drawable.GradientDrawable glow = new android.graphics.drawable.GradientDrawable();
        glow.setColor(0x26ffffff);
        Drawable before = row.getForeground();
        row.setForeground(glow);
        if (!SettingsKit.animations()) {
            row.postDelayed(() -> { if (row.getForeground() == glow) row.setForeground(before); }, 1600);
            return;
        }
        glow.setAlpha(0);
        android.animation.ValueAnimator pulse = android.animation.ValueAnimator.ofInt(0, 255, 60, 255, 0);
        pulse.setDuration(1600); pulse.setStartDelay(280);
        pulse.addUpdateListener(animation -> { glow.setAlpha((Integer) animation.getAnimatedValue()); row.invalidate(); });
        pulse.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) { if (row.getForeground() == glow) row.setForeground(before); }
        });
        pulse.start();
    }

    private void hideKeyboard() {
        if (field == null) return;
        android.view.inputmethod.InputMethodManager input = (android.view.inputmethod.InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (input != null) input.hideSoftInputFromWindow(field.getWindowToken(), 0);
        field.clearFocus();
    }

    private void showKeyboard() {
        field.requestFocus();
        android.view.inputmethod.InputMethodManager input = (android.view.inputmethod.InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (input != null) input.showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }
}
