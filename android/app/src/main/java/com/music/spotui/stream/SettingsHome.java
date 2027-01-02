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
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.SavedStateHandle;
import androidx.navigation.NavController;
import com.music.spotui.accounts.SpotifyAccountsActivity;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.data.preferences.SettingsPrefKt;
import com.music.spotui.desk.DeskLink;
import com.music.spotui.desk.DeskStore;
import com.music.spotui.modes.AppModes;
import com.music.spotui.net.DataMode;
import com.music.spotui.play.PrivateSession;
import com.music.spotui.power.PowerMode;
import com.music.spotui.qs.PlaybackTile;
import com.music.spotui.ui.AppWindow;
import com.music.spotui.ui.components.Haptics;
import com.music.spotui.ui.navigation.Routes;
import com.music.spotui.ui.plugins.PluginsActivity;
import com.music.spotui.ui.screens.LibrarySortOrder;
import com.music.spotui.ui.window.PageScrollView;
import com.music.spotui.ui.window.WindowLayout;
import com.music.spotui.vibes.Customize;
import com.music.spotui.vibes.Vibes;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/**
 * The Settings screen. Every page has a large title, then short rows in rounded groups on a true
 * black background ({@link SettingsKit}); a row shows its current value on the right and opens a
 * page, a studio or a choice. The home lists Appearance, Sound, Playback, Controls and Data and
 * storage, then Language and About. The account page, Extensions and Spotishit TV are reached from
 * the profile sidebar; without the Spotify screens the first two are rows here. Each page remembers
 * how far it was scrolled, so Back returns to the same place in the list, and every page change uses
 * the same short slide.
 *
 * <p>The home has a search field under its title. Typing replaces the rows with matching pages and
 * settings ({@link SettingsResults}); a result opens its page and briefly highlights the row
 * ({@link RowPointer}). Back from that page returns to the results, and Back or clearing the field
 * returns to the normal home.
 *
 * <p>This class keeps the open page, the way back and the rows of the short pages. The longer pages
 * are classes of their own, such as {@link PlaybackPage}; {@link SettingsWindow} is the window.
 */
public final class SettingsHome {
    /** Name of the first page, which lists the others and holds the search field. */
    static final String HOME = "Settings";

    static final String PREFERENCES = "settings_prefs";

    private static final String LIBRARY_ORDER = "Library order";

    /** Pages whose rows show the state of a studio window; they are rebuilt when it closes. */
    private static final Set<String> STUDIO_PAGES =
            new HashSet<>(Arrays.asList(HOME, "Appearance", "Battery", "Controls"));

    /**
     * Scroll position of each page, kept for the process so a reopened Settings home returns to its
     * place.
     */
    private static final HashMap<String, Integer> SCROLLS = new HashMap<>();

    /**
     * A page to show instead of the home the next time Settings opens, set by the profile sidebar.
     */
    private static volatile String startPage;

    /** The whole page; tests read its rows. */
    final LinearLayout root;

    final Context context;
    private final Runnable logout;
    private final NavController nav;

    /**
     * Keeps the open page while Settings is left for another screen of the app, so Back returns to
     * it.
     */
    private final SavedStateHandle place;

    private final TextView title;
    private final View hairline;
    private final ScrollView scroll;
    private final LinearLayout page;
    private final TextView bigTitle;
    private final View toolbar;

    /** Whether the keyboard leaves the page so little room that the toolbar makes way. */
    private boolean crowded;
    private final SettingsKit.SearchField searchBar;
    private final EditText field;
    final LinearLayout content;

    /** The parent of each page that was opened, and what builds its rows. */
    private final HashMap<String, String> parents = new HashMap<>();

    private final HashMap<String, Runnable> builders = new HashMap<>();

    final SoundSettings.Host host = new SoundSettings.Host() {
        public void open(String name, String parent, Runnable build) {
            parents.put(name, parent);
            builders.put(name, build);
            page(name);
            build.run();
        }

        public LinearLayout content() {
            return content;
        }
    };

    private final SettingsWindow window;
    private final SettingsResults results;
    private final QualityPages quality;
    private final PlaybackPage playback;
    private final BatteryPage battery;
    private final StoragePage storage;
    private final AccountPage account;

    private String current = HOME;

    /** The page Settings was opened at when it was not the home; Back from it leaves Settings. */
    private String entry;

    /**
     * Direction of the next page change: 1 when a page is opened, -1 when Back returns to its
     * parent, 0 when a page is rebuilt in place.
     */
    private int motion = 1;

    /** How long a page that is opened at a place waits for rows that are added a moment later. */
    private static final long LATE_ROWS_MS = 1500L;

    /** How far down the page is to be shown, while its rows do not reach that far yet; else 0. */
    private int wanted;

    /** When [wanted] is given up (uptime); 0 until the page is drawn for the first time. */
    private long wantedUntil;

