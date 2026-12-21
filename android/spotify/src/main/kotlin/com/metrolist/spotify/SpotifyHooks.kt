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

package com.metrolist.spotify

import com.metrolist.spotify.models.SpotifyPodcastSearchResult
import io.ktor.client.plugins.DefaultRequest.DefaultRequestBuilder
import kotlinx.serialization.json.JsonObject

/**
 * Extension points that the host application supplies to [Spotify].
 *
 * The Spotify client has no dependency on application code. Each member has a default that
 * performs the request directly, so a client without a host installed sends the same requests as
 * a client whose host delegates every call to these defaults.
 */
interface SpotifyHooks {
    /**
     * Adds headers to a catalog (GraphQL) request before it is sent. The default adds none.
     * Called for every catalog request with [request] set to that request's builder.
     */
    fun configureCatalogRequest(request: DefaultRequestBuilder) {}

    /**
     * Returns a podcast search result that the host prefetched for [query], or null when the
     * client should send the request itself through [Spotify.searchPodcastsUncached].
     */
    fun takePrefetchedPodcastSearch(query: String, limit: Int): Result<SpotifyPodcastSearchResult>? = null

    /**
     * Runs a catalog (GraphQL) query for [operationName]. The default calls [uncached], which sends
     * the request to the catalog endpoint. A host may answer from its own store and call [uncached]
     * only when the network response is needed.
     */
    suspend fun catalogQuery(
        operationName: String,
        variables: JsonObject,
        uncached: suspend () -> JsonObject,
    ): JsonObject = uncached()

    /** Called after [Spotify.accessToken] changes, including when it is cleared. */
    fun accessTokenChanged() {}

    /**
     * Whether requests may use the network now. The host returns false while the listener has
     * put the app in offline mode; requests then fail at once with an [java.io.IOException]
     * instead of being sent. The default allows every request.
     */
    fun networkAllowed(): Boolean = true

    /** Records an outgoing Spotify HTTP request for host attribution and volume diagnostics. */
    fun recordNetworkRequest(category: String, detail: String, statusCode: Int = 0) {}

    /** The hooks used when the host does not install its own. */
    object None : SpotifyHooks
}
