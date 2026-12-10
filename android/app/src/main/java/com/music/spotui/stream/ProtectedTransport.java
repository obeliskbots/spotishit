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

import androidx.media3.common.AudioAttributes;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import java.lang.reflect.Method;

final class ProtectedTransport {
    private ProtectedTransport() {
    }

    static void prepare(ExoPlayer exoPlayer, MediaSource mediaSource, long j) {
        exoPlayer.setPlayWhenReady(false);
        exoPlayer.setMediaSource(mediaSource, j);
        exoPlayer.prepare();
    }

    static void renewOutput(ExoPlayer exoPlayer) {
        AudioAttributes audioAttributes = exoPlayer.getAudioAttributes();
        exoPlayer.setAudioAttributes(audioAttributes, false);
        exoPlayer.setAudioSessionId(0);
        exoPlayer.setAudioAttributes(audioAttributes, true);
    }

    static void seekLicensed(ExoPlayer exoPlayer, long j) {
        exoPlayer.seekTo(j);
    }

    static void replace(ExoPlayer exoPlayer, Runnable runnable, Runnable runnable2) {
        try {
            runnable.run();
            runnable2.run();
        } finally {
            exoPlayer.release();
        }
    }

    static Object member(Object obj, String str) throws Exception {
        Method method = obj.getClass().getMethod(str, null);
        method.setAccessible(true);
        return method.invoke(obj, null);
    }

    static void memberInvoke(Object obj, String str, Object obj2) throws Exception {
        Method method = obj.getClass().getMethod(str, Object.class);
        method.setAccessible(true);
        method.invoke(obj, obj2);
    }
}
