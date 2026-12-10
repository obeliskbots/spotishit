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

import android.graphics.HardwareRenderer;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;

final class RendererTrim {
    private RendererTrim() {}

    static String release() {
        long begun = SystemClock.elapsedRealtime();
        String cpu = "cpu-kept-visible";
        if (!SpicyPerformance.analyze()) {
            try { android.graphics.Canvas.class.getDeclaredMethod("freeCaches").invoke(null); cpu = "cpu-released"; }
            catch (Throwable error) { cpu = "cpu-unavailable-" + error.getClass().getSimpleName(); }
        }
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
            return cpu + "-frames" + first + "/" + second + "-" + (SystemClock.elapsedRealtime() - begun) + "ms";
        } catch (Throwable error) {
            return cpu + "-unavailable-" + error.getClass().getSimpleName();
        } finally {
            if (renderer != null) try { renderer.destroy(); } catch (Throwable ignored) {}
            if (node != null) try { node.discardDisplayList(); } catch (Throwable ignored) {}
            if (reader != null) try { reader.close(); } catch (Throwable ignored) {}
        }
    }
}
