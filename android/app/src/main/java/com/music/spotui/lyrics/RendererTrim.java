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

import android.graphics.Canvas;
import android.graphics.HardwareRenderer;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import androidx.annotation.RequiresApi;
import com.music.spotui.threads.Workers;
import com.music.spotui.ui.HiddenUiRelease;
import java.util.concurrent.ExecutorService;

/** Frees the drawing caches of the render thread by drawing two small frames outside of any window. */
final class RendererTrim {
    private static final String LOG_TAG = "SpicyMemory";
    private static final ExecutorService WORK = Workers.single("spotishit-renderer-trim");

    private RendererTrim() {}

    /** Runs one pass off the main thread, because a pass waits until the graphics are done with it. */
    static void start(String logged) {
        WORK.execute(() -> Log.i(LOG_TAG, logged + " " + release()));
    }

    /**
     * Runs one pass off the main thread while a window of the app is visible, and returns the freed
     * pages to the system. {@code done} runs on the same thread afterwards.
     */
    static void startShown(Runnable done) {
        WORK.execute(() -> {
            String result = release();
            NativeMemory.purge();
            done.run();
            Log.i(LOG_TAG, "Idle screen renderer caches released " + result);
        });
    }

    /** Runs one pass on the calling thread and returns a short description of the result. */
    static String release() {
        // A process whose main activity was released has no window; a pass would only create a
        // new GPU context.
        if (!SpicyPerformance.analyze() && HiddenUiRelease.isReleased()) return "skipped-no-window";
        long begun = SystemClock.elapsedRealtime();
        String text = freeTextCaches();
        // A renderer without a window exists since Android 10.
        if (Build.VERSION.SDK_INT < 29) return text;
        try {
            int[] frames = drawFrames();
            return text + "-frames" + frames[0] + "/" + frames[1]
                    + "-" + (SystemClock.elapsedRealtime() - begun) + "ms";
        } catch (Throwable error) {
            return text + "-unavailable-" + error.getClass().getSimpleName();
        }
    }

    /** Frees the caches of shaped text and glyphs, which the main thread fills. */
    private static String freeTextCaches() {
        try {
            Canvas.class.getDeclaredMethod("freeCaches").invoke(null);
            return "cpu-released";
        } catch (Throwable error) {
            return "cpu-unavailable-" + error.getClass().getSimpleName();
        }
    }

    /** Draws two frames of one pixel without a window and returns what the renderer said to each. */
    @RequiresApi(29)
    static int[] drawFrames() {
        ImageReader reader = null;
        HardwareRenderer renderer = null;
        RenderNode node = null;
        try {
            reader = ImageReader.newInstance(1, 1, PixelFormat.RGBA_8888, 2,
                    HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE);
            renderer = new HardwareRenderer();
            node = new RenderNode("SpotishitTrim");
            node.setPosition(0, 0, 1, 1);
            RecordingCanvas canvas = node.beginRecording();
            canvas.drawColor(0xff000000);
            node.endRecording();
            renderer.setContentRoot(node);
            renderer.setSurface(reader.getSurface());
            int first = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            int second = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            Image image = reader.acquireLatestImage();
            if (image != null) image.close();
            return new int[] {first, second};
        } finally {
            if (renderer != null) quietly(renderer::destroy);
            if (node != null) quietly(node::discardDisplayList);
            if (reader != null) quietly(reader::close);
        }
    }

    private static void quietly(Runnable release) {
        try {
            release.run();
        } catch (Throwable ignored) {
        }
    }
}
