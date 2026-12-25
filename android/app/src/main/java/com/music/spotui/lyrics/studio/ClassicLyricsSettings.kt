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
package com.music.spotui.lyrics.studio

import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.music.spotui.lyrics.LyricsImport
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.ui.components.visibleDelay
import java.util.function.LongSupplier
import org.json.JSONObject

/**
 * The lyrics settings of the Classic lyrics view, which is drawn without Compose. It shows the
 * sheet that Studio uses ([LyricsSheet]) in a Compose view that exists only while the sheet is
 * open.
 *
 * [position] gives the playback position in milliseconds without the offset for all songs, and
 * [onClosed] runs when the sheet has gone.
 */
internal class ClassicLyricsSettings(
    private val lyrics: ViewGroup,
    private val bridge: SpicyLyrics.Bridge,
    private val position: LongSupplier,
    private val onClosed: Runnable,
) {
    private val state = StudioUiState()
    private var sheet: ComposeView? = null
    private var data: JSONObject? = null

    val isOpen: Boolean get() = sheet != null

    /** Takes over the settings the host sends to the lyrics view. */
    fun configure(json: JSONObject) {
        val romanized = state.config.romanized
        state.config = studioConfigFrom(json)
        if (isOpen && romanized != state.config.romanized) readLines()
    }

    /** The song and its lyrics, for the timing page and the source shown next to Sources. */
    fun setLyrics(title: String, artist: String, trackId: String, data: JSONObject?, loading: Boolean) {
        state.title = title
        state.artist = artist
        state.trackId = trackId
        state.loading = loading && data == null
        state.timing = studioTimingFrom(data)
        this.data = data
        if (isOpen) readLines()
    }

    fun setCatalogNote(note: String) {
        state.catalogNote = note
    }

    fun open() {
        if (isOpen) return
        readLines()
        val view = ComposeView(lyrics.context)
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent {
            val clock = remember { LyricsClock(position.asLong) }
            LaunchedEffect(clock) {
                while (true) {
                    clock.moveTo(position.asLong)
                    visibleDelay(CLOCK_STEP_MS)
                }
            }
            CompositionLocalProvider(LocalStudioFont provides rememberLyricsFont()) {
                LyricsSheet(state, clock, BridgeActions(bridge, state), onDismiss = ::close)
            }
        }
        sheet = view
        lyrics.addView(view, ViewGroup.LayoutParams(0, 0))
    }

    /** Closes the sheet, also when the lyrics leave the screen while it is open. */
    fun close() {
        val view = sheet ?: return
        sheet = null
        lyrics.removeView(view)
        state.lines = emptyList()
        onClosed.run()
    }

    /** Reads the lines only while the sheet is open; nothing else of this class needs them. */
    private fun readLines() {
        state.lines = parseStudioLines(data, state.config.romanized)
    }

    private companion object {
        /** How often the timing page follows the song, which its "Now" button is measured with. */
        const val CLOCK_STEP_MS = 33L
    }
}

/** Passes what the lyrics settings and the Studio lyrics ask for on to the lyrics host. */
internal class BridgeActions(private val bridge: SpicyLyrics.Bridge, private val state: StudioUiState) : StudioActions {
    override fun seek(ms: Long) = bridge.action("seek", (ms + state.config.offsetMs).coerceAtLeast(0L).toDouble())
    override fun action(name: String) = bridge.action(name, 0.0)
    override fun setTiming(track: String, ms: Int) = bridge.setTiming(track, ms)
    override fun saveSetting(key: String, value: Any) = bridge.saveSetting(key, value)
    override fun importTtml() = LyricsImport.pick(bridge)
    override fun removeTtml() = LyricsImport.remove(bridge)
    override fun ttmlStatus(): String = LyricsImport.status(bridge)
    override fun setCatalogKey(key: String) = bridge.setCatalogKey(key)
    override fun openCatalogDashboard() = bridge.openCatalogDashboard()
    override fun note(message: String) {
        state.note = message
        state.noteSerial++
    }
    override fun applyLook(index: Int) = bridge.applyLyricsLook(index)
    override fun resetLook() = bridge.resetLyricsLook()
}
