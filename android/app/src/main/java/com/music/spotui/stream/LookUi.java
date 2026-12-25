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
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.os.Build;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.RequiresApi;
import androidx.compose.foundation.layout.RowScope;
import androidx.compose.foundation.shape.RoundedCornerShape;
import androidx.compose.foundation.shape.RoundedCornerShapeKt;
import androidx.compose.runtime.MutableFloatState;
import androidx.compose.runtime.PrimitiveSnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.draw.DrawModifierKt;
import androidx.compose.ui.graphics.AndroidCanvas_androidKt;
import androidx.compose.ui.graphics.Brush;
import androidx.compose.ui.graphics.RectangleShapeKt;
import androidx.compose.ui.graphics.Shape;
import androidx.compose.ui.graphics.drawscope.ContentDrawScope;
import androidx.compose.ui.graphics.drawscope.DrawContext;
import androidx.compose.ui.graphics.drawscope.DrawScope;
import androidx.compose.ui.layout.LayoutCoordinates;
import androidx.compose.ui.layout.LayoutCoordinatesKt;
import androidx.compose.ui.layout.OnGloballyPositionedModifierKt;
import androidx.compose.ui.unit.LayoutDirection;
import com.music.spotui.NewerAndroid;
import com.music.spotui.lyrics.SpicyPerformance;
import com.music.spotui.play.SearchOverlay;
import com.music.spotui.ui.components.ComposeDraw;
import com.music.spotui.ui.navigation.Routes;
import com.music.spotui.ui.nowplaying.NowPlayingPane;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import kotlin.Unit;

/**
 * Applies the chosen {@link Looks.Look} to the bottom bar, the mini player and the app's surfaces:
 * their sizes and colours, and modifiers that draw them with {@link LookGlass}.
 *
 * <p>While the look is a classic one, the values passed in are returned as they are, so the
 * screens draw themselves. Methods that answer a screen begin with {@link Restyle#read}, which
 * makes the caller compose again when the look changes.
 */
public final class LookUi {
    // The places of the roles in a palette, as in ThemeStore.ROLES.
    private static final int BACKGROUND = 0;
    private static final int SURFACE = 1;
    private static final int RAISED = 2;
    private static final int SOFT = 3;
    private static final int ACCENT = 6;
    private static final int OUTLINE = 7;
    private static final int HIGHLIGHT = 8;

    private static Looks.Look look = new Looks.Look("Classic");
    private static boolean classic = true;
    static float density = 3f;

    private static final LookGlass.Scene SCENE = new LookGlass.Scene();
    private static final LookGlass.Slot NAV = new LookGlass.Slot();
    private static final LookGlass.Slot ORB = new LookGlass.Slot();
    private static final LookGlass.Slot MINI = new LookGlass.Slot();

    // The tabs of the bottom bar and the marker of the open one.
    private static final LookGlass.Bar BAR = new LookGlass.Bar();
    private static final LookGlass.Motion MOTION = new LookGlass.Motion();
    private static int count;

    /** The width of the bottom bar in dp in a wide window, and 0 in any other. */
    private static final MutableFloatState WIDE_BAR = PrimitiveSnapshotStateKt.mutableFloatStateOf(0);

    private static int selected = -1;
    private static Routes lastTab;

    /** Read while a bar is drawn; a new value draws it again. */
    private static MutableFloatState tick;

    private static boolean running;
    private static long lastFrame;

    // Where the page, the bottom bar and the mini player stand in the window.
    private static float pageX;
    private static float pageY;
    private static float navX;
    private static float navY;
    private static float miniX;
    private static float miniY;
    private static volatile WeakReference<LayoutCoordinates> miniPlace;

    /** The page as it was drawn last, for the glass above it. */
    private static RenderNode backdrop;

    private static int backdropWidth;
    private static int backdropHeight;

    /** Counts the recordings of {@link #backdrop}. */
    private static long backdropGen;

    static boolean backdropLive;
    private static volatile boolean chromeVisible = true;

    // The part of the page behind the bars, blurred once for all of them; see ensureBlurredBand.
    private static RenderNode blurSource;
    private static RenderNode blurredBand;
    private static int bandTop;
    private static float bandScale = 1f;

    /** The value of {@link #backdropGen} that the band was made from. */
    private static long bandGen = -1L;

    private static String bandEffectKey;

    /**
     * True while the mini player sits directly above the tab bar. Its drop shadow is left out then,
     * because the bar is only a few dp below and the shadow would show as a dark band between the
     * two that the bar's glass cuts off at its top edge.
     */
    private static volatile boolean miniOverTabs = true;

