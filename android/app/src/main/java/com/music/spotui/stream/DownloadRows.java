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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Download row state for each song, kept in memory for the life of the process.
 *
 * <p>A row moves from idle to downloading when a request begins, and from downloading to saved
 * or failed when the request finishes. Each request receives a token. A completion that carries
 * an older token, for example one that arrives after the row was expired, is ignored, so it
 * cannot clear a newer request. A row that is still downloading after its time limit is moved to
 * failed by {@link #expire(long, long)}, so no row stays in progress indefinitely.
 */
public final class DownloadRows {

    /** The state of one row. */
    public enum State { IDLE, DOWNLOADING, SAVED, FAILED }

    /** Message stored with a row that ran past its time limit. */
    public static final String TIMED_OUT = "Download timed out";

    /** A start time for {@link #begin} that {@link #expire} never counts as too long ago. */
    public static final long UNTIMED = Long.MAX_VALUE;

    private static final class Row {
        final State state;
        final long token;
        final long startedMs;
        final String message;

        Row(State state, long token, long startedMs, String message) {
            this.state = state;
            this.token = token;
            this.startedMs = startedMs;
            this.message = message;
        }
    }

    private final Map<String, Row> rows = new HashMap<>();
    private long nextToken = 1L;

    /**
     * Starts a request for [key]. Returns the token for the request, or 0 when the song is already
     * downloading. A failure message from an earlier attempt is cleared.
     */
    public synchronized long begin(String key, long nowMs) {
        Row current = rows.get(key);
        if (current != null && current.state == State.DOWNLOADING) return 0L;
        long token = nextToken++;
        rows.put(key, new Row(State.DOWNLOADING, token, nowMs, null));
        return token;
    }

    /**
     * Completes the request that holds [token]. Returns false, and changes nothing, when the row is
     * not downloading or the token belongs to another request.
     *
     * @param message a short reason shown with a failed row; ignored for a saved row
     */
    public synchronized boolean finish(String key, long token, boolean saved, String message) {
        Row current = rows.get(key);
        if (current == null || current.state != State.DOWNLOADING || current.token != token) return false;
        State next = saved ? State.SAVED : State.FAILED;
        rows.put(key, new Row(next, token, current.startedMs, saved ? null : message));
        return true;
    }

    /**
     * Notes that the request of [key] is at work until [atMs], so that its time limit counts from
     * then. A request that waits for a source, or whose file is still coming in, is not overdue. One
     * that began as {@link #UNTIMED} stays so.
     */
    public synchronized void atWork(String key, long atMs) {
        Row current = rows.get(key);
        if (current == null || current.state != State.DOWNLOADING || current.startedMs == UNTIMED) return;
        rows.put(key, new Row(State.DOWNLOADING, current.token, atMs, null));
    }

    /** Forgets the row of [key]; the request it held completes without a result. */
    public synchronized void forget(String key) {
        rows.remove(key);
    }

    /** Whether [key] has a request in progress. */
    public synchronized boolean isDownloading(String key) {
        Row current = rows.get(key);
        return current != null && current.state == State.DOWNLOADING;
    }

    /** The state of [key]; IDLE when the row has never been downloaded in this process. */
    public synchronized State state(String key) {
        Row current = rows.get(key);
        return current == null ? State.IDLE : current.state;
    }

    /** The failure message of [key], or null when the row did not fail. */
    public synchronized String message(String key) {
        Row current = rows.get(key);
        return current == null ? null : current.message;
    }

    /**
     * Moves every row that has been downloading for longer than [maxAgeMs] to failed with
     * [TIMED_OUT]. Returns the keys that were changed.
     */
    public synchronized List<String> expire(long nowMs, long maxAgeMs) {
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Row> entry : rows.entrySet()) {
            Row current = entry.getValue();
            if (current.state == State.DOWNLOADING && nowMs - current.startedMs >= maxAgeMs) {
                entry.setValue(new Row(State.FAILED, current.token, current.startedMs, TIMED_OUT));
                changed.add(entry.getKey());
            }
        }
        return changed;
    }

    /**
     * Forgets every row. Called when the process starts, so no row from an earlier run is shown as
     * downloading.
     */
    public synchronized void clear() {
        rows.clear();
    }
}
