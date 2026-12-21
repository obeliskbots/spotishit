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

package com.music.spotui.dj;

import android.content.Context;

/**
 * Makes ONNX Runtime usable for on-device models other than the DJ voice, such as karaoke's vocal
 * separation. Builds without a bundled runtime download it once as its own small pack, which the
 * DJ voice shares.
 */
public final class OnnxRuntimeLoader {

    /** Reports download progress in bytes. */
    public interface Progress {
        void update(long done, long total);
    }

    private OnnxRuntimeLoader() {
    }

    /** Whether this build carries ONNX Runtime's Java classes at all. */
    public static boolean supported() {
        return DjVoicePack.runtimeClassesPresent() && DjVoicePack.abi() != null;
    }

    /** Whether the runtime can be loaded without a download. */
    public static boolean ready(Context context) {
        return DjVoicePack.runtimeAvailable(context);
    }

    /** Downloads the runtime when needed and loads it. Worker thread only. */
    public static void ensure(Context context, Progress progress) throws Exception {
        if (!DjVoicePack.runtimeAvailable(context)) {
            DjVoicePack.downloadRuntime(context, (done, total) -> {
                if (progress != null) progress.update(done, total);
            });
        }
        DjVoicePack.loadRuntime(context);
    }
}
