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
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import com.music.spotui.audio.PlaybackVisualizer;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import com.music.spotui.cache.BackgroundBudget;
import com.music.spotui.cache.ThermalGuard;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The moving backdrop of Now Playing and of the lyrics: the blurred cover, drifting with the music.
 * From Android 13 on a {@link SpicyCanvas} draws it, on older systems {@link SpicyGpu}. Until the
 * first picture is there, and where neither works, a still one is shown.
 */
public final class SpicyBackdrop extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final String LOG_TAG = "SpicyRenderer";

    /** The longer edge of the drawn pictures, in pixels. They are enlarged to the view. */
    private static final float PICTURE_EDGE = 320f;

    /** The drift speed while nothing plays or the backdrop is to stay calm. */
    private static final float CALM_SPEED = .1f;

    /** The lowest and the highest drift speed while music plays. */
    private static final float PLAYING_SPEED = .65f;
    private static final float HIGHEST_SPEED = 3f;

    /** Beats weaker than this do not move the picture. */
    private static final double WEAKEST_BEAT = .15;

    /** How often the speed follows the music, and how often a covered backdrop looks whether it is seen. */
    private static final long TICK_VISIBLE_MS = 200;
    private static final long TICK_COVERED_MS = 650;

    /** How often the cover of the song is looked up. */
    private static final long COVER_CHECK_MS = 750;

    private static final long FRAME_MS = 33;
    private static final long LOW_END_FRAME_MS = 50;

    /** The darkening from top to bottom behind the texts, and where each colour lies. */
    private static final int[] SHADE_COLORS = {0x30000000, 0x00000000, 0x20080610, 0xB0080610};
    private static final float[] SHADE_STOPS = {0, .34f, .62f, 1};

    /** The backdrops that belong to a window. */
    private static final Set<SpicyBackdrop> ATTACHED =
            Collections.newSetFromMap(new WeakHashMap<>());

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable ticker = this::tick;
    private final TextureView texture;
    private final ImageView preview;
    private final Rect visibleRect = new Rect();
    private final boolean full;

    /** Shows the pictures of {@link #canvas} below the window, or null where that view draws them itself. */
    private BackdropSurface surface;

    private SpicyGpu gpu;
    private SpicyCanvas canvas;
    private SpicyArt.Entry current;
    private String address = "";
    private boolean attached;
    private boolean covered;
    private boolean playing;
    private long coverCheckedAt;

    /** The backdrop of Now Playing. Its pictures lie below the window while the page is {@link #alone}. */
    public SpicyBackdrop(Context context) {
        this(context, true, false);
        if (canvas == null) return;
        addSurface(context);
        surface.setVisibility(INVISIBLE);
    }

    public SpicyBackdrop(Context context, boolean shaded) {
        this(context, shaded, false);
    }

    /** With {@code full}, the backdrop of the full lyrics page, which covers all others. */
    public SpicyBackdrop(Context context, boolean shaded, boolean full) {
        super(context);
        this.full = full;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setFocusable(false);
        setClickable(false);
        preview = stillPreview(context);
        addView(preview, fill());
        texture = new TextureView(context);
        texture.setOpaque(true);
        texture.setAlpha(0);
        texture.setSurfaceTextureListener(this);
        canvas = canvasOrNull(context);
        addView(canvas != null ? canvas : texture, fill());
        if (shaded) addView(shade(context), fill());
        // The full lyrics page covers all of Now Playing, so its surface lies above the others of the window.
        if (shaded && full && canvas != null) {
            addSurface(context);
            surface.setZOrderMediaOverlay(true);
        }
        refreshCover();
    }

    private static LayoutParams fill() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
    }

    /** The blurred cover, in stronger and darker colours as the moving pictures have them. */
    private static ImageView stillPreview(Context context) {
        ImageView preview = new ImageView(context);
        preview.setBackgroundColor(SpicyPalette.seed());
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ColorMatrix colors = new ColorMatrix();
        colors.setSaturation(1.5f);
        colors.postConcat(new ColorMatrix(new float[] {
            .65f, 0, 0, 0, 0,
            0, .65f, 0, 0, 0,
            0, 0, .65f, 0, 0,
            0, 0, 0, 1, 0
        }));
        preview.setColorFilter(new ColorMatrixColorFilter(colors));
        return preview;
    }

    private SpicyCanvas canvasOrNull(Context context) {
        if (Build.VERSION.SDK_INT < 33) return null;
        try {
            return new SpicyCanvas(context, this::fallBack, this::showCovered);
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Canvas backdrop initialization unavailable", error);
            return null;
        }
    }

    private static View shade(Context context) {
        View shade = new View(context);
        GradientDrawable gradient =
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, SHADE_COLORS);
        if (Build.VERSION.SDK_INT >= 29) gradient.setColors(SHADE_COLORS, SHADE_STOPS);
        shade.setBackground(gradient);
        return shade;
    }

    /**
     * Lets the pictures lie below the window, so that the page is not drawn again with each of them.
     * Only where the canvas is used: older systems do not change a surface together with the window.
     */
    private void addSurface(Context context) {
        surface = new BackdropSurface(context, canvas);
        // The surface cuts a hole into what is drawn before it, so it is the first view of all.
        addView(surface, 0, fill());
    }

    /**
     * Whether the page rests and shows no video. Of two surfaces below a window the newer one lies
     * on top, whatever the order of their views, so at any other time the pictures are drawn into
     * the window.
     */
    public void alone(boolean alone) {
        if (surface != null) surface.setVisibility(alone ? VISIBLE : INVISIBLE);
    }

    /** Whether a page with a window of its own hides this one; the backdrop rests meanwhile. */
    public void covered(boolean covered) {
        if (this.covered == covered) return;
        this.covered = covered;
        if (attached) tickSoon();
    }

    /**
     * Whether the backdrop moves. It is a slow ambient effect, so it keeps moving when the system
     * animation scale is set to zero (often done only to make a slow phone feel faster), and it
     * stays still while Battery Saver is on or while the phone is warm (see ThermalGuard).
     */
    public static boolean motion(Context context) {
        if (ThermalGuard.still(context)) return false;
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return power == null || !power.isPowerSaveMode();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Has every backdrop look at once whether it is seen, after the display or the app was shown or hidden. */
    static void onScreenStateChanged() {
        for (SpicyBackdrop view : new ArrayList<>(ATTACHED)) {
            if (view != null && view.attached) view.tickSoon();
        }
    }

    /** The size of the drawn pictures for a view of this size. */
    static int[] size(int width, int height) {
        float scale = PICTURE_EDGE / Math.max(1, Math.max(width, height));
        return new int[] {
            Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale))
        };
    }

    /** Draws with OpenGL from now on, because the canvas failed. */
    private void fallBack() {
        if (canvas == null) return;
        canvas.release();
        removeView(canvas);
        canvas = null;
        showCovered(false);
        if (surface != null) {
            removeView(surface);
            surface = null;
        }
        addView(texture, 1, fill());
    }

    private void refreshCover() {
        String next = SpicyArt.address();
        if (next.equals(address)) return;
        address = next;
        SpicyArt.Entry cached = SpicyArt.cached(next);
        if (cached != null) {
            show(cached);
            return;
        }
        // Loading can outlast the page, so the request does not hold the view.
        WeakReference<SpicyBackdrop> receiver = new WeakReference<>(this);
        SpicyArt.request(getContext(), next, entry -> {
            SpicyBackdrop view = receiver.get();
            if (view == null || !next.equals(view.address)) return;
            if (entry != null) view.show(entry);
            else view.address = "";
        });
    }

    private void show(SpicyArt.Entry entry) {
        if (current == entry) return;
        current = entry;
        preview.setImageBitmap(entry.blurred);
        if (gpu != null) gpu.image(entry);
        if (canvas != null) canvas.image(entry);
    }

    private void tickSoon() {
        main.removeCallbacks(ticker);
        main.post(ticker);
    }

    /** Hands the renderer whether it is seen and how fast it moves, and asks for the next step. */
    private void tick() {
        if (!attached) return;
        boolean visible = isSeen();
        float speed = CALM_SPEED;
        if (visible) {
            long now = SystemClock.uptimeMillis();
            if (now - coverCheckedAt >= COVER_CHECK_MS) {
                coverCheckedAt = now;
                refreshCover();
            }
            playing = PlayingTrack.playing();
            if (playing) speed = speedOfMusic();
        }
        boolean moves = motion(getContext());
        setRendererState(visible, playing && moves, moves ? speed : CALM_SPEED);
        if (getWindowVisibility() == VISIBLE
                && getVisibility() == VISIBLE
                && SpicyPerformance.screenInteractive()) {
            main.postDelayed(ticker, visible ? TICK_VISIBLE_MS : TICK_COVERED_MS);
        }
    }

    private boolean isSeen() {
        return attached
                && !covered
                && SpicyPerformance.screenInteractive()
                && getWindowVisibility() == VISIBLE
                && isShown()
                && (full || !SpicyLyrics.fullForeground())
                && getGlobalVisibleRect(visibleRect);
    }

    /** The drift speed for the sound of this moment: faster with loud music and on a beat. */
    private static float speedOfMusic() {
        try {
            PlaybackVisualizerFrame frame = PlaybackVisualizer.INSTANCE.getFrames().getValue();
            float mean = (frame.getBass() + frame.getLowMid() + frame.getMid()
                    + frame.getHighMid() + frame.getTreble()) / 5;
            float decibels = 20 * (float) Math.log10(Math.max(.01f, mean));
            float loudness = Math.max(0, (decibels + 40) / 40);
            float beat = frame.getBeat();
            float push = beat > WEAKEST_BEAT ? beat * 1.5f : 0;
            return Math.max(
                    PLAYING_SPEED, Math.min(HIGHEST_SPEED, .5f + loudness * .7f + push));
        } catch (Throwable ignored) {
            return PLAYING_SPEED;
        }
    }

    private void setRendererState(boolean visible, boolean moving, float speed) {
        if (gpu != null) gpu.state(visible, moving, speed);
        if (canvas != null) canvas.state(visible, moving, speed);
    }

    /**
     * The rendered backdrop is opaque and fills the view, so while it shows, the still preview
     * and its background colour are hidden instead of being drawn and then painted over.
     */
    private void showCovered(boolean covered) {
        if (covered && canvas == null && texture.getAlpha() == 0) return;
        preview.setVisibility(covered ? INVISIBLE : VISIBLE);
        if (!covered) preview.setBackgroundColor(SpicyPalette.seed());
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        int[] size = size(width, height);
        Display display = getDisplay();
        gpu = new SpicyGpu(
                texture,
                size[0],
                size[1],
                BackgroundBudget.lowEndDevice(getContext()) ? LOW_END_FRAME_MS : FRAME_MS,
                display == null ? 60 : display.getRefreshRate());
        if (current != null) gpu.image(current);
        tickSoon();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        int[] size = size(width, height);
        texture.setDefaultBufferSize(size[0], size[1]);
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture destroyed) {
        if (gpu != null) {
            gpu.release();
            gpu = null;
        }
        texture.setAlpha(0);
        showCovered(false);
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture updated) {
        if (gpu == null || !gpu.hasImage || texture.getAlpha() != 0) return;
        texture.setAlpha(1);
        showCovered(true);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (canvas != null && attached) tickSoon();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        ATTACHED.add(this);
        tickSoon();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        ATTACHED.remove(this);
        main.removeCallbacks(ticker);
        setRendererState(false, false, CALM_SPEED);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        followVisibility(visibility);
    }

    @Override
    protected void onVisibilityChanged(View view, int visibility) {
        super.onVisibilityChanged(view, visibility);
        followVisibility(visibility);
    }

    private void followVisibility(int visibility) {
        // The constructor of View reports a visibility before the fields of this class are set.
        if (main == null) return;
        main.removeCallbacks(ticker);
        if (visibility == VISIBLE && attached) main.post(ticker);
        else setRendererState(false, false, CALM_SPEED);
    }
}
