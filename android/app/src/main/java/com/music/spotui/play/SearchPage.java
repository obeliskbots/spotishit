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

import static com.music.spotui.play.SearchStyle.MATCH;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.ui.components.SongMenu;
import com.music.spotui.ui.extensions.OrpheonSearchFooter;
import com.music.spotui.ui.nowplaying.NowPlayingPane;
import com.music.spotui.ui.window.PageListView;
import com.music.spotui.update.NetworkNotice;
import java.util.List;

/**
 * One opened search: what the listener typed, what is shown for it, and the views that lie over the
 * page behind. {@link SearchOverlay} opens and closes it. Main thread only.
 */
final class SearchPage {
    private static final String TAG = "SearchOverlay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Activity activity;
    private final FrameLayout content;
    private final SearchHistory history;
    private final SearchActions actions;
    private final SearchRequests requests = new SearchRequests(this);
    private final FrameLayout root;
    private final SearchHeader header;
    private final ListView list;
    private final SearchRowAdapter adapter;
    private final SearchInsets insets;

    private final Runnable connectionChanged = this::connectionChanged;
    private final NavController.OnDestinationChangedListener destinationChanged =
            (controller, destination, arguments) -> destinationChanged(destination);
    private final OnBackPressedCallback backPressed =
            new OnBackPressedCallback(true) {
                @Override
                public void handleOnBackPressed() {
                    SearchOverlay.close(false);
                }
            };

    private SearchHost host;

    /** The controller whose pages are followed; the one of the host can be another by then. */
    private NavController followed;

    private boolean open;

    /** True until the views have settled after opening; the field may get the focus before. */
    private boolean settling;

    private SearchMode mode = SearchMode.RECENTS;

    /** What is typed, without spaces around it. */
    private String text = "";

    /** The search that was sent last. */
    private String submitted = "";

    private SearchFilter filter = SearchFilter.TOP;

    /** The number of the song that plays now, whose row is marked. */
    private int playingId;

    /** Names what the rows are for. When it changes, the list starts at its top. */
    private String shownKey = "";

    /** A saved search whose place in the list waits for its own rows, or null. */
    private SavedSearch waitingPlace;

    private String waitingPlaceKey = "";

    /** The view behind the search, which screen readers leave out meanwhile. */
    private View behind;

    private int accessibilityBehind;

    /** Builds the search over the window's [content]; {@link #open} shows it. */
    SearchPage(Activity activity, FrameLayout content, SearchHost host) {
        this.activity = activity;
        this.content = content;
        this.host = host;
        SearchStyle style = new SearchStyle(activity);
        history = new SearchHistory(host.context());
        actions = new SearchActions(this, history);
        header = new SearchHeader(activity, this, style);
        adapter = new SearchRowAdapter(activity, this, style);
        list = createList(style);
        root = createRoot(style);
        insets = new SearchInsets(content, root, header);
    }

    private ListView createList(SearchStyle style) {
        ListView list = new PageListView(activity);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(0, style.dp(4), 0, style.dp(24));
        list.setOnScrollListener(
                new AbsListView.OnScrollListener() {
                    @Override
                    public void onScrollStateChanged(AbsListView view, int state) {
                        if (state == SCROLL_STATE_TOUCH_SCROLL) {
                            hideKeyboard();
                            // A list the listener has started to move is not put back to the
                            // saved place.
                            waitingPlace = null;
                        }
                    }

                    @Override
                    public void onScroll(AbsListView view, int first, int visible, int total) {}
                });
        return list;
    }

