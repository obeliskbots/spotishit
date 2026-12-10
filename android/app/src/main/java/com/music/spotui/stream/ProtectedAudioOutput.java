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

import android.content.Context;
import android.media.AudioManager;
import androidx.media3.common.AudioAttributes;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlayer;
import com.music.spotui.desk.DeskVolume;

final class ProtectedAudioOutput {
    static boolean outputConfirmed(boolean z, long j, long j2, int i, int i2) {
        return z && j > j2 + 100 && i > i2;
    }

    private ProtectedAudioOutput() {
    }

    static void configure(ExoPlayer exoPlayer) {
        AudioAttributes audioAttributes = exoPlayer.getAudioAttributes();
        if (audioAttributes == null) {
            audioAttributes = new AudioAttributes.Builder().setUsage(1).setContentType(2).build();
        }
        exoPlayer.setAudioAttributes(audioAttributes, true);
        exoPlayer.setHandleAudioBecomingNoisy(true);
        exoPlayer.setWakeMode(1);
        DeskVolume.exo(exoPlayer, 1.0f);
    }

    static int rendered(ExoPlayer exoPlayer) {
        DecoderCounters audioDecoderCounters = exoPlayer.getAudioDecoderCounters();
        if (audioDecoderCounters == null) {
            return 0;
        }
        audioDecoderCounters.ensureUpdated();
        return audioDecoderCounters.renderedOutputBufferCount;
    }

    static String describe(Context context, ExoPlayer exoPlayer) {
        String str = "state=" + exoPlayer.getPlaybackState() + " isPlaying=" + exoPlayer.isPlaying() + " playWhenReady=" + exoPlayer.getPlayWhenReady() + " suppression=" + exoPlayer.getPlaybackSuppressionReason() + " playerVolume=" + exoPlayer.getVolume() + " positionMs=" + exoPlayer.getCurrentPosition() + " bufferedMs=" + exoPlayer.getTotalBufferedDuration() + " audioSession=" + exoPlayer.getAudioSessionId() + " skipSilence=" + exoPlayer.getSkipSilenceEnabled() + " speed=" + exoPlayer.getPlaybackParameters().speed + " renderedAudioBuffers=" + rendered(exoPlayer) + " audioFormatPresent=" + (exoPlayer.getAudioFormat() != null);
        AudioManager audioManager = (AudioManager) context.getSystemService("audio");
        if (audioManager != null) {
            str = str + " systemMediaVolume=" + audioManager.getStreamVolume(3) + "/" + audioManager.getStreamMaxVolume(3) + " systemMediaMuted=" + audioManager.isStreamMute(3);
        }
        ProtectedPlatformProbe.Snapshot snapshot = ProtectedPlatformProbe.read(exoPlayer);
        return str + " platform=" + (snapshot == null ? "unavailable" : snapshot.toString());
    }
}
