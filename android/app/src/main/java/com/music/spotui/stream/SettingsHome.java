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
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.ui.plugins.PluginsActivity;

/**
 * The Settings screen: a welcome card with the Spotishit logo, a featured Appearance card with
 * live previews, and full-width cards for Layout, Sound, Playback, Controls and Data and storage,
 * sized to fit on one screen. Language is a chip in the toolbar. The account page, Extensions,
 * Spotishit TV and About are reached from the profile sidebar. Each page remembers how far it was
 * scrolled, so Back returns to the same place in the list.
 */
public final class SettingsHome {
    /** Pages whose rows show the state of a studio window; they are rebuilt when it closes. */
    private static final java.util.Set<String> STUDIO_PAGES = new java.util.HashSet<>(java.util.Arrays.asList("Settings", "Appearance", "Layout"));
    /** Scroll position of each page, kept for the process so a reopened Settings home returns to its place. */
    private static final java.util.HashMap<String, Integer> SCROLLS = new java.util.HashMap<>();
    /** A page to show instead of the home the next time Settings opens, set by the profile sidebar. */
    private static volatile String startPage;

    /**
     * Makes the next Settings screen open straight at [page] ("Account", "About" or "Appearance"). Back
     * from that page leaves Settings instead of showing the home.
     */
    public static void startAt(String page) { startPage = page; }

