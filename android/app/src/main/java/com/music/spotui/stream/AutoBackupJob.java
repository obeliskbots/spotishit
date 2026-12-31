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

package com.music.spotui.stream;

import android.app.job.JobParameters;
import android.app.job.JobService;

/**
 * The daily job scheduled by {@link AutoBackup#schedule}. It writes the settings backup to the
 * chosen file when the settings changed, and asks to run again later when the write failed.
 */
public final class AutoBackupJob extends JobService {
    private Thread active;
    private JobParameters owner;

    @Override public synchronized boolean onStartJob(JobParameters params) {
        if (!AutoBackup.enabled(this)) return false;
        if (active != null) {
            active.interrupt();
            if (owner != null && owner != params) jobFinished(owner, false);
        }
        owner = params;
        active = new Thread(() -> {
            boolean retry = true;
            try {
                retry = AutoBackup.write(this, false) == AutoBackup.Result.FAILED;
            } finally {
                synchronized (AutoBackupJob.this) {
                    if (active == Thread.currentThread() && owner == params) {
                        active = null;
                        owner = null;
                        jobFinished(params, retry);
                    }
                }
            }
        }, "spotishit-backup-job");
        try {
            active.start();
        } catch (RuntimeException refused) {
            active = null;
            owner = null;
            jobFinished(params, true);
        }
        return true;
    }

    @Override public synchronized boolean onStopJob(JobParameters params) {
        if (owner != null && owner.getJobId() == params.getJobId() && active != null) {
            active.interrupt();
            active = null;
            owner = null;
        }
        return true;
    }
}