    /** The colour of the cover that plays, or 0. */
    private static int cover;

    // The outline of cards and chips.
    private static final Paint EDGE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF BOX = new RectF();
    private static Shader edgeLight;
    private static float edgeLightWidth;
    private static float edgeLightHeight;

    /** The rounded shapes handed out, by radius, and the radius of each of them. */
    private static final Map<Float, RoundedCornerShape> SHAPES = new HashMap<>();

    private static final Map<Shape, Float> RADII = new WeakHashMap<>();

    static {
        EDGE.setStyle(Paint.Style.STROKE);
    }

    private LookUi() {}

    /** Reads the saved look and draws the app with it. */
    public static void init(Context c) {
        try {
            density = c.getResources().getDisplayMetrics().density;
            // A new install keeps the default colours (Midnight Iris, ThemeStore.DEFAULT_PALETTE)
            // with the default style; the style no longer brings colours of its own.
            look = Looks.sane(Looks.active(c));
            classic = look.classic();
        } catch (Throwable e) {
            look = new Looks.Look("Classic");
            classic = true;
        }
        SeekStyle.init(c);
        MOTION.mode = look.i(Looks.MOTION);
        synchronized (SHAPES) {
            SHAPES.clear();
        }
        trimMemory();
        Restyle.changed();
    }

    // ---- Memory ----

    /** Releases cached RenderNodes, shaders and filters when hidden, theme-changed or trimmed. */
    public static void trimMemory() {
        releaseBackdropNodes();
        edgeLight = null;
        LookGlass.clearCache();
    }

    /** Reports whether the bottom bar chrome is shown; hides release glass RenderNodes at once. */
    public static void chromeVisible(boolean visible) {
        if (chromeVisible == visible) return;
        chromeVisible = visible;
        if (!visible) releaseBackdropNodes();
    }

    /** There are nodes from Android 12 on only; see {@link #backdrop()}. */
    @SuppressLint("NewApi")
    private static void releaseBackdropNodes() {
        backdropLive = false;
        if (backdrop != null) {
            backdrop.discardDisplayList();
            backdrop = null;
        }
        releaseBand();
        NAV.release();
        ORB.release();
        MINI.release();
        SCENE.backdrop = null;
        SCENE.blurred = null;
    }

    /** Called with nodes from Android 12 on only, like {@link #releaseBackdropNodes()}. */
    @SuppressLint("NewApi")
    private static void releaseBand() {
        if (blurSource != null) {
            if (Build.VERSION.SDK_INT >= 31) NewerAndroid.blur(blurSource, 0f);
            blurSource.discardDisplayList();
            blurSource = null;
        }
        if (blurredBand != null) {
            blurredBand.setUseCompositingLayer(false, null);
            blurredBand.discardDisplayList();
            blurredBand = null;
        }
        bandGen = -1L;
        bandEffectKey = null;
    }

    // ---- Colours and numbers ----

    /** The colour of a role in the palette in use, by its place in {@link ThemeStore#ROLES}. */
    private static int role(int i) {
        return ThemeStore.map(ThemeStore.DEFAULT[i]);
    }

