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
package com.music.spotui.lyrics

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.music.spotui.BuildConfig
import com.music.spotui.ui.IdleCollect
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** When a page that is shown gives back what it no longer uses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdleCollectTest {
    private val page = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private val scope = MainScope()
    private val releases = AtomicInteger()
    private var song by mutableIntStateOf(1)
    private val before = HashMap<String, Any?>()

    private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }

    @Before
    fun setUp() {
        assumeFalse(BuildConfig.IS_TV)
        for (name in listOf("visible", "interactive")) {
            before[name] = field(SpicyPerformance::class.java, name).get(null)
            field(SpicyPerformance::class.java, name).setBoolean(null, true)
        }
        field(BackgroundMemory::class.java, "application").set(null, RuntimeEnvironment.getApplication())
        (field(BackgroundMemory::class.java, "RUNNING").get(null) as AtomicBoolean).set(false)
        field(IdleCollect::class.java, "releasedAt").setLong(null, 0L)
        BackgroundMemory.idleNativeForTest = object : BackgroundMemory.IdleNative {
            override fun purge() = 0
            override fun dropClean(files: Int): Long = releases.incrementAndGet().toLong()
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        BackgroundMemory.idleNativeForTest = null
        field(BackgroundMemory::class.java, "application").set(null, null)
        before.forEach { (name, value) -> field(SpicyPerformance::class.java, name).set(null, value) }
    }

    /** Lets [seconds] go by on the main thread, and the worker of a release finish. */
    private fun pass(seconds: Int) = repeat(seconds) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        Thread.sleep(10)
    }

    /** The start of a song read back what the page had given up, and it stayed as long as the page was open. */
    @Test
    fun aPageThatStaysOpenIsReleasedAgainForTheNextSong() {
        scope.launch { IdleCollect.afterSettle(RuntimeEnvironment.getApplication(), page) { song } }
        pass(10)
        assertEquals("the page has not settled", 0, releases.get())
        pass(10)
        assertEquals(1, releases.get())
        pass(200)
        assertEquals("nothing is repeated for the same song", 1, releases.get())
        song = 2
        pass(10)
        assertEquals("the song has just begun", 1, releases.get())
        pass(10)
        assertEquals(2, releases.get())
        song = 3
        pass(30)
        assertEquals("not twice in a minute", 2, releases.get())
        pass(40)
        assertEquals(3, releases.get())
    }

    @Test
    fun aHiddenPageIsLeftAlone() {
        scope.launch { IdleCollect.afterSettle(RuntimeEnvironment.getApplication(), page) { song } }
        pass(20)
        page.lifecycle.currentState = Lifecycle.State.CREATED
        song = 2
        pass(120)
        assertEquals(1, releases.get())
    }
}
