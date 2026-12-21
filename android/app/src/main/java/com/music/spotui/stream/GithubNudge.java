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

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.Random;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function3;

/**
 * The Home cards that invite the listener to support the project. The first, after 15 to 20
 * launches, asks them to follow it on GitHub. Once that card has been closed or used, a second
 * card asks them, 50 to 60 launches later, to join the project's Discord server. Each card shows
 * until it is closed or its button is used, and is not shown again afterwards. Neither card shows
 * on a launch that opens What's New.
 */
public final class GithubNudge {
    static final String URL = "https://github.com/obeliskbots";
    static final String DISCORD_URL = "https://discord.gg/x6yjKV4Ux9";
    static final String PREFS = "spotishit_github_nudge";
    static final int MIN_OPENS = 15;
    static final int MAX_OPENS = 20;
    /** Launches counted after the GitHub card closes before the Discord card shows. */
    static final int DISCORD_MIN_OPENS = 50;
    static final int DISCORD_MAX_OPENS = 60;
    /** The card that is due: none, the GitHub card or the Discord card. */
    static final int NONE = 0, GITHUB = 1, DISCORD = 2;
    /** Discord's brand colour, used for the Discord card's accent and button in every theme. */
    static final int DISCORD_BLURPLE = 0xff5865f2;
    static final long REVEAL_DELAY = 650;
    static final long REVEAL = 520;
    static final long HIDE = 380;
    private static final int SURFACE = 0xff202b2f, RAISED = 0xff2b363a, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, HIGH = 0xffff5364;
    private static volatile Context app;
    private static volatile boolean quiet;
    /** The card whose entrance has already played in this process, so it is not replayed on scroll. */
    private static int revealedStage = NONE;

    private GithubNudge() { }

    static boolean due(int opens, int threshold, boolean done) { return !done && threshold > 0 && opens >= threshold; }

    static int threshold(Random random) { return MIN_OPENS + random.nextInt(MAX_OPENS - MIN_OPENS + 1); }

    static int discordThreshold(Random random) {
        return DISCORD_MIN_OPENS + random.nextInt(DISCORD_MAX_OPENS - DISCORD_MIN_OPENS + 1);
    }

    /**
     * Picks the card that is due. The Discord card is considered only after the GitHub card is done,
     * and its launches are counted from that point.
     */
    static int stage(int opens, int threshold, boolean done, int discordOpens, int discordThreshold, boolean discordDone) {
        if (!done) return due(opens, threshold, false) ? GITHUB : NONE;
        return due(discordOpens, discordThreshold, discordDone) ? DISCORD : NONE;
    }