    private final Context context;
    private final Runnable player, logout;
    private final LinearLayout root, content;
    private final TextView title;
    private final View globe;
    private final ScrollView scroll;
    private final Object nav;
    private android.app.Dialog dialog;
    private String current = "Settings";
    private boolean closing, lostFocus;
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
        root = PlaybackSetupUi.column(context, 0); root.setBackgroundColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); return insets;
        });
        LinearLayout toolbar = new LinearLayout(context); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(ThemeStore.map(PlaybackSetupUi.SURFACE)); toolbar.setPadding(dp(4), 0, dp(4), 0);
        ImageView back = icon(3, 22); back.setBackground(ripple()); Lang.describe(back, "Back");
        back.setFocusable(true); back.setOnClickListener(view -> back());
        LinearLayout left = new LinearLayout(context); left.setGravity(Gravity.CENTER_VERTICAL);
        left.addView(back, new LinearLayout.LayoutParams(dp(48), dp(56)));
        toolbar.addView(left, new LinearLayout.LayoutParams(dp(84), dp(56)));
        title = PlaybackSettingsUi.text(context, "Settings", 18, 1, ThemeStore.map(PlaybackSetupUi.TEXT)); title.setGravity(Gravity.CENTER);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, dp(56), 1));
        // The app language is changed from a small chip with a globe and the language code.
        LinearLayout right = new LinearLayout(context); right.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        right.addView(languageChip(), new LinearLayout.LayoutParams(-2, dp(34)));
        globe = right;
        toolbar.addView(right, new LinearLayout.LayoutParams(dp(84), dp(56)));
        root.addView(toolbar); line(root);
        scroll = new ScrollView(context); scroll.setFillViewport(true); scroll.setClipToPadding(false); scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(0, 0, 0, dp(20));
        content = PlaybackSetupUi.column(context, 0); scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        String start = startPage; startPage = null;
        if ("Account".equals(start)) { entry = start; revealed = true; accounts(); }
        else if ("About".equals(start)) { entry = start; revealed = true; about(); }
        else if ("Appearance".equals(start)) { entry = start; revealed = true; appearance(); }
        else { home(); restoreScroll("Settings"); }
        // A studio (Style, Colours, Home glow, Seek bar) opens as its own window; when it closes,
        // the page that opened it is rebuilt in place so its rows show the new choice.
        root.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            // Only a return of focus counts; the first focus when Settings opens does not.
            if (!focused) { lostFocus = true; return; }
            if (!lostFocus || !STUDIO_PAGES.contains(current)) return;
            lostFocus = false;
            if ("Settings".equals(current)) home();
            else {
                Runnable build = builders.get(current);
                if (build != null) { page(current); build.run(); }
            }
        });
    }
    private boolean revealed;
    public static View build(Context context, Runnable player, Runnable logout, Object nav) {
        SettingsHome settings = new SettingsHome(context, player, logout, nav);
        View anchor = new View(context);
        anchor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { anchor.post(() -> { if (anchor.isAttachedToWindow()) settings.show(); }); }
            public void onViewDetachedFromWindow(View view) { if (settings.dialog != null) settings.dialog.dismiss(); }
        });
        return anchor;
    }
    private void show() {
        if (dialog != null && dialog.isShowing()) return;
        dialog = new android.app.Dialog(context, android.R.style.Theme_Material_NoActionBar) {
            public void onBackPressed() { back(); }
        };
        // Leaving for another screen (Extensions, Spotishit TV) keeps the place in the list.
        dialog.setOnDismissListener(d -> { if (!closing) SCROLLS.put(current, scroll.getScrollY()); });
        dialog.setContentView(root); dialog.setCanceledOnTouchOutside(false);
        android.view.Window window = dialog.getWindow();
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false); window.setStatusBarColor(ThemeStore.map(PlaybackSetupUi.SURFACE));
        window.setNavigationBarColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND)); window.setNavigationBarContrastEnforced(false);
        dialog.show(); window.setLayout(-1, -1); root.requestApplyInsets();
    }
    private int dp(int value) { return PlaybackSetupUi.dp(context, value); }
    private void back() {
        String page = current;
        if (page.equals("Settings") || page.equals(entry)) {
            // Leaving Settings altogether: the next visit starts at the top.
            closing = true; SCROLLS.clear();
            dialog.dismiss(); try { PlaybackReflect.call(nav, "popBackStack"); } catch (Exception ignored) { }
            return;
        }
        String parent = parents.get(page);
        Runnable build = parent == null ? null : builders.get(parent);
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
                return true;
            }
        });
    }
    private android.graphics.drawable.RippleDrawable ripple() {
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x16ffffff), null,
                new android.graphics.drawable.ColorDrawable(-1));
    }
    private ImageView icon(int kind, int size) {
        ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.CENTER);
        try {
            image.setImageDrawable(new com.music.spotui.desk.DeskIcons(kind, ThemeStore.map(PlaybackSetupUi.TEXT), dp(size)));
        } catch (Exception ignored) { }
        return image;
    }
    private void line(LinearLayout parent) {
        View divider = new View(context); divider.setBackgroundColor(ThemeStore.map(0xff344044));
        parent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }
    private void group(String label) { PlaybackSettingsUi.section(context, content, label); }
    /**
     * Shows the page [name]. Moving to another page saves the scroll position of the one left;
     * rebuilding the page already shown (after a change on it) keeps its position.
     */
    private void page(String name) {
        int y = scroll.getScrollY();
        boolean same = name.equals(current);
        SCROLLS.put(current, y);
        current = name; Lang.setText(title, name);
        globe.setVisibility("Settings".equals(name) ? View.VISIBLE : View.INVISIBLE);
        content.removeAllViews();
        View hero = pageHero(name);
        if (hero != null) content.addView(hero);
        if (same) scrollAfterLayout(y);
        else scroll.scrollTo(0, 0);
    }
    private void row(LinearLayout parent, String heading, String detail, Runnable action) { row(parent, -1, heading, detail, action); }
    private void row(LinearLayout parent, int kind, String heading, String detail, Runnable action) {
        LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(13), dp(16), dp(13)); row.setMinimumHeight(dp(64));
        if (kind >= 0) {
            LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(28), dp(32)); mark.rightMargin = dp(16); row.addView(icon(kind, 25), mark);
        }
        LinearLayout labels = PlaybackSetupUi.column(context, 0);
        labels.addView(PlaybackSettingsUi.text(context, heading, 16, 0, ThemeStore.map(PlaybackSetupUi.TEXT)));
        if (!detail.isEmpty()) {
            TextView sub = PlaybackSettingsUi.text(context, detail, 12, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.topMargin = dp(3); labels.addView(sub, gap);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1)); row.addView(icon(4, 18), new LinearLayout.LayoutParams(dp(24), dp(24)));
        row.setBackground(ripple()); row.setFocusable(true); row.setOnClickListener(view -> action.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Badge colours for the rows of the Settings home, Themes and Screens. */
    private static final int PINK = 0xffe2457a, VIOLET = 0xff7c5cff, ORANGE = 0xffff8a3d, GREEN = 0xff22a861,
            BLUE = 0xff3d8bff, TEAL = 0xff139e8f, AMBER = 0xffe0a100, SLATE = 0xff4f7a94, RED = 0xffe5484d, GRAY = 0xff6b7280;

    /**
     * One compact row of the Settings home and the Themes and Screens pages: an icon on a coloured
     * badge, a name, a one-line summary of the current state, an optional extra view and a chevron.
     */
    private void item(LinearLayout parent, Drawable mark, int badge, String heading, String detail, Runnable action) {
        item(parent, mark, badge, heading, detail, null, action);
    }
    private void item(LinearLayout parent, Drawable mark, int badge, String heading, String detail, View extra, Runnable action) {
        LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(12), dp(12)); row.setMinimumHeight(dp(68));
        ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageDrawable(mark); image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (badge != 0) {
            android.graphics.drawable.GradientDrawable tile = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{lighten(badge, 0.18f), badge});
            tile.setCornerRadius(dp(10));
            image.setBackground(tile); image.setPadding(dp(6), dp(6), dp(6), dp(6));
        }
        LinearLayout.LayoutParams markSize = new LinearLayout.LayoutParams(dp(38), dp(38)); markSize.rightMargin = dp(14);
        row.addView(image, markSize);
        LinearLayout labels = PlaybackSetupUi.column(context, 0);
        labels.addView(PlaybackSettingsUi.text(context, heading, 16, 1, ThemeStore.map(PlaybackSetupUi.TEXT)));
        if (detail != null && !detail.isEmpty()) {
            TextView sub = PlaybackSettingsUi.text(context, detail, 13, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            sub.setMaxLines(2); sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.topMargin = dp(2); labels.addView(sub, gap);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        if (extra != null) {
            // A plain view has no content size, so the size it was given is used instead of wrap_content.
            android.view.ViewGroup.LayoutParams given = extra.getLayoutParams();
            LinearLayout.LayoutParams extraSize = given == null ? new LinearLayout.LayoutParams(-2, -2)
                    : new LinearLayout.LayoutParams(given.width, given.height);
            extraSize.rightMargin = dp(6);
            row.addView(extra, extraSize);
        }
        row.addView(icon(4, 16), new LinearLayout.LayoutParams(dp(20), dp(24)));
        row.setBackground(ripple()); row.setFocusable(true); row.setClickable(true);
        Lang.describe(row, heading + (detail == null || detail.isEmpty() ? "" : ", " + detail));
        row.setOnClickListener(view -> action.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
    /**
     * Draws one of the Settings icons for the profile sidebar, so both share one icon style. Names:
     * palette, grid, spark, history, heart, download, search, gear, cloud, tv, account; anything else draws
     * the info icon.
     */
    public static Drawable glyph(String name, int color, int px) {
        switch (name) {
            case "palette": return new ThemeStudio.PaletteIcon(color);
            case "tv": return new com.music.spotui.desk.DeskIcons(30, color, px);
            case "account": return new com.music.spotui.desk.DeskIcons(29, color, px);
            case "grid": return new SoundIcons(SoundIcons.GRID, color, px);
            case "spark": return new SoundIcons(SoundIcons.SPARK, color, px);
            case "history": return new SoundIcons(SoundIcons.HISTORY, color, px);
            case "heart": return new SoundIcons(SoundIcons.HEART, color, px);
            case "download": return new SoundIcons(SoundIcons.DOWNLOAD, color, px);
            case "search": return new SoundIcons(SoundIcons.SEARCH, color, px);
            case "gear": return new SoundIcons(SoundIcons.GEAR, color, px);
            case "cloud": return new SoundIcons(SoundIcons.CLOUD, color, px);
            default: return new SoundIcons(SoundIcons.INFO, color, px);
        }
    }

    /** White icons for the coloured badges. */
    private Drawable sound(int kind) { return new SoundIcons(kind, 0xffffffff, dp(22)); }
    private Drawable desk(int kind) { return new com.music.spotui.desk.DeskIcons(kind, 0xffffffff, dp(22)); }
    private Drawable palette() { return new ThemeStudio.PaletteIcon(0xffffffff); }

    /** Three overlapping dots in the current theme's colours, shown on the Themes row. */
    private View swatches() {
        final int[] colors = {ThemeStore.map(PlaybackSettingsUi.BRAND), ThemeStore.map(PlaybackSetupUi.ACCENT), HomeGlow.color(context)};
        final int ring = ThemeStore.map(PlaybackSetupUi.SURFACE);
        View view = new View(context) {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                float r = getHeight() / 2f - dp(2);
                for (int i = 0; i < colors.length; i++) {
                    float cx = r + dp(2) + i * r * 1.25f;
                    paint.setColor(ring); canvas.drawCircle(cx, getHeight() / 2f, r + dp(2), paint);
                    paint.setColor(colors[i]); canvas.drawCircle(cx, getHeight() / 2f, r, paint);
                }
            }
        };
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(18)));
        view.setMinimumWidth(dp(46)); view.setMinimumHeight(dp(18));
        return view;
    }

    private ImageView brandImage(int size) {
        ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        try (java.io.InputStream input = context.getAssets().open("settings/spotishit.png")) { image.setImageDrawable(Drawable.createFromStream(input, "Spotishit")); }
        catch (Exception ignored) { }
        Lang.describe(image, "Spotishit logo");
        image.setBackground(PlaybackSetupUi.shape(context, ThemeStore.map(PlaybackSetupUi.SURFACE), size / 2, false));
        image.setClipToOutline(true); return image;
    }
    private LinearLayout attribution() {
        LinearLayout by = new LinearLayout(context); by.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(context); mark.setImageDrawable(new SettingsMark(ThemeStore.map(PlaybackSetupUi.ACCENT), dp(22)));
        Lang.describe(mark, "Obelisk Bots mini logo"); by.addView(mark, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView text = PlaybackSettingsUi.text(context, "Made by O.B.L.", 12, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2); gap.leftMargin = dp(7); by.addView(text, gap);
        by.setBackground(ripple()); by.setMinimumHeight(dp(40));
        by.setOnClickListener(view -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://obeliskbots.us/"))));
        Lang.describe(by, "Made by O.B.L. · Open Obelisk Bots"); by.setFocusable(true); return by;
    }
    private void home() {
        page("Settings");
        content.addView(welcome());
        content.addView(appearanceCard());
        category(sound(SoundIcons.CARDS), VIOLET, "Layout", "Arrange Home, Now Playing and the lyrics screen", this::layout);
        category(sound(SoundIcons.EQ), ORANGE, "Sound", "Equalizer, effects, volume levelling and crossfade", () -> SoundSettings.sound(context, host, "Settings"));
        category(desk(32), GREEN, "Playback", Lang.t("Quality, sources and what plays next") + " · " + Lang.t(qualityName("wifi_quality")) + " " + Lang.t("on Wi-Fi"), this::playback);
        category(sound(SoundIcons.SWIPE), AMBER, "Controls", "Gestures, headset, notification buttons and tabs", this::controls);
        category(desk(19), SLATE, "Data and storage", "Downloads, cache, backups and your music folder", this::storage);
        reveal();
    }

    /**
     * The welcome card at the top of the Settings home: the Spotishit logo and name on a gradient
     * of the Home glow, the Made by O.B.L. line and the app version.
     */
    private View welcome() {
        int glow = HomeGlow.color(context);
        int surface = ThemeStore.map(PlaybackSetupUi.SURFACE);
        int base = glow == HomeGlow.DARK ? ThemeStore.map(PlaybackSettingsUi.BRAND) : glow;
        LinearLayout card = new LinearLayout(context); card.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{lighten(base, 0.1f), blend(base, surface, 0.45f), surface});
        fill.setCornerRadius(dp(24));
        card.setBackground(fill);
        card.setPadding(dp(16), dp(14), dp(12), dp(14));
        card.addView(brandImage(dp(64)), new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout labels = PlaybackSetupUi.column(context, 0); labels.setPadding(dp(14), 0, 0, 0);
        labels.addView(PlaybackSettingsUi.text(context, "Spotishit", 25, 2, 0xffffffff));
        String version = versionName();
        if (!version.isEmpty()) labels.addView(PlaybackSettingsUi.text(context, Lang.t("Version") + " " + version, 12, 0, 0xc0ffffff));
        LinearLayout by = attribution();
        by.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        labels.addView(by, new LinearLayout.LayoutParams(-2, -2));
        card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
        margin.setMargins(dp(12), dp(12), dp(12), 0);
        card.setLayoutParams(margin);
        return card;
    }

    /**
     * The featured Appearance card: its name and what it holds, then four live previews (the
     * style's screen mock-up, the colours, the seek bar and the app icon). Each preview opens its
     * editor; the rest of the card opens the Appearance page.
     */
    private View appearanceCard() {
        int surface = ThemeStore.map(PlaybackSetupUi.SURFACE);
        LinearLayout card = PlaybackSetupUi.column(context, 0);
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{blend(PINK, surface, 0.7f), blend(PINK, surface, 0.88f)});
        fill.setCornerRadius(dp(20));
        card.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff), fill, null));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.addView(categoryHeader(palette(), PINK, "Appearance", "Style, colours, Home glow, seek bar, app icon and lock screen"));
        LinearLayout strip = new LinearLayout(context);
        for (Step step : steps()) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(58), 1);
            if (strip.getChildCount() > 0) size.leftMargin = dp(8);
            strip.addView(thumb(step), size);
        }
        LinearLayout.LayoutParams stripGap = new LinearLayout.LayoutParams(-1, -2); stripGap.topMargin = dp(10);
        card.addView(strip, stripGap);
        card.setFocusable(true); card.setClickable(true);
        card.setOnClickListener(view -> appearance());
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
        margin.setMargins(dp(12), dp(10), dp(12), 0);
        card.setLayoutParams(margin);
        return card;
    }

    /** The badge, name, description and chevron at the top of a category card. */
    private LinearLayout categoryHeader(Drawable mark, int badge, String heading, String detail) {
        LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(badgeView(mark, badge, 42), new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout labels = PlaybackSetupUi.column(context, 0); labels.setPadding(dp(12), 0, dp(6), 0);
        labels.addView(PlaybackSettingsUi.text(context, heading, 16, 1, ThemeStore.map(PlaybackSetupUi.TEXT)));
        TextView sub = PlaybackSettingsUi.text(context, detail, 12, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        sub.setMaxLines(2);
        LinearLayout.LayoutParams subGap = new LinearLayout.LayoutParams(-1, -2); subGap.topMargin = dp(2);
        labels.addView(sub, subGap);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(icon(4, 16), new LinearLayout.LayoutParams(dp(20), dp(24)));
        Lang.describe(row, Lang.t(heading) + ", " + Lang.t(detail));
        return row;
    }

    /** One full-width category card on the Settings home, tinted with its badge colour. */
    private void category(Drawable mark, int badge, String heading, String detail, Runnable action) {
        int surface = ThemeStore.map(PlaybackSetupUi.SURFACE);
        LinearLayout card = categoryHeader(mark, badge, heading, detail);
        card.setPadding(dp(12), dp(10), dp(12), dp(10)); card.setMinimumHeight(dp(66));
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{blend(badge, surface, 0.76f), blend(badge, surface, 0.9f)});
        fill.setCornerRadius(dp(20));
        card.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff), fill, null));
        card.setFocusable(true); card.setClickable(true);
        card.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
        margin.setMargins(dp(12), dp(8), dp(12), 0);
        content.addView(card, margin);
    }

    /** An icon on a rounded tile with a diagonal gradient of [color]; no tile when [color] is 0. */
    private ImageView badgeView(Drawable mark, int color, int size) {
        ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageDrawable(mark); image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (color != 0) {
            android.graphics.drawable.GradientDrawable chip = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{lighten(color, 0.18f), color});
            chip.setCornerRadius(dp(Math.round(size * 0.3f)));
            int pad = dp(Math.round(size * 0.2f));
            image.setBackground(chip); image.setPadding(pad, pad, pad, pad);
        }
        return image;
    }

    /** The language chip in the toolbar: a globe and the short code of the app language. */
    private View languageChip() {
        LinearLayout chip = new LinearLayout(context); chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(10), 0, dp(12), 0);
        ImageView earth = new ImageView(context); earth.setScaleType(ImageView.ScaleType.CENTER);
        earth.setImageDrawable(new SoundIcons(SoundIcons.ALL, ThemeStore.map(PlaybackSetupUi.TEXT), dp(17)));
        earth.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        chip.addView(earth, new LinearLayout.LayoutParams(dp(20), dp(20)));
        String tag = Lang.currentTag(context);
        String code = (tag == null || tag.isEmpty() ? "en" : tag.split("[-_]")[0]).toUpperCase(java.util.Locale.ROOT);
        TextView label = PlaybackSettingsUi.text(context, code, 13, 1, ThemeStore.map(PlaybackSetupUi.TEXT));
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2); gap.leftMargin = dp(6);
        chip.addView(label, gap);
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(dp(17)); pill.setColor(0x14ffffff);
        pill.setStroke(dp(1), ThemeStore.map(PlaybackSetupUi.OUTLINE));
        chip.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff), pill, null));
        chip.setFocusable(true); chip.setClickable(true);
        Lang.describe(chip, Lang.t("Language") + ", " + Lang.currentName(context));
        chip.setOnClickListener(view -> Lang.settings(context, host, "Settings"));
        return chip;
    }

    /**
     * The coloured card at the top of a main Settings page: a large badge, the page name and one
     * line about what the page holds. Pages without an entry here (Sound has its own) get none.
     */
    private View pageHero(String name) {
        int color; Drawable mark; String about;
        switch (name) {
            case "Appearance": color = PINK; mark = palette(); about = "Your style, colours and the little details"; break;
            case "Layout": color = VIOLET; mark = sound(SoundIcons.CARDS); about = "Arrange Home, Now Playing and lyrics"; break;
            case "Playback": color = GREEN; mark = desk(32); about = "Quality, sources and what plays next"; break;
            case "Controls": color = AMBER; mark = sound(SoundIcons.SWIPE); about = "Gestures, buttons and tabs"; break;
            case "Data and storage": color = SLATE; mark = desk(19); about = "Downloads, cache and backups"; break;
            case "Account": color = TEAL; mark = desk(29); about = "Your Spotify account, sync and music sources"; break;
            default: return null;
        }
        int surface = ThemeStore.map(PlaybackSetupUi.SURFACE);
        LinearLayout card = new LinearLayout(context); card.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{blend(color, surface, 0.5f), blend(color, surface, 0.82f)});
        fill.setCornerRadius(dp(22));
        card.setBackground(fill);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.addView(badgeView(mark, color, 54), new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout labels = PlaybackSetupUi.column(context, 0); labels.setPadding(dp(14), 0, 0, 0);
        labels.addView(PlaybackSettingsUi.text(context, name, 21, 2, 0xffffffff));
        TextView line = PlaybackSettingsUi.text(context, about, 13, 0, 0xd9ffffff);
        line.setPadding(0, dp(3), 0, 0); labels.addView(line);
        card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
        margin.setMargins(dp(12), dp(12), dp(12), dp(4));
        card.setLayoutParams(margin);
        return card;
    }

    /** One Appearance choice shown as a live preview on the Settings home. */
    private static final class Step {
        final String title, state; final boolean done; final Runnable open;
        Step(String title, String state, boolean done, Runnable open) {
            this.title = title; this.state = state; this.done = done; this.open = open;
        }
    }

    /** The Appearance choices previewed on the Settings home, each marked done once changed from its default. */
    private java.util.List<Step> steps() {
        java.util.List<Step> list = new java.util.ArrayList<>();
        list.add(new Step("Style", Looks.active(context).name,
                Looks.prefs(context).contains("active"), () -> LookStudio.open(context)));
        list.add(new Step("Colours", Lang.t(ThemeStore.currentName(context)),
                !"Default".equals(ThemeStore.currentName(context)), () -> ThemeStudio.open(context)));
        list.add(new Step("Seek bar", SeekStudio.summary(),
                !SeekStyle.prefs(context).getString("active", "").isEmpty(), () -> SeekStudio.open(context, this::home)));
        list.add(new Step("App icon", AppIcons.summary(context),
                !"Default".equals(AppIcons.current(context)), () -> AppIcons.page(context, host)));
        return list;
    }

    /**
     * A live preview of one Appearance choice for the featured card: the style's screen mock-up,
     * the colours, the seek bar or the app icon. A tap opens its editor.
     */
    private View thumb(Step step) {
        android.widget.FrameLayout stage = new android.widget.FrameLayout(context);
        stage.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),
                SoundSettings.shape(context, 0x40000000, 14), null));
        stage.setClipToOutline(true);
        View preview = null;
        android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        try {
            switch (step.title) {
                case "Style":
                    preview = new LookPreview(context, Looks.active(context), LookStudio.currentColors(), false, 1.35f,
                            PlaybackSettingsUi.font(context, 0), PlaybackSettingsUi.font(context, 1));
                    break;
                case "Colours":
                    preview = colourDots();
                    at = new android.widget.FrameLayout.LayoutParams(-1, -1);
                    break;
                case "Seek bar":
                    preview = SeekStudio.preview(context);
                    at = new android.widget.FrameLayout.LayoutParams(-1, dp(34), Gravity.CENTER);
                    break;
                default:
                    ImageView icon = new ImageView(context); icon.setImageDrawable(appIcon());
                    preview = icon;
                    at = new android.widget.FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER);
                    break;
            }
        } catch (Throwable ignored) { }
        if (preview != null) {
            preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            preview.setClickable(false); preview.setFocusable(false);
            stage.addView(preview, at);
        }
        stage.setFocusable(true); stage.setClickable(true);
        Lang.describe(stage, Lang.t(step.title) + ", " + step.state);
        stage.setOnClickListener(view -> step.open.run());
        return stage;
    }

    /** Overlapping circles in the current theme's colours and the Home glow, for the Colours tile. */
    private View colourDots() {
        final int[] colors = {ThemeStore.map(PlaybackSettingsUi.BRAND), ThemeStore.map(PlaybackSetupUi.ACCENT), HomeGlow.color(context), ThemeStore.map(PlaybackSetupUi.TEXT)};
        View view = new View(context) {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                float r = Math.min(getHeight() * 0.27f, getWidth() / 7f);
                float step = r * 1.35f;
                float start = getWidth() / 2f - step * (colors.length - 1) / 2f;
                for (int i = 0; i < colors.length; i++) {
                    float cx = start + i * step;
                    paint.setColor(0x66000000); canvas.drawCircle(cx, getHeight() / 2f, r + dp(3), paint);
                    paint.setColor(colors[i]); canvas.drawCircle(cx, getHeight() / 2f, r, paint);
                }
            }
        };
        return view;
    }

    private boolean animationsOn() {
        return android.provider.Settings.Global.getFloat(context.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
    }

    /**
     * Appearance: the interface style (Looks), the colour theme and the Home glow, then the seek
     * bar, the launcher icon and the lock screen.
     */
    private void appearance() {
        host.open("Appearance", "Settings", () -> {
            group("Theme");
            LinearLayout card = menu();
            item(card, sound(SoundIcons.SPARK), PINK, "Style", Looks.active(context).name + " · " + Lang.t("Glass, shapes, layout and fonts"), () -> LookStudio.open(context));
            item(card, palette(), VIOLET, "Colours", Lang.t(ThemeStore.currentName(context)) + " · " + Lang.t("Presets or your own"), swatches(), () -> ThemeStudio.open(context));
            item(card, sound(SoundIcons.GLOW), ORANGE, "Home glow", HomeGlow.summary(context), () -> HomeGlow.page(context, host));
            group("Details");
            LinearLayout more = menu();
            item(more, sound(SoundIcons.WAVE), BLUE, "Seek bar", SeekStudio.summary(), () -> SeekStudio.open(context, this::appearance));
            item(more, appIcon(), 0, "App icon", AppIcons.summary(context), () -> AppIcons.page(context, host));
            item(more, sound(SoundIcons.DEVICE), TEAL, LockScreenPage.TITLE, LockScreenPage.summary(context), () -> LockScreenPage.page(context, host));
        });
    }

    /** The launcher icon currently in use, for the App icon row. */
    private Drawable appIcon() {
        int res = AppIcons.mipmap(context, AppIcons.current(context));
        try { if (res != 0) return context.getDrawable(res); } catch (Exception ignored) { }
        return sound(SoundIcons.GRID);
    }

    private static int blend(int from, int to, float amount) {
        float keep = 1f - amount;
        int r = Math.round(((from >> 16) & 0xff) * keep + ((to >> 16) & 0xff) * amount);
        int g = Math.round(((from >> 8) & 0xff) * keep + ((to >> 8) & 0xff) * amount);
        int b = Math.round((from & 0xff) * keep + (to & 0xff) * amount);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }
    private static int lighten(int color, float amount) { return blend(color, 0xffffffff, amount); }

    /** Fades the home's cards in one after another the first time it is shown. */
    private void reveal() {
        if (revealed) return;
        revealed = true;
        if (android.provider.Settings.Global.getFloat(context.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) return;
        android.view.animation.DecelerateInterpolator ease = new android.view.animation.DecelerateInterpolator(2f);
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            child.setAlpha(0f); child.setTranslationY(dp(10));
            child.animate().alpha(1f).translationY(0f).setStartDelay(i * 30L).setDuration(240).setInterpolator(ease).start();
        }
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

    private String sourcesSummary() {
        try {
            java.util.List<PluginRoutes.SourceRow> rows = PluginRoutes.INSTANCE.sourceRows(context, PluginRoutes.INSTANCE.playbackTier(context));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < rows.size() && i < 2; i++) {
                if (out.length() > 0) out.append(" › ");
                out.append(rows.get(i).getDisplayName());
            }
            if (out.length() > 0) return out.toString();
        } catch (Throwable ignored) { }
        return Lang.t("Playback and download order");
    }
    private LinearLayout menu() {
        LinearLayout section = PlaybackSetupUi.column(context, 0);
        section.setBackground(SoundSettings.shape(context, ThemeStore.map(PlaybackSetupUi.SURFACE), 18));
        section.setClipToOutline(true);
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
        margin.setMargins(dp(12), dp(12), dp(12), 0);
        content.addView(section, margin);
        return section;
    }
    /** The Spotify and Local switches. At least one of them stays on. */
    private void appendMusicSources() {
        com.music.spotui.modes.Modes modes = com.music.spotui.modes.AppModes.ensure(context);
        LinearLayout card = PlaybackSettingsUi.card(context);
        PlaybackSettingsUi.toggle(context, card, "Spotify", "Playlists, likes and Home from Spotify. Turning it off hides them without signing you out.",
                modes.getSpotify(), (button, checked) -> {
                    if (!checked && !com.music.spotui.modes.AppModes.localEnabled(context)) {
                        button.setChecked(true);
                        Lang.toast(context, "At least one music source must stay on.", android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    com.music.spotui.modes.AppModes.setSpotify(context, checked);
                    if (checked && com.music.spotui.data.api.SpotifySession.INSTANCE.spDc(context).isBlank()) {
                        if (dialog != null) dialog.dismiss();
                        try { PlaybackReflect.call(nav, "navigate", "login"); } catch (Exception ignored) { }
                    }
                });
        PlaybackSettingsUi.toggle(context, card, "Local", "Music files on this phone. No account needed.",
                modes.getLocal(), (button, checked) -> {
                    if (!checked && !com.music.spotui.modes.AppModes.spotifyEnabled(context)) {
                        button.setChecked(true);
                        Lang.toast(context, "At least one music source must stay on.", android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    com.music.spotui.modes.AppModes.setLocal(context, checked);
                    if (checked) {
                        com.music.spotui.local.LocalLibraryStore.ensureStarted(context);
                    }
                });
        PlaybackSettingsUi.add(context, content, card);
    }
    /** Layout: how Home, Now Playing and the lyrics screen are arranged. */
    private void layout() {
        host.open("Layout", "Settings", () -> {
            LinearLayout card = menu();
            item(card, sound(SoundIcons.HOME), BLUE, "Home layout", HomeLayout.summary(context), () -> HomeLayout.page(context, host, "Layout"));
            item(card, sound(SoundIcons.CARDS), VIOLET, TuneUi.NOW, NowLayout.custom(context) ? "Custom layout" : "Reorder or hide parts", () -> TuneUi.now(context, host, "Layout"));
            item(card, sound(SoundIcons.LYRICS), PINK, TuneUi.LYRICS, TuneUi.lyricsSummary(context), () -> TuneUi.lyrics(context, host, "Layout"));
        });
    }
    private void controls() {
        host.open("Controls", "Settings", () -> {
            SoundSettings.navRow(context, content, SoundIcons.SWIPE, TuneUi.GESTURES, "Swipes, headset button and notification", () -> TuneUi.gestures(context, host, "Controls"));
            SoundSettings.navRow(context, content, SoundIcons.TABS, TuneUi.NAVIGATION, TuneUi.navigationSummary(context), () -> TuneUi.navigation(context, host, "Controls"));
        });
    }
    private void accounts() {
        host.open("Account", "Settings", () -> {
            group("Music sources");
            appendMusicSources();
            group("Spotify");
            int added = com.music.spotui.accounts.SpotifyAccountPool.addedCount();
            row(content, 29, "Spotify accounts", added == 0 ? "Add accounts so extensions can take turns"
                    : added == 1 ? "1 extra account" : added + " extra accounts",
                    () -> com.music.spotui.accounts.SpotifyAccountsActivity.open(context));
            row(content, 29, "Spotify Sync", ConnectSettingsUi.summary(context), () -> host.open("Spotify Sync", "Account", () -> ConnectSettingsUi.append(context, content)));
            ProviderBridge.current().appendSettings("accounts", context, content);
            group("Library account");
            row(content, "Log out", "Saved downloads stay on this device", () -> Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Log out of Spotify?"), "Your saved downloads stay on this device."), "Cancel", null), "Log out", (dialog, which) -> { dialog.dismiss(); this.dialog.dismiss(); logout.run(); }).show());
        });
    }

    private void playback() {
        host.open("Playback", "Settings", () -> {
            row(content, 25, "Media quality", "Wi-Fi · Mobile data · Lossless", this::quality);
            SoundSettings.navRow(context, content, SoundIcons.CLOUD, TuneUi.SOURCES, TuneUi.sourcesSummary(context), () -> TuneUi.sources(context, host, "Playback"));
            row(content, 30, "Providers", TuneUi.providersSummary(context), () -> providers("Playback"));
            group("Between songs");
            SoundSettings.playback(context, content, host);
            SoundSettings.navRow(context, content, SoundIcons.BLOCK, TuneUi.RULES, TuneUi.rulesSummary(context), () -> TuneUi.rules(context, host, "Playback"));
            LinearLayout card = PlaybackSettingsUi.card(context);
            SharedPreferences prefs = context.getSharedPreferences("settings_prefs", 0);
            toggle(card, prefs, "preload_enabled", "Preload upcoming songs", "Prepare the next queued track in the background.", true);
            PlaybackSettingsUi.toggle(context, card, "Skip unavailable tracks", "Move past songs that have no playable source.",
                    prefs.getBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, true), (button, checked) -> {
                        prefs.edit().putBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, checked).apply();
                        PlaybackTransitionGuard.refresh(context);
                    });
            PlaybackSettingsUi.add(context, content, card);
        });
    }
    private static final String[] QUALITY_VALUES = {"128", "320", "lossless"};
    private static final String[] QUALITY_NAMES = {"Data saver", "High", "Lossless"};
    private static final String[] QUALITY_DETAILS = {"Lower data use", "Up to 320 kbps, depending on provider", "Original lossless audio from a compatible provider"};
    private static boolean requiresLosslessProvider(String value) {
        return "lossless".equals(value);
    }

    private String qualityName(String key) {
        int index = java.util.Arrays.asList(QUALITY_VALUES).indexOf(qualityValue(key));
        return QUALITY_NAMES[index < 0 ? 1 : index];
    }

    private String qualityValue(String key) {
        String played = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
                .getString(key.equals("wifi_quality") ? "stream_quality_wifi" : "stream_quality_cellular", "HIGH");
        if ("LOSSLESS".equals(played)) return "lossless";
        if ("NORMAL".equals(played) || "LOW".equals(played)) return "128";
        return "320";
    }
    private void quality() {
        host.open("Media quality", "Playback", () -> {
            group("Streaming quality");
            row(content, "Wi-Fi quality", qualityName("wifi_quality"), () -> qualityChoices("wifi_quality", "Wi-Fi quality"));
            row(content, "Mobile data quality", qualityName("cell_quality"), () -> qualityChoices("cell_quality", "Mobile data quality"));
            TextView note = PlaybackSettingsUi.text(context, "Applies to your next track. Lossless requires a compatible playback provider. Lossless files are large, so mobile data use goes up.", 13, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            note.setPadding(dp(20), dp(16), dp(20), dp(16)); content.addView(note);
        });
    }
    private void qualityChoices(String key, String heading) {
        host.open(heading, "Media quality", () -> buildQualityChoices(key, heading));
    }
    private void buildQualityChoices(String key, String heading) {
        group("Audio quality");
        String current = qualityValue(key);
        for (int i = 0; i < QUALITY_VALUES.length; i++) {
            final String value = QUALITY_VALUES[i], name = QUALITY_NAMES[i];
            final boolean selected = value.equals(current);
            LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(16), dp(20), dp(16)); row.setMinimumHeight(dp(76));
            LinearLayout labels = PlaybackSetupUi.column(context, 0);
            labels.addView(PlaybackSettingsUi.text(context, name, 16, selected ? 1 : 0, ThemeStore.map(PlaybackSetupUi.TEXT)));
            TextView detail = PlaybackSettingsUi.text(context, QUALITY_DETAILS[i], 12, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            detail.setPadding(0, dp(5), dp(12), 0); labels.addView(detail);
            labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            ImageView mark = icon(14, 24);
            if (selected) mark.setColorFilter(ThemeStore.map(PlaybackSettingsUi.BRAND));
            else {
                android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
                ring.setShape(android.graphics.drawable.GradientDrawable.OVAL); ring.setSize(dp(22), dp(22));
                ring.setStroke(dp(1), ThemeStore.map(PlaybackSetupUi.OUTLINE)); mark.setImageDrawable(ring);
            }
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); row.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
            row.setBackground(ripple()); row.setFocusable(true); row.setSelected(selected); Lang.describe(row, name + (selected ? ", selected" : ""));
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info); info.setClassName("android.widget.RadioButton"); info.setCheckable(true); info.setChecked(selected);
                }
            });
            row.setOnClickListener(view -> {
                if (requiresLosslessProvider(value) && !ProviderBridge.current().available(value, context)) {
                    host.open("Provider required", heading, () -> {
                        group("Connect an audio provider");
                        TextView message = PlaybackSettingsUi.text(context, name + " needs an enabled provider. Enable a provider that supports lossless playback, then choose this quality again.", 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
                        message.setPadding(dp(20), dp(12), dp(20), dp(20)); content.addView(message);
                        row(content, "Manage providers", "Choose a lossless provider", () -> providers("Provider required"));
                        row(content, "Back to quality", heading, this::back);
                    });
                    return;
                }
                context.getSharedPreferences("settings_prefs", 0).edit().putString(key.equals("wifi_quality") ? "stream_quality_wifi" : "stream_quality_cellular",
                        value.equals("128") ? "NORMAL" : requiresLosslessProvider(value) ? "LOSSLESS" : "HIGH").apply();
                qualityChoices(key, heading);
            });
            content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
    }
    private void providers(String parent) {
        host.open("Providers", parent, this::buildProviders);
    }
    private void buildProviders() {
        row(content, "Playback and download order", "Choose which provider is tried first for each quality", () -> {
            if (nav != null) {
                if (dialog != null) dialog.dismiss();
                try { PlaybackReflect.call(nav, "navigate", "extensions?order=true"); return; } catch (Exception ignored) { }
            }
            PluginsActivity.open(context, PluginsActivity.ROUTE_ORDER);
        });
        ProviderBridge.current().appendSettings("audio", context, content);
        ProtectedSettings.append(context, content);
    }
    private void toggle(LinearLayout card, SharedPreferences prefs, String key, String heading, String detail, boolean fallback) {
        PlaybackSettingsUi.toggle(context, card, heading, detail, prefs.getBoolean(key, fallback), (button, checked) -> prefs.edit().putBoolean(key, checked).apply());
    }
    private void storage() {
        host.open("Data and storage", "Settings", this::buildStorage);
    }
    private void buildStorage() {
        SoundSettings.navRow(context, content, SoundIcons.BACKUP, TuneUi.BACKUP, "Save your setup or move it to another phone", () -> TuneUi.backup(context, host, "Data and storage"));
        group("Downloads · Cache");
        ProviderBridge.current().appendSettings("data", context, content);
        LinearLayout card = PlaybackSettingsUi.card(context);
        SharedPreferences prefs = context.getSharedPreferences("settings_prefs", 0);
        toggle(card, prefs, "auto_download_after_play_enabled", "Auto-download after play", "Save tracks using the existing download sources.", false);
        toggle(card, prefs, "spotify_playback_cache_enabled", "Persistent Spotify cache", "Keep the playback cache on disk. Restart to apply.", true);
        PlaybackSettingsUi.add(context, content, card);
        CacheSettingsUi.append(context, content);
        MusicFolder.append(context, content);
    }
    private LinearLayout branding() {
        LinearLayout brand = new LinearLayout(context); brand.setGravity(Gravity.CENTER_VERTICAL); brand.setPadding(dp(20), dp(12), dp(20), dp(2));
        brand.addView(brandImage(52), new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout labels = PlaybackSetupUi.column(context, 0); labels.setPadding(dp(16), 0, 0, 0);
        labels.addView(PlaybackSettingsUi.text(context, "Spotishit", 23, 2, ThemeStore.map(PlaybackSetupUi.TEXT))); labels.addView(attribution());
        brand.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        return brand;
    }
    private void about() {
        page("About");
        content.addView(branding());
        try (java.io.BufferedReader release = new java.io.BufferedReader(new java.io.InputStreamReader(context.getAssets().open("spotishit-release"), java.nio.charset.StandardCharsets.UTF_8))) {
            TextView version = PlaybackSettingsUi.text(context, Lang.t("Version") + " " + release.readLine(), 14, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            version.setPadding(dp(20), 0, dp(20), dp(12)); content.addView(version);
        } catch (java.io.IOException ignored) { }
        row(content, "Website", "obeliskbots.us", () -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://obeliskbots.us/"))));
        row(content, "GitHub", "github.com/obeliskbots", () -> context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/obeliskbots"))));
        row(content, "Share log", "Send recent app activity for troubleshooting", () -> com.music.spotui.diag.DiagnosticLog.share(context));
    }
}
