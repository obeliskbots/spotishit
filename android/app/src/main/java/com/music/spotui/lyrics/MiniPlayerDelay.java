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

import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.DelayKt;
import kotlinx.coroutines.flow.FlowKt;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlow;
import kotlinx.coroutines.flow.StateFlowKt;

/** Framework component for mini player delay and foreground visibility signals. */
public final class MiniPlayerDelay {
    private static final MutableStateFlow<Boolean> SHOWN = StateFlowKt.MutableStateFlow(Boolean.FALSE);
    private static final MutableStateFlow<Boolean> SCREEN_ON = StateFlowKt.MutableStateFlow(Boolean.TRUE);
    private static final Function2<Boolean, Continuation<? super Boolean>, Object> VISIBLE = (value, next) -> value;

    private MiniPlayerDelay() {}

    public static synchronized void changed() {
        SHOWN.setValue(SpicyPerformance.analyze());
        SCREEN_ON.setValue(SpicyPerformance.screenInteractive());
    }

    /** Emits whether the device screen is currently interactive. */
    public static StateFlow<Boolean> screenOn() {
        return SCREEN_ON;
    }

    /** Suspends until the app is visible on an interactive screen, or returns at once when it already is. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static synchronized Object awaitShown(Continuation next) {
        boolean shown = SpicyPerformance.analyze();
        SHOWN.setValue(shown);
        return shown ? kotlin.Unit.INSTANCE : FlowKt.first(SHOWN, VISIBLE, next);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static synchronized Object delay(long millis, Continuation next) {
        boolean shown = SpicyPerformance.analyze();
        SHOWN.setValue(shown);
        return shown ? DelayKt.delay(millis, next) : FlowKt.first(SHOWN, VISIBLE, next);
    }
}
