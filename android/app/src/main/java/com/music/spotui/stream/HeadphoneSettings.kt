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
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.concurrent.thread

/** The page "Headphones" of the equalizer: a search over the models of [HeadphoneProfiles]. */
internal object HeadphoneSettings {
    /** Models listed at once; more words in the search narrow the list. */
    private const val SHOWN = 40

    /** Models suggested for the connected device. */
    private const val SUGGESTED = 4

    /**
     * Opens the page for the equalizer of the song in [forSong], or for the equalizer of the
     * device in use when it is null.
     */
    @JvmStatic
    fun open(context: Context, host: SoundSettings.Host, forSong: PlayingSong?) {
        // The song as it is now: the page keeps editing it when the next one starts.
        val track = forSong?.track
        val title = forSong?.title
        val artist = forSong?.artist
        host.open(SoundSettings.HEADPHONES, SoundSettings.EQUALIZER) {
            val content = host.content()
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            var models: HeadphoneProfiles? = null
            var show = {}
            val search = SettingsKit.SearchField(context, "Search headphones") { show() }
            val place = LinearLayout.LayoutParams(-1, SettingsKit.dp(context, SettingsKit.SearchField.HEIGHT.toFloat()))
            val inset = SettingsKit.dp(context, SettingsKit.INSET.toFloat())
            place.setMargins(inset, 0, inset, inset)
            content.addView(search, place)
            content.addView(list, LinearLayout.LayoutParams(-1, -2))

            fun change(edit: EqualizerProfile.() -> Unit) {
                val profile = (track?.let { SavedEqualizers.songProfile(context, it) } ?: SavedEqualizers.profile(context)).apply(edit)
                if (track != null) SavedEqualizers.saveSongProfile(context, track, title, artist, profile) else SavedEqualizers.saveProfile(context, profile)
                show()
            }

            show = show@{
                val known = models ?: return@show
                val query = search.query()
                val profile = track?.let { SavedEqualizers.songProfile(context, it) } ?: SavedEqualizers.profile(context)
                val current = profile.phones.takeIf { profile.corrected() }
                fun row(index: Int) = SettingsKit.choice(list, null, Lang.name(known.name(index)), null, known.name(index) == current, true) {
                    change { correct(known.name(index), known.bands(index), known.level(index)) }
                }
                list.removeAllViews()
                if (query.isEmpty()) {
                    SettingsKit.choice(list, null, "None", null, current == null, true) {
                        if (current != null) change { endCorrection(); preset = "Flat"; bands = FloatArray(bands.size) }
                    }
                    if (current != null) SettingsKit.choice(list, null, Lang.name(current), null, true, true) {}
                    val device = SoundFx.route()
                    val suited = if (device.kind == SoundRoute.BLUETOOTH || device.kind == SoundRoute.USB) known.forDevice(device.name, SUGGESTED) else emptyList()
                    if (suited.isNotEmpty()) {
                        SettingsKit.header(list, Lang.name(device.name))
                        suited.forEach(::row)
                    }
                    SettingsKit.group(list)
                }
                val found = known.search(query, SHOWN + 1)
                found.take(SHOWN).forEach(::row)
                if (found.isEmpty()) {
                    val note = SettingsKit.text(context, "", 13f, 0, SettingsKit.MUTED)
                    note.text = Lang.format("Nothing matches \"{}\".", query)
                    note.gravity = Gravity.CENTER
                    note.setPadding(inset, inset, inset, inset)
                    list.addView(note, LinearLayout.LayoutParams(-1, -2))
                } else if (found.size > SHOWN && query.isNotEmpty()) {
                    SettingsKit.footer(list, "Keep typing to narrow the list.")
                }
            }

            thread(name = "headphone-list", isDaemon = true) {
                val loaded = runCatching { HeadphoneProfiles.load(context) }
                    .onFailure { Log.w("Headphones", "The list was not read", it) }.getOrNull() ?: return@thread
                (list as View).post { models = loaded; show() }
            }
        }
    }
}
