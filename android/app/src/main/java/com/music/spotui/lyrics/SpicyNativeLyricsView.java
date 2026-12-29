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

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.StaticLayout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.RequiresApi;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;
import com.music.spotui.lyrics.studio.ClassicLyricsSettings;
import com.music.spotui.stream.Lang;
import com.music.spotui.ui.components.TextFrameLoop;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/**
 * The "Classic" lyrics style: the look and motion of the web page in {@code assets/spicy}, drawn by
 * a view. The page needs a browser process of its own and used about 2 W more on a Pixel 7a; it is
 * shown when this view cannot be created. A TV shows the wide layout of the page: only the lines
 * and the settings, beside the cover and the player bar of the TV's own page.
 */
final class SpicyNativeLyricsView extends FrameLayout implements LyricsSurface {

    private final boolean inline;
    /** The wide layout of a TV. */
    private final boolean stage;
    private final SpicyLyrics.Bridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final SpicyNativeMotion.PlaybackClock playbackClock = new SpicyNativeMotion.PlaybackClock();
    private final SpicyNativeMotion.MotionController motion = new SpicyNativeMotion.MotionController();

    private final LyricsMeasures measures;
    private final LyricsHeader header;
    private final LyricsCover cover;
    private final LyricsViewport viewport;
    private final LinearLayout scrollContent;
    private final LyricsCanvasView canvasView;
    private final TextView retryButton;
    private final LyricsCredits creditsView;
    private final LyricsControls controls;

    private final ClassicLyricsSettings settings;

    private String trackId = "";
    private String stateTrackId = "";
    private JSONObject loadedData;
    private final Rect touched = new Rect();
    private final int[] windowPlace = new int[2];

    private boolean loading = true;
    private String statusText = Lang.t("Finding your lyrics…");

    private boolean hostActive;
    private boolean viewVisible = true;
    private boolean playing;
    private long positionMs;
    private long durationMs;
    private long settleUntilMs;
    private long lastFrameNs;
    private final TextFrameLoop frames = new TextFrameLoop(this, this::drawFrame);
    private boolean minimal;
    private boolean wokeOnDown;
    private int lastHeaderHeight = -1;
    private int lastFooterHeight = -1;

    /** Whether the lines were moved to the song's position since they were built. */
    private boolean linesPlaced = true;

    private long scrollReportAtMs;

    private final Runnable hideChromeTask = this::hideChrome;
    private final AccessibilityManager accessibility;
    /** Shows the controls again when a screen reader is switched on after they have faded. */
    private final AccessibilityManager.TouchExplorationStateChangeListener screenReaderChanged =
            enabled -> wakeChrome();

