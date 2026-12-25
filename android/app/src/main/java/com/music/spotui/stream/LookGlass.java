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

import android.annotation.SuppressLint;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import androidx.annotation.RequiresApi;
import com.music.spotui.NewerAndroid;

/**
 * Draws the surfaces of the floating bars: their material (solid, tinted, outlined or glass), the
 * shadow below them, and the marker of the open tab in the bottom bar. {@link LookUi} decides
 * where they stand.
 *
 * <p>Everything here runs on the main thread, so the paints and shapes are shared and used again
 * for every frame.
 */
public final class LookGlass {
    /**
     * The lens of the glass: it bends what lies behind near the edges, spreads its colours, tints
     * it and lights the rim. The numbers with the prefix "uniform" are set by {@link LiveGlass}.
     */
    private static final String LENS = """
            uniform shader content;
            uniform float2 origin;
            uniform float2 size;
            uniform float radius;
            uniform float bezel;
            uniform float strength;
            uniform float disperse;
            uniform float4 tint;
            uniform float shine;
            uniform float vibrance;
            uniform float dpx;
            float box(float2 p, float2 b, float r) {
              float2 q = abs(p) - b + float2(r);
              return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
            }
            half4 main(float2 coord) {
              float2 hs = size * 0.5;
              float2 p = coord - origin - hs;
              float r = min(radius, min(hs.x, hs.y));
              float d = box(p, hs, r);
              float alpha = clamp(0.5 - d, 0.0, 1.0);
              if (alpha <= 0.0) { return half4(0.0); }
              float e = 0.75;
              float2 n = float2(box(p + float2(e, 0.0), hs, r) - box(p - float2(e, 0.0), hs, r), box(p + float2(0.0, e), hs, r) - box(p - float2(0.0, e), hs, r));
              float nl = length(n);
              if (nl > 0.0001) { n = n / nl; } else { n = float2(0.0); }
              float depth = clamp(-d / max(bezel, 1.0), 0.0, 1.0);
              float t = 1.0 - depth;
              float bend = 1.0 - sqrt(max(0.0, 1.0 - t * t));
              float2 shift = -n * strength * bend;
              float3 col;
              if (disperse > 0.001) {
                float k = disperse * 0.42;
                col.r = content.eval(coord + shift * (1.0 + k)).r;
                col.g = content.eval(coord + shift).g;
                col.b = content.eval(coord + shift * (1.0 - k)).b;
              } else {
                col = content.eval(coord + shift).rgb;
              }
              float l = dot(col, float3(0.2126, 0.7152, 0.0722));
              col = clamp(mix(float3(l), col, vibrance), 0.0, 1.0);
              col = mix(col, tint.rgb, tint.a);
              float rim = 1.0 - smoothstep(0.0, 1.7 * dpx, -d);
              float lit = dot(n, normalize(float2(-0.45, -0.89)));
              float spec = rim * (0.22 + 0.78 * max(lit, 0.0)) * shine;
              float low = rim * max(-lit, 0.0) * shine * 0.5;
              float sheen = pow(t, 4.0) * max(lit, 0.0) * 0.16 * shine;
              col = clamp(col + float3(spec * 0.85 + low * 0.45 + sheen), 0.0, 1.0);
              return half4(half3(col) * alpha, alpha);
            }
            """;

    /** The gap in dp that Material's navigation bar leaves between two tabs. */
    private static final float TAB_GAP = 8f;

    private static final float ORB_WEIGHT = 0.62f;

    private static final int WHITE = 0xffffffff;
    private static final int BLACK = 0xff000000;

    // The places of the roles in Scene.colors, as in ThemeStore.ROLES.
    private static final int BACKGROUND = 0;
    private static final int SURFACE = 1;
    private static final int RAISED = 2;
    private static final int ACCENT = 6;
    private static final int OUTLINE = 7;
    private static final int HIGHLIGHT = 8;

    /** No drop shadow. */
    public static final int SHADOW_NONE = 0;

    /** A drop shadow that spreads around every side of the surface. */
    public static final int SHADOW_ALL = 1;

    /**
     * A drop shadow that stays below the surface's top edge, so it never darkens what sits directly
     * above it. The bottom bar uses it because the mini player sits just above.
     */
    public static final int SHADOW_BELOW = 2;

