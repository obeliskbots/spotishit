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
import android.content.Context;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.DisplayMetrics;
import androidx.compose.foundation.gestures.DragGestureDetectorKt;
import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.input.pointer.PointerInputEventHandler;
import androidx.compose.ui.input.pointer.PointerInputScope;
import androidx.compose.ui.input.pointer.SuspendingPointerInputFilterKt;
import com.music.spotui.ui.components.SongSwipeRowKt;
import java.util.Arrays;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

/** Framework component for playback swipe. */
public final class PlaybackSwipe {
    private PlaybackSwipe() { }
    public static boolean dispatching() { return false; }
    static final class Drag {
        final float threshold;
        final float limit;
        float total;
        boolean armed;
        boolean pulse;
        boolean ended;
        Drag(float density, float width) { threshold = Math.max(84f * density, Math.min(112f * density, width * 0.30f)); limit = threshold + 20f * density; }
        void start() { total = 0; armed = false; pulse = false; ended = false; }
        boolean move(float amount) { total += amount; armed = total >= threshold; if (armed && !pulse) { pulse = true; return true; } return false; }
        float offset() { return Math.max(0, Math.min(total, limit)); }
        boolean end(boolean cancelled) { if (ended) { return false; } ended = true; boolean accepted = !cancelled && armed; armed = false; return accepted; }
    }
    private static final class Row {
        Object action;
        Object offset;
        Object block;
        Object layer;
        Object reveal;
        Object start, end, cancel, move;
        ValueAnimator animation;
        final Drag drag;
        Row(Object action) throws Exception {
            this.action = action;
            Context context = PlaybackAccounts.context();
            DisplayMetrics metrics = context == null ? android.content.res.Resources.getSystem().getDisplayMetrics() : context.getResources().getDisplayMetrics();
            float density = metrics.density;
            float width = metrics.widthPixels;
            drag = new Drag(density, width);
            offset = PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "mutableStateOf", 0f,
                    PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "structuralEqualityPolicy"));
            layer = PlaybackReflect.function("Function1", (self, method, args) -> { PlaybackReflect.call(args[0], "setTranslationX", ((Number) PlaybackReflect.value(offset)).floatValue()); return PlaybackReflect.unit(); });
            reveal = PlaybackReflect.function("Function1", (self, method, args) -> { revealed(args[0], ((Number) PlaybackReflect.value(offset)).floatValue()); return PlaybackReflect.unit(); });
            start = PlaybackReflect.function("Function1", (self, method, args) -> { if (animation != null) { animation.cancel(); } drag.start(); set(0); return PlaybackReflect.unit(); });
            end = PlaybackReflect.function("Function0", (self, method, args) -> { finish(false); return PlaybackReflect.unit(); });
            cancel = PlaybackReflect.function("Function0", (self, method, args) -> { finish(true); return PlaybackReflect.unit(); });
            move = PlaybackReflect.function("Function2", (self, method, args) -> { if (drag.move(((Number) args[1]).floatValue())) { feedback(); } set(drag.offset()); return PlaybackReflect.unit(); });
            block = new PointerInputEventHandler() {
                @Override public Object invoke(PointerInputScope scope, Continuation<? super Unit> continuation) {
                    return DragGestureDetectorKt.detectHorizontalDragGestures(scope, (Function1) start, (Function0) end, (Function0) cancel, (Function2) move, continuation);
                }
            };
        }
        void set(float value) throws Exception { PlaybackReflect.call(offset, "setValue", value); }
        void finish(boolean cancelled) throws Exception {
            if (drag.end(cancelled)) { PlaybackReflect.call(action, "invoke"); report("accepted: physical right; icon on left"); }
            float from = ((Number) PlaybackReflect.value(offset)).floatValue();
            animation = ValueAnimator.ofFloat(from, 0f); animation.setDuration(160);
            animation.addUpdateListener(value -> { try { set((Float) value.getAnimatedValue()); } catch (Throwable ignored) { } }); animation.start();
        }
    }
    private static java.lang.reflect.Method canvasClip;
    private static java.lang.reflect.Method canvasSave;
    private static java.lang.reflect.Method canvasRestore;
    private static java.lang.reflect.Method drawContent;
    static boolean visible(float offset) { return offset > 0.5f; }
    static void revealed(Object scope, float offset) throws Exception {
        if (!visible(offset)) { return; }
        if (canvasClip == null) {
            Class<?> canvas = Class.forName("androidx.compose.ui.graphics.Canvas");
            canvasClip = canvas.getMethod("clipRect-N_I0leg", float.class, float.class, float.class, float.class, int.class);
            canvasSave = canvas.getMethod("save"); canvasRestore = canvas.getMethod("restore");
            drawContent = Class.forName("androidx.compose.ui.graphics.drawscope.ContentDrawScope").getMethod("drawContent");
        }
        Object context = PlaybackReflect.call(scope, "getDrawContext");
        Object canvas = PlaybackReflect.call(context, "getCanvas");
        float height = PlaybackPlaylistBar.size(scope)[1];
        canvasSave.invoke(canvas);
        try { canvasClip.invoke(canvas, 0f, 0f, offset, height, 1); drawContent.invoke(scope); }
        finally { canvasRestore.invoke(canvas); }
    }
    private static Object modifier() throws Exception { return PlaybackReflect.field(Class.forName("androidx.compose.ui.Modifier"), "Companion"); }
    public static Object cueAlignment(Object ignored) throws Exception { return PlaybackReflect.call(PlaybackReflect.owner("androidx.compose.ui.AbsoluteAlignment"), "getCenterLeft"); }
    public static long cueInk() { return ((long) 0xff092b18) << 32; }
    public static Object cueBrush() throws Exception {
        Object companion = PlaybackReflect.field(Class.forName("androidx.compose.ui.graphics.Brush"), "Companion");
        Object color = PlaybackReflect.stat("androidx.compose.ui.graphics.Color", "box-impl", ((long) 0xff1ed760) << 32);
        return PlaybackReflect.stat("androidx.compose.ui.graphics.Brush$Companion", "horizontalGradient-8A-3gB4$default", companion, Arrays.asList(color, color), 0f, 0f, 0, 14, null);
    }
    public static void row(Object queueAction, Object content, Object composer, int flags) throws Exception {
        PlaybackReflect.call(composer, "startReplaceGroup", 0x571e7391);
        Object remembered = PlaybackReflect.call(composer, "rememberedValue"); Row row;
        if (remembered instanceof Row) { row = (Row) remembered; row.action = queueAction; }
        else { row = new Row(queueAction); PlaybackReflect.call(composer, "updateRememberedValue", row); }
        Object base = PlaybackReflect.stat("androidx.compose.ui.draw.ClipKt", "clipToBounds", modifier());
        base = SuspendingPointerInputFilterKt.pointerInput((Modifier) base, row, (PointerInputEventHandler) row.block);
        final Row state = row;
        Object boxContent = PlaybackReflect.function("Function3", (self, method, args) -> {
            Object scope = args[0]; Object childComposer = args[1];
            Object backgroundModifier = PlaybackReflect.stat("androidx.compose.ui.draw.DrawModifierKt", "drawWithContent", PlaybackReflect.call(scope, "matchParentSize", modifier()), state.reveal);
            Object background = PlaybackReflect.function("Function3", (receiver, fn, values) -> { SongSwipeRowKt.SwipeActionBackground(false, (Composer) values[1], 0); return PlaybackReflect.unit(); });
            PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", backgroundModifier, null, false, background, childComposer, 0, 6);
            Object translated = PlaybackReflect.stat("androidx.compose.ui.graphics.GraphicsLayerModifierKt", "graphicsLayer", modifier(), state.layer);
            PlaybackReflect.stat("androidx.compose.foundation.layout.RowKt", "Row", translated, null, null, content, childComposer, 0, 6);
            return PlaybackReflect.unit();
        });
        PlaybackReflect.stat("androidx.compose.foundation.layout.BoxKt", "Box", base, null, false, boxContent, composer, 0, 6);
        PlaybackReflect.call(composer, "endReplaceGroup");
    }
    private static void report(String value) {
        try { Context context = PlaybackAccounts.context(); if (context != null) { context.getSharedPreferences("spotify_protected", 0).edit().putString("last_queue_swipe", value).apply(); ProtectedDiagnostics.record(context, "Queue swipe " + value); } } catch (Throwable ignored) { }
    }
    public static boolean feedback() {
        try { Context context = PlaybackAccounts.context(); if (context == null) { return false; } Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE); if (vibrator != null && vibrator.hasVibrator()) { vibrator.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE)); return true; } }
        catch (Throwable ignored) { }
        return false;
    }
}
