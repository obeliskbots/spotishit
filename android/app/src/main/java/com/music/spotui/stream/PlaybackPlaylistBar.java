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
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for playback playlist bar. */
public final class PlaybackPlaylistBar {
    static final int BACK = 1;
    static final int FULL = 2;
    static final float BAR_DP = 56f;
    static final float BUTTON_DP = 48f;
    static final float BUTTON_END_DP = 20f;
    static final float ACTIONS_CENTER_DP = 43f;
    static final float MIN_HEADER_DP = 120f;
    private static final int TEXT = 0xffc8ecfa;
    private static final int BACKGROUND = 0xff182225;
    private static final int BRAND = 0xffff5364;
    private static final String HEADER = "playlist-header";
    static final String LIKED_HEADER = "liked-header";
    private static final int LIKED_TOP = 0xff3d6272;
    private static WeakReference<Object> likedAction = new WeakReference<>(null);
    private static final ThreadLocal<Bar> PENDING = new ThreadLocal<>();
    private static final Map<Object, Bar> BARS = new WeakHashMap<>();
    private static Typeface typeface;
    private static Method layoutInfo;
    private static Method visibleItems;
    private static Method firstIndex;
    private static Method itemKey;
    private static Method itemOffset;
    private static Method itemSize;
    private static Method drawSize;
    private static Method drawContext;
    private static Method contextCanvas;
    private static Method nativeCanvas;
    private PlaybackPlaylistBar() { }

    static final class Geometry {
        float bg;
        float arrow;
        float content;
        int flags() { return (arrow >= 0.5f ? BACK : 0) | (content >= 0.5f ? FULL : 0); }
    }

    static float clamp(float value) { return value < 0 ? 0 : value > 1 ? 1 : value; }

    static float smooth(float value) { float t = clamp(value); return t * t * (3f - 2f * t); }

    static Geometry measure(boolean headerVisible, int headerOffset, int headerSize, int firstVisible, float status, float density) {
        Geometry result = new Geometry();
        if (headerVisible) {
            if (headerSize < MIN_HEADER_DP * density) { return result; }
            float barBottom = status + BAR_DP * density;
            float travel = (barBottom + ACTIONS_CENTER_DP * density) - (headerOffset + headerSize);
            result.arrow = smooth(-headerOffset / (32f * density));
            result.bg = smooth((travel + 160f * density) / (160f * density));
            result.content = smooth((travel + 56f * density) / (56f * density));
            return result;
        }
        if (firstVisible >= 1) { result.bg = 1; result.arrow = 1; result.content = 1; }
        return result;
    }

    static int blend(int color, int base, float weight) {
        int r = Math.round(((color >> 16) & 255) * weight + ((base >> 16) & 255) * (1 - weight));
        int g = Math.round(((color >> 8) & 255) * weight + ((base >> 8) & 255) * (1 - weight));
        int b = Math.round((color & 255) * weight + (base & 255) * (1 - weight));
        return 0xff000000 | r << 16 | g << 8 | b;
    }

    static int alpha(int color, float alpha) { return (Math.round(((color >>> 24) & 255) * clamp(alpha)) << 24) | (color & 0xffffff); }

    private static final class Bar {
        final WeakReference<Object> list;
        Object title;
        Object palette;
        boolean playing;
        Object nav;
        Object play;
        float density = 1;
        float status;
        float width = 360;
        int color = blend(0xff314e5a, ThemeStore.map(BACKGROUND), 0.55f);
        String header = HEADER;
        boolean liked;
        int brand = ThemeStore.map(BRAND);
        int icon = ThemeStore.map(BACKGROUND);
        Object flags;
        Object draw;
        Object tapBlock;
        Object backBlock;
        Object playBlock;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        float scale = 1;
        Bar(Object list) { this.list = new WeakReference<>(list); }
        Geometry geometry() {
            try {
                Object list = this.list.get(); if (list == null) { return new Geometry(); }
                Object info = invoke(layoutInfo(), list);
                List<?> items = (List<?>) invoke(visibleItems(), info);
                for (Object item : items) {
                    if (header.equals(invoke(itemKey(), item))) {
                        return measure(true, (Integer) invoke(itemOffset(), item), (Integer) invoke(itemSize(), item), 0, status, density);
                    }
                }
                return measure(false, 0, 0, (Integer) invoke(firstIndex(), list), status, density);
            } catch (Throwable ignored) { return new Geometry(); }
        }
    }

