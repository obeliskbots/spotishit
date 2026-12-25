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

package com.music.spotui.threads

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that workers keep the order of their tasks and end their threads when idle. */
class WorkersTest {
    @Test
    fun aSingleWorkerRunsItsTasksInOrderOnOneNamedThread() {
        val worker = Workers.single("test-single", Thread.MIN_PRIORITY)
        val seen = CopyOnWriteArrayList<Int>()
        val threads = CopyOnWriteArrayList<Thread>()
        repeat(50) { index ->
            worker.execute {
                seen += index
                threads += Thread.currentThread()
            }
        }
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals((0 until 50).toList(), seen.toList())
        assertEquals(1, threads.toSet().size)
        assertEquals("test-single", threads.first().name)
        assertEquals(Thread.MIN_PRIORITY, threads.first().priority)
        assertTrue(threads.first().isDaemon)
    }

    @Test
    fun anIdleWorkerEndsItsThreadAndStartsANewOneForTheNextTask() {
        val worker = Workers.single("test-idle") as ThreadPoolExecutor
        assertTrue(worker.allowsCoreThreadTimeOut())
        worker.setKeepAliveTime(20, TimeUnit.MILLISECONDS)
        worker.submit {}.get(5, TimeUnit.SECONDS)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (worker.poolSize > 0 && System.nanoTime() < end) Thread.sleep(5)
        assertEquals(0, worker.poolSize)
        assertEquals("again", worker.submit<String> { "again" }.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun aPoolRunsTasksAtTheSameTime() {
        val pool = Workers.pool("test-pool", 2)
        val both = CountDownLatch(2)
        repeat(2) {
            pool.execute {
                both.countDown()
                both.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(both.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun aTimerRunsADelayedTaskAfterItsThreadWasIdleAndDropsCancelledOnes() {
        val timer = Workers.timer("test-timer") as ScheduledThreadPoolExecutor
        assertTrue(timer.allowsCoreThreadTimeOut())
        timer.setKeepAliveTime(10, TimeUnit.MILLISECONDS)
        val ran = CountDownLatch(1)
        timer.schedule({ ran.countDown() }, 100, TimeUnit.MILLISECONDS)
        assertTrue(ran.await(5, TimeUnit.SECONDS))
        val cancelled = timer.schedule({}, 1, TimeUnit.HOURS)
        cancelled.cancel(false)
        assertEquals(0, timer.queue.size)
    }
}
