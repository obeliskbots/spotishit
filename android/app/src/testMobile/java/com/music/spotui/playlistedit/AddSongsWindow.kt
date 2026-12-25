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

package com.music.spotui.playlistedit

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentDialog
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.music.spotui.additions.EngineList
import com.music.spotui.additions.EngineSearch
import com.music.spotui.additions.EngineShelf
import com.music.spotui.additions.EngineSongs
import com.music.spotui.additions.SongEngine
import com.music.spotui.additions.SongEngines
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.open
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** The Add to this playlist page with extensions of its own, for the tests of the page. */
internal class AddSongsWindow(private val context: Context) {
    val playlist = PlaylistEdit.Target("own", "Winter", "", "", listOf("4uLU6hMCjMI75M1A2tKUQC"))

    /** What the extensions were asked for, as "name:text" and "name/list". */
    val asked = ArrayList<String>()

    private val titles = listOf(
        "Harbour Lights", "Paper Boats", "Night Train", "Early Snow", "Glass Garden", "Slow Tide", "Red Kites",
        "Lanterns", "Out of Season", "Northern Line", "Salt", "Maps", "Willow",
    )

    /** Songs with the cover that [cover] gives for their number. */
    var cover: (Int) -> String = { "" }

    private fun songs(id: (Int) -> String, address: (Int) -> String = { "" }) = titles.mapIndexed { n, title ->
        AddCandidate(id(n), title, listOf("Ada Winter", "Low Harbour", "Mira")[n % 3], cover(n), 180_000, n % 4 == 1, "", address(n))
    }

    private fun served(list: String) = { n: Int -> "server:$SERVER/$list$n" }

    private fun engines() = EngineSearch(null) {
        val upload = { n: Int -> EngineSongs.youTubeAddress("video$n") }
        listOf(
            SongEngines.spotify,
            SongEngine(ProviderDefaults.YOUTUBE_ID, "YouTube Music") { text -> found("youtube:$text") { songs(upload, upload) } },
            SongEngine(SERVER, "WebDAV", { list -> found("server/$list") { shelf(list) } }) { text -> found("server:$text") { songs(served("found"), served("found")).take(2) } },
            SongEngine("com.music.spotui.plugin.jiosaavn", "JioSaavn") { emptyList() },
        )
    }

    private fun <T> found(question: String, answer: () -> T): T {
        synchronized(asked) { asked += question }
        return answer()
    }

    private fun shelf(list: String) =
        if (list.isEmpty()) EngineShelf(LISTS.mapIndexed { n, name -> EngineList(name, name, "${12 + n} songs", cover(20 + n)) })
        else EngineShelf(songs = songs(served(list), served(list)))

    /** Opens the page for [target] in [window] and gives it to [use]. */
    fun <T> open(window: PhoneWindow = PhoneWindow(411, 830), target: PlaylistEdit.Target = playlist, use: ShownPage.() -> T): T {
        PlaylistEdit.keepSuggestions(target, songs({ "%022d".format(it) }))
        PlaylistEdit.openAdd(target)
        // From the manifest of the app, which unit tests run without.
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!.apply {
            flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            metaData = Bundle().apply { putInt("com.google.android.gms.version", GoogleApiAvailabilityLight.GOOGLE_PLAY_SERVICES_VERSION_CODE) }
        }
        val engines = engines()
        return window.open({ PlaylistEdit.adding?.let { AddSongsPage(it, engines) } }) {
            ShownPage(view).run {
                assertTrue("the engines are known", until { engines.ready })
                settle()
                use()
            }
        }.also { PlaylistEdit.closeAdd() }
    }

    val dialog get() = ShadowDialog.getLatestDialog() as ComponentDialog
    val view: View get() = dialog.window!!.decorView

    fun back(page: ShownPage) {
        dialog.onBackPressedDispatcher.onBackPressed()
        page.settle()
    }

    companion object {
        const val SERVER = "com.music.spotui.plugin.webdav"
        val LISTS = listOf("Morning", "Long drives", "Favourites")
    }
}
