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

import android.media.AudioDeviceInfo;
import android.media.AudioTrack;
import androidx.media3.exoplayer.ExoPlayer;

final class ProtectedPlatformProbe {
    private ProtectedPlatformProbe() {
    }

    static Snapshot read(ExoPlayer exoPlayer) {
        for (int i = 0; i < Math.min(exoPlayer.getRendererCount(), 6); i++) {
            try {
                if (exoPlayer.getRendererType(i) == 1) {
                    Object objField = PlaybackReflect.field(exoPlayer.getRenderer(i), "audioSink");
                    Object objField2 = PlaybackReflect.field(objField, "audioOutput");
                    if (objField2 == null) {
                        return null;
                    }
                    AudioTrack audioTrack = (AudioTrack) PlaybackReflect.call(objField2, "getAudioTrack", new Object[0]);
                    AudioDeviceInfo routedDevice = audioTrack.getRoutedDevice();
                    return new Snapshot(audioTrack.getPlayState(), ((long) audioTrack.getPlaybackHeadPosition()) & 4294967295L, audioTrack.getSampleRate(), audioTrack.getUnderrunCount(), routedDevice == null ? -1 : routedDevice.getType(), ((Number) PlaybackReflect.field(objField, "volume")).floatValue());
                }
            } catch (Throwable unused) {
            }
        }
        return null;
    }

    static final class Snapshot {
        final float gain;
        final long head;
        final int playState;
        final int rate;
        final int route;
        final int underruns;

        Snapshot(int i, long j, int i2, int i3, int i4, float f) {
            this.playState = i;
            this.head = j;
            this.rate = i2;
            this.underruns = i3;
            this.route = i4;
            this.gain = f;
        }

        long headMs() {
            int i = this.rate;
            if (i > 0) {
                return (this.head * 1000) / ((long) i);
            }
            return 0L;
        }

        public String toString() {
            return "trackPlayState=" + this.playState + " trackHeadFrames=" + this.head + " trackRate=" + this.rate + " trackUnderruns=" + this.underruns + " routeType=" + this.route + " sinkGain=" + this.gain;
        }
    }
}
