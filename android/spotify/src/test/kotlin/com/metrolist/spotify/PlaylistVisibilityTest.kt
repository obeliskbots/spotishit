/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.metrolist.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading and changing whether a playlist is public. */
class PlaylistVisibilityTest {

    @Test
    fun basePermissionComesFromThePlaylistAnswer() {
        val playlist = Json.parseToJsonElement(
            """{"ownerV2":{"data":{"uri":"spotify:user:me"}},"basePermission":"BLOCKED",
               "currentUserCapabilities":{"canEditItems":true,"canEditMetadata":true,"canAdministratePermissions":true}}""",
        ).jsonObject
        assertEquals(Spotify.PlaylistPermission.PRIVATE, PlaylistCatalog.parsePlaylistAccess(playlist).basePermission)
        val without = Json.parseToJsonElement("""{"ownerV2":{"data":{"uri":"spotify:user:me"}}}""").jsonObject
        assertNull(PlaylistCatalog.parsePlaylistAccess(without).basePermission)
    }

    @Test
    fun permissionServiceAnswersAreReadInEveryShape() {
        assertEquals("VIEWER", PlaylistSharing.parseBasePermission("""{"permissionLevel":"VIEWER","revision":"AAA="}"""))
        assertEquals("BLOCKED", PlaylistSharing.parseBasePermission("""{"permission":{"permissionLevel":"BLOCKED"}}"""))
        assertEquals("CONTRIBUTOR", PlaylistSharing.parseBasePermission("""{"basePermission":{"permissionLevel":"CONTRIBUTOR"}}"""))
        assertEquals("BLOCKED", PlaylistSharing.parseBasePermission("""{"resultingPermission":{"permissionLevel":"BLOCKED"}}"""))
        assertNull(PlaylistSharing.parseBasePermission("""{"other":1}"""))
        assertNull(PlaylistSharing.parseBasePermission("not json"))
    }

    @Test
    fun basePermissionRevisionIsReadInEveryShape() {
        assertEquals("AAA=", PlaylistSharing.parseBaseRevision("""{"permissionLevel":"VIEWER","revision":"AAA="}"""))
        assertEquals("BBB=", PlaylistSharing.parseBaseRevision("""{"permission":{"permissionLevel":"BLOCKED","revision":"BBB="}}"""))
        assertEquals("CCC=", PlaylistSharing.parseBaseRevision("""{"basePermission":{"revision":"CCC="}}"""))
        assertNull(PlaylistSharing.parseBaseRevision("""{"permissionLevel":"VIEWER"}"""))
        assertNull(PlaylistSharing.parseBaseRevision("not json"))
    }

    private val rootlist = """
        {"revision":"AAAAEnJldg==","length":4,
         "contents":{"pos":0,"truncated":false,"items":[
           {"uri":"spotify:start-group:abc:Mixes","attributes":{"timestamp":"1"}},
           {"uri":"spotify:playlist:aaaaaaaaaaaaaaaaaaaaaa","attributes":{"timestamp":"2","public":true}},
           {"uri":"spotify:end-group:abc","attributes":{}},
           {"uri":"spotify:playlist:bbbbbbbbbbbbbbbbbbbbbb","attributes":{"timestamp":"3"}}
         ]}}
    """.trimIndent()

    @Test
    fun aPlaylistOnTheProfileIsFoundAtItsOwnPosition() {
        val entry = PlaylistSharing.profileEntry(rootlist, "spotify:playlist:aaaaaaaaaaaaaaaaaaaaaa")!!
        assertEquals(1, entry.index)
        assertEquals("AAAAEnJldg==", entry.revision)
    }

    @Test
    fun nothingIsChangedForAPlaylistNotOnTheProfileOrMissing() {
        assertNull(PlaylistSharing.profileEntry(rootlist, "spotify:playlist:bbbbbbbbbbbbbbbbbbbbbb"))
        assertNull(PlaylistSharing.profileEntry(rootlist, "spotify:playlist:cccccccccccccccccccccc"))
        assertNull(PlaylistSharing.profileEntry("""{"contents":{"items":[]}}""", "spotify:playlist:aaaaaaaaaaaaaaaaaaaaaa"))
    }

    @Test
    fun profileRemovalClearsOnlyThePublicAttributeAtThatPosition() {
        val entry = PlaylistSharing.ProfileEntry("AAAAEnJldg==", 7, "spotify:playlist:aaaaaaaaaaaaaaaaaaaaaa")
        val change = PlaylistSharing.profileRemovalChanges(entry)
        assertEquals("AAAAEnJldg==", change["baseRevision"]!!.jsonPrimitive.content)
        val op = change["deltas"]!!.jsonArray[0].jsonObject["ops"]!!.jsonArray.single().jsonObject
        assertEquals(5, op["kind"]!!.jsonPrimitive.int)
        val update = op["updateItemAttributes"]!!.jsonObject
        assertEquals(7, update["index"]!!.jsonPrimitive.int)
        val values = update["newAttributes"]!!.jsonObject["values"]!!.jsonObject
        assertEquals(setOf("public"), values.keys)
        assertFalse(values["public"]!!.jsonPrimitive.boolean)
    }
}
