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

import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.answer
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyAudioAnalysis
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyEpisodePage
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.metrolist.spotify.models.SpotifyHomeFeed
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyLibraryItem
import com.metrolist.spotify.models.SpotifyLyrics
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifyBrowsePage
import com.metrolist.spotify.models.SpotifyBrowseSection
import com.metrolist.spotify.models.SpotifyPodcastCharts
import com.metrolist.spotify.models.SpotifyPodcastTopic
import com.metrolist.spotify.models.SpotifyReputation
import com.metrolist.spotify.models.SpotifySavedEpisode
import com.metrolist.spotify.models.SpotifySavedTrack
import com.metrolist.spotify.models.SpotifySearchResult
import com.metrolist.spotify.models.SpotifyShowDetails
import com.metrolist.spotify.models.SpotifyTopicShows
import com.metrolist.spotify.models.SpotifyTrack
import com.metrolist.spotify.models.SpotifyUser
import java.util.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Spotify API client. It uses the services of the web player: the catalog's GraphQL queries
 * (api-partner.spotify.com) for most operations and spclient for lyrics, playlists, track
 * metadata and audio analysis. The public Web API (api.spotify.com/v1/) is not used, because it
 * answers HTTP 429 to the web player's tokens.
 *
 * GraphQL persisted-query hashes sourced from:
 * https://github.com/sonic-liberation/hetu_spotify_gql_client
 */
object Spotify {
    /**
     * Host callbacks. The application installs its implementation at startup. Until then the
     * defaults in [SpotifyHooks] apply.
     */
    @Volatile
    var hooks: SpotifyHooks = SpotifyHooks.None

    /**
     * The primary access token. Assigning a value calls [SpotifyHooks.accessTokenChanged].
     */
    @Volatile
    var accessToken: String? = null
        set(value) {
            field = value
            if (value == null) knownUserId = null
            hooks.accessTokenChanged()
        }

    /**
     * The signed-in user's id, kept from the profile query. It is null until that was answered, and
     * again when the access token is taken away, because the next one can belong to another account.
     */
    @Volatile
    var knownUserId: String? = null
        private set

    /**
     * Anonymous web-player token used only for read-only public catalog queries
     * when [accessToken] is unavailable. Assigning this token does not notify
     * [SpotifyHooks.accessTokenChanged].
     */
    @Volatile
    var publicAccessToken: String? = null

    /** Closes the connections that no request uses. Writes to the network. */
    fun closeIdleConnections() = SpotifyRequests.connections.connectionPool.evictAll()

    /**
     * The result of [work], which asks the service, or null when no data arrived from it for
     * [quietMs]. An answer that arrives slowly is waited for as long as that takes.
     */
    suspend fun <T> whileDataArrives(quietMs: Long, work: suspend () -> T): T? = DataArrival.whileArriving(quietMs, work)

    /**
     * A failed request. [graphQlError] is set when the server answered with success but the
     * GraphQL answer reported an error; [statusCode] is then 400 and does not come from the server.
     * [incomplete] is set when the answer came without the parts it should have; [statusCode] is then
     * 500 and does not come from the server either.
     */
    class SpotifyException(
        val statusCode: Int,
        override val message: String,
        val retryAfterSec: Long = 0,
        val graphQlError: Boolean = false,
        val incomplete: Boolean = false,
    ) : Exception(message)

    /** The playlist [playlistId] was created, and it is not known whether the library lists it. */
    class UnlistedPlaylistException(val playlistId: String, cause: Throwable) : Exception(cause.message, cause)

    /** Receives the messages of this client. The level is `D`, `W` or `E`. */
    @Volatile
    var logger: ((level: String, message: String) -> Unit)? = null

    // The account

    /** The signed-in user's id, name and pictures. */
    suspend fun me(): Result<SpotifyUser> =
        answer {
            val token = accessToken
            val profile = queryData("profileAttributes")?.obj("me")?.obj("profile")
                ?: throw invalidAnswer("profileAttributes")
            SpotifyUser(
                id = profile.str("uri").orEmpty().substringAfterLast(":"),
                displayName = profile.str("name"),
                images = parseGqlImages(profile.obj("avatar")?.arr("sources")),
            ).also { if (it.id.isNotBlank() && accessToken == token) knownUserId = it.id }
        }

