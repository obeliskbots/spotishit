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

import android.os.Handler;
import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import java.util.ArrayList;

/** Registers the optional software audio decoder with the renderer chain. */
public final class PlaybackFfmpeg {
    private PlaybackFfmpeg() { }

    public static void add(ArrayList<Renderer> renderers, Handler handler, AudioRendererEventListener listener, AudioSink sink) {
        if (ProtectedCodec.scoped() || sink == null) return;
        try {
            // FfmpegLibrary.isAvailable() is not called here: it loads the FFmpeg libraries for
            // every player. The renderer answers formats that a platform decoder handles without
            // loading them, and reports every format as unsupported if the libraries are missing.
            // It is placed before the platform MediaCodec audio renderer so that it can take the
            // lossless formats it decodes in this process (see FfmpegAudioRenderer); it declines
            // every other format a platform decoder handles, so hardware decoding and audio
            // offload stay with the platform renderer, and FFmpeg remains the fallback for codecs
            // MediaCodec does not support.
            int insertAt = -1;
            for (int i = 0; i < renderers.size(); i++) {
                if (renderers.get(i).getTrackType() == C.TRACK_TYPE_AUDIO) {
                    insertAt = i;
                    break;
                }
            }
            if (insertAt >= 0) {
                renderers.add(insertAt, new FfmpegAudioRenderer(handler, listener, sink));
            }
        } catch (Throwable error) {
            Log.w("SpotishitAudio", "FFmpeg renderer unavailable; retaining platform decoder", error);
        }
    }
}
