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

package com.music.spotui.update;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.PlaybackSettingsUi;
import com.music.spotui.stream.ThemeStore;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Checks the published release feed and offers a newer version as a themed card in the Home feed.
 * The card is hidden while the installed version is current, and a dismissed version stays hidden
 * until the feed publishes a newer one.
 *
 * The feed may list one direct download per build under "downloads", keyed by {@link #buildKey()}
 * ("phone-arm64", "phone-armv7", "tv-arm64", "tv-armv7"), and the SHA-256 of each under "sums".
 * {@link AppUpdate} installs the file for the build that is running, so a 32-bit installation is
 * offered the 32-bit APK; without a link for this build the card opens the download page.
 */
public final class UpdateNotice {
    static final String FEED = "https://obeliskbots.us/spotishit/version.json";
    static final String PAGE = "https://obeliskbots.us/spotishit";
    static final long PERIOD = 6L * 60L * 60L * 1000L;
    static final long REVEAL = 520L;
    static final long HIDE = 380L;
    static final long REVEAL_DELAY = 650L;
    private static final String PREFS = "spotishit_update";
    private static final String DISMISSED = "dismissed";
    private static final String DOWNLOAD = "download";
    private static final String SUM = "download_sum";
    private static final int SURFACE = 0xff202b2f, RAISED = 0xff2b363a, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, HIGH = 0xffff5364;
    private static Handler main;
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static WeakReference<Notice> notice = new WeakReference<>(null);
    private static boolean running;
    private static boolean inFront;
    private static String current;
    private static String feed = FEED;
    private static String offered = "";
    /** The file of the version that was found last, and its SHA-256; each empty when the feed names none. */
    private static String link = "", sum = "";
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> offerListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Returns true when a newer app version is currently offered to the listener. */
    public static boolean hasOffer() {
        return !offered.isEmpty();
    }

    /** Whether the app is in front of the listener. */
    static boolean inFront() {
        return inFront;
    }

    /** Registers a callback invoked on the main thread when the offered version changes. */
    public static void addOfferListener(Runnable listener) {
        if (listener != null) offerListeners.addIfAbsent(listener);
    }

    /** Unregisters a callback previously passed to {@link #addOfferListener(Runnable)}. */
    public static void removeOfferListener(Runnable listener) {
        if (listener != null) offerListeners.remove(listener);
    }

    private static void notifyOfferListeners() {
        for (Runnable listener : offerListeners) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }
    private static final Runnable tick = new Runnable() {
        public void run() {
            Activity a = host.get();
            if (a != null) {
                check(a);
            }
        }
    };

    private UpdateNotice() {
    }

    public static void attach(Activity activity) {
        try {
            host = new WeakReference<>(activity);
            Intent intent = activity.getIntent();
            String override = intent == null ? null : intent.getStringExtra("spotishit_update_feed");
            if (local(override)) {
                feed = override;
            }
            SharedPreferences p = prefs(activity);
            link = p.getString(DOWNLOAD, "");
            sum = p.getString(SUM, "");
            show(activity, p.getString("latest", ""));
        } catch (Throwable ignored) {
        }
    }

    public static void started(Activity activity) {
        inFront = true;
        try {
            host = new WeakReference<>(activity);
            SharedPreferences p = prefs(activity);
            boolean due = !FEED.equals(feed) || Math.abs(System.currentTimeMillis() - p.getLong("checked", 0L)) >= PERIOD;
            if (due) {
                check(activity);
            } else {
                schedule();
            }
            show(activity, p.getString("latest", ""));
        } catch (Throwable ignored) {
        }
    }

    public static void stopped() {
        inFront = false;
        handler().removeCallbacks(tick);
    }

    /**
     * Returns a new card view for the Home feed. It shows the version currently offered, if any,
     * and is updated in place when a later feed check changes the offer.
     */
    public static View card(Context context) {
        Notice view = new Notice(context);
        notice = new WeakReference<>(view);
        if (!offered.isEmpty()) {
            view.bind(current(context), offered);
            view.postDelayed(new Runnable() {
                public void run() {
                    view.reveal();
                }
            }, REVEAL_DELAY);
        }
        return view;
    }

    static boolean local(String url) {
        if (url == null) {
            return false;
        }
        try {
            Uri u = Uri.parse(url);
            String h = u.getHost();
            return "http".equals(u.getScheme()) && ("127.0.0.1".equals(h) || "localhost".equals(h));
        } catch (Throwable e) {
            return false;
        }
    }

    static int compare(String a, String b) {
        String[] x = a.trim().split("\\.");
        String[] y = b.trim().split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long l = i < x.length ? number(x[i]) : 0L;
            long r = i < y.length ? number(y[i]) : 0L;
            if (l != r) {
                return l < r ? -1 : 1;
            }
        }
        return 0;
    }

    static boolean valid(String v) {
        return v != null && v.matches("\\d{1,6}(\\.\\d{1,6}){1,3}");
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String current(Context c) {
        if (current == null) {
            try (InputStream in = c.getAssets().open("spotishit-release")) {
                current = new String(read(in, 64), StandardCharsets.UTF_8).trim();
            } catch (Throwable e) {
                current = "";
            }
        }
        return current;
    }

    private static byte[] read(InputStream in, int limit) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > limit) {
                throw new java.io.IOException("too large");
            }
        }
        return out.toByteArray();
    }

    private static Handler handler() {
        if (main == null) {
            main = new Handler(Looper.getMainLooper());
        }
        return main;
    }

    private static void schedule() {
        handler().removeCallbacks(tick);
        handler().postDelayed(tick, PERIOD);
    }

    private static void check(Activity activity) {
        if (running) {
            return;
        }
        running = true;
        final Context app = activity.getApplicationContext();
        final String source = feed;
        new Thread(new Runnable() {
            public void run() {
                String[] result = null;
                try {
                    result = fetch(source);
                } catch (Throwable ignored) {
                }
                final String found = result == null ? null : result[0];
                final String foundLink = result == null ? "" : result[1];
                final String foundSum = result == null ? "" : result[2];
                handler().post(new Runnable() {
                    public void run() {
                        running = false;
                        if (found != null) {
                            link = foundLink;
                            sum = foundSum;
                        }
                        if (found != null && FEED.equals(source)) {
                            prefs(app).edit().putString("latest", found).putString(DOWNLOAD, link).putString(SUM, sum)
                                    .putLong("checked", System.currentTimeMillis()).apply();
                        }
                        if (inFront) schedule(); else handler().removeCallbacks(tick);
                        Activity a = host.get();
                        if (a != null && found != null) {
                            show(a, found);
                        }
                    }
                });
            }
        }, "SpotishitUpdate").start();
    }

    /** Names the running build: form factor and whether the process runs 64-bit or 32-bit code. */
    static String buildKey() {
        return (com.music.spotui.BuildConfig.IS_TV ? "tv" : "phone") + "-" + (android.os.Process.is64Bit() ? "arm64" : "armv7");
    }

    /** Accepts only an https link, so the card never opens an unexpected scheme from the feed. */
    static String safeDownload(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        return trimmed.startsWith("https://") ? trimmed : null;
    }

    /** Returns the feed's version with the download link for this build and its SHA-256, each empty when absent. */
    private static String[] fetch(String source) throws Exception {
        // Offline mode: the update check waits until the listener goes online.
        if (com.music.spotui.net.DataMode.offlineNow()) {
            return null;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(source).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Cache-Control", "no-cache");
            if (c.getResponseCode() != 200) {
                return null;
            }
            try (InputStream in = c.getInputStream()) {
                JSONObject json = new JSONObject(new String(read(in, 16384), StandardCharsets.UTF_8));
                String v = json.optString("version", "").trim();
                if (!valid(v)) {
                    return null;
                }
                String named = ofBuild(json, "downloads");
                // A test feed on this phone may name a file on this phone.
                String link = local(source) && local(named) ? named : safeDownload(named);
                String sum = ofBuild(json, "sums");
                // Earlier feeds name the sum of one file only.
                if (sum.isEmpty() && link != null && link.equals(json.optString("apk"))) sum = json.optString("sha256");
                return new String[] {v, link == null ? "" : link, sum};
            }
        } finally {
            c.disconnect();
        }
    }

    /** What the feed lists for this build under {@code name}, or an empty text. */
    private static String ofBuild(JSONObject feed, String name) {
        JSONObject builds = feed.optJSONObject(name);
        return builds == null ? "" : builds.optString(buildKey());
    }

    static boolean newer(String installed, String latest) {
        return valid(installed) && valid(latest) && compare(latest, installed) > 0;
    }

    /**
     * Decides whether the feed's version is offered. A version the user dismissed is not offered
     * again; only a version newer than the dismissed one is.
     */
    private static void show(Activity activity, String latest) {
        String installed = current(activity);
        String dismissed = prefs(activity).getString(DISMISSED, "");
        boolean offer = !activity.isFinishing() && newer(installed, latest)
                && (dismissed.isEmpty() || newer(dismissed, latest));
        String next = offer ? latest : "";
        boolean changed = !next.equals(offered);
        offered = next;
        Notice view = notice.get();
        if (view != null) {
            view.bind(installed, offered);
        }
        if (changed) {
            notifyOfferListeners();
        }
    }

    private static int blend(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return 0xff000000 | (r << 16) | (g << 8) | bl;
    }

    private static int ink(int fill) {
        double l = (0.2126 * ((fill >> 16) & 255) + 0.7152 * ((fill >> 8) & 255) + 0.0722 * (fill & 255)) / 255.0;
        return l > 0.62 ? 0xff101418 : 0xffffffff;
    }

    /**
     * Themed card that reveals with an animated height and fade. It sizes to nothing while hidden,
     * so it takes no room in the feed when no update is offered.
     */
    public static final class Notice extends FrameLayout {
        private final Context context;
        private final LinearLayout card;
        private final TextView title;
        private final TextView body;
        private final TextView button;
        private final ClipDrawable filled;
        private float progress;
        private boolean visible;
        private String latest = "";
        private final Runnable progressed = this::showProgress;

        Notice(Context c) {
            super(c);
            context = c;
            setClipChildren(true);
            Typeface regular = PlaybackSettingsUi.font(c, 0);
            Typeface bold = PlaybackSettingsUi.font(c, 1);
            Typeface heavy = PlaybackSettingsUi.font(c, 2);
            card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPaddingRelative(dp(18), dp(16), dp(10), dp(18));
            int surface = ThemeStore.map(SURFACE), raised = ThemeStore.map(RAISED), high = ThemeStore.map(HIGH);
            GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {blend(raised, high, 0.22f), surface, surface});
            fill.setCornerRadius(dp(22));
            fill.setStroke(dp(1), blend(raised, high, 0.35f));
            card.setBackground(fill);
            Lang.describe(card, "Update available");

            LinearLayout head = new LinearLayout(c);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView icon = text("↑", 19, regular, ThemeStore.map(TEXT));
            icon.setGravity(Gravity.CENTER);
            GradientDrawable badge = new GradientDrawable();
            badge.setShape(GradientDrawable.OVAL);
            badge.setColor(blend(raised, high, 0.25f));
            icon.setBackground(badge);
            head.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            title = text("", 18, heavy, ThemeStore.map(TEXT));
            LinearLayout.LayoutParams titleSize = new LinearLayout.LayoutParams(0, -2, 1);
            titleSize.setMarginStart(dp(12));
            titleSize.setMarginEnd(dp(4));
            head.addView(title, titleSize);
            TextView close = text("✕", 16, bold, ThemeStore.map(TEXT2));
            close.setGravity(Gravity.CENTER);
            Lang.describe(close, "Dismiss update notice");
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(0xffffffff);
            close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, mask));
            close.setOnClickListener(v -> dismiss());
            head.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
            card.addView(head);

            body = text("", 14.5f, regular, ThemeStore.map(TEXT2));
            LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(-1, -2);
            bodySize.topMargin = dp(2);
            bodySize.setMarginStart(dp(52));
            bodySize.setMarginEnd(dp(8));
            card.addView(body, bodySize);

            button = text("", 15, bold, ink(high));
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(dp(44));
            button.setPadding(dp(22), 0, dp(22), 0);
            // The button fills with the accent while the update is loaded.
            filled = new ClipDrawable(shape(high, 22), Gravity.START, ClipDrawable.HORIZONTAL);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                    new LayerDrawable(new Drawable[] {shape(blend(raised, high, 0.4f), 22), filled}), null));
            button.setOnClickListener(v -> update());
            LinearLayout.LayoutParams buttonSize = new LinearLayout.LayoutParams(-2, -2);
            buttonSize.topMargin = dp(14);
            buttonSize.setMarginStart(dp(52));
            card.addView(button, buttonSize);

            FrameLayout.LayoutParams cardSize = new FrameLayout.LayoutParams(-1, -2);
            cardSize.setMargins(dp(16), dp(8), dp(16), dp(10));
            addView(card, cardSize);
            setProgress(0f);
            card.setAlpha(0f);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            AppUpdate.listen(progressed);
            showProgress();
        }

        @Override
        protected void onDetachedFromWindow() {
            AppUpdate.unlisten(progressed);
            super.onDetachedFromWindow();
        }

        @Override
        public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) AppUpdate.returned(context);
        }

        private void showProgress() {
            button.setText(AppUpdate.label());
            filled.setLevel(AppUpdate.INSTANCE.getPhase() == AppUpdate.Phase.LOADING ? AppUpdate.INSTANCE.getPercent() * 100 : 10_000);
        }

        /** Loads and installs the offered version, or opens its page when the feed has no file for this build. */
        private void update() {
            // The answer may come after the window is gone, so neither it nor this card is held for it.
            Context app = context.getApplicationContext();
            String address = link;
            if (address.isEmpty()) open(app, PAGE);
            else AppUpdate.press(app, new AppRelease(latest, address, sum), () -> open(app, address));
        }

        /** Shows the card for the given versions, or hides it when {@code to} is empty. */
        void bind(String installed, String to) {
            boolean show = !to.isEmpty();
            if (show) {
                latest = to;
                Lang.setText(title, "Spotishit v" + to + " is available");
                Lang.setText(body, "You're on v" + installed + ". Get the latest version.");
            }
            if (show == visible) {
                return;
            }
            visible = show;
            animate(show);
        }

        /** Plays the reveal when the card is already visible but was created before it was attached. */
        void reveal() {
            if (visible && progress < 1f) {
                animate(true);
            }
        }

        private void animate(boolean on) {
            if (!isAttachedToWindow()) {
                setProgress(0f);
                card.setAlpha(0f);
                return;
            }
            card.animate().cancel();
            ValueAnimator grow = ValueAnimator.ofFloat(progress, on ? 1f : 0f);
            grow.setDuration(on ? REVEAL : HIDE);
            grow.setInterpolator(on ? new PathInterpolator(0.2f, 0f, 0f, 1f) : new PathInterpolator(0.4f, 0f, 0.2f, 1f));
            grow.addUpdateListener(a -> setProgress((Float) a.getAnimatedValue()));
            grow.start();
            if (on) {
                card.setAlpha(0f);
                card.setScaleX(0.94f);
                card.setScaleY(0.94f);
                card.setTranslationY(-dp(14));
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                        .setStartDelay(REVEAL / 4).setDuration(REVEAL)
                        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
            } else {
                card.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).translationY(-dp(8))
                        .setStartDelay(0).setDuration(HIDE * 2 / 3)
                        .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f)).start();
            }
        }

        private void setProgress(float value) {
            progress = value;
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            setMeasuredDimension(getMeasuredWidth(), Math.round(getMeasuredHeight() * progress));
        }

        /** Hides the card and remembers this version, so it is not offered again until a newer one is published. */
        private void dismiss() {
            try {
                prefs(context).edit().putString(DISMISSED, latest).apply();
            } catch (Throwable error) {
                Log.w("UpdateNotice", "dismiss failed " + error);
            }
            offered = "";
            bind("", "");
            handler().postDelayed(new Runnable() {
                public void run() {
                    if (offered.isEmpty()) notifyOfferListeners();
                }
            }, HIDE + 50L);
        }

        private static void open(Context app, String address) {
            try {
                app.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable error) {
                Log.w("UpdateNotice", "open failed " + error);
            }
        }

        private int dp(float n) {
            return Math.round(n * context.getResources().getDisplayMetrics().density);
        }

        private GradientDrawable shape(int color, float radius) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(color);
            d.setCornerRadius(dp(radius));
            return d;
        }

        private TextView text(String value, float size, Typeface face, int color) {
            TextView view = new TextView(context);
            Lang.setText(view, value);
            view.setTextSize(size);
            if (face != null) {
                view.setTypeface(face);
            }
            view.setTextColor(color);
            view.setIncludeFontPadding(false);
            view.setLineSpacing(dp(2), 1f);
            return view;
        }
    }
}
