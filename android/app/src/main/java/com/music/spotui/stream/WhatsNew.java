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
    static final String VERSION = "2.2.0";
    static final String SINCE = "2.1.0";
    static final String SOURCE_URL = "https://github.com/obeliskbots";
    private static final String PREFS = "spotishit_whats_new";
    private static final String SHOWN_VERSION = "shown_version";
    private static final int BG = 0xff182225, SURFACE = 0xff202b2f, RAISED = 0xff2b363a, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, HIGH = 0xffff5364;

    /** The points of the battery card. */
    static final String[] LIGHTER_PERKS = {
        "About 40 % less processor work while music plays on Home",
        "Count plays on Spotify is much lighter: its hidden page is never drawn and no longer loads song videos",
        "Liquid Glass uses one shared blur for the whole bottom bar and lets go of it when the bar hides",
        "Animations and live updates pause whenever you can't see them",
        "Extensions use less memory, and each one's script is loaded once and shared",
        "Widgets, the live wallpaper and background clean-up do much less repeated work",
        "Swipe Spotishit away from your recent apps and it closes completely: the music stops and nothing keeps running"
    };

    /** The points of the lossless card. */
    static final String[] LOSSLESS_PERKS = {
        "Now Playing names the quality in one word with its own glyph, Lossless, Hi-Res Lossless or High quality, next to where the song comes from. A song the check verified carries a seal, and one made from a lossy source a warning and the word Lossy",
        "Downloaded and cached songs show in Spotify green, and each extension in its own colour, which you can change on its store page",
        "Downloads an extension delivers as ALAC are saved as FLAC with exactly the same audio, tags and cover, and are checked like any other FLAC file",
        "The lossless check now also runs on ALAC songs streamed from extensions such as Ak1ra",
        "No more Lossless verified on files where noise or clipping hid a lossy encoder's cut-off, and a song's badge no longer carries over to the next song after a crossfade",
        "Songs that were already checked show their verdict as soon as they start, with no second check",
        "If an extension's stream breaks off mid-song, Spotishit picks the song up again from the same spot instead of going quiet",
        "Songs prepared ahead are spread out over time, so each source gets only a few requests at once"
    };

    /** The points of the Home and setup card. */
    static final String[] HOME_PERKS = {
        "New releases is now a Home block you can move in Customize \u203a Home layout",
        "By default it sits right under Spotify's first row, such as Made for you",
        "Spotify's first row and the rest of its rows are separate blocks, so you can place them apart",
        "First start installs all your extensions at the same time, shown as a grid of progress rings that fits on one screen",
        "A new Cached list in your Library holds every song Spotishit keeps in full, and plays it even with no connection",
        "Music, Podcasts, Audiobooks and Wrapped open at once with what you saw last, and update in place when something changed"
    };

    static final String[][] SECTIONS = {
        {"\uD83E\uDDE9", "Extensions",
            "A clearer Needs your attention card in the store, with each problem shown in full",
            "One Warning dots switch turns the yellow dots for extension problems on or off",
            "Pick the colour an extension's name has in Now Playing on its store page",
            "Install an extension from a file on your phone: Store \u203a Installed \u203a Settings",
            "Browser checks such as Monochrome's run by themselves when they are due, and show a page only when the check needs you",
            "ARCOD's sign-in waits until your new account is ready before it closes",
            "Back from an extension page opened from the sidebar now leads to the store"},
        {"\uD83C\uDFB5", "Playlists",
            "A new playlist page: a large cover, your picture beside your name, and Download and Share side by side",
            "The \u22EE button at the top opens every playlist action, from Share and Add to queue to Make private and Delete playlist",
            "Add, Edit, Name & details, Sort and Select sit in small chips under the playlist, and stay under the top bar as you scroll",
            "Pull down at the top of a playlist or album to find a song; the find bar follows your finger",
            "Select songs to add them to another playlist, queue them or remove them",
            "Add to playlist shows every playlist you can add to, with its song count, where the songs are already saved, Find, Sort and New playlist",
            "Edit playlist removes and reorders songs in one place and opens at once, even on playlists of thousands of songs, and Sort takes the place of the Reorder button",
            "Moves, removals and added songs show on the playlist at once, and are put back with a message if the change can't be saved",
            "Select in Edit playlist moves the checked songs to the top or bottom, or removes them",
            "Edit playlist has undo and redo arrows, as in the official app",
            "The cover follows the songs: after a move, removal or addition it shows the first four albums in playlist order, as in the official app",
            "Add to this playlist suggests songs and lists your Liked Songs and Recently played, with a glass search bar at the bottom",
            "Tap a song's check mark again to take it back out; two songs like each one you add appear under it, and the message after adding has Show",
            "Add to this playlist opens with the keyboard up and searches as fast as Search does, showing only songs that match what you typed",
            "Hold a playlist in Your Library for the same actions as its \u22EE menu, plus Pin and Reorder, in a sheet you can pull up as in the official app",
            "Song, playlist and Now Playing menus share one set of cleaner icons drawn after the official app's",
            "A new name, description or picture shows on the playlist at once, and Make public or private closes Name & details",
            "Name & details changes the picture, name and description, and makes a playlist private or deletes it",
            "The cover folds away as you scroll and the top bar takes on its colours, with one back and one play button",
            "Lists of 100 songs or more have a scroll bar you can drag, which hides after 3 seconds",
            "Liked Songs has the same smaller header and blue gradient as the official app, with Add, Sort and Select",
            "Downloaded and Cached look like playlists too, sort by extension, quality, size and more, show one extension's songs with Filter, and have Select",
            "Playlists open as smoothly as Liked Songs: a visit reuses the saved songs instead of reading the whole playlist again"},
        {"\uD83D\uDEE0\uFE0F", "Fixes and polish",
            "The volume buttons control your music again while Spotishit plays in the background, instead of a Spotify Connect device",
            "Messages such as Added to queue appear just above the player bar, also over sheets and dialogs",
            "Count plays on Spotify skips the ads between songs, and an ad that still comes can no longer hold it up, so songs you play online are counted right away instead of being left to Spotify Catchup",
            "Songs you play faster or slower, from 0.5x to 2x, are counted on Spotify as they play instead of being left to Spotify Catchup",
            "Spotify Catchup no longer stops a play because of a reading from another Spotify app that was a few seconds old, and keeps nothing the hidden page already played",
            "A cleaner Spotify Catchup page: a new All caught up look, only your last few sent plays, and its own Leave out advertisements switch",
            "Shuffle covers the whole list, even very long playlists, and Shuffle again reshuffles the queue",
            "Play on a shuffled playlist, album or Liked Songs starts at a random song",
            "Offline mode moves past songs that aren't saved instead of waiting on them",
            "Data and storage shows what uses space at a glance, and the storage limit has its own page where you can type any size",
            "A 1 GB storage limit picked in 2.1 is 1 GB again instead of 1.1 GB, and the limit is kept with a little room to spare",
            "Replay's settings moved to Settings \u203a Account",
            "Join the Spotishit Discord from Settings \u203a About",
            "A more compact sidebar and new Glass filter chips on Home",
            "On TV, the lyrics screen's background is much cheaper to draw, so lyrics move more smoothly",
            "Fixed web playback that could stay off after an update",
            "Fixed a memory leak after signing in to Spotify"},
        {"\u2728", "In case you missed 2.1",
            "Spotify Catchup: plays made offline are sent to Spotify when you are back online",
            "Real lossless FLAC and ALAC playback and downloads, checked as they play",
            "A new extension store with Ak1ra, Cyan, ARCOD, Monochrome and more",
            "Android Auto rebuilt for the car"},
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
        // On tablets and unfolded phones the page keeps a readable width, centred in the window.
        LinearLayout root = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int most = dp(720);
                if (MeasureSpec.getSize(widthSpec) > most) widthSpec = MeasureSpec.makeMeasureSpec(most, MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));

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
        body.addView(text("Since v" + SINCE + ": a much lighter app on your battery, a Home you can arrange around New releases, steadier lossless playback and a faster first start. Here are the highlights.", 15, regular, c(ThemeStore.map(TEXT2))), margins(-1, -2, 0, 10, 0, 8));

        body.addView(lighter(), margins(-1, -2, 0, 18, 0, 0));
        body.addView(lossless(), margins(-1, -2, 0, 12, 0, 0));
        body.addView(home(), margins(-1, -2, 0, 12, 0, 0));
        for (String[] section : SECTIONS) body.addView(card(section), margins(-1, -2, 0, 12, 0, 0));
        body.addView(text("Thanks for using Spotishit 💜", 14, regular, c(ThemeStore.map(TEXT2))), margins(-2, -2, 0, 24, 0, 4));
        ((LinearLayout.LayoutParams) body.getChildAt(body.getChildCount() - 1).getLayoutParams()).gravity = Gravity.CENTER_HORIZONTAL;

        LinearLayout bar = column();
        bar.setPadding(dp(20), dp(12), dp(20), dp(16));
        bar.setBackgroundColor(c(ThemeStore.map(BG)));
        bar.setElevation(dp(8));
        boolean christmas = christmasSeason();
        bar.addView(pill(christmas ? "Next 🎄" : "Let's go 🚀", c(ThemeStore.map(HIGH)), 0xffffffff, () -> {
            dialog.dismiss();
            if (christmas) christmas();
        }), new LinearLayout.LayoutParams(-1, -2));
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

    private View lighter() {
        LinearLayout card = hero(new int[] {0xff0f3a2c, 0xff145a40, 0xff1d3a5a}, "\uD83D\uDD0B BATTERY", "The focus of this update",
                "Lighter on your battery", "Spotishit now does far less work while it plays, most of all with the screen on.");
        for (String perk : LIGHTER_PERKS) bullet(card, perk, 0xffa8f0d8, 0xf0ffffff, 10);
        return card;
    }

    private View lossless() {
        LinearLayout card = hero(new int[] {0xff3a2a08, 0xff5a3a10, 0xff2a1a40}, "\uD83D\uDC8E LOSSLESS", "Steadier and more honest",
                "Lossless, at a glance", "A clean quality badge, more lossless songs checked, stricter verdicts, and a broken stream no longer ends the song.");
        for (String perk : LOSSLESS_PERKS) bullet(card, perk, 0xffffe08a, 0xf0ffffff, 10);
        return card;
    }

    private View home() {
        LinearLayout card = hero(new int[] {0xff2c1a78, 0xff5a2a86, 0xff8a2c5c}, "\uD83C\uDFE0 HOME", "Your Home, your order",
                "New releases where you want them", "Arrange Home around what matters to you, play cached songs offline, and get set up faster.");
        for (String perk : HOME_PERKS) bullet(card, perk, 0xffd8ccff, 0xf0ffffff, 10);
        TextView how = text("Arrange it: Customize \u203a Home layout", 13.5f, bold, 0xffffffff);
        how.setPadding(dp(14), dp(12), dp(14), dp(12));
        how.setBackground(shape(0x33ffffff, 16));
        card.addView(how, margins(-1, -2, 0, 16, 0, 0));
        return card;
    }

    /** True from 1 to 30 December, when the Christmas look is shown (see Vibes.holiday). */
    static boolean christmasSeason() {
        try {
            return "Christmas".equals(com.music.spotui.vibes.Vibes.INSTANCE.holidayName());
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * The second page, shown after the release notes in December: it introduces the Christmas look
     * (fairy lights along the top and snow on the player bar) and opens the Customize editor.
     */
    private void christmas() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Dialog page = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        FrameLayout frame = new FrameLayout(activity);
        GradientDrawable night = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xff0b1d2e, 0xff123a2a, 0xff3a0f16});
        frame.setBackground(night);
        LinearLayout body = column();
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(28), dp(28), dp(28), dp(24));
        frame.addView(body, new FrameLayout.LayoutParams(Math.min(dp(560), activity.getResources().getDisplayMetrics().widthPixels), -1, Gravity.CENTER_HORIZONTAL));

        LinearLayout middle = column();
        middle.setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        middle.addView(new View(activity), new LinearLayout.LayoutParams(-1, 0, 1));
        TextView tree = text("🎄", 72, regular, 0xffffffff);
        tree.setGravity(Gravity.CENTER);
        middle.addView(tree, new LinearLayout.LayoutParams(-2, -2));
        TextView title = text("Merry Christmas!", 34, heavy, 0xffffffff);
        title.setGravity(Gravity.CENTER);
        middle.addView(title, margins(-1, -2, 0, 18, 0, 0));
        TextView line = text("Our new Christmas look is here ❄️", 18, bold, 0xffffe08a);
        line.setGravity(Gravity.CENTER);
        middle.addView(line, margins(-1, -2, 0, 10, 0, 0));
        TextView pitch = text("Fairy lights hang along the top of the app and snow settles on the player bar, all through December. "
                + "Want falling snow, baubles or icicles, or your own colours? You can change your theme any time in the appearance editor.", 15, regular, 0xe6ffffff);
        pitch.setGravity(Gravity.CENTER);
        middle.addView(pitch, margins(-1, -2, 0, 14, 0, 0));
        middle.addView(new View(activity), new LinearLayout.LayoutParams(-1, 0, 1));

        body.addView(pill("✨  Open the appearance editor", 0xffffffff, 0xff123a2a, () -> {
            page.dismiss();
            try {
                com.music.spotui.vibes.VibeStudioActivity.open(activity, "decorations");
            } catch (Throwable error) {
                Log.w("WhatsNew", "editor unavailable " + error);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
        TextView later = text("Maybe later", 15, bold, 0xccffffff);
        later.setGravity(Gravity.CENTER);
        later.setMinHeight(dp(48));
        later.setFocusable(true);
        later.setOnClickListener(v -> page.dismiss());
        body.addView(later, margins(-1, -2, 0, 6, 0, 0));

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        page.setContentView(frame);
        page.show();
        page.getWindow().setLayout(-1, -1);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(page.getWindow(), false);
        page.getWindow().setStatusBarColor(0xff0b1d2e);
        page.getWindow().setNavigationBarColor(0xff3a0f16);
        page.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        frame.requestApplyInsets();
        for (int i = 0; i < middle.getChildCount(); i++) {
            View child = middle.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(18));
            child.animate().alpha(1f).translationY(0f).setStartDelay(90L * i).setDuration(380).start();
        }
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
}