    /** The signed-in user's id: the one that is known, else that of the profile, which is then asked for. */
    internal suspend fun currentUserId(): String =
        knownUserId ?: me().getOrThrow().id.ifBlank { throw SpotifyException(500, "No user id in profile") }

    /** The signed-in user's id, for example to tell whether a playlist belongs to the user. */
    suspend fun userId(): Result<String> = answer { currentUserId() }

    /** The account's top artists and tracks for one time range, in Spotify's order. */
    data class TopContent(
        val artists: List<SpotifyArtist>,
        val tracks: List<SpotifyTrack>,
    )

    /**
     * The signed-in account's top artists and tracks, as the web player's profile page shows
     * them. [timeRange] is `SHORT_TERM` (about four weeks), `MID_TERM` (about six months) or
     * `LONG_TERM` (about a year). Spotify returns a ranking, not listening time or play counts.
     *
     * Needs the account's own token: the anonymous catalog token is refused for this query.
     */
    suspend fun userTopContent(
        timeRange: String,
        artistLimit: Int = 10,
        trackLimit: Int = 10,
    ): Result<TopContent> = answer { TopContentCatalog.topContent(timeRange, artistLimit, trackLimit) }

    // The library

    /**
     * The playlists in the account's library. [textFilter], when not blank, asks the server for
     * only the playlists whose name contains it; [order] chooses the library order (null for
     * Recents, or "Recently Added" or "Alphabetical").
     */
    suspend fun myPlaylists(
        limit: Int = 50,
        offset: Int = 0,
        textFilter: String = "",
        order: String? = null,
    ): Result<SpotifyPaging<SpotifyPlaylist>> = answer { LibraryCatalog.playlists(limit, offset, textFilter, order) }

