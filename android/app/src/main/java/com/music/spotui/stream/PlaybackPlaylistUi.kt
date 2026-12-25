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

package com.music.spotui.stream

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import com.music.spotui.di.CoverPaletteColors
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Hides the header of a playlist, album or Liked Songs page while its find field is in use, so
 * the songs that match stay above the keyboard.
 */
object PlaybackPlaylistUi {
    /** One page, known by the text of its find field. */
    private class Page(query: MutableState<String>) {
        private val query = WeakReference(query)
        private val focused = mutableStateOf(false)
        val onFocus: (FocusState) -> Unit = { focused.value = it.isFocused }

        /** True while the find field has the focus or a text. */
        val editing: Boolean
            get() {
                val text = query.get() ?: return false
                return focused.value || text.value.isNotEmpty()
            }

        fun finish() {
            query.get()?.value = ""
            focused.value = false
        }
    }

    private val pages = WeakHashMap<MutableState<String>, Page>()
    private val pagesByPalette = WeakHashMap<CoverPaletteColors, WeakReference<Page>>()

    /** The page being composed on this thread. */
    private val current = ThreadLocal<Page>()

    /** Names the page being composed by its find text [query]; its header is found by [palette]. */
    fun enter(query: MutableState<String>, palette: CoverPaletteColors?) {
        synchronized(pages) {
            val page = pages.getOrPut(query) { Page(query) }
            if (palette != null) pagesByPalette[palette] = WeakReference(page)
            current.set(page)
        }
    }

    /** [modifier] of the find field, which reports its focus to the page. */
    fun focusTracked(modifier: Modifier): Modifier {
        val page = current.get() ?: return modifier
        return modifier.onFocusChanged(page.onFocus)
    }

    /** [modifier] of the header that is coloured with [palette], without height while the find field is in use. */
    fun hero(modifier: Modifier, palette: CoverPaletteColors): Modifier {
        val page = synchronized(pages) { pagesByPalette[palette]?.get() }
        return if (page?.editing == true) Modifier.height(0.dp).clipToBounds().then(modifier) else modifier
    }

    /** What the find field's Done button does: it clears the text and closes the keyboard. */
    fun finishEditing(): () -> Unit {
        val page = current.get() ?: return {}
        return {
            if (page.editing) {
                page.finish()
                closeKeyboard()
            }
        }
    }

    private fun closeKeyboard() {
        val activity = PlaybackAccounts.foregroundActivity() ?: return
        activity.currentFocus?.clearFocus()
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        keyboard.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
    }
}
