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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shows the notes for this release once as a full-screen themed page. */
public final class WhatsNew {
    static final String VERSION = "2.0.1";
    static final String SINCE = "1.8.739";
    static final String SOURCE_URL = "https://github.com/obeliskbots";
    private static final String PREFS = "spotishit_whats_new";
    private static final String SHOWN_VERSION = "shown_version";
    private static final int BG = 0xff182225, SURFACE = 0xff202b2f, RAISED = 0xff2b363a, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, HIGH = 0xffff5364;

    static final String[] ORPHEON_PERKS = {
        "Install any Orpheon extension from its GitHub, GitLab or Codeberg address, or from a .zip file",
        "Orpheon extensions sit in Settings → Extensions next to every other extension",
        "Put them anywhere in your play and download order, or pin one to a song",
        "Their settings and sign-in pages work inside Spotishit",
        "Lossless FLAC from Orpheon sources is checked against the song before it plays",
        "Orpheon extensions sync to Spotishit TV with everything else"
    };

    static final String[] OPEN_PERKS = {
        "Rebuilt from the ground up as one readable source project instead of a patched app",
        "Every line of code is public under the AGPL-3.0 licence, so anyone can read, build and improve it",
        "Faster to start, lighter on memory and easier to keep working",
        "Extensions are separate apps with their own sandbox, and you choose which ones to install"
    };

    static final String[] TV_PERKS = {
        "A full Android TV app with Home, Search, your library, lyrics and a big-screen Now Playing",
        "Link your phone with a QR code or a 6-digit code over your Wi-Fi",
        "Cast from your phone: the TV plays, the phone is the remote",
        "Your phone can stream to the TV with its own sources, so the TV needs no setup",
        "Shuffle, smart shuffle, repeat, themes, extensions and play order stay in sync"
    };

    static final String[][] SECTIONS = {
        {"🎙️", "DJ voice is back in 2.0.1",
            "The DJ speaks with your phone's voice again, with no download needed",
            "Download the KittenTTS 2 Pico voice in DJ settings for the on-device DJ voices"},
        {"⚡", "Instant playback",
            "Smart Cache keeps the songs you play most ready to start, up to 5 GB by default",
            "The next song, your queue and the rows on screen are prepared ahead of time",
            "Skipping to a prepared song is instant, even in the middle of a track",
            "Cached songs start immediately after a restart",
            "Liked Songs and your favourite playlists are warmed in the background on Wi-Fi",
            "Extensions are asked in parallel, so one slow source no longer holds up the next"},
        {"📶", "Offline and weak connections",
            "Home, Your Library, Liked Songs and saved playlists open without a connection",
            "Songs you can't play offline are dimmed, so you know what will work",
            "A small status pill shows offline, weak connection and back online",
            "Playback waits for the connection and resumes on its own, or you can cancel",
            "Weak connections prefer songs you already have"},
        {"👥", "Spotify accounts",
            "Add more Spotify accounts in Settings → Account → Spotify accounts",
            "Each account shows its own name and profile picture",
            "Keep your main account out of background work if you prefer",
            "With extra accounts, more of your library can be prepared ahead"},
        {"⚙️", "A new Settings",
            "Settings fits on one screen, with large tiles for every area",
            "Make it yours: a step-by-step guide to style, colours, seek bar, Home glow and app icon",
            "Themes, Looks and colours now live together",
            "Settings remembers where you were when you come back",
            "A new profile sidebar with your account, shortcuts and Spotishit TV"},
        {"📚", "Your Library",
            "Drag to reorder your library in list or grid view, and reset it any time",
            "Pin, reorder, hide and show items from the Pinned row",
            "Compact rows fit more of your library on screen",
            "Downloads has a fresh look and shows its covers even offline",
            "Deleting a playlist shows a clear confirmation"},
        {"➕", "Create",
            "A new create sheet: start a playlist or an AI playlist from the + button",
            "AI playlists: describe a mood, review the songs, remove any, ask for changes and save",
            "AI playlists mix songs you love with new finds and never repeat an artist back to back",
            "Creating a playlist works reliably again"},
        {"🎚️", "DJ",
            "A redesigned DJ with a vibe grid and one Start and Stop button",
            "Fine-tune energy, mood and familiar versus new",
            "Separate pages for mixing, voice and AI connection",
            "Better tempo, energy and album spacing between songs"},
        {"🔁", "Playback",
            "Repeat once or repeat on for the song that's playing",
            "A new queue sheet: Next in queue and Next from, drag to reorder, select to remove",
            "Shuffle, repeat and the sleep timer are one tap away from the queue",
            "Speed, pitch and effects can follow one song, one playlist or all music",
            "Speed and pitch apply before a song starts, with no jump",
            "Crossfades between songs are smoother and more reliable",
            "Spotishit checks that a song is the right recording and skips wrong versions",
            "Skip unavailable tracks moves past songs that can't play"},
        {"🔒", "Lock screen",
            "Lock screen lyrics: a live wallpaper with the current line, lit word by word",
            "The glow takes its colour from the album cover",
            "Style it: size, rows, alignment, timing, glow and darkening, with a preview",
            "Your own wallpaper comes back when the music stops",
            "Album covers on the lock screen load more reliably after a skip"},
        {"🏠", "Home",
            "Home glow: pick one of six colours or mix your own",
            "Covers you've seen before appear instantly, without a loading shimmer",
            "The filter row stays pinned while you scroll",
            "Smoother scrolling on every phone"},
        {"🔍", "Search",
            "Recent searches show their titles and artwork",
            "Back closes Search the way you expect",
            "Search stays clear of the mini player"},
        {"🖼️", "App icon",
            "Seven launcher icons with a crisp new design that fits every icon shape",
            "Themed icons on Android 13 and later",
            "Spotishit works as an icon pack in your launcher's icon themes"},
        {"🔗", "Spotify",
            "Your plays can count on Spotify: Settings → Account → Spotify Sync",
            "Spotify Connect follows Spotishit after a crossfade",
            "Picking a song from another Spotify app plays it in Spotishit"},
        {"🧩", "Extensions",
            "A debug console for every extension: Settings → Extensions → choose one",
            "See each extension's requests and results, test it with the current song and share a report",
            "Extensions that pause for a while are skipped until they are ready again"},
        {"🔋", "Speed and battery",
            "Starts in about half the time on older phones",
            "Uses less battery while playing in the background",
            "Uses less memory, with the screen on and off",
            "Lighter on low-end phones, with smoother Now Playing and lyrics"},
    };