    private static Object invoke(Method method, Object target, Object... args) throws Exception { return method.invoke(target, args); }
    private static Method find(String type, String name, Class<?>... parameters) throws Exception {
        Class<?> owner;
        try { owner = Class.forName(type); } catch (ClassNotFoundException error) { com.music.spotui.LookupLog.missingClass(type); throw error; }
        try { Method method = owner.getMethod(name, parameters); method.setAccessible(true); return method; }
        catch (NoSuchMethodException error) { com.music.spotui.LookupLog.missingMethod(owner, name, parameters.length); throw error; }
    }
    private static Method layoutInfo() throws Exception { if (layoutInfo == null) { layoutInfo = find("androidx.compose.foundation.lazy.LazyListState", "getLayoutInfo"); } return layoutInfo; }
    private static Method visibleItems() throws Exception { if (visibleItems == null) { visibleItems = find("androidx.compose.foundation.lazy.LazyListLayoutInfo", "getVisibleItemsInfo"); } return visibleItems; }
    private static Method firstIndex() throws Exception { if (firstIndex == null) { firstIndex = find("androidx.compose.foundation.lazy.LazyListState", "getFirstVisibleItemIndex"); } return firstIndex; }
    private static Method itemKey() throws Exception { if (itemKey == null) { itemKey = find("androidx.compose.foundation.lazy.LazyListItemInfo", "getKey"); } return itemKey; }
    private static Method itemOffset() throws Exception { if (itemOffset == null) { itemOffset = find("androidx.compose.foundation.lazy.LazyListItemInfo", "getOffset"); } return itemOffset; }
    private static Method itemSize() throws Exception { if (itemSize == null) { itemSize = find("androidx.compose.foundation.lazy.LazyListItemInfo", "getSize"); } return itemSize; }
    private static Method drawSize() throws Exception { if (drawSize == null) { drawSize = find("androidx.compose.ui.graphics.drawscope.DrawScope", "getSize-NH-jbRc"); } return drawSize; }
    private static Method drawContext() throws Exception { if (drawContext == null) { drawContext = find("androidx.compose.ui.graphics.drawscope.DrawScope", "getDrawContext"); } return drawContext; }
    private static Method contextCanvas() throws Exception { if (contextCanvas == null) { contextCanvas = find("androidx.compose.ui.graphics.drawscope.DrawContext", "getCanvas"); } return contextCanvas; }
    private static Method nativeCanvas() throws Exception {
        if (nativeCanvas == null) { nativeCanvas = find("androidx.compose.ui.graphics.AndroidCanvas_androidKt", "getNativeCanvas", Class.forName("androidx.compose.ui.graphics.Canvas")); }
        return nativeCanvas;
    }
    static Canvas canvas(Object scope) throws Exception { return (Canvas) nativeCanvas().invoke(null, invoke(contextCanvas(), invoke(drawContext(), scope))); }
    static float[] size(Object scope) throws Exception {
        long packed = (Long) invoke(drawSize(), scope);
        return new float[]{Float.intBitsToFloat((int) (packed >> 32)), Float.intBitsToFloat((int) packed)};
    }

    public static void bar(Object list, boolean weekly, Object album, Object title, Object copy, Object palette, int count, Object facts,
                           Object downloading, boolean playing, Object nav, Object download, Object shuffle, Object mode, Object play) {
        try {
            Bar bar;
            synchronized (BARS) { bar = BARS.get(list); if (bar == null) { bar = new Bar(list); BARS.put(list, bar); } }
            bar.title = title; bar.palette = palette; bar.playing = playing; bar.nav = nav; bar.play = play;
            PENDING.set(bar);
        } catch (Throwable ignored) { PENDING.remove(); }
    }

