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

package com.music.spotui.lyrics;

import android.content.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One lookup of a lyrics cache key and the callbacks that wait for it. {@link #answered} holds the
 * callbacks that already hold this lookup's starting lyrics as a complete saved copy, so an
 * unchanged end does not answer them twice. Every other callback, including one that saw only an
 * incomplete copy, is answered at the end.
 */
final class LyricsLookup {
    /**
     * The one lookup running for each lyrics cache key, with the callbacks waiting for it. A key
     * never has two lookups running at once: a request that must not join the running one waits for
     * the lookup queued after it ({@link #next}). Guarded by itself.
     */
    static final Map<String, LyricsLookup> PENDING = new HashMap<String, LyricsLookup>();

    final Request request;
    final List<SpicyData.Callback> waiters = new ArrayList<SpicyData.Callback>();
    final Set<SpicyData.Callback> answered =
            Collections.newSetFromMap(new IdentityHashMap<SpicyData.Callback, Boolean>());

    /**
     * When the lookup started, on the {@link SpicyData#stamp} clock; {@link Long#MAX_VALUE} while
     * it waits to start. Guarded by {@link #PENDING}.
     */
    long startedAt = Long.MAX_VALUE;

    /**
     * The same moment on the clock that counts since the phone was switched on, which tells how
     * long ago it was also after the time of day was set back. Guarded by {@link #PENDING}.
     */
    long startedElapsed;

    /**
     * Whether a request for a saved file waits for this lookup, so extensions may be started
     * (read at the extension step). Guarded by {@link #PENDING}.
     */
    boolean saving;

    /**
     * Whether the extension step has begun without permission to start extensions. Guarded by
     * {@link #PENDING}.
     */
    boolean withoutStarting;

    /**
     * The lookup that runs after this one, for requests this one cannot answer. Guarded by
     * {@link #PENDING}.
     */
    LyricsLookup next;

    LyricsLookup(Request request) {
        this.request = request;
    }

    /** Adds a waiting callback. Holds {@link #PENDING}. */
    void add(SpicyData.Callback callback, boolean saving) {
        if (saving) this.saving = true;
        if (callback != null) waiters.add(callback);
    }

    /**
     * The callbacks to answer when the lookup ends: all of them when the lyrics changed, else
     * those not answered yet.
     */
    List<SpicyData.Callback> toAnswer(boolean changed) {
        synchronized (PENDING) {
            List<SpicyData.Callback> out = new ArrayList<SpicyData.Callback>();
            for (SpicyData.Callback listener : waiters) {
                if (changed || !answered.contains(listener)) out.add(listener);
            }
            return out;
        }
    }

    /**
     * Adds {@code callback} to the lookup of {@code request}'s key and returns a new lookup the
     * caller must start, or null when the callback waits for one that is running or queued. A
     * request joins the running lookup unless that lookup started before Try again, or its
     * extension step began without starting extensions while this request may start them (a saved
     * file, or the app in front); then it waits for the lookup queued after it, which starts when
     * the running one ends. So one key never has two lookups running at once. {@code previewed} is
     * true when the callback was given the current lyrics as a complete saved copy; that counts as
     * an answer only from the running lookup, which started from those lyrics. A queued lookup
     * starts from whatever the running one leaves, which the callback has not seen.
     */
    static LyricsLookup join(
            Request request, SpicyData.Callback callback, boolean previewed, boolean saving) {
        boolean front = SpicyData.sources.front();
        synchronized (PENDING) {
            LyricsLookup running = PENDING.get(request.key);
            if (running == null) {
                LyricsLookup lookup = new LyricsLookup(request);
                lookup.add(callback, saving);
                if (previewed && callback != null) lookup.answered.add(callback);
                PENDING.put(request.key, lookup);
                return lookup;
            }
            LyricsLookup target = running;
            while (target.startedAt < SpicyData.retriedAt()
                    || target.withoutStarting && (saving || front)) {
                if (target.next == null) target.next = new LyricsLookup(request);
                target = target.next;
            }
            target.add(callback, saving);
            if (previewed && callback != null && target == running) running.answered.add(callback);
            return null;
        }
    }

    /**
     * Ends {@code lookup}: removes it, puts the lookup queued after it in its place, and returns
     * the callbacks to answer (see {@link #toAnswer}). The caller starts {@link #next}.
     */
    static List<SpicyData.Callback> finish(LyricsLookup lookup, boolean changed) {
        synchronized (PENDING) {
            if (PENDING.get(lookup.request.key) == lookup) {
                if (lookup.next != null) {
                    PENDING.put(lookup.request.key, lookup.next);
                } else {
                    PENDING.remove(lookup.request.key);
                }
            }
            return lookup.toAnswer(changed);
        }
    }

    /**
     * What one request asked for. A lookup queued after another of the same key uses the request
     * that queued it.
     */
    static final class Request {
        final Context context;
        final String spotifyId;
        final String title;
        final String artist;
        final String album;
        final String songUrl;
        final String key;
        final long duration;
        final long lookupDuration;

        Request(
                Context context, String spotifyId, String title, String artist, String album,
                long duration, long lookupDuration, String songUrl, String key) {
            this.context = context;
            this.spotifyId = spotifyId;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.duration = duration;
            this.lookupDuration = lookupDuration;
            this.songUrl = songUrl;
            this.key = key;
        }
    }
}
