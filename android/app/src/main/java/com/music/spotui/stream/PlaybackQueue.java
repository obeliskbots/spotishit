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
import android.widget.Toast;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Framework component for playback queue. */
public final class PlaybackQueue {
    private static final Map<Object, Session> SESSIONS = new IdentityHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong TICKETS = new java.util.concurrent.atomic.AtomicLong();
    private static final Map<Listener, Boolean> LISTENERS = new java.util.WeakHashMap<>();
    public interface Listener { void changed(); }
    public static final class Entry {
        public final long ticket;
        public volatile Object song;
        Entry(Object song) { this.song = song; ticket = TICKETS.incrementAndGet(); }
    }
    public static final class Snapshot {
        public final Object state;
        public final Object current;
        public final List<Entry> pending;
        Snapshot(Object state, Object current, List<Entry> pending) { this.state = state; this.current = current; this.pending = pending; }
    }
    /** Records a queue removal so it can be undone. */
    public static final class Removal {
        final Object state;
        final int playingId;
        final int playingIndex;
        final Entry entry;
        final int at;
        Removal(Object state, int playingId, int playingIndex, Entry entry, int at) { this.state = state; this.playingId = playingId; this.playingIndex = playingIndex; this.entry = entry; this.at = at; }
    }
    public static void listen(Listener listener, boolean add) { synchronized (LISTENERS) { if (add) { LISTENERS.put(listener, true); } else { LISTENERS.remove(listener); } } }
    private static void changed() { List<Listener> list; synchronized (LISTENERS) { list = new ArrayList<>(LISTENERS.keySet()); } for (Listener listener : list) { try { listener.changed(); } catch (Throwable ignored) { } } }
    private PlaybackQueue() { }
    private static final class Session {
        final Object state;
        final ArrayDeque<Entry> pending = new ArrayDeque<>();
        List<Object> base;
        List<Object> projection;
        Object context;
        Entry current;
        final List<Entry> history = new ArrayList<>();
        int anchor;
        Session(Object state) { this.state = state; }
    }
    /**
     * Returns the playback state that [owner] stands for: the bound state of the player for null,
     * the owner itself when it is a state, or the state a view model holds. The state, its queue and
     * the songs are compiled into the app, so they are read with direct calls; another owner type
     * is still read by name. Queue screens call this on every refresh.
     */
    static Object state(Object owner) throws Exception {
        if (owner == null) { return PlaybackReflect.field(com.music.spotui.di.SongPlayer.class, "boundState"); }
        if (owner instanceof CurrentSongState) { return owner; }
        try { PlaybackReflect.method(owner.getClass(), "getSongId", 0); return owner; }
        catch (NoSuchMethodException error) { return PlaybackReflect.field(owner, "currentSongState"); }
    }
    @SuppressWarnings("unchecked")
    private static List<Object> queue(Object state) throws Exception {
        if (state instanceof CurrentSongState) { return (List<Object>) (List<?>) ((CurrentSongState) state).getQueue().getValue(); }
        return (List<Object>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue"));
    }
    private static int id(Object song) throws Exception {
        if (song instanceof SongsModel) { return ((SongsModel) song).getId(); }
        return ((Number) PlaybackReflect.call(song, "getId")).intValue();
    }
    private static int currentId(Object state) throws Exception {
        if (state instanceof CurrentSongState) { return ((CurrentSongState) state).getSongId().getValue(); }
        return ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue();
    }
    private static int at(List<Object> list, int id) throws Exception { for (int i = 0; i < list.size(); i++) { if (id(list.get(i)) == id) { return i; } } return -1; }
    private static Session session(Object state) throws Exception {
        Session value = SESSIONS.get(state);
        if (value == null) { value = new Session(state); SESSIONS.put(state, value); }
        List<Object> now = queue(state);
        if (value.base == null || now != value.projection) {
            value.base = new ArrayList<>(now); value.anchor = at(value.base, currentId(state));
            int index = currentIndex(state);
            if (index >= 0 && index < value.base.size() && id(value.base.get(index)) == currentId(state)) { value.anchor = index; } value.current = null; value.history.clear();
            value.context = PlaybackReflect.value(PlaybackReflect.call(state, "getSpotifyPlaybackContext"));
            value.projection = now; if (!value.pending.isEmpty()) { project(value); }
        }
        return value;
    }
    private static void project(Session value) throws Exception {
        List<Object> next = new ArrayList<>(); int split = Math.max(0, Math.min(value.base.size(), value.anchor + 1));
        next.addAll(value.base.subList(0, split));
        for (Entry entry : value.history) { next.add(entry.song); }
        if (value.current != null) { next.add(value.current.song); }
        for (Entry entry : value.pending) { next.add(entry.song); } next.addAll(value.base.subList(split, value.base.size()));
        PlaybackReflect.call(value.state, "updateQueue", next, null); value.projection = queue(value.state);
    }
    public static boolean enqueue(Object owner, Object song) {
        boolean accepted = false;
        try {
            if (song == null) { return false; }
            Object state = state(owner); if (state == null) { return false; }
            synchronized (SESSIONS) { Session value = session(state); value.pending.addLast(new Entry(song)); try { project(value); accepted = true; } catch (Throwable error) { value.pending.removeLast(); throw error; } }
            Context context = PlaybackAccounts.context(); if (context != null) { PlaybackQueueUi.added(); }
        } catch (Throwable error) { Context context = PlaybackAccounts.context(); if (context != null) { ProtectedDiagnostics.record(context, "Queue add failed=" + error.getClass().getSimpleName()); } }
        if (accepted) { changed(); }
        return accepted;
    }
    /**
     * Adds [songs] to the end of the hand-added queue in one step, for Add to queue on a whole
     * playlist, album or Liked Songs. Returns how many songs were added. The queue is rebuilt
     * once, and no per-song notice is shown; the caller reports the result.
     */
    public static int enqueueAll(Object owner, List<?> songs) {
        int added = 0;
        try {
            if (songs == null || songs.isEmpty()) { return 0; }
            Object state = state(owner); if (state == null) { return 0; }
            synchronized (SESSIONS) {
                Session value = session(state); int before = value.pending.size();
                for (Object song : songs) { if (song != null) { value.pending.addLast(new Entry(song)); added++; } }
                try { project(value); } catch (Throwable error) { while (value.pending.size() > before) { value.pending.removeLast(); } added = 0; throw error; }
            }
        } catch (Throwable error) { Context context = PlaybackAccounts.context(); if (context != null) { ProtectedDiagnostics.record(context, "Queue add all failed=" + error.getClass().getSimpleName()); } }
        if (added > 0) { changed(); }
        return added;
    }
    public static Snapshot snapshot(Object owner) {
        try {
            Object state = state(owner); if (state == null) { return new Snapshot(null, null, new ArrayList<>()); }
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value != null) { value = session(state); }
                List<Object> songs = queue(state); Object current = null; int at = currentIndex(state);
                if (at >= 0 && at < songs.size() && id(songs.get(at)) == currentId(state)) { current = songs.get(at); }
                if (current == null) { int index = at(songs, currentId(state)); if (index >= 0) { current = songs.get(index); } }
                return new Snapshot(state, current, value == null ? new ArrayList<>() : new ArrayList<>(value.pending));
            }
        } catch (Throwable ignored) { return new Snapshot(null, null, new ArrayList<>()); }
    }
    public static boolean moveManual(long ticket, int to) {
        try {
            Object state = state(null);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null) { return false; } value = session(state);
                List<Entry> list = new ArrayList<>(value.pending); int from = -1;
                for (int i = 0; i < list.size(); i++) { if (list.get(i).ticket == ticket) { from = i; break; } }
                if (from < 0 || to < 0 || to >= list.size()) { return false; }
                Entry entry = list.remove(from); list.add(to, entry); value.pending.clear(); value.pending.addAll(list); project(value);
            }
            changed(); return true;
        } catch (Throwable ignored) { return false; }
    }
    public static Removal removeManual(long ticket) {
        try {
            Object state = state(null);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null) { return null; } value = session(state);
                int at = 0; java.util.Iterator<Entry> iterator = value.pending.iterator();
                while (iterator.hasNext()) {
                    Entry entry = iterator.next(); if (entry.ticket != ticket) { at++; continue; }
                    Removal removal = new Removal(state, currentId(state), currentIndex(state), entry, at); iterator.remove();
                    if (value.pending.isEmpty() && value.current == null) { PlaybackReflect.call(state, "updateQueue", value.base, value.context); SESSIONS.remove(state); } else { project(value); }
                    changed(); return removal;
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }
    public static boolean undo(Removal removal) {
        try {
            if (removal == null || state(null) != removal.state || currentId(removal.state) != removal.playingId || currentIndex(removal.state) != removal.playingIndex) { return false; }
            synchronized (SESSIONS) {
                Session value = session(removal.state); List<Entry> list = new ArrayList<>(value.pending);
                for (Entry entry : list) { if (entry.ticket == removal.entry.ticket) { return false; } }
                list.add(Math.min(removal.at, list.size()), removal.entry); value.pending.clear(); value.pending.addAll(list); project(value);
            }
            changed(); return true;
        } catch (Throwable ignored) { return false; }
    }
    public static void clearManual() { clearManual(null); }
    /** Clear queue for the playback state of [owner] (the bound state when null). */
    public static void clearManual(Object owner) {
        try {
            Object state = state(owner);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null) { return; } value = session(state); value.pending.clear();
                if (value.current == null) { PlaybackReflect.call(state, "updateQueue", value.base, value.context); SESSIONS.remove(state); } else { project(value); }
            }
            changed();
        } catch (Throwable ignored) { }
    }
    public static boolean playManual(long ticket) {
        try {
            Object state = state(null);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null) { return false; } value = session(state); int skip = -1; int at = 0;
                for (Entry entry : value.pending) { if (entry.ticket == ticket) { skip = at; break; } at++; }
                if (skip < 0) { return false; } for (int i = 0; i < skip; i++) { value.pending.removeFirst(); } project(value);
                boolean started = next(state, PlaybackAccounts.context());
                // A hand-added row the listener tapped is a choice, so a pick that is still
                // loading its list does not replace it. Automatic advance is not counted.
                if (started && state instanceof com.music.spotui.di.CurrentSongState) {
                    ((com.music.spotui.di.CurrentSongState) state).noteUserSelection();
                }
                return started;
            }
        } catch (Throwable ignored) { return false; }
    }
    /**
     * Takes a metadata-only replacement of the queue this class projected, such as a filled cover
     * or duration: the same songs at the same places, some of them in new copies. The session
     * keeps its membership and points at the new list, so the next rebuild does not take the
     * projected list as a new base and add the hand-added songs a second time. When the list
     * still has the projected layout, each new copy replaces the stored entry at its own place, so
     * two copies of one song can carry different details (such as the date each was added); a
     * list with another layout is matched by song id.
     */
    public static void replacedList(Object state, List<?> before, List<?> after) {
        if (state == null || before == null || after == null || before == after || before.size() != after.size()) { return; }
        synchronized (SESSIONS) {
            try {
                Session value = SESSIONS.get(state);
                if (value == null || value.projection != before) { return; }
                if (replacedInPlace(value, before, after)) {
                    @SuppressWarnings("unchecked") List<Object> list = (List<Object>) after;
                    value.projection = list; return;
                }
                Map<Integer, Object> copies = new java.util.HashMap<>();
                for (int i = 0; i < after.size(); i++) { if (before.get(i) != after.get(i)) { copies.put(id(after.get(i)), after.get(i)); } }
                if (value.base != null) { for (int i = 0; i < value.base.size(); i++) { Object copy = copies.get(id(value.base.get(i))); if (copy != null) { value.base.set(i, copy); } } }
                for (Entry entry : value.pending) { Object copy = copies.get(id(entry.song)); if (copy != null) { entry.song = copy; } }
                for (Entry entry : value.history) { Object copy = copies.get(id(entry.song)); if (copy != null) { entry.song = copy; } }
                if (value.current != null) { Object copy = copies.get(id(value.current.song)); if (copy != null) { value.current.song = copy; } }
                @SuppressWarnings("unchecked") List<Object> list = (List<Object>) after;
                value.projection = list;
            } catch (Throwable ignored) { }
        }
    }
    /**
     * Replaces session entries slot by slot when [before] has the layout [project] builds: base up
     * to the anchor, history, current, pending, then the rest of the base. Returns false, with
     * nothing changed, when the sizes or the song ids do not match that layout.
     */
    private static boolean replacedInPlace(Session value, List<?> before, List<?> after) throws Exception {
        if (value.base == null) { return false; }
        int split = Math.max(0, Math.min(value.base.size(), value.anchor + 1));
        List<Object> slots = new ArrayList<>(before.size());
        slots.addAll(value.base.subList(0, split));
        for (Entry entry : value.history) { slots.add(entry.song); }
        if (value.current != null) { slots.add(value.current.song); }
        for (Entry entry : value.pending) { slots.add(entry.song); }
        slots.addAll(value.base.subList(split, value.base.size()));
        if (slots.size() != before.size()) { return false; }
        for (int p = 0; p < slots.size(); p++) {
            if (id(slots.get(p)) != id(before.get(p)) || id(before.get(p)) != id(after.get(p))) { return false; }
        }
        int p = 0;
        for (int i = 0; i < split; i++, p++) { if (before.get(p) != after.get(p)) { value.base.set(i, after.get(p)); } }
        for (Entry entry : value.history) { if (before.get(p) != after.get(p)) { entry.song = after.get(p); } p++; }
        if (value.current != null) { if (before.get(p) != after.get(p)) { value.current.song = after.get(p); } p++; }
        for (Entry entry : value.pending) { if (before.get(p) != after.get(p)) { entry.song = after.get(p); } p++; }
        for (int i = split; i < value.base.size(); i++, p++) { if (before.get(p) != after.get(p)) { value.base.set(i, after.get(p)); } }
        return true;
    }
    public static boolean active(Object state) {
        synchronized (SESSIONS) { Session value = SESSIONS.get(state); return value != null && (!value.pending.isEmpty() || value.current != null); }
    }
    public static void started(Object state, int songId) {
        synchronized (SESSIONS) {
            try {
                Session value = SESSIONS.get(state); if (value == null) { return; }
                value = session(state);
                int index = currentIndex(state);
                int expected = Math.max(0, value.anchor + value.history.size() + (value.current == null ? 1 : 2));
                if (!value.pending.isEmpty() && id(value.pending.peekFirst().song) == songId && index == expected) {
                    if (value.current != null) { value.history.add(value.current); }
                    value.current = value.pending.removeFirst(); project(value); changed(); return;
                }
                int manualIndex = value.anchor + value.history.size() + 1;
                if (value.current != null && id(value.current.song) == songId && index == manualIndex) { return; }
                int baseIndex = at(value.base, songId);
                int projectedIndex = index > value.anchor ? index - value.history.size() - value.pending.size() - (value.current == null ? 0 : 1) : index;
                if (projectedIndex >= 0 && projectedIndex < value.base.size() && id(value.base.get(projectedIndex)) == songId) { baseIndex = projectedIndex; }
                if (baseIndex < 0) { return; }
                if (value.pending.isEmpty()) {
                    SESSIONS.remove(state); PlaybackReflect.call(state, "updateQueue", value.base, value.context);
                } else {
                    value.anchor = baseIndex; value.current = null; value.history.clear(); project(value);
                }
                PlaybackReflect.call(PlaybackReflect.call(state, "getSongIndex"), "setValue", baseIndex);
            } catch (Throwable ignored) { }
        }
    }
    public static boolean remove(Object owner, Object song) {
        try {
            Object state = state(owner);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null) { return false; }
                java.util.Iterator<Entry> iterator = value.pending.iterator();
                while (iterator.hasNext()) { if (id(iterator.next().song) == id(song)) { iterator.remove();
                        if (value.pending.isEmpty() && value.current == null) { PlaybackReflect.call(state, "updateQueue", value.base, value.context); SESSIONS.remove(state); }
                        else { project(value); }
                        changed(); return true; } }
            }
        } catch (Throwable ignored) { }
        return false;
    }
    private static int currentIndex(Object state) throws Exception {
        if (state instanceof CurrentSongState) { return ((CurrentSongState) state).getSongIndex().getValue(); }
        return ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue();
    }
    private static void index(Object state, int index) throws Exception { PlaybackReflect.call(PlaybackReflect.call(state, "getSongIndex"), "setValue", index); }
    private static void adopt(List<Object> songs) {
        try { PlaybackReflect.stat("com.music.spotui.play.LocalShuffle", "adopt", songs); } catch (Throwable ignored) { }
    }
    public static boolean move(Object owner, int from, int to) {
        try {
            Object state = state(owner);
            synchronized (SESSIONS) {
                if (!active(state)) { return false; }
                List<Object> songs = new ArrayList<>(queue(state));
                if (from < 0 || to < 0 || from >= songs.size() || to >= songs.size() || from == to) { return true; }
                int current = currentIndex(state); Object moved = songs.remove(from); songs.add(to, moved);
                int nextIndex = from == current ? to : current - (from < current ? 1 : 0) + (to <= current - (from < current ? 1 : 0) ? 1 : 0);
                SESSIONS.remove(state); PlaybackReflect.call(state, "updateQueue", songs, null); index(state, nextIndex); adopt(songs); return true;
            }
        } catch (Throwable ignored) { return false; }
    }
    public static boolean removeAt(Object owner, Object song, int position) {
        try {
            Object state = state(owner);
            synchronized (SESSIONS) {
                List<Object> now = queue(state); int current = currentIndex(state);
                if (position < 0 || position >= now.size() || position == current || id(now.get(position)) != id(song)) { return false; }
                Session value = SESSIONS.get(state);
                if (value != null) {
                    value = session(state);
                    int split = Math.max(0, Math.min(value.base.size(), value.anchor + 1));
                    int pendingAt = split + value.history.size() + (value.current == null ? 0 : 1);
                    int pendingEnd = pendingAt + value.pending.size();
                    if (position >= pendingAt && position < pendingEnd) {
                        List<Entry> pending = new ArrayList<>(value.pending); pending.remove(position - pendingAt); value.pending.clear(); value.pending.addAll(pending);
                    } else {
                        int baseAt = position < split ? position : position - value.history.size() - (value.current == null ? 0 : 1) - value.pending.size();
                        if (baseAt < 0 || baseAt >= value.base.size()) { return false; }
                        value.base.remove(baseAt); if (baseAt <= value.anchor) { value.anchor--; }
                    }
                    if (value.pending.isEmpty() && value.current == null) { PlaybackReflect.call(state, "updateQueue", value.base, value.context); SESSIONS.remove(state); }
                    else { project(value); }
                } else {
                    List<Object> songs = new ArrayList<>(now); songs.remove(position);
                    PlaybackReflect.call(state, "updateQueue", songs, PlaybackReflect.value(PlaybackReflect.call(state, "getSpotifyPlaybackContext"))); adopt(songs);
                }
                index(state, Math.max(0, current - (position < current ? 1 : 0))); changed(); return true;
            }
        } catch (Throwable ignored) { return false; }
    }
    private static String text(Object song, String getter) throws Exception { Object value = PlaybackReflect.call(song, getter); return value == null ? "" : String.valueOf(value); }
    private static void play(Object vm, Context context, Object song, int position) throws Exception {
        PlaybackReflect.call(vm, "updateSongState", text(song, "getCoverUri"), text(song, "getTitle"), text(song, "getSinger"), true,
                id(song), position, text(song, "getAlbum"));
        PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SongPlayer"), "playSong", text(song, "getUrl"), context);
    }
    /** Returns true when the queue row can start playback; see {@link com.music.spotui.di.PlaybackTransitionGuard#playable}. */
    static boolean playable(Object song) {
        return song instanceof com.music.spotui.data.entity.SongsModel
                && com.music.spotui.di.PlaybackTransitionGuard.playable((com.music.spotui.data.entity.SongsModel) song);
    }
    /**
     * Returns the index of the first playable row after {@code anchor}, wrapping at the end of the
     * list, or -1 when no row in the list is playable. With {@code excludeAnchor} the anchor row itself is
     * never returned.
     */
    static int nextPlayable(List<Object> base, int anchor, boolean excludeAnchor) {
        int size = base.size();
        for (int step = 1; step <= size; step++) {
            int index = (anchor + step) % size;
            if (excludeAnchor && index == anchor) { continue; }
            if (playable(base.get(index))) { return index; }
        }
        return -1;
    }
    public static boolean advance(Object service, boolean forward, Integer expected) {
        if (service instanceof Context) { com.music.spotui.di.PlaybackTransitionGuard.refresh((Context) service); }
        if (!forward) { return false; }
        try {
            Object state = PlaybackReflect.call(service, "getCurrentSongState");
            if (expected != null && currentId(state) != expected.intValue()) { return false; }
            return next(state, (Context) PlaybackReflect.call(service, "getApplicationContext"), expected != null);
        } catch (Throwable ignored) { return false; }
    }
    /** Plays the next queued row, or the next playable row of the base queue. The row now playing may be chosen again. */
    public static boolean next(Object vm, Context context) { return next(vm, context, false); }
    /**
     * Plays the next queued row. When {@code automatic} is true, the base row that is playing is never
     * chosen, so an automatic advance over unavailable rows stops instead of replaying the row that ended.
     */
    public static boolean next(Object vm, Context context, boolean automatic) {
        if (context != null) { com.music.spotui.di.PlaybackTransitionGuard.refresh(context); }
        try {
            Object player = PlaybackReflect.owner("com.music.spotui.di.SongPlayer");
            if (Boolean.TRUE.equals(PlaybackReflect.call(player, "isCrossfadeActive"))) { return false; }
            Object state = state(vm);
            synchronized (SESSIONS) {
                Session value = SESSIONS.get(state); if (value == null || value.pending.isEmpty() && value.current == null) { return false; }
                value = session(state);
                if (value.pending.isEmpty() && value.current == null) { SESSIONS.remove(state); return false; }
                while (!value.pending.isEmpty() && !playable(value.pending.peekFirst().song)) { value.pending.pollFirst(); }
                if (!value.pending.isEmpty()) {
                    Object song = value.pending.peekFirst().song; int position = Math.max(0, value.anchor + value.history.size() + (value.current == null ? 1 : 2));
                    play(vm, context, song, position); return true;
                }
                if (value.base.isEmpty()) { SESSIONS.remove(state); return false; }
                List<Object> base = value.base; int anchor = value.anchor; Object originalContext = value.context;
                SESSIONS.remove(state); PlaybackReflect.call(state, "updateQueue", base, originalContext);
                // Placeholder rows are passed over; when no row in the list can play, nothing is
                // started. A row at or before the anchor means the list has ended: it starts again
                // only with Repeat list on. Otherwise ListEnd continues with Autoplay or, for an
                // automatic advance, stops with the first row selected; a Next the listener
                // pressed plays the first row.
                int index = nextPlayable(base, anchor, automatic);
                if (index < 0) { return false; }
                if (index <= anchor && state instanceof com.music.spotui.di.CurrentSongState && context != null) {
                    com.music.spotui.di.CurrentSongState songState = (com.music.spotui.di.CurrentSongState) state;
                    if (!songState.getRepeatList() && com.music.spotui.play.ListEnd.reachedEnd(songState, context, automatic)) { return true; }
                }
                play(vm, context, base.get(index), index); return true;
            }
        } catch (Throwable error) { Context app = PlaybackAccounts.context(); if (app != null) { ProtectedDiagnostics.record(app, "Queue next failed=" + error.getClass().getSimpleName()); } return false; }
    }
}
