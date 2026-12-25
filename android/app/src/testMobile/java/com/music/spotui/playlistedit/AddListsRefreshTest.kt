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

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.additions.Addition
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A refresh of the suggestions brings other songs, also when a search interrupts it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddListsRefreshTest {
    private val context = RuntimeEnvironment.getApplication()
    /** A playlist of its own for each test, because the first suggestions are kept for the next visit. */
    private val target = PlaylistEdit.Target("refreshed${System.nanoTime()}", "Winter", "", "", listOf("held"))
    private val added = AddedSongs(context, target, mutableStateOf(emptyList<Addition>()))

    /** The songs each request was to leave out, and what is answered to it; null is a request that is interrupted. */
    private val left = ArrayList<Set<String>>()
    private val answers = ArrayDeque<Result<List<AddCandidate>>?>()
    private val lists = AddLists(context, target) { _, _, exclude, _ ->
        left += exclude
        answers.removeFirst() ?: awaitCancellation()
    }

    private fun songs(vararg ids: String) = Result.success(ids.map { AddCandidate(it, it, "", "", 0, false) })

    @Test
    fun theSongsShownBeforeStayLeftOut() = runBlocking {
        answers += listOf(songs("one", "two"), null, songs("three"))
        lists.suggest(added)
        lists.suggestions.attempt++
        val interrupted = launch(start = CoroutineStart.UNDISPATCHED) { lists.suggest(added) }
        interrupted.cancelAndJoin()
        lists.suggest(added)
        assertEquals(listOf(setOf("held"), setOf("held", "one", "two"), setOf("held", "one", "two")), left)
        assertEquals(listOf("three"), lists.suggestions.songs.map { it.id })
    }

    @Test
    fun aFailedRefreshStillKnowsThem() = runBlocking {
        answers += listOf(songs("one"), Result.failure(IllegalStateException()), songs("two"), songs("three"))
        lists.suggest(added)
        repeat(3) {
            lists.suggestions.attempt++
            lists.suggest(added)
        }
        assertEquals(listOf(setOf("held"), setOf("held", "one"), setOf("held", "one"), setOf("held", "two")), left)
    }
}
