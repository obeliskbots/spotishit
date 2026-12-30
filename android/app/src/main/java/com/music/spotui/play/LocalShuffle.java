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

package com.music.spotui.play;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.music.spotui.AppContext;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyPlaybackContext;
import com.music.spotui.stream.PlaybackQueue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Framework component for local shuffle. */
public final class LocalShuffle {
    private static final String TAG = "LocalShuffle";
    private static final int OFF = 0;
    private static final int SHUFFLE = 1;
    private static final int SMART = 2;
    private static final Object LOCK = new Object();
    private static final Random RANDOM = new Random();
    private static volatile int mode = -1;
    /**
     * The order before shuffling, and the shuffled list this tracker owns. Both are the list
     * without the songs added by hand (see [PlaybackQueue.list]). [original] is replaced, never
     * changed, because the session writer reads it on its own thread.
     */
    private static List<SongsModel> original;
    private static List<SongsModel> ours;
    private static SpotifyPlaybackContext savedContext;
    /**
     * Set by [keep] when a screen sent the shuffled list again: the list it published, and the song
     * that was current then with its row in that list. The next song notification reads and clears
     * them, so a row picked from that screen right after starts a new shuffle (see [onSong]).
     */
    private static List<SongsModel> keptList;
    private static int keptSongId = -1;
    private static int keptRow = -1;

    private LocalShuffle() {
    }

    private static int current() {
        int value = mode;
        if (value >= 0) {
            return value;
        }
        synchronized (LOCK) {
            if (mode < 0) {
                int saved = OFF;
                Context context = AppContext.get();
                if (context != null) {
                    saved = context.getSharedPreferences("nbplay", 0).getInt("shuffle", OFF);
                }
                mode = saved;
            }
            return mode;
        }
    }

    private static void save(int value) {
        Context context = AppContext.get();
        if (context != null) {
            SharedPreferences.Editor editor = context.getSharedPreferences("nbplay", 0).edit();
            editor.putInt("shuffle", value);
            editor.apply();
        }
    }

    public static String wire() {
        int value = current();
        return value == SMART ? "smart_shuffle" : value == SHUFFLE ? "shuffle" : "off";
    }

    public static boolean enabled() {
        return current() != OFF;
    }

    static boolean smart() {
        return current() == SMART;
    }

    static CurrentSongState state() {
        return SongPlayer.INSTANCE.currentState();
    }

    static List<SongsModel> queue(CurrentSongState state) {
        return state.getQueue().getValue();
    }

    static int songId(CurrentSongState state) {
        return state.getSongId().getValue();
    }

