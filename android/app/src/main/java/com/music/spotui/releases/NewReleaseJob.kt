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
package com.music.spotui.releases

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The periodic background check for new releases, scheduled by [NewReleases.schedule]. It checks
 * one group of followed artists and finishes; the system runs it again about twelve hours later.
 */
class NewReleaseJob : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!NewReleases.enabled(this)) return false
        // Offline mode, and Data saver on mobile data: the check waits for the next run.
        if (com.music.spotui.net.DataMode.savingNow(this)) return false
        work = scope.launch {
            val failed = runCatching { NewReleases.check(this@NewReleaseJob) }
                .onFailure { Log.w("NewReleases", "check failed: ${it.message}") }
                .isFailure
            jobFinished(params, failed)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}
