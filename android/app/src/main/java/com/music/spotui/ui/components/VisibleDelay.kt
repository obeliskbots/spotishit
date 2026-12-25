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
package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.music.spotui.lyrics.MiniPlayerDelay
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge

/**
 * Waits [millis] like [delay], then, if the app is not visible on an interactive screen, keeps
 * waiting until it is.
 *
 * Compose effects keep running while the activity is stopped (for example with the screen off
 * during playback). UI polling loops use this instead of [delay] so they stop waking the CPU
 * while nobody can see the values they refresh, and resume as soon as the app is shown again.
 */
suspend fun visibleDelay(millis: Long) {
    delay(millis)
    suspendCoroutineUninterceptedOrReturn<Any?> { continuation -> MiniPlayerDelay.awaitShown(continuation) }
}

/**
 * Waits like [visibleDelay], but until the step of the shared clock closest to [millis] from now: what
 * changes then is drawn in the same display frame as the other moving parts of the page.
 */
suspend fun visibleStep(millis: Long) {
    awaitStepAfter(millis)
    awaitVisible()
}

/**
 * Returns at once when the app is visible on an interactive screen, and otherwise suspends until
 * it is. Animation loops call it instead of polling with [delay] while the app is hidden, so a
 * hidden app is not woken several times a second to check whether it is visible again.
 */
suspend fun awaitVisible() {
    suspendCoroutineUninterceptedOrReturn<Any?> { continuation -> MiniPlayerDelay.awaitShown(continuation) }
}

/** Waits like [awaitVisible], but no longer than until [other] is true. */
suspend fun awaitVisibleOr(other: Flow<Boolean>) {
    merge(flow { awaitVisible(); emit(true) }, other).first { it }
}

/**
 * Whether continuous UI animations should run right now.
 *
 * Returns false while the host lifecycle is stopped (app backgrounded or screen off), when the
 * screen is non-interactive, or (when [respectReducedMotion] is true) when reduced motion or
 * battery saving disables decorative motion. Gating infinite transitions on this flag stops
 * choreographer callbacks whenever the user cannot see the screen.
 */
@Composable
fun rememberAnimationsActive(respectReducedMotion: Boolean = true): Boolean {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED)) return false
    val screenOn by MiniPlayerDelay.screenOn().collectAsState()
    if (!screenOn) return false
    if (!respectReducedMotion) return true
    val context = LocalContext.current
    return remember(context) { !com.music.spotui.vibes.Vibes.reducedMotion(context) }
}
