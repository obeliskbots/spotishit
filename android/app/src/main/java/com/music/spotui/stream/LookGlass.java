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

/** Framework component for look glass. */
public final class LookGlass {
    static final String LENS =
        "uniform shader content;\n" +
        "uniform float2 origin;\n" +
        "uniform float2 size;\n" +
        "uniform float radius;\n" +
        "uniform float bezel;\n" +
        "uniform float strength;\n" +
        "uniform float disperse;\n" +
        "uniform float4 tint;\n" +
        "uniform float shine;\n" +
        "uniform float vibrance;\n" +
        "uniform float dpx;\n" +
        "float box(float2 p, float2 b, float r) {\n" +
        "  float2 q = abs(p) - b + float2(r);\n" +
        "  return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;\n" +
        "}\n" +
        "half4 main(float2 coord) {\n" +
        "  float2 hs = size * 0.5;\n" +
        "  float2 p = coord - origin - hs;\n" +
        "  float r = min(radius, min(hs.x, hs.y));\n" +
        "  float d = box(p, hs, r);\n" +
        "  float alpha = clamp(0.5 - d, 0.0, 1.0);\n" +
        "  if (alpha <= 0.0) { return half4(0.0); }\n" +
        "  float e = 0.75;\n" +
        "  float2 n = float2(box(p + float2(e, 0.0), hs, r) - box(p - float2(e, 0.0), hs, r), box(p + float2(0.0, e), hs, r) - box(p - float2(0.0, e), hs, r));\n" +
        "  float nl = length(n);\n" +
        "  if (nl > 0.0001) { n = n / nl; } else { n = float2(0.0); }\n" +
        "  float depth = clamp(-d / max(bezel, 1.0), 0.0, 1.0);\n" +
        "  float t = 1.0 - depth;\n" +
        "  float bend = 1.0 - sqrt(max(0.0, 1.0 - t * t));\n" +
        "  float2 shift = -n * strength * bend;\n" +
        "  float3 col;\n" +
        "  if (disperse > 0.001) {\n" +
        "    float k = disperse * 0.42;\n" +
        "    col.r = content.eval(coord + shift * (1.0 + k)).r;\n" +
        "    col.g = content.eval(coord + shift).g;\n" +
        "    col.b = content.eval(coord + shift * (1.0 - k)).b;\n" +
        "  } else {\n" +
        "    col = content.eval(coord + shift).rgb;\n" +
        "  }\n" +
        "  float l = dot(col, float3(0.2126, 0.7152, 0.0722));\n" +
        "  col = clamp(mix(float3(l), col, vibrance), 0.0, 1.0);\n" +
        "  col = mix(col, tint.rgb, tint.a);\n" +
        "  float rim = 1.0 - smoothstep(0.0, 1.7 * dpx, -d);\n" +
        "  float lit = dot(n, normalize(float2(-0.45, -0.89)));\n" +
        "  float spec = rim * (0.22 + 0.78 * max(lit, 0.0)) * shine;\n" +
        "  float low = rim * max(-lit, 0.0) * shine * 0.5;\n" +
        "  float sheen = pow(t, 4.0) * max(lit, 0.0) * 0.16 * shine;\n" +
        "  col = clamp(col + float3(spec * 0.85 + low * 0.45 + sheen), 0.0, 1.0);\n" +
        "  return half4(half3(col) * alpha, alpha);\n" +
        "}\n";

    /** Tracks drawing state for a single glass surface. */
    public static final class Slot {
        RenderNode node;
        RuntimeShader shader;
        RenderEffect effect;
        String key;
        String drawnKey;

        /** Discards GPU display lists and shaders held by this slot. */
        public void release() {
            if (node != null) {
                if (Build.VERSION.SDK_INT >= 31) node.setRenderEffect(null);
                node.discardDisplayList();
                node = null;
            }
            shader = null;
            effect = null;
            key = null;
            drawnKey = null;
        }
    }

    /** Holds the recorded scene used as a glass backdrop. */
    public static final class Scene {
        public float density = 3f;
        public int[] colors = ThemeStore.DEFAULT;
        public Looks.Look look;
        public Object backdrop;
        /** Optional shared pre-blurred backdrop band recorded at [blurScale] starting at [blurTop]. */
        public RenderNode blurred;
        public float blurScale = 1f;
        public float blurTop;
        public long backdropGen;
        public float bx, by;
        public int cover;
        public boolean preview;
    }

