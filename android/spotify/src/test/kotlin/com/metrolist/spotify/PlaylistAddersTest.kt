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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks how playlist access, adders and detail changes are read and built. */
class PlaylistAddersTest {
    private fun items(text: String) = Json.parseToJsonElement(text).jsonArray

    @Test fun readsUserNameUidAndSmallestAvatar() {
        val adders = PlaylistCatalog.parsePlaylistAdders(items("""
            [{"uid":"u1","addedBy":{"data":{"__typename":"User","uri":"spotify:user:anna","username":"anna",
              "name":"Anna","avatar":{"sources":[{"url":"https://i/big","width":640},{"url":"https://i/small","width":64}]}}},
              "itemV2":{"_uri":"spotify:track:a","data":{"uri":"spotify:track:a"}}}]
        """))
        assertEquals(1, adders.size)
        val first = adders[0]
        assertEquals("spotify:track:a", first.itemUri)
        assertEquals("u1", first.uid)
        assertEquals("spotify:user:anna", first.userUri)
        assertEquals("Anna", first.name)
        assertEquals("https://i/small", first.image)
    }

    @Test fun fallsBackToUsernameAndDataUri() {
        val adders = PlaylistCatalog.parsePlaylistAdders(items("""
            [{"addedBy":{"data":{"__typename":"User","uri":"spotify:user:bo","username":"bo","name":"","avatar":null}},
              "itemV2":{"data":{"uri":"spotify:episode:e"}}}]
        """))
        assertEquals("bo", adders.single().name)
        assertEquals("spotify:episode:e", adders.single().itemUri)
        assertEquals("", adders.single().image)
    }

    @Test fun skipsItemsWithoutAUser() {
        val adders = PlaylistCatalog.parsePlaylistAdders(items("""
            [{"addedBy":null,"itemV2":{"_uri":"spotify:track:a"}},
             {"addedBy":{"data":{"__typename":"NotFound"}},"itemV2":{"_uri":"spotify:track:b"}},
             {"addedBy":{"data":{"__typename":"User","name":"Cy"}}},
             "not an object"]
        """))
        assertTrue(adders.isEmpty())
    }

    @Test fun readsCapabilitiesAndOwner() {
        val access = PlaylistCatalog.parsePlaylistAccess(Json.parseToJsonElement("""
            {"ownerV2":{"data":{"uri":"spotify:user:anna"}},
             "currentUserCapabilities":{"canEditItems":true,"canEditMetadata":false,"canAdministratePermissions":false},
             "members":{"totalCount":3,"items":[]}}
        """).jsonObject)
        assertEquals("anna", access.ownerId)
        assertTrue(access.canEditItems)
        assertFalse(access.canEditMetadata)
        assertFalse(access.canAdministratePermissions)
        assertEquals(3, access.memberCount)
    }

    @Test fun missingCapabilitiesMeanReadOnly() {
        val access = PlaylistCatalog.parsePlaylistAccess(Json.parseToJsonElement("{}").jsonObject)
        assertEquals("", access.ownerId)
        assertFalse(access.canEditItems)
        assertFalse(access.canEditMetadata)
        assertEquals(0, access.memberCount)
    }

    @Test fun detailChangesSetNameAndClearAnEmptyDescription() {
        val rename = PlaylistEdits.playlistDetailValues("Road trip", null)
        assertEquals("Road trip", rename["name"].toString().trim('"'))
        assertFalse(rename.containsKey("description"))
        assertTrue(PlaylistEdits.playlistDetailNoValue(null).isEmpty())

        val describe = PlaylistEdits.playlistDetailValues(null, "Songs for the drive")
        assertFalse(describe.containsKey("name"))
        assertEquals("Songs for the drive", describe["description"].toString().trim('"'))

        val clear = PlaylistEdits.playlistDetailValues(null, "")
        assertFalse(clear.containsKey("description"))
        assertEquals(listOf(2), PlaylistEdits.playlistDetailNoValue(""))
    }
}
