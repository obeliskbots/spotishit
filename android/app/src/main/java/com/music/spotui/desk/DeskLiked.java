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

package com.music.spotui.desk;

import java.util.List;

/** Framework component for desk liked. */
public final class DeskLiked {
    private DeskLiked() {
    }

    public static String count(List<?> songs, final Object vm, Object composer) {
        DeskKit.call(composer, "startReplaceGroup", Integer.valueOf(0x5d35a005));
        Object flow = DeskKit.call(vm, "getSongs");
        Object collected = DeskKit.statik("androidx.compose.runtime.SnapshotStateKt", "collectAsState", flow, null, composer, Integer.valueOf(0), Integer.valueOf(1));
        Object response = DeskKit.value(collected);
        DeskKit.call(composer, "endReplaceGroup");
        return label(songs.size(), response == null ? "Loading" : response.getClass().getSimpleName());
    }

    static String label(int count, String type) {
        if (count == 0 && type.equals("Loading")) {
            return "Loading your liked songs\u2026";
        }
        if (count == 0 && type.equals("Error")) {
            return "Couldn't load liked songs \u00b7 Click to retry";
        }
        return count + (count == 1 ? " song" : " songs");
    }

    public static Object retry(Object modifier, final Object vm) {
        if(Desk.isActive())return modifier;
        return DeskKit.statik("androidx.compose.foundation.ClickableKt", "clickable-XHw0xAI$default", modifier, Boolean.TRUE, "Refresh liked songs", null, DeskHost.action(new Runnable() {
            public void run() {
                DeskKit.call(vm, "refresh");
            }
        }), Integer.valueOf(4), null);
    }
}