    /** Advances the animated tab indicator. */
    public static final class Motion {
        public float a, b, va, vb, target;
        public boolean live;
        public int mode = 1;
        public void to(int index) {
            if (index < 0) return;
            if (!live || mode == 2) { a = b = target = index; va = vb = 0; live = true; return; }
            target = index;
        }
        public boolean step(float dt) {
            if (!live) return false;
            dt = Math.min(dt, 0.032f);
            boolean right = target >= (a + b) / 2f;
            float fast = mode == 1 ? 520f : 300f, slow = mode == 1 ? 150f : 300f;
            float ka = right ? slow : fast, kb = right ? fast : slow;
            float[] s1 = spring(a, va, target, ka, dt), s2 = spring(b, vb, target, kb, dt);
            a = s1[0]; va = s1[1]; b = s2[0]; vb = s2[1];
            if (Math.abs(a - target) < 0.002f && Math.abs(b - target) < 0.002f && Math.abs(va) < 0.01f && Math.abs(vb) < 0.01f) { a = b = target; va = vb = 0; return false; }
            return true;
        }
        static float[] spring(float x, float v, float to, float k, float dt) {
            float damping = 2f * (float) Math.sqrt(k) * 0.82f;
            int steps = 4; float h = dt / steps;
            for (int i = 0; i < steps; i++) { float f = -k * (x - to) - damping * v; v += f * h; x += v * h; }
            return new float[]{x, v};
        }
    }

    private static final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** Bilinear filter paint used when upscaling the reduced-resolution blurred backdrop layer. */
    static final Paint LAYER_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final Path path = new Path();
    private static final RectF tmp = new RectF();
    private static final RectF cellOne = new RectF();
    private static final RectF cellTwo = new RectF();
    private static final RectF cellKeep = new RectF();
    private static BlurMaskFilter cachedShadowFilter;
    private static float cachedShadowBlur = -1f;
    static { stroke.setStyle(Paint.Style.STROKE); }

    /** Clears cached paint filters when trimming memory. */
    static void clearCache() {
        cachedShadowFilter = null;
        cachedShadowBlur = -1f;
    }

    /**
     * Resolution scale for the shared blurred glass backdrop: 1/4 scale for normal frost blurs
     * (16x fewer pixels; the blur hides the downscale), 1/2 for light blurs, and 1/1 when clear.
     */
    static float glassScale(float blurDp) {
        if (blurDp >= 6f) return 0.25f;
        if (blurDp >= 2f) return 0.5f;
        return 1f;
    }

    /**
     * The colour stops of the gradient behind the bottom bar and mini player, as alphas of the
     * background colour at evenly spaced positions from top to bottom, for strip strength [k].
     * It starts fully transparent, so the strip has no visible top edge.
     */
    public static float[] stripAlphas(float k) {
        return new float[]{0f, 0.55f * k, 0.72f * k, 0.88f * k};
    }