    static int ink(int fill) {
        double l = (0.2126 * ((fill >> 16) & 255) + 0.7152 * ((fill >> 8) & 255) + 0.0722 * (fill & 255)) / 255.0;
        return l > 0.62 ? 0xff101418 : 0xffffffff;
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, 0); }

    public static void launched(Activity activity, Bundle state) {
        try {
            app = activity.getApplicationContext();
            if (state != null) return;
            SharedPreferences prefs = prefs(activity);
            boolean githubDone = prefs.getBoolean("done", false);
            if (githubDone && prefs.getBoolean("discord_done", false)) return;
            quiet = WhatsNew.due(activity);
            // Launches count toward the GitHub card until it is done, then toward the Discord card.
            String opensKey = githubDone ? "discord_opens" : "opens";
            String thresholdKey = githubDone ? "discord_threshold" : "threshold";
            SharedPreferences.Editor edit = prefs.edit().putInt(opensKey, prefs.getInt(opensKey, 0) + 1);
            if (prefs.getInt(thresholdKey, 0) <= 0) {
                edit.putInt(thresholdKey, githubDone ? discordThreshold(new Random()) : threshold(new Random()));
            }
            edit.apply();
        } catch (Throwable error) {
            Log.w("GithubNudge", "count failed " + error);
        }
    }

    static int stage(Context c) {
        SharedPreferences prefs = prefs(c);
        return stage(prefs.getInt("opens", 0), prefs.getInt("threshold", 0), prefs.getBoolean("done", false),
                prefs.getInt("discord_opens", 0), prefs.getInt("discord_threshold", 0), prefs.getBoolean("discord_done", false));
    }

    private static Object unit() {
        return kotlin.Unit.INSTANCE;
    }

    private static Object stat(String type, String name, Object... args) throws Exception {
        for (Method method : Class.forName(type).getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == args.length) {
                try { return method.invoke(null, args); } catch (IllegalArgumentException ignored) { }
            }
        }
        throw new NoSuchMethodException(type + "." + name);
    }

    public static void item(Object scope) {
        Context c = app;
        if (scope == null || c == null || quiet) return;
        try {
            final int stage = stage(c);
            if (stage == NONE) return;
            final Function1<Object, Object> factory = new Function1<Object, Object>() {
                @Override public Object invoke(Object context) { return build((Context) context, stage); }
            };
            final Function1<Object, Object> update = new Function1<Object, Object>() {
                @Override public Object invoke(Object view) { return unit(); }
            };
            Object companion = Class.forName("androidx.compose.ui.Modifier").getField("Companion").get(null);
            final Object fill = stat("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", companion, 0f, 1, null);
            Method found = null;
            for (Method m : Class.forName("androidx.compose.ui.viewinterop.AndroidView_androidKt").getMethods()) {
                if (m.getName().equals("AndroidView") && m.getParameterTypes().length == 6) found = m;
            }
            if (found == null) return;
            final Method view = found;
            Function3<Object, Object, Object, Object> content = new Function3<Object, Object, Object, Object>() {
                @Override public Object invoke(Object itemScope, Object composer, Object changed) {
                    try { view.invoke(null, factory, fill, update, composer, 0, 0); } catch (Throwable error) { throw new RuntimeException(error); }
                    return unit();
                }
            };
            Method item = Class.forName("androidx.compose.foundation.lazy.LazyListScope")
                    .getMethod("item", Object.class, Object.class, Class.forName("kotlin.jvm.functions.Function3"));
            item.invoke(scope, stage == DISCORD ? "spotishit-discord-nudge" : "spotishit-github-nudge", null, content);
        } catch (Throwable error) {
            Log.w("GithubNudge", "item failed " + error);
        }
    }

    static View build(Context context, int stage) {
        if (stage == NONE || stage(context) != stage) {
            View empty = new View(context);
            empty.setVisibility(View.GONE);
            return empty;
        }
        return new Card(context, stage).root;
    }

    static final class Reveal extends FrameLayout {
        float progress;

        Reveal(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            setMeasuredDimension(getMeasuredWidth(), Math.round(getMeasuredHeight() * progress));
        }

        void set(float value) {
            progress = value;
            requestLayout();
        }
    }

    private static final class Card {
        final Context context;
        final int stage;
        final Reveal root;
        final LinearLayout card;
        final Typeface regular, bold, heavy;
        boolean closing;

        Card(Context c, int stage) {
            context = c;
            this.stage = stage;
            boolean discord = stage == DISCORD;
            regular = PlaybackSettingsUi.font(c, 0);
            bold = PlaybackSettingsUi.font(c, 1);
            heavy = PlaybackSettingsUi.font(c, 2);
            root = new Reveal(c);
            root.setClipChildren(true);
            card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(18), dp(16), dp(10), dp(18));
            int surface = ThemeStore.map(SURFACE), raised = ThemeStore.map(RAISED);
            int high = discord ? DISCORD_BLURPLE : ThemeStore.map(HIGH);
            GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {blend(raised, high, 0.22f), surface, surface});
            fill.setCornerRadius(dp(22));
            fill.setStroke(dp(1), blend(raised, high, 0.35f));
            card.setBackground(fill);

            LinearLayout head = new LinearLayout(c);
            head.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable badge = new GradientDrawable();
            badge.setShape(GradientDrawable.OVAL);
            View icon;
            if (discord) {
                // Discord's mark in white on a disc of its brand colour.
                ImageView mark = new ImageView(c);
                mark.setImageResource(com.music.spotui.R.drawable.ic_discord_mark);
                mark.setImageTintList(ColorStateList.valueOf(0xffffffff));
                mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
                mark.setPadding(dp(9), dp(9), dp(9), dp(9));
                mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                badge.setColor(DISCORD_BLURPLE);
                icon = mark;
            } else {
                TextView star = text("⭐", 19, regular, ThemeStore.map(TEXT));
                star.setGravity(Gravity.CENTER);
                badge.setColor(blend(raised, high, 0.25f));
                icon = star;
            }
            icon.setBackground(badge);
            head.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            TextView title = text(discord ? "Join the community" : "Enjoying Spotishit?", 18, heavy, ThemeStore.map(TEXT));
            LinearLayout.LayoutParams titleSize = new LinearLayout.LayoutParams(0, -2, 1);
            titleSize.setMargins(dp(12), 0, dp(4), 0);
            head.addView(title, titleSize);
            TextView close = text("✕", 16, bold, ThemeStore.map(TEXT2));
            close.setGravity(Gravity.CENTER);
            Lang.describe(close, "Dismiss");
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(0xffffffff);
            close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, mask));
            close.setOnClickListener(v -> hide());
            head.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
            card.addView(head);

            TextView body = text(discord ? "Chat with other listeners and get updates first on Discord."
                    : "Follow us on GitHub to show your appreciation!", 14.5f, regular, ThemeStore.map(TEXT2));
            LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(-1, -2);
            bodySize.setMargins(dp(52), dp(2), dp(8), 0);
            card.addView(body, bodySize);

            TextView button = text(discord ? "Join Discord" : "Follow on GitHub", 15, bold, ink(high));
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(dp(44));
            button.setPadding(dp(22), 0, dp(22), 0);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape(high, 22), null));
            button.setOnClickListener(v -> follow());
            LinearLayout.LayoutParams buttonSize = new LinearLayout.LayoutParams(-2, -2);
            buttonSize.setMargins(dp(52), dp(14), 0, 0);
            card.addView(button, buttonSize);

            FrameLayout.LayoutParams cardSize = new FrameLayout.LayoutParams(-1, -2);
            cardSize.setMargins(dp(16), dp(8), dp(16), dp(10));
            root.addView(card, cardSize);

            if (revealedStage == stage) {
                root.progress = 1f;
            } else {
                root.progress = 0f;
                card.setAlpha(0f);
                card.setScaleX(0.94f);
                card.setScaleY(0.94f);
                card.setTranslationY(-dp(14));
                root.postDelayed(this::show, REVEAL_DELAY);
            }
        }

        int dp(float n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }

        static int blend(int a, int b, float t) {
            int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
            int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
            int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
            return 0xff000000 | (r << 16) | (g << 8) | bl;
        }

        GradientDrawable shape(int color, float radius) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(color);
            d.setCornerRadius(dp(radius));
            return d;
        }

        TextView text(String value, float size, Typeface face, int color) {
            TextView view = new TextView(context);
            Lang.setText(view, value);
            view.setTextSize(size);
            if (face != null) view.setTypeface(face);
            view.setTextColor(color);
            view.setIncludeFontPadding(false);
            view.setLineSpacing(dp(2), 1f);
            return view;
        }

        void show() {
            if (closing || !root.isAttachedToWindow()) {
                if (!closing) root.postDelayed(this::show, 200);
                return;
            }
            revealedStage = stage;
            ValueAnimator grow = ValueAnimator.ofFloat(root.progress, 1f);
            grow.setDuration(REVEAL);
            grow.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
            grow.addUpdateListener(a -> root.set((Float) a.getAnimatedValue()));
            grow.start();
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setStartDelay(REVEAL / 4).setDuration(REVEAL)
                    .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
        }

        void hide() {
            if (closing) return;
            closing = true;
            try { prefs(context).edit().putBoolean(stage == DISCORD ? "discord_done" : "done", true).apply(); } catch (Throwable ignored) { }
            card.animate().cancel();
            card.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).translationY(-dp(8))
                    .setStartDelay(0).setDuration(HIDE * 2 / 3)
                    .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f)).start();
            ValueAnimator shrink = ValueAnimator.ofFloat(root.progress, 0f);
            shrink.setStartDelay(HIDE / 4);
            shrink.setDuration(HIDE);
            shrink.setInterpolator(new PathInterpolator(0.4f, 0f, 0.2f, 1f));
            shrink.addUpdateListener(a -> root.set((Float) a.getAnimatedValue()));
            shrink.start();
        }

        void follow() {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(stage == DISCORD ? DISCORD_URL : URL));
                if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } catch (Throwable error) {
                Log.w("GithubNudge", "open failed " + error);
            }
            root.postDelayed(this::hide, 400);
        }
    }
}