    public static void liked(Object list, Object nav) {
        try {
            Bar bar;
            synchronized (BARS) { bar = BARS.get(list); if (bar == null) { bar = new Bar(list); BARS.put(list, bar); } }
            bar.header = LIKED_HEADER; bar.liked = true; bar.title = "Liked Songs"; bar.nav = nav; bar.palette = null;
            bar.brand = ThemeStore.map(BRAND); bar.icon = ThemeStore.map(BACKGROUND); bar.color = com.music.spotui.desk.Desk.likedBar(blend(LIKED_TOP, bar.icon, 0.78f));
            PENDING.set(bar);
        } catch (Throwable ignored) { PENDING.remove(); }
    }

    public static void likedPlay(Object action) { likedAction = new WeakReference<>(action); }

    static boolean likedPlaying() {
        try {
            Object state = PlaybackReflect.field(Class.forName("com.music.spotui.di.SongPlayer"), "boundState");
            if (state == null || !Boolean.TRUE.equals(PlaybackReflect.value(PlaybackReflect.call(state, "getPlayingState")))) { return false; }
            return String.valueOf(PlaybackReflect.value(PlaybackReflect.call(state, "getSpotifyPlaybackContext"))).contains("collection");
        } catch (Throwable ignored) { return false; }
    }

    private static Activity activity(Context context) {
        while (context instanceof ContextWrapper) { if (context instanceof Activity) { return (Activity) context; } context = ((ContextWrapper) context).getBaseContext(); }
        return null;
    }

