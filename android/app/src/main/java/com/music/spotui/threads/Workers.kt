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

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Named background workers whose threads end when they have nothing to do.
 *
 * The executors of [java.util.concurrent.Executors] keep a thread for as long as the app runs, even
 * for work that happens once a day. Spotishit has several dozen such workers, and every waiting
 * thread keeps its stack in memory. These workers behave the same (tasks run in order on a
 * [single] worker, and a new thread starts when a task arrives), but an idle thread ends after
 * [IDLE_SECONDS].
 */
object Workers {
    private const val IDLE_SECONDS = 10L

    /** Longer for timers: a waiting timer thread wakes at this interval to look at its queue. */
    private const val IDLE_TIMER_SECONDS = 30L

    /** A worker that runs its tasks one at a time, in the order they were given. */
    @JvmStatic
    @JvmOverloads
    fun single(name: String, priority: Int = Thread.NORM_PRIORITY): ExecutorService = pool(name, 1, priority)

    /** A worker for long computations, which runs one task at a time at Android's background priority. */
    @JvmStatic
    fun background(name: String): ExecutorService = idle(1) { task ->
        named(name, Thread.NORM_PRIORITY) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }
    }

    /** A worker that runs up to [threads] tasks at the same time. */
    @JvmStatic
    @JvmOverloads
    fun pool(name: String, threads: Int, priority: Int = Thread.NORM_PRIORITY): ExecutorService =
        idle(threads) { task -> named(name, priority, task) }

    /** A worker for delayed and repeated tasks. A cancelled task leaves the queue at once. */
    @JvmStatic
    @JvmOverloads
    fun timer(name: String, priority: Int = Thread.NORM_PRIORITY): ScheduledExecutorService =
        ScheduledThreadPoolExecutor(1) { task -> named(name, priority, task) }.apply {
            removeOnCancelPolicy = true
            setKeepAliveTime(IDLE_TIMER_SECONDS, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

    private fun idle(threads: Int, factory: ThreadFactory) =
        ThreadPoolExecutor(threads, threads, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue(), factory).apply {
            allowCoreThreadTimeOut(true)
        }

    private fun named(name: String, priority: Int, task: Runnable) = Thread(task, name).apply {
        isDaemon = true
        this.priority = priority
    }
}
