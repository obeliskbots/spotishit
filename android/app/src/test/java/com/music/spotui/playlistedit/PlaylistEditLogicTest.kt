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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the rules behind the playlist editing pages. */
class PlaylistEditLogicTest {
    private fun song(id: String) = AddCandidate(id, "Title $id", "Artist", "", 200_000, false)

    @Test fun roleFollowsCapabilitiesThenOwnership() {
        assertEquals(PlaylistRole.OWNER, PlaylistEditLogic.role("x", "y", canEditItems = true, canEditMetadata = true))
        assertEquals(PlaylistRole.OWNER, PlaylistEditLogic.role("me", "me", canEditItems = false, canEditMetadata = false))
        assertEquals(PlaylistRole.CONTRIBUTOR, PlaylistEditLogic.role("anna", "me", canEditItems = true, canEditMetadata = false))
        assertEquals(PlaylistRole.NONE, PlaylistEditLogic.role("anna", "me", canEditItems = false, canEditMetadata = false))
        assertEquals(PlaylistRole.NONE, PlaylistEditLogic.role("", "", canEditItems = false, canEditMetadata = false))
        assertTrue(PlaylistRole.CONTRIBUTOR.canAdd)
        assertFalse(PlaylistRole.CONTRIBUTOR.canEdit)
        assertTrue(PlaylistRole.OWNER.canEdit)
        assertFalse(PlaylistRole.NONE.canAdd)
    }

    @Test fun centreSquareAndSampleSize() {
        assertEquals(Triple(100, 0, 300), PlaylistEditLogic.centreSquare(500, 300))
        assertEquals(Triple(0, 50, 200), PlaylistEditLogic.centreSquare(200, 300))
        assertEquals(Triple(0, 0, 640), PlaylistEditLogic.centreSquare(640, 640))
        assertEquals(1, PlaylistEditLogic.sampleSize(1000, 800))
        assertEquals(2, PlaylistEditLogic.sampleSize(4000, 1300))
        assertEquals(4, PlaylistEditLogic.sampleSize(4032, 3024))
        assertEquals(1, PlaylistEditLogic.sampleSize(300, 300))
    }

    @Test fun seedsSpreadOverTheWholePlaylist() {
        val ids = (0 until 100).map { "t$it" }
        assertEquals(listOf("t0", "t25", "t50", "t74", "t99"), PlaylistEditLogic.seeds(ids, 5))
        assertEquals(listOf("a", "b"), PlaylistEditLogic.seeds(listOf("a", "", "b", "a"), 5))
        assertEquals(emptyList<String>(), PlaylistEditLogic.seeds(emptyList(), 5))
        assertEquals(listOf("t0"), PlaylistEditLogic.seeds(ids, 1))
    }

    @Test fun laterRoundsPickOtherSeeds() {
        val ids = (0 until 100).map { "t$it" }
        val first = PlaylistEditLogic.seeds(ids, 5, round = 0)
        val second = PlaylistEditLogic.seeds(ids, 5, round = 1)
        assertEquals(5, second.size)
        assertEquals(5, second.toSet().size)
        assertNotEquals(first, second)
        assertEquals(second, PlaylistEditLogic.seeds(ids, 5, round = 1))
    }

    @Test fun suggestionsInterleaveAndSkipKnownSongs() {
        val merged = PlaylistEditLogic.mergeSuggestions(
            listOf(
                listOf(song("a"), song("b"), song("c")),
                listOf(song("x"), song("a"), song("y")),
            ),
            exclude = setOf("c"),
            limit = 10,
        )
        assertEquals(listOf("a", "x", "b", "y"), merged.map { it.id })
        val limited = PlaylistEditLogic.mergeSuggestions(listOf(listOf(song("a"), song("b"), song("c"))), emptySet(), limit = 2)
        assertEquals(listOf("a", "b"), limited.map { it.id })
        assertEquals("spotify:track:a", song("a").uri)
    }

    @Test fun addersOnlyForPlaylistsWithSeveralPeople() {
        val anna = AddedBy("Anna", "", "spotify:user:anna")
        val bo = AddedBy("Bo", "", "spotify:user:bo")
        val solo = PlaylistEditLogic.addersByItem(listOf("spotify:track:a" to anna, "spotify:track:b" to anna))
        assertTrue(solo.isEmpty())
        val shared = PlaylistEditLogic.addersByItem(
            listOf(
                "spotify:track:a" to anna,
                "spotify:episode:e" to bo,
                "spotify:track:b" to bo,
                "spotify:track:a" to bo,
                "spotify:local:::Demo:81" to anna,
            ),
        )
        assertEquals(mapOf("a" to anna, "spotify:episode:e" to bo, "b" to bo, "spotify:local:::Demo:81" to anna), shared)
    }

