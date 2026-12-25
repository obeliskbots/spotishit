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

package com.music.spotui.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The pages opened on the TV, one over the other. A covered page is not composed, but what it
 * saves (scroll positions, the typed search, the control with the focus) stays in [saved] until
 * the page is left, so Back returns to the same place.
 */
@Stable
internal class TvPages(first: TvDestination, private val saved: SaveableStateHolder) {
    private val stack = mutableStateListOf(first)

    /** The page on the screen. */
    val current: TvDestination get() = stack.last()

    val canGoBack: Boolean get() = stack.size > 1

    /** Opens [page] over the current one. */
    fun open(page: TvDestination) {
        stack.add(page)
    }

    /** Leaves all pages and starts again with [page]. */
    fun startOver(page: TvDestination) {
        stack.indices.forEach { saved.removeState(key(it)) }
        stack.clear()
        stack.add(page)
    }

    /** Leaves the current page for the one below it. */
    fun back() {
        if (!canGoBack) return
        saved.removeState(key(stack.lastIndex))
        stack.removeAt(stack.lastIndex)
    }

    /** Shows the current page with [content] and gives it back what it saved. */
    @Composable
    fun Show(content: @Composable (TvDestination) -> Unit) {
        val page = current
        saved.SaveableStateProvider(key(stack.lastIndex)) {
            val focus = rememberSaveable(saver = TvPageFocus.Saver) { TvPageFocus() }
            CompositionLocalProvider(LocalTvPageFocus provides focus) { content(page) }
        }
    }

    /**
     * The name a page's state is saved under. The same page can be open twice, so its position is
     * part of it. Class names would not do: R8 merges the small page classes into one.
     */
    private fun key(index: Int): String = "$index:${stack[index]}"
}

/** Which control of a page has the focus, and whether a control is still to get it back. */
@Stable
internal class TvPageFocus(private var returning: Boolean = false) {
    private var last: FocusRequester? = null
    private var givenBack by mutableStateOf(false)

    /** Notes that [control] has the focus now. */
    fun note(control: FocusRequester) {
        last = control
    }

    /** Whether [control] had the focus last. */
    fun isLast(control: FocusRequester): Boolean = last === control

    /** Gives [control], which had the focus when the page was covered, the focus again. */
    fun giveBack(control: FocusRequester) {
        if (returning && runCatching { control.requestFocus() }.getOrDefault(false)) givenBack = true
    }

    /**
     * Runs [focusFirst], which gives the page its first focus. When the listener comes back to the
     * page, it runs only if the control that had the focus does not appear again.
     */
    suspend fun open(focusFirst: () -> Unit) {
        if (returning) {
            withTimeoutOrNull(RETURN_MS) { snapshotFlow { givenBack }.first { it } }
            returning = false
            if (givenBack) return
        }
        runCatching(focusFirst)
    }

    companion object {
        /** How long a page that is shown again may take to compose its former control. */
        private const val RETURN_MS = 700L

        val Saver: Saver<TvPageFocus, Boolean> = Saver(
            save = { it.last != null },
            restore = { TvPageFocus(returning = it) },
        )
    }
}

/**
 * Names for the rows of a lazy list: what [name] gives, after the number of equal ones above it,
 * because lazy lists refuse a repeated key. A row keeps its name, and with it the focus, when
 * others come or go above it.
 */
internal fun <T> List<T>.rowKeys(name: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return map { item ->
        val key = name(item)
        val above = seen[key] ?: 0
        seen[key] = above + 1
        "$above:$key"
    }
}

/** The focus of the page being composed; null in dialogs, which close before a page is covered. */
internal val LocalTvPageFocus = staticCompositionLocalOf<TvPageFocus?> { null }

/** Lets a control take the focus back when the listener returns to the page it was left on. */
@Composable
internal fun rememberFocusReturn(): Modifier {
    val page = LocalTvPageFocus.current ?: return Modifier
    val control = remember { FocusRequester() }
    val hadFocus = rememberSaveable(
        saver = Saver<Boolean, Boolean>(save = { page.isLast(control) }, restore = { it }),
    ) { false }
    if (hadFocus) LaunchedEffect(page) { page.giveBack(control) }
    return remember(page) { Modifier.focusRequester(control).onFocusChanged { if (it.isFocused) page.note(control) } }
}