    /** Bilinear filter paint used when upscaling the reduced-resolution blurred backdrop layer. */
    static final Paint LAYER_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);

    private static final Paint FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SHADE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final RectF SCRATCH = new RectF();
    private static final RectF CELL = new RectF();
    private static final RectF NEXT_CELL = new RectF();
    private static final RectF CAPSULE = new RectF();
    private static BlurMaskFilter shadowFilter;
    private static float shadowFilterBlur = -1f;

    static {
        STROKE.setStyle(Paint.Style.STROKE);
    }

    private LookGlass() {}

    /** What one glass surface keeps between two frames. */
    public static final class Slot {
        /** What lies behind the surface, recorded with the glass effect on it. */
        RenderNode node;

        RuntimeShader shader;

        /** The values that the effect of {@link #node} was made with. */
        String effectKey;

        /** The backdrop and the place that {@link #node} was recorded for. */
        String drawnKey;

        /** Discards GPU display lists and shaders held by this slot, which has some from Android 12 on. */
        @SuppressLint("NewApi")
        public void release() {
            if (node != null) {
                if (Build.VERSION.SDK_INT >= 31) NewerAndroid.blur(node, 0f);
                node.discardDisplayList();
                node = null;
            }
            shader = null;
            effectKey = null;
            drawnKey = null;
        }
    }

    /** What the surfaces of one frame have in common. */
    public static final class Scene {
        public float density = 3f;

        /** The palette in use, in the order of {@link ThemeStore#ROLES}. */
        public int[] colors = ThemeStore.DEFAULT;

        public Looks.Look look;

        /** The recorded page behind the surfaces, a RenderNode from Android 10. */
        public Object backdrop;

        /**
         * Optional shared pre-blurred backdrop band recorded at [blurScale] starting at [blurTop].
         */
        public RenderNode blurred;

        public float blurScale = 1f;
        public float blurTop;

        /** Counts the recordings of the backdrop. */
        public long backdropGen;

        /** Where the canvas stands within the backdrop. */
        public float bx;

        public float by;

        /** The colour of the cover that plays, or 0. */
        public int cover;
    }

    /** Advances the animated tab indicator. */
    public static final class Motion {
        /** The left and the right edge of the marker, counted in tabs, and their speeds. */
        public float a;

        public float b;
        public float va;
        public float vb;

        /** The tab that the marker moves to. */
        public float target;

        /** Whether the marker has a place yet. */
        public boolean live;

        /** How it moves: 1 stretches it, 2 lets it jump, anything else moves it as a whole. */
        public int mode = 1;

        public void to(int index) {
            if (index < 0) return;
            target = index;
            if (!live || mode == 2) {
                stop();
                live = true;
            }
        }

        private void stop() {
            a = target;
            b = target;
            va = 0;
            vb = 0;
        }

        /** This motion with its two edges exchanged, for a bar that [mirror] turned around. */
        Motion turned() {
            Motion other = new Motion();
            other.a = b;
            other.b = a;
            other.target = target;
            other.live = live;
            return other;
        }

        /** Moves the marker by [dt] seconds. Returns false when it has arrived. */
        public boolean step(float dt) {
            if (!live) return false;
            dt = Math.min(dt, 0.032f);
            boolean stretches = mode == 1;
            float ahead = stretches ? 520f : 300f;
            float behind = stretches ? 150f : 300f;
            boolean toRight = target >= (a + b) / 2f;
            float[] left = spring(a, va, target, toRight ? behind : ahead, dt);
            float[] right = spring(b, vb, target, toRight ? ahead : behind, dt);
            a = left[0];
            va = left[1];
            b = right[0];
            vb = right[1];
            if (rests(a, va) && rests(b, vb)) {
                stop();
                return false;
            }
            return true;
        }

        private boolean rests(float edge, float speed) {
            return Math.abs(edge - target) < 0.002f && Math.abs(speed) < 0.01f;
        }

        /** The place and the speed of [x] after [dt] seconds on a spring of stiffness [k]. */
        private static float[] spring(float x, float v, float to, float k, float dt) {
            float damping = 2f * (float) Math.sqrt(k) * 0.82f;
            int steps = 4;
            float h = dt / steps;
            for (int i = 0; i < steps; i++) {
                float f = -k * (x - to) - damping * v;
                v += f * h;
                x += v * h;
            }
            return new float[] {x, v};
        }
    }

    // ---- Numbers and colours ----

    /** Clears cached paint filters when trimming memory. */
    static void clearCache() {
        shadowFilter = null;
        shadowFilterBlur = -1f;
    }

    /**
     * Resolution scale for the shared blurred glass backdrop: 1/4 scale for normal frost blurs (16x
     * fewer pixels; the blur hides the downscale), 1/2 for light blurs, and 1/1 when clear.
     */
    static float glassScale(float blurDp) {
        if (blurDp >= 6f) return 0.25f;
        if (blurDp >= 2f) return 0.5f;
        return 1f;
    }

    /**
     * The colour stops of the gradient behind the bottom bar and mini player, as alphas of the
     * background colour at evenly spaced positions from top to bottom, for strip strength [k]. It
     * starts fully transparent, so the strip has no visible top edge.
     */
    public static float[] stripAlphas(float k) {
        return new float[] {0f, 0.55f * k, 0.72f * k, 0.88f * k};
    }

    /** [color] with the opacity [a], from 0 to 1. */
    public static int alpha(int color, float a) {
        return (Math.round(clamp(a) * 255) << 24) | (color & 0xffffff);
    }

    /** The opaque colour between [a] and [b]; [t] goes from 0 to 1. */
    public static int mix(int a, int b, float t) {
        float part = clamp(t);
        return BLACK | mixed(a, b, part, 16) | mixed(a, b, part, 8) | mixed(a, b, part, 0);
    }

    private static int mixed(int a, int b, float t, int shift) {
        int from = (a >> shift) & 255;
        int to = (b >> shift) & 255;
        return Math.round(from + (to - from) * t) << shift;
    }

    private static float clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** Sets [SCRATCH] to [r] made smaller by [by] on every side. */
    private static void inset(RectF r, float by) {
        SCRATCH.set(r.left + by, r.top + by, r.right - by, r.bottom - by);
    }

    private static Shader downwards(RectF r, int[] colors, float[] places) {
        return new LinearGradient(0, r.top, 0, r.bottom, colors, places, Shader.TileMode.CLAMP);
    }

    // ---- Shadows ----

    /** The mask blur radius in pixels for a shadow of [amount] (0 to 1). */
    static float shadowBlur(float density, float amount) {
        return (5f + 15f * amount) * density;
    }

    /**
     * How far past its rectangle a mask blur of [blur] pixels stays visible: Skia turns the radius
     * into a standard deviation of about 0.58 times the radius, and three of those reach about 1.75
     * times the radius.
     */
    static float blurReach(float blur) {
        return blur * 1.75f + 2f;
    }

    /**
     * Places the shadow rectangle for surface [r] in [out]. With [SHADOW_BELOW] the rectangle
     * starts low enough that the blur fades out before it reaches [r]'s top edge. Returns false
     * when no shadow should be drawn, including a surface too short to keep its shadow below.
     */
    static boolean shadowRect(RectF r, float density, float amount, int mode, RectF out) {
        if (mode == SHADOW_NONE || amount <= 0.01f) return false;
        out.set(
                r.left + 2 * density,
                r.top + (2f + 4f * amount) * density,
                r.right - 2 * density,
                r.bottom + (2f + 5f * amount) * density);
        if (mode == SHADOW_BELOW) {
            float top = r.top + blurReach(shadowBlur(density, amount));
            if (top > out.bottom - density) return false;
            out.top = Math.max(out.top, top);
        }
        return true;
    }

    private static void shadow(Canvas c, Scene s, RectF r, float radius, int mode) {
        float amount = s.look.f(Looks.GLASS_SHADOW);
        if (!shadowRect(r, s.density, amount, mode, SCRATCH)) return;
        float blur = shadowBlur(s.density, amount);
        if (shadowFilter == null || Math.abs(shadowFilterBlur - blur) > 0.25f) {
            shadowFilterBlur = blur;
            shadowFilter = new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL);
        }
        SHADE.setColor(alpha(BLACK, 0.18f + 0.4f * amount));
        SHADE.setMaskFilter(shadowFilter);
        c.drawRoundRect(SCRATCH, radius, radius, SHADE);
        SHADE.setMaskFilter(null);
    }

    // ---- Materials ----

    /**
     * Draws a surface in [material].
     *
     * @param nav whether it is the bottom bar, whose solid colour is a little darker
     * @param docked whether it reaches the edges of the window; only its top edge is drawn then
     * @param shadow one of [SHADOW_NONE], [SHADOW_ALL] or [SHADOW_BELOW]; docked and outlined
     *     surfaces never get a shadow
     */
    public static void material(
            Canvas c,
            Scene s,
            Slot slot,
            RectF r,
            float radius,
            int material,
            boolean nav,
            boolean docked,
            int shadow) {
        if (material == Looks.CLEAR || r.width() < 1 || r.height() < 1) return;
        radius = Math.max(0, Math.min(radius, Math.min(r.width(), r.height()) / 2f));
        if (!docked && material != Looks.OUTLINE) shadow(c, s, r, radius, shadow);
        switch (material) {
            case Looks.SOLID -> solid(c, s, r, radius, nav, docked);
            case Looks.TINTED -> tinted(c, s, r, radius);
            case Looks.OUTLINE -> outlined(c, s, r, radius, docked);
            case Looks.GLASSY -> glass(c, s, slot, r, radius);
            default -> {}
        }
    }

    private static void solid(
            Canvas c, Scene s, RectF r, float radius, boolean nav, boolean docked) {
        FILL.setShader(null);
        FILL.setColor(withCover(s, nav ? s.colors[SURFACE] : s.colors[RAISED], 0.22f));
        c.drawRoundRect(r, radius, radius, FILL);
        STROKE.setStrokeWidth(Math.max(1f, s.density * 0.8f));
        if (docked) {
            STROKE.setColor(alpha(s.colors[OUTLINE], 0.9f));
            topEdge(c, r);
        } else {
            int[] light = {0x1effffff, 0x05ffffff, 0x00ffffff};
            STROKE.setShader(downwards(r, light, new float[] {0, 0.45f, 1}));
            edge(c, r, radius);
            STROKE.setShader(null);
        }
    }

    private static void tinted(Canvas c, Scene s, RectF r, float radius) {
        int[] colors = s.colors;
        int from = withCover(s, mix(colors[RAISED], colors[ACCENT], 0.34f), 0.35f);
        int to = withCover(s, mix(colors[RAISED], colors[HIGHLIGHT], 0.30f), 0.2f);
        FILL.setShader(new LinearGradient(
                r.left, r.top, r.right, r.bottom, from, to, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, radius, radius, FILL);
        FILL.setShader(downwards(r, new int[] {0x22ffffff, 0x00ffffff, 0x14000000}, null));
        c.drawRoundRect(r, radius, radius, FILL);
        FILL.setShader(null);
        STROKE.setStrokeWidth(Math.max(1f, s.density));
        STROKE.setColor(alpha(mix(colors[ACCENT], WHITE, 0.3f), 0.42f));
        edge(c, r, radius);
    }

    private static void outlined(Canvas c, Scene s, RectF r, float radius, boolean docked) {
        FILL.setShader(null);
        FILL.setColor(alpha(s.colors[BACKGROUND], 0.94f));
        c.drawRoundRect(r, radius, radius, FILL);
        STROKE.setStrokeWidth(Math.max(1f, s.density * 0.75f));
        STROKE.setColor(s.colors[OUTLINE]);
        if (docked) topEdge(c, r);
        else edge(c, r, radius);
    }

    /** Draws a line along the top of [r], inside it. */
    private static void topEdge(Canvas c, RectF r) {
        float y = r.top + STROKE.getStrokeWidth() / 2;
        c.drawLine(r.left, y, r.right, y, STROKE);
    }

    /** Draws a line around [r], inside it. */
    private static void edge(Canvas c, RectF r, float radius) {
        inset(r, STROKE.getStrokeWidth() / 2);
        c.drawRoundRect(SCRATCH, radius, radius, STROKE);
    }

    /** [base] with some of the cover's colour, at most [most], as far as the design asks for it. */
    private static int withCover(Scene s, int base, float most) {
        float amount = s.look.f(Looks.GLASS_COVER);
        if (s.cover == 0 || amount <= 0) return base;
        return mix(base, mix(s.cover, BLACK, 0.45f), amount * most);
    }

    // ---- Glass ----

    /**
     * Draws a glass surface: over the recorded page when this canvas can show it, else in a flat
     * colour.
     */
    public static void glass(Canvas c, Scene s, Slot slot, RectF r, float radius) {
        boolean canUseNodes = Build.VERSION.SDK_INT >= 31 && c.isHardwareAccelerated();
        boolean hasShared = canUseNodes && s.blurred != null;
        boolean live = hasShared || canUseNodes && s.backdrop instanceof RenderNode;
        int tint = tintColor(s);
        float amount = tintAmount(s);
        if (Build.VERSION.SDK_INT >= 31 && live) {
            LiveGlass.draw(c, s, slot, r, radius, hasShared, tint, amount);
            return;
        }
        FILL.setShader(null);
        FILL.setColor(alpha(mix(s.colors[SURFACE], tint, amount), 0.86f));
        c.drawRoundRect(r, radius, radius, FILL);
        rim(c, s, r, radius, s.look.f(Looks.GLASS_RIM));
    }

    private static int tintColor(Scene s) {
        float tint = s.look.f(Looks.GLASS_TINT);
        int color = mix(s.colors[SURFACE], tint >= 0 ? WHITE : BLACK, Math.abs(tint));
        float cover = s.look.f(Looks.GLASS_COVER);
        return s.cover != 0 && cover > 0 ? mix(color, s.cover, cover * 0.85f) : color;
    }

    private static float tintAmount(Scene s) {
        float amount = s.look.f(Looks.GLASS_FROST);
        float cover = s.look.f(Looks.GLASS_COVER);
        if (s.cover != 0 && cover > 0) amount = Math.max(amount, cover * 0.42f);
        return Math.min(0.95f, amount);
    }

    /** Draws the lit edge of a glass surface. */
    private static void rim(Canvas c, Scene s, RectF r, float radius, float shine) {
        if (shine <= 0.01f) return;
        STROKE.setStrokeWidth(Math.max(1f, s.density * 0.9f));
        int[] light = {
            alpha(WHITE, 0.75f * shine),
            alpha(WHITE, 0.08f * shine),
            alpha(WHITE, 0.04f * shine),
            alpha(WHITE, 0.38f * shine)
        };
        float[] places = {0, 0.35f, 0.65f, 1};
        STROKE.setShader(new LinearGradient(
                r.left, r.top, r.right, r.bottom, light, places, Shader.TileMode.CLAMP));
        edge(c, r, Math.max(0, radius - STROKE.getStrokeWidth() / 2));
        STROKE.setShader(null);
    }

    /**
     * The glass of Android 12 and later, in a class of its own for the reason given in {@link
     * NewerAndroid}.
     */
    @RequiresApi(31)
    private static final class LiveGlass {
        /** [hasShared] tells whether the page is there blurred already, for all surfaces. */
        static void draw(
                Canvas c,
                Scene s,
                Slot slot,
                RectF r,
                float radius,
                boolean hasShared,
                int tint,
                float amount) {
            boolean lens = Build.VERSION.SDK_INT >= 33
                    && (s.look.f(Looks.GLASS_REFRACT) > 0.01f
                            || s.look.f(Looks.GLASS_DISPERSE) > 0.01f);
            if (hasShared && !lens) {
                if (slot.node != null) slot.release();
                drawBlurredPage(c, s, r, radius);
            } else {
                float blur = hasShared ? 0f : s.look.f(Looks.GLASS_BLUR) * s.density;
                // With the shared blurred backdrop, refraction bends strictly inward so only 2 px
                // AA margin is needed.
                int margin = hasShared
                        ? 2
                        : (int) Math.ceil(Math.max(blur * 1.6f, 2 * s.density) + 2);
                record(s, slot, r, margin, hasShared);
                setEffect(s, slot, r, radius, margin, blur, lens, tint, amount);
                c.save();
                if (!lens) clip(c, r, radius);
                c.translate(r.left - margin, r.top - margin);
                c.drawRenderNode(slot.node);
                c.restore();
                // The lens tints the glass and lights its rim itself.
                if (lens) return;
            }
            FILL.setShader(null);
            FILL.setColor(alpha(tint, amount));
            c.drawRoundRect(r, radius, radius, FILL);
            rim(c, s, r, radius, s.look.f(Looks.GLASS_RIM));
        }

        private static void clip(Canvas c, RectF r, float radius) {
            PATH.reset();
            PATH.addRoundRect(r, radius, radius, Path.Direction.CW);
            c.clipPath(PATH);
        }

        /** Draws the part of the blurred page that lies behind [r], without a layer of its own. */
        private static void drawBlurredPage(Canvas c, Scene s, RectF r, float radius) {
            c.save();
            clip(c, r, radius);
            c.translate(-s.bx, -(s.by - s.blurTop));
            drawBlurred(c, s);
            c.restore();
        }

        private static void drawBlurred(Canvas c, Scene s) {
            float scale = 1f / s.blurScale;
            c.scale(scale, scale);
            c.drawRenderNode(s.blurred);
        }

        /** Records what lies behind [r] and [margin] pixels around it, when that has changed. */
        private static void record(Scene s, Slot slot, RectF r, int margin, boolean hasShared) {
            int w = widthOf(r, margin);
            int h = heightOf(r, margin);
            if (slot.node == null) slot.node = new RenderNode("spotishit-glass");
            RenderNode node = slot.node;
            String drawnKey = s.backdropGen + ":" + hasShared + ":" + w + "x" + h
                    + ":" + Math.round((s.bx + r.left) * 2f)
                    + "," + Math.round((s.by + r.top) * 2f)
                    + ":" + s.blurTop + ":" + s.blurScale + ":" + s.colors[BACKGROUND];
            if (node.hasDisplayList() && drawnKey.equals(slot.drawnKey)) return;
            node.setPosition(0, 0, w, h);
            RecordingCanvas canvas = node.beginRecording(w, h);
            canvas.drawColor(s.colors[BACKGROUND]);
            // Clip strictly to slot bounds so RuntimeShader RenderEffect input never expands.
            canvas.clipRect(0, 0, w, h);
            float x = s.bx + r.left - margin;
            float y = s.by + r.top - margin;
            if (hasShared) {
                canvas.translate(-x, -(y - s.blurTop));
                drawBlurred(canvas, s);
            } else {
                canvas.translate(-x, -y);
                canvas.drawRenderNode((RenderNode) s.backdrop);
            }
            node.endRecording();
            slot.drawnKey = drawnKey;
        }

        private static int widthOf(RectF r, int margin) {
            return (int) Math.ceil(r.width()) + margin * 2;
        }

        private static int heightOf(RectF r, int margin) {
            return (int) Math.ceil(r.height()) + margin * 2;
        }

        /** Gives the recording its blur and its lens, which only Android 13 and later have, when their values have changed. */
        @SuppressLint("NewApi")
        private static void setEffect(
                Scene s,
                Slot slot,
                RectF r,
                float radius,
                int margin,
                float blur,
                boolean lens,
                int tint,
                float amount) {
            float bezel = Math.min(Math.min(r.width(), r.height()) * 0.46f, 24 * s.density);
            float strength = s.look.f(Looks.GLASS_REFRACT) * bezel * 0.9f;
            float disperse = s.look.f(Looks.GLASS_DISPERSE);
            float shine = s.look.f(Looks.GLASS_RIM);
            String key = widthOf(r, margin) + "," + heightOf(r, margin) + "," + margin
                    + "," + radius + "," + blur + "," + strength + "," + disperse
                    + "," + tint + "," + amount + "," + shine + "," + lens;
            if (key.equals(slot.effectKey)) return;
            slot.effectKey = key;
            RenderEffect effect = blur < 0.5f
                    ? null
                    : RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP);
            if (Build.VERSION.SDK_INT >= 33 && lens) {
                if (slot.shader == null) slot.shader = new RuntimeShader(LENS);
                RuntimeShader shader = slot.shader;
                shader.setFloatUniform("origin", margin, margin);
                shader.setFloatUniform("size", r.width(), r.height());
                shader.setFloatUniform("radius", radius);
                shader.setFloatUniform("bezel", bezel);
                shader.setFloatUniform("strength", strength);
                shader.setFloatUniform("disperse", disperse);
                shader.setFloatUniform(
                        "tint",
                        ((tint >> 16) & 255) / 255f,
                        ((tint >> 8) & 255) / 255f,
                        (tint & 255) / 255f,
                        amount);
                shader.setFloatUniform("shine", shine);
                shader.setFloatUniform("vibrance", 1.22f);
                shader.setFloatUniform("dpx", s.density);
                RenderEffect bent = RenderEffect.createRuntimeShaderEffect(shader, "content");
                effect = effect == null ? bent : RenderEffect.createChainEffect(bent, effect);
            }
            slot.node.setRenderEffect(effect);
        }
    }

    // ---- The bottom bar ----

    /** Where the parts of the bottom bar stand. */
    public static final class Bar {
        /** The whole bar. */
        public final RectF area = new RectF();

        /** The surface behind the tabs. */
        public final RectF pill = new RectF();

        /** The surface behind the last tab, when it stands on its own; see {@link #split}. */
        public final RectF orb = new RectF();

        /** The edges of each tab. */
        public float[] left = new float[0];

        public float[] right = new float[0];
        public boolean split;

        /** The width of the last tab of a split bar, in widths of another tab. */
        public float orbWeight = orbWeight();

        public float radius;
        public float orbRadius;
    }

    /** The width of a tab that stands on its own, in widths of another tab. */
    public static float orbWeight() {
        return ORB_WEIGHT;
    }

    /**
     * The same for a bar of [n] tabs that is [w] wide and [h] high. In a wide bar the last tab gets
     * no more than the width of its bubble, so the bubble ends where the bar ends.
     */
    public static float orbWeight(float w, float h, int n) {
        float free = w - TAB_GAP * (n - 1);
        return free <= h ? ORB_WEIGHT : Math.min(ORB_WEIGHT, h * (n - 1) / (free - h));
    }

    /** Places [n] tabs in a bar of [w] by [h] pixels. */
    public static void layout(Bar bar, Looks.Look look, float density, float w, float h, int n) {
        float height = Math.max(1, h - look.f(Looks.NAV_LIFT) * density);
        int layout = look.i(Looks.NAV_LAYOUT);
        float gap = TAB_GAP * density;
        bar.split = layout == Looks.SPLIT && n >= 2;
        placeTabs(bar, w, gap, n);
        bar.area.set(0, 0, w, height);
        bar.pill.set(0, 0, w, height);
        float round = look.f(Looks.NAV_ROUND);
        bar.radius = round * height / 2f;
        if (layout == Looks.DOCKED) {
            bar.radius = round * Math.min(18 * density, height / 2);
        } else if (bar.split) {
            float left = bar.left[n - 1];
            float right = bar.right[n - 1];
            float size = Math.min(height, right - left);
            float center = (left + right) / 2f;
            bar.orb.set(
                    center - size / 2f,
                    (height - size) / 2f,
                    center + size / 2f,
                    (height + size) / 2f);
            bar.orbRadius = size / 2f * Math.max(round, 0.35f);
            bar.pill.right =
                    Math.min(bar.right[n - 2] + gap * 0.25f, bar.orb.left - 10 * density);
        }
    }

    private static void placeTabs(Bar bar, float w, float gap, int n) {
        float total = 0;
        float[] weights = new float[Math.max(n, 1)];
        for (int i = 0; i < n; i++) {
            weights[i] = bar.split && i == n - 1 ? bar.orbWeight : 1f;
            total += weights[i];
        }
        if (bar.left.length != n) {
            bar.left = new float[n];
            bar.right = new float[n];
        }
        float free = Math.max(0, w - gap * (n - 1));
        float x = 0;
        for (int i = 0; i < n; i++) {
            float width = total > 0 ? free * weights[i] / total : 0;
            bar.left[i] = x;
            bar.right[i] = x + width;
            x += width + gap;
        }
    }

    /**
     * Turns [bar] around for a right-to-left layout of width [w], where the first tab is on the
     * right.
     */
    static void mirror(Bar bar, float w) {
        for (int i = 0; i < bar.left.length; i++) {
            float left = bar.left[i];
            bar.left[i] = w - bar.right[i];
            bar.right[i] = w - left;
        }
        mirror(bar.pill, w);
        mirror(bar.orb, w);
    }

    private static void mirror(RectF r, float w) {
        r.set(w - r.right, r.top, w - r.left, r.bottom);
    }

    // ---- The marker of the open tab ----

    /** Draws the marker of the open tab. [labels] tells whether the tabs show their names. */
    public static void indicator(
            Canvas c, Scene s, Bar bar, Motion m, int n, boolean labels, int accent) {
        if (!m.live || n == 0) return;
        switch (s.look.i(Looks.NAV_INDICATOR)) {
            case Looks.CAPSULE -> capsule(c, s, bar, m, n, accent);
            case Looks.DOT -> dot(c, s, bar, m, n, labels, accent);
            case Looks.LINE -> line(c, s, bar, m, n, accent);
            case Looks.GLOW -> glow(c, s, bar, m, n, labels, accent);
            default -> {}
        }
    }

    /** The value of [xs] at the place [at], which can lie between two tabs. */
    private static float at(float[] xs, float at) {
        if (xs.length == 0) return 0;
        at = Math.max(0, Math.min(xs.length - 1, at));
        int i = (int) Math.floor(at);
        return lerp(xs[i], xs[Math.min(xs.length - 1, i + 1)], at - i);
    }

    private static float centerOf(Bar bar, Motion m, int n) {
        float middle = (m.a + m.b) / 2f;
        if (bar.split && middle > n - 1.5f) {
            float lastButOne = (bar.left[n - 2] + bar.right[n - 2]) / 2f;
            return lerp(lastButOne, bar.orb.centerX(), clamp(middle - (n - 2)));
        }
        return (at(bar.left, middle) + at(bar.right, middle)) / 2f;
    }

    private static void capsule(Canvas c, Scene s, Bar bar, Motion m, int n, int accent) {
        placeCapsule(bar, m, n, s.density);
        boolean inOrb = bar.split && m.a > n - 1.5f && m.b > n - 1.5f;
        float radius = bar.radius > 0 || inOrb ? CAPSULE.height() / 2f : 6 * s.density;
        switch (s.look.i(Looks.NAV_MATERIAL)) {
            case Looks.GLASSY, Looks.TINTED -> {
                int[] light = {0x30ffffff, 0x14ffffff, 0x1effffff};
                FILL.setShader(downwards(CAPSULE, light, null));
                c.drawRoundRect(CAPSULE, radius, radius, FILL);
                FILL.setShader(null);
                float shine = Math.max(0.35f, s.look.f(Looks.GLASS_RIM) * 0.7f);
                rim(c, s, CAPSULE, radius, shine);
            }
            case Looks.OUTLINE -> {
                FILL.setShader(null);
                FILL.setColor(alpha(accent, 0.14f));
                c.drawRoundRect(CAPSULE, radius, radius, FILL);
                STROKE.setStrokeWidth(Math.max(1f, s.density * 0.8f));
                STROKE.setColor(alpha(accent, 0.75f));
                c.drawRoundRect(CAPSULE, radius, radius, STROKE);
            }
            default -> {
                FILL.setShader(new LinearGradient(
                        CAPSULE.left,
                        CAPSULE.top,
                        CAPSULE.right,
                        CAPSULE.bottom,
                        accent,
                        mix(accent, s.colors[HIGHLIGHT], 0.35f),
                        Shader.TileMode.CLAMP));
                c.drawRoundRect(CAPSULE, radius, radius, FILL);
                FILL.setShader(null);
            }
        }
    }

    /** Sets [CAPSULE] between the places that it has over the tabs next to it. */
    private static void placeCapsule(Bar bar, Motion m, int n, float density) {
        float part = cells(bar, m.a, n, density);
        float left = lerp(CELL.left, NEXT_CELL.left, part);
        part = cells(bar, m.b, n, density);
        float right = lerp(CELL.right, NEXT_CELL.right, part);
        part = cells(bar, (m.a + m.b) / 2f, n, density);
        CAPSULE.set(
                Math.min(left, right),
                lerp(CELL.top, NEXT_CELL.top, part),
                Math.max(left, right),
                lerp(CELL.bottom, NEXT_CELL.bottom, part));
    }

    /** Sets [CELL] and [NEXT_CELL] to the tabs around [at]; returns the part of the way. */
    private static float cells(Bar bar, float at, int n, float density) {
        int i = (int) Math.floor(Math.max(0, at));
        cell(bar, Math.min(i, n - 1), n, density, CELL);
        cell(bar, Math.min(i + 1, n - 1), n, density, NEXT_CELL);
        return at - i;
    }

    /** Sets [out] to the place of the capsule over tab [i]. */
    private static void cell(Bar bar, int i, int n, float density, RectF out) {
        float margin = 4 * density;
        if (bar.split && i == n - 1) {
            out.set(bar.orb);
            out.inset(margin, margin);
            return;
        }
        float height = bar.area.height();
        float top = Math.max(margin, (height - 64 * density) / 2f);
        float left = Math.max(bar.left.length > i ? bar.left[i] : 0, bar.pill.left + margin);
        float right = Math.min(bar.right.length > i ? bar.right[i] : 0, bar.pill.right - margin);
        float width = Math.min(right - left, 108 * density);
        float center = (left + right) / 2f;
        if (i == 0) center = Math.max(center, bar.pill.left + margin + width / 2f);
        out.set(center - width / 2f, top, center + width / 2f, height - top);
    }

    private static void dot(
            Canvas c, Scene s, Bar bar, Motion m, int n, boolean labels, int accent) {
        float d = s.density;
        float height = bar.area.height();
        float y = labels ? height - 5 * d : height * 0.5f + 17 * d;
        // The dot grows while its edges are further apart than the edges of a tab.
        float spread = Math.abs(at(bar.right, m.b) - at(bar.left, m.a));
        float stretch = spread - (at(bar.right, m.target) - at(bar.left, m.target));
        float width = 5 * d + Math.max(0, stretch * 0.25f);
        float center = centerOf(bar, m, n);
        SCRATCH.set(center - width / 2, y - 2.5f * d, center + width / 2, y + 2.5f * d);
        FILL.setShader(null);
        FILL.setColor(accent);
        c.drawRoundRect(SCRATCH, 2.5f * d, 2.5f * d, FILL);
    }

    private static void line(Canvas c, Scene s, Bar bar, Motion m, int n, int accent) {
        float d = s.density;
        float spread = at(bar.right, m.b) - at(bar.left, m.a);
        float width = Math.max(22 * d, Math.min(36 * d, spread * 0.4f));
        boolean onTop = s.look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
        float y = onTop ? 0 : bar.area.height() - 3 * d;
        float center = centerOf(bar, m, n);
        SCRATCH.set(center - width / 2, y, center + width / 2, y + 3 * d);
        FILL.setShader(null);
        FILL.setColor(accent);
        c.drawRoundRect(SCRATCH, 1.5f * d, 1.5f * d, FILL);
    }

    private static void glow(
            Canvas c, Scene s, Bar bar, Motion m, int n, boolean labels, int accent) {
        float height = bar.area.height();
        float x = centerOf(bar, m, n);
        float y = labels ? height * 0.4f : height * 0.5f;
        float radius = Math.min(46 * s.density, height * 0.85f);
        int[] light = {
            alpha(accent, 0.85f), alpha(accent, 0.42f), alpha(accent, 0.12f), alpha(accent, 0f)
        };
        float[] places = {0, 0.3f, 0.65f, 1};
        FILL.setShader(new RadialGradient(x, y, radius, light, places, Shader.TileMode.CLAMP));
        c.save();
        PATH.reset();
        PATH.addRoundRect(bar.pill, bar.radius, bar.radius, Path.Direction.CW);
        if (bar.split) {
            PATH.addRoundRect(bar.orb, bar.orbRadius, bar.orbRadius, Path.Direction.CW);
        }
        c.clipPath(PATH);
        c.drawCircle(x, y, radius, FILL);
        c.restore();
        FILL.setShader(null);
    }
}