    private static int[] palette() {
        int[] colors = new int[ThemeStore.DEFAULT.length];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = role(i);
        }
        return colors;
    }

    private static float dp(float v) {
        return v * density;
    }

    /** A colour as Compose packs it. */
    private static long packed(int argb) {
        return ((long) argb & 0xffffffffL) << 32;
    }

    /** The opposite of {@link #packed}, or 0 for a colour outside of sRGB. */
    private static int argb(long color) {
        return (color & 0x3fL) == 0 ? (int) (color >>> 32) : 0;
    }

    /** The first of two numbers that Compose packs into one, as it does with a place. */
    private static float first(long packed) {
        return Float.intBitsToFloat((int) (packed >>> 32));
    }

    private static float second(long packed) {
        return Float.intBitsToFloat((int) packed);
    }

    // ---- Modifiers ----

    private static Modifier onPlaced(Modifier m, Consumer<LayoutCoordinates> action) {
        return OnGloballyPositionedModifierKt.onGloballyPositioned(m, place -> {
            action.accept(place);
            return Unit.INSTANCE;
        });
    }

    private static Modifier drawBehind(Modifier m, Consumer<DrawScope> drawing) {
        return DrawModifierKt.drawBehind(m, scope -> {
            drawing.accept(scope);
            return Unit.INSTANCE;
        });
    }

    private static Canvas canvasOf(DrawScope s) {
        return AndroidCanvas_androidKt.getNativeCanvas(s.getDrawContext().getCanvas());
    }

    // ---- Movement ----

    /** Draws the bars again. */
    private static void tickle() {
        try {
            if (tick != null) tick.setFloatValue(tick.getFloatValue() + 1f);
        } catch (Throwable ignored) {
            // The bars are drawn again with their next change.
        }
    }

    private static void ensureTick() {
        if (tick != null) return;
        try {
            tick = PrimitiveSnapshotStateKt.mutableFloatStateOf(0f);
        } catch (Throwable ignored) {
            // Without it the bars are still drawn, only their marker does not move.
        }
    }

    /** Moves the marker frame by frame until it has arrived. */
    private static void animate() {
        if (running || !SpicyPerformance.analyze()) return;
        running = true;
        lastFrame = System.nanoTime();
        Choreographer.getInstance().postFrameCallback(LookUi::moveMarker);
    }

    private static void moveMarker(long now) {
        if (!SpicyPerformance.analyze()) {
            running = false;
            return;
        }
        float seconds = (now - lastFrame) / 1e9f;
        lastFrame = now;
        running = MOTION.step(seconds <= 0 ? 0.016f : seconds);
        tickle();
        if (running) Choreographer.getInstance().postFrameCallback(LookUi::moveMarker);
    }

    // ---- The bottom bar ----

    /** Moves the tab bar's marker to the tab [route] of the tabs shown. */
    public static void route(List<? extends Routes> tabs, String route) {
        if (classic) return;
        count = tabs.size();
        int found = indexOf(tabs, route);
        ensureTick();
        if (found == selected) return;
        selected = found;
        if (found < 0) return;
        MOTION.mode = look.i(Looks.MOTION);
        MOTION.to(found);
        animate();
    }

    private static int indexOf(List<? extends Routes> tabs, String route) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).getRoute().equals(route)) return i;
        }
        return -1;
    }

    /** The tabs in the order the bar's style asks for: a split bar puts Search last. */
    public static List<Routes> tabs(List<? extends Routes> list) {
        Restyle.read();
        List<Routes> tabs = new ArrayList<>(list);
        if (isSplit() && tabs.size() > 1) {
            int search = indexOf(tabs, "search");
            if (search >= 0) tabs.add(tabs.remove(search));
        }
        lastTab = tabs.isEmpty() ? null : tabs.get(tabs.size() - 1);
        return tabs;
    }

    private static boolean isSplit() {
        return !classic && look.i(Looks.NAV_LAYOUT) == Looks.SPLIT;
    }

    /** Tells how wide the bottom bar is in a wide window, in dp, or 0 for any other window. */
    public static void wideBar(float width) {
        WIDE_BAR.setFloatValue(width);
    }

    private static float orbWeight() {
        float wideBar = WIDE_BAR.getFloatValue();
        if (wideBar <= 0) return LookGlass.orbWeight();
        return LookGlass.orbWeight(wideBar, barsHeight(0), Math.max(count, 1));
    }

    /** The width of the item [tab] of the tab bar: the bubble of a split bar has its own. */
    public static Modifier item(Routes tab, RowScope row) {
        Restyle.read();
        Modifier none = Modifier.Companion;
        boolean isBubble = isSplit() && count >= 2 && tab == lastTab;
        return isBubble ? row.weight(none, orbWeight(), true) : none;
    }

    /** Whether the item [tab] of the tab bar can have a label at all. */
    public static boolean label(Routes tab) {
        Restyle.read();
        if (classic) return true;
        if (look.i(Looks.NAV_LABELS) == Looks.HIDDEN) return false;
        return !isSplit() || tab != lastTab;
    }

    /** Whether every tab shows its label, where the bar would do so for [always]. */
    public static boolean labels(boolean always) {
        Restyle.read();
        return always && (classic || look.i(Looks.NAV_LABELS) == Looks.ALWAYS);
    }

    /** The colour of the open tab, or 0 for the colour of the text. */
    private static int selectedColor() {
        return switch (look.i(Looks.NAV_COLOR)) {
            case Looks.ACCENT_COLOR -> role(ACCENT);
            case Looks.HIGHLIGHT_COLOR -> role(HIGHLIGHT);
            case Looks.ON_ACCENT_COLOR -> role(isOnAccent() ? BACKGROUND : ACCENT);
            default -> 0;
        };
    }

    /** Whether the marker behind the open tab is filled with the accent. */
    private static boolean isOnAccent() {
        int material = look.i(Looks.NAV_MATERIAL);
        return look.i(Looks.NAV_INDICATOR) == Looks.CAPSULE
                && material != Looks.GLASSY
                && material != Looks.OUTLINE;
    }

    /** The colour of the marker. */
    private static int markerColor() {
        int color = selectedColor();
        boolean fills = look.i(Looks.NAV_COLOR) == Looks.ON_ACCENT_COLOR;
        return fills || color == 0 ? role(ACCENT) : color;
    }

    /** The colour of the open tab, packed as for Compose, in place of [color]. */
    public static long navOn(long color) {
        Restyle.read();
        if (classic) return color;
        int own = selectedColor();
        return own == 0 ? color : packed(own);
    }

    /** The colour of the other tabs, which no look changes so far. */
    public static long navOff(long color) {
        return color;
    }

    /** The height of the bottom bar in dp, with the gap below it. */
    public static float navHeight(float h) {
        Restyle.read();
        return classic ? h : look.f(Looks.NAV_HEIGHT) + look.f(Looks.NAV_LIFT);
    }

    /**
     * The height in dp of the bottom bar and the mini player where they stand beside each other:
     * that of the higher one.
     */
    public static float barsHeight(float h) {
        Restyle.read();
        if (classic) return h;
        return Math.max(look.f(Looks.NAV_HEIGHT), look.f(Looks.MINI_HEIGHT));
    }

    /** The gap below the bottom bar in dp, which {@link #navHeight} includes. */
    public static float navLift() {
        Restyle.read();
        return classic ? 0 : look.f(Looks.NAV_LIFT);
    }

    /** Whether the bottom bar lies on the window's edge instead of floating above it. */
    public static boolean navDocked() {
        Restyle.read();
        return !classic && look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
    }

    /** The gap beside the bottom bar in dp. */
    public static float navSide(float side) {
        Restyle.read();
        return classic ? side : look.f(Looks.NAV_MARGIN);
    }

    /** Draws the bottom bar behind its tabs. */
    public static Modifier nav(Modifier modifier) {
        Restyle.read();
        if (classic) return modifier;
        ensureTick();
        Modifier placed = onPlaced(modifier, place -> {
            long at = LayoutCoordinatesKt.positionInRoot(place);
            navX = first(at);
            navY = second(at);
        });
        Modifier drawn = drawBehind(placed, LookUi::drawNav);
        float lift = look.f(Looks.NAV_LIFT);
        return lift > 0 ? ComposeDraw.bottomPadding(drawn, lift) : drawn;
    }

    private static void drawNav(DrawScope s) {
        try {
            if (tick != null) tick.getFloatValue();
            Canvas c = canvasOf(s);
            float width = ComposeDraw.width(s);
            int tabs = Math.max(count, 1);
            int material = look.i(Looks.NAV_MATERIAL);
            boolean docked = look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
            if (!MOTION.live && selected >= 0) MOTION.to(selected);
            BAR.orbWeight = orbWeight();
            LookGlass.layout(BAR, look, density, width, ComposeDraw.height(s), tabs);
            boolean mirrored = s.getLayoutDirection() == LayoutDirection.Rtl;
            if (mirrored) LookGlass.mirror(BAR, width);
            prepare(navX, navY, material);
            // The bar's shadow stays below its top edge, so it does not darken the gap under the
            // mini player.
            int shadow = LookGlass.SHADOW_BELOW;
            LookGlass.material(
                    c, SCENE, NAV, BAR.pill, BAR.radius, material, true, docked, shadow);
            if (BAR.split) {
                LookGlass.material(
                        c, SCENE, ORB, BAR.orb, BAR.orbRadius, material, true, false, shadow);
            }
            LookGlass.Motion motion = mirrored ? MOTION.turned() : MOTION;
            boolean labels = look.i(Looks.NAV_LABELS) != Looks.HIDDEN;
            LookGlass.indicator(c, SCENE, BAR, motion, tabs, labels, markerColor());
        } catch (Throwable ignored) {
            // The tabs stay usable without their background.
        }
    }

    /** The gradient behind the tab bar, in the strength and material the style asks for. */
    public static Brush strip(Brush brush) {
        Restyle.read();
        if (classic) return brush;
        Integer docked = dockedColor();
        if (docked != null) return ComposeDraw.solid(docked);
        float strength = look.f(Looks.STRIP);
        // At full strength the bottom bar's own brush is used; it has the same stops.
        if (strength >= 0.999f) return brush;
        if (strength <= 0.001f) return ComposeDraw.solid(0);
        float[] alphas = LookGlass.stripAlphas(strength);
        int[] stops = new int[alphas.length];
        for (int i = 0; i < alphas.length; i++) {
            stops[i] = LookGlass.alpha(role(BACKGROUND), alphas[i]);
        }
        return ComposeDraw.verticalGradient(stops);
    }

    /** The colour of the strip below a docked bar that covers it, or null for the gradient. */
    private static Integer dockedColor() {
        if (look.i(Looks.NAV_LAYOUT) != Looks.DOCKED) return null;
        return switch (look.i(Looks.NAV_MATERIAL)) {
            case Looks.OUTLINE -> role(BACKGROUND);
            case Looks.SOLID -> role(SURFACE);
            case Looks.TINTED -> LookGlass.mix(role(RAISED), role(ACCENT), 0.2f);
            default -> null;
        };
    }

    // ---- What lies behind the glass ----

    /** Fills [SCENE] for a surface of [material] whose canvas begins at [x] and [y]. */
    private static void prepare(float x, float y, int material) {
        SCENE.look = look;
        SCENE.density = density;
        SCENE.colors = palette();
        SCENE.cover = cover;
        SCENE.backdrop = backdropLive ? backdrop : null;
        SCENE.backdropGen = backdropGen;
        SCENE.bx = x - pageX;
        SCENE.by = y - pageY;
        boolean live = Build.VERSION.SDK_INT >= 31
                && material == Looks.GLASSY
                && backdropLive
                && backdrop != null;
        if (live) ensureBlurredBand(SCENE.by);
        boolean ready = live && blurredBand != null && blurredBand.hasDisplayList();
        SCENE.blurred = ready ? blurredBand : null;
        SCENE.blurScale = ready ? bandScale : 1f;
        SCENE.blurTop = ready ? bandTop : 0f;
    }

    /**
     * Records and blurs the bottom chrome region of [backdrop] once per frame at reduced scale,
     * shared by MINI, NAV and ORB so only one small blurred RenderNode is allocated.
     */
    private static void ensureBlurredBand(float surfaceTop) {
        if (Build.VERSION.SDK_INT < 31) return;
        if (backdrop == null || backdropWidth <= 0 || backdropHeight <= 0) return;
        float blurDp = look.f(Looks.GLASS_BLUR);
        float blur = blurDp * density;
        float scale = LookGlass.glassScale(blurDp);
        if (blur * scale < 0.5f) {
            // Clear glass needs no shared blur band; without one the slots sample the backdrop
            // directly within their own clipped bounds.
            releaseBand();
            return;
        }
        int top = topOfBand(surfaceTop, blur);
        String effectKey = blur + ":" + scale + ":" + SCENE.colors[BACKGROUND];
        boolean current = blurredBand != null
                && blurredBand.hasDisplayList()
                && bandGen == backdropGen
                && bandTop == top
                && effectKey.equals(bandEffectKey);
        if (current) return;
        if (top != bandTop) {
            MINI.drawnKey = null;
            NAV.drawnKey = null;
            ORB.drawnKey = null;
        }
        if (blurSource == null) blurSource = new RenderNode("spotishit-glass-blur");
        if (blurredBand == null) blurredBand = new RenderNode("spotishit-glass-band");
        if (!effectKey.equals(bandEffectKey)) {
            NewerAndroid.blur(blurSource, blur * scale);
            bandEffectKey = effectKey;
        }
        recordBand(top, scale);
        bandTop = top;
        bandScale = scale;
        bandGen = backdropGen;
    }

    /** The first line of the page that a bar can show, with a margin for the blur. */
    private static int topOfBand(float surfaceTop, float blur) {
        float margin = Math.max(blur * 2f, 16f * density) + 8f * density;
        float top = surfaceTop > 0f ? surfaceTop : Float.MAX_VALUE;
        if (navY > 0f) top = Math.min(top, navY - pageY);
        if (miniY > 0f) {
            top = Math.min(top, miniY - pageY);
        } else if (navY > 0f) {
            top = Math.min(top, navY - pageY - dp(look.f(Looks.MINI_HEIGHT) + 28f));
        }
        if (top == Float.MAX_VALUE) {
            float bars = look.f(Looks.NAV_HEIGHT)
                    + look.f(Looks.NAV_LIFT)
                    + look.f(Looks.MINI_HEIGHT)
                    + 48f;
            top = Math.max(0f, backdropHeight - dp(bars));
        }
        // Steps of 32 pixels, so a bar that moves a little keeps the band.
        int stepped = ((int) Math.floor(top - margin)) & ~31;
        return Math.max(0, Math.min(backdropHeight - 1, stepped));
    }

    @RequiresApi(31)
    private static void recordBand(int top, float scale) {
        int width = Math.max(1, (int) Math.ceil(backdropWidth * scale));
        int height = Math.max(1, (int) Math.ceil(Math.max(1, backdropHeight - top) * scale));
        blurSource.setPosition(0, 0, width, height);
        RecordingCanvas source = blurSource.beginRecording(width, height);
        source.drawColor(SCENE.colors[BACKGROUND]);
        // Clip strictly to the band bounds so Skia's blur filter never expands to full backdrop
        // size.
        source.clipRect(0, 0, width, height);
        source.scale(scale, scale);
        source.translate(0f, -top);
        source.drawRenderNode(backdrop);
        blurSource.endRecording();
        // Bake the blurred reduced-resolution node into a compositing layer once at 1:1 scale so
        // MINI, NAV and ORB sample the cached blurred texture instead of re-blurring when upscaled.
        blurredBand.setPosition(0, 0, width, height);
        blurredBand.setUseCompositingLayer(true, LookGlass.LAYER_PAINT);
        RecordingCanvas band = blurredBand.beginRecording(width, height);
        band.drawRenderNode(blurSource);
        blurredBand.endRecording();
    }

    /** Records the page while a bar above it is made of glass. */
    public static Modifier backdrop() {
        Restyle.read();
        Modifier none = Modifier.Companion;
        if (classic || !look.glass() || Build.VERSION.SDK_INT < 31) {
            backdropLive = false;
            return none;
        }
        Modifier placed = onPlaced(none, place -> {
            long at = LayoutCoordinatesKt.positionInRoot(place);
            pageX = first(at);
            pageY = second(at);
        });
        return DrawModifierKt.drawWithContent(placed, scope -> {
            record(scope);
            return Unit.INSTANCE;
        });
    }

    /** Draws the page, by way of [backdrop] when a bar is there to show it. */
    @RequiresApi(31)
    private static void record(ContentDrawScope s) {
        Canvas canvas = canvasOf(s);
        if (!chromeVisible || !canvas.isHardwareAccelerated()) {
            backdropLive = false;
            s.drawContent();
            return;
        }
        int width = Math.max(1, (int) Math.ceil(ComposeDraw.width(s)));
        int height = Math.max(1, (int) Math.ceil(ComposeDraw.height(s)));
        if (backdrop == null) backdrop = new RenderNode("spotishit-backdrop");
        RenderNode node = backdrop;
        node.setPosition(0, 0, width, height);
        RecordingCanvas recording = node.beginRecording(width, height);
        DrawContext context = s.getDrawContext();
        androidx.compose.ui.graphics.Canvas own = context.getCanvas();
        try {
            context.setCanvas(AndroidCanvas_androidKt.Canvas(recording));
            s.drawContent();
        } finally {
            context.setCanvas(own);
            node.endRecording();
        }
        canvas.drawRenderNode(node);
        backdropWidth = width;
        backdropHeight = height;
        backdropGen++;
        backdropLive = true;
    }

    // ---- The mini player ----

    /** Called by the bottom bar with whether tabs are shown under the mini player. */
    public static void miniOverTabs(boolean tabs) {
        if (miniOverTabs == tabs) return;
        miniOverTabs = tabs;
        tickle();
    }

    /** The shadow mode for the mini player: none above the tab bar, all round otherwise. */
    static int miniShadow(boolean overTabs) {
        return overTabs ? LookGlass.SHADOW_NONE : LookGlass.SHADOW_ALL;
    }

    /** The gap beside the mini player in dp. */
    public static float miniSide(float v) {
        Restyle.read();
        if (classic) return v;
        return look.i(Looks.MINI_SHAPE) == Looks.DOCK ? 0 : look.f(Looks.MINI_MARGIN);
    }

    /** The gap below the mini player in dp. */
    public static float miniBottom(float v) {
        Restyle.read();
        if (classic) return v;
        if (look.i(Looks.MINI_SHAPE) == Looks.DOCK) return 0;
        return look.i(Looks.NAV_LAYOUT) == Looks.DOCKED ? v : Math.max(v, 10);
    }

    /** The height of the mini player in dp. */
    public static float miniHeight(float v) {
        Restyle.read();
        return classic ? v : look.f(Looks.MINI_HEIGHT);
    }

    /** The gap between the edge of the mini player and its cover in dp. */
    public static float miniInset(float v) {
        Restyle.read();
        if (classic) return v;
        return switch (look.i(Looks.MINI_SHAPE)) {
            case Looks.PILL -> Math.max(v, look.f(Looks.MINI_HEIGHT) * 0.2f);
            case Looks.DOCK -> Math.max(v, 12);
            default -> v;
        };
    }

    public static Shape miniShape(Shape shape) {
        Restyle.read();
        if (classic) return shape;
        return switch (look.i(Looks.MINI_SHAPE)) {
            case Looks.PILL -> RoundedCornerShapeKt.RoundedCornerShape(50);
            case Looks.DOCK -> RectangleShapeKt.getRectangleShape();
            default -> shape;
        };
    }

    /**
     * The mini player's corner radius in pixels for a card [w] by [h] pixels, so drawings such as
     * the Vibes snow can follow its outline. [density] converts dp to pixels.
     */
    public static float miniCornerPx(float w, float h, float density) {
        if (classic) return Math.min(h / 2f, 10f * density);
        return switch (look.i(Looks.MINI_SHAPE)) {
            case Looks.PILL -> h / 2f;
            case Looks.DOCK -> 0;
            default -> Math.min(h / 2f, 10f * look.f(Looks.CORNERS) * density);
        };
    }

    /** Follows the place of the mini player and draws its background. */
    public static Modifier mini(Modifier modifier) {
        Restyle.read();
        Modifier placed = onPlaced(modifier, LookUi::miniPlaced);
        if (classicMini()) return placed;
        ensureTick();
        return drawBehind(placed, LookUi::drawMini);
    }

    private static void miniPlaced(LayoutCoordinates place) {
        miniPlace = new WeakReference<>(place);
        long at = LayoutCoordinatesKt.positionInRoot(place);
        boolean moved = second(at) != miniY;
        miniX = first(at);
        miniY = second(at);
        // The focused search overlay sits above the mini-player, so it refits when the mini-player
        // appears or moves.
        if (moved) SearchOverlay.miniMoved();
    }

    private static void drawMini(DrawScope s) {
        try {
            if (tick != null) tick.getFloatValue();
            float width = ComposeDraw.width(s);
            float height = ComposeDraw.height(s);
            float radius = miniCornerPx(width, height, density);
            int material = look.i(Looks.MINI_MATERIAL);
            boolean docked = look.i(Looks.MINI_SHAPE) == Looks.DOCK;
            prepare(miniX, miniY, material);
            BOX.set(0, 0, width, height);
            int shadow = miniShadow(miniOverTabs);
            LookGlass.material(
                    canvasOf(s), SCENE, MINI, BOX, radius, material, false, docked, shadow);
        } catch (Throwable ignored) {
            // The song stays readable without its background.
        }
    }

    /** The top of the mini player in the window, or -1 while there is none. */
    private static int miniTop() {
        try {
            WeakReference<LayoutCoordinates> held = miniPlace;
            LayoutCoordinates place = held == null ? null : held.get();
            if (place == null || !place.isAttached()) return -1;
            return Math.round(second(LayoutCoordinatesKt.positionInRoot(place)));
        } catch (Throwable e) {
            return -1;
        }
    }

    /** What is left of [height] below the mini player, or -1 when the search does not end there. */
    private static int searchGap(int height, int top, int bottom, int nav) {
        if (bottom > nav || top <= 0 || height <= 0 || top >= height) return -1;
        return height - top;
    }

    /**
     * The upper edge of the mini player in [window], or of the bottom bar while Now Playing is a
     * pane beside it, which has the mini player's place.
     */
    private static int barsTop(View window) {
        int bars = NowPlayingPane.barsBesidePane(window.getContext());
        return bars > 0 ? window.getHeight() - bars : miniTop();
    }

    /**
     * Ends the search page above the mini player and returns the padding it still needs at the
     * bottom, which is [bottom] when there is no mini player.
     */
    public static int searchBottom(View root, int bottom, int nav) {
        try {
            ViewGroup parent = (ViewGroup) root.getParent();
            int gap = parent == null ? -1 : searchGap(parent.getHeight(), barsTop(parent), bottom, nav);
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) root.getLayoutParams();
            int margin = Math.max(0, gap);
            if (params != null && params.bottomMargin != margin) {
                params.bottomMargin = margin;
                root.setLayoutParams(params);
            }
            return gap >= 0 ? 0 : bottom;
        } catch (Throwable e) {
            return bottom;
        }
    }

    /** The colour behind the mini player's content: none when a material is drawn there. */
    public static long miniFill(long color) {
        Restyle.read();
        return classicMini() ? color : 0L;
    }

    /** How strongly the blurred cover shines through the mini player, from 0 to 1. */
    public static float miniArt(float alpha) {
        Restyle.read();
        return classic ? alpha : look.f(Looks.MINI_ART);
    }

    /**
     * How the mini player takes the song's colour: one of the {@code SONG_} values of {@link
     * Looks}.
     */
    public static int songColour() {
        Restyle.read();
        return look.i(Looks.MINI_COLOUR);
    }

    /**
     * True when the mini player is drawn by its own classic card instead of one of the materials.
     */
    public static boolean classicMini() {
        Restyle.read();
        return classic || look.i(Looks.MINI_MATERIAL) == Looks.CLEAR;
    }

    /** True when the mini player is made of glass, so colour laid over it stays see-through. */
    public static boolean glassMini() {
        Restyle.read();
        return !classic && look.i(Looks.MINI_MATERIAL) == Looks.GLASSY;
    }

    /** Takes the colour of the cover that plays, for the glass, and returns it as it is. */
    public static long cover(long color) {
        int own = argb(color);
        if (own != 0 && own != cover) {
            cover = own | 0xff000000;
            if (!classic && look.f(Looks.GLASS_COVER) > 0) tickle();
        }
        return color;
    }

    // ---- Shapes and surfaces ----

    /** A shape with rounded corners of [radius] dp, as much as the look asks for. */
    public static RoundedCornerShape round(float radius) {
        Restyle.read();
        float scale = classic ? 1f : look.f(Looks.CORNERS);
        float value = Math.round(radius * scale * 4f) / 4f;
        synchronized (SHAPES) {
            RoundedCornerShape shape = SHAPES.get(value);
            if (shape == null) {
                shape = ComposeDraw.roundedCorners(value);
                SHAPES.put(value, shape);
                // Shapes of one radius are equal. An equal key would stay in the map in place of
                // this one, and its entry would go with the older shape.
                RADII.remove(shape);
                RADII.put(shape, value);
            }
            return shape;
        }
    }

    /**
     * [m] with a background in [color], drawn as the style's glass or outline where that is one of
     * the app's surfaces.
     */
    public static Modifier bg(Modifier m, long color, Shape shape) {
        Restyle.read();
        int style = classic ? Looks.FILLED_SURFACES : look.i(Looks.SURFACES);
        if (style == Looks.FILLED_SURFACES || !isSurface(argb(color))) {
            return ComposeDraw.background(m, color, shape);
        }
        return surface(m, color, shape, style == Looks.GLASS_SURFACES);
    }

    private static boolean isSurface(int color) {
        return color != 0 && (color == role(RAISED) || color == role(SOFT));
    }

    private static Modifier surface(Modifier m, long color, Shape shape, boolean glass) {
        boolean circle = shape == RoundedCornerShapeKt.getCircleShape();
        Float known;
        synchronized (SHAPES) {
            known = RADII.get(shape);
        }
        if (known == null && shape == RectangleShapeKt.getRectangleShape()) known = 0f;
        // The outline follows a circle, a rectangle and the shapes of round().
        boolean hasEdge = circle || known != null;
        if (!glass && !hasEdge) return ComposeDraw.background(m, color, shape);
        int base = argb(color);
        int fill = glass
                ? LookGlass.alpha(LookGlass.mix(base, 0xffffffff, 0.06f), 0.62f)
                : LookGlass.alpha(base, 0);
        Modifier filled = ComposeDraw.background(m, packed(fill), shape);
        if (!hasEdge) return filled;
        float radius = circle ? Float.MAX_VALUE : known;
        return drawBehind(filled, scope -> drawEdge(scope, radius, glass));
    }

    /** Draws the outline of a surface whose corners have a radius of [radiusDp], or less. */
    private static void drawEdge(DrawScope s, float radiusDp, boolean glass) {
        try {
            float width = ComposeDraw.width(s);
            float height = ComposeDraw.height(s);
            float stroke = Math.max(1f, dp(glass ? 0.8f : 1f));
            float radius = Math.min(Math.min(width, height) / 2f, dp(radiusDp));
            radius = Math.max(0, radius - stroke / 2);
            if (glass) {
                EDGE.setShader(edgeLight(width, height));
            } else {
                EDGE.setShader(null);
                EDGE.setColor(role(OUTLINE));
            }
            EDGE.setStrokeWidth(stroke);
            BOX.set(stroke / 2, stroke / 2, width - stroke / 2, height - stroke / 2);
            canvasOf(s).drawRoundRect(BOX, radius, radius, EDGE);
            EDGE.setShader(null);
        } catch (Throwable ignored) {
            // The surface stays usable without its outline.
        }
    }

    /** The light on the edge of a glass surface. Rows of one list have the same size. */
    private static Shader edgeLight(float width, float height) {
        if (edgeLight == null || edgeLightWidth != width || edgeLightHeight != height) {
            edgeLightWidth = width;
            edgeLightHeight = height;
            int[] light = {0x40ffffff, 0x0cffffff, 0x18ffffff};
            edgeLight = new LinearGradient(
                    0, 0, width * 0.35f, height, light, null, Shader.TileMode.CLAMP);
        }
        return edgeLight;
    }
}
