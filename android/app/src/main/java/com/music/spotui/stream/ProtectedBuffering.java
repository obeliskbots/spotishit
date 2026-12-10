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

import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;

public final class ProtectedBuffering {
    private ProtectedBuffering() {
    }

    public static void configure(Object obj) {
        if (ProtectedCodec.scoped()) {
            ((ExoPlayer.Builder) obj).setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMsForStreaming(30000, 60000, 250, 2500).setBufferDurationsMsForLocalPlayback(1000, 5000, 250, 500).setTargetBufferBytes(4194304).setBackBuffer(15000, true).build());
        }
    }
}
