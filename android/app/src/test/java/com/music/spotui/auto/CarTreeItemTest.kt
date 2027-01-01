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

package com.music.spotui.auto

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.music.spotui.MyApplication
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.modes.AppModes
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A media browser that asks for one item of the car's tree gets folders and action rows as well as songs. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarTreeItemTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** The names of the tree's pictures, which the resources of a unit test do not hold. */
    private val pictures = object : ContextWrapper(context) {
        private val named = object : Resources(super.getResources().assets, super.getResources().displayMetrics, super.getResources().configuration) {
            override fun getResourcePackageName(resid: Int) = context.packageName
            override fun getResourceTypeName(resid: Int) = "drawable"
            override fun getResourceEntryName(resid: Int) = "picture$resid"
        }

        override fun getResources(): Resources = named
    }
    private val tree by lazy { CarTree(pictures, AppRepository(Api(context))) }

    @Suppress("UNCHECKED_CAST")
    private val followed = Podcasts::class.java.declaredFields
        .first { MutableStateFlow::class.java.isAssignableFrom(it.type) && it.name.contains("ollowed") }
        .apply { isAccessible = true }.get(Podcasts) as MutableStateFlow<List<ShowInfo>?>

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        followed.value = emptyList()
    }

    @After
    fun tearDown() {
        followed.value = null
    }

    /** Now Playing named the album of each song, and once Autoplay went on only the queue opened. */
    @Test
    fun theListsOfTheCarLeadToTheirPages() {
        val songs = listOf(SongsModel(1, "Song", "Night / Day", "Band", "", "", spotifyTrackId = "t1"))
        assertEquals(
            PhoneList("Night / Day", albumRoute("Night / Day", "Band", id = AlbumPageCache.ofSong("t1"))),
            carPage(context, CarIds.album("Night / Day", "Band"), songs),
        )
        assertEquals(PhoneList("Band", artistRoute("Band", "b1")), carPage(context, CarIds.topTracks("b1", "Band"), songs))
        assertEquals(PhoneList("Downloaded", Routes.Downloads.route), carPage(context, CarIds.DOWNLOADS, songs))
        for (list in listOf(CarIds.LIKED, CarIds.playlist("p1"), CarIds.show("s1"), CarIds.search("night"))) assertNull(carPage(context, list, songs))
    }

    private fun titleOf(id: String): String? = runBlocking { tree.item(id) }?.let {
        assertEquals(id, it.mediaId)
        it.mediaMetadata.title.toString()
    }

    @Test
    fun everyFixedFolderIsFoundByItsId() {
        for (id in listOf(
            CarIds.ROOT, CarIds.HOME, CarIds.LIBRARY, CarIds.PODCASTS, CarIds.DOWNLOADS, CarIds.LIKED,
            CarIds.PLAYLISTS, CarIds.ALBUMS, CarIds.ARTISTS, CarIds.NEW_EPISODES, CarIds.RECENT,
        )) {
            val item = runBlocking { tree.item(id) }
            assertEquals(id, item?.mediaId)
            assertEquals(id, true, item?.mediaMetadata?.isBrowsable)
        }
    }

    @Test
    fun listsAndActionsAreNamedByTheirId() {
        assertEquals("An Album", titleOf(CarIds.album("An Album", "Somebody")))
        assertEquals("Somebody", titleOf(CarIds.artist("id", "Somebody")))
        assertEquals("Playlist", titleOf(CarIds.playlist("37i9dQZF1DXcBWIGoYBM5M")))
        assertEquals("Podcast", titleOf(CarIds.show("show")))
        assertEquals("Shuffle", titleOf(CarIds.shuffle(CarIds.LIKED)))
        assertEquals("Somebody Radio", titleOf(CarIds.radio(CarIds.Seed.ARTIST, "id", "Somebody")))
    }

    @Test
    fun anUnknownIdHasNoItem() {
        assertNull(titleOf("something else"))
        assertNull(titleOf(""))
        assertNull(titleOf(CarIds.album("", "")))
    }

    /** The player of the car's own screen has the Shuffle button, and an empty Downloads tab shows nothing. */
    @Test
    fun theCarsOwnScreenStartsListsWithTheirFirstSong() {
        val songs = List(2) { SongsModel(it, "Song $it", "Album", "Band", "", "", spotifyTrackId = "t$it") }
        assertEquals(listOf("Shuffle"), tree.lead(CarIds.LIKED, songs).map { it.mediaMetadata.title.toString() })
        val own = CarTree(pictures, AppRepository(Api(context)), inCar = true)
        assertEquals(0, own.lead(CarIds.LIKED, songs).size)

        fun tabs(of: CarTree) = runBlocking { of.nodes(CarIds.ROOT, { null }, { null }) }.map { it.mediaId }
        assertEquals(listOf(CarIds.HOME, CarIds.LIBRARY, CarIds.PODCASTS, CarIds.DOWNLOADS), tabs(tree))
        assertEquals(listOf(CarIds.HOME, CarIds.LIBRARY, CarIds.PODCASTS), tabs(own))
    }

    /** Somebody who chose only their own files finds these in the library, and no podcasts. */
    @Test
    fun theCarsOwnScreenHasTheLocalFiles() {
        val own = CarTree(pictures, AppRepository(Api(context)), inCar = true)
        fun ids(of: CarTree, folder: String) = runBlocking { of.nodes(folder, { null }, { null }) }.map { it.mediaId }
        assertFalse(CarIds.LOCAL in ids(own, CarIds.LIBRARY))
        AppModes.setModes(context, spotify = false, local = true, chosen = true)
        try {
            assertTrue(CarIds.LOCAL in ids(own, CarIds.LIBRARY))
            assertFalse(CarIds.LOCAL in ids(tree, CarIds.LIBRARY))
            assertEquals(listOf(CarIds.HOME, CarIds.LIBRARY), ids(own, CarIds.ROOT))
            assertEquals(emptyList<SongsModel>(), runBlocking { own.tracks(CarIds.LOCAL) })
        } finally {
            AppModes.setModes(context, spotify = true, local = false, chosen = false)
        }
    }
}
