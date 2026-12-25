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
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.ui.drive.DriveActivity;
import com.music.spotui.update.ReleaseNotesKt;
import com.music.spotui.vibes.Vibes;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The full-screen pages the app opens by itself, at most one for each start: the notes of this
 * release after an update, then in December the Christmas look, then the offer of Google Drive.
 * Each one stays due until the listener closes it.
 */
public final class WhatsNew {
    static final String VERSION = "2.3.0";
    private static final String PREFS = "spotishit_whats_new";
    private static final String SHOWN_VERSION = "shown_version";
    private static final String CHRISTMAS_DUE = "christmas_due";

    private final Activity activity;
    private final Typeface regular, bold, heavy;

    /** Whether the listener closed one of the pages since the app was started; the others wait for the next start. */
    private static boolean closedOne;

    /** The name of today's holiday. */
    static Supplier<String> holiday = Vibes.INSTANCE::holidayName;

    private WhatsNew(Activity a) {
        activity = a;
        regular = PlaybackSettingsUi.font(a, 0);
        bold = PlaybackSettingsUi.font(a, 1);
        heavy = PlaybackSettingsUi.font(a, 2);
    }

    /** Opens the page that is due at this start. A window that is made anew ([state] is kept) is no new start. */
    public static void launched(Activity activity, Bundle state) {
        if (state == null) closedOne = false;
        show(activity);
    }

    /** Opens the page that is due, once the language is chosen: its page would lie under this one. */
    public static void show(Activity activity) {
        if (closedOne || !Lang.chosen(activity)) return;
        if (notesDue(activity)) {
            openSoon(activity, WhatsNew::notesDue, WhatsNew::openNotes);
        } else if (christmasDue(activity)) {
            openSoon(activity, WhatsNew::christmasDue, WhatsNew::openChristmas);
        } else {
            DriveActivity.introduce(activity);
        }
    }

    /** Whether this start opens one of the pages. */
    static boolean pageDue(Context context) {
        return !closedOne && (notesDue(context) || christmasDue(context) || DriveActivity.introDue(context));
    }

    /** Whether the notes of this release were not shown yet. */
    static boolean notesDue(Context context) {
        return !VERSION.equals(prefs(context).getString(SHOWN_VERSION, null));
    }

    /** Whether the Christmas look is still to be introduced: once after each release that was new in December. */
    static boolean christmasDue(Context context) {
        return prefs(context).getBoolean(CHRISTMAS_DUE, false) && christmasSeason();
    }

    /** Records that the notes of this release were closed, or are of no use because the app was just installed. */
    public static void markNotesShown(Context context) {
        prefs(context).edit().putString(SHOWN_VERSION, VERSION).putBoolean(CHRISTMAS_DUE, christmasSeason()).apply();
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, 0); }

    /** Opens a page over the first screen of the app, after that was seen for a moment. */
    private static void openSoon(Activity activity, Predicate<Activity> due, Consumer<WhatsNew> open) {
        activity.getWindow().getDecorView().postDelayed(() -> {
            try {
                if (activity.isFinishing() || activity.isDestroyed() || !due.test(activity)) return;
                open.accept(new WhatsNew(activity));
            } catch (Throwable error) {
                Log.w("WhatsNew", "unavailable " + error);
            }
        }, 700);
    }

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

    private LinearLayout.LayoutParams margins(int w, int h, int start, int t, int end, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(0, dp(t), 0, dp(b));
        p.setMarginStart(dp(start));
        p.setMarginEnd(dp(end));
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

    private void openNotes() {
        // The notes count as shown once they are closed. A window that is made anew, for example
        // for another text size, takes its dialogs with it without closing them; the next one
        // shows the notes again.
        Dialog dialog = ReleaseNotesKt.openReleaseNotes(activity, VERSION, () -> {
            closedOne = true;
            markNotesShown(activity);
        });
        dialog.getWindow().setWindowAnimations(com.music.spotui.ui.motion.WindowMotion.zoom(activity));
    }

    /** True from 1 to 30 December, when the Christmas look is shown (see Vibes.holiday). */
    static boolean christmasSeason() {
        try {
            return "Christmas".equals(holiday.get());
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * Introduces the Christmas look (fairy lights along the top and snow on the player bar) and
     * opens the Customize editor.
     */
    private void openChristmas() {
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

        page.setOnDismissListener(closed -> {
            closedOne = true;
            prefs(activity).edit().remove(CHRISTMAS_DUE).apply();
        });
        body.addView(pill("✨  Open the appearance editor", 0xffffffff, 0xff123a2a, () -> {
            page.dismiss();
            try {
                com.music.spotui.vibes.Customize.open(activity, "decorations");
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
        page.getWindow().setWindowAnimations(com.music.spotui.ui.motion.WindowMotion.zoom(activity));
        frame.requestApplyInsets();
        for (int i = 0; i < middle.getChildCount(); i++) {
            View child = middle.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(18));
            child.animate().alpha(1f).translationY(0f).setStartDelay(90L * i).setDuration(380).start();
        }
    }
}
