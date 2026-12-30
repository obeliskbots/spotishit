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

import android.os.SystemClock;
import android.util.Log;
import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Runs one FFmpeg command for a saved file and reports whether it succeeded.
 *
 * <p>The command runs asynchronously so that the calling thread can wait at most
 * {@link #TIMEOUT_MS}. When the session does not finish in that time it is cancelled and the
 * call returns false, so a save never waits indefinitely on FFmpeg. The session output is
 * written to the log so a failed run can be diagnosed, and the return code decides the result.
 *
 * <p>A run that hit the time limit is reported separately from a run that finished with an
 * error: {@link #timedOutOnThisThread()} tells the caller on the same thread which of the two
 * happened, so that the repair pass can retry a timed-out file later instead of treating it as
 * unchanged.
 */
final class FfmpegRun {
    private static final String TAG = "SpotishitFfmpeg";
    private static final int LOG_LINES = 40;

    /** The longest time one command may run before it is cancelled. */
    static final long TIMEOUT_MS = 30_000L;

    /** Set by the most recent run on this thread: true when that run was cancelled at the limit. */
    private static final ThreadLocal<Boolean> TIMED_OUT = ThreadLocal.withInitial(() -> false);

    /** How one command ended. */
    enum Outcome {
        /** The session finished and FFmpeg returned a success code. */
        SUCCESS,
        /** The session finished with an error return code. */
        FAILED,
        /** The session did not finish within the time limit and was cancelled. */
        TIMED_OUT;

        /**
         * Classifies a finished or cancelled session. A session that did not finish is a timeout
         * whatever its return code; otherwise the return code decides between success and failure.
         */
        static Outcome classify(boolean finished, boolean success) {
            if (!finished) return TIMED_OUT;
            return success ? SUCCESS : FAILED;
        }
    }

    private FfmpegRun() {
    }

    /**
     * Runs {@code arguments} through FFmpeg and returns true only when FFmpeg reports success
     * within {@link #TIMEOUT_MS}.
     *
     * @param arguments the FFmpeg command line without the leading {@code ffmpeg}
     * @return true when the session finished with a success return code
     */
    static boolean run(String arguments) {
        return run(arguments, TIMEOUT_MS);
    }

    /**
     * Returns true when the most recent {@link #run} on the calling thread was cancelled at its
     * time limit. The flag is cleared by this call.
     */
    static boolean timedOutOnThisThread() {
        boolean value = TIMED_OUT.get();
        TIMED_OUT.set(false);
        return value;
    }

    /**
     * Splits a command line at its spaces. Inside double quotes a space is kept, {@code \"} is a
     * quote and {@code \\} is a backslash. FFmpegKit's own parser keeps those backslashes, so a
     * song called {@code "Heroes"} was tagged with them.
     */
    static String[] split(String command) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        StringBuilder part = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\\' && quote == '"' && i + 1 < command.length()
                    && (command.charAt(i + 1) == '"' || command.charAt(i + 1) == '\\')) {
                part.append(command.charAt(++i));
            } else if (quote == 0 && (c == '"' || c == '\'')) {
                quote = c;
                started = true;
            } else if (c == quote) {
                quote = 0;
                started = true;
            } else if (c == ' ' && quote == 0) {
                if (started) parts.add(part.toString());
                part.setLength(0);
                started = false;
            } else {
                part.append(c);
                started = true;
            }
        }
        if (started) parts.add(part.toString());
        return parts.toArray(new String[0]);
    }

    /**
     * Runs {@code arguments} with the given time limit. See {@link #run(String)}.
     *
     * @param arguments the FFmpeg command line without the leading {@code ffmpeg}
     * @param timeoutMs the longest time to wait for the session, in milliseconds
     * @return true when the session finished with a success return code in time
     */
    static boolean run(String arguments, long timeoutMs) {
        TIMED_OUT.set(false);
        final CountDownLatch finished = new CountDownLatch(1);
        final long started = SystemClock.elapsedRealtime();
        final FFmpegSession session;
        try {
            session = FFmpegKit.executeWithArgumentsAsync(split("-loglevel debug " + arguments), ignored -> finished.countDown());
        } catch (Throwable error) {
            Log.w(TAG, "ffmpeg did not start: " + error.getClass().getSimpleName() + " " + error.getMessage());
            return false;
        }
        boolean done;
        try {
            done = finished.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            done = false;
        }
        long elapsed = SystemClock.elapsedRealtime() - started;
        if (!done) {
            TIMED_OUT.set(true);
            FFmpegKit.cancel(session.getSessionId());
            Log.w(TAG, "ffmpeg timed out after " + timeoutMs + " ms; session cancelled session=" + session.getSessionId());
            return false;
        }
        try {
            ReturnCode code = session.getReturnCode();
            boolean ok = ReturnCode.isSuccess(code);
            String output = session.getOutput();
            Log.i(TAG, "ffmpeg return=" + code + " ok=" + ok + " session=" + session.getSessionId() + " elapsedMs=" + elapsed);
            if (output != null && !output.isEmpty()) {
                String[] lines = output.split("\n");
                int from = Math.max(0, lines.length - LOG_LINES);
                for (int i = from; i < lines.length; i++) {
                    Log.i(TAG, lines[i]);
                }
            }
            if (!ok && session.getFailStackTrace() != null) {
                Log.w(TAG, "ffmpeg failure: " + session.getFailStackTrace());
            }
            return Outcome.classify(true, ok) == Outcome.SUCCESS;
        } catch (Throwable error) {
            Log.w(TAG, "ffmpeg result unavailable: " + error.getClass().getSimpleName() + " " + error.getMessage());
            return false;
        }
    }
}
