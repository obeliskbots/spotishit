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

/**
 * The hashes under which Spotify's web player registered the catalog (GraphQL) queries that
 * Spotishit sends. They ship with each release.
 */
object SpotifyHashProvider {
    private val hashes = mapOf(
        "profileAttributes" to "53bcb064f6cd18c23f752bc324a791194d20df612d8e1239c735144ab0399ced",
        // The web player's profile query for the account's top artists and tracks, and its
        // batched track metadata query. Both hashes were read from the web player's own
        // bundles on 2026-12-11.
        "userTopContent" to "61b7353d3625780022dbc63d459eb64cd609e7e5e2a820f9160d65030efe2e15",
        "decorateContextTracks" to "383de00240775c39a6afe0b1055dc562b2a3930894201f9762f3fc32a74971c7",
        "libraryV3" to "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3",
        "fetchPlaylist" to "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763",
        "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
        "searchDesktop" to "4801118d4a100f756e833d33984436a3899cff359c532f8fd3aaf174b60b3b49",
        "queryArtistOverview" to "5b9e64f43843fa3a9b6a98543600299b0a2cbbbccfdcdcef2402eb9c1017ca4c",
        "queryArtistDiscographyAll" to "5e07d323febb57b4a56a42abbf781490e58764aa45feb6e3dc0591564fc56599",
        "queryShowMetadataV2" to "b475447846f37cc426add800b995a7859c169c53c72b62de6338c0c40a5dacea",
        "queryPodcastEpisodes" to "3539d746cf882f3909660de40b4ef472b3f5893a0761d617c282541de5d412c5",
        "getEpisodeOrChapter" to "5f77db47e5a2ce6680330bb61317aa09e17ddd1d189513cb218e7cd3e43288be",
        // The web player's Now Playing episode query and its comment operations, read from
        // the web player's bundles (build 2026-10-15 and the live bundle on 2026-12-13).
        "queryNpvEpisode" to "5704293e4a52b987c87bc11afe210aaca52813405c85ff8d0632e7587ebc6e18",
        "getCommentsForEntity" to "5075cb710c32d369eb5b67f6abdfd11a48d58214795064181a7da830b5fc84b6",
        "getReplies" to "4c45f55fdfd691e08ad983d5c914baf5581824a81b2da1cdb8a9dad747c012bf",
        "addComment" to "504a54dcb144fc345869c93887152f53450bd41298b6edb57d9e3b1c5aae92e6",
        "addCommentReply" to "d4046f61457dad19e9315f8829a92e6d162592729d08ed0f9fe70f4c04cd09ae",
        "addCommentReaction" to "0af9821ff5cc680412c61c470d55493fe26e6cf938101a93b18c7cc8e5590acb",
        "deleteCommentReaction" to "b93a40eaa470fcaaa886352e3268e3e5c6e303e11e8b849490e98ba158796cca",
        "getAlbum" to "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10",
        "queryWhatsNewFeed" to "3b53dede3c6054e8b7c962dd280eb6761c5d1c82b06b039f4110d76a62b4966b",
        "addToPlaylist" to "47b2a1234b17748d332dd0431534f22450e9ecbb3d5ddcdacbd83368636a0990",
        "removeFromPlaylist" to "47b2a1234b17748d332dd0431534f22450e9ecbb3d5ddcdacbd83368636a0990",
        "moveItemsInPlaylist" to "47b2a1234b17748d332dd0431534f22450e9ecbb3d5ddcdacbd83368636a0990",
        "editPlaylistAttributes" to "35a1a9ce3a2f4f8c32ee0e24c63c2069c6613c0a0b7e56d0e40dabe69a0b4f80",
        "addToLibrary" to "7c5a69420e2bfae3da5cc4e14cbc8bb3f6090f80afc00ffc179177f19be3f33d",
        "removeFromLibrary" to "7c5a69420e2bfae3da5cc4e14cbc8bb3f6090f80afc00ffc179177f19be3f33d",
        // The web player's query for which albums, artists, tracks or shows are in the library.
        // Read from the web player's bundle on 2026-12-22.
        "areEntitiesInLibrary" to "134337999233cc6fdd6b1e6dbf94841409f04a946c5c7b744b09ba0dfe5a85ed",
        // The web player's list of the playlists a song can be saved to, which also says which
        // of them hold it. Read from the web player's bundle on 2026-12-21.
        "editablePlaylists" to "d5c4b8096437dcc2ac9528c91dfcd299e35b747cda2f8f75d28f41f49c5092ba",
        "home" to "23e37f2e58d82d567f27080101d36609009d8c3676457b1086cb0acc55b72a5d",
        "internalLinkRecommenderTrack" to "eda0a1e9140af4114340bf3098980172dfd1003b65cfc980c36ab238dbfcef84",
    )

    /** The hash of [operationName]; every query the app sends has one. */
    fun getHash(operationName: String): String =
        hashes[operationName] ?: error("No hash registered for GQL operation: $operationName")
}
