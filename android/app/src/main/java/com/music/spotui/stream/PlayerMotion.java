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

import androidx.compose.animation.EnterExitTransitionKt;
import androidx.compose.animation.EnterTransition;
import androidx.compose.animation.ExitTransition;
import androidx.compose.animation.core.EasingKt;
import androidx.compose.animation.core.FiniteAnimationSpec;
import androidx.compose.animation.core.TweenSpec;
import kotlin.jvm.functions.Function1;

/** Framework component for player motion. */
public final class PlayerMotion {
    private static final TweenSpec MOTION = new TweenSpec(150, 0, EasingKt.getFastOutSlowInEasing());

    private PlayerMotion() { }

    public static EnterTransition enter(FiniteAnimationSpec ignored, Function1 offset, int mask, Object marker) {
        return EnterTransition.Companion.getNone();
    }

    public static ExitTransition exit(FiniteAnimationSpec ignored, Function1 offset, int mask, Object marker) {
        return EnterExitTransitionKt.fadeOut(MOTION, 0f);
    }

    public static EnterTransition enterMini(FiniteAnimationSpec ignored, Function1 offset, int mask, Object marker) {
        return EnterTransition.Companion.getNone();
    }

    public static ExitTransition exitMini(FiniteAnimationSpec ignored, Function1 offset, int mask, Object marker) {
        return ExitTransition.Companion.getNone();
    }
}
