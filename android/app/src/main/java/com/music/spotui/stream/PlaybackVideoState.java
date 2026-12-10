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

final class PlaybackVideoState {
    boolean frame;
    boolean ready;
    boolean failed;
    boolean attached = true;
    void firstFrame() { frame = true; ready = true; }
    void state(int state) {
        if (state == 3) {
            ready = true;
        } else if (state == 2) {
            // Keep an already-rendered video visible through brief buffering or loop seams so
            // the TextureView holds its current frame instead of flashing the cover behind it.
            if (!frame) {
                ready = false;
            }
        } else {
            ready = false;
            if (state == 1) {
                frame = false;
            }
        }
    }
    void error() { failed = true; frame = false; ready = false; }
    void detach() { attached = false; frame = false; ready = false; }
    boolean visible(boolean offline) { return attached && frame && ready && !failed; }
}
