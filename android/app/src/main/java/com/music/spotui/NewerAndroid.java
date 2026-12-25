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
package com.music.spotui;

import android.animation.ValueAnimator;
import android.app.RecoverableSecurityException;
import android.content.IntentSender;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.view.Choreographer;
import android.view.WindowManager;
import androidx.annotation.RequiresApi;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * Calls to functions that Android 10, 12 and 13 added, for classes that are used at every start. A
 * version without such a function cannot check a class that calls it when the app is installed and
 * checks it again in each process, which takes 5 to 20 ms for a large class. This class is loaded
 * only where the functions exist.
 */
public final class NewerAndroid {
    private NewerAndroid() { }

    /** The outputs that media is routed to, the first one in use. */
    @RequiresApi(33)
    public static List<AudioDeviceInfo> mediaOutputs(AudioManager manager) {
        return manager.getAudioDevicesForAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
    }

    /** Blurs what lies behind the window of {@code params} over {@code radius} pixels. */
    @RequiresApi(31)
    public static void blurBehind(WindowManager.LayoutParams params, int radius) {
        params.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        params.setBlurBehindRadius(radius);
    }

    /** Blurs what {@code node} draws over {@code radius} pixels; 0 draws it as it is. */
    @RequiresApi(31)
    public static void blur(RenderNode node, float radius) {
        node.setRenderEffect(radius == 0f ? null : RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
    }

    /** The system's question about removing the file that {@code denied} is about, or null when it has none. */
    @RequiresApi(29)
    public static IntentSender deletionRequest(SecurityException denied) {
        return denied instanceof RecoverableSecurityException
                ? ((RecoverableSecurityException) denied).getUserAction().getActionIntent().getIntentSender() : null;
    }

    /** Tells {@code listener} when the animation speed of the phone's settings changes. */
    @RequiresApi(33)
    public static void onAnimatorScale(ValueAnimator.DurationScaleChangeListener listener) {
        ValueAnimator.registerDurationScaleChangeListener(listener);
    }

    /** Tells {@code lead} how long after its beginning the next frame of the display is shown, in nanoseconds. */
    @RequiresApi(33)
    public static void frameLead(LongConsumer lead) {
        Choreographer.getInstance().postVsyncCallback(frame -> lead.accept(
                frame.getPreferredFrameTimeline().getExpectedPresentationTimeNanos() - frame.getFrameTimeNanos()));
    }
}