    static final String[] AUTO_STEPS = {
        "Open Android Auto settings on your phone and tap Version 10 times",
        "Tap ⋮ → Developer settings and turn on Unknown sources",
        "Connect to your car and pick Spotishit from the app list"
    };

    private final Activity activity;
    private final Typeface regular, bold, heavy;
    private Dialog dialog;

    private WhatsNew(Activity a) {
        activity = a;
        regular = PlaybackSettingsUi.font(a, 0);
        bold = PlaybackSettingsUi.font(a, 1);
        heavy = PlaybackSettingsUi.font(a, 2);
    }

    static boolean due(Context context) {
        return !VERSION.equals(context.getSharedPreferences(PREFS, 0).getString(SHOWN_VERSION, null));
    }

    public static void show(Activity activity) {
        try {
            if (!due(activity)) return;
            activity.getWindow().getDecorView().postDelayed(() -> {
                try {
                    if (activity.isFinishing() || activity.isDestroyed() || !due(activity)) return;
                    new WhatsNew(activity).open();
                    activity.getSharedPreferences(PREFS, 0).edit().putString(SHOWN_VERSION, VERSION).apply();
                } catch (Throwable error) {
                    Log.w("WhatsNew", "unavailable " + error);
                }
            }, 700);
        } catch (Throwable error) {
            Log.w("WhatsNew", "unavailable " + error);
        }
    }

    private int c(int color) { return ThemeStore.map(color); }
    private int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private TextView text(String value, float size, Typeface face, int color) {
        TextView view = new TextView(activity);
        Lang.setText(view, value);
        view.setTextSize(size);
        view.setTypeface(face);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    private GradientDrawable shape(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(activity);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams margins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private TextView pill(String label, int fill, int ink, Runnable click) {
        TextView view = text(label, 16, bold, ink);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(52));
        view.setPadding(dp(20), 0, dp(20), 0);
        view.setFocusable(true);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape(fill, 26), null));
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private void bullet(LinearLayout parent, String line, int dot, int ink, int top) {
        LinearLayout row = new LinearLayout(activity);
        TextView mark = text("•", 15, bold, dot);
        row.addView(mark, margins(dp(7), -2, 0, 0, 8, 0));
        row.addView(text(line, 14.5f, regular, ink), new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row, margins(-1, -2, 0, top, 0, 0));
    }

