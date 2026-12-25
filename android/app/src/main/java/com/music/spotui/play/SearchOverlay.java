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

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.FrameLayout;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.navigation.NavController;
import com.music.spotui.ui.navigation.MainBottomNavigationKt;
import com.music.spotui.ui.navigation.Routes;
import com.music.spotui.ui.viewmodel.SearchViewModel;
import java.lang.ref.WeakReference;

/**
 * Opens and closes the search that lies over the Search screen, and remembers it while the listener
 * is on a page that was opened from it. {@link SearchPage} is the opened search itself.
 *
 * <p>The Search screen hands over what the search needs with {@link #capture} whenever it is
 * composed, and draws nothing of its own while {@link #composeHidden} is true.
 */
public final class SearchOverlay {
    private static final String TAG = "SearchOverlay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** How long a search that was closed by leaving Search waits before the screen shows itself. */
    private static final long SHOW_SCREEN_AFTER_MS = 700L;

    /** What the Search screen handed over last, or null when its activity is gone. */
    private static SearchHost host;

    private static MutableState<Boolean> focusState;
    private static MutableState<Boolean> hiddenState;

    /** The activity whose destruction clears the references above; see {@link #released}. */
    private static WeakReference<Activity> watched = new WeakReference<>(null);

    /** The opened search, or null. */
    private static SearchPage page;

    /** The search that is shown again when the listener comes back to Search, or null. */
    private static SavedSearch left;

    /** Whether a search is about to open. */
    private static boolean opening;

    private static long closedAt;

    private SearchOverlay() {}

    /** Creates the state behind {@link #composeHidden} on the main thread before it is needed. */
    public static void prepare() {
        hidden();
    }

    /**
     * Takes what an opened search needs from the Search screen, and shows a search again that was
     * left for another page.
     */
    public static void capture(
            SearchViewModel viewModel,
            Context context,
            NavController navigation,
            MutableState<String> query) {
        host = new SearchHost(viewModel, context, navigation, query);
        watch(host.activity());
        if (opening) {
            return;
        }
        dropDetached();
        if (page != null) {
            page.host(host);
            return;
        }
        SavedSearch search = left;
        if (search == null) {
            return;
        }
        left = null;
        if (search.isCurrent()) {
            openSoon(search);
        } else {
            MAIN.post(
                    () -> {
                        if (page == null) {
                            setHidden(false);
                        }
                    });
        }
    }

    /** Hands over the state that tells the Search screen whether its field has the focus. */
    public static void focusState(MutableState<Boolean> state) {
        focusState = state;
    }

    /**
     * Observes the destruction of [activity], from which the references above come. Only the latest
     * activity is observed, and only once.
     */
    private static void watch(Activity activity) {
        if (!(activity instanceof LifecycleOwner owner) || watched.get() == activity) {
            return;
        }
        watched = new WeakReference<>(activity);
        owner.getLifecycle()
                .addObserver(
                        new DefaultLifecycleObserver() {
                            @Override
                            public void onDestroy(LifecycleOwner source) {
                                source.getLifecycle().removeObserver(this);
                                released(activity);
                            }
                        });
    }

    /**
     * Clears the references taken from a destroyed activity.
     *
     * <p>The view model, context, navigation controller and the screen's state holders all belong
     * to that activity, so keeping them in these static fields kept the whole destroyed activity in
     * memory, for example after the main screen is released while the app is hidden. A search that
     * is still open is closed as when the listener leaves Search, so it is shown again when the
     * activity is created anew.
     */
    private static void released(Activity activity) {
        if (page != null && page.activity() == activity) {
            try {
                close(true);
            } catch (Throwable error) {
                Log.w(TAG, "close on destroy failed", error);
                drop();
            }
        }
        if (host != null && host.activity() == activity) {
            host = null;
            focusState = null;
        }
        if (watched.get() == activity) {
            watched.clear();
        }
    }

    /** Whether the Search screen leaves its own content out, because a search lies over it. */
    public static boolean composeHidden() {
        MutableState<Boolean> state = hidden();
        return state != null && state.getValue();
    }

    private static MutableState<Boolean> hidden() {
        if (hiddenState == null && Looper.myLooper() == Looper.getMainLooper()) {
            hiddenState =
                    SnapshotStateKt.mutableStateOf(
                            Boolean.FALSE, SnapshotStateKt.structuralEqualityPolicy());
        }
        return hiddenState;
    }

    private static void setHidden(boolean value) {
        MutableState<Boolean> state = hidden();
        if (state != null && state.getValue() != value) {
            state.setValue(value);
        }
    }

    /** Opens a search when the field of the Search screen gets the focus. */
    public static void focus(boolean focused) {
        if (focused) {
            requestOpen(true);
        }
    }

    /**
     * Opens a search at once, in answer to a tap on the field of the Search screen. The pause after
     * closing a search is only for a focus that comes back by itself.
     */
    public static void openNow() {
        requestOpen(false);
    }