    /**
     * Returns one level of the user's library tree. When [folderUri] is null the
     * response is the library root: top-level playlists plus folder containers.
     * When [folderUri] is set, Spotify treats that folder as the root and returns
     * its direct children (which may include sub-folders).
     *
     * Use this for UIs that want to mirror the user's folder organization. For a
     * flat list of every playlist regardless of nesting, use [myPlaylists].
     */
    suspend fun myLibraryNode(
        folderUri: String? = null,
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyLibraryItem>> = answer { LibraryCatalog.node(folderUri, limit, offset) }

    /** A playlist the listener can save songs to, and whether it holds the song that was asked about. */
    data class SavePlace(val id: String, val name: String, val cover: String, val holds: Boolean)

    /**
     * Every playlist the listener can save songs to, with whether each holds the track [trackId].
     * The service answers one level of the library at a time, so the folders are read as well.
     */
    suspend fun savePlaces(trackId: String): Result<List<SavePlace>> = answer { LibraryCatalog.savePlaces(trackId) }

    /** Reads the account's playlists and folders in library order; see [Rootlist]. */
    suspend fun rootlist(): Result<Rootlist> = answer { RootlistRequests.rootlist() }

    /**
     * Applies [ops] from [SpotifyFolders] to the account's playlists and folders. [revision] is the
     * revision the list was read at and is needed by operations that name positions.
     */
    suspend fun changeRootlist(ops: List<JsonObject>, revision: String? = null): Result<Unit> =
        answer { RootlistRequests.change(ops, revision) }

    /** The artists the user follows; [order] as for [myPlaylists]. */
    suspend fun myArtists(
        limit: Int = 50,
        offset: Int = 0,
        order: String? = null,
    ): Result<SpotifyPaging<SpotifyArtist>> = answer { LibraryCatalog.artists(limit, offset, order) }

    /** The user's saved albums from their Spotify library; [order] as for [myPlaylists]. */
    suspend fun myAlbums(
        limit: Int = 50,
        offset: Int = 0,
        order: String? = null,
    ): Result<SpotifyPaging<SpotifyAlbum>> = answer { LibraryCatalog.albums(limit, offset, order) }

    /**
     * The shows in the listener's library, read page by page up to [maxItems]. When the library's
     * podcast filter returns nothing (its name differs between accounts), the unfiltered library
     * is read and its shows are kept.
     */
    suspend fun followedShows(maxItems: Int = 500): Result<List<SpotifyShowDetails>> =
        answer { LibraryCatalog.shows(maxItems) }

    suspend fun likedSongs(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifySavedTrack>> = answer { LibraryCatalog.likedSongs(limit, offset) }

    /**
     * Saves tracks/albums/playlists to the user's Spotify library (like).
     * @param uris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun addToLibrary(uris: List<String>): Result<Unit> = answer { LibraryCatalog.add(uris) }

    /**
     * Removes tracks/albums/playlists from the user's Spotify library (unlike).
     * @param uris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun removeFromLibrary(uris: List<String>): Result<Unit> = answer { LibraryCatalog.remove(uris) }

    /**
     * Whether each of [uris] (tracks, albums, artists or shows) is in the listener's Spotify
     * library, in the order they were given. A followed artist is in the library as well.
     */
    suspend fun inLibrary(uris: List<String>): Result<List<Boolean>> = answer { LibraryCatalog.contains(uris) }

    /** Whether each of the tracks [uris] is in Liked Songs or in a playlist of the listener, in the order they were given. */
    suspend fun added(uris: List<String>): Result<List<Boolean>> = answer { LibraryCatalog.added(uris) }

    // Playlists

    /**
     * The name, description, picture and owner of a playlist. The answer holds the first
     * 25 rows as well, which come as [SpotifyPlaylist.firstRows].
     */
    suspend fun playlist(playlistId: String): Result<SpotifyPlaylist> = answer { PlaylistCatalog.playlist(playlistId) }

    suspend fun playlistTracks(
        playlistId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyPlaylistTrack>> = answer { PlaylistCatalog.tracks(playlistId, limit, offset) }

    /** The podcast episodes among [limit] rows of a playlist from [offset] on, with their descriptions and when each was added. */
    suspend fun playlistEpisodes(playlistId: String, limit: Int = 100, offset: Int = 0): Result<SpotifyPaging<SpotifySavedEpisode>> =
        answer { PlaylistCatalog.episodes(playlistId, limit, offset) }

    /** Who added one item of a playlist, as the playlist's contents report it. */
    data class PlaylistAdder(
        val itemUri: String,
        val uid: String?,
        val userUri: String,
        val name: String,
        val image: String,
    )

    /**
     * Who added each item of [playlistId], read page by page from the playlist contents (up to
     * [maxItems] items). Items without a user (for example those added by an automated
     * playlist) are left out.
     */
    suspend fun playlistAdders(playlistId: String, maxItems: Int = 1000): Result<List<PlaylistAdder>> =
        answer { PlaylistCatalog.adders(playlistId, maxItems) }

    /** What the signed-in user may do with a playlist, as the playlist itself reports it. */
    data class PlaylistAccess(
        val ownerId: String,
        val canEditItems: Boolean,
        val canEditMetadata: Boolean,
        val canAdministratePermissions: Boolean,
        val memberCount: Int,
        /** The playlist's base permission ([PlaylistPermission]), or null when the answer has none. */
        val basePermission: String? = null,
    )

    /**
     * Reads the signed-in user's capabilities on [playlistId] with the user's own token, so the
     * answer describes this user rather than an anonymous visitor.
     */
    suspend fun playlistAccess(playlistId: String): Result<PlaylistAccess> = answer { PlaylistCatalog.access(playlistId) }

    /**
     * Creates a new playlist for the current user and adds it to the top of the user's
     * library, in the two steps the web player uses: the playlist service creates a playlist from
     * a name attribute, then a change to the user's rootlist places it in the library.
     */
    suspend fun createPlaylist(name: String): Result<SpotifyPlaylist> =
        answer { PlaylistEdits.create(accountToken(), name) }
            .onFailure { log("W", "createPlaylist($name) failed: ${it.message}") }

    /**
     * Adds someone else's playlist to the top of the user's library. The account's list is changed
     * directly, because the library mutation used for albums and artists does not accept playlists.
     */
    suspend fun addPlaylist(playlistId: String): Result<Unit> = answer { RootlistRequests.addPlaylist(playlistId) }

    /**
     * Removes a playlist from the user's library. For a playlist the user owns, this is how the
     * official clients delete it; for someone else's playlist it stops following it. The account's
     * list is read first, so the playlist is taken out wherever it is, in a folder as well. The
     * library mutation used for albums and artists does not accept playlists.
     */
    suspend fun removePlaylist(playlistId: String): Result<Unit> = answer { RootlistRequests.removePlaylist(playlistId) }

    /**
     * Adds tracks to a Spotify playlist via GQL mutation.
     * @param playlistId Playlist ID (without the `spotify:playlist:` prefix).
     * @param trackUris Full Spotify URIs, e.g. `["spotify:track:abc123"]`.
     */
    suspend fun addTracksToPlaylist(
        playlistId: String,
        trackUris: List<String>,
    ): Result<Unit> = answer { PlaylistEdits.addTracks(playlistId, trackUris) }

    /** Reference to a specific item inside a playlist, needed for removal/reorder. */
    data class PlaylistItemRef(
        val uri: String,
        val uid: String,
    )

    /**
     * Removes tracks from a Spotify playlist via GQL mutation.
     * Requires the playlist-scoped [uid] for each item
     * (returned by fetchPlaylist in each content item).
     */
    suspend fun removeTracksFromPlaylist(
        playlistId: String,
        items: List<PlaylistItemRef>,
    ): Result<Unit> = answer { PlaylistEdits.removeTracks(playlistId, items) }

    /**
     * Moves items within a Spotify playlist via GQL mutation.
     * [uids] are playlist-scoped item identifiers returned by fetchPlaylist.
     * [beforeUid] is the uid of the item the moved items should be placed before,
     * or null to move to the end of the playlist.
     */
    suspend fun moveItemsInPlaylist(
        playlistId: String,
        uids: List<String>,
        beforeUid: String?,
    ): Result<Unit> = answer { PlaylistEdits.moveItems(playlistId, uids, beforeUid) }

    /**
     * Renames a playlist and/or changes its description. Null leaves a value as it is, and an empty
     * description removes the text.
     */
    suspend fun editPlaylistAttributes(
        playlistId: String,
        newName: String? = null,
        newDescription: String? = null,
    ): Result<Unit> = answer { PlaylistEdits.editDetails(playlistId, newName, newDescription) }

    /**
     * Replaces the cover picture of [playlistId] with [jpeg], in the three steps the web player
     * uses: the picture is uploaded to the image service, registered with the playlist, and
     * then set as the playlist's picture attribute.
     */
    suspend fun setPlaylistCover(playlistId: String, jpeg: ByteArray): Result<Unit> =
        answer { PlaylistEdits.setCover(playlistId, jpeg) }

    /**
     * The base permission levels of a playlist, as the playlist-permission service names them:
     * who may open the playlist without being a member.
     */
    object PlaylistPermission {
        /** Anyone with the link can open the playlist (a public playlist). */
        const val PUBLIC = "VIEWER"

        /** Only the owner and members can open it (a private playlist). */
        const val PRIVATE = "BLOCKED"

        /** Anyone with the link can add songs (a collaborative playlist). */
        const val COLLABORATIVE = "CONTRIBUTOR"
    }

    /**
     * Reads the base permission of [playlistId] ([PlaylistPermission]) with the signed-in user's
     * token: from the playlist itself, else from the playlist-permission service. Null when
     * neither reports it.
     */
    suspend fun playlistBasePermission(playlistId: String): Result<String?> =
        answer { PlaylistSharing.basePermission(playlistId) }

    /**
     * Makes [playlistId] public or private as the web player's "Make public" and "Make private"
     * do: the playlist-permission service sets the base permission to [PlaylistPermission.PUBLIC]
     * or [PlaylistPermission.PRIVATE]. A playlist made private is also taken off the user's
     * profile when the library lists it there; that second step is logged and does not fail the
     * change. Only the owner may do this.
     */
    suspend fun setPlaylistPublic(playlistId: String, public: Boolean): Result<Unit> =
        answer { PlaylistSharing.setPublic(playlistId, public) }

    /**
     * A link that invites people to add songs to [playlistId]: a contributor grant from the
     * playlist permission service, valid for seven days, appended to the playlist's address.
     */
    suspend fun playlistInviteLink(playlistId: String): Result<String> = answer { PlaylistSharing.inviteLink(playlistId) }

    // Tracks

    /**
     * One track with its artists, its album (with cover, artists and release date), its position
     * on the album, ISRC and popularity. Answers for the anonymous catalog token too. For several
     * tracks at once see [tracksMetadata].
     */
    suspend fun track(trackId: String): Result<SpotifyTrack> = answer { TrackCatalog.track(trackId) }

    /** The most tracks [tracksMetadata] sends in one request. */
    const val TRACKS_PER_DECORATE = 50

    /**
     * Name, artists (with ids), album (with id, name and cover art) and length of up to
     * [TRACKS_PER_DECORATE] tracks in one catalog request. This is the query the web player uses
     * to fill in the rows of a context. It answers for the anonymous catalog token too, so it can
     * be used before or without a sign-in. Ids that Spotify does not return are left out of the
     * result.
     */
    suspend fun tracksMetadata(trackIds: List<String>): Result<List<SpotifyTrack>> =
        answer { TrackCatalog.tracksMetadata(trackIds) }

    /**
     * The exact synced lyrics the official Spotify client shows, fetched from
     * spclient's color-lyrics endpoint with the web-player token. 404 = the
     * track simply has no lyrics on Spotify.
     */
    suspend fun lyrics(trackId: String): Result<SpotifyLyrics> = answer { TrackCatalog.lyrics(trackId) }

    /** Beat, bar, section, segment and loudness analysis for a track. */
    suspend fun audioAnalysis(trackId: String): Result<SpotifyAudioAnalysis> = answer { TrackCatalog.audioAnalysis(trackId) }

    /**
     * The exact radio queue Spotify's own web player builds after a single track:
     * spclient's inspiredby-mix `seed_to_playlist` resolves the seed track into a
     * station playlist (`spotify:playlist:37i9dQZF1E8…`), whose tracks are then
     * fetched via the regular fetchPlaylist GQL operation. The station usually
     * starts with the seed track itself; callers filter it out as needed.
     */
    suspend fun trackRadio(trackId: String, limit: Int = 50): Result<List<SpotifyTrack>> =
        answer { TrackCatalog.radio(trackId, limit) }

    /**
     * The id of the playlist (`37i9dQZF1E…`) with the radio of [seed], the address of a track, an
     * artist or an album such as `spotify:artist:…`. The service has one for every artist, however
     * few listeners it has; for an album it gives the radio of its artist. An address that does not
     * exist is answered as well, with the id of a playlist that does not exist either.
     */
    suspend fun radioPlaylistId(seed: String): Result<String> = answer { TrackCatalog.radioPlaylistId(seed) }

    /**
     * Spotify's *own* "you might also like" recommender for a single seed track,
     * via the `internalLinkRecommenderTrack` GQL operation (the SEO recommended
     * tracks shown on a track's web page). This is what a song's page on
     * open.spotify.com uses.
     */
    suspend fun recommendedTracks(trackId: String): Result<List<SpotifyTrack>> = answer { TrackCatalog.recommended(trackId) }

    /**
     * The looping Canvas video URL for a track, or null when it has none. Throws
     * [java.io.IOException] when the lookup fails, including when no token is held.
     */
    suspend fun canvasUrl(trackId: String): String? {
        val token = accessToken ?: throw java.io.IOException("canvas($trackId): no access token")
        return SpotifyCanvas.canvasUrl(trackId, token)
    }

    // Artists and albums

    suspend fun artist(artistId: String): Result<SpotifyArtist> = answer { ArtistCatalog.artist(artistId) }

    suspend fun artistTopTracks(
        artistId: String,
        market: String = "US",
    ): Result<ArtistTopTracksResponse> = answer { ArtistTopTracksResponse(tracks = ArtistCatalog.topTracks(artistId)) }

    /** The artists listed under "Fans also like" on an artist's page. */
    suspend fun artistRelatedArtists(artistId: String): Result<List<SpotifyArtist>> =
        answer { ArtistCatalog.relatedArtists(artistId) }

    /**
     * Full artist overview in a single GQL round-trip: profile (name, verified,
     * biography), stats (monthly listeners), header/avatar visuals, popular
     * tracks (with play counts), popular releases (discography) and related
     * artists. Every field degrades gracefully to null/empty when the GQL
     * payload doesn't contain it, so a partial response still renders.
     */
    suspend fun artistOverview(artistId: String): Result<SpotifyArtistOverview> = answer { ArtistCatalog.overview(artistId) }

    /**
     * The artist's complete discography, newest first. The overview query returns only the first
     * page of each release group, so older albums, EPs and singles were missing from artist pages.
     * This pages through `queryArtistDiscographyAll` ([pageSize] releases per request) until the
     * reported total or [maxItems] is reached, de-duplicating by release id.
     *
     * [SpotifyAlbum.albumType] is the lower-case release kind (`album`, `single`, `ep`,
     * `compilation`) and [SpotifyAlbum.releaseDate] the full ISO date when Spotify reports one.
     */
    suspend fun artistDiscography(
        artistId: String,
        maxItems: Int = 600,
        pageSize: Int = 50,
    ): Result<List<SpotifyAlbum>> = answer { ArtistCatalog.discography(artistId, maxItems, pageSize) }

    /**
     * The wide artist photo (about 2660 x 1140) that the official mobile and TV clients show on an
     * artist's "About the artist" card and behind the TV player, from spclient's creatorabout
     * endpoint. The artist overview does not return this photo. Returns null when the artist has
     * none or the request fails.
     */
    suspend fun artistAboutImage(artistId: String): String? = answer { ArtistCatalog.aboutImage(artistId) }.getOrNull()

    suspend fun album(albumId: String): Result<SpotifyAlbum> = answer { AlbumCatalog.album(albumId) }

    /** The songs of an album with how often each was played. */
    suspend fun albumTracksWithPlays(albumId: String): Result<List<ArtistOverviewTrack>> = answer { AlbumCatalog.playedTracks(albumId) }

    // Search, the home feed and what is new

    suspend fun search(
        query: String,
        types: List<String> = listOf("track"),
        limit: Int = 20,
        offset: Int = 0,
    ): Result<SpotifySearchResult> = answer { SearchCatalog.search(query, limit, offset) }

    /**
     * Shows matching [query] from the catalog search: podcasts, or audiobooks when [audiobooks]
     * is true. Used for the Podcasts and Audiobooks home filters when the account's home feed
     * offers no such filter.
     */
    suspend fun searchShows(
        query: String,
        audiobooks: Boolean,
        limit: Int = 12,
    ): Result<List<SpotifyHomeFeedItem.Show>> = answer { SearchCatalog.shows(query, audiobooks, limit) }

    /**
     * The home feed. [facet] is the id of one of the feed's chips ([SpotifyHomeFeed.chips]) to
     * return only that kind of content, or empty for the whole feed.
     */
    suspend fun home(
        sectionItemsLimit: Int = 10,
        timeZone: String = TimeZone.getDefault().id,
        facet: String = "",
    ): Result<SpotifyHomeFeed> = answer { HomeCatalog.home(sectionItemsLimit, timeZone, facet) }

    suspend fun newReleases(
        limit: Int = 20,
        offset: Int = 0,
    ): Result<NewReleasesResponse> = answer { WhatsNewCatalog.newReleases(limit, offset) }

    /**
     * The newest episodes of the podcasts the account follows, from the "What's New" feed: one
     * request for all of them. Entries of another kind are left out.
     */
    suspend fun newEpisodes(limit: Int = 50): Result<List<SpotifyEpisodeDetails>> =
        answer { WhatsNewCatalog.newEpisodes(limit) }

    // Podcasts

    /** A show's details: name, publisher, description, cover, rating, topics and follow state. */
    suspend fun showDetails(showId: String): Result<SpotifyShowDetails> =
        answer { PodcastCatalog.showDetails(showId) }

    /** The podcasts that the catalog finds similar to [showId]. */
    suspend fun similarShows(showId: String): Result<List<SpotifyShowDetails>> = answer { PodcastCatalog.similarShows(showId) }

    /** One page of a show's episodes, newest first. */
    suspend fun showEpisodePage(
        showId: String,
        offset: Int = 0,
        limit: Int = 50,
    ): Result<SpotifyEpisodePage> = answer { PodcastCatalog.episodePage(showId, offset, limit) }

    /** Those of [episodeIds] that can be watched as well as heard. */
    suspend fun episodesWithVideo(episodeIds: List<String>): Result<Set<String>> = answer { PodcastCatalog.watchable(episodeIds) }

    /** The subjects of podcasts, such as "Comedy". */
    suspend fun podcastTopics(): Result<List<SpotifyPodcastTopic>> = answer { PodcastTopics.topics() }

    /** The page [uri] of the catalog's "Browse", with up to [entries] entries in each of its sections. */
    suspend fun browsePage(uri: String, entries: Int = 12): Result<SpotifyBrowsePage> = answer { BrowseCatalog.page(uri, entries) }

    /** The entries of a [section] of such a page from [offset] on. */
    suspend fun browseMore(section: String, offset: Int, limit: Int = 30): Result<SpotifyBrowseSection> = answer { BrowseCatalog.more(section, offset, limit) }

    /** The first popular shows about a subject, by the address of its page. */
    suspend fun topicShows(topic: String): Result<SpotifyTopicShows> = answer { PodcastTopics.shows(topic) }

    /** More shows of the list [section] ([SpotifyTopicShows.section]) from [offset] on. */
    suspend fun moreTopicShows(section: String, offset: Int, limit: Int = 20): Result<SpotifyTopicShows> =
        answer { PodcastTopics.more(section, offset, limit) }

    /** How the shows or episodes [uris] stand with all listeners, as far as the service says. Needs the signed-in session. */
    suspend fun podcastReputations(uris: List<String>): Result<Map<String, SpotifyReputation>> = answer { PodcastCatalog.reputations(uris) }

    /** The subjects of the shows [uris], such as "Comedy", in the language of the catalog. Needs the signed-in session. */
    suspend fun showTopics(uris: List<String>): Result<Map<String, List<String>>> = answer { PodcastCatalog.topics(uris) }

    /** The page [uri] of the podcast charts, with its texts in the language of the catalog as far as they are translated. Needs the signed-in session. */
    suspend fun podcastCharts(uri: String): Result<SpotifyPodcastCharts> = answer { PodcastCharts.page(uri) }

    /** A single episode with its show and listening state. */
    suspend fun episodeDetails(episodeId: String): Result<SpotifyEpisodeDetails> =
        answer { PodcastCatalog.episodeDetails(episodeId) }

    /**
     * Where an episode's audio is published. The web player's soundfinder endpoint reports, per
     * episode, whether the publisher's own file may be used and its address; an HTTP 404 means
     * the episode has no audio there. Episodes without such a file return a null [url].
     */
    suspend fun episodeAudio(episodeId: String): Result<SpotifyEpisodeAudio> =
        answer { PodcastCatalog.audio(episodeId) }

    /**
     * The pictures of the video that [SpotifyEpisodeAudio.videoId] names, or null when it has none that can be
     * played. Needs the signed-in session.
     */
    suspend fun episodeVideo(videoId: String): Result<SpotifyEpisodeVideo?> = answer { PodcastCatalog.video(videoId) }

    /**
     * The web player's Now Playing query for an episode (`queryNpvEpisode`): the show, the
     * description with links and the list of transcripts.
     */
    suspend fun episodeNowPlaying(episodeId: String): Result<JsonObject> = answer { PodcastCatalog.nowPlaying(episodeId) }

    /**
     * The read-along transcript of an episode from spclient's `transcript-read-along/v2`
     * endpoint, as JSON text, with sentences of at most 100 characters as the web player asks
     * for. Returns null when the episode has no transcript (HTTP 404). Needs the signed-in
     * session; the anonymous catalog token is refused.
     */
    suspend fun episodeTranscript(episodeId: String): Result<String?> = answer { PodcastCatalog.transcript(episodeId) }

    /**
     * The words spoken in an episode from [startMs] to [endMs] with the time of each, as the JSON of spclient's
     * `timesynced-text-distribution` service, which also times the moments of episodes whose transcript has no
     * times. Null when there are none (HTTP 404). Needs the signed-in session.
     */
    suspend fun episodeWords(episodeId: String, startMs: Long, endMs: Long): Result<String?> = answer { PodcastCatalog.words(episodeId, startMs, endMs) }

    /**
     * The chapters of an episode, as the JSON of spclient's context resolver for the list
     * `spotify:list:podcast-chapters:<episode uri>` that the web player reads. It has the
     * times of the chapters; their names come from [chapterNames]. Returns null when the episode
     * has no chapters (HTTP 404). Needs the signed-in session.
     */
    suspend fun episodeChapters(episodeId: String): Result<String?> = answer { PodcastCatalog.chapters(episodeId) }

    /**
     * The names of the chapters [uris] (`spotify:podcast-chapter:<id>`), which the list of
     * [episodeChapters] leaves out. A chapter the service knows no name of is missing from the
     * answer. Needs the signed-in session.
     */
    suspend fun chapterNames(uris: List<String>): Result<Map<String, String>> = answer { PodcastCatalog.names(uris) }

    /** The pictures of the chapters [uris], as far as they have one. Needs the signed-in session. */
    suspend fun chapterPictures(uris: List<String>): Result<Map<String, String>> = answer { PodcastCatalog.pictures(uris) }

    /**
     * One page of the listener comments on an episode (`getCommentsForEntity`). [pageToken] is
     * the `nextPageToken` of the previous page, or null for the first. Needs the signed-in session.
     */
    suspend fun episodeComments(episodeId: String, pageToken: String? = null): Result<JsonObject> =
        answer { PodcastCatalog.comments(episodeId, pageToken) }

    /** One page of the replies to a comment (`getReplies`). */
    suspend fun commentReplies(commentUri: String, pageToken: String? = null): Result<JsonObject> =
        answer { PodcastCatalog.replies(commentUri, pageToken) }

    /**
     * Publishes a comment by the signed-in account on an episode (`addComment`). Returns true
     * when the service reports success. Called only when the listener sends a comment.
     */
    suspend fun addEpisodeComment(episodeId: String, text: String): Result<Boolean> =
        answer { PodcastCatalog.addComment(episodeId, text) }

    /** Publishes a reply by the signed-in account to a comment (`addCommentReply`). */
    suspend fun addCommentReply(commentUri: String, text: String): Result<Boolean> =
        answer { PodcastCatalog.addReply(commentUri, text) }

    /**
     * Sets the signed-in account's reaction on a comment to [reactionUnicode]
     * (`addCommentReaction`), or removes it when null (`deleteCommentReaction`).
     */
    suspend fun setCommentReaction(commentUri: String, reactionUnicode: String?): Result<Boolean> =
        answer { PodcastCatalog.setReaction(commentUri, reactionUnicode) }
}

/** The answer of [Spotify.artistTopTracks]. */
@Serializable
data class ArtistTopTracksResponse(
    val tracks: List<SpotifyTrack> = emptyList(),
)

/** Everything an artist's page shows, read by [Spotify.artistOverview]. */
@Serializable
data class SpotifyArtistOverview(
    val id: String = "",
    val name: String = "",
    val verified: Boolean = false,
    val monthlyListeners: Long? = null,
    val biography: String? = null,
    val avatarImages: List<SpotifyImage> = emptyList(),
    val headerImages: List<SpotifyImage> = emptyList(),
    val galleryImages: List<SpotifyImage> = emptyList(),
    val topTracks: List<ArtistOverviewTrack> = emptyList(),
    val popularReleases: List<SpotifyAlbum> = emptyList(),
    val appearsOn: List<SpotifyAlbum> = emptyList(),
    val relatedArtists: List<SpotifyArtist> = emptyList(),
    /** The releases the page shows first: the latest one, then the others by popularity. */
    val leadingReleases: List<SpotifyAlbum> = emptyList(),
    /** The id of the latest release, which stands first in [leadingReleases], or null when none is named. */
    val latestReleaseId: String? = null,
    /** Playlists with songs of the artist, such as "This Is" and the artist's radio. */
    val featuring: List<SpotifyPlaylist> = emptyList(),
    /** Playlists that the artist made. */
    val ownPlaylists: List<SpotifyPlaylist> = emptyList(),
    /** The first of the artist's coming concerts, the soonest first; [concertCount] says how many there are. */
    val concerts: List<SpotifyConcert> = emptyList(),
    val concertCount: Int = 0,
    /** The artist's place among all artists by listeners, or null when Spotify does not name one. */
    val worldRank: Int? = null,
    val followers: Long? = null,
    /** The colour of the profile picture as "#RRGGBB", or null when the answer has none. */
    val avatarColor: String? = null,
    /** The addresses of the pictures the artist chose for the "About" page, in their order. */
    val gallery: List<String> = emptyList(),
    /** True when the artist wrote [biography], false when it comes from an editor. */
    val ownBiography: Boolean = false,
)

/** A concert of an artist. [start] is the local time at the venue, such as "2027-04-11T17:00+10:00". */
@Serializable
data class SpotifyConcert(
    val id: String = "",
    val title: String = "",
    val start: String = "",
    val city: String = "",
    val venue: String = "",
    val festival: Boolean = false,
)

/** One of an artist's popular tracks, with how often it was played when Spotify tells. */
@Serializable
data class ArtistOverviewTrack(
    val track: SpotifyTrack,
    val playcount: Long? = null,
)

/** The answer of [Spotify.newReleases]. */
@Serializable
data class NewReleasesResponse(
    val albums: SpotifyPaging<SpotifyAlbum>? = null,
)