    private static void prepare(Bar bar) throws Exception {
        Context context = (Context) PlaybackReflect.call(bar.nav, "getContext");
        bar.density = context.getResources().getDisplayMetrics().density;
        bar.width = context.getResources().getDisplayMetrics().widthPixels;
        float status = 0;
        if (!com.music.spotui.desk.Desk.isActive()) {
            Activity activity = activity(context);
            if (activity != null) {
                View decor = activity.getWindow().getDecorView(); WindowInsets insets = decor.getRootWindowInsets();
                if (insets != null) { status = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.statusBars()).top : insets.getSystemWindowInsetTop(); }
            }
            if (status <= 0) {
                int id = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
                status = id != 0 ? context.getResources().getDimensionPixelSize(id) : 24 * bar.density;
            }
        }
        bar.status = status;
        bar.scale = context.getResources().getConfiguration().fontScale;
        if (typeface == null) {
            try { typeface = context.getResources().getFont(com.music.spotui.R.font.montserrat_extrabold); }
            catch (Throwable ignored) { typeface = Typeface.create("sans-serif", Typeface.BOLD); }
        }
        if (!bar.liked) try {
            Object palette = PlaybackReflect.value(bar.palette);
            if (palette != null) {
                int primary = (int) (((Number) PlaybackReflect.call(palette, "getPrimary-0d7_KjU")).longValue() >>> 32);
                bar.color = blend(primary, ThemeStore.map(BACKGROUND), 0.55f);
            }
        } catch (Throwable ignored) { }
        if (bar.flags == null) {
            final Bar owner = bar;
            bar.flags = PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "derivedStateOf",
                    PlaybackReflect.function("Function0", (self, method, args) -> owner.geometry().flags()));
            bar.draw = PlaybackReflect.function("Function1", (self, method, args) -> { paint(owner, args[0]); return PlaybackReflect.unit(); });
            Object none = PlaybackReflect.function("Function1", (self, method, args) -> PlaybackReflect.unit());
            Object back = PlaybackReflect.function("Function1", (self, method, args) -> {
                try { PlaybackReflect.call(owner.nav, "popBackStack"); } catch (Throwable ignored) { }
                return PlaybackReflect.unit();
            });
            Object start = PlaybackReflect.function("Function1", (self, method, args) -> {
                try {
                    Object action = owner.liked ? likedAction.get() : owner.play;
                    if (action != null) { PlaybackReflect.call(action, "invoke"); }
                } catch (Throwable ignored) { }
                return PlaybackReflect.unit();
            });
            bar.tapBlock = taps(none);
            bar.backBlock = taps(back);
            bar.playBlock = taps(start);
        }
    }

    private static Object taps(Object onTap) throws Exception {
        return PlaybackReflect.function("Function2", (self, method, args) -> PlaybackReflect.stat("androidx.compose.foundation.gestures.TapGestureDetectorKt",
                "detectTapGestures$default", args[0], null, null, null, onTap, args[1], 7, null));
    }

    private static void paint(Bar bar, Object scope) {
        try {
            Geometry geometry = bar.geometry();
            if (geometry.bg <= 0 && geometry.arrow <= 0) { return; }
            Canvas canvas = canvas(scope); float[] size = size(scope); float d = bar.density; float width = size[0];
            float barBottom = bar.status + BAR_DP * d; float middle = bar.status + BAR_DP * d / 2f;
            Paint paint = bar.paint; paint.setStyle(Paint.Style.FILL);
            if (geometry.bg > 0) { paint.setColor(alpha(bar.color, geometry.bg)); canvas.drawRect(0, 0, width, barBottom, paint); }
            if (geometry.arrow > 0) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.2f * d); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setColor(alpha(ThemeStore.map(TEXT), geometry.arrow));
                Path path = bar.path; path.reset();
                path.moveTo(37f * d, middle); path.lineTo(19f * d, middle);
                path.moveTo(27f * d, middle - 8f * d); path.lineTo(19f * d, middle); path.lineTo(27f * d, middle + 8f * d);
                canvas.drawPath(path, paint);
            }
            if (geometry.content > 0) {
                float c = geometry.content;
                TextPaint text = bar.text; text.setTypeface(typeface); text.setTextSize(18f * bar.density * bar.scale); text.setColor(alpha(ThemeStore.map(TEXT), c));
                CharSequence title = TextUtils.ellipsize(String.valueOf(bar.title == null ? "" : bar.title), text, Math.max(0, width - 2 * 76f * d), TextUtils.TruncateAt.END);
                float measured = text.measureText(title, 0, title.length());
                Paint.FontMetrics metrics = text.getFontMetrics();
                float lift = (1f - c) * 12f * d;
                canvas.drawText(title, 0, title.length(), (width - measured) / 2f, middle - (metrics.ascent + metrics.descent) / 2f + lift, text);
                float scale = 0.6f + 0.4f * c;
                float radius = BUTTON_DP * d / 2f * scale; float cx = width - BUTTON_END_DP * d - BUTTON_DP * d / 2f; float cy = barBottom;
                boolean playing = bar.liked ? likedPlaying() : bar.playing;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(alpha(0x66000000, c)); canvas.drawCircle(cx, cy + 1.5f * d * scale, radius + 0.5f * d, paint);
                paint.setColor(alpha(bar.brand, c)); canvas.drawCircle(cx, cy, radius, paint);
                paint.setColor(alpha(bar.icon, c));
                float k = d * scale;
                if (playing) {
                    canvas.drawRoundRect(cx - 7f * k, cy - 8f * k, cx - 2f * k, cy + 8f * k, 1.2f * k, 1.2f * k, paint);
                    canvas.drawRoundRect(cx + 2f * k, cy - 8f * k, cx + 7f * k, cy + 8f * k, 1.2f * k, 1.2f * k, paint);
                } else {
                    Path path = bar.path; path.reset();
                    path.moveTo(cx - 5.5f * k, cy - 9f * k); path.lineTo(cx + 9.5f * k, cy); path.lineTo(cx - 5.5f * k, cy + 9f * k); path.close();
                    canvas.drawPath(path, paint);
                }
            }
        } catch (Throwable ignored) { }
    }

    private static Object modifierCompanion;
    /** The modifier entry point never changes, so it is resolved once instead of per bar. */
    private static Object modifier() throws Exception {
        if (modifierCompanion == null) modifierCompanion = PlaybackReflect.field(Class.forName("androidx.compose.ui.Modifier"), "Companion");
        return modifierCompanion;
    }
    private static Object size(Object modifier, float width, float height) throws Exception { return PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "size-VpY3zN4", modifier, width, height); }
    private static Object offset(Object modifier, float x, float y) throws Exception { return PlaybackReflect.stat("androidx.compose.foundation.layout.OffsetKt", "offset-VpY3zN4", modifier, x, y); }
    private static Object pointer(Object modifier, Object key, Object block) throws Exception {
        return PlaybackReflect.stat("androidx.compose.ui.input.pointer.SuspendingPointerInputFilterKt", "pointerInput", modifier, key, block);
    }

    public static void column(Object modifier, Object state, Object padding, boolean reverse, Object arrangement, Object alignment, Object fling,
                              boolean scroll, Object overscroll, Object content, Object composer, int changed, int defaults) throws Exception {
        Bar bar = (Bar)com.music.spotui.desk.Desk.stickyBar(PENDING.get()); PENDING.remove();
        Object overlay = null; Object tap = null; Object back = null; Object button = null;
        if (bar != null && bar.list.get() == state) {
            try {
                prepare(bar);
                int flags = (Integer) PlaybackReflect.value(bar.flags);
                float d = bar.density; float statusDp = bar.status / d; float widthDp = bar.width / d;
                Object empty = modifier();
                Object fill = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", empty, 0f, 1, null);
                overlay = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", fill, statusDp + BAR_DP + BUTTON_DP / 2f + 4f);
                overlay = PlaybackReflect.stat("androidx.compose.ui.draw.DrawModifierKt", "drawBehind", overlay, bar.draw);
                tap = (flags & FULL) != 0 ? pointer(PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", fill, statusDp + BAR_DP), bar, bar.tapBlock) : empty;
                back = (flags & (BACK | FULL)) != 0 ? pointer(size(offset(empty, 0f, statusDp), 64f, BAR_DP), bar, bar.backBlock) : empty;
                button = (flags & FULL) != 0 ? pointer(size(offset(empty, widthDp - BUTTON_END_DP - BUTTON_DP, statusDp + BAR_DP - BUTTON_DP / 2f), BUTTON_DP, BUTTON_DP), bar, bar.playBlock) : empty;
            } catch (Throwable ignored) { overlay = null; }
        }
        if (overlay == null) {
            PlaybackReflect.call(composer, "startReplaceGroup", 0x5b17a0e1);
            PlaybackReflect.stat("androidx.compose.foundation.lazy.LazyDslKt", "LazyColumn", modifier, state, padding, reverse, arrangement, alignment, fling, scroll, overscroll, content, composer, changed, defaults);
            PlaybackReflect.call(composer, "endReplaceGroup");
            return;
        }
        final Object top = overlay, tapModifier = tap, backModifier = back, buttonModifier = button;
        PlaybackReflect.call(composer, "startReplaceGroup", 0x5b17a0e2);
        Object outer = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "fillMaxSize$default", modifier(), 0f, 1, null);
        Object stack = PlaybackReflect.function("Function3", (self, method, args) -> {
            Object child = args[1];
            PlaybackReflect.stat("androidx.compose.foundation.lazy.LazyDslKt", "LazyColumn", modifier, state, padding, reverse, arrangement, alignment, fling, scroll, overscroll, content, child, changed, defaults);
            Object layers = PlaybackReflect.function("Function3", (receiver, fn, values) -> {
                Object inner = values[1];
                PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", tapModifier, inner, 0);
                PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", backModifier, inner, 0);
                PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", buttonModifier, inner, 0);
                return PlaybackReflect.unit();
            });
            PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", top, null, false, layers, child, 0, 6);
            return PlaybackReflect.unit();
        });
        PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", outer, null, false, stack, composer, 0, 6);
        PlaybackReflect.call(composer, "endReplaceGroup");
    }
}