    @Test fun inviteTextNamesThePlaylist() {
        assertEquals("“Road trip”\nhttps://example.invalid/p", PlaylistEditLogic.inviteText(" Road trip ", "https://example.invalid/p"))
        assertEquals("https://example.invalid/p", PlaylistEditLogic.inviteText("", "https://example.invalid/p"))
    }

    @Test fun visibilityComesFromTheBasePermission() {
        assertEquals(PlaylistVisibility.PUBLIC, PlaylistEditLogic.visibility("VIEWER"))
        assertEquals(PlaylistVisibility.PRIVATE, PlaylistEditLogic.visibility("BLOCKED"))
        assertEquals(PlaylistVisibility.COLLABORATIVE, PlaylistEditLogic.visibility("CONTRIBUTOR"))
        assertEquals(null, PlaylistEditLogic.visibility(null))
        assertEquals(null, PlaylistEditLogic.visibility("UNKNOWN"))
    }

    @Test fun onlyTheOwnerIsOfferedMakePublicOrPrivate() {
        assertTrue(PlaylistEditLogic.offersVisibilityChange(PlaylistRole.OWNER, PlaylistVisibility.PUBLIC))
        assertTrue(PlaylistEditLogic.offersVisibilityChange(PlaylistRole.OWNER, PlaylistVisibility.PRIVATE))
        assertFalse(PlaylistEditLogic.offersVisibilityChange(PlaylistRole.OWNER, PlaylistVisibility.COLLABORATIVE))
        assertFalse(PlaylistEditLogic.offersVisibilityChange(PlaylistRole.OWNER, null))
        assertFalse(PlaylistEditLogic.offersVisibilityChange(PlaylistRole.CONTRIBUTOR, PlaylistVisibility.PUBLIC))
        assertFalse(PlaylistEditLogic.offersVisibilityChange(null, PlaylistVisibility.PRIVATE))
    }

    @Test fun aChangeCountsAsAppliedOnlyWhenTheAccountAgrees() {
        assertTrue(PlaylistEditLogic.visibilityApplied(wantPublic = true, readBack = "VIEWER"))
        assertFalse(PlaylistEditLogic.visibilityApplied(wantPublic = true, readBack = "BLOCKED"))
        assertTrue(PlaylistEditLogic.visibilityApplied(wantPublic = false, readBack = "BLOCKED"))
        assertFalse(PlaylistEditLogic.visibilityApplied(wantPublic = false, readBack = "VIEWER"))
        assertFalse(PlaylistEditLogic.visibilityApplied(wantPublic = true, readBack = "CONTRIBUTOR"))
        // No permission in the answer: the request itself succeeded, so it counts.
        assertTrue(PlaylistEditLogic.visibilityApplied(wantPublic = false, readBack = null))
    }

    @Test fun listedRowsTakeItemIdsOnlyWhenTheSongsMatchInOrder() {
        assertTrue(PlaylistEditLogic.sameOrder(listOf("a", "b", "a"), listOf("a", "b", "a")))
        // A song added or moved elsewhere meanwhile: the rows are read again instead.
        assertFalse(PlaylistEditLogic.sameOrder(listOf("a", "b"), listOf("b", "a")))
        assertFalse(PlaylistEditLogic.sameOrder(listOf("a", "b"), listOf("a", "b", "c")))
        // An item the playlist page left out (no song behind it) also means another list.
        assertFalse(PlaylistEditLogic.sameOrder(listOf("a", "b"), listOf("a", "", "b")))
    }
    @Test fun aNewOrderKeepsRepeatedSongsAndDropsRowsNoLongerListed() {
        val rows = listOf("a1", "b1", "a2", "c1")
        val moved = PlaylistEditLogic.applyOrder(rows, listOf("c", "a", "b", "a")) { it.take(1) }
        assertEquals(listOf("c1", "a1", "b1", "a2"), moved)
        // A removed song is left out, and an id with no row (beyond a partial list) is skipped.
        assertEquals(listOf("b1", "c1"), PlaylistEditLogic.applyOrder(rows, listOf("b", "c", "d")) { it.take(1) })
        // Applying the same order twice gives the same list.
        assertEquals(moved, PlaylistEditLogic.applyOrder(moved, listOf("c", "a", "b", "a")) { it.take(1) })
    }