    /**
     * Shows the Search page with the results for {@code query}, or as it is when that is empty.
     * Main thread only.
     */
    public static void openResults(NavController navigation, String query) {
        if (!query.isEmpty()) {
            if (page != null && page.isAttached()) {
                page.submit(query);
                return;
            }
            // The page opens on these results as it does on a search left for another page.
            left = SavedSearch.results(query);
            setHidden(true);
        }
        MainBottomNavigationKt.navigateToRootTab(navigation, Routes.Search.INSTANCE.getRoute());
    }

    /** Tells a focus that comes back after a search was closed from one the listener asked for. */
    static final class FocusGuard {
        private static final long PAUSE_MS = 700L;

        private FocusGuard() {}

        static boolean shouldDeferOpen(
                boolean respectCloseDebounce, long nowMs, long lastClosedAtMs) {
            return respectCloseDebounce
                    && lastClosedAtMs > 0L
                    && nowMs - lastClosedAtMs < PAUSE_MS;
        }
    }

    private static void requestOpen(boolean respectCloseDebounce) {
        if (host == null || opening) {
            return;
        }
        dropDetached();
        if (page != null
                || FocusGuard.shouldDeferOpen(
                        respectCloseDebounce, SystemClock.elapsedRealtime(), closedAt)) {
            return;
        }
        openSoon(null);
    }

    /** Opens a search once the main thread is free, with [saved] in it when that is not null. */
    private static void openSoon(SavedSearch saved) {
        opening = true;
        MAIN.post(
                () -> {
                    opening = false;
                    if (page != null) {
                        return;
                    }
                    try {
                        open(saved);
                    } catch (Throwable error) {
                        Log.w(TAG, "open failed", error);
                        drop();
                        // Without a search over it, the screen shows its own content again.
                        setHidden(false);
                    }
                });
    }

    private static void open(SavedSearch saved) {
        Activity activity = host == null ? null : host.activity();
        FrameLayout content = activity == null ? null : activity.findViewById(android.R.id.content);
        if (content == null) {
            // The activity went away meanwhile. The search waits for the next one.
            left = saved;
            return;
        }
        page = new SearchPage(activity, content, host);
        page.open(saved);
        setHidden(true);
    }

    /** Hides the keyboard when a sheet opens over the search. Main thread only. */
    public static void sheetOpening() {
        if (page != null) {
            page.hideKeyboard();
        }
    }

    /** Whether a search is on screen, over the App shell's composition. Main thread only. */
    public static boolean isOpen() {
        return page != null;
    }

    /** Shows saved songs as saved after a change. Any thread. */
    public static void likesChanged() {
        MAIN.post(
                () -> {
                    if (page != null) {
                        page.songsChanged();
                    }
                });
    }

    /**
     * Called when the mini player moves or first appears. The search keeps its bottom edge above
     * the mini player while the keyboard is hidden, so it is sized again once the shell has laid
     * the mini player out.
     */
    public static void miniMoved() {
        if (page == null) {
            return;
        }
        MAIN.post(
                () -> {
                    if (page != null) {
                        page.fit();
                    }
                });
    }

    /** Called when Now Playing opens, closes or changes its size as a pane of a wide window. */
    public static void paneMoved() {
        if (page != null) {
            page.paneMoved();
        }
    }

    /**
     * The open search, or the one left for another page, for the Search screen's saved state.
     * Android keeps that state when it ends the app in the background. Null when there is none.
     */
    public static Bundle save() {
        SavedSearch search = page != null ? page.snapshot() : left;
        return search == null ? null : search.toBundle();
    }

    /**
     * Hands a search from {@link #save} to the next {@link #capture}. Ignored once a search was
     * closed in this process, because the search remembered in memory is newer.
     */
    public static void restore(Bundle state) {
        if (page != null || left != null || closedAt > 0L) {
            return;
        }
        SavedSearch search = SavedSearch.from(state);
        if (search != null) {
            left = search;
            setHidden(true);
        }
    }

    /**
     * Closes the opened search.
     *
     * @param leaving whether the listener went on to another page: the search is then shown again
     *     on the way back, unless nothing was typed
     */
    static void close(boolean leaving) {
        if (page == null) {
            return;
        }
        left = leaving ? page.snapshot() : null;
        page.hideKeyboard();
        drop();
        closedAt = SystemClock.elapsedRealtime();
        if (host != null) {
            host.query().setValue("");
        }
        if (focusState != null) {
            focusState.setValue(Boolean.FALSE);
        }
        if (left != null) {
            return;
        }
        if (!leaving) {
            setHidden(false);
            return;
        }
        // The screen stays empty while the other page slides over it.
        MAIN.postDelayed(
                () -> {
                    if (page == null && left == null) {
                        setHidden(false);
                    }
                },
                SHOW_SCREEN_AFTER_MS);
    }

    /** Drops an opened search whose window is gone. */
    private static void dropDetached() {
        if (page != null && !page.isAttached()) {
            drop();
        }
    }

    private static void drop() {
        SearchPage closing = page;
        page = null;
        opening = false;
        if (closing != null) {
            closing.close();
        }
    }
}
