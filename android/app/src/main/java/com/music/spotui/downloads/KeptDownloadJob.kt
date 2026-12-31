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
package com.music.spotui.downloads

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The periodic pass that downloads new songs in kept lists, scheduled by
 * [KeptDownloadSync.schedule]. A pass downloads up to [KeptDownloadSync.SONGS_PER_RUN] songs and
 * finishes; when the system stops it early, the remaining songs wait for the next pass.
 */
class KeptDownloadJob : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    private var owner: JobParameters? = null

    private fun stopRun() {
        owner = null
        work?.cancel()
        work = null
    }

    override fun onStartJob(params: JobParameters): Boolean {
        stopRun()
        if (!KeptDownloads.enabled(this) || KeptDownloads.all(this).isEmpty()) return false
        owner = params
        work = scope.launch {
            var retry = true
            try {
                KeptDownloadSync.sync(this@KeptDownloadJob)
                retry = false
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                Log.w("KeptDownloads", "pass failed: ${failure.message}")
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (owner === params) {
                        owner = null
                        work = null
                        jobFinished(params, retry)
                    }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (owner?.jobId == params.jobId) stopRun()
        return true
    }

    override fun onDestroy() {
        stopRun()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}