    public static int alpha(int c, float a) { return (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24) | (c & 0xffffff); }
    public static int mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int r = Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = Math.round((a & 255) + ((b & 255) - (a & 255)) * t);
        return 0xff000000 | r << 16 | g << 8 | bl;
    }

    static boolean lens() { return Build.VERSION.SDK_INT >= 33; }

    /** No drop shadow. */
    public static final int SHADOW_NONE = 0;
    /** A drop shadow that spreads around every side of the surface. */
    public static final int SHADOW_ALL = 1;
    /**
     * A drop shadow that stays below the surface's top edge, so it never darkens what sits
     * directly above it. The bottom bar uses it because the mini player sits just above.
     */
    public static final int SHADOW_BELOW = 2;

    /** The mask blur radius in pixels for a shadow of [amount] (0 to 1). */
    static float shadowBlur(float density, float amount) { return (5f + 15f * amount) * density; }

    /**
     * How far past its rectangle a mask blur of [blur] pixels stays visible: Skia turns the
     * radius into a standard deviation of about 0.58 times the radius, and three of those reach
     * about 1.75 times the radius.
     */
    static float blurReach(float blur) { return blur * 1.75f + 2f; }

    /**
     * Places the shadow rectangle for surface [r] in [out]. With [SHADOW_BELOW] the rectangle
     * starts low enough that the blur fades out before it reaches [r]'s top edge. Returns false
     * when no shadow should be drawn, including a surface too short to keep its shadow below.
     */
    static boolean shadowRect(RectF r, float density, float amount, int mode, RectF out) {
        if (mode == SHADOW_NONE || amount <= 0.01f) return false;
        float d = density;
        out.set(r.left + 2 * d, r.top + (2f + 4f * amount) * d, r.right - 2 * d, r.bottom + (2f + 5f * amount) * d);
        if (mode == SHADOW_BELOW) {
            float top = r.top + blurReach(shadowBlur(d, amount));
            if (top > out.bottom - d) return false;
            out.top = Math.max(out.top, top);
        }
        return true;
    }

    public static void shadow(Canvas c, Scene s, RectF r, float radius, float amount) {
        shadow(c, s, r, radius, amount, SHADOW_ALL);
    }

    public static void shadow(Canvas c, Scene s, RectF r, float radius, float amount, int mode) {
        float d = s.density;
        if (!shadowRect(r, d, amount, mode, tmp)) return;
        float blur = shadowBlur(d, amount);
        if (cachedShadowFilter == null || Math.abs(cachedShadowBlur - blur) > 0.25f) {
            cachedShadowBlur = blur;
            cachedShadowFilter = new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL);
        }
        shade.setColor(alpha(0xff000000, 0.18f + 0.4f * amount));
        shade.setMaskFilter(cachedShadowFilter);
        c.drawRoundRect(tmp, radius, radius, shade);
        shade.setMaskFilter(null);
    }

    public static void material(Canvas c, Scene s, Slot slot, RectF r, float radius, int material, boolean nav, boolean docked) {
        material(c, s, slot, r, radius, material, nav, docked, SHADOW_ALL);
    }

    /**
     * Draws a surface in [material]. [shadow] is one of [SHADOW_NONE], [SHADOW_ALL] or
     * [SHADOW_BELOW]; docked and outlined surfaces never get a shadow.
     */
    public static void material(Canvas c, Scene s, Slot slot, RectF r, float radius, int material, boolean nav, boolean docked, int shadow) {
        if (material == Looks.CLEAR || r.width() < 1 || r.height() < 1) return;
        Looks.Look l = s.look; float d = s.density; int[] p = s.colors;
        radius = Math.max(0, Math.min(radius, Math.min(r.width(), r.height()) / 2f));
        if (!docked && material != Looks.OUTLINE) shadow(c, s, r, radius, l.f(Looks.GLASS_SHADOW), shadow);
        switch (material) {
            case Looks.SOLID: {
                int base = cover(s, nav ? p[1] : p[2], 0.22f);
                fill.setShader(null); fill.setColor(base);
                c.drawRoundRect(r, radius, radius, fill);
                stroke.setStrokeWidth(Math.max(1f, d * 0.8f));
                stroke.setShader(new LinearGradient(0, r.top, 0, r.bottom, new int[]{0x1effffff, 0x05ffffff, 0x00ffffff}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
                if (docked) { stroke.setShader(null); stroke.setColor(alpha(p[7], 0.9f)); c.drawLine(r.left, r.top + stroke.getStrokeWidth() / 2, r.right, r.top + stroke.getStrokeWidth() / 2, stroke); }
                else { inset(r, stroke.getStrokeWidth() / 2); c.drawRoundRect(tmp, radius, radius, stroke); }
                stroke.setShader(null);
                break;
            }
            case Looks.TINTED: {
                int a = mix(p[2], p[6], 0.34f), b = mix(p[2], p[8], 0.30f);
                a = cover(s, a, 0.35f); b = cover(s, b, 0.2f);
                fill.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, a, b, Shader.TileMode.CLAMP));
                c.drawRoundRect(r, radius, radius, fill);
                fill.setShader(new LinearGradient(0, r.top, 0, r.bottom, new int[]{0x22ffffff, 0x00ffffff, 0x14000000}, null, Shader.TileMode.CLAMP));
                c.drawRoundRect(r, radius, radius, fill); fill.setShader(null);
                stroke.setStrokeWidth(Math.max(1f, d)); stroke.setColor(alpha(mix(p[6], 0xffffffff, 0.3f), 0.42f));
                inset(r, stroke.getStrokeWidth() / 2); c.drawRoundRect(tmp, radius, radius, stroke);
                break;
            }
            case Looks.OUTLINE: {
                fill.setShader(null); fill.setColor(alpha(p[0], 0.94f));
                c.drawRoundRect(r, radius, radius, fill);
                stroke.setStrokeWidth(Math.max(1f, d * 0.75f)); stroke.setColor(p[7]);
                if (docked) c.drawLine(r.left, r.top + stroke.getStrokeWidth() / 2, r.right, r.top + stroke.getStrokeWidth() / 2, stroke);
                else { inset(r, stroke.getStrokeWidth() / 2); c.drawRoundRect(tmp, radius, radius, stroke); }
                break;
            }
            case Looks.GLASSY:
                glass(c, s, slot, r, radius);
                break;
            default:
                break;
        }
    }

    static int cover(Scene s, int base, float most) {
        float k = s.look.f(Looks.GLASS_COVER);
        if (s.cover == 0 || k <= 0) return base;
        return mix(base, mix(s.cover, 0xff000000, 0.45f), k * most);
    }

    static void inset(RectF r, float by) { tmp.set(r.left + by, r.top + by, r.right - by, r.bottom - by); }

    static int tintColor(Scene s) {
        Looks.Look l = s.look; float t = l.f(Looks.GLASS_TINT);
        int base = s.colors[1];
        int to = t >= 0 ? 0xffffffff : 0xff000000;
        int c = mix(base, to, Math.abs(t));
        float k = l.f(Looks.GLASS_COVER);
        if (s.cover != 0 && k > 0) c = mix(c, s.cover, k * 0.85f);
        return c;
    }

    static float tintAmount(Scene s) {
        Looks.Look l = s.look; float a = l.f(Looks.GLASS_FROST);
        float k = l.f(Looks.GLASS_COVER);
        if (s.cover != 0 && k > 0) a = Math.max(a, k * 0.42f);
        return Math.min(0.95f, a);
    }

    public static void glass(Canvas c, Scene s, Slot slot, RectF r, float radius) {
        Looks.Look l = s.look; float d = s.density;
        boolean hasShared = s.blurred != null && c.isHardwareAccelerated() && Build.VERSION.SDK_INT >= 31;
        boolean live = (hasShared || s.backdrop instanceof RenderNode) && c.isHardwareAccelerated() && Build.VERSION.SDK_INT >= 31;
        int tint = tintColor(s); float amount = tintAmount(s); float shine = l.f(Looks.GLASS_RIM);
        if (Build.VERSION.SDK_INT < 31 || !live) {
            fill.setShader(null); fill.setColor(alpha(mix(s.colors[1], tint, amount), 0.86f));
            c.drawRoundRect(r, radius, radius, fill);
            rim(c, s, r, radius, shine);
            return;
        }
        boolean shaded = lens() && (l.f(Looks.GLASS_REFRACT) > 0.01f || l.f(Looks.GLASS_DISPERSE) > 0.01f);
        if (hasShared && !shaded) {
            if (slot.node != null) slot.release();
            // Draw the shared blurred band directly with a round-rect clip, using no slot layer.
            float invScale = 1f / s.blurScale;
            c.save();
            path.reset(); path.addRoundRect(r, radius, radius, Path.Direction.CW); c.clipPath(path);
            c.translate(-s.bx, -(s.by - s.blurTop));
            c.scale(invScale, invScale);
            c.drawRenderNode(s.blurred);
            c.restore();
            fill.setShader(null); fill.setColor(alpha(tint, amount));
            c.drawRoundRect(r, radius, radius, fill);
            rim(c, s, r, radius, shine);
            return;
        }
        float blur = hasShared ? 0f : l.f(Looks.GLASS_BLUR) * d;
        // With the shared blurred backdrop, refraction bends strictly inward so only 2 px AA margin is needed.
        int pad = hasShared ? 2 : (int) Math.ceil(Math.max(blur * 1.6f, 2 * d) + 2);
        int w = (int) Math.ceil(r.width()) + pad * 2, h = (int) Math.ceil(r.height()) + pad * 2;
        if (slot.node == null) slot.node = new RenderNode("spotishit-glass");
        RenderNode node = slot.node;
        String drawnKey = s.backdropGen + ":" + hasShared + ":" + w + "x" + h + ":" + Math.round((s.bx + r.left) * 2f)
            + "," + Math.round((s.by + r.top) * 2f) + ":" + s.blurTop + ":" + s.blurScale + ":" + s.colors[0];
        if (!node.hasDisplayList() || !drawnKey.equals(slot.drawnKey)) {
            node.setPosition(0, 0, w, h);
            RecordingCanvas rc = node.beginRecording(w, h);
            rc.drawColor(s.colors[0]);
            // Clip strictly to slot bounds so RuntimeShader RenderEffect input never expands.
            rc.clipRect(0, 0, w, h);
            if (hasShared) {
                float invScale = 1f / s.blurScale;
                rc.translate(-(s.bx + r.left - pad), -(s.by + r.top - pad - s.blurTop));
                rc.scale(invScale, invScale);
                rc.drawRenderNode(s.blurred);
            } else {
                rc.translate(-(s.bx + r.left - pad), -(s.by + r.top - pad));
                rc.drawRenderNode((RenderNode) s.backdrop);
            }
            node.endRecording();
            slot.drawnKey = drawnKey;
        }
        float shortSide = Math.min(r.width(), r.height());
        float bezel = Math.min(shortSide * 0.46f, 24 * d);
        float strength = l.f(Looks.GLASS_REFRACT) * bezel * 0.9f;
        String key = w + "," + h + "," + pad + "," + radius + "," + blur + "," + strength + "," + l.f(Looks.GLASS_DISPERSE) + "," + tint + "," + amount + "," + shine + "," + shaded;
        if (!key.equals(slot.key)) {
            slot.key = key;
            RenderEffect blurEffect = blur >= 0.5f ? RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) : null;
            RenderEffect effect = blurEffect;
            if (shaded) {
                if (slot.shader == null) slot.shader = new RuntimeShader(LENS);
                RuntimeShader sh = slot.shader;
                sh.setFloatUniform("origin", pad, pad);
                sh.setFloatUniform("size", r.width(), r.height());
                sh.setFloatUniform("radius", radius);
                sh.setFloatUniform("bezel", bezel);
                sh.setFloatUniform("strength", strength);
                sh.setFloatUniform("disperse", l.f(Looks.GLASS_DISPERSE));
                sh.setFloatUniform("tint", ((tint >> 16) & 255) / 255f, ((tint >> 8) & 255) / 255f, (tint & 255) / 255f, amount);
                sh.setFloatUniform("shine", shine);
                sh.setFloatUniform("vibrance", 1.22f);
                sh.setFloatUniform("dpx", d);
                RenderEffect lensEffect = RenderEffect.createRuntimeShaderEffect(sh, "content");
                effect = blurEffect == null ? lensEffect : RenderEffect.createChainEffect(lensEffect, blurEffect);
            }
            slot.effect = effect;
            node.setRenderEffect(effect);
        }
        c.save();
        if (!shaded) { path.reset(); path.addRoundRect(r, radius, radius, Path.Direction.CW); c.clipPath(path); }
        c.translate(r.left - pad, r.top - pad);
        c.drawRenderNode(node);
        c.restore();
        if (!shaded) {
            fill.setShader(null); fill.setColor(alpha(tint, amount));
            c.drawRoundRect(r, radius, radius, fill);
            rim(c, s, r, radius, shine);
        }
    }

    public static void rim(Canvas c, Scene s, RectF r, float radius, float shine) {
        if (shine <= 0.01f) return;
        float d = s.density;
        stroke.setStrokeWidth(Math.max(1f, d * 0.9f));
        stroke.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
            new int[]{alpha(0xffffffff, 0.75f * shine), alpha(0xffffffff, 0.08f * shine), alpha(0xffffffff, 0.04f * shine), alpha(0xffffffff, 0.38f * shine)},
            new float[]{0, 0.35f, 0.65f, 1}, Shader.TileMode.CLAMP));
        inset(r, stroke.getStrokeWidth() / 2);
        c.drawRoundRect(tmp, Math.max(0, radius - stroke.getStrokeWidth() / 2), Math.max(0, radius - stroke.getStrokeWidth() / 2), stroke);
        stroke.setShader(null);
    }

    /** Describes the geometry and colors of a navigation bar surface. */
    public static final class Bar {
        public final RectF pill = new RectF(), orb = new RectF(), area = new RectF();
        public float[] left = new float[0], right = new float[0];
        public boolean split;
        public float radius, orbRadius;
    }

    public static float orbWeight() { return 0.62f; }

    public static void layout(Bar bar, Looks.Look l, float density, float w, float h, int n) {
        float lift = l.f(Looks.NAV_LIFT) * density;
        float barH = Math.max(1, h - lift);
        int layout = l.i(Looks.NAV_LAYOUT);
        bar.split = layout == Looks.SPLIT && n >= 2;
        float gap = 8 * density;
        float total = 0; float[] weights = new float[Math.max(n, 1)];
        for (int i = 0; i < n; i++) { weights[i] = bar.split && i == n - 1 ? orbWeight() : 1f; total += weights[i]; }
        float avail = Math.max(0, w - gap * (n - 1));
        if (bar.left.length != n) {
            bar.left = new float[n];
            bar.right = new float[n];
        }
        float x = 0;
        for (int i = 0; i < n; i++) { float cw = total > 0 ? avail * weights[i] / total : 0; bar.left[i] = x; bar.right[i] = x + cw; x += cw + gap; }
        bar.area.set(0, 0, w, barH);
        float round = l.f(Looks.NAV_ROUND);
        if (layout == Looks.DOCKED) { bar.pill.set(0, 0, w, barH); bar.radius = round * Math.min(18 * density, barH / 2); }
        else if (bar.split) {
            float orbD = Math.min(barH, bar.right[n - 1] - bar.left[n - 1]);
            float cx = (bar.left[n - 1] + bar.right[n - 1]) / 2f;
            bar.orb.set(cx - orbD / 2f, (barH - orbD) / 2f, cx + orbD / 2f, (barH + orbD) / 2f);
            bar.orbRadius = orbD / 2f * Math.max(round, 0.35f);
            bar.pill.set(0, 0, Math.min(bar.right[n - 2] + gap * 0.25f, bar.orb.left - 10 * density), barH);
            bar.radius = round * barH / 2f;
        } else { bar.pill.set(0, 0, w, barH); bar.radius = round * barH / 2f; }
    }

    static float edge(float[] xs, float at) {
        if (xs.length == 0) return 0;
        at = Math.max(0, Math.min(xs.length - 1, at));
        int i = (int) Math.floor(at); int j = Math.min(xs.length - 1, i + 1); float f = at - i;
        return xs[i] + (xs[j] - xs[i]) * f;
    }

    public static void indicator(Canvas c, Scene s, Bar bar, Motion m, int n, boolean labels, int accent) {
        Looks.Look l = s.look; int kind = l.i(Looks.NAV_INDICATOR); float d = s.density;
        if (kind == Looks.NONE || !m.live || n == 0) return;
        float barH = bar.area.height();
        float x0 = edge(bar.left, m.a), x1 = edge(bar.right, m.b);
        float center = (edge(bar.left, (m.a + m.b) / 2f) + edge(bar.right, (m.a + m.b) / 2f)) / 2f;
        if (bar.split && (m.a + m.b) / 2f > n - 1.5f) { float f = Math.max(0, Math.min(1, (m.a + m.b) / 2f - (n - 2))); center = lerp((bar.left[n - 2] + bar.right[n - 2]) / 2f, bar.orb.centerX(), f); }
        int material = l.i(Looks.NAV_MATERIAL);
        boolean inOrb = bar.split && m.a > n - 1.5f && m.b > n - 1.5f;
        switch (kind) {
            case Looks.CAPSULE: {
                int ia = (int) Math.floor(Math.max(0, m.a)), ib = (int) Math.floor(Math.max(0, m.b));
                float mid = (m.a + m.b) / 2f; int im = (int) Math.floor(Math.max(0, mid));
                cell(bar, Math.min(ia, n - 1), n, d, cellOne); cell(bar, Math.min(ia + 1, n - 1), n, d, cellTwo);
                float x0c = lerp(cellOne.left, cellTwo.left, m.a - ia);
                cell(bar, Math.min(ib, n - 1), n, d, cellOne); cell(bar, Math.min(ib + 1, n - 1), n, d, cellTwo);
                float x1c = lerp(cellOne.right, cellTwo.right, m.b - ib);
                cell(bar, Math.min(im, n - 1), n, d, cellOne); cell(bar, Math.min(im + 1, n - 1), n, d, cellTwo);
                float y0 = lerp(cellOne.top, cellTwo.top, mid - im), y1 = lerp(cellOne.bottom, cellTwo.bottom, mid - im);
                cellKeep.set(Math.min(x0c, x1c), y0, Math.max(x0c, x1c), y1);
                float rr = bar.radius > 0 || inOrb ? cellKeep.height() / 2f : 6 * d;
                if (material == Looks.GLASSY || material == Looks.TINTED) {
                    fill.setShader(new LinearGradient(0, cellKeep.top, 0, cellKeep.bottom, new int[]{0x30ffffff, 0x14ffffff, 0x1effffff}, null, Shader.TileMode.CLAMP));
                    c.drawRoundRect(cellKeep, rr, rr, fill); fill.setShader(null);
                    rim(c, s, cellKeep, rr, Math.max(0.35f, l.f(Looks.GLASS_RIM) * 0.7f));
                } else if (material == Looks.OUTLINE) {
                    fill.setShader(null); fill.setColor(alpha(accent, 0.14f)); c.drawRoundRect(cellKeep, rr, rr, fill);
                    stroke.setStrokeWidth(Math.max(1f, d * 0.8f)); stroke.setColor(alpha(accent, 0.75f)); c.drawRoundRect(cellKeep, rr, rr, stroke);
                } else {
                    fill.setShader(new LinearGradient(cellKeep.left, cellKeep.top, cellKeep.right, cellKeep.bottom, accent, mix(accent, s.colors[8], 0.35f), Shader.TileMode.CLAMP));
                    c.drawRoundRect(cellKeep, rr, rr, fill); fill.setShader(null);
                }
                break;
            }
            case Looks.DOT: {
                float y = labels ? barH - 5 * d : barH * 0.5f + 17 * d;
                float stretch = Math.abs(x1 - x0) - (edge(bar.right, m.target) - edge(bar.left, m.target));
                float wDot = 5 * d + Math.max(0, stretch * 0.25f);
                fill.setShader(null); fill.setColor(accent);
                tmp.set(center - wDot / 2, y - 2.5f * d, center + wDot / 2, y + 2.5f * d);
                c.drawRoundRect(tmp, 2.5f * d, 2.5f * d, fill);
                break;
            }
            case Looks.LINE: {
                float lw = Math.max(22 * d, Math.min(36 * d, (x1 - x0) * 0.4f));
                boolean top = l.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
                float y = top ? 0 : barH - 3 * d;
                fill.setShader(null); fill.setColor(accent);
                tmp.set(center - lw / 2, y, center + lw / 2, y + 3 * d);
                c.drawRoundRect(tmp, 1.5f * d, 1.5f * d, fill);
                break;
            }
            case Looks.GLOW: {
                float cy = labels ? barH * 0.4f : barH * 0.5f;
                float rad = Math.min(46 * d, barH * 0.85f);
                fill.setShader(new RadialGradient(center, cy, rad, new int[]{alpha(accent, 0.85f), alpha(accent, 0.42f), alpha(accent, 0.12f), alpha(accent, 0f)}, new float[]{0, 0.3f, 0.65f, 1}, Shader.TileMode.CLAMP));
                c.save(); path.reset(); path.addRoundRect(bar.pill, bar.radius, bar.radius, Path.Direction.CW); if (bar.split) path.addRoundRect(bar.orb, bar.orbRadius, bar.orbRadius, Path.Direction.CW); c.clipPath(path);
                c.drawCircle(center, cy, rad, fill); c.restore(); fill.setShader(null);
                break;
            }
            default:
                break;
        }
    }

    static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    static void cell(Bar bar, int i, int n, float d, RectF out) {
        float barH = bar.area.height();
        if (bar.split && i == n - 1) { out.set(bar.orb.left + 4 * d, bar.orb.top + 4 * d, bar.orb.right - 4 * d, bar.orb.bottom - 4 * d); return; }
        float padY = Math.max(4 * d, (barH - 64 * d) / 2f);
        float left = bar.left.length > i ? bar.left[i] : 0, right = bar.right.length > i ? bar.right[i] : 0;
        left = Math.max(left, bar.pill.left + 4 * d); right = Math.min(right, bar.pill.right - 4 * d);
        float width = Math.min(right - left, 108 * d), mid = (left + right) / 2f;
        if (i == 0) mid = Math.max(mid, bar.pill.left + 4 * d + width / 2f);
        out.set(mid - width / 2f, padY, mid + width / 2f, barH - padY);
    }
}