    static int indexOf(List<SongsModel> list, int songId) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getId() == songId) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The Spotify context to keep with a queue this tracker sets: none while shuffle is on (the
     * shuffled order is not the context's), and the context saved when shuffle was switched on
     * once it is off again.
     */
    private static SpotifyPlaybackContext queueContext(CurrentSongState state) {
        SpotifyPlaybackContext context = PlaybackQueue.context(state);
        synchronized (LOCK) {
            if (context != null) {
                savedContext = context;
            }
            if (current() == OFF) {
                if (context == null) {
                    context = savedContext;
                }
                savedContext = null;
            } else {
                context = null;
            }
        }
        return context;
    }

    /**
     * Sets [list], the selected [row] of it (when it is 0 or more) and the shuffle flag together,
     * so the session is saved once with all three and a restart never sees a reordered queue with
     * the old flag. Songs added by hand stay after the song playing. A shuffled list is owned by
     * this tracker from then on; the list is read back, because the state keeps the list object
     * it has when the new one is equal, and copies a list to fill in covers.
     */
    static void publish(CurrentSongState state, List<SongsModel> list, int row, boolean flag) {
        PlaybackQueue.setList(state, list, queueContext(state), row, flag);
        if (flag) {
            adopt(PlaybackQueue.list(state));
        }
    }

    static void setFlag(CurrentSongState state, boolean value) {
        state.getShuffle().setValue(value);
        // The queue change that came with the flag was saved before the flag was set; saving
        // again stores both together, so a restart does not see a shuffled queue with shuffle off.
        state.persistSessionState();
    }

    /**
     * The position of the song [songId] in [list]: the selected index when it is valid and holds
     * that song (a queue can hold the same song more than once), otherwise its first position.
     */
    static int indexFor(CurrentSongState state, List<SongsModel> list, int songId) {
        return selectedHolds(state, list, songId) ? state.getSongIndex().getValue() : indexOf(list, songId);
    }

    static boolean owns(CurrentSongState state) {
        return ours != null && PlaybackQueue.list(state) == ours;
    }

    public static void adopt(List<SongsModel> list) {
        synchronized (LOCK) {
            ours = list;
        }
    }

    /**
     * Takes a queue restored from the saved session as the shuffled order this tracker owns, so
     * the first song notification after a cold start keeps the saved order instead of shuffling
     * it again. [before] is the order before shuffling, or null when it was not saved; turning
     * shuffle off then keeps the current order.
     */
    public static void adoptRestored(List<SongsModel> queue, List<SongsModel> before) {
        if (queue == null || queue.isEmpty() || current() == OFF) {
            return;
        }
        synchronized (LOCK) {
            ours = queue;
            original = before;
        }
        if (before != null && smart()) {
            SmartPicker.restored(queue, before);
        }
    }

    /** The order before shuffling, for the saved session, or null while there is none. */
    public static List<SongsModel> orderBefore() {
        synchronized (LOCK) {
            return original;
        }
    }

    /** Records that [songs] were added to the end of the list [before], which is now [after]. */
    public static void extended(List<SongsModel> before, List<SongsModel> after, List<SongsModel> songs) {
        synchronized (LOCK) {
            if (ours == null || ours != before) {
                return;
            }
            ours = after;
            if (original != null) {
                List<SongsModel> longer = new ArrayList<SongsModel>(original);
                longer.addAll(songs);
                original = longer;
            }
        }
    }

    /**
     * Keeps ownership of the shuffled order when the queue list is replaced by a copy with the
     * same songs in the same order (a cover or a length filled in), so the next song does not
     * shuffle the queue again.
     */
    public static void replacedList(List<SongsModel> before, List<SongsModel> after) {
        if (before == null || after == null || before == after) {
            return;
        }
        synchronized (LOCK) {
            if (ours != null && ours == before) {
                ours = after;
            }
        }
    }

    /**
     * Moves the song at row [from] of the shuffled queue up to the row after [selected], so the
     * songs between them are still to come. Used when another device, which shuffles the same list
     * in an order of its own, went on to that song. Returns the song's row afterwards; the queue is
     * left as it is while shuffle is off, or when the song is already next or was played before.
     */
    public static int moveUp(CurrentSongState state, int selected, int from) {
        List<SongsModel> queue = queue(state);
        if (current() == OFF || PlaybackQueue.active(state) || !owns(state) || selected < 0 || from <= selected + 1 || from >= queue.size()) {
            return from;
        }
        List<SongsModel> moved = new ArrayList<SongsModel>(queue);
        moved.add(selected + 1, moved.remove(from));
        publish(state, moved, -1, true);
        return selected + 1;
    }

    /**
     * Takes a list a screen sends as the queue while shuffle is on. Screens send their whole list
     * again when the listener presses play or pause on a list that is already playing, picks one
     * of its rows, or when more of the list has loaded. When [list] is the list being shuffled (it
     * holds the current song and shares at least half of the shorter of the two lists), the
     * shuffled order is kept: the songs already played stay before the current song, songs no
     * longer in the list are dropped, and songs new to the list are placed at random positions
     * among the songs still to come. Without this the queue took the list's own order while the
     * selected position still counted in the shuffled one, and the next song came from the
     * unshuffled list.
     *
     * @return true when the queue was set here; false when the caller should set [list] itself.
     */
    public static boolean keep(CurrentSongState state, List<SongsModel> list, SpotifyPlaybackContext context) {
        try {
            if (state == null || list == null || list.isEmpty() || current() == OFF) {
                return false;
            }
            List<SongsModel> queue = PlaybackQueue.list(state);
            int at = PlaybackQueue.row(state);
            if (!owns(state) || at < 0 || at >= queue.size()) {
                return false;
            }
            int id = queue.get(at).getId();
            Merge result = mergeKeepingOrder(queue, at, list, id, RANDOM);
            if (result == null) {
                return false;
            }
            synchronized (LOCK) {
                original = new ArrayList<SongsModel>(list);
                if (context != null) {
                    savedContext = context;
                }
            }
            publish(state, result.list, result.index, true);
            synchronized (LOCK) {
                keptList = ours;
                keptSongId = songId(state);
                keptRow = result.index;
            }
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "keep failed: " + error);
            return false;
        }
    }

    /** A queue built by [mergeKeepingOrder] and the position of the current song in it. */
    static final class Merge {
        final List<SongsModel> list;
        final int index;

        Merge(List<SongsModel> list, int index) {
            this.list = list;
            this.index = index;
        }
    }

    /**
     * The shuffled [queue] (current song at [at]) brought up to date with [list], or null when
     * [list] is another list: it does not hold the song [currentId], or less than half of the
     * shorter list is shared. Songs are matched by id, copy for copy, and the copies from [list]
     * are used, so new metadata is taken. Songs only in [list] are inserted at random positions
     * after the current song.
     */
    static Merge mergeKeepingOrder(List<SongsModel> queue, int at, List<SongsModel> list, int currentId, Random random) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> fresh = byId(list);
        if (!fresh.containsKey(currentId)) {
            return null;
        }
        List<SongsModel> played = new ArrayList<SongsModel>();
        List<SongsModel> upcoming = new ArrayList<SongsModel>();
        int shared = 0;
        for (int i = 0; i < queue.size(); i++) {
            java.util.ArrayDeque<SongsModel> copies = fresh.get(queue.get(i).getId());
            if (copies == null || copies.isEmpty()) {
                continue;
            }
            shared++;
            (i <= at ? played : upcoming).add(copies.poll());
        }
        if (shared * 2 < Math.min(list.size(), queue.size())) {
            return null;
        }
        List<SongsModel> added = new ArrayList<SongsModel>();
        for (SongsModel item : list) {
            java.util.ArrayDeque<SongsModel> copies = fresh.get(item.getId());
            if (copies != null && !copies.isEmpty() && copies.peek() == item) {
                added.add(copies.poll());
            }
        }
        for (SongsModel item : added) {
            upcoming.add(random.nextInt(upcoming.size() + 1), item);
        }
        List<SongsModel> out = new ArrayList<SongsModel>(played.size() + upcoming.size());
        out.addAll(played);
        out.addAll(upcoming);
        // The current song is the last of the songs already played; when the list holds fewer
        // copies of it than the queue did, its first copy is used.
        int index = -1;
        for (int i = played.size() - 1; i >= 0 && index < 0; i--) {
            if (played.get(i).getId() == currentId) {
                index = i;
            }
        }
        if (index < 0) {
            index = indexOf(out, currentId);
        }
        return new Merge(out, index);
    }

    /**
     * Shuffles the queue again: the current song stays where it is and every other song of the
     * list, including the ones already played, follows in a new random order. Used by the
     * "Shuffle again" item of the shuffle menus. Returns false when shuffle is off or nothing is
     * queued.
     */
    public static boolean reshuffle() {
        try {
            if (current() == OFF) {
                return false;
            }
            CurrentSongState state = state();
            List<SongsModel> queue = state == null ? null : PlaybackQueue.list(state);
            if (queue == null || queue.isEmpty()) {
                return false;
            }
            int row = PlaybackQueue.row(state);
            int id = row < 0 ? songId(state) : queue.get(row).getId();
            List<SongsModel> before = orderBefore();
            List<SongsModel> source = before == null ? queue : unshuffled(before, queue, row).list;
            List<SongsModel> shuffled = mixed(source, id);
            synchronized (LOCK) {
                original = new ArrayList<SongsModel>(source);
                keptList = null;
                keptSongId = -1;
            }
            publish(state, shuffled, Math.max(0, indexOf(shuffled, id)), true);
            if (current() == SMART) {
                SmartPicker.kick(state);
            }
            Log.i(TAG, "reshuffled " + shuffled.size());
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "reshuffle failed: " + error);
            return false;
        }
    }

    static List<SongsModel> mixed(List<SongsModel> source, int firstId) {
        List<SongsModel> rest = new ArrayList<SongsModel>();
        SongsModel first = null;
        for (SongsModel item : source) {
            if (first == null && item.getId() == firstId) {
                first = item;
            } else {
                rest.add(item);
            }
        }
        Collections.shuffle(rest, RANDOM);
        spread(rest, first == null ? "" : PlayHistory.lead(first.getSinger()));
        List<SongsModel> out = new ArrayList<SongsModel>(source.size());
        if (first != null) {
            out.add(first);
        }
        out.addAll(rest);
        return out;
    }

    /** Moves songs so that two by the same artist do not follow each other where the list allows it. */
    private static void spread(List<SongsModel> list, String previous) {
        if (list.size() < 2) return;
        java.util.Map<String,java.util.ArrayDeque<SongsModel>> buckets = new java.util.LinkedHashMap<>();
        int unknown = 0;
        for (SongsModel song : list) {
            String artist = PlayHistory.lead(song.getSinger());
            if (artist.isEmpty()) artist = Character.toString((char)0) + unknown++;
            buckets.computeIfAbsent(artist, k -> new java.util.ArrayDeque<>()).add(song);
        }
        java.util.PriorityQueue<String> heap = new java.util.PriorityQueue<>(
            (a,b) -> Integer.compare(buckets.get(b).size(), buckets.get(a).size()));
        heap.addAll(buckets.keySet());
        for (int i = 0; i < list.size(); ++i) {
            String artist = heap.remove();
            if (artist.equals(previous) && !heap.isEmpty()) {
                String other = heap.remove();
                heap.add(artist);
                artist = other;
            }
            java.util.ArrayDeque<SongsModel> bucket = buckets.get(artist);
            list.set(i, bucket.remove());
            if (!bucket.isEmpty()) heap.add(artist);
            previous = artist;
        }
    }

    public static boolean set(String wire) {
        int next;
        if ("off".equals(wire)) {
            next = OFF;
        } else if ("shuffle".equals(wire)) {
            next = SHUFFLE;
        } else if ("smart_shuffle".equals(wire)) {
            next = SMART;
        } else {
            return false;
        }
        synchronized (LOCK) {
            mode = next;
        }
        save(next);
        try {
            CurrentSongState state = state();
            if (state != null) {
                apply(state);
            }
        } catch (Throwable error) {
            Log.w(TAG, "apply failed: " + error);
        }
        Log.i(TAG, "mode=" + wire());
        ShuffleModeState.publish(wire());
        // While a paired TV is the output, the TV plays the queue, so it gets the same mode.
        com.music.spotui.tvsync.TvCast.forwardShuffleMode(wire());
        com.music.spotui.connect.RemoteFollow.forwardShuffle(next != OFF);
        LikeBus.refreshNotification();
        return true;
    }

    /**
     * Takes the mode reported by a paired TV that is the output. The TV has already reordered
     * its queue, and the phone shows that queue, so the phone's queue is not reordered here and
     * nothing is sent back to the TV.
     */
    public static void adoptRemote(String wire) {
        int next;
        if ("off".equals(wire)) {
            next = OFF;
        } else if ("shuffle".equals(wire)) {
            next = SHUFFLE;
        } else if ("smart_shuffle".equals(wire)) {
            next = SMART;
        } else {
            return;
        }
        if (next == current()) {
            return;
        }
        synchronized (LOCK) {
            mode = next;
        }
        save(next);
        try {
            CurrentSongState state = state();
            if (state != null) {
                setFlag(state, next != OFF);
            }
        } catch (Throwable error) {
            Log.w(TAG, "flag failed: " + error);
        }
        ShuffleModeState.publish(wire());
        LikeBus.refreshNotification();
    }

    private static void apply(CurrentSongState state) {
        List<SongsModel> queue = PlaybackQueue.list(state);
        int row = PlaybackQueue.row(state);
        if (current() == OFF) {
            Merge restored = restore(queue, row);
            if (restored != null) {
                publish(state, restored.list, restored.index, false);
            } else {
                setFlag(state, false);
            }
            return;
        }
        if (!owns(state) && !queue.isEmpty()) {
            start(state, queue, row < 0 ? songId(state) : queue.get(row).getId());
        } else {
            setFlag(state, true);
        }
        if (current() == SMART) {
            SmartPicker.kick(state);
        }
    }

    /** Shuffles [list] with the song [id] first, and keeps its order for when shuffle is off again. */
    private static void start(CurrentSongState state, List<SongsModel> list, int id) {
        List<SongsModel> shuffled = mixed(list, id);
        synchronized (LOCK) {
            original = new ArrayList<SongsModel>(list);
        }
        publish(state, shuffled, indexOf(shuffled, id), true);
    }

    /** The order before shuffling, brought up to date with [queue], or null when there is none. */
    private static Merge restore(List<SongsModel> queue, int row) {
        List<SongsModel> before;
        synchronized (LOCK) {
            before = original;
            original = null;
            ours = null;
            keptList = null;
            keptSongId = -1;
        }
        Merge restored = before == null || queue.isEmpty() ? null : unshuffled(before, queue, row);
        SmartPicker.reset();
        return restored;
    }

    /**
     * The songs of the shuffled [queue] in the order [before] shuffling. Songs removed from the
     * queue meanwhile stay out. Songs to come that were not in that order follow the current
     * song (row [at] of [queue]), except the picks of Smart Shuffle, which leave with it. A
     * current song that was not in that order itself comes after the song played before it.
     */
    static Merge unshuffled(List<SongsModel> before, List<SongsModel> queue, int at) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> left = byId(queue);
        List<SongsModel> out = new ArrayList<SongsModel>(queue.size());
        for (SongsModel item : before) {
            java.util.ArrayDeque<SongsModel> copies = left.get(item.getId());
            if (copies != null && !copies.isEmpty()) {
                out.add(copies.poll());
            }
        }
        SongsModel now = at >= 0 && at < queue.size() ? queue.get(at) : null;
        int index = now == null ? -1 : rowOf(out, now);
        if (now != null && index < 0) {
            int after = -1;
            for (int i = at - 1; i >= 0 && after < 0; i--) {
                after = rowOf(out, queue.get(i));
            }
            index = after + 1;
            out.add(index, now);
        }
        Set<SongsModel> unplaced = Collections.newSetFromMap(new java.util.IdentityHashMap<SongsModel, Boolean>());
        for (java.util.ArrayDeque<SongsModel> copies : left.values()) {
            unplaced.addAll(copies);
        }
        List<SongsModel> added = new ArrayList<SongsModel>();
        for (int i = at + 1; i < queue.size(); i++) {
            SongsModel item = queue.get(i);
            if (unplaced.contains(item) && !SmartPicker.picked(item)) {
                added.add(item);
            }
        }
        out.addAll(index + 1, added);
        return new Merge(out, index);
    }

    /** The songs of [list] by id, the copies of a song in their order. */
    private static java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> byId(List<SongsModel> list) {
        java.util.Map<Integer, java.util.ArrayDeque<SongsModel>> out = new java.util.HashMap<Integer, java.util.ArrayDeque<SongsModel>>();
        for (SongsModel item : list) {
            java.util.ArrayDeque<SongsModel> copies = out.get(item.getId());
            if (copies == null) {
                copies = new java.util.ArrayDeque<SongsModel>();
                out.put(item.getId(), copies);
            }
            copies.add(item);
        }
        return out;
    }

    /** The row of [list] that holds the object [song], or -1. */
    private static int rowOf(List<SongsModel> list, SongsModel song) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == song) {
                return i;
            }
        }
        return -1;
    }

    public static void onSong(CurrentSongState state, int id) {
        try {
            List<SongsModel> queue = queue(state);
            int at = indexOf(queue, id);
            if (at >= 0) {
                PlayHistory.started(Song.of(queue.get(at)));
            }
            List<SongsModel> kept;
            int keptFrom;
            int keptAt;
            synchronized (LOCK) {
                kept = keptList;
                keptFrom = keptSongId;
                keptAt = keptRow;
                keptList = null;
                keptSongId = -1;
            }
            if (current() == OFF || queue.isEmpty()) {
                return;
            }
            List<SongsModel> list = PlaybackQueue.list(state);
            if (kept != null && kept == list && id != keptFrom && pickedFromList(state, queue, keptAt, id)) {
                // As a new start of the list, the picked song plays first and the rest is shuffled anew.
                List<SongsModel> before = orderBefore();
                start(state, before != null && indexOf(before, id) >= 0 ? before : list, id);
            } else if (!owns(state)) {
                // A new list. While a song added by hand starts, the list waits for its own next song.
                int row = PlaybackQueue.row(state);
                if (PlaybackQueue.active(state) && (row < 0 || list.get(row).getId() != id)) {
                    return;
                }
                start(state, list, id);
            } else {
                state.applyQueueState(null, null, PlaybackQueue.active(state) ? -1 : indexFor(state, queue, id), true, 0);
            }
            if (current() == SMART) {
                SmartPicker.kick(state);
            }
        } catch (Throwable error) {
            Log.w(TAG, "onSong failed: " + error);
        }
    }

    /**
     * True when the song [id] was picked on the screen that sent its list again, and not reached
     * through the shuffled [queue]. The screen selects the row the song has in its own list, which
     * in the queue nearly always holds another song. When both hold the same song there, only
     * Next or Previous from the row [from] go on in the queue.
     */
    private static boolean pickedFromList(CurrentSongState state, List<SongsModel> queue, int from, int id) {
        if (!selectedHolds(state, queue, id)) {
            return true;
        }
        List<SongsModel> sent = orderBefore();
        int steps = Math.floorMod(state.getSongIndex().getValue() - from, queue.size());
        return sent != null && selectedHolds(state, sent, id) && steps != 1 && steps != queue.size() - 1;
    }

    /** True when the selected index of [state] holds the song [songId] in [list]. */
    private static boolean selectedHolds(CurrentSongState state, List<SongsModel> list, int songId) {
        int at = state.getSongIndex().getValue();
        return at >= 0 && at < list.size() && list.get(at).getId() == songId;
    }

    public static void noted(CurrentSongState state, boolean shuffled, List<SongsModel> source) {
        try {
            if (shuffled) {
                if (current() == OFF) {
                    synchronized (LOCK) {
                        mode = SHUFFLE;
                    }
                    save(SHUFFLE);
                }
                List<SongsModel> now = queue(state);
                synchronized (LOCK) {
                    original = source == null ? null : new ArrayList<SongsModel>(source);
                    ours = now;
                    keptList = null;
                    keptSongId = -1;
                }
            } else if (current() != OFF) {
                synchronized (LOCK) {
                    mode = OFF;
                    original = null;
                    ours = null;
                    keptList = null;
                    keptSongId = -1;
                }
                save(OFF);
                SmartPicker.reset();
            }
            ShuffleModeState.publish(wire());
            LikeBus.refreshNotification();
        } catch (Throwable error) {
            Log.w(TAG, "noted failed: " + error);
        }
    }

    public static void legacy(CurrentSongState state) {
        setFlag(state, current() != OFF);
    }
}