    private FrameLayout createRoot(SearchStyle style) {
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(style.background);
        root.setClickable(true);
        LinearLayout column = style.column();
        column.addView(header.view);
        column.addView(list, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        root.addView(column, new FrameLayout.LayoutParams(MATCH, MATCH));

        View fade = new View(activity);
        fade.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {style.background & 0x00FFFFFF, style.background}));
        root.addView(fade, new FrameLayout.LayoutParams(MATCH, style.dp(18), Gravity.BOTTOM));
        return root;
    }

    /** Shows the search over the page, with [saved] as it was left, or empty when that is null. */
    void open(SavedSearch saved) {
        open = true;
        settling = true;
        NetworkNotice.addConnectivityListener(connectionChanged);
        addExtensionResults();
        list.setAdapter(adapter);
        hideFromScreenReaders(content.getChildAt(0));
        View focused = activity.getCurrentFocus();
        if (focused != null) {
            focused.clearFocus();
        }
        content.addView(root, new FrameLayout.LayoutParams(MATCH, MATCH));
        insets.follow();
        followBackAndPages();
        SearchApi.warm();
        if (saved == null) {
            render();
            header.requestFocus();
            MAIN.postDelayed(this::showKeyboard, 60);
        } else {
            showAgain(saved);
        }
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(140).start();
        MAIN.post(() -> settling = false);
    }

    /**
     * Called when Now Playing opens, closes or changes its size as a pane of a wide window. The
     * search stays beside the pane, and gives way while the pane covers the window.
     */
    void paneMoved() {
        boolean covered = NowPlayingPane.INSTANCE.getFillsWindow();
        root.setVisibility(covered ? View.GONE : View.VISIBLE);
        backPressed.setEnabled(!covered);
        if (covered) {
            hideKeyboard();
            showToScreenReaders();
        } else if (behind == null) {
            hideFromScreenReaders(content.getChildAt(0));
        }
        fit();
    }

    /** Adds what extensions find below the results, when one of them takes part in the search. */
    private void addExtensionResults() {
        try {
            View results = OrpheonSearchFooter.create(activity, host.navigation());
            if (results != null) {
                list.addFooterView(results, null, false);
            }
        } catch (Throwable error) {
            Log.w(TAG, "extension results failed: " + error);
        }
    }

    private void hideFromScreenReaders(View view) {
        if (view == null) {
            return;
        }
        behind = view;
        accessibilityBehind = view.getImportantForAccessibility();
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private void showToScreenReaders() {
        if (behind != null) {
            behind.setImportantForAccessibility(accessibilityBehind);
            behind = null;
        }
    }

    private void followBackAndPages() {
        try {
            if (activity instanceof ComponentActivity component) {
                component.getOnBackPressedDispatcher().addCallback(backPressed);
            } else {
                Log.w(TAG, "back callback skipped: activity is not a ComponentActivity");
            }
        } catch (Throwable error) {
            Log.w(TAG, "back callback failed: " + error);
        }
        try {
            followed = host.navigation();
            followed.addOnDestinationChangedListener(destinationChanged);
        } catch (Throwable error) {
            Log.w(TAG, "route listener failed: " + error);
        }
    }

    /**
     * Any page other than Search (an artist, an album, Now Playing) takes the screen, so the search
     * steps aside and is kept for the way back.
     */
    private void destinationChanged(NavDestination destination) {
        String route = destination.getRoute();
        if (route == null || route.isEmpty() || route.startsWith("search")) {
            return;
        }
        MAIN.post(
                () -> {
                    if (open) {
                        SearchOverlay.close(true);
                    }
                });
    }

    private void showAgain(SavedSearch saved) {
        mode = saved.mode;
        text = saved.text;
        submitted = saved.submitted;
        filter = saved.filter;
        header.setText(mode == SearchMode.RESULTS ? submitted : text);
        if (mode == SearchMode.RESULTS) {
            loadMissingResults();
        } else if (mode == SearchMode.SUGGESTIONS && !SearchRequests.isCurrent(text)) {
            requests.suggest(text);
        }
        render();
        // The saved place is one in the rows of this search. When its results have to be loaded
        // again, the place waits for them instead of being applied to the placeholders.
        waitingPlace = saved;
        waitingPlaceKey = shownKey;
        goToWaitingPlace();
        list.requestFocus();
    }

    /** Takes the search away again and ends everything that belongs to it. */
    void close() {
        open = false;
        quietly(OrpheonSearchFooter::release);
        quietly(backPressed::remove);
        if (followed != null) {
            quietly(() -> followed.removeOnDestinationChangedListener(destinationChanged));
        }
        quietly(insets::stopFollowing);
        quietly(() -> content.removeView(root));
        showToScreenReaders();
        NetworkNotice.removeConnectivityListener(connectionChanged);
        header.showProgress(false);
    }

    /** Runs one step of closing. The steps after it are done also when it fails. */
    private static void quietly(Runnable step) {
        try {
            step.run();
        } catch (Throwable error) {
            Log.w(TAG, "closing failed: " + error);
        }
    }

    /** The search as it is now, or null when nothing was typed. */
    SavedSearch snapshot() {
        if (text.isEmpty() && mode != SearchMode.RESULTS) {
            return null;
        }
        SavedSearch search = new SavedSearch();
        search.text = text;
        search.mode = mode;
        search.submitted = submitted;
        search.filter = filter;
        search.at = SystemClock.elapsedRealtime();
        search.firstRow = list.getFirstVisiblePosition();
        View first = list.getChildAt(0);
        search.rowTop = first == null ? 0 : first.getTop() - list.getPaddingTop();
        return search;
    }

    boolean isOpen() {
        return open;
    }

    /** Whether the search is still part of a window. */
    boolean isAttached() {
        return root.isAttachedToWindow();
    }

    Activity activity() {
        return activity;
    }

    View view() {
        return root;
    }

    /** What the Search screen handed over last. */
    SearchHost host() {
        return host;
    }

    void host(SearchHost host) {
        this.host = host;
    }

    SearchActions actions() {
        return actions;
    }

    int playingId() {
        return playingId;
    }

    boolean isOffline() {
        return NetworkNotice.isOffline(activity);
    }

    void fit() {
        insets.fit();
    }

    private void connectionChanged() {
        if (!isOffline()) {
            requests.forgetFailedSuggestions();
            if (mode == SearchMode.SUGGESTIONS) {
                requests.suggest(text);
            } else if (mode == SearchMode.RESULTS) {
                loadMissingResults();
            }
        }
        render();
    }

    /** The field holds [typed] now, without the spaces around it. */
    void typed(String typed) {
        if (mode == SearchMode.RESULTS && typed.equals(submitted)) {
            text = typed;
            return;
        }
        if (typed.equals(text) && mode != SearchMode.RESULTS) {
            return;
        }
        text = typed;
        mode = typed.isEmpty() ? SearchMode.RECENTS : SearchMode.SUGGESTIONS;
        render();
        if (mode == SearchMode.SUGGESTIONS && !SearchRequests.isCurrent(typed)) {
            requests.suggest(typed);
        }
    }

    /** A tap into the field above results: the listener goes on typing at [typed]. */
    void fieldFocused(String typed) {
        if (settling || mode != SearchMode.RESULTS || typed.isEmpty()) {
            return;
        }
        mode = SearchMode.SUGGESTIONS;
        text = typed;
        render();
        requests.suggest(typed);
    }

    /** Puts a suggested [query] into the field, ready for the next word. */
    void continueTyping(String query) {
        header.setText(query + " ");
        header.showKeyboard();
    }

    /** Shows all results for [query]. */
    void submit(String query) {
        String search = query.trim();
        if (search.isEmpty()) {
            return;
        }
        mode = SearchMode.RESULTS;
        submitted = search;
        text = search;
        filter = SearchFilter.TOP;
        requests.forgetFailedResults();
        header.setTextIfNew(search);
        hideKeyboard();
        loadMissingResults();
        render();
    }

    void submitTyped() {
        submit(text);
    }

    private void loadMissingResults() {
        if (SearchApi.cachedFull(SearchApi.norm(submitted)) == null) {
            requests.loadResults(submitted);
        }
    }

    /** Whether [query] is the search that was sent last. */
    boolean isSubmitted(String query) {
        return SearchApi.norm(query).equals(SearchApi.norm(submitted));
    }

    /** Asks the catalog again after a failure. */
    void retry() {
        if (mode == SearchMode.RESULTS) {
            requests.loadResults(submitted);
        } else if (mode == SearchMode.SUGGESTIONS) {
            requests.forgetFailedSuggestions();
            requests.suggest(text);
        }
        render();
    }

    void choose(SearchFilter chosen) {
        if (filter != chosen) {
            filter = chosen;
            // The results are kept for some minutes only; later they are asked for again.
            loadMissingResults();
            render();
            list.setSelection(0);
        }
    }

    /** The suggestions for [key] arrived, or could not be loaded. */
    void suggestionsArrived(String key) {
        if (mode == SearchMode.SUGGESTIONS && SearchApi.norm(text).startsWith(key)) {
            render();
        }
    }

    /** Shows the rows for what the search is now. */
    void render() {
        if (!open) {
            return;
        }
        readPlayingSong();
        // The filter can change with the rows, so what they are for is known only after them.
        List<SearchRow> rows = rows();
        String key = keyOfRows();
        adapter.show(rows);
        // What extensions find stands under the results of a search, never under suggestions.
        OrpheonSearchFooter.setQuery(mode == SearchMode.RESULTS ? submitted : "");
        if (!key.equals(shownKey)) {
            boolean stillTyping = key.startsWith("T:") && shownKey.startsWith("T:");
            shownKey = key;
            if (!stillTyping || list.getFirstVisiblePosition() > 0) {
                list.setSelection(0);
            }
        }
        if (key.equals(waitingPlaceKey)) {
            goToWaitingPlace();
        } else {
            waitingPlace = null;
        }
        showProgress();
    }

    private String keyOfRows() {
        return switch (mode) {
            case RECENTS -> "R";
            case SUGGESTIONS -> "T:" + SearchApi.norm(text);
            case RESULTS -> "F:" + SearchApi.norm(submitted) + ":" + filter;
        };
    }

    private List<SearchRow> rows() {
        return switch (mode) {
            case RECENTS -> {
                header.hideFilters();
                yield SearchRows.recents(history.all());
            }
            case SUGGESTIONS -> {
                header.hideFilters();
                yield SearchRows.suggestions(
                        text, isOffline(), requests.suggestionsFailed(text), history::all);
            }
            case RESULTS -> {
                SearchApi.Page results = SearchApi.cachedFull(SearchApi.norm(submitted));
                boolean offline = isOffline();
                showFilters(offline ? null : results);
                yield SearchRows.results(
                        submitted, results, filter, offline, requests.resultsFailed());
            }
        };
    }

    private void showFilters(SearchApi.Page results) {
        if (results == null) {
            header.hideFilters();
            return;
        }
        List<SearchFilter> filters = SearchFilter.of(results);
        if (!filters.contains(filter)) {
            filter = SearchFilter.TOP;
        }
        header.showFilters(results.query, filters, filter);
    }

    /** Scrolls to the place of a saved search once the rows of that search are shown. */
    private void goToWaitingPlace() {
        SavedSearch place = waitingPlace;
        if (place == null || !hasOwnRows()) {
            return;
        }
        waitingPlace = null;
        list.post(
                () -> {
                    if (open) {
                        list.setSelectionFromTop(place.firstRow, place.rowTop);
                    }
                });
    }

    /** Whether the rows are those of the search, not placeholders or a message. */
    private boolean hasOwnRows() {
        return switch (mode) {
            case RECENTS -> true;
            // Old suggestions are shown until new ones arrive, so the place is right at once,
            // also without a connection.
            case SUGGESTIONS -> SearchApi.cachedSuggest(SearchApi.norm(text)) != null;
            case RESULTS -> SearchApi.cachedFull(SearchApi.norm(submitted)) != null;
        };
    }

    void showProgress() {
        header.showProgress(requests.isLoading(mode, text, submitted));
    }

    private void showKeyboard() {
        if (open) {
            header.showKeyboard();
        }
    }

    void hideKeyboard() {
        header.hideKeyboard();
        list.requestFocus();
    }

    /** Opens the menu of the song or episode that [row] shows. */
    void openMenu(SearchRow row) {
        SongsModel song = row.song();
        if (song != null) {
            SongMenu.open(song, row.hit == null ? "" : row.hit.artistId);
        }
    }

    void removeRecent(RecentItem recent) {
        history.remove(recent);
        render();
    }

    void clearRecents() {
        history.clear();
        render();
    }

    /** Shows the recent searches in their new order when they are on screen. */
    void recentsChanged() {
        if (mode == SearchMode.RECENTS) {
            render();
        }
    }

    /** Marks the row of the song that plays from now on. */
    void nowPlays(int songId) {
        playingId = songId;
        redrawRows();
    }

    /** Shows the saved songs and the playing song as they are now. */
    void songsChanged() {
        readPlayingSong();
        redrawRows();
    }

    void redrawRows() {
        adapter.notifyDataSetChanged();
    }

    private void readPlayingSong() {
        playingId = host.viewModel().getCurrentSongId().getValue();
    }
}
