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


package com.music.spotui.data.api

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyHomeFeed
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.ui.screens.HomeFacets
import com.music.spotui.ui.widget.WidgetFeed
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * What Home shows: its sections, new releases and the account's top artists. With `force`, a
 * result shared from the last few seconds is not reused.
 */
internal class HomePages(private val context: Context) {
    /** New releases. */
    fun albums(force: Boolean): Flow<Response<List<AlbumsModel>>> = flow {
        val account = AccountRequest(context)
        val cached = account.read({ HomeCache.albums ?: account.catalog.albums(account.key) }) {
            if (HomeCache.albums == null) HomeCache.albums = it
        }
        emitHeld(cached)
        if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
        // Each album page reads this list for its cover and artist line; a list refreshed in
        // the last few minutes for the same account is not requested again.
        if (!force && cached != null && wereAlbumsJustRead(account.key)) return@flow
        if (!hasAccountToken(context)) {
            if (cached == null) emit(Response.Error(NO_ACCOUNT))
            return@flow
        }
        HomeCache.shared.albums.load(account.key, force) { Spotify.newReleases(limit = 20) }.fold(
            onSuccess = { answer ->
                val list = answer.albums?.items.orEmpty().map { it.toAlbumModel() }
                // There is always a new release, so an empty answer leaves the stored ones.
                if (list.isEmpty() && !cached.isNullOrEmpty()) return@fold
                if (!account.publish { HomeCache.albums = list }) return@fold
                albumsRefreshed = account.key to System.currentTimeMillis()
                account.catalog.saveAlbums(account.key, list)
                emit(Response.Success(list))
            },
            onFailure = {
                Log.e("Api", "getAlbums failed", it)
                if (cached == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    private fun wereAlbumsJustRead(accountKey: String): Boolean {
        val (key, at) = albumsRefreshed ?: return false
        return key == accountKey && System.currentTimeMillis() - at in 0..ALBUMS_REUSE_MS
    }

    /** The account's top artists. */
    fun artists(force: Boolean): Flow<Response<List<ArtistsModel>>> = flow {
        val account = AccountRequest(context)
        val cached = account.read({ HomeCache.artists ?: account.catalog.artists(account.key) }) {
            if (HomeCache.artists == null) HomeCache.artists = it
        }
        emitHeld(cached)
        if (!SpotifyTokenProvider.ensureToken(context)) {
            if (cached == null) emit(Response.Error(NO_ACCOUNT))
            return@flow
        }
        HomeCache.shared.artists.load(account.key, force) { Spotify.userTopContent("MID_TERM", artistLimit = 20, trackLimit = 0) }.fold(
            onSuccess = { top ->
                val list = top.artists.map { it.toArtistModel() }
                // Whoever had top artists still has some, so an empty answer leaves the stored ones.
                if (list.isEmpty() && !cached.isNullOrEmpty()) return@fold
                if (!account.publish { HomeCache.artists = list }) return@fold
                account.catalog.saveArtists(account.key, list)
                emit(Response.Success(list))
            },
            onFailure = {
                Log.e("Api", "getArtists failed", it)
                if (cached == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** The sections of Home and its chips. */
    fun feed(force: Boolean): Flow<Response<HomeFeedModel>> = flow {
        val account = AccountRequest(context)
        val cached = account.read({ HomeCache.home ?: account.catalog.home(account.key) }) {
            if (HomeCache.home == null) HomeCache.home = it
        }
        if (cached != null) WidgetFeed.homeLoaded(context, cached, account.key, account.generation)
        emitHeld(cached)
        if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
        if (!hasAccountToken(context)) {
            if (cached == null) emit(Response.Error(NO_ACCOUNT))
            return@flow
        }
        HomeCache.shared.home.load(account.key, force) { catalogRequest(context) { Spotify.home(sectionItemsLimit = 20) } }.fold(
            onSuccess = { feed ->
                if (!account.isCurrent()) return@fold
                val model = feed.toModel()
                // Home always has sections. An answer without any is not kept.
                if (model.sections.isEmpty()) {
                    Log.w("Api", "getHomeFeed: no sections in the answer")
                    if (cached == null) emit(Response.Error("Home is empty"))
                    return@fold
                }
                val published = account.publish {
                    HomeCache.home = model
                    HomeFacets.rememberChips(feed.chips)
                }
                if (!published) return@fold
                account.catalog.saveHome(account.key, model)
                HomeFacets.saveChips(account.catalog, account.key, feed.chips)
                WidgetFeed.homeLoaded(context, model, account.key, account.generation)
                emit(Response.Success(model))
            },
            onFailure = {
                Log.e("Api", "getHomeFeed failed", it)
                if (cached == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** Each entry once per section, and each section once. */
    private fun SpotifyHomeFeed.toModel(): HomeFeedModel = HomeFeedModel(
        greeting = greeting ?: "",
        sections = sections.mapNotNull { section ->
            val items = section.items
                .distinctBy { it.uri }
                .mapNotNull { it.toHomeItem() }
                .distinctBy { it::class to it.name.lowercase() }
            if (items.isEmpty()) null else HomeSection(title = section.title ?: "", items = items)
        }.distinctBy { it.title.lowercase().ifBlank { it.hashCode().toString() } },
    )

    private companion object {
        const val NO_ACCOUNT = "Spotify not authenticated — set sp_dc cookie"

        /** How long a new-releases list is reused by [albums] without asking again. */
        const val ALBUMS_REUSE_MS = 10 * 60_000L

        /** The account and time of the last successful request for new releases. */
        @Volatile
        var albumsRefreshed: Pair<String, Long>? = null
    }
}
