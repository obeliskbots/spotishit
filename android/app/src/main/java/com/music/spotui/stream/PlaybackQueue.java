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

import android.content.Context;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyPlaybackContext;
import com.music.spotui.play.ListEnd;
import com.music.spotui.play.LocalShuffle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps the songs that were added to the queue by hand apart from the list that plays, and shows
 * both as one queue: the list up to the song that plays, the added songs, then the rest of the
 * list.
 *
 * <p>A player has a {@link Session} here for as long as an added song waits or plays. {@link
 * #SESSIONS} is the lock for all of them.
 */
public final class PlaybackQueue {
    private static final Map<CurrentSongState, Session> SESSIONS = new IdentityHashMap<>();
    private static final AtomicLong TICKETS = new AtomicLong();
    private static final Map<Listener, Boolean> LISTENERS = new WeakHashMap<>();

    private PlaybackQueue() {}

    /** Is told when the songs added by hand change. */
    public interface Listener {
        void changed();
    }

    /** A song added by hand. Its ticket tells it from other copies of the same song. */
    public static final class Entry {
        public final long ticket;
        public volatile SongsModel song;

        Entry(SongsModel song) {
            this.song = song;
            ticket = TICKETS.incrementAndGet();
        }
    }

    /** The song that plays and the songs added by hand that wait, at one moment. */
    public static final class Snapshot {
        public final CurrentSongState state;
        public final SongsModel current;
        public final List<Entry> pending;

        Snapshot(CurrentSongState state, SongsModel current, List<Entry> pending) {
            this.state = state;
            this.current = current;
            this.pending = pending;
        }
    }

    /** The queue of one player while songs added by hand wait or play. */
    private static final class Session {
        final CurrentSongState state;

        /** The list that plays, without the songs added by hand. */
        List<SongsModel> base;

        /** The row of {@link #base} that plays, or that played last while an added song plays. */
        int anchor;

        /** The Spotify context whose order {@link #base} has, or null. */
        SpotifyPlaybackContext context;

        /** The added songs that played since {@link #anchor}. */
        final List<Entry> history = new ArrayList<>();

        /** The added song that plays, or null. */
        Entry current;

        /** The added songs that wait. */
        final ArrayDeque<Entry> pending = new ArrayDeque<>();

        /**
         * The queue as it was published last. Another one means that something else replaced it.
         */
        List<SongsModel> projection;

        Session(CurrentSongState state) {
            this.state = state;
        }

        /** Whether no added song waits or plays. */
        boolean idle() {
            return pending.isEmpty() && current == null;
        }

        /** All added songs in the order of their rows. */
        List<Entry> added() {
            List<Entry> added = new ArrayList<>(history);
            if (current != null) {
                added.add(current);
            }
            added.addAll(pending);
            return added;
        }

        /** The row of the queue where the added songs begin. */
        int split() {
            return Math.max(0, Math.min(base.size(), anchor + 1));
        }

        /** The queue: the list with the added songs in it. */
        List<SongsModel> rows() {
            int split = split();
            List<SongsModel> rows = new ArrayList<>(base.subList(0, split));
            for (Entry entry : added()) {
                rows.add(entry.song);
            }
            rows.addAll(base.subList(split, base.size()));
            return rows;
        }

        /** The row of the queue that is selected. */
        int selectedRow() {
            return current == null ? anchor : split() + history.size();
        }

        /** The row of the queue where the first waiting song plays. */
        int nextRow() {
            return Math.max(0, anchor + history.size() + (current == null ? 1 : 2));
        }

        /** The place of a song among those that wait, or -1. */
        int waiting(long ticket) {
            int place = 0;
            for (Entry entry : pending) {
                if (entry.ticket == ticket) {
                    return place;
                }
                place++;
            }
            return -1;
        }

        void setPending(List<Entry> entries) {
            pending.clear();
            pending.addAll(entries);
        }

        void removeFromList(int row) {
            base.remove(row);
            if (row <= anchor) {
                anchor--;
            }
        }

        /** Removes a row of the queue. Returns false when that is not possible. */
        boolean removeRow(int row) {
            int split = split();
            int addedCount = added().size();
            int firstWaiting = split + addedCount - pending.size();
            if (row >= split && row < split + addedCount) {
                int addedRow = row - split;
                if (addedRow < history.size()) {
                    history.remove(addedRow);
                    return true;
                }
                if (row >= firstWaiting) {
                    List<Entry> kept = new ArrayList<>(pending);
                    kept.remove(row - firstWaiting);
                    setPending(kept);
                    return true;
                }
                // The row that plays cannot be removed.
                return false;
            }
            int listRow = row < split ? row : row - addedCount;
            if (listRow < 0 || listRow >= base.size()) {
                return false;
            }
            removeFromList(listRow);
            return true;
        }

        /** Makes the first waiting song the one that plays. */
        void playNextAdded() {
            if (current != null) {
                history.add(current);
            }
            current = pending.removeFirst();
        }

        /** Plays an added song again that played before: those after it are to come again. */
        void playEarlierAdded(int played) {
            if (current != null) {
                pending.addFirst(current);
            }
            while (history.size() > played + 1) {
                pending.addFirst(history.remove(history.size() - 1));
            }
            current = history.remove(played);
        }
    }

    // ---- Listeners ----

    /** Registers or removes a listener. It is held weakly. */
    public static void listen(Listener listener, boolean add) {
        synchronized (LISTENERS) {
            if (add) {
                LISTENERS.put(listener, true);
            } else {
                LISTENERS.remove(listener);
            }
        }
    }

    private static void changed() {
        List<Listener> listeners;
        synchronized (LISTENERS) {
            listeners = new ArrayList<>(LISTENERS.keySet());
        }
        for (Listener listener : listeners) {
            try {
                listener.changed();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void report(String event, Throwable error) {
        Context context = PlaybackAccounts.context();
        if (context != null) {
            ProtectedDiagnostics.record(context, event + "=" + error.getClass().getSimpleName());
        }
    }

    // ---- The state of the player ----

    /** Returns {@code state}, or the state bound to the player when it is null. */
    private static CurrentSongState orBound(CurrentSongState state) {
        return state != null ? state : SongPlayer.INSTANCE.currentState();
    }

    private static List<SongsModel> queue(CurrentSongState state) {
        return state.getQueue().getValue();
    }

    private static int currentId(CurrentSongState state) {
        return state.getSongId().getValue();
    }

    private static int currentIndex(CurrentSongState state) {
        return state.getSongIndex().getValue();
    }

    /** The first row with the song {@code id}, or -1. */
    private static int at(List<SongsModel> list, int id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getId() == id) {
                return i;
            }
        }
        return -1;
    }

    private static boolean holds(List<SongsModel> list, int row, int id) {
        return row >= 0 && row < list.size() && list.get(row).getId() == id;
    }

    /** The row that plays: the player's own when its song is there, else the first with it. */
    private static int playingRow(CurrentSongState state, List<SongsModel> list) {
        int index = currentIndex(state);
        int id = currentId(state);
        return holds(list, index, id) ? index : at(list, id);
    }

    // ---- Sessions ----

    /** The session of {@code state}, begun or brought up to date with the queue of the player. */
    private static Session session(CurrentSongState state) {
        Session session = SESSIONS.get(state);
        if (session == null) {
            session = new Session(state);
            SESSIONS.put(state, session);
        }
        List<SongsModel> now = queue(state);
        if (session.base == null || now != session.projection) {
            restart(session, now);
        }
        return session;
    }

    /** Takes {@code now} as the list that plays. The songs that wait come right after its song. */
    private static void restart(Session session, List<SongsModel> now) {
        session.base = new ArrayList<>(now);
        LocalShuffle.replacedList(now, session.base);
        session.anchor = playingRow(session.state, session.base);
        session.current = null;
        session.history.clear();
        session.context = session.state.getSpotifyPlaybackContext().getValue();
        session.projection = now;
        if (!session.pending.isEmpty()) {
            project(session);
        }
    }

    /** The session of {@code state}, brought up to date, or null when it has none. */
    private static Session existing(CurrentSongState state) {
        return SESSIONS.get(state) == null ? null : session(state);
    }

    /** The session of {@code state}, or null when no song added by hand is waiting or playing. */
    private static Session synced(CurrentSongState state) {
        if (!active(state)) {
            return null;
        }
        Session session = session(state);
        if (session.idle()) {
            SESSIONS.remove(state);
            return null;
        }
        return session;
    }

    /** Whether a song added by hand is waiting or playing. */
    public static boolean active(CurrentSongState state) {
        synchronized (SESSIONS) {
            Session session = SESSIONS.get(state);
            return session != null && !session.idle();
        }
    }

    /** Ends the session: the list without the songs added by hand is the queue again. */
    private static void end(Session session) {
        SESSIONS.remove(session.state);
        session.state.applyQueueState(session.base, session.context, session.anchor, null, 0);
        LocalShuffle.replacedList(session.base, queue(session.state));
    }

    private static void project(Session session) {
        project(session, null);
    }

    /**
     * Publishes the list with the songs added by hand in it, the selected row and, when not null,
     * the {@code shuffle} flag.
     */
    private static void project(Session session, Boolean shuffle) {
        session.state.applyQueueState(
                session.rows(), null, session.selectedRow(), shuffle, session.pending.size());
        session.projection = queue(session.state);
    }

    private static void endOrProject(Session session) {
        if (session.idle()) {
            end(session);
        } else {
            project(session);
        }
    }

    // ---- The list that plays ----

    /**
     * The list that plays, without the songs added by hand. Shuffle, song radio and Autoplay work
     * on this list, so the songs added by hand stay right after the song playing.
     */
    public static List<SongsModel> list(CurrentSongState state) {
        synchronized (SESSIONS) {
            Session session = synced(state);
            return session == null ? queue(state) : session.base;
        }
    }

    /**
     * The row of {@link #list} that plays, or that played last while a song added by hand plays; -1
     * when there is none.
     */
    public static int row(CurrentSongState state) {
        synchronized (SESSIONS) {
            Session session = synced(state);
            return session == null ? playingRow(state, queue(state)) : session.anchor;
        }
    }

    /** The Spotify context whose order {@link #list} has, or null. */
    public static SpotifyPlaybackContext context(CurrentSongState state) {
        synchronized (SESSIONS) {
            Session session = synced(state);
            return session == null ? state.getSpotifyPlaybackContext().getValue() : session.context;
        }
    }

    /**
     * Replaces {@link #list} by {@code next}, with {@code row} as the row that plays, and sets the
     * {@code shuffle} flag (null leaves it). The session is saved once with all of them.
     */
    public static void setList(
            CurrentSongState state, List<SongsModel> next, SpotifyPlaybackContext context, int row,
            Boolean shuffle) {
        synchronized (SESSIONS) {
            Session session = synced(state);
            if (session == null) {
                state.applyQueueState(next, context, row, shuffle, 0);
                return;
            }
            session.base = new ArrayList<>(next);
            session.context = context;
            session.anchor = row;
            project(session, shuffle);
        }
    }

    /** Adds {@code songs} to the end of {@link #list}, for song radio and Autoplay. */
    public static void extend(CurrentSongState state, List<SongsModel> songs) {
        synchronized (SESSIONS) {
            List<SongsModel> before = list(state);
            List<SongsModel> next = new ArrayList<>(before);
            next.addAll(songs);
            setList(state, next, null, row(state), null);
            LocalShuffle.extended(before, list(state), songs);
        }
    }

    // ---- Songs added by hand ----

    /**
     * Puts {@code songs} before the other songs added by hand, so they play right after the current
     * song. Their other copies leave the queue, so that they play once; with {@code keepPlayed} the
     * copies that played already stay.
     */
    public static void playNext(
            CurrentSongState state, List<SongsModel> songs, boolean keepPlayed) {
        synchronized (SESSIONS) {
            Session session = session(state);
            Set<Integer> ids = new HashSet<>();
            for (SongsModel song : songs) {
                ids.add(song.getId());
            }
            int first = keepPlayed ? session.anchor + 1 : 0;
            for (int row = session.base.size() - 1; row >= first; row--) {
                boolean playing = row == session.anchor && session.current == null;
                if (ids.contains(session.base.get(row).getId()) && !playing) {
                    session.removeFromList(row);
                }
            }
            session.pending.removeIf(entry -> ids.contains(entry.song.getId()));
            for (int i = songs.size() - 1; i >= 0; i--) {
                session.pending.addFirst(new Entry(songs.get(i)));
            }
            project(session);
        }
        changed();
    }

    /** Takes the {@code count} songs after the current one of a restored queue as added by hand. */
    public static void restored(CurrentSongState state, int count) {
        synchronized (SESSIONS) {
            int row = row(state);
            List<SongsModel> now = queue(state);
            if (count <= 0 || row < 0 || row + count >= now.size()) {
                return;
            }
            Session session = session(state);
            List<SongsModel> added = session.base.subList(row + 1, row + 1 + count);
            for (SongsModel song : added) {
                session.pending.addLast(new Entry(song));
            }
            added.clear();
            project(session);
        }
        changed();
    }

    /** Adds a song behind the others added by hand. Returns whether it was added. */
    public static boolean enqueue(CurrentSongState owner, SongsModel song) {
        boolean accepted = false;
        try {
            if (song == null) {
                return false;
            }
            CurrentSongState state = orBound(owner);
            if (state == null) {
                return false;
            }
            append(state, Collections.singletonList(song));
            accepted = true;
            if (PlaybackAccounts.context() != null) {
                PlaybackQueueUi.added();
            }
        } catch (Throwable error) {
            report("Queue add failed", error);
        }
        if (accepted) {
            changed();
        }
        return accepted;
    }

    /**
     * Adds {@code songs} to the end of the hand-added queue in one step, for Add to queue on a
     * whole playlist, album or Liked Songs. Returns how many songs were added. The queue is rebuilt
     * once, and no per-song notice is shown; the caller reports the result.
     */
    public static int enqueueAll(CurrentSongState owner, List<SongsModel> songs) {
        int added = 0;
        try {
            if (songs == null || songs.isEmpty()) {
                return 0;
            }
            CurrentSongState state = orBound(owner);
            if (state == null) {
                return 0;
            }
            added = append(state, songs);
        } catch (Throwable error) {
            report("Queue add all failed", error);
        }
        if (added > 0) {
            changed();
        }
        return added;
    }

    /**
     * Adds songs behind those that wait. When the queue cannot be published, none of them stays.
     */
    private static int append(CurrentSongState state, List<SongsModel> songs) {
        synchronized (SESSIONS) {
            Session session = session(state);
            int before = session.pending.size();
            for (SongsModel song : songs) {
                if (song != null) {
                    session.pending.addLast(new Entry(song));
                }
            }
            int added = session.pending.size() - before;
            try {
                project(session);
            } catch (Throwable error) {
                while (session.pending.size() > before) {
                    session.pending.removeLast();
                }
                throw error;
            }
            return added;
        }
    }

    /** The song that plays and the added songs that wait, for the queue on screen. */
    public static Snapshot snapshot(CurrentSongState owner) {
        try {
            CurrentSongState state = orBound(owner);
            if (state == null) {
                return new Snapshot(null, null, new ArrayList<>());
            }
            synchronized (SESSIONS) {
                Session session = existing(state);
                List<SongsModel> songs = queue(state);
                int row = playingRow(state, songs);
                return new Snapshot(
                        state, row < 0 ? null : songs.get(row),
                        session == null ? new ArrayList<>() : new ArrayList<>(session.pending));
            }
        } catch (Throwable ignored) {
            return new Snapshot(null, null, new ArrayList<>());
        }
    }

    /** Moves a waiting song to the place {@code to} among those that wait. */
    public static boolean moveManual(long ticket, int to) {
        try {
            CurrentSongState state = SongPlayer.INSTANCE.currentState();
            synchronized (SESSIONS) {
                Session session = existing(state);
                int from = session == null ? -1 : session.waiting(ticket);
                if (from < 0 || to < 0 || to >= session.pending.size()) {
                    return false;
                }
                List<Entry> entries = new ArrayList<>(session.pending);
                entries.add(to, entries.remove(from));
                session.setPending(entries);
                project(session);
            }
            changed();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Removes a waiting song. */
    public static boolean removeManual(long ticket) {
        try {
            CurrentSongState state = SongPlayer.INSTANCE.currentState();
            synchronized (SESSIONS) {
                Session session = existing(state);
                if (session == null || !session.pending.removeIf(entry -> entry.ticket == ticket)) {
                    return false;
                }
                endOrProject(session);
                changed();
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Removes the first waiting copy of {@code song}. */
    public static boolean remove(CurrentSongState owner, SongsModel song) {
        try {
            CurrentSongState state = orBound(owner);
            synchronized (SESSIONS) {
                Session session = SESSIONS.get(state);
                if (session == null) {
                    return false;
                }
                for (Entry entry : session.pending) {
                    if (entry.song.getId() == song.getId()) {
                        session.pending.remove(entry);
                        endOrProject(session);
                        changed();
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void clearManual() {
        clearManual(null);
    }

    /** Clear queue for the playback state of {@code owner} (the bound state when null). */
    public static void clearManual(CurrentSongState owner) {
        try {
            CurrentSongState state = orBound(owner);
            synchronized (SESSIONS) {
                Session session = existing(state);
                if (session == null) {
                    return;
                }
                session.pending.clear();
                endOrProject(session);
            }
            changed();
        } catch (Throwable ignored) {
        }
    }

    /** Plays a waiting song now; those before it leave the queue. */
    public static boolean playManual(long ticket) {
        try {
            CurrentSongState state = SongPlayer.INSTANCE.currentState();
            synchronized (SESSIONS) {
                Session session = existing(state);
                int skip = session == null ? -1 : session.waiting(ticket);
                if (skip < 0) {
                    return false;
                }
                for (int i = 0; i < skip; i++) {
                    session.pending.removeFirst();
                }
                project(session);
                boolean started = next(state, PlaybackAccounts.context());
                // A hand-added row the listener tapped is a choice, so a pick that is still
                // loading its list does not replace it. Automatic advance is not counted.
                if (started) {
                    state.noteUserSelection();
                }
                return started;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- Rows of the queue ----

    /**
     * Moves the row {@code from} of the queue to {@code to} while songs added by hand wait. Both
     * rows belong to the part of the list after those songs. Returns true when the queue changed.
     */
    public static boolean move(CurrentSongState owner, int from, int to) {
        try {
            CurrentSongState state = orBound(owner);
            synchronized (SESSIONS) {
                Session session = synced(state);
                if (session == null) {
                    return false;
                }
                int added = session.added().size();
                int source = from - added;
                int target = to - added;
                if (source <= session.anchor
                        || target <= session.anchor
                        || source >= session.base.size()
                        || target >= session.base.size()) {
                    return false;
                }
                session.base.add(target, session.base.remove(source));
                project(session);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Removes the row {@code position} when it holds {@code song} and does not play. */
    public static boolean removeAt(CurrentSongState owner, SongsModel song, int position) {
        try {
            CurrentSongState state = orBound(owner);
            synchronized (SESSIONS) {
                List<SongsModel> now = queue(state);
                int current = currentIndex(state);
                if (position == current || !holds(now, position, song.getId())) {
                    return false;
                }
                Session session = existing(state);
                if (session == null) {
                    List<SongsModel> songs = new ArrayList<>(now);
                    songs.remove(position);
                    state.applyQueueState(
                            songs, state.getSpotifyPlaybackContext().getValue(),
                            Math.max(0, position < current ? current - 1 : current), null, 0);
                    LocalShuffle.replacedList(now, queue(state));
                } else if (session.removeRow(position)) {
                    endOrProject(session);
                } else {
                    return false;
                }
                changed();
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- What happens in the player ----

    /**
     * Takes a metadata-only replacement of the queue this class projected, such as a filled cover
     * or duration: the same songs at the same places, some of them in new copies. The session keeps
     * its membership and points at the new list, so the next rebuild does not take the projected
     * list as a new base and add the hand-added songs a second time. When the list still has the
     * projected layout, each new copy replaces the stored entry at its own place, so two copies of
     * one song can carry different details (such as the date each was added); a list with another
     * layout is matched by song id.
     */
    public static void replacedList(
            CurrentSongState state, List<SongsModel> before, List<SongsModel> after) {
        if (state == null
                || before == null
                || after == null
                || before == after
                || before.size() != after.size()) {
            return;
        }
        synchronized (SESSIONS) {
            try {
                Session session = SESSIONS.get(state);
                if (session == null || session.projection != before) {
                    return;
                }
                if (!replacedInPlace(session, before, after)) {
                    replacedById(session, before, after);
                }
                session.projection = after;
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Replaces session entries row by row when {@code before} has the layout of {@link
     * Session#rows}. Returns false, with nothing changed, when the sizes or the song ids do not
     * match that layout.
     */
    private static boolean replacedInPlace(
            Session session, List<SongsModel> before, List<SongsModel> after) {
        List<SongsModel> rows = session.rows();
        if (rows.size() != before.size()) {
            return false;
        }
        for (int row = 0; row < rows.size(); row++) {
            int id = before.get(row).getId();
            if (rows.get(row).getId() != id || after.get(row).getId() != id) {
                return false;
            }
        }
        int split = session.split();
        List<Entry> added = session.added();
        for (int row = 0; row < rows.size(); row++) {
            SongsModel copy = after.get(row);
            if (copy == before.get(row)) {
                continue;
            }
            if (row < split) {
                session.base.set(row, copy);
            } else if (row < split + added.size()) {
                added.get(row - split).song = copy;
            } else {
                session.base.set(row - added.size(), copy);
            }
        }
        return true;
    }

    private static void replacedById(
            Session session, List<SongsModel> before, List<SongsModel> after) {
        Map<Integer, SongsModel> copies = new HashMap<>();
        for (int i = 0; i < after.size(); i++) {
            if (before.get(i) != after.get(i)) {
                copies.put(after.get(i).getId(), after.get(i));
            }
        }
        for (int i = 0; i < session.base.size(); i++) {
            SongsModel copy = copies.get(session.base.get(i).getId());
            if (copy != null) {
                session.base.set(i, copy);
            }
        }
        for (Entry entry : session.added()) {
            SongsModel copy = copies.get(entry.song.getId());
            if (copy != null) {
                entry.song = copy;
            }
        }
    }

    /** Follows the player to the song it started: an added one, or one of the list. */
    public static void started(CurrentSongState state, int songId) {
        synchronized (SESSIONS) {
            try {
                Session session = existing(state);
                if (session == null) {
                    return;
                }
                int index = currentIndex(state);
                if (!session.pending.isEmpty()
                        && session.pending.peekFirst().song.getId() == songId
                        && index == session.nextRow()) {
                    session.playNextAdded();
                    project(session);
                    changed();
                    return;
                }
                int played = index - session.anchor - 1;
                if (session.current != null
                        && session.current.song.getId() == songId
                        && played == session.history.size()) {
                    return;
                }
                if (played >= 0
                        && played < session.history.size()
                        && session.history.get(played).song.getId() == songId) {
                    session.playEarlierAdded(played);
                    project(session);
                    changed();
                    return;
                }
                startedInList(session, songId, index);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void startedInList(Session session, int songId, int index) {
        int row = index > session.anchor ? index - session.added().size() : index;
        if (!holds(session.base, row, songId)) {
            row = at(session.base, songId);
        }
        if (row < 0) {
            return;
        }
        session.anchor = row;
        session.current = null;
        session.history.clear();
        endOrProject(session);
    }

    // ---- The next song ----

    /**
     * Plays the next song for the player. Returns false when the list should go on by itself. With
     * {@code expected} it is an automatic advance, which counts only while that song plays.
     */
    public static boolean advance(
            CurrentSongState state, Context context, boolean forward, Integer expected) {
        PlaybackTransitionGuard.refresh(context);
        if (!forward || expected != null && currentId(state) != expected) {
            return false;
        }
        return next(state, context, expected != null);
    }

    /**
     * Plays the next queued row, or the next playable row of the base queue. The row now playing
     * may be chosen again.
     */
    public static boolean next(CurrentSongState state, Context context) {
        return next(state, context, false);
    }

    /**
     * Plays the next queued row. When {@code automatic} is true, the base row that is playing is
     * never chosen, so an automatic advance over unavailable rows stops instead of replaying the
     * row that ended.
     */
    public static boolean next(CurrentSongState state, Context context, boolean automatic) {
        if (context != null) {
            PlaybackTransitionGuard.refresh(context);
        }
        try {
            if (SongPlayer.INSTANCE.isCrossfadeActive()) {
                return false;
            }
            synchronized (SESSIONS) {
                Session session = synced(state);
                if (session == null) {
                    return false;
                }
                while (!session.pending.isEmpty()
                        && !PlaybackTransitionGuard.playable(session.pending.peekFirst().song)) {
                    session.pending.pollFirst();
                }
                if (!session.pending.isEmpty()) {
                    play(state, context, session.pending.peekFirst().song, session.nextRow());
                    return true;
                }
                if (session.base.isEmpty()) {
                    SESSIONS.remove(state);
                    return false;
                }
                return backToList(session, context, automatic);
            }
        } catch (Throwable error) {
            report("Queue next failed", error);
            return false;
        }
    }

    /**
     * Ends the session after its last added song and goes on in the list. Placeholder rows are
     * passed over; when no row in the list can play, nothing is started. A row at or before the
     * anchor means the list has ended: it starts again only with Repeat list on. Otherwise {@link
     * ListEnd} continues with Autoplay or, for an automatic advance, stops with the first row
     * selected; a Next the listener pressed plays the first row.
     */
    private static boolean backToList(Session session, Context context, boolean automatic) {
        CurrentSongState state = session.state;
        List<SongsModel> base = session.base;
        int anchor = session.anchor;
        end(session);
        int index = nextPlayable(base, anchor, automatic);
        if (index < 0) {
            return false;
        }
        if (index <= anchor
                && context != null
                && !state.getRepeatList()
                && ListEnd.reachedEnd(state, context, automatic)) {
            return true;
        }
        play(state, context, base.get(index), index);
        return true;
    }

    /**
     * Returns the index of the first playable row after {@code anchor}, wrapping at the end of the
     * list, or -1 when no row in the list is playable. With {@code excludeAnchor} the anchor row
     * itself is never returned.
     */
    static int nextPlayable(List<SongsModel> base, int anchor, boolean excludeAnchor) {
        int size = base.size();
        for (int step = 1; step <= size; step++) {
            int index = (anchor + step) % size;
            if (excludeAnchor && index == anchor) {
                continue;
            }
            if (PlaybackTransitionGuard.playable(base.get(index))) {
                return index;
            }
        }
        return -1;
    }

    private static void play(
            CurrentSongState state, Context context, SongsModel song, int position) {
        state.updateSongState(
                song.getCoverUri(), song.getTitle(), song.getSinger(), true, song.getId(), position,
                song.getAlbum());
        SongPlayer.INSTANCE.playSong(song.getUrl(), context);
    }
}