    SpicyNativeLyricsView(Context context, boolean inline, boolean stage, SpicyLyrics.Bridge bridge) {
        super(context);
        this.inline = inline;
        this.stage = stage;
        this.bridge = bridge;
        this.accessibility = context.getSystemService(AccessibilityManager.class);
        settings = new ClassicLyricsSettings(this, bridge, this::lyricPositionMs, this::wakeChrome);
        LyricsFonts fonts = new LyricsFonts(context);
        measures = new LyricsMeasures(context.getResources(), inline, stage, motion);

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

        header = new LyricsHeader(context, inline, measures, fonts);
        cover = new LyricsCover(header.artView, measures);

        // Scrollable lyrics viewport.
        viewport = new LyricsViewport(context);
        scrollContent = new LinearLayout(context);
        scrollContent.setOrientation(LinearLayout.VERTICAL);

        canvasView = new LyricsCanvasView(context, fonts);
        scrollContent.addView(canvasView, new LinearLayout.LayoutParams(-1, -2));

        retryButton = makeRetryButton(context, fonts);
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(-2, -2);
        retryLp.setMarginStart(measures.side());
        retryLp.topMargin = dp(24);
        scrollContent.addView(retryButton, retryLp);

        creditsView = new LyricsCredits(context, inline, measures, fonts, bridge);
        scrollContent.addView(creditsView, new LinearLayout.LayoutParams(-1, -2));

        viewport.addView(scrollContent, new LayoutParams(-1, -2));

        controls = inline
                ? new LyricsControls(context, measures, fonts, this::triggerAction)
                : stage
                ? new LyricsControls(context, measures, fonts, this::openSettings)
                : new LyricsControls(context, measures, fonts, this::triggerAction, this::openSettings,
                        new LyricsScrubber(context, measures, this::wakeChrome, this::seekToPart, this::seekBy));

        // Layer order: viewport (z=2), header (z=3), controls (z=4).
        LayoutParams vpLp = new LayoutParams(-1, -1);
        vpLp.topMargin = dp(inline ? 102 : stage ? 0 : 182);
        vpLp.bottomMargin = dp(inline ? 48 : stage ? 16 : 146);
        addView(viewport, vpLp);
        if (stage) {
            addView(controls, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT));
            return;
        }
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));
        addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));

        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncInsets());
        controls.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncInsets());
    }

    private TextView makeRetryButton(Context context, LyricsFonts fonts) {
        TextView button = new TextView(context);
        button.setText(Lang.t("Retry lyrics"));
        button.setTypeface(fonts.bold);
        button.setTextColor(0xFFFFFFFF);
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(44));
        button.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0x18FFFFFF);
        background.setCornerRadius(dp(22));
        button.setBackground(background);
        button.setVisibility(GONE);
        button.setOnClickListener(v -> triggerAction("retry", 0));
        return button;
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
        if (stage) return;
        int hHeight = header.getHeight();
        int fHeight = controls.getHeight();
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
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!inline && !stage && w > 0) header.fitTo(w);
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
        if (accessibility != null && !inline) {
            accessibility.addTouchExplorationStateChangeListener(screenReaderChanged);
        }
        if (hostActive && !inline) {
            wakeChrome();
        }
        updateLoopState();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (accessibility != null) accessibility.removeTouchExplorationStateChangeListener(screenReaderChanged);
        stopFrameLoop();
        settings.close();
        main.removeCallbacks(hideChromeTask);
        cover.clear();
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
            if (!inline && minimal && !onButton(retryButton, ev) && !onButton(creditsView, ev)) {
                wokeOnDown = true;
                wakeChrome();
                scrollOnly(ev);
                return true;
            }
            wokeOnDown = false;
            wakeChrome();
        } else if (wokeOnDown) {
            scrollOnly(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                wokeOnDown = false;
            }
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    /**
     * Whether [ev] is on [view] or on a view inside it that takes taps. Retry and the links of the
     * credits are seen without the controls, so a tap on them counts while the controls are faded.
     */
    private boolean onButton(View view, MotionEvent ev) {
        if (view.getVisibility() != VISIBLE || !view.getGlobalVisibleRect(touched)) return false;
        getLocationInWindow(windowPlace);
        if (!touched.contains(windowPlace[0] + Math.round(ev.getX()), windowPlace[1] + Math.round(ev.getY()))) return false;
        if (view.isClickable()) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (onButton(group.getChildAt(i), ev)) return true;
        }
        return false;
    }

    /**
     * Passes a touch that brought the controls back to the lines: they scroll with it, while a tap
     * chooses neither a line nor a button that could not be seen.
     */
    private void scrollOnly(MotionEvent ev) {
        MotionEvent touch = MotionEvent.obtain(ev);
        touch.offsetLocation(-viewport.getLeft(), -viewport.getTop());
        if (ev.getActionMasked() == MotionEvent.ACTION_UP && !viewport.dragging) {
            touch.setAction(MotionEvent.ACTION_CANCEL);
        }
        viewport.dispatchTouchEvent(touch);
        touch.recycle();
    }

    /** A key of a keyboard shows the controls as a touch does; volume, Back and media keys do not. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && !event.isSystem()) wakeChrome();
        return super.dispatchKeyEvent(event);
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
        header.setSong(title, artist);
        boolean trackChanged = !trackId.equals(id == null ? "" : id);
        trackId = id == null ? "" : id;
        // Lyrics are looked up again now and then. The ones already shown are not built anew, so
        // they stay where the listener scrolled them to.
        boolean same = !trackChanged && data != null && LyricsJson.same(data, loadedData) && !motion.rows().isEmpty();
        loadedData = data;
        // Lyrics that are there already are shown and move on while they are looked up again.
        loading = isLoading && data == null;
        statusText = status == null ? "" : status;
        settings.setLyrics(header.title(), header.artist(), trackId, data, isLoading);
        settle(1500L);
        if (same) return;

        if (trackChanged) {
            cover.songChanged();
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
        next.reducedMotion = isReducedMotion(getContext());

        motion.configure(next);
        settings.configure(json);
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
        if (note != null && !note.isEmpty()) settings.setCatalogNote(note);
    }

    @Override public void setCover(SpicyArt.Entry entry) {
        if (!stage) cover.set(entry);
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
        controls.setPlayback(playing, this.durationMs);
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
        cover.release();
        creditsView.release();
        motion.setLyrics(Collections.<SpicyNativeMotion.LineData>emptyList(), "Static");
        canvasView.setEmptyOrLoading(false, "");
        viewport.clearMaskShader();
        canvasView.releaseGraphicsMemory();
    }

    private void renderCurrentData() {
        if (loadedData == null) {
            motion.setLyrics(Collections.<SpicyNativeMotion.LineData>emptyList(), "Static");
            retryButton.setVisibility(loading ? GONE : VISIBLE);
            creditsView.hide();
            canvasView.setEmptyOrLoading(loading, statusText);
            return;
        }
        retryButton.setVisibility(GONE);
        String mode = loadedData.optString("mode", "Static");
        List<SpicyNativeMotion.LineData> lines = SpicyNativeMotion.parseLines(loadedData);
        motion.setLyrics(lines, mode);
        canvasView.setLyricsRows(motion.rows());
        linesPlaced = false;
        if (inline && loadedData.optString("sourceUrl").isEmpty()) {
            creditsView.hide();
        } else {
            creditsView.show(loadedData);
        }
    }

    @Override
    public boolean showsSettings() {
        return settings.isOpen();
    }

    void openSettings() {
        main.removeCallbacks(hideChromeTask);
        settings.open();
    }

    /** The position in the song that the lyrics are drawn for, before the offset for all songs. */
    private long lyricPositionMs() {
        return Math.round(playbackClock.position(SystemClock.uptimeMillis())) - motion.config().offsetMs;
    }

    private void triggerAction(String name, double value) {
        if ("seek".equals(name) && !stateTrackId.isEmpty() && !trackId.isEmpty() && !stateTrackId.equals(trackId)) {
            return;
        }
        bridge.action(name, value);
    }

    /** Moves the song to a part of its length, from 0 to 1, and the lines with it. */
    private void seekToPart(double part) {
        motion.resumeFollowing();
        triggerAction("seek", (float) part * durationMs);
        settle(1000L);
    }

    private void seekBy(long ms) {
        triggerAction("seek", ms > 0 ? Math.min(durationMs, positionMs + ms) : Math.max(0L, positionMs + ms));
    }

    private void wakeChrome() {
        setMinimal(false);
        main.removeCallbacks(hideChromeTask);
        settle(800L);
        if (hostActive && viewVisible && !inline && !settings.isOpen()) {
            main.postDelayed(hideChromeTask, 3000L);
        }
    }

    /** Fades the controls out. A screen reader finds no faded view, so they stay while one is used. */
    private void hideChrome() {
        if (accessibility != null && accessibility.isTouchExplorationEnabled()) return;
        setMinimal(true);
    }

    private void setMinimal(boolean value) {
        if (inline || minimal == value) return;
        minimal = value;
        controls.setFaded(value);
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
            frames.start();
        } else {
            stopFrameLoop();
        }
    }

    private void stopFrameLoop() {
        lastFrameNs = 0L;
        frames.stop();
    }

    /** Draws one frame and returns whether the lines move on in the next one. */
    private boolean drawFrame(long frameTimeNanos) {
        if (!isFrameEligible()) {
            stopFrameLoop();
            return false;
        }

        double dt = lastFrameNs == 0L ? 0.0 : Math.min(0.1, (frameTimeNanos - lastFrameNs) / 1_000_000_000.0);
        lastFrameNs = frameTimeNanos;

        long nowMs = SystemClock.uptimeMillis();
        double pos = playbackClock.position(nowMs);
        boolean animating = false;

        if (loading) {
            canvasView.advanceShimmer(nowMs);
        } else if (playing || nowMs < settleUntilMs) {
            animating = moveLines(pos, dt, nowMs);
        }

        if (!inline && !minimal) controls.setPosition(pos, durationMs);

        if (!playing && !loading && !animating && nowMs >= settleUntilMs) stopFrameLoop();
        return animating;
    }

    /**
     * Moves the lines on by {@code seconds} to the position {@code playedMs} of the song. Returns
     * whether they move on in the next frame.
     */
    private boolean moveLines(double playedMs, double seconds, long nowMs) {
        boolean ofThisSong = stateTrackId.isEmpty() || trackId.isEmpty() || stateTrackId.equals(trackId);
        if (loadedData == null || !ofThisSong) return false;
        SpicyNativeMotion.MotionResult moved = motion.update(
                Math.max(0.0, playedMs - motion.config().offsetMs),
                seconds,
                nowMs,
                viewport.scrollY(),
                viewport.getHeight(),
                viewport.maxScroll(),
                creditsView.getVisibility() == VISIBLE ? creditsView.getTop() : -1.0,
                getResources().getDisplayMetrics().density);
        if (moved.layoutDirty) canvasView.invalidateLayout();
        if (moved.following) viewport.setMotionScrollY(moved.scrollPosition);
        if (moved.animating) canvasView.showChanges();
        return moved.animating;
    }

    /**
     * Moves new lines to the song's position as soon as they are laid out. Without it one frame
     * shows them as they were built: from the top, all sharp and without the dots of a pause.
     * Returns false when they need another layout, because such dots have appeared or gone.
     */
    private boolean placeLines() {
        long nowMs = SystemClock.uptimeMillis();
        moveLines(playbackClock.position(nowMs), 0.0, nowMs);
        return !canvasView.isLayoutRequested();
    }

    private void reportScroll(float y, boolean manual) {
        long now = SystemClock.uptimeMillis();
        if (now - scrollReportAtMs < 200L) return;
        scrollReportAtMs = now;
        bridge.rememberScroll(trackId, y, manual);
    }

    private int dp(int value) {
        return measures.dp(value);
    }

    private float dpF(float value) {
        return measures.dpF(value);
    }

    /** Custom vertical scroll viewport with edge fade mask and spring/fling coordination. */
    private final class LyricsViewport extends FrameLayout {
        private final OverScroller scroller;
        private final int touchSlop;
        private final int minVelocity;
        private final int maxVelocity;
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        /** Where the fades of {@link #maskPaint} lie, in pixels from the top of this view. */
        private int topFadeEnd;
        private int bottomFadeStart;
        private int bottomFadeEnd;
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
            if (!inline) setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        /** A screen reader is told that the lines scroll, so it can go on past the last one it sees. */
        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (inline || maxScroll() <= 0f) return;
            info.setClassName(ScrollView.class.getName());
            info.setScrollable(true);
            if (scrollY < maxScroll()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (scrollY > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override
        public boolean performAccessibilityAction(int action, Bundle arguments) {
            boolean forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            if (inline || !forward && action != AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                return super.performAccessibilityAction(action, arguments);
            }
            float before = scrollY;
            // Lines take longer to be read out than to be glanced at after a drag.
            motion.holdFollowing(SystemClock.uptimeMillis() + 10_000L);
            scroller.forceFinished(true);
            applyScrollY(scrollY + getHeight() * (forward ? 0.6f : -0.6f));
            if (scrollY == before) return false;
            motion.setScrollPosition(scrollY);
            reportScroll(scrollY, true);
            settle(1000L);
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED);
            return true;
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

        /**
         * The room below the last line follows the height of this view, or of the whole page on a
         * TV. It is set before the content is measured, so the content's own height always includes
         * it.
         */
        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int h = MeasureSpec.getSize(heightMeasureSpec);
            int bottomPad = inline ? dp(60)
                    : stage ? Math.round((h + dp(16)) * 0.36f)
                    : Math.max(dp(120), Math.round(h * 0.42f));
            if (scrollContent.getPaddingBottom() != bottomPad) {
                scrollContent.setPadding(0, 0, 0, bottomPad);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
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
            updateMaskShader(h);
            applyScrollY(scrollY);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            motion.layoutChanged();
            settle(1500L);
            if (linesPlaced || getHeight() == 0) return;
            linesPlaced = true;
            if (placeLines()) return;
            measure(MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.EXACTLY));
            super.onLayout(changed, left, top, right, bottom);
            motion.moveAtOnce();
            placeLines();
        }

        private void updateMaskShader(int h) {
            if (h <= 0) return;
            if (inline) {
                topFadeEnd = 0;
                bottomFadeStart = (int) (h * 0.55f);
                bottomFadeEnd = h;
                maskPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[] {0xFF000000, 0xFF000000, 0x00000000},
                        new float[] {0f, 0.55f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                float topEnd = stage ? 0.04f : 0.03f;
                float bottomStart = stage ? 0.88f : 0.76f;
                float bottomEnd = stage ? 0.99f : 0.96f;
                topFadeEnd = (int) Math.ceil(h * topEnd);
                bottomFadeStart = (int) (h * bottomStart);
                bottomFadeEnd = (int) Math.ceil(h * bottomEnd);
                maskPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[] {0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                        new float[] {0f, topEnd, bottomStart, bottomEnd},
                        Shader.TileMode.CLAMP));
            }
        }

        /**
         * Draws the lines with their faded ends. The part between the fades is drawn directly;
         * each fade is drawn into a buffer only as tall as itself, so the renderer needs no
         * buffer of the size of the whole page.
         */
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
            int save = canvas.save();
            canvas.clipRect(0, topFadeEnd, w, bottomFadeStart);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(save);
            if (topFadeEnd > 0) drawFaded(canvas, 0, topFadeEnd, w);
            drawFaded(canvas, bottomFadeStart, bottomFadeEnd, w);
        }

        /** Draws the lines between two heights of this view with the fade that lies there. */
        private void drawFaded(Canvas canvas, int top, int bottom, int w) {
            int save = canvas.save();
            canvas.clipRect(0, top, w, bottom);
            canvas.saveLayer(0f, top, w, bottom, null);
            super.dispatchDraw(canvas);
            canvas.drawRect(0f, top, w, bottom, maskPaint);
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
                boolean rolling = !scroller.isFinished();
                scroller.forceFinished(true);
                dragging = false;
                downX = ev.getX();
                downY = ev.getY();
                lastY = downY;
                initVelocityTracker(ev);
                // A touch on lines that still roll after a scroll stops them; it does not choose a line.
                return rolling;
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

    /** The lines, or what is shown instead of them: draws them, takes taps on them and names them to a screen reader. */
    private final class LyricsCanvasView extends View {
        private final LyricsRowPainter painter;
        private final LyricsRowLayout layout;
        private final RowTouchHelper touchHelper;
        /** The recorded lines, or null on Android 8 and 9, where all lines are drawn in every frame. */
        private final LinePictures pictures = Build.VERSION.SDK_INT >= 29 ? new LinePictures(this, new LinePictures.Lines() {
            @Override public void draw(Canvas canvas, SpicyNativeMotion.RowState row) {
                drawRow(canvas, row);
            }

            @Override public long look(SpicyNativeMotion.RowState row) {
                return lookOf(row);
            }

            @Override public int margin() {
                // Words grow and rise by less than half a line; their glow and blur reach 21 dp.
                return Math.round(measures.leadSize(getWidth()) * 0.5f) + dp(22);
            }
        }) : null;

        private List<SpicyNativeMotion.RowState> rows = new ArrayList<>();
        private boolean isLoading = true;
        private String emptyMessage = Lang.t("Finding your lyrics…");
        private StaticLayout emptyLayout;
        private boolean layoutDirty = true;
        /** How often the lines were laid out. */
        private int layouts;
        private int measuredWidth;
        private int computedHeight;
        private float shimmerPhase;
        private float downX;
        private float downY;

        LyricsCanvasView(Context context, LyricsFonts fonts) {
            super(context);
            painter = new LyricsRowPainter(context, measures, fonts, motion, stage);
            layout = new LyricsRowLayout(inline, measures, fonts, motion, painter.textPaint);
            touchHelper = new RowTouchHelper(this);
            ViewCompat.setAccessibilityDelegate(this, touchHelper);
            setFocusable(true);
        }

        @SuppressLint("NewApi") // There are pictures from Android 10 on only.
        void setEmptyOrLoading(boolean loadingState, String message) {
            isLoading = loadingState;
            emptyMessage = message == null ? "" : message;
            rows = Collections.emptyList();
            if (pictures != null) pictures.clear();
            layoutDirty = true;
            requestLayout();
            invalidate();
            touchHelper.invalidateRoot();
        }

        void setLyricsRows(List<SpicyNativeMotion.RowState> nextRows) {
            isLoading = false;
            rows = nextRows == null ? Collections.emptyList() : nextRows;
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

        /** Shows how far the lines have moved on. */
        @SuppressLint("NewApi") // There are pictures from Android 10 on only.
        void showChanges() {
            if (layoutDirty || pictures == null || !pictures.showChanges()) invalidate();
        }

        void releaseGraphicsMemory() {
            emptyLayout = null;
            painter.release();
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
            layouts++;
            emptyLayout = null;
            if (isLoading) {
                computedHeight = layout.loadingHeight();
            } else if (rows.isEmpty()) {
                emptyLayout = layout.message(emptyMessage, width);
                computedHeight = measures.top() + emptyLayout.getHeight();
            } else {
                computedHeight = layout.rows(rows, width);
            }
        }

        @SuppressLint("NewApi") // There are pictures from Android 10 on only.
        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            if (w <= 0) return;
            if (layoutDirty) layoutRows(w);

            if (isLoading) {
                painter.drawLoading(canvas, w, shimmerPhase);
                return;
            }
            if (rows.isEmpty() && emptyLayout != null) {
                painter.drawMessage(canvas, emptyLayout);
                return;
            }

            float viewTop = viewport.scrollY() - viewport.getHeight() * 0.5f;
            float viewBottom = viewport.scrollY() + viewport.getHeight() * 1.5f;
            boolean recorded = pictures != null && canvas.isHardwareAccelerated();

            if (recorded) pictures.begin();
            for (SpicyNativeMotion.RowState row : rows) {
                if (row.kind == SpicyNativeMotion.RowKind.GAP && row.gapHidden) continue;
                if (row.top + row.height < viewTop || row.top > viewBottom) continue;
                if (recorded) {
                    pictures.draw(canvas, row);
                } else {
                    drawRow(canvas, row);
                }
            }
            if (recorded) pictures.end();
        }

        private void drawRow(Canvas canvas, SpicyNativeMotion.RowState row) {
            painter.draw(canvas, row, getWidth());
        }

        /** What {@link #drawRow} shows of a line, as one number (see {@link LinePictures.Lines#look}). */
        @RequiresApi(29)
        private long lookOf(SpicyNativeMotion.RowState row) {
            return painter.lookOf(row, getWidth(), layouts);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                // A finger that rests on the lines is not a tap, so it does not move the song.
                boolean held = !inline && event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout();
                if (!held && Math.hypot(dx, dy) <= ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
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
                node.setContentDescription(gap ? Lang.t("Instrumental interlude") : spoken(row));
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

            /** A line as it is read aloud: followed by its translation while one is shown under it. */
            private String spoken(SpicyNativeMotion.RowState row) {
                if (row.translationLayout == null) return row.line.text;
                return row.line.text + "\n" + Lang.format("Translation: {}", row.line.translation);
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
}