    @Test fun pickedRowsMoveTogetherInTheirOrder() {
        val rows = listOf("a", "b", "c", "d", "e")
        val picked = setOf("b", "d")
        assertEquals(listOf("b", "d", "a", "c", "e"), PlaylistEditLogic.moveGroup(rows, toTop = true) { it in picked })
        assertEquals(listOf("a", "c", "e", "b", "d"), PlaylistEditLogic.moveGroup(rows, toTop = false) { it in picked })
    }

    @Test fun anUnsavedChangeIsTakenBackWithRowsAReloadAdded() {
        val before = listOf("a", "b", "c")
        // "b" was removed on screen, then a reload brought "d".
        val current = listOf("a", "c", "d")
        assertEquals(listOf("a", "b", "c", "d"), PlaylistEditLogic.restore(current, before) { it == "b" })
        // A row removed elsewhere meanwhile, and not part of the change, stays out.
        assertEquals(listOf("a", "b"), PlaylistEditLogic.restore(listOf("a"), before) { it == "b" })
    }

    private fun album(key: Char, size: String = "00001e02") = "https://i.scdn.co/image/ab67616d$size" + key.toString().repeat(24)

    @Test fun anAutomaticCoverFollowsTheFirstFourDifferentAlbums() {
        val songs = listOf(album('a'), album('a', "00004851"), album('b'), album('c'), album('d'), album('e'))
        val mosaic = PlaylistEditLogic.MOSAIC_PREFIX + "abcd".map { "https://i.scdn.co/image/ab67616d00001e02" + it.toString().repeat(24) }.joinToString("|")
        // The service's four-picture cover (its pictures ordered by id) is replaced by one drawn in
        // playlist order; repeats of an album are skipped.
        val service = "https://mosaic.scdn.co/640/" + "abdc".map { "ab67616d0000b273" + it.toString().repeat(24) }.joinToString("")
        assertEquals(mosaic, PlaylistEditLogic.followingCover(service, songs))
        assertEquals(4, PlaylistEditLogic.mosaicParts(mosaic)?.size)
        // The same pictures in the same places count as unchanged.
        assertEquals(null, PlaylistEditLogic.followingCover(mosaic, songs))
        val stale = service
        // Fewer than four albums: the first song's picture alone.
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273" + "a".repeat(24),
            PlaylistEditLogic.followingCover(mosaic, listOf(album('a'), album('b'), album('a'))),
        )
        // A picture the owner uploaded stays, and so does any cover when no song has an album picture.
        assertEquals(null, PlaylistEditLogic.followingCover("https://image-cdn-ak.spotifycdn.com/image/ab67706c0000da84" + "f".repeat(24), songs))
        assertEquals(null, PlaylistEditLogic.followingCover(stale, listOf("", "content://local/1")))
        assertTrue(PlaylistEditLogic.isAutomaticCover(""))
    }

    @Test fun localMatchesNeedEveryWordAndIgnoreAccents() {
        fun song(id: String, title: String, artists: String) = AddCandidate(id, title, artists, "", 0, false)
        val pool = listOf(song("1", "Áurea Cósmica", "DJ Angeos"), song("2", "Aura", "Someone"), song("1", "Áurea Cósmica", "DJ Angeos"))
        assertEquals(listOf("1"), PlaylistEditLogic.localMatches("aurea dj", pool).map { it.id })
        assertEquals(listOf("1", "2"), PlaylistEditLogic.localMatches("au", pool).map { it.id })
        assertEquals(emptyList<String>(), PlaylistEditLogic.localMatches("  ", pool).map { it.id })
    }

    @Test fun undoAndRedoWalkThroughTheChanges() {
        val history = EditHistory<List<String>>()
        var now = listOf("a", "b", "c")
        history.record(now); now = listOf("b", "c")
        history.record(now); now = listOf("c", "b")
        now = history.undo(now)!!
        assertEquals(listOf("b", "c"), now)
        assertTrue(history.canRedo)
        now = history.redo(now)!!
        assertEquals(listOf("c", "b"), now)
        now = history.undo(now)!!
        now = history.undo(now)!!
        assertEquals(listOf("a", "b", "c"), now)
        assertFalse(history.canUndo)
        // A new change after an undo drops what could have been redone.
        history.record(now); now = listOf("a")
        assertFalse(history.canRedo)
        assertEquals(null, history.redo(now))
    }
}