    /** Whether another window had the focus since the page on screen was built. */
    private boolean lostFocus;

    /** The page opened from a search result; Back from it returns to the results. */
    private String searchReturn;

    SettingsHome(Context context, Runnable logout, NavController nav, SavedStateHandle place) {
        this.context = context;
        this.logout = logout;
        this.nav = nav;
        this.place = place;
        title = toolbarTitle();
        toolbar = toolbar();
        hairline = new View(context);
        bigTitle = SettingsKit.pageTitle(context, HOME);
        searchBar = new SettingsKit.SearchField(context, "Search settings", this::queryChanged);
        field = searchBar.field;
        content = column();
        page = column();
        scroll = new PageScrollView(context);
        root = column();
        window = new SettingsWindow(context, root, title, this::back, this::keepPlace, this::settled);
        results = new SettingsResults(this, field);
        quality = new QualityPages(this);
        playback = new PlaybackPage(this, quality);
        battery = new BatteryPage(this);
        storage = new StoragePage(this);
        account = new AccountPage(this);
        buildRoot();
        String typed = place.get("query");
        if (typed != null) field.setText(typed);
        openFirstPage();
        rebuildAfterStudio();
    }

    /**
     * Makes the next Settings screen open straight at [page] ("Account", "About", "Appearance",
     * "Widgets", "Speed and pitch", "Sound effects", "Podcasts" or one of the three quality pages).
     * Back from that page leaves Settings instead of showing the home.
     */
    public static void startAt(String page) {
        startPage = page;
    }

    /**
     * Opens Settings straight at [page] from outside Settings, for example from a Now Playing card.
     * Back from that page closes Settings and returns to the screen that opened it. Returns false
     * when the app's navigation is not available, in which case nothing opens.
     */
    public static boolean openAt(String page) {
        NavController nav = AppWindow.nav();
        if (nav == null) return false;
        startAt(page);
        try {
            nav.navigate(Routes.Settings.INSTANCE.getRoute());
            return true;
        } catch (RuntimeException unavailable) {
            startPage = null;
            return false;
        }
    }

    /**
     * Opens the podcast settings page (speed, headset buttons, captions, comments, episode order,
     * inserted ads and sponsor segments) from the podcast player menu or a show page. Back closes
     * Settings again. Returns false when the app's navigation is not available.
     */
    public static boolean openPodcastSettings() {
        return openAt(PodcastSettings.TITLE);
    }

    // ---- The parts of the page ----

    LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private void buildRoot() {
        root.setBackgroundColor(SettingsKit.BACKGROUND);
        // Android 8 gives a new page's first text field the focus, so the page takes it instead.
        if (Build.VERSION.SDK_INT < 28) root.setFocusableInTouchMode(true);
        // The page ends above the keyboard, so search results stay in view, and scrolls behind the
        // navigation bar.
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            view.setPadding(bars.left, bars.top, bars.right, keyboard);
            scroll.setPadding(0, 0, 0, dp(36) + (keyboard > 0 ? 0 : bars.bottom));
            makeRoom(keyboard > 0);
            return insets;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(52)));
        hairline.setBackgroundColor(SettingsKit.LINE);
        hairline.setAlpha(0f);
        int thin = Math.max(1, context.getResources().getDisplayMetrics().densityDpi / 320);
        root.addView(hairline, new LinearLayout.LayoutParams(-1, thin));
        buildPage();
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            // Moved by the listener or to another row: the place it was opened at no longer counts.
            if (y != Math.min(wanted, furthest())) wanted = 0;
            updateTitle();
        });
        page.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            if (wanted > 0 && b != ob) beforeNextDraw(this::showWanted);
        });
        bigTitle.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> updateTitle());
    }

    /**
     * On a phone that lies on its side the keyboard leaves little of the page. While it is open there, the
     * toolbar and the large title give their room to the search field and its results.
     */
    private void makeRoom(boolean keyboard) {
        android.content.res.Configuration now = context.getResources().getConfiguration();
        crowded = keyboard && new WindowLayout(now.screenWidthDp, now.screenHeightDp).getLowLandscape();
        toolbar.setVisibility(crowded ? View.GONE : View.VISIBLE);
        bigTitle.setVisibility(crowded && homeShown() ? View.GONE : View.VISIBLE);
    }

    /**
     * The toolbar: a round back button and the page name, which shows once the large title has
     * scrolled under it.
     */
    private FrameLayout toolbar() {
        FrameLayout toolbar = new FrameLayout(context);
        ImageView back = new ImageView(context);
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setImageDrawable(new SettingsGlyphs("back", SettingsKit.TEXT, dp(22)));
        back.setBackground(SettingsKit.pressRound(context));
        Lang.describe(back, "Back");
        back.setFocusable(true);
        back.setClickable(true);
        back.setOnClickListener(view -> back());
        FrameLayout.LayoutParams backSize = new FrameLayout.LayoutParams(
                dp(44), dp(44), Gravity.CENTER_VERTICAL | Gravity.START);
        backSize.setMarginStart(dp(6));
        toolbar.addView(back, backSize);
        FrameLayout.LayoutParams titleSize = new FrameLayout.LayoutParams(-1, -1);
        titleSize.setMargins(dp(60), 0, dp(60), 0);
        toolbar.addView(title, titleSize);
        return toolbar;
    }

    private TextView toolbarTitle() {
        TextView name = SettingsKit.text(context, HOME, 17, 1, SettingsKit.TEXT);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setAlpha(0f);
        name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return name;
    }

    /** The part that scrolls: the large title, the search field and the rows. */
    private void buildPage() {
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setPadding(0, 0, 0, dp(36));
        page.addView(bigTitle, new LinearLayout.LayoutParams(-1, -2));
        // The index is built the first time the field is used, not when Settings opens.
        field.setOnFocusChangeListener((view, focused) -> {
            if (focused) results.prepare();
        });
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(-1, dp(40));
        barSize.setMargins(dp(SettingsKit.INSET), 0, dp(SettingsKit.INSET), dp(4));
        page.addView(searchBar, barSize);
        page.addView(content, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(page);
    }

    /**
     * Shows the page asked for with {@link #startAt}, else the page that was open when Settings was
     * left for another screen, else the home.
     */
    private void openFirstPage() {
        String asked = startPage;
        startPage = null;
        String left = place.get("page");
        String parent = place.get("parent");
        String leftEntry = place.get("entry");
        String leftResult = place.get("result");
        if (openPage(asked)) {
            entry = asked;
        } else if (openPage(left) || openPage(parent)) {
            entry = leftEntry;
            // Back from a page that a search found returns to the results.
            searchReturn = leftResult;
            place.set("result", leftResult);
            restoreScroll(current);
        } else {
            home();
            restoreScroll(HOME);
        }
        place.set("entry", entry);
    }

    /**
     * The Customize editor opens over the app; when it closes, the page that opened it is rebuilt in
     * place so its rows show the new choice.
     */
    private void rebuildAfterStudio() {
        root.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (!focused) {
                lostFocus = true;
                return;
            }
            // Back in front (for example after the app was in the background, which shows the
            // activity window again): hide the window underneath once more.
            window.scheduleCover();
            // Only a return of focus counts; the first focus when Settings opens does not.
            if (!lostFocus || !STUDIO_PAGES.contains(current)) return;
            lostFocus = false;
            motion = 0;
            if (HOME.equals(current)) {
                home();
                return;
            }
            Runnable build = builders.get(current);
            if (build != null) {
                page(current);
                build.run();
            }
        });
    }

    /**
     * Opens the page called [name] if it can be opened by its name alone, and tells whether it was.
     * The pages that the search finds are opened the way a result opens them.
     */
    private boolean openPage(String name) {
        if (name == null) return false;
        switch (name) {
            case SoundSettings.SOUND -> SoundSettings.sound(context, host, HOME);
            case "Playback" -> playback.open();
            case "Controls" -> controls();
            case "Data and storage" -> storage.open();
            case "Battery" -> battery.open();
            case LIBRARY_ORDER -> libraryOrders();
            case "Language" -> LanguagePicker.settings(context, host, HOME);
            case "Account" -> account.open();
            case "About" -> about();
            case LogPage.TITLE -> open(SettingsIndex.LOG);
            case "Appearance" -> appearance();
            case WidgetsPage.TITLE -> WidgetsPage.page(context, host);
            case SoundSettings.SPEED -> SpeedPage.open(context, host);
            case TuneUi.EFFECTS -> TuneUi.effects(context, host, SoundSettings.SOUND);
            case PodcastSettings.TITLE -> PodcastSettings.page(context, host, HOME);
            case HomeLayout.PAGE -> HomeLayout.page(context, host, "Appearance");
            case QualityPages.DATA_PAGE -> quality.dataMode(HOME);
            case QualityPages.WIFI_QUALITY -> quality.wifi();
            case QualityPages.CELL_QUALITY -> quality.cell();
            case QualityPages.DOWNLOAD_QUALITY -> quality.download();
            case SavedEqualizerPages.SONG_EQS -> SavedEqualizerPages.songs(context, host);
            case TuneUi.SKIPPED -> TuneUi.skipped(context, host);
            default -> {
                String target = SettingsIndex.pageCalled(name);
                if (target == null) return false;
                open(target);
            }
        }
        return true;
    }

    // ---- The window ----

    /**
     * [place] belongs to this visit of Settings and lasts as long as Settings is on the back stack.
     */
    public static View build(
            Context context, Runnable logout, NavController nav, SavedStateHandle place) {
        SettingsHome settings = new SettingsHome(context, logout, nav, place);
        View anchor = new View(context);
        anchor.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View view) {
                        anchor.post(() -> {
                            if (anchor.isAttachedToWindow()) settings.window.show();
                        });
                    }

                    public void onViewDetachedFromWindow(View view) {
                        settings.window.dismiss();
                    }
                });
        return anchor;
    }

    /**
     * Leaving for another screen (Extensions, Spotishit TV, Customize) keeps the place in the page.
     */
    private void keepPlace() {
        SCROLLS.put(current, scroll.getScrollY());
    }

    /**
     * Whether Settings opens again as it is now. Only the search keeps what is typed, so a page
     * with another text field in use has to stay.
     */
    boolean settled() {
        View focused = root.findFocus();
        return !(focused instanceof EditText) || focused == field;
    }

    // ---- Moving between the pages ----

    int dp(int value) {
        return SettingsKit.dp(context, value);
    }

    private void back() {
        String page = current;
        if (searchReturn != null && page.equals(searchReturn)) {
            // A page opened from a search result goes back to the results.
            motion = -1;
            home();
            restoreScroll(HOME);
            return;
        }
        if (page.equals(HOME) && !query().isEmpty()) {
            // Back with a query clears it and shows the normal home.
            hideKeyboard();
            field.setText("");
            return;
        }
        if (page.equals(HOME) || page.equals(entry)) {
            // Leaving Settings altogether: the next visit starts at the top.
            SCROLLS.clear();
            window.leave();
            // In a car Settings is the first page, so the car's own screen comes back.
            if (nav != null && !nav.popBackStack() && CarDevice.isCar(context)) {
                Activity activity = com.music.spotui.update.AppNoticeKt.findActivity(context);
                if (activity != null) activity.finish();
            }
            return;
        }
        String parent = parents.get(page);
        Runnable build = parent == null ? null : builders.get(parent);
        motion = -1;
        if (build != null) {
            page(parent);
            build.run();
        } else if (!openPage(parent)) {
            // A page that was opened again after a time away has a parent that was not built yet.
            parent = HOME;
            home();
        }
        restoreScroll(parent);
    }

    /** Scrolls back to where [name] was left, once the rebuilt page has been laid out. */
    private void restoreScroll(String name) {
        Integer saved = SCROLLS.get(name);
        if (saved != null && saved > 0) scrollAfterLayout(saved);
    }

    private void scrollAfterLayout(int y) {
        wanted = y;
        wantedUntil = 0L;
        beforeNextDraw(this::showWanted);
    }

    /**
     * Scrolls to [wanted], or as far as the page reaches. Some rows are added when their background
     * work is done, such as the faster order of sources, so a page that is still too short is moved
     * again when it grows.
     */
    private void showWanted() {
        long now = SystemClock.uptimeMillis();
        if (wantedUntil == 0L) wantedUntil = now + LATE_ROWS_MS;
        if (now > wantedUntil) wanted = 0;
        if (wanted > 0) {
            scroll.scrollTo(0, wanted);
            if (wanted <= furthest()) wanted = 0;
        }
        updateTitle();
    }

    /** How far the page can be scrolled at its present length. */
    private int furthest() {
        int room = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        return Math.max(0, page.getHeight() - room);
    }

    /** Runs [action] once, when the page has been laid out and is about to be drawn. */
    private void beforeNextDraw(Runnable action) {
        scroll.getViewTreeObserver()
                .addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    public boolean onPreDraw() {
                        scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                        action.run();
                        return true;
                    }
                });
    }

    /**
     * Shows the small toolbar title and the hairline once the large title has scrolled under the
     * toolbar.
     */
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
    Drawable line(String name) {
        return new SettingsGlyphs(name, SettingsKit.TEXT, dp(SettingsKit.ICON));
    }

    /**
     * Draws one of the Settings icons for the profile sidebar, so both share one icon style. Names:
     * palette, grid, spark, history, heart, download, search, gear, cloud, tv, account; anything
     * else draws the info icon.
     */
    public static Drawable glyph(String name, int color, int px) {
        return switch (name) {
            case "palette", "tv", "account", "spark", "history", "heart", "download", "search",
                    "gear", "cloud" -> new SettingsGlyphs(name, color, px);
            case "grid" -> new SettingsGlyphs("widgets", color, px);
            default -> new SettingsGlyphs("about", color, px);
        };
    }

    /**
     * Shows the page [name]. Moving to another page saves the scroll position of the one left and
     * slides the new page in; rebuilding the page already shown (after a change on it) keeps its
     * position and does not move.
     */
    private void page(String name) {
        int y = scroll.getScrollY();
        boolean same = name.equals(current);
        // A page that was never on screen was not scrolled: where it was left stays as it is.
        if (scroll.isLaidOut()) SCROLLS.put(current, y);
        current = name;
        // Kept at once, because Android can end the app while a page of Settings is open.
        place.set("page", name);
        place.set("parent", parents.get(name));
        place.set("result", searchReturn);
        Lang.setText(title, name);
        Lang.setText(bigTitle, name);
        boolean home = HOME.equals(name);
        // The search also finds the pages that a car leaves out.
        searchBar.setVisibility(home && !CarDevice.isCar(context) ? View.VISIBLE : View.GONE);
        makeRoom(crowded);
        if (!home) hideKeyboard();
        content.removeAllViews();
        if (same) {
            scrollAfterLayout(y);
        } else {
            toTop();
            SettingsKit.enter(page, motion);
        }
        motion = 1;
        updateTitle();
    }

    /** A row of the page with the Settings line icon [icon]. */
    TextView row(String icon, String title, String value, Runnable action) {
        return SettingsKit.row(content, line(icon), title, value, action);
    }

    /** A row of the page with the {@link SoundIcons} kind [icon]. */
    TextView row(int icon, String title, String value, Runnable action) {
        return SettingsRows.navRow(context, content, icon, title, value, action);
    }

    /** Whether the home is shown rather than another page. */
    boolean homeShown() {
        return HOME.equals(current);
    }

    /** Lets the page that is built next stay where it is, because it is a page built again. */
    void stayInPlace() {
        motion = 0;
    }

    /** Scrolls the page to its beginning. */
    void toTop() {
        wanted = 0;
        scroll.scrollTo(0, 0);
    }

    // ---- The pages ----

    private void home() {
        searchReturn = null;
        page(HOME);
        String query = query();
        if (!query.isEmpty()) {
            results.show(query);
            return;
        }
        if (CarDevice.isCar(context)) {
            carHome();
            return;
        }
        // The profile panel, which leads to these pages, is part of the Spotify screens.
        if (!AppModes.spotifyEnabled(context)) {
            row("account", "Account", "", account::open);
            row("extensions", "Extensions", "", () -> open(SettingsIndex.EXTENSIONS));
            row("history", "Listening history", "", () -> open(SettingsIndex.HISTORY));
        }
        row("palette", "Appearance", Vibes.themeSummary(context), this::appearance);
        EqualizerProfile eq = SavedEqualizers.profile(context);
        row("sound", "Sound", eq.on ? eq.preset : "", () -> SoundSettings.sound(context, host, HOME));
        row("playback", "Playback", quality.wifiName(), playback::open);
        // The same words and choices as the profile panel's Data saver row.
        String saver = quality.dataSummary(DataMode.saverState(DataMode.mode()));
        row("cell", "Data saver", saver, () -> quality.dataMode(HOME));
        row("controls", "Controls", "", this::controls);
        // Spotishit Desktop is not released yet, so only a phone that is linked already shows its page.
        // With the release, the page also returns to SettingsIndex.
        if (!DeskStore.INSTANCE.all(context).isEmpty()) row("computer", "Computer", DeskLink.INSTANCE.getActive() ? "Connected" : "", () -> open(SettingsIndex.COMPUTER));
        row("storage", "Data and storage", "", storage::open);
        row("battery", "Battery", PowerMode.NAMES[PowerMode.mode(context)], battery::open);
        SettingsKit.group(content);
        String language = Lang.currentName(context);
        row("language", "Language", language, () -> LanguagePicker.settings(context, host, HOME));
        row("about", "About", versionName(), this::about);
    }

    /**
     * The home in a car, with what the phone has in the profile panel and in the library itself. The
     * car's own screen shows the library and the player, so what arranges the app's screens, the
     * phone's battery and the links to other devices is left out. The pages below leave out what a
     * car cannot do in the same way; all of that keeps its default.
     */
    private void carHome() {
        row("account", "Account", "", account::open);
        row("extensions", "Extensions", "", () -> open(SettingsIndex.EXTENSIONS));
        SettingsKit.group(content);
        EqualizerProfile eq = SavedEqualizers.profile(context);
        row("sound", "Sound", eq.on ? eq.preset : "", () -> SoundSettings.sound(context, host, HOME));
        row("playback", "Playback", quality.cellName(), playback::open);
        row("mic", PodcastSettings.TITLE, "", () -> PodcastSettings.page(context, host, HOME));
        String saver = quality.dataSummary(DataMode.saverState(DataMode.mode()));
        SettingsKit.group(content);
        row("cell", "Data saver", saver, () -> quality.dataMode(HOME));
        row("storage", "Data and storage", "", storage::open);
        String incognito = Lang.t("What you play and search isn't saved") + " · " + Lang.t("Turns off after 6 hours");
        SettingsKit.switchRow(content, line("eyeoff"), "Incognito", incognito, PrivateSession.active(context),
                (button, on) -> PrivateSession.set(context, on));
        SettingsKit.group(content);
        String language = Lang.currentName(context);
        row("language", "Language", language, () -> LanguagePicker.settings(context, host, HOME));
        row("about", "About", versionName(), this::about);
    }

    /** The row with the order of the library, for a car; a phone has it in the library itself. */
    void libraryOrderRow() {
        row("cards", LIBRARY_ORDER, orderName(libraryOrder()), this::libraryOrders);
    }

    /** The name of {@code order} in words that also fit albums and artists. */
    private static String orderName(LibrarySortOrder order) {
        return switch (order) {
            case RECENTS -> "Recently played";
            case CREATOR -> "Artist";
            default -> order.getLabel();
        };
    }

    private static String orderDetail(LibrarySortOrder order) {
        return switch (order) {
            case RECENTS -> "What you played last comes first";
            case ADDED -> "From the newest to the oldest";
            case CREATOR -> "Playlists by the name of their maker";
            default -> "";
        };
    }

    private LibrarySortOrder libraryOrder() {
        try {
            return LibrarySortOrder.valueOf(SettingsPrefKt.getLibrarySortOrder(context));
        } catch (IllegalArgumentException unknown) {
            return LibrarySortOrder.RECENTS;
        }
    }

    private void libraryOrders() {
        host.open(LIBRARY_ORDER, "Playback", () -> {
            LibrarySortOrder chosen = libraryOrder();
            for (LibrarySortOrder order : LibrarySortOrder.values()) {
                // Recently updated is for podcasts only, and the listener makes an order of their own on a phone.
                boolean offered = order != LibrarySortOrder.UPDATED
                        && (order != LibrarySortOrder.CUSTOM || !SettingsPrefKt.getLibraryCustomOrder(context).isEmpty());
                if (!offered) continue;
                SettingsKit.choice(content, null, orderName(order), orderDetail(order), order == chosen, true, () -> {
                    SettingsPrefKt.setLibrarySortOrder(context, order.name());
                    stayInPlace();
                    libraryOrders();
                });
            }
        });
    }

    private void appearance() {
        host.open("Appearance", HOME, this::buildAppearance);
    }

    /**
     * Appearance: the Customize editor (designs, colours, fonts, bars and effects, shown on the app
     * itself) and the app icon, then how Home and Now Playing are arranged, then the home screen
     * widgets and the lock screen.
     */
    private void buildAppearance() {
        String theme = Vibes.themeSummary(context);
        row("palette", "Customize", theme, () -> Customize.open(context));
        String icon = AppIcons.summary(context);
        row("appicon", "App icon", icon, () -> AppIcons.page(context, host));
        SettingsKit.header(content, "Layout");
        String home = HomeLayout.summary(context);
        row("home", "Home layout", home, () -> HomeLayout.page(context, host, "Appearance"));
        String playing = NowLayout.custom(context) ? "Custom" : "Default";
        row("cards", TuneUi.NOW, playing, () -> TuneUi.now(context, host, "Appearance"));
        Activity main = AppWindow.activity();
        if (main != null && AppWindow.isPhone(main)) {
            SettingsKit.switchRow(content, line("rotate"), "Rotate with phone", "", AppWindow.turns(main),
                    (button, on) -> AppWindow.setTurns(main, on));
        }
        SettingsKit.header(content, "Outside the app");
        String widgets = WidgetsPage.summary(context);
        row("widgets", WidgetsPage.TITLE, widgets, () -> WidgetsPage.page(context, host));
        String lock = LockScreenPage.summary(context);
        row("lockscreen", LockScreenPage.TITLE, lock, () -> LockScreenPage.page(context, host));
    }

    /** The release name from the bundled release file, or an empty string. */
    private String versionName() {
        try (BufferedReader release = new BufferedReader(new InputStreamReader(
                context.getAssets().open("spotishit-release"), StandardCharsets.UTF_8))) {
            String line = release.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    private void controls() {
        host.open("Controls", HOME, this::buildControls);
    }

    private void buildControls() {
        row(SoundIcons.SWIPE, TuneUi.GESTURES, "", () -> TuneUi.gestures(context, host, "Controls"));
        String tabs = Lang.format("{} tabs", Controls.tabNames(context).size());
        row(SoundIcons.TABS, TuneUi.NAVIGATION, tabs, () -> TuneUi.navigation(context, host, "Controls"));
        if (Haptics.available(context)) {
            SettingsRows.switchRow(context, content, SoundIcons.VIBRATE, "Vibration", "", Haptics.on(context),
                    (button, on) -> Haptics.turn(context, on));
        }
        TextView[] tile = new TextView[1];
        Runnable added = () -> {
            if (tile[0] != null) Lang.setText(tile[0], PlaybackTile.summary(context));
        };
        tile[0] = row(
                SoundIcons.PLAY,
                "Quick Settings tile",
                PlaybackTile.summary(context),
                () -> PlaybackTile.requestAdd(context, added));
        row(
                SoundIcons.BELL,
                "Notifications",
                NotificationManagerCompat.from(context).areNotificationsEnabled() ? "On" : "Off",
                () -> NewReleaseSettings.openNotificationSettings(context));
    }

    // ---- Leaving Settings ----

    /**
     * Leaves Settings for the app screen [route]. Without a navigation controller, or when it
     * refuses the route, [fallback] runs instead when there is one.
     */
    void navigateOut(String route, Runnable fallback) {
        if (nav != null) {
            window.dismiss();
            try {
                nav.navigate(route);
                return;
            } catch (RuntimeException refused) {
            }
        }
        if (fallback != null) fallback.run();
    }

    /** Closes Settings and signs the account of the Spotify screens out. */
    void logOut() {
        window.dismiss();
        logout.run();
    }

    /** Leaves Settings for the Spotify Catchup page. */
    void openCatchup() {
        navigateOut(Routes.Catchup.INSTANCE.getRoute(), null);
    }

    /** Leaves Settings for the page of Google Drive. */
    void openDrive() {
        navigateOut(Routes.Drive.INSTANCE.getRoute(), null);
    }

    /** Leaves Settings for the Replay page. */
    void openReplay() {
        navigateOut(Routes.Replay.INSTANCE.getRoute(), null);
    }

    // ---- Data and storage, About ----

    private void about() {
        host.open("About", HOME, this::buildAbout);
    }

    private void buildAbout() {
        String version = versionName();
        if (!version.isEmpty()) SettingsKit.row(content, null, "Version", version, false, () -> {});
        // Many cars have no browser.
        if (!CarDevice.isCar(context)) {
            linkRow("Website", "obeliskbots.us", "https://obeliskbots.us/");
            linkRow("GitHub", "obeliskbots", "https://github.com/obeliskbots");
            linkRow("Discord", "Join the community", GithubNudge.DISCORD_URL);
            linkRow("Buy Me a Coffee", "obeliskbots", com.music.spotui.update.ThanksKt.COFFEE_URL);
        }
        SettingsKit.group(content);
        SettingsKit.row(content, null, "What's new", "", () -> WhatsNew.openAgain(com.music.spotui.update.AppNoticeKt.findActivity(context)));
        SettingsKit.row(content, null, LogPage.TITLE, "", () -> open(SettingsIndex.LOG));
        SettingsKit.footer(content, "Made by O.B.L.");
    }

    private void linkRow(String title, String value, String address) {
        SettingsKit.row(content, null, title, value, () -> openLink(address));
    }

    /** Opens [address] in the browser. A device without one shows a notice. */
    private void openLink(String address) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
        } catch (ActivityNotFoundException error) {
            SettingsRows.toast(context, "No browser found");
        }
    }

    // ---- Search ----

    /** The text in the search field without surrounding spaces. */
    String query() {
        return field.getText().toString().trim();
    }

    /** Shows the results for the new text, or the normal home when the field is empty. */
    private void queryChanged() {
        String query = query();
        if (!HOME.equals(current)) return;
        place.set("query", query);
        if (query.isEmpty()) {
            motion = 0;
            home();
            return;
        }
        results.show(query);
    }

    /**
     * Opens the page that holds [entry]. When that is a Settings page, Back from it returns to the
     * results and the matching row is pointed out; studios and other screens open over Settings.
     */
    void openResult(SettingsSearch.Entry entry) {
        hideKeyboard();
        try {
            open(entry.target);
        } catch (RuntimeException error) {
            Log.w(SettingsResults.SEARCH_LOG, "Could not open " + entry.target, error);
            return;
        }
        if (HOME.equals(current)) return;
        searchReturn = current;
        place.set("result", current);
        if (entry.row != null) point(entry.row);
    }

    /** Opens the page for the search target [target], the same way the Settings rows open it. */
    private void open(String target) {
        switch (target) {
            case SettingsIndex.APPEARANCE -> appearance();
            case SettingsIndex.SOUND -> SoundSettings.sound(context, host, HOME);
            case SettingsIndex.PLAYBACK -> playback.open();
            case SettingsIndex.CONTROLS -> controls();
            case SettingsIndex.STORAGE -> storage.open();
            case SettingsIndex.BATTERY -> battery.open();
            case SettingsIndex.ACCOUNT -> account.open();
            case SettingsIndex.ABOUT -> about();
            case SettingsIndex.LOG -> {
                // Back leads to About, also when Settings opens at this page again after the log was viewed.
                builders.put("About", this::buildAbout);
                LogPage.page(context, host, () -> navigateOut(Routes.DebugLog.INSTANCE.getRoute(), null));
            }
            case SettingsIndex.LANGUAGE -> LanguagePicker.settings(context, host, HOME);
            case SettingsIndex.EXTENSIONS -> navigateOut(
                    Routes.Extensions.INSTANCE.getRoute(),
                    () -> PluginsActivity.open(context, PluginsActivity.ROUTE_INSTALLED));
            case SettingsIndex.TV -> navigateOut(Routes.TvCompanion.INSTANCE.getRoute(), null);
            case SettingsIndex.COMPUTER -> navigateOut(Routes.Computer.INSTANCE.getRoute(), null);
            case SettingsIndex.HISTORY -> navigateOut(Routes.History.INSTANCE.getRoute(), null);
            case SettingsIndex.VIBES -> Customize.open(context);
            case SettingsIndex.STYLE -> Customize.open(context, "style");
            case SettingsIndex.COLOURS -> Customize.open(context, "colours");
            case SettingsIndex.DESIGNS -> Customize.open(context, "designs");
            case SettingsIndex.FONT -> Customize.open(context, "font");
            case SettingsIndex.LIBRARY -> Customize.open(context, "library");
            case SettingsIndex.MINI -> Customize.open(context, "mini");
            case SettingsIndex.GLOW -> Customize.open(context, "glow");
            case SettingsIndex.SEEK_BAR -> Customize.open(context, "seek-bar");
            case SettingsIndex.APP_ICON -> AppIcons.page(context, host);
            case SettingsIndex.WIDGETS -> WidgetsPage.page(context, host);
            case SettingsIndex.LOCK_SCREEN -> LockScreenPage.page(context, host);
            case SettingsIndex.HOME_LAYOUT -> HomeLayout.page(context, host, "Appearance");
            case SettingsIndex.NOW_LAYOUT -> TuneUi.now(context, host, "Appearance");
            case SettingsIndex.EQUALIZER -> EqualizerPage.open(context, host);
            case SettingsIndex.EQ_DEVICES -> SavedEqualizerPages.devices(context, host);
            case SettingsIndex.HEADPHONES -> EqualizerPage.headphones(context, host);
            case SettingsIndex.LEVELLING -> LevellingPage.open(context, host);
            case SettingsIndex.SPEED -> SpeedPage.open(context, host);
            case SettingsIndex.BALANCE -> BalancePage.open(context, host);
            case SettingsIndex.EFFECTS -> TuneUi.effects(context, host, SoundSettings.SOUND);
            case SettingsIndex.TRANSITIONS ->
                    TransitionsPage.open(context, host, SoundSettings.SOUND);
            case SettingsIndex.BIT_PERFECT -> BitPerfectPage.open(context, host);
            case SettingsIndex.QUALITY -> playback.open();
            case SettingsIndex.DATA_USE -> quality.dataMode(HOME);
            case SettingsIndex.SOURCES -> quality.streaming();
            case SettingsIndex.ORDER -> quality.streaming();
            case SettingsIndex.DOWNLOAD_QUALITY -> quality.download();
            case SettingsIndex.RULES -> TuneUi.rules(context, host, "Playback");
            case SettingsIndex.PODCASTS -> PodcastSettings.page(context, host, HOME);
            case SettingsIndex.NEVER -> TuneUi.never(context, host);
            case SettingsIndex.GESTURES -> TuneUi.gestures(context, host, "Controls");
            case SettingsIndex.NAVIGATION -> TuneUi.navigation(context, host, "Controls");
            case SettingsIndex.BACKUP -> storage.backup();
            case SettingsIndex.REPLAY -> account.replay();
            case SettingsIndex.MUSIC_FOLDER -> MusicFolder.page(context, host, "Data and storage");
            case SettingsIndex.SCROBBLING -> ScrobbleSettings.page(context, host, "Account");
            case SettingsIndex.NEW_RELEASES -> NewReleaseSettings.page(context, host, "Account");
            case SettingsIndex.KEPT_DOWNLOADS ->
                    KeptDownloadsSettings.page(context, host, "Data and storage");
            case SettingsIndex.ACCOUNTS -> SpotifyAccountsActivity.open(context);
            case SettingsIndex.SYNC -> account.sync();
            case SettingsIndex.CATCHUP -> openCatchup();
            case SettingsIndex.DRIVE -> openDrive();
            case SettingsIndex.BEDTIME -> navigateOut(Routes.Bedtime.INSTANCE.getRoute(), null);
            default -> Log.w(SettingsResults.SEARCH_LOG, "No page for search target " + target);
        }
    }

    /**
     * Once the opened page is laid out, scrolls the row headed [heading] into view and pulses a
     * highlight over it. Nothing happens when the page does not show that row at the moment.
     */
    private void point(String heading) {
        Set<String> names =
                new HashSet<>(Arrays.asList(heading, Lang.view(heading), Lang.t(heading)));
        String shownPage = current;
        beforeNextDraw(() -> {
            if (!shownPage.equals(current)) return;
            RowPointer.point(scroll, content, names);
        });
    }

    private void hideKeyboard() {
        searchBar.hideKeyboard();
    }
}