    private void open() {
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackgroundColor(c(ThemeStore.map(BG)));
        LinearLayout root = column();
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(dp(20), dp(28), dp(20), dp(24));
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView tag = text("Spotishit " + VERSION, 12.5f, bold, c(ThemeStore.map(HIGH)));
        tag.setPadding(dp(12), dp(6), dp(12), dp(6));
        tag.setBackground(shape((c(ThemeStore.map(HIGH)) & 0x00ffffff) | 0x26000000, 14));
        LinearLayout.LayoutParams tagSize = new LinearLayout.LayoutParams(-2, -2);
        body.addView(tag, tagSize);
        body.addView(text("What's new 🎉", 32, heavy, c(ThemeStore.map(TEXT))), margins(-1, -2, 0, 16, 0, 0));
        body.addView(text("Hundreds of changes since v" + SINCE + ". Here are the highlights.", 15, regular, c(ThemeStore.map(TEXT2))), margins(-1, -2, 0, 10, 0, 8));

        body.addView(orpheon(), margins(-1, -2, 0, 18, 0, 0));
        body.addView(openSource(), margins(-1, -2, 0, 12, 0, 0));
        body.addView(tv(), margins(-1, -2, 0, 12, 0, 0));
        for (String[] section : SECTIONS) body.addView(card(section), margins(-1, -2, 0, 12, 0, 0));
        body.addView(auto(), margins(-1, -2, 0, 12, 0, 0));
        body.addView(text("Thanks for using Spotishit 💜", 14, regular, c(ThemeStore.map(TEXT2))), margins(-2, -2, 0, 24, 0, 4));
        ((LinearLayout.LayoutParams) body.getChildAt(body.getChildCount() - 1).getLayoutParams()).gravity = Gravity.CENTER_HORIZONTAL;

        LinearLayout bar = column();
        bar.setPadding(dp(20), dp(12), dp(20), dp(16));
        bar.setBackgroundColor(c(ThemeStore.map(BG)));
        bar.setElevation(dp(8));
        bar.addView(pill("Let's go 🚀", c(ThemeStore.map(HIGH)), 0xffffffff, () -> dialog.dismiss()), new LinearLayout.LayoutParams(-1, -2));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        dialog.setContentView(frame);
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(dialog.getWindow(), false);
        dialog.getWindow().setStatusBarColor(c(ThemeStore.map(BG)));
        dialog.getWindow().setNavigationBarColor(c(ThemeStore.map(BG)));
        dialog.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        frame.requestApplyInsets();
        for (int i = 0; i < body.getChildCount(); i++) {
            View child = body.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(18));
            child.animate().alpha(1f).translationY(0f).setStartDelay(60L * Math.min(i, 8)).setDuration(320).start();
        }
    }

    private LinearLayout hero(int[] glow, String badge, String hype, String title, String pitch) {
        LinearLayout card = column();
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR, glow);
        fill.setCornerRadius(dp(24));
        card.setBackground(fill);
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tag = text(badge, 11.5f, bold, 0xff2a1530);
        tag.setPadding(dp(10), dp(5), dp(10), dp(5));
        tag.setBackground(shape(0xffffd2e6, 12));
        head.addView(tag, new LinearLayout.LayoutParams(-2, -2));
        head.addView(text(hype, 12.5f, bold, 0xccffffff), margins(-2, -2, 10, 0, 0, 0));
        card.addView(head);
        card.addView(text(title, 24, heavy, 0xffffffff), margins(-1, -2, 0, 14, 0, 0));
        card.addView(text(pitch, 15, regular, 0xe6ffffff), margins(-1, -2, 0, 8, 0, 4));
        return card;
    }

    private View orpheon() {
        LinearLayout card = hero(new int[] {0xff3a1450, 0xff5a1a5e, 0xff7a2a48}, "🧩 ORPHEON", "Works with Orpheon extensions",
                "Orpheon extensions, built in", "Spotishit now runs Orpheon extensions. Bring the sources you already use, or try new ones from the Orpheon community.");
        for (String perk : ORPHEON_PERKS) bullet(card, perk, 0xffffd2e6, 0xf0ffffff, 10);
        TextView how = text("Add one: Settings → Extensions → Install Orpheon extension", 13.5f, bold, 0xffffffff);
        how.setPadding(dp(14), dp(12), dp(14), dp(12));
        how.setBackground(shape(0x33ffffff, 16));
        card.addView(how, margins(-1, -2, 0, 16, 0, 0));
        return card;
    }

    private View openSource() {
        LinearLayout card = hero(new int[] {0xff10302a, 0xff154038, 0xff1d3a5a}, "💚 OPEN SOURCE", "The biggest update yet",
                "Spotishit is open source", "Version 2.0 is a complete rebuild, and its source code is now public for everyone.");
        for (String perk : OPEN_PERKS) bullet(card, perk, 0xffa8f0d8, 0xf0ffffff, 10);
        card.addView(pill("⭐  Spotishit on GitHub", 0xffffffff, 0xff10302a, () -> {
            try {
                activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(SOURCE_URL)));
            } catch (Throwable error) {
                Log.w("WhatsNew", "no browser " + error);
            }
        }), margins(-1, -2, 0, 20, 0, 0));
        return card;
    }

    private View tv() {
        LinearLayout card = hero(new int[] {0xff3a1018, 0xff4a1420, 0xff2a1a40}, "📺 NEW", "Phone and TV, together",
                "Spotishit TV", "Spotishit now runs on Android TV, and your phone can cast to it.");
        for (String perk : TV_PERKS) bullet(card, perk, 0xffffb3bb, 0xf0ffffff, 10);
        TextView how = text("Link a TV: open the profile menu → Spotishit TV", 13.5f, bold, 0xffffffff);
        how.setPadding(dp(14), dp(12), dp(14), dp(12));
        how.setBackground(shape(0x33ffffff, 16));
        card.addView(how, margins(-1, -2, 0, 16, 0, 0));
        return card;
    }

    private LinearLayout titled(String emoji, String title) {
        LinearLayout card = column();
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(shape(c(ThemeStore.map(SURFACE)), 22));
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text(emoji, 20, regular, c(ThemeStore.map(TEXT)));
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(shape(c(ThemeStore.map(RAISED)), 14));
        head.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
        head.addView(text(title, 17, bold, c(ThemeStore.map(TEXT))), margins(0, -2, 14, 0, 0, 0));
        ((LinearLayout.LayoutParams) head.getChildAt(1).getLayoutParams()).weight = 1;
        card.addView(head);
        return card;
    }

    private View card(String[] section) {
        LinearLayout card = titled(section[0], section[1]);
        for (int i = 2; i < section.length; i++) bullet(card, section[i], c(ThemeStore.map(HIGH)), c(ThemeStore.map(TEXT2)), i == 2 ? 14 : 8);
        return card;
    }

    private View auto() {
        LinearLayout card = titled("🚗", "Android Auto");
        card.addView(text("Take Spotishit on the road: your music and controls on the car screen.", 14.5f, regular, c(ThemeStore.map(TEXT2))), margins(-1, -2, 0, 14, 0, 4));
        card.addView(text("Android Auto hides apps that aren't from the Play Store, so turn this on once:", 13.5f, regular, c(ThemeStore.map(TEXT2))), margins(-1, -2, 0, 8, 0, 2));
        for (int i = 0; i < AUTO_STEPS.length; i++) {
            LinearLayout row = new LinearLayout(activity);
            TextView number = text(String.valueOf(i + 1), 12.5f, bold, 0xffffffff);
            number.setGravity(Gravity.CENTER);
            number.setBackground(shape(c(ThemeStore.map(HIGH)), 11));
            row.addView(number, new LinearLayout.LayoutParams(dp(22), dp(22)));
            row.addView(text(AUTO_STEPS[i], 14, regular, c(ThemeStore.map(TEXT))), margins(0, -2, 12, 2, 0, 0));
            ((LinearLayout.LayoutParams) row.getChildAt(1).getLayoutParams()).weight = 1;
            card.addView(row, margins(-1, -2, 0, 10, 0, 0));
        }
        return card;
    }
}
