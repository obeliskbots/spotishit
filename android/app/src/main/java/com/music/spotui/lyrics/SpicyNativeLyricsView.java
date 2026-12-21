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

package com.music.spotui.lyrics;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Lightweight native View/Canvas lyrics renderer for low-RAM mobile devices.
 * Preserves SpicyData providers, word/line/letter timing, spring motion, manual scroll,
 * artwork/backdrop integration, controls, settings, TTML import, and accessibility without
 * creating a Chromium WebView process.
 */
final class SpicyNativeLyricsView extends FrameLayout implements Choreographer.FrameCallback, LyricsSurface {

    private static final ExecutorService MEDIA_WORK = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Spotishit-native-lyrics-art");
        thread.setDaemon(true);
        return thread;
    });

    private static Typeface cachedBold;
    private static Typeface cachedRegular;

    private final boolean inline;
    private final SpicyLyrics.Bridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Typeface boldFont;
    private final Typeface regularFont;

    private final SpicyNativeMotion.PlaybackClock playbackClock = new SpicyNativeMotion.PlaybackClock();
    private final SpicyNativeMotion.MotionController motion = new SpicyNativeMotion.MotionController();

    private final LinearLayout header;
    private final ImageView artView;
    private final TextView titleView;
    private final TextView artistView;
    private final LyricsViewport viewport;
    private final LinearLayout scrollContent;
    private final LyricsCanvasView canvasView;
    private final TextView retryButton;
    private final LinearLayout creditsView;
    private final LinearLayout footer;
    private final TextView elapsedView;
    private final TextView durationView;
    private final WaveScrubberView waveScrubber;
    private final View settingsButton;
    private final View previousButton;
    private final ImageView playButton;
    private final View nextButton;
    private final View fullscreenButton;

    private SpicyLyricsSettingsDialog settingsDialog;

    private String trackId = "";
    private String stateTrackId = "";
    private JSONObject loadedData;
    private boolean loading = true;
    private String statusText = "Finding your lyrics…";

    private boolean hostActive;
    private boolean viewVisible = true;
    private boolean playing;
    private long positionMs;
    private long durationMs;
    private long settleUntilMs;
    private long lastFrameNs;
    private long nextFrameNs;
    private boolean frameScheduled;
    private boolean minimal;
    private boolean wokeOnDown;
    private boolean lastPlayingIcon;
    private String lastElapsedText = "";
    private String lastDurationText = "";
    private int lastHeaderHeight = -1;
    private int lastFooterHeight = -1;

    private int coverGeneration;
    private Bitmap coverBitmap;
    private String coverKey = "";
    private long scrollReportAtMs;

    private final Runnable hideChromeTask = () -> setMinimal(true);

    SpicyNativeLyricsView(Context context, boolean inline, SpicyLyrics.Bridge bridge) {
        super(context);
        this.inline = inline;
        this.bridge = bridge;
        ensureFonts(context);
        this.boldFont = cachedBold;
        this.regularFont = cachedRegular;

        motion.setInline(inline);
        SpicyNativeMotion.Config initial = new SpicyNativeMotion.Config();
        initial.reducedMotion = isReducedMotion(context);
        motion.configure(initial);

        if (inline) {
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(25));
                }
            });
            setClipToOutline(true);
        }

        // Header.
        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x32101018, 0x00101018}));
        if (inline) {
            header.setPadding(dp(22), dp(22), dp(22), dp(18));
        } else {
            header.setPadding(dp(25), dp(48), dp(25), dp(24));
        }

        artView = new ImageView(context);
        artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView.setContentDescription("Track artwork");
        artView.setImageDrawable(new PlaceholderArtDrawable());
        final int artRadius = dp(inline ? 13 : 19);
        artView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), artRadius);
            }
        });
        artView.setClipToOutline(true);
        artView.setElevation(dpF(10));
        int initArt = dp(inline ? 62 : 96);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(initArt, initArt);
        artLp.rightMargin = dp(inline ? 15 : 20);
        header.addView(artView, artLp);

        LinearLayout identity = new LinearLayout(context);
        identity.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(context);
        titleView.setTypeface(boldFont);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, inline ? 17f : 22f);
        titleView.setMaxLines(inline ? 2 : 3);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setLetterSpacing(-0.015f);
        titleView.setLineSpacing(0f, 1.18f);
        titleView.setIncludeFontPadding(false);
        identity.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        artistView = new TextView(context);
        artistView.setTypeface(regularFont);
        artistView.setTextColor(0xA6FFFFFF);
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, inline ? 12f : 14f);
        artistView.setMaxLines(2);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setLineSpacing(0f, 1.4f);
        artistView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams artistLp = new LinearLayout.LayoutParams(-1, -2);
        artistLp.topMargin = dp(inline ? 6 : 8);
        identity.addView(artistView, artistLp);
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1f));

        // Scrollable lyrics viewport.
        viewport = new LyricsViewport(context);
        scrollContent = new LinearLayout(context);
        scrollContent.setOrientation(LinearLayout.VERTICAL);

        canvasView = new LyricsCanvasView(context);
        scrollContent.addView(canvasView, new LinearLayout.LayoutParams(-1, -2));

        retryButton = new TextView(context);
        retryButton.setText("Retry lyrics");
        retryButton.setTypeface(boldFont);
        retryButton.setTextColor(0xFFFFFFFF);
        retryButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        retryButton.setGravity(Gravity.CENTER);
        retryButton.setMinHeight(dp(44));
        retryButton.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable retryBg = new GradientDrawable();
        retryBg.setColor(0x18FFFFFF);
        retryBg.setCornerRadius(dp(22));
        retryButton.setBackground(retryBg);
        retryButton.setVisibility(GONE);
        retryButton.setOnClickListener(v -> triggerAction("retry", 0));
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(-2, -2);
        retryLp.leftMargin = dp(inline ? 22 : 25);
        retryLp.topMargin = dp(24);
        scrollContent.addView(retryButton, retryLp);

        creditsView = new LinearLayout(context);
        creditsView.setOrientation(LinearLayout.VERTICAL);
        creditsView.setPadding(dp(25), dp(24), dp(25), dp(14));
        creditsView.setContentDescription("Lyrics credits");
        creditsView.setVisibility(GONE);
        scrollContent.addView(creditsView, new LinearLayout.LayoutParams(-1, -2));

        viewport.addView(scrollContent, new LayoutParams(-1, -2));

        // Footer controls.
        footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.VERTICAL);
        if (inline) {
            footer.setPadding(dp(14), dp(4), dp(14), dp(12));
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            fullscreenButton = makeCircleButton(context, 36, 0x14FFFFFF,
                    new IconDrawable(IconDrawable.EXPAND, 0xFFFFFFFF), "Open fullscreen lyrics",
                    v -> triggerAction("expand", 0));
            row.addView(fullscreenButton);
            footer.addView(row, new LinearLayout.LayoutParams(-1, -2));
            settingsButton = null;
            previousButton = null;
            playButton = null;
            nextButton = null;
            elapsedView = null;
            durationView = null;
            waveScrubber = null;
        } else {
            footer.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x00100D19, 0x50100D19}));
            footer.setPadding(dp(25), dp(20), dp(25), dp(24));

            LinearLayout times = new LinearLayout(context);
            times.setOrientation(LinearLayout.HORIZONTAL);
            elapsedView = new TextView(context);
            elapsedView.setTypeface(regularFont);
            elapsedView.setTextColor(0x89FFFFFF);
            elapsedView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
            elapsedView.setFontFeatureSettings("tnum");
            elapsedView.setText("0:00");
            elapsedView.setIncludeFontPadding(false);

            durationView = new TextView(context);
            durationView.setTypeface(regularFont);
            durationView.setTextColor(0x89FFFFFF);
            durationView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
            durationView.setFontFeatureSettings("tnum");
            durationView.setText("0:00");
            durationView.setGravity(Gravity.END);
            durationView.setIncludeFontPadding(false);

            times.addView(elapsedView, new LinearLayout.LayoutParams(0, -2, 1f));
            times.addView(durationView, new LinearLayout.LayoutParams(0, -2, 1f));
            footer.addView(times, new LinearLayout.LayoutParams(-1, -2));

            waveScrubber = new WaveScrubberView(context);
            footer.addView(waveScrubber, new LinearLayout.LayoutParams(-1, dp(25)));

            LinearLayout controls = new LinearLayout(context);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.topMargin = dp(8);

            settingsButton = makeIconButton(context, 44, 0.65f,
                    new IconDrawable(IconDrawable.SETTINGS, 0xFFFFFFFF), "Lyrics settings",
                    v -> openSettingsDialog());
            previousButton = makeIconButton(context, 45, 1f,
                    new IconDrawable(IconDrawable.PREVIOUS, 0xFFFFFFFF), "Previous track",
                    v -> triggerAction("previous", 0));
            playButton = makePlayButton(context);
            nextButton = makeIconButton(context, 45, 1f,
                    new IconDrawable(IconDrawable.NEXT, 0xFFFFFFFF), "Next track",
                    v -> triggerAction("next", 0));
            fullscreenButton = makeIconButton(context, 44, 0.65f,
                    new IconDrawable(IconDrawable.COLLAPSE, 0xFFFFFFFF), "Return to player",
                    v -> triggerAction("close", 0));

            controls.addView(settingsButton);
            controls.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
            controls.addView(previousButton);
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(64), dp(64));
            playLp.leftMargin = dp(18);
            playLp.rightMargin = dp(18);
            controls.addView(playButton, playLp);
            controls.addView(nextButton);
            controls.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
            controls.addView(fullscreenButton);

            footer.addView(controls, clp);
        }

        // Layer order: viewport (z=2), header (z=3), footer (z=4).
        LayoutParams vpLp = new LayoutParams(-1, -1);
        vpLp.topMargin = dp(inline ? 102 : 182);
        vpLp.bottomMargin = dp(inline ? 48 : 146);
        addView(viewport, vpLp);
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));
        addView(footer, new LayoutParams(-1, -2, Gravity.BOTTOM));

        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncInsets());
        footer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncInsets());
    }

    private static synchronized void ensureFonts(Context context) {
        if (cachedBold == null) {
            try {
                cachedBold = Typeface.createFromAsset(context.getAssets(), "spicy/LyricsBold.ttf");
            } catch (Throwable ignored) {
                cachedBold = Typeface.create("sans-serif", Typeface.BOLD);
            }
        }
        if (cachedRegular == null) {
            try {
                cachedRegular = Typeface.createFromAsset(context.getAssets(), "spicy/LyricsRegular.ttf");
            } catch (Throwable ignored) {
                cachedRegular = Typeface.SANS_SERIF;
            }
        }
    }

    private static boolean isReducedMotion(Context context) {
        try {
            return Settings.Global.getFloat(
                    context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void syncInsets() {
        int hHeight = header.getHeight();
        int fHeight = footer.getHeight();
        if (hHeight <= 0) hHeight = dp(inline ? 102 : 182);
        if (fHeight <= 0) fHeight = dp(inline ? 48 : 146);
        int bottom = inline ? dp(48) : (minimal ? 0 : fHeight);
        if (hHeight != lastHeaderHeight || bottom != lastFooterHeight) {
            lastHeaderHeight = hHeight;
            lastFooterHeight = bottom;
            LayoutParams lp = (LayoutParams) viewport.getLayoutParams();
            if (lp.topMargin != hHeight || lp.bottomMargin != bottom) {
                lp.topMargin = hHeight;
                lp.bottomMargin = bottom;
                viewport.setLayoutParams(lp);
            }
            int bottomPad = inline ? dp(60) : Math.max(dp(120), Math.round(viewport.getHeight() * 0.42f));
            if (scrollContent.getPaddingBottom() != bottomPad) {
                scrollContent.setPadding(0, 0, 0, bottomPad);
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!inline && w > 0) {
            int artSize = Math.round(clamp(dpF(84), w * 0.25f, dpF(112)));
            ViewGroup.LayoutParams alp = artView.getLayoutParams();
            if (alp != null && alp.width != artSize) {
                alp.width = artSize;
                alp.height = artSize;
                artView.setLayoutParams(alp);
            }
            float titleDip = clamp(18f, (w / getResources().getDisplayMetrics().density) * 0.055f, 25f);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, titleDip);
        }
        canvasView.invalidateLayout();
        settle(1000L);
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        SpicyNativeMotion.Config cfg = motion.config().copy();
        cfg.reducedMotion = isReducedMotion(getContext());
        motion.configure(cfg);
        canvasView.invalidateLayout();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        viewVisible = getWindowVisibility() == VISIBLE && isShown();
        if (hostActive && !inline) {
            wakeChrome();
        }
        updateLoopState();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopFrameLoop();
        main.removeCallbacks(hideChromeTask);
        if (settingsDialog != null && settingsDialog.isShowing()) {
            try { settingsDialog.dismiss(); } catch (Throwable ignored) { }
        }
        clearCoverBitmap();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        viewVisible = visibility == VISIBLE && getWindowVisibility() == VISIBLE && isShown();
        updateLoopState();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        viewVisible = visibility == VISIBLE && isShown();
        updateLoopState();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!inline && minimal) {
                wokeOnDown = true;
                wakeChrome();
                return true;
            }
            wokeOnDown = false;
            wakeChrome();
        } else if (wokeOnDown) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                wokeOnDown = false;
            }
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override public View view() { return this; }

    @Override public void setActive(boolean active) {
        if (hostActive == active) return;
        hostActive = active;
        if (active) {
            if (loadedData != null && (motion.rows().isEmpty() || (!inline && creditsView.getChildCount() == 0))) {
                renderCurrentData();
            }
            if (!inline) wakeChrome();
        }
        updateLoopState();
    }

    @Override public void setLyrics(String title, String artist, String id, JSONObject data, boolean isLoading, String status) {
        titleView.setText(title == null ? "" : title);
        artistView.setText(artist == null ? "" : artist);
        boolean trackChanged = !trackId.equals(id == null ? "" : id);
        trackId = id == null ? "" : id;
        loadedData = data;
        loading = isLoading;
        statusText = status == null ? "" : status;
        settle(1500L);

        if (trackChanged) {
            coverGeneration++;
            motion.resumeFollowing();
            viewport.scrollToImmediate(0f);
        }
        renderCurrentData();
    }

    @Override public void configure(JSONObject json) {
        if (json == null) return;
        SpicyNativeMotion.Config prev = motion.config().copy();
        SpicyNativeMotion.Config next = motion.config().copy();
        next.offsetMs = Math.max(-2000, Math.min(2000, json.optInt("offset", next.offsetMs)));
        next.scrollLeadMs = Math.max(0, Math.min(800, json.optInt("scrollLead", next.scrollLeadMs)));
        next.smoothScroll = json.optBoolean("smooth", next.smoothScroll);
        next.horizontal = json.optBoolean("horizontal", next.horizontal);
        next.romanized = json.optBoolean("romanized", next.romanized);
        next.seekCompensation = json.optBoolean("seekCompensation", next.seekCompensation);
        // Classic keeps its own text size; Studio's "size" uses a larger 100 %.
        next.sizePercent = Math.max(50, Math.min(200, json.optInt("classic_size", json.optInt("size", next.sizePercent))));
        next.align = Math.max(0, Math.min(2, json.optInt("align", next.align)));
        next.spacing = Math.max(0, Math.min(2, json.optInt("spacing", next.spacing)));
        next.dim = Math.max(0, Math.min(2, json.optInt("dim", next.dim)));
        next.bold = json.optBoolean("bold", next.bold);
        next.blur = json.optBoolean("blur", next.blur);
        next.catalogConfigured = json.optBoolean("catalogConfigured", next.catalogConfigured);
        next.catalogShared = json.optBoolean("catalogShared", next.catalogShared);
        next.reducedMotion = isReducedMotion(getContext());

        motion.configure(next);
        boolean rebuildRows = prev.romanized != next.romanized || prev.reducedMotion != next.reducedMotion;
        boolean relayout = rebuildRows
                || prev.horizontal != next.horizontal
                || prev.sizePercent != next.sizePercent
                || prev.align != next.align
                || prev.spacing != next.spacing
                || prev.bold != next.bold;
        if (rebuildRows && loadedData != null) {
            renderCurrentData();
        } else if (relayout) {
            canvasView.invalidateLayout();
        }
        settle(1500L);
    }

    @Override public void setCatalogConnectionState(String note, boolean connected) {
        if (settingsDialog != null && settingsDialog.isShowing()) {
            settingsDialog.updateCatalogState(note);
        }
    }

    @Override public void setCover(SpicyArt.Entry entry) {
        if (entry == null || entry.jpeg == null || entry.jpeg.length == 0) return;
        if (entry.address.equals(coverKey) && coverBitmap != null && !coverBitmap.isRecycled()) return;
        coverKey = entry.address;
        final int gen = ++coverGeneration;
        final byte[] jpeg = entry.jpeg;
        final int targetPx = Math.max(dp(inline ? 62 : 112), 128);
        final WeakReference<SpicyNativeLyricsView> ref = new WeakReference<>(this);
        MEDIA_WORK.execute(() -> {
            Bitmap decoded = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = Math.max(1, Integer.highestOneBit(
                            Math.max(bounds.outWidth, bounds.outHeight) / targetPx));
                    Bitmap raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
                    if (raw != null) {
                        decoded = Bitmap.createScaledBitmap(raw, targetPx, targetPx, true);
                        if (decoded != raw) raw.recycle();
                    }
                }
            } catch (Throwable ignored) { }
            final Bitmap finalBitmap = decoded;
            main.post(() -> {
                SpicyNativeLyricsView view = ref.get();
                if (view == null || gen != view.coverGeneration || !view.isAttachedToWindow()) {
                    if (finalBitmap != null && !finalBitmap.isRecycled()) finalBitmap.recycle();
                    return;
                }
                if (finalBitmap != null) {
                    view.clearCoverBitmap();
                    view.coverBitmap = finalBitmap;
                    view.artView.setImageBitmap(finalBitmap);
                }
            });
        });
    }

    @Override public void setPlayback(
            long positionMs,
            long durationMs,
            boolean playing,
            boolean hasClockPlaying,
            boolean clockPlaying,
            float speed,
            String currentTrackId,
            long sampledAt,
            long hostUptime) {
        double prevPos = this.positionMs;
        boolean prevPlaying = this.playing;
        if (!playbackClock.sync(
                positionMs, durationMs, playing, hasClockPlaying, clockPlaying,
                speed, true, sampledAt, SystemClock.uptimeMillis(), true, hostUptime)) {
            return;
        }
        this.positionMs = positionMs;
        this.durationMs = Math.max(0L, durationMs);
        this.playing = playing;
        this.stateTrackId = currentTrackId == null ? "" : currentTrackId;
        if (positionMs != prevPos || playing != prevPlaying) {
            settle(1800L);
        }
        if (playButton != null && playing != lastPlayingIcon) {
            lastPlayingIcon = playing;
            playButton.setContentDescription(playing ? "Pause" : "Play");
            playButton.setImageDrawable(new IconDrawable(
                    playing ? IconDrawable.PAUSE : IconDrawable.PLAY, 0xFF2C1826));
        }
        if (durationView != null) {
            String formatted = formatClock(this.durationMs);
            if (!formatted.equals(lastDurationText)) {
                lastDurationText = formatted;
                durationView.setText(formatted);
            }
        }
        updateLoopState();
    }

    @Override public void restoreScroll(double top) {
        motion.holdFollowing(SystemClock.uptimeMillis());
        main.post(() -> {
            viewport.scrollToImmediate((float) top);
            motion.setScrollPosition(viewport.scrollY());
            settle(800L);
        });
    }

    @Override public void releaseTransientMemory() {
        stopFrameLoop();
        main.removeCallbacks(hideChromeTask);
        clearCoverBitmap();
        coverKey = "";
        clearCreditsAvatars();
        creditsView.removeAllViews();
        creditsView.setVisibility(GONE);
        motion.setLyrics(java.util.Collections.<SpicyNativeMotion.LineData>emptyList(), "Static");
        canvasView.setEmptyOrLoading(false, "");
        viewport.clearMaskShader();
        canvasView.releaseGraphicsMemory();
    }

    private void clearCreditsAvatars() {
        for (int i = 0; i < creditsView.getChildCount(); i++) {
            View child = creditsView.getChildAt(i);
            if (child instanceof ViewGroup) {
                ViewGroup row = (ViewGroup) child;
                for (int j = 0; j < row.getChildCount(); j++) {
                    View item = row.getChildAt(j);
                    if (item instanceof ImageView) {
                        Drawable d = ((ImageView) item).getDrawable();
                        ((ImageView) item).setImageDrawable(null);
                        if (d instanceof android.graphics.drawable.BitmapDrawable) {
                            Bitmap bmp = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
                            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                        }
                    }
                }
            }
        }
    }

    private void clearCoverBitmap() {
        artView.setImageDrawable(new PlaceholderArtDrawable());
        if (coverBitmap != null) {
            if (!coverBitmap.isRecycled()) coverBitmap.recycle();
            coverBitmap = null;
        }
    }

    private void renderCurrentData() {
        if (loadedData == null) {
            motion.setLyrics(java.util.Collections.<SpicyNativeMotion.LineData>emptyList(), "Static");
            retryButton.setVisibility(loading ? GONE : VISIBLE);
            creditsView.setVisibility(GONE);
            creditsView.removeAllViews();
            canvasView.setEmptyOrLoading(loading, statusText);
            return;
        }
        retryButton.setVisibility(GONE);
        String mode = loadedData.optString("mode", "Static");
        List<SpicyNativeMotion.LineData> lines = SpicyNativeMotion.parseLines(loadedData);
        motion.setLyrics(lines, mode);
        canvasView.setLyricsRows(motion.rows());
        if (inline && loadedData.optString("sourceUrl").isEmpty()) {
            creditsView.setVisibility(GONE);
            creditsView.removeAllViews();
        } else {
            buildCredits(SpicyNativeMotion.parseCredits(loadedData));
        }
    }

    private void buildCredits(SpicyNativeMotion.CreditsData credits) {
        creditsView.removeAllViews();
        creditsView.setVisibility(VISIBLE);

        if (!inline && !credits.writers.isEmpty()) {
            TextView w = creditLine("Written by: ", TextUtils.join(", ", credits.writers), 16f, 0x8CFFFFFF);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(10);
            creditsView.addView(w, lp);
        }
        if (!credits.provider.isEmpty()) {
            TextView p = creditLine("Provided by: ", credits.provider, 13f, 0x8CFFFFFF);
            linkCredit(p, loadedData.optString("sourceUrl"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(5);
            creditsView.addView(p, lp);
        }
        String submitter = loadedData.optString("submitterName");
        if (!submitter.isEmpty()) {
            TextView credit = creditLine("Submitted by: ", submitter, 13f, 0x8CFFFFFF);
            linkCredit(credit, loadedData.optString("submitterUrl"));
            creditsView.addView(credit, new LinearLayout.LayoutParams(-1, -2));
        }
        if (inline) return;
        if (credits.community) {
            TextView c = new TextView(getContext());
            c.setText("These lyrics have been provided by our community");
            c.setTypeface(boldFont);
            c.setTextColor(0x8CFFFFFF);
            c.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(14);
            lp.bottomMargin = dp(5);
            creditsView.addView(c, lp);
        }
        for (SpicyNativeMotion.Contributor contributor : credits.contributors) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView lbl = new TextView(getContext());
            lbl.setText(contributor.label + " ");
            lbl.setTypeface(boldFont);
            lbl.setTextColor(0x8CFFFFFF);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
            row.addView(lbl);

            TextView handle = new TextView(getContext());
            handle.setText("@" + contributor.username);
            handle.setTypeface(boldFont);
            handle.setTextColor(0x8CFFFFFF);
            handle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
            if (!contributor.id.isEmpty()) {
                handle.setPaintFlags(handle.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
                handle.setContentDescription("View profile for " + contributor.username);
                handle.setMinHeight(dp(36));
                handle.setGravity(Gravity.CENTER_VERTICAL);
                handle.setOnClickListener(v -> bridge.openProfile("https://spicylyrics.org/uid/" + contributor.id));
            }
            row.addView(handle);

            if (!contributor.avatar.isEmpty() && SpicyAvatars.allowed(contributor.avatar)) {
                final ImageView avatar = new ImageView(getContext());
                int sz = dp(18);
                avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                avatar.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setOval(0, 0, view.getWidth(), view.getHeight());
                    }
                });
                avatar.setClipToOutline(true);
                LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(sz, sz);
                avLp.leftMargin = dp(6);
                row.addView(avatar, avLp);
                loadAvatarAsync(contributor.avatar, avatar);
            }

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = dp(5);
            creditsView.addView(row, rlp);
        }
        if (credits.savedOffline) {
            TextView saved = new TextView(getContext());
            saved.setText("Saved for offline listening");
            saved.setTypeface(boldFont);
            saved.setTextColor(0x5CFFFFFF);
            saved.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(12);
            lp.bottomMargin = dp(5);
            creditsView.addView(saved, lp);
        }
        TextView exp = creditLine("Lyrics experience: ", "Spicy Lyrics by Spikerko", 13f, 0x8CFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        creditsView.addView(exp, lp);
    }

    private TextView creditLine(String heading, String value, float sizeDp, int color) {
        TextView view = new TextView(getContext());
        view.setText(heading + value);
        view.setTypeface(boldFont);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        view.setLineSpacing(0f, 1.45f);
        return view;
    }

    private void linkCredit(TextView credit, String address) {
        if (address.isEmpty()) return;
        credit.setPaintFlags(credit.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        credit.setMinHeight(dp(36));
        credit.setGravity(Gravity.CENTER_VERTICAL);
        credit.setOnClickListener(view -> bridge.openProfile(address));
    }

    private void loadAvatarAsync(String url, ImageView target) {
        final WeakReference<ImageView> ref = new WeakReference<>(target);
        final Context app = getContext().getApplicationContext();
        MEDIA_WORK.execute(() -> {
            Bitmap bmp = null;
            try (InputStream in = SpicyAvatars.load(app, url)) {
                bmp = BitmapFactory.decodeStream(in);
            } catch (Throwable ignored) { }
            final Bitmap loaded = bmp;
            main.post(() -> {
                ImageView iv = ref.get();
                if (iv != null && iv.isAttachedToWindow() && loaded != null) {
                    iv.setImageBitmap(loaded);
                } else if (loaded != null && !loaded.isRecycled()) {
                    loaded.recycle();
                }
            });
        });
    }

    private void openSettingsDialog() {
        main.removeCallbacks(hideChromeTask);
        if (settingsDialog == null) {
            settingsDialog = new SpicyLyricsSettingsDialog(
                    getContext(),
                    bridge,
                    new SpicyLyricsSettingsDialog.Host() {
                        @Override
                        public SpicyNativeMotion.Config currentConfig() {
                            return motion.config().copy();
                        }

                        @Override
                        public void onConfigEdited(SpicyNativeMotion.Config next) {
                            boolean romanChanged = motion.config().romanized != next.romanized;
                            boolean horizontalChanged = motion.config().horizontal != next.horizontal;
                            motion.configure(next);
                            if (romanChanged && loadedData != null) {
                                renderCurrentData();
                            } else if (horizontalChanged) {
                                canvasView.invalidateLayout();
                            }
                            persistSettings(next);
                            settle(1500L);
                        }

                        @Override
                        public void onSaveCatalogKey(String key) {
                            bridge.setCatalogKey(key);
                        }

                        @Override
                        public void onOpenCatalogDashboard() {
                            bridge.openCatalogDashboard();
                        }

                        @Override
                        public void onClosed() {
                            wakeChrome();
                        }
                    },
                    boldFont,
                    regularFont);
        }
        settingsDialog.show();
    }

    private void persistSettings(SpicyNativeMotion.Config cfg) {
        try {
            JSONObject obj = new JSONObject()
                    .put("offset", cfg.offsetMs)
                    .put("scrollLead", cfg.scrollLeadMs)
                    .put("smooth", cfg.smoothScroll)
                    .put("horizontal", cfg.horizontal)
                    .put("romanized", cfg.romanized)
                    .put("seekCompensation", cfg.seekCompensation);
            bridge.saveLyricsSettings(obj.toString());
        } catch (Throwable ignored) { }
    }

    private void triggerAction(String name, double value) {
        if ("seek".equals(name) && !stateTrackId.isEmpty() && !trackId.isEmpty() && !stateTrackId.equals(trackId)) {
            return;
        }
        bridge.action(name, value);
    }

    private void wakeChrome() {
        setMinimal(false);
        main.removeCallbacks(hideChromeTask);
        settle(800L);
        if (hostActive && viewVisible && !inline && (settingsDialog == null || !settingsDialog.isShowing())) {
            main.postDelayed(hideChromeTask, 3000L);
        }
    }

    private void setMinimal(boolean value) {
        if (inline || minimal == value) return;
        minimal = value;
        if (value) {
            footer.animate().alpha(0f).translationY(dpF(12)).setDuration(350L).start();
        } else {
            footer.animate().alpha(1f).translationY(0f).setDuration(250L).start();
        }
        syncInsets();
        settle(600L);
    }

    private void settle(long durationMs) {
        settleUntilMs = Math.max(settleUntilMs, SystemClock.uptimeMillis() + durationMs);
        updateLoopState();
    }

    private boolean isFrameEligible() {
        return hostActive && viewVisible && isAttachedToWindow() && SpicyPerformance.analyze();
    }

    private void updateLoopState() {
        if (!isFrameEligible()) {
            stopFrameLoop();
            main.removeCallbacks(hideChromeTask);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (playing || loading || now < settleUntilMs) {
            scheduleNextFrame();
        } else {
            stopFrameLoop();
        }
    }

    private void scheduleNextFrame() {
        if (frameScheduled) return;
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void stopFrameLoop() {
        if (!frameScheduled) return;
        frameScheduled = false;
        lastFrameNs = 0L;
        nextFrameNs = 0L;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        frameScheduled = false;
        if (!isFrameEligible()) return;

        long intervalNs = playing ? 16_666_666L : 33_333_333L;
        if (lastFrameNs != 0L && (playing ? frameTimeNanos < nextFrameNs - 500_000L : frameTimeNanos - lastFrameNs < intervalNs)) {
            scheduleNextFrame();
            return;
        }
        double dt = lastFrameNs == 0L ? 0.0 : Math.min(0.1, (frameTimeNanos - lastFrameNs) / 1_000_000_000.0);
        lastFrameNs = frameTimeNanos;
        nextFrameNs = (nextFrameNs != 0L && frameTimeNanos - nextFrameNs < intervalNs)
                ? nextFrameNs + intervalNs
                : frameTimeNanos + intervalNs;

        long nowMs = SystemClock.uptimeMillis();
        double pos = playbackClock.position(nowMs);
        boolean animating = false;

        if (loading) {
            canvasView.advanceShimmer(nowMs);
            animating = true;
        } else if (loadedData != null && (playing || nowMs < settleUntilMs)) {
            boolean trackMatches = stateTrackId.isEmpty() || trackId.isEmpty() || stateTrackId.equals(trackId);
            if (trackMatches) {
                double maxScroll = viewport.maxScroll();
                double completionTop = creditsView.getVisibility() == VISIBLE ? creditsView.getTop() : -1.0;
                SpicyNativeMotion.MotionResult res = motion.update(
                        Math.max(0.0, pos - motion.config().offsetMs),
                        dt,
                        nowMs,
                        viewport.scrollY(),
                        viewport.getHeight(),
                        maxScroll,
                        completionTop,
                        getResources().getDisplayMetrics().density);
                if (res.layoutDirty) {
                    canvasView.invalidateLayout();
                }
                if (res.following) {
                    viewport.setMotionScrollY(res.scrollPosition);
                }
                canvasView.invalidate();
                animating = res.animating;
            }
        }

        if (!inline && !minimal) {
            String elapsed = formatClock(Math.round(pos));
            if (elapsedView != null && !elapsed.equals(lastElapsedText)) {
                lastElapsedText = elapsed;
                elapsedView.setText(elapsed);
            }
            if (waveScrubber != null) {
                waveScrubber.updateProgress(durationMs > 0 ? (float) (pos / durationMs) : 0f);
            }
        }

        if (playing || loading || animating || nowMs < settleUntilMs) {
            scheduleNextFrame();
        }
    }

    private void reportScroll(float y, boolean manual) {
        long now = SystemClock.uptimeMillis();
        if (now - scrollReportAtMs < 200L) return;
        scrollReportAtMs = now;
        bridge.rememberScroll(trackId, y, manual);
    }

    private static String formatClock(long ms) {
        long clamped = Math.max(0L, ms);
        long minutes = clamped / 60000L;
        long seconds = (clamped / 1000L) % 60L;
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private float dpF(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private ImageView makeCircleButton(
            Context context, int sizeDp, int bgColor, Drawable icon, String description, OnClickListener click) {
        ImageView btn = new ImageView(context);
        btn.setImageDrawable(icon);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(8);
        btn.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(bgColor);
        btn.setBackground(bg);
        btn.setContentDescription(description);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnClickListener(click);
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return btn;
    }

    private ImageView makeIconButton(
            Context context, int sizeDp, float alpha, Drawable icon, String description, OnClickListener click) {
        ImageView btn = new ImageView(context);
        btn.setImageDrawable(icon);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(10);
        btn.setPadding(pad, pad, pad, pad);
        btn.setAlpha(alpha);
        btn.setContentDescription(description);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnClickListener(click);
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return btn;
    }

    private ImageView makePlayButton(Context context) {
        ImageView btn = new ImageView(context);
        btn.setImageDrawable(new IconDrawable(IconDrawable.PLAY, 0xFF2C1826));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(18);
        btn.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xEDFFFFFF);
        btn.setBackground(bg);
        btn.setElevation(dpF(8));
        btn.setContentDescription("Play");
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnClickListener(v -> triggerAction("play", 0));
        return btn;
    }

    /** Custom vertical scroll viewport with edge fade mask and spring/fling coordination. */
    private final class LyricsViewport extends FrameLayout {
        private final OverScroller scroller;
        private final int touchSlop;
        private final int minVelocity;
        private final int maxVelocity;
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private VelocityTracker velocityTracker;
        private float scrollY;
        private float downX;
        private float downY;
        private float lastY;
        private boolean dragging;

        LyricsViewport(Context context) {
            super(context);
            scroller = new OverScroller(context);
            ViewConfiguration vc = ViewConfiguration.get(context);
            touchSlop = vc.getScaledTouchSlop();
            minVelocity = vc.getScaledMinimumFlingVelocity();
            maxVelocity = vc.getScaledMaximumFlingVelocity();
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            setWillNotDraw(false);
        }

        float scrollY() {
            return scrollY;
        }

        float maxScroll() {
            return Math.max(0f, scrollContent.getHeight() - getHeight());
        }

        void scrollToImmediate(float y) {
            scroller.forceFinished(true);
            applyScrollY(y);
        }

        void setMotionScrollY(float y) {
            if (!dragging && scroller.isFinished()) {
                applyScrollY(y);
            }
        }

        private void applyScrollY(float y) {
            float clamped = Math.max(0f, Math.min(maxScroll(), y));
            if (clamped != scrollY) {
                scrollY = clamped;
                scrollContent.setTranslationY(-scrollY);
                canvasView.invalidate();
            }
        }

        @Override
        protected void measureChildWithMargins(
                View child, int parentWidthMeasureSpec, int widthUsed, int parentHeightMeasureSpec, int heightUsed) {
            MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
            int childWidthMeasureSpec = getChildMeasureSpec(
                    parentWidthMeasureSpec,
                    getPaddingLeft() + getPaddingRight() + lp.leftMargin + lp.rightMargin + widthUsed,
                    lp.width);
            int childHeightMeasureSpec = MeasureSpec.makeMeasureSpec(
                    lp.topMargin + lp.bottomMargin, MeasureSpec.UNSPECIFIED);
            child.measure(childWidthMeasureSpec, childHeightMeasureSpec);
        }

        void clearMaskShader() {
            maskPaint.setShader(null);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            int bottomPad = inline ? dp(60) : Math.max(dp(120), Math.round(h * 0.42f));
            if (scrollContent.getPaddingBottom() != bottomPad) {
                scrollContent.setPadding(0, 0, 0, bottomPad);
            }
            updateMaskShader(h);
            applyScrollY(scrollY);
        }

        private void updateMaskShader(int h) {
            if (h <= 0) return;
            if (inline) {
                maskPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[] {0xFF000000, 0xFF000000, 0x00000000},
                        new float[] {0f, 0.55f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                maskPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[] {0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                        new float[] {0f, 0.03f, 0.76f, 0.96f},
                        Shader.TileMode.CLAMP));
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                super.dispatchDraw(canvas);
                return;
            }
            if (maskPaint.getShader() == null) {
                updateMaskShader(h);
            }
            int save = canvas.saveLayer(0f, 0f, w, h, null);
            super.dispatchDraw(canvas);
            canvas.drawRect(0f, 0f, w, h, maskPaint);
            canvas.restoreToCount(save);
        }

        @Override
        public void computeScroll() {
            if (scroller.computeScrollOffset()) {
                applyScrollY(scroller.getCurrY());
                motion.setScrollPosition(scrollY);
                motion.holdFollowing(SystemClock.uptimeMillis());
                reportScroll(scrollY, true);
                postInvalidateOnAnimation();
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                scroller.forceFinished(true);
                dragging = false;
                downX = ev.getX();
                downY = ev.getY();
                lastY = downY;
                initVelocityTracker(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float dy = ev.getY() - downY;
                float dx = ev.getX() - downX;
                // The small card in Now Playing does not scroll its lines: a vertical drag on it
                // is left to the Now Playing list, and the lines scroll only in full screen.
                if (!inline && Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    dragging = true;
                    lastY = ev.getY();
                    motion.holdFollowing(SystemClock.uptimeMillis());
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    settle(1000L);
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                dragging = false;
                recycleVelocityTracker();
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            initVelocityTracker(ev);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                scroller.forceFinished(true);
                downY = ev.getY();
                lastY = downY;
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float y = ev.getY();
                float dy = lastY - y;
                lastY = y;
                if (!inline && !dragging && Math.abs(y - downY) > touchSlop) {
                    dragging = true;
                }
                if (dragging) {
                    motion.holdFollowing(SystemClock.uptimeMillis());
                    applyScrollY(scrollY + dy);
                    motion.setScrollPosition(scrollY);
                    reportScroll(scrollY, true);
                    settle(1000L);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (dragging && velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, maxVelocity);
                    float vy = velocityTracker.getYVelocity();
                    if (Math.abs(vy) >= minVelocity) {
                        scroller.fling(0, Math.round(scrollY), 0, Math.round(-vy),
                                0, 0, 0, Math.round(maxScroll()));
                        postInvalidateOnAnimation();
                    }
                    motion.holdFollowing(SystemClock.uptimeMillis());
                    settle(1000L);
                }
                dragging = false;
                recycleVelocityTracker();
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                recycleVelocityTracker();
                return true;
            }
            return super.onTouchEvent(ev);
        }

        @Override
        public boolean onGenericMotionEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_SCROLL) {
                float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (vScroll != 0f) {
                    motion.holdFollowing(SystemClock.uptimeMillis());
                    applyScrollY(scrollY - vScroll * dpF(48));
                    motion.setScrollPosition(scrollY);
                    reportScroll(scrollY, true);
                    wakeChrome();
                    return true;
                }
            }
            return super.onGenericMotionEvent(event);
        }

        private void initVelocityTracker(MotionEvent ev) {
            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
            velocityTracker.addMovement(ev);
        }

        private void recycleVelocityTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }

    /** Canvas view drawing loading shimmer, empty status, and word/line/letter-synced lyrics. */
    private final class LyricsCanvasView extends View {
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF shimmerRect = new RectF();
        private final Matrix shaderMatrix = new Matrix();
        private final LinearGradient lineSweepShader = new LinearGradient(
                0f, 0f, 0.16f, 0f, 0xFFFFFFFF, 0x80FFFFFF, Shader.TileMode.CLAMP);
        private final LinearGradient leadWordShader = new LinearGradient(
                0f, 0f, 0.20f, 0f, 0xD9FFFFFF, 0x80FFFFFF, Shader.TileMode.CLAMP);
        private final LinearGradient bgWordShader = new LinearGradient(
                0f, 0f, 0.20f, 0f, 0x99FFFFFF, 0x4DFFFFFF, Shader.TileMode.CLAMP);
        private final BlurMaskFilter[] blurFilters = new BlurMaskFilter[8];
        private final RowTouchHelper touchHelper;

        private List<SpicyNativeMotion.RowState> rows = new ArrayList<>();
        private boolean isLoading = true;
        private String emptyMessage = "Finding your lyrics…";
        private StaticLayout emptyLayout;
        private boolean layoutDirty = true;
        private int measuredWidth;
        private int computedHeight;
        private float shimmerPhase;
        private long lastTapX = -1L;
        private float downX;
        private float downY;

        LyricsCanvasView(Context context) {
            super(context);
            touchHelper = new RowTouchHelper(this);
            ViewCompat.setAccessibilityDelegate(this, touchHelper);
            setFocusable(true);
        }

        void setEmptyOrLoading(boolean loadingState, String message) {
            isLoading = loadingState;
            emptyMessage = message == null ? "" : message;
            rows = java.util.Collections.emptyList();
            layoutDirty = true;
            requestLayout();
            invalidate();
            touchHelper.invalidateRoot();
        }

        void setLyricsRows(List<SpicyNativeMotion.RowState> nextRows) {
            isLoading = false;
            rows = nextRows == null ? java.util.Collections.emptyList() : nextRows;
            layoutDirty = true;
            requestLayout();
            invalidate();
            touchHelper.invalidateRoot();
        }

        void invalidateLayout() {
            layoutDirty = true;
            requestLayout();
            invalidate();
        }

        void releaseGraphicsMemory() {
            emptyLayout = null;
            shimmerPaint.setShader(null);
            textPaint.setShader(null);
            textPaint.setMaskFilter(null);
            for (int i = 0; i < blurFilters.length; i++) {
                blurFilters[i] = null;
            }
            for (SpicyNativeMotion.RowState row : rows) {
                row.staticLayout = null;
                row.visualSegments.clear();
            }
            layoutDirty = true;
        }

        void advanceShimmer(long nowMs) {
            shimmerPhase = (nowMs % 1800L) / 1800f;
            invalidate();
        }

        @Override
        protected boolean dispatchHoverEvent(MotionEvent event) {
            return touchHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return touchHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event);
        }

        @Override
        protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
            touchHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            if (w <= 0) w = dp(320);
            if (layoutDirty || w != measuredWidth) {
                layoutRows(w);
            }
            setMeasuredDimension(w, Math.max(dp(40), computedHeight));
        }

        private void layoutRows(int width) {
            measuredWidth = width;
            layoutDirty = false;
            int padH = dp(inline ? 22 : 25);
            int padTop = dp(inline ? 12 : 28);
            int availWidth = Math.max(dp(80), width - padH * 2);

            if (isLoading) {
                emptyLayout = null;
                computedHeight = padTop + dp(6) + 4 * dp(30) + 3 * dp(24);
                return;
            }
            if (rows.isEmpty()) {
                textPaint.setTypeface(boldFont);
                textPaint.setTextSize(dpF(25));
                textPaint.setLetterSpacing(-0.016f);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float natural = fm.descent - fm.ascent;
                float extra = Math.max(0f, dpF(25) * 1.35f - natural);
                emptyLayout = StaticLayout.Builder
                        .obtain(emptyMessage, 0, emptyMessage.length(), textPaint, availWidth)
                        .setAlignment(alignmentFor(0, false, SpicyNativeMotion.isRtl(emptyMessage)))
                        .setLineSpacing(extra, 1.0f)
                        .build();
                computedHeight = padTop + emptyLayout.getHeight();
                return;
            }

            emptyLayout = null;
            SpicyNativeMotion.Config cfg = motion.config();
            float baseSize = inline ? dpF(25) : clamp(dpF(32), width * 0.0865f, dpF(54));
            float leadSize = baseSize * (cfg.sizePercent / 100f);
            float bgSize = leadSize * 0.75f;
            float gapEm = cfg.spacing == 0 ? 0.30f : cfg.spacing == 2 ? 0.90f : 0.55f;
            float leadMargin = (inline && cfg.spacing == 1) ? dpF(18) : leadSize * gapEm;
            boolean duet = motion.hasDuet() && !cfg.horizontal;
            float duetInset = duet ? availWidth * 0.05f : 0f;

            float cursorY = padTop;
            for (int i = 0; i < rows.size(); i++) {
                SpicyNativeMotion.RowState row = rows.get(i);
                boolean isBg = row.kind == SpicyNativeMotion.RowKind.BACKGROUND;
                if (isBg && i > 0 && rows.get(i - 1).kind == SpicyNativeMotion.RowKind.LEAD) {
                    cursorY = Math.max(padTop, cursorY - Math.min(dpF(13), leadMargin * 0.65f));
                }
                row.top = cursorY;

                if (row.kind == SpicyNativeMotion.RowKind.GAP) {
                    if (row.gapHidden) {
                        row.height = 0f;
                        row.bottomMargin = 0f;
                    } else {
                        row.height = leadSize * 1.3f;
                        row.bottomMargin = leadSize * 0.55f;
                        cursorY += row.height + row.bottomMargin;
                    }
                    continue;
                }

                float fontSize = isBg ? bgSize : leadSize;
                float rowWidth = Math.max(dpF(60), availWidth - duetInset);
                int alignCode = effectiveAlignment(cfg.align, row.line.opposite, row.rightToLeft);
                textPaint.setTypeface(isBg || !cfg.bold ? regularFont : boldFont);
                textPaint.setTextSize(fontSize);
                textPaint.setLetterSpacing(isBg ? -0.014f : 0f);

                if (row.animatedWords.isEmpty()) {
                    Paint.FontMetrics fm = textPaint.getFontMetrics();
                    float natural = fm.descent - fm.ascent;
                    float extra = Math.max(0f, fontSize * 1.181818f - natural);
                    Layout.Alignment la = alignCode == 1
                            ? Layout.Alignment.ALIGN_CENTER
                            : alignCode == 2
                                    ? Layout.Alignment.ALIGN_OPPOSITE
                                    : Layout.Alignment.ALIGN_NORMAL;
                    StaticLayout sl = StaticLayout.Builder
                            .obtain(row.line.text, 0, row.line.text.length(), textPaint, Math.round(rowWidth))
                            .setAlignment(la)
                            .setLineSpacing(extra, 1.0f)
                            .setIncludePad(false)
                            .build();
                    row.staticLayout = sl;
                    row.height = sl.getHeight();
                } else {
                    row.staticLayout = null;
                    layoutSyllableRow(row, textPaint, fontSize, rowWidth, alignCode, cfg.horizontal);
                }

                row.textHeight = row.height;
                row.translationLayout = null;
                if (!isBg && row.line.translation != null && !row.line.translation.isEmpty()) {
                    textPaint.setTypeface(regularFont);
                    textPaint.setTextSize(fontSize * 0.5f);
                    textPaint.setLetterSpacing(0f);
                    Layout.Alignment ta = alignCode == 1 ? Layout.Alignment.ALIGN_CENTER
                            : alignCode == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
                    StaticLayout translation = StaticLayout.Builder
                            .obtain(row.line.translation, 0, row.line.translation.length(), textPaint, Math.round(rowWidth))
                            .setAlignment(ta)
                            .setIncludePad(false)
                            .build();
                    row.translationLayout = translation;
                    row.height += fontSize * 0.18f + translation.getHeight();
                }
                row.bottomMargin = isBg ? dpF(25) : leadMargin;
                cursorY += row.height + row.bottomMargin;
            }
            computedHeight = Math.round(cursorY);
        }

        private void layoutSyllableRow(
                SpicyNativeMotion.RowState row,
                TextPaint paint,
                float fontSize,
                float availWidth,
                int alignCode,
                boolean horizontal) {
            row.visualSegments.clear();
            Paint.FontMetrics fm = paint.getFontMetrics();
            float lineHeight = Math.max(fm.descent - fm.ascent, fontSize * 1.181818f);
            float baselineOffset = -fm.ascent + (lineHeight - (fm.descent - fm.ascent)) * 0.5f;

            // Measure each token and its emphatic letters first.
            for (SpicyNativeMotion.GlyphState token : row.tokens) {
                token.layoutWidth = paint.measureText(token.text);
                if (!token.letters.isEmpty()) {
                    float lx = 0f;
                    for (SpicyNativeMotion.GlyphState letter : token.letters) {
                        letter.layoutWidth = paint.measureText(letter.text);
                        letter.layoutX = lx;
                        lx += letter.layoutWidth;
                    }
                    token.layoutWidth = lx;
                }
            }

            if (horizontal) {
                SpicyNativeMotion.VisualSegment seg = new SpicyNativeMotion.VisualSegment();
                float cursorX = 0f;
                if (row.rightToLeft) {
                    for (int i = row.tokens.size() - 1; i >= 0; i--) {
                        SpicyNativeMotion.GlyphState token = row.tokens.get(i);
                        placeTokenInSegment(seg, token, cursorX, 0);
                        cursorX += token.layoutWidth;
                    }
                } else {
                    for (SpicyNativeMotion.GlyphState token : row.tokens) {
                        placeTokenInSegment(seg, token, cursorX, 0);
                        cursorX += token.layoutWidth;
                    }
                }
                seg.width = cursorX;
                seg.baselineOffsetY = baselineOffset;
                seg.xOffset = alignCode == 2 && cursorX < availWidth
                        ? availWidth - cursorX
                        : alignCode == 1 && cursorX < availWidth
                                ? (availWidth - cursorX) * 0.5f
                                : 0f;
                row.visualSegments.add(seg);
                row.windowWidth = availWidth;
                row.panLimit = Math.max(0f, cursorX - availWidth);
                row.height = lineHeight;
                return;
            }

            row.windowWidth = availWidth;
            row.panLimit = 0f;

            // Break tokens into word-groups (matching .spicy-word-group) and wrap cleanly.
            List<List<SpicyNativeMotion.GlyphState>> groups = new ArrayList<>();
            List<SpicyNativeMotion.GlyphState> currentGroup = null;
            for (SpicyNativeMotion.GlyphState token : row.tokens) {
                if (token.isSeparator && token.isSpace) {
                    if (currentGroup != null) {
                        groups.add(currentGroup);
                        currentGroup = null;
                    }
                    List<SpicyNativeMotion.GlyphState> spaceGroup = new ArrayList<>(1);
                    spaceGroup.add(token);
                    groups.add(spaceGroup);
                } else {
                    if (currentGroup == null) currentGroup = new ArrayList<>();
                    currentGroup.add(token);
                }
            }
            if (currentGroup != null) groups.add(currentGroup);

            SpicyNativeMotion.VisualSegment seg = new SpicyNativeMotion.VisualSegment();
            seg.baselineOffsetY = baselineOffset;
            float lineX = 0f;
            int lineIdx = 0;

            for (List<SpicyNativeMotion.GlyphState> group : groups) {
                float groupWidth = 0f;
                for (SpicyNativeMotion.GlyphState g : group) groupWidth += g.layoutWidth;
                boolean spaceOnly = group.size() == 1 && group.get(0).isSeparator && group.get(0).isSpace;

                if (spaceOnly && lineX == 0f) {
                    continue;
                }
                if (!spaceOnly && lineX > 0f && lineX + groupWidth > availWidth + 1f) {
                    seg.width = lineX;
                    row.visualSegments.add(seg);
                    lineIdx++;
                    seg = new SpicyNativeMotion.VisualSegment();
                    seg.baselineOffsetY = lineIdx * lineHeight + baselineOffset;
                    lineX = 0f;
                }
                if (!spaceOnly && groupWidth > availWidth + 1f) {
                    // Overlong group: wrap token by token.
                    for (SpicyNativeMotion.GlyphState token : group) {
                        if (lineX > 0f && lineX + token.layoutWidth > availWidth + 1f) {
                            seg.width = lineX;
                            row.visualSegments.add(seg);
                            lineIdx++;
                            seg = new SpicyNativeMotion.VisualSegment();
                            seg.baselineOffsetY = lineIdx * lineHeight + baselineOffset;
                            lineX = 0f;
                        }
                        placeTokenInSegment(seg, token, lineX, lineIdx);
                        lineX += token.layoutWidth;
                    }
                } else {
                    for (SpicyNativeMotion.GlyphState token : group) {
                        placeTokenInSegment(seg, token, lineX, lineIdx);
                        lineX += token.layoutWidth;
                    }
                }
            }
            if (!seg.tokens.isEmpty() || row.visualSegments.isEmpty()) {
                seg.width = lineX;
                row.visualSegments.add(seg);
            }

            for (SpicyNativeMotion.VisualSegment s : row.visualSegments) {
                if (alignCode == 1) {
                    s.xOffset = Math.max(0f, (availWidth - s.width) * 0.5f);
                } else if (alignCode == 2) {
                    s.xOffset = Math.max(0f, availWidth - s.width);
                } else {
                    s.xOffset = 0f;
                }
            }
            row.height = row.visualSegments.size() * lineHeight;
        }

        private void placeTokenInSegment(
                SpicyNativeMotion.VisualSegment seg,
                SpicyNativeMotion.GlyphState token,
                float x,
                int lineIdx) {
            token.layoutX = x;
            token.trackLeft = x;
            token.visualLine = lineIdx;
            if (!token.letters.isEmpty()) {
                float lx = x;
                for (SpicyNativeMotion.GlyphState l : token.letters) {
                    l.layoutX = lx;
                    l.trackLeft = lx;
                    l.visualLine = lineIdx;
                    lx += l.layoutWidth;
                }
            }
            seg.tokens.add(token);
        }

        private Layout.Alignment alignmentFor(int userAlign, boolean opposite, boolean rtl) {
            int code = effectiveAlignment(userAlign, opposite, rtl);
            if (code == 1) return Layout.Alignment.ALIGN_CENTER;
            if (code == 2) return Layout.Alignment.ALIGN_OPPOSITE;
            return Layout.Alignment.ALIGN_NORMAL;
        }

        private int effectiveAlignment(int userAlign, boolean opposite, boolean rtl) {
            if (userAlign == 1) return 1;
            if (userAlign == 2) return opposite ? 0 : 2;
            return (opposite || rtl) ? 2 : 0;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            if (w <= 0) return;
            if (layoutDirty) layoutRows(w);

            int padH = dp(inline ? 22 : 25);
            int padTop = dp(inline ? 12 : 28);
            int availWidth = Math.max(dp(80), w - padH * 2);

            if (isLoading) {
                drawLoadingShimmer(canvas, padH, padTop, availWidth);
                return;
            }
            if (rows.isEmpty() && emptyLayout != null) {
                canvas.save();
                canvas.translate(padH, padTop);
                textPaint.setTypeface(boldFont);
                textPaint.setTextSize(dpF(25));
                textPaint.setLetterSpacing(-0.016f);
                textPaint.setColor(0xCCFFFFFF);
                textPaint.setShader(null);
                textPaint.setMaskFilter(null);
                textPaint.clearShadowLayer();
                emptyLayout.draw(canvas);
                canvas.restore();
                return;
            }

            SpicyNativeMotion.Config cfg = motion.config();
            float baseSize = inline ? dpF(25) : clamp(dpF(32), w * 0.0865f, dpF(54));
            float leadSize = baseSize * (cfg.sizePercent / 100f);
            float bgSize = leadSize * 0.75f;
            boolean duet = motion.hasDuet() && !cfg.horizontal;
            float duetInset = duet ? availWidth * 0.05f : 0f;

            float viewTop = viewport.scrollY() - viewport.getHeight() * 0.5f;
            float viewBottom = viewport.scrollY() + viewport.getHeight() * 1.5f;

            for (SpicyNativeMotion.RowState row : rows) {
                if (row.kind == SpicyNativeMotion.RowKind.GAP && row.gapHidden) continue;
                if (row.top + row.height < viewTop || row.top > viewBottom) continue;

                boolean isBg = row.kind == SpicyNativeMotion.RowKind.BACKGROUND;
                float fontSize = isBg ? bgSize : leadSize;
                int alignCode = effectiveAlignment(cfg.align, row.line.opposite, row.rightToLeft);
                float leftEdge = padH + (duet && row.line.opposite ? duetInset : 0f);
                float rowWidth = Math.max(dpF(60), availWidth - duetInset);

                if (row.kind == SpicyNativeMotion.RowKind.GAP) {
                    drawDotsRow(canvas, row, leftEdge, rowWidth, alignCode, leadSize);
                    continue;
                }

                textPaint.setTypeface(isBg || !cfg.bold ? regularFont : boldFont);
                textPaint.setTextSize(fontSize);
                textPaint.setLetterSpacing(isBg ? -0.014f : 0f);

                BlurMaskFilter blurFilter = null;
                if (row.blurRadiusPx >= 0.75f) {
                    int bucket = Math.min(7, Math.max(1, Math.round(row.blurRadiusPx)));
                    if (blurFilters[bucket] == null) {
                        blurFilters[bucket] = new BlurMaskFilter(bucket, BlurMaskFilter.Blur.NORMAL);
                    }
                    blurFilter = blurFilters[bucket];
                }

                float scale = row.active ? row.actualScale * 1.025f : row.actualScale;
                float pivotX = alignCode == 1 ? leftEdge + rowWidth * 0.5f
                        : alignCode == 2 ? leftEdge + rowWidth : leftEdge;
                float pivotY = row.top + row.height * 0.5f;

                canvas.save();
                canvas.translate(0f, row.actualY * fontSize);
                if (Math.abs(scale - 1f) > 0.0005f) {
                    canvas.scale(scale, scale, pivotX, pivotY);
                }

                if (row.staticLayout instanceof StaticLayout) {
                    drawLineOrStaticRow(
                            canvas, row, (StaticLayout) row.staticLayout, leftEdge, blurFilter);
                } else {
                    drawSyllableRow(
                            canvas, row, leftEdge, rowWidth, fontSize, isBg, blurFilter, cfg.horizontal);
                }
                if (row.translationLayout instanceof StaticLayout) {
                    textPaint.setTypeface(regularFont);
                    textPaint.setTextSize(fontSize * 0.5f);
                    textPaint.setLetterSpacing(0f);
                    textPaint.setShader(null);
                    textPaint.setMaskFilter(blurFilter);
                    textPaint.setColor(0xFFFFFFFF);
                    textPaint.setAlpha(Math.round(255 * Math.min(1f, row.opacity) * 0.66f));
                    canvas.save();
                    canvas.translate(leftEdge, row.top + row.textHeight + fontSize * 0.18f);
                    ((StaticLayout) row.translationLayout).draw(canvas);
                    canvas.restore();
                    textPaint.setMaskFilter(null);
                    textPaint.setAlpha(255);
                }
                canvas.restore();
            }
        }

        private void drawLoadingShimmer(Canvas canvas, float padH, float padTop, float availWidth) {
            float[] ratios = {1f, 0.72f, 0.92f, 0.55f};
            float barH = dpF(30);
            float gap = dpF(24);
            float radius = dpF(8);
            float sweepX = (1f - 2f * shimmerPhase) * availWidth;
            shimmerPaint.setShader(new LinearGradient(
                    sweepX, 0f, sweepX + availWidth, 0f,
                    new int[] {0x10FFFFFF, 0x25FFFFFF, 0x10FFFFFF},
                    new float[] {0.2f, 0.5f, 0.8f},
                    Shader.TileMode.CLAMP));
            for (int i = 0; i < ratios.length; i++) {
                float y = padTop + dpF(6) + i * (barH + gap);
                shimmerRect.set(padH, y, padH + availWidth * ratios[i], y + barH);
                canvas.drawRoundRect(shimmerRect, radius, radius, shimmerPaint);
            }
        }

        private void drawDotsRow(
                Canvas canvas,
                SpicyNativeMotion.RowState row,
                float leftEdge,
                float rowWidth,
                int alignCode,
                float fontSize) {
            float dotRadius = fontSize * 0.13f;
            float spacing = fontSize * 0.45f;
            float groupWidth = dotRadius * 6f + spacing * 2f;
            float startX = alignCode == 1
                    ? leftEdge + (rowWidth - groupWidth) * 0.5f + dotRadius
                    : alignCode == 2
                            ? leftEdge + rowWidth - groupWidth + dotRadius
                            : leftEdge + dotRadius;
            float centerY = row.top + row.height * 0.5f;
            for (int i = 0; i < row.animatedWords.size(); i++) {
                SpicyNativeMotion.GlyphState dot = row.animatedWords.get(i);
                float cx = startX + i * (dotRadius * 2f + spacing);
                float cy = centerY + dot.actualY * fontSize;
                int alpha = Math.max(0, Math.min(255, Math.round(dot.dotOpacity * row.opacity * 255f)));
                dotPaint.setColor((alpha << 24) | 0xFFFFFF);
                if (dot.actualGlow > 0.05f) {
                    int glowAlpha = Math.max(0, Math.min(230, Math.round(dot.actualGlow * 0.9f * 255f)));
                    dotPaint.setShadowLayer(dpF(4) + dot.actualGlow * dpF(6), 0f, 0f, (glowAlpha << 24) | 0xFFFFFF);
                } else {
                    dotPaint.clearShadowLayer();
                }
                canvas.drawCircle(cx, cy, dotRadius * dot.actualScale, dotPaint);
            }
            dotPaint.clearShadowLayer();
        }

        private void drawLineOrStaticRow(
                Canvas canvas,
                SpicyNativeMotion.RowState row,
                StaticLayout sl,
                float leftEdge,
                BlurMaskFilter blurFilter) {
            int alpha = Math.max(0, Math.min(255, Math.round(row.opacity * 255f)));
            textPaint.setMaskFilter(blurFilter);
            if (row.active && !"Static".equals(motion.mode()) && !"Instrumental".equals(motion.mode())) {
                float fill = row.actualFill;
                float bandLeft = fill * sl.getWidth() - sl.getWidth() * 0.08f;
                shaderMatrix.reset();
                shaderMatrix.setScale(Math.max(1f, sl.getWidth()), 1f);
                shaderMatrix.postTranslate(bandLeft, 0f);
                lineSweepShader.setLocalMatrix(shaderMatrix);
                textPaint.setShader(lineSweepShader);
                textPaint.setColor(0xFFFFFFFF);
                if (row.actualGlow > 0.02f) {
                    int gAlpha = Math.max(0, Math.min(200, Math.round(row.actualGlow * 0.5f * 255f)));
                    textPaint.setShadowLayer(dpF(4) + row.actualGlow * dpF(8), 0f, 0f, (gAlpha << 24) | 0xFFFFFF);
                } else {
                    textPaint.clearShadowLayer();
                }
            } else {
                textPaint.setShader(null);
                textPaint.clearShadowLayer();
                textPaint.setColor((alpha << 24) | 0xFFFFFF);
            }
            canvas.save();
            canvas.translate(leftEdge, row.top);
            sl.draw(canvas);
            canvas.restore();
            textPaint.setShader(null);
            textPaint.setMaskFilter(null);
            textPaint.clearShadowLayer();
        }

        private void drawSyllableRow(
                Canvas canvas,
                SpicyNativeMotion.RowState row,
                float leftEdge,
                float rowWidth,
                float fontSize,
                boolean isBg,
                BlurMaskFilter blurFilter,
                boolean horizontal) {
            textPaint.setMaskFilter(blurFilter);
            if (horizontal) {
                canvas.save();
                canvas.clipRect(leftEdge, row.top - fontSize * 0.3f, leftEdge + rowWidth, row.top + row.height + fontSize * 0.3f);
                canvas.translate(-row.panPosition, 0f);
            }
            float activeAlpha = isBg ? 0.60f : 0.85f;
            float endAlpha = isBg ? 0.30f : 0.50f;
            LinearGradient wordShader = isBg ? bgWordShader : leadWordShader;

            for (SpicyNativeMotion.VisualSegment seg : row.visualSegments) {
                float segBaseX = leftEdge + seg.xOffset;
                float segBaseY = row.top + seg.baselineOffsetY;
                for (SpicyNativeMotion.GlyphState token : seg.tokens) {
                    if (token.isSeparator) {
                        int sepAlpha = Math.max(0, Math.min(255, Math.round(row.opacity * 255f)));
                        textPaint.setShader(null);
                        textPaint.clearShadowLayer();
                        textPaint.setColor((sepAlpha << 24) | 0xFFFFFF);
                        canvas.drawText(token.text, segBaseX + token.layoutX, segBaseY, textPaint);
                        continue;
                    }
                    if (!token.letters.isEmpty()) {
                        for (SpicyNativeMotion.GlyphState letter : token.letters) {
                            drawGlyph(canvas, row, letter, segBaseX, segBaseY, fontSize, activeAlpha, endAlpha, wordShader);
                        }
                    } else {
                        drawGlyph(canvas, row, token, segBaseX, segBaseY, fontSize, activeAlpha, endAlpha, wordShader);
                    }
                }
            }
            textPaint.setShader(null);
            textPaint.setMaskFilter(null);
            textPaint.clearShadowLayer();
            if (horizontal) {
                canvas.restore();
            }
        }

        private void drawGlyph(
                Canvas canvas,
                SpicyNativeMotion.RowState row,
                SpicyNativeMotion.GlyphState glyph,
                float segBaseX,
                float segBaseY,
                float fontSize,
                float activeAlpha,
                float endAlpha,
                LinearGradient wordShader) {
            float x = segBaseX + glyph.layoutX;
            float y = segBaseY + glyph.actualY * fontSize;
            float s = glyph.actualScale;
            boolean useTransform = Math.abs(s - 1f) > 0.0005f;
            if (useTransform) {
                canvas.save();
                canvas.scale(s, s, x + glyph.layoutWidth * 0.5f, segBaseY);
            }

            if (glyph.actualFill <= 0.001f || glyph.actualFill >= 0.999f) {
                float a = glyph.actualFill >= 0.999f ? activeAlpha : endAlpha;
                int finalAlpha = Math.max(0, Math.min(255, Math.round(a * row.opacity * 255f)));
                textPaint.setShader(null);
                textPaint.setColor((finalAlpha << 24) | 0xFFFFFF);
            } else {
                float w = Math.max(1f, glyph.layoutWidth);
                shaderMatrix.reset();
                if (row.rightToLeft) {
                    shaderMatrix.setScale(-w, 1f);
                    shaderMatrix.postTranslate(x + w - (glyph.actualFill * 1.2f - 0.2f) * w, 0f);
                } else {
                    shaderMatrix.setScale(w, 1f);
                    shaderMatrix.postTranslate(x + (glyph.actualFill * 1.2f - 0.2f) * w, 0f);
                }
                wordShader.setLocalMatrix(shaderMatrix);
                textPaint.setShader(wordShader);
                int rowA = Math.max(0, Math.min(255, Math.round(row.opacity * 255f)));
                textPaint.setColor((rowA << 24) | 0xFFFFFF);
            }

            if (glyph.actualGlow > 0.02f) {
                int glowAlpha = Math.max(0, Math.min(220, Math.round(glyph.actualGlow * 0.75f * row.opacity * 255f)));
                textPaint.setShadowLayer(dpF(3) + glyph.actualGlow * dpF(6), 0f, 0f, (glowAlpha << 24) | 0xFFFFFF);
            } else {
                textPaint.clearShadowLayer();
            }

            canvas.drawText(glyph.text, x, y, textPaint);
            if (useTransform) {
                canvas.restore();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                lastTapX = SystemClock.uptimeMillis();
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (Math.hypot(dx, dy) <= ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    handleTap(event.getY());
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        private void handleTap(float y) {
            if (isLoading || rows.isEmpty()) return;
            if (inline) {
                triggerAction("expand", 0);
                return;
            }
            int idx = rowIndexAtY(y);
            if (idx >= 0) {
                activateRow(idx);
            }
        }

        int rowIndexAtY(float y) {
            for (int i = 0; i < rows.size(); i++) {
                SpicyNativeMotion.RowState r = rows.get(i);
                if (r.kind == SpicyNativeMotion.RowKind.GAP && r.gapHidden) continue;
                if (y >= r.top && y <= r.top + r.height + r.bottomMargin * 0.5f) {
                    return i;
                }
            }
            return -1;
        }

        void activateRow(int index) {
            if (index < 0 || index >= rows.size()) return;
            SpicyNativeMotion.RowState row = rows.get(index);
            if (row.kind == SpicyNativeMotion.RowKind.GAP
                    || "Static".equals(motion.mode())
                    || "Instrumental".equals(motion.mode())) {
                return;
            }
            if (inline) {
                triggerAction("expand", 0);
                return;
            }
            motion.resumeFollowing();
            long comp = motion.config().seekCompensation ? 300L : 0L;
            triggerAction("seek", Math.max(0L, row.line.startMs - comp));
            settle(1000L);
        }

        private final class RowTouchHelper extends ExploreByTouchHelper {
            RowTouchHelper(View host) {
                super(host);
            }

            @Override
            protected int getVirtualViewAt(float x, float y) {
                int idx = rowIndexAtY(y);
                return idx >= 0 ? idx : INVALID_ID;
            }

            @Override
            protected void getVisibleVirtualViews(List<Integer> virtualViewIds) {
                for (int i = 0; i < rows.size(); i++) {
                    SpicyNativeMotion.RowState row = rows.get(i);
                    if (row.kind == SpicyNativeMotion.RowKind.GAP && row.gapHidden) continue;
                    virtualViewIds.add(i);
                }
            }

            @Override
            protected void onPopulateNodeForVirtualView(int virtualViewId, AccessibilityNodeInfoCompat node) {
                if (virtualViewId < 0 || virtualViewId >= rows.size()) {
                    node.setContentDescription("");
                    node.setBoundsInParent(new Rect(0, 0, 1, 1));
                    return;
                }
                SpicyNativeMotion.RowState row = rows.get(virtualViewId);
                boolean plain = "Static".equals(motion.mode()) || "Instrumental".equals(motion.mode());
                boolean gap = row.kind == SpicyNativeMotion.RowKind.GAP;
                node.setContentDescription(gap ? "Instrumental interlude" : row.line.text);
                node.setSelected(row.active);
                node.setBoundsInParent(new Rect(
                        0,
                        Math.max(0, Math.round(row.top)),
                        Math.max(1, getWidth()),
                        Math.max(1, Math.round(row.top + Math.max(1f, row.height)))));
                if (!gap && !plain) {
                    node.setClickable(true);
                    node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK);
                }
            }

            @Override
            protected boolean onPerformActionForVirtualView(int virtualViewId, int action, Bundle arguments) {
                if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                    activateRow(virtualViewId);
                    sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED);
                    return true;
                }
                return false;
            }
        }
    }

    /** Interactive scrubber bar matching #wave in Renderer.ts. */
    private final class WaveScrubberView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress;

        WaveScrubberView(Context context) {
            super(context);
            trackPaint.setColor(0x38FFFFFF);
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            activePaint.setColor(0xEDFFFFFF);
            activePaint.setStrokeCap(Paint.Cap.ROUND);
            thumbPaint.setColor(0xFFFFFFFF);
            setContentDescription("Playback progress. Drag to seek");
            setFocusable(true);
        }

        void updateProgress(float value) {
            float clamped = Math.max(0f, Math.min(1f, value));
            if (Math.abs(clamped - progress) >= 0.001f) {
                progress = clamped;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float stroke = dpF(3);
            float thumbR = dpF(4);
            trackPaint.setStrokeWidth(stroke);
            activePaint.setStrokeWidth(stroke);
            float left = thumbR;
            float right = Math.max(left, w - thumbR);
            float cy = h * 0.5f;
            float point = left + progress * (right - left);
            canvas.drawLine(left, cy, right, cy, trackPaint);
            canvas.drawLine(left, cy, point, cy, activePaint);
            canvas.drawCircle(point, cy, thumbR, thumbPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                wakeChrome();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                float ratio = getWidth() > 0 ? Math.max(0f, Math.min(1f, event.getX() / getWidth())) : 0f;
                updateProgress(ratio);
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
                    motion.resumeFollowing();
                    triggerAction("seek", ratio * durationMs);
                    settle(1000L);
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                triggerAction("seek", Math.min(durationMs, positionMs + 5000L));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                triggerAction("seek", Math.max(0L, positionMs - 5000L));
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
    }

    /** Vinyl-ring radial placeholder matching #art in style.css before artwork loads. */
    private static final class PlaceholderArtDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastW = -1;
        private int lastH = -1;

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            if (b.width() != lastW || b.height() != lastH) {
                lastW = b.width();
                lastH = b.height();
                paint.setShader(new RadialGradient(
                        b.exactCenterX(),
                        b.exactCenterY(),
                        Math.max(1f, Math.max(b.width(), b.height()) * 0.5f),
                        new int[] {0x14FFFFFF, 0xFF211B2B, 0x0BFFFFFF, 0xFF211B2B, 0x0BFFFFFF, 0xFF211B2B},
                        new float[] {0.06f, 0.25f, 0.28f, 0.42f, 0.45f, 1.0f},
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRect(b, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Vector icon drawable matching the 24x24 SVG paths in index.html. */
    private static final class IconDrawable extends Drawable {
        static final int SETTINGS = 0;
        static final int PREVIOUS = 1;
        static final int PLAY = 2;
        static final int PAUSE = 3;
        static final int NEXT = 4;
        static final int EXPAND = 5;
        static final int COLLAPSE = 6;

        private final int kind;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        IconDrawable(int kind, int color) {
            this.kind = kind;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(2f);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(color);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float sx = b.width() / 24f;
            float sy = b.height() / 24f;
            float s = Math.min(sx, sy);
            canvas.save();
            canvas.translate(b.left + (b.width() - 24f * s) * 0.5f, b.top + (b.height() - 24f * s) * 0.5f);
            canvas.scale(s, s);
            path.reset();
            switch (kind) {
                case SETTINGS:
                    canvas.drawLine(4f, 7f, 20f, 7f, stroke);
                    canvas.drawLine(4f, 17f, 20f, 17f, stroke);
                    canvas.drawCircle(9f, 7f, 3f, stroke);
                    canvas.drawCircle(15f, 17f, 3f, stroke);
                    break;
                case PREVIOUS:
                    canvas.drawRect(5f, 5f, 7f, 19f, fill);
                    path.moveTo(19f, 5f);
                    path.lineTo(19f, 19f);
                    path.lineTo(8f, 12f);
                    path.close();
                    canvas.drawPath(path, fill);
                    break;
                case PLAY:
                    path.moveTo(8f, 5f);
                    path.lineTo(8f, 19f);
                    path.lineTo(19f, 12f);
                    path.close();
                    canvas.drawPath(path, fill);
                    break;
                case PAUSE:
                    canvas.drawRect(6f, 5f, 10f, 19f, fill);
                    canvas.drawRect(14f, 5f, 18f, 19f, fill);
                    break;
                case NEXT:
                    canvas.drawRect(17f, 5f, 19f, 19f, fill);
                    path.moveTo(5f, 5f);
                    path.lineTo(5f, 19f);
                    path.lineTo(16f, 12f);
                    path.close();
                    canvas.drawPath(path, fill);
                    break;
                case EXPAND:
                    path.moveTo(8f, 3f); path.lineTo(3f, 3f); path.lineTo(3f, 8f);
                    path.moveTo(16f, 3f); path.lineTo(21f, 3f); path.lineTo(21f, 8f);
                    path.moveTo(3f, 16f); path.lineTo(3f, 21f); path.lineTo(8f, 21f);
                    path.moveTo(16f, 21f); path.lineTo(21f, 21f); path.lineTo(21f, 16f);
                    canvas.drawPath(path, stroke);
                    break;
                case COLLAPSE:
                    path.moveTo(3f, 8f); path.lineTo(8f, 8f); path.lineTo(8f, 3f);
                    path.moveTo(16f, 3f); path.lineTo(16f, 8f); path.lineTo(21f, 8f);
                    path.moveTo(8f, 21f); path.lineTo(8f, 16f); path.lineTo(3f, 16f);
                    path.moveTo(16f, 21f); path.lineTo(16f, 16f); path.lineTo(21f, 16f);
                    canvas.drawPath(path, stroke);
                    break;
                default:
                    break;
            }
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { stroke.setColorFilter(colorFilter); fill.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
