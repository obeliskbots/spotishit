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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.navigation.NavController;
import com.music.spotui.data.api.Api;
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.data.preferences.RecentItemsPrefKt;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.drive.FakeDriveKt;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.TestLanguage;
import com.music.spotui.ui.extensions.OrpheonSearchFooter;
import com.music.spotui.ui.repository.AppRepository;
import com.music.spotui.ui.viewmodel.SearchViewModel;
import com.music.spotui.update.NetworkNotice;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import kotlinx.coroutines.flow.StateFlow;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * The search over the Search screen: what it shows while results are on their way, and how it comes
 * back. The threads that ask the catalog are kept busy, so nothing is sent and every request stays
 * on its way.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, qualifiers = "w411dp-h891dp-xxhdpi")
public class SearchPageTest {
    private static final int CATALOG_THREADS = 3;

    private final Context context = RuntimeEnvironment.getApplication();
    private final CountDownLatch end = new CountDownLatch(1);
    private ActivityController<ComponentActivity> controller;
    private Pages pages;

    /** A controller that knows who follows its pages. */
    private static final class Pages extends NavController {
        final Set<OnDestinationChangedListener> followers = new HashSet<>();

        Pages(Context context) {
            super(context);
        }

        @Override
        public void addOnDestinationChangedListener(OnDestinationChangedListener listener) {
            followers.add(listener);
        }

        @Override
        public void removeOnDestinationChangedListener(OnDestinationChangedListener listener) {
            followers.remove(listener);
        }
    }

    @Before
    public void setUp() throws Exception {
        for (int i = 0; i < CATALOG_THREADS; i++) {
            SearchApi.POOL.execute(() -> {
                try {
                    end.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        forgetEverything();
        FakeDriveKt.online(context);
        newActivity();
    }

    @After
    public void tearDown() throws Exception {
        ((ThreadPoolExecutor) SearchApi.POOL).getQueue().clear();
        end.countDown();
        forgetEverything();
        TestLanguage.reset(context);
    }

    /** Gives the search the state it has when the app starts. */
    private static void forgetEverything() throws Exception {
        set(NetworkNotice.class, "lastSnapshot", null);
        set("page", null);
        set("host", null);
        set("left", null);
        set("focusState", null);
        set("hiddenState", null);
        set("opening", false);
        set("closedAt", 0L);
        set("watched", new WeakReference<>(null));
        catalog("SUGGEST").clear();
        catalog("FULL").clear();
    }

    private static void set(String name, Object value) throws Exception {
        set(SearchOverlay.class, name, value);
    }

    private static void set(Class<?> type, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> catalog(String name) throws Exception {
        Field field = SearchApi.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    private void newActivity() {
        controller = Robolectric.buildActivity(ComponentActivity.class).setup();
        controller.get().setContentView(new FrameLayout(controller.get()));
        pages = new Pages(controller.get());
    }

    private static <T> MutableState<T> state(T value) {
        return SnapshotStateKt.mutableStateOf(value, SnapshotStateKt.structuralEqualityPolicy());
    }

    private void capture() {
        AppRepository repository = new AppRepository(new Api(context));
        capture(new SearchViewModel(repository, new CurrentSongState()));
    }

    private void capture(SearchViewModel viewModel) {
        SearchOverlay.capture(viewModel, controller.get(), pages, state(""));
        idle();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    /** Opens a search and sends [query]. */
    private SearchPage search(String query) throws Exception {
        capture();
        SearchOverlay.openNow();
        idle();
        Field field = SearchOverlay.class.getDeclaredField("page");
        field.setAccessible(true);
        SearchPage page = (SearchPage) field.get(null);
        page.submit(query);
        idle();
        return page;
    }

    /** Lets the catalog know [songs] songs, and [others] results of each other kind, for [query]. */
    private static void known(String query, int songs, int others) throws Exception {
        SearchApi.Page page = new SearchApi.Page();
        page.query = SearchApi.norm(query);
        page.at = SystemClock.elapsedRealtime();
        page.tracks = hits(SearchApi.TRACK, songs);
        page.artists = hits(SearchApi.ARTIST, others);
        page.albums = hits(SearchApi.ALBUM, others);
        page.playlists = hits(SearchApi.PLAYLIST, others);
        page.shows = hits(SearchApi.SHOW, others);
        catalog("FULL").put(page.query, page);
    }

    private static List<SearchApi.Hit> hits(int type, int count) {
        List<SearchApi.Hit> hits = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            SearchApi.Hit hit = new SearchApi.Hit();
            hit.type = type;
            hit.title = "Result " + i;
            hit.id = "id" + type + "-" + i;
            hit.uri = "spotify:" + type + ":" + i;
            hits.add(hit);
        }
        return hits;
    }

    /** The first view of [type] in [root], which is hidden or shown. */
    private static <T extends View> T find(View root, Class<T> type) {
        if (type.isInstance(root)) {
            return type.cast(root);
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = find(group.getChildAt(i), type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean showsProgress(SearchPage page) throws Exception {
        for (Class<?> type : SearchHeader.class.getDeclaredClasses()) {
            if (type.getSimpleName().equals("ProgressLine")) {
                Field running = type.getDeclaredField("running");
                running.setAccessible(true);
                return running.getBoolean(find(page.view(), type.asSubclass(View.class)));
            }
        }
        throw new AssertionError("no progress line");
    }

    @Test
    public void theProgressLineBelongsToTheSearchOnScreen() throws Exception {
        known("abba", 3, 1);
        SearchPage page = search("slow search");
        assertTrue(showsProgress(page));

        page.submit("abba");
        assertFalse(showsProgress(page));

        page.submit("slow search");
        assertTrue(showsProgress(page));
    }

    @Test
    public void theListStaysInItsPlaceAfterAFilterHasGone() throws Exception {
        known("abba", 3, 30);
        SearchPage page = search("abba");
        page.choose(SearchFilter.SONGS);
        idle();
        // The new results hold no songs any more, so all kinds are shown.
        known("abba", 0, 30);
        page.render();
        ListView list = find(page.view(), ListView.class);
        idle();
        list.setSelection(4);
        idle();
        int place = list.getFirstVisiblePosition();
        assertTrue(place > 0);

        page.render();
        idle();
        assertEquals(place, list.getFirstVisiblePosition());
    }

    @Test
    public void extensionsSearchAgainWhenASearchComesBack() throws Exception {
        search("abba");
        assertEquals("abba", extensionQuery());
        SearchOverlay.close(true);
        assertEquals("", extensionQuery());

        capture();
        assertTrue(SearchOverlay.isOpen());
        assertEquals("abba", extensionQuery());
    }

    @Test
    public void suggestionsHaveNoExtensionResultsOfTheSearchBefore() throws Exception {
        SearchPage page = search("abba");
        idle();
        page.fieldFocused("abba");
        assertEquals("", extensionQuery());
        page.submit("abba");
        assertEquals("abba", extensionQuery());
        page.typed("abba g");
        assertEquals("", extensionQuery());
    }

    private static Object extensionQuery() throws Exception {
        Field field = OrpheonSearchFooter.class.getDeclaredField("query");
        field.setAccessible(true);
        return ((StateFlow<?>) field.get(null)).getValue();
    }

    @Test
    public void aClosedSearchFollowsNoPages() throws Exception {
        search("abba");
        Pages first = pages;
        assertEquals(1, first.followers.size());
        // The Search screen is composed again with another controller.
        pages = new Pages(controller.get());
        capture();
        SearchOverlay.close(false);
        assertEquals(0, first.followers.size());
        assertEquals(0, pages.followers.size());
    }

    private static Bundle leftSearch() {
        return SavedSearch.results("abba").toBundle();
    }

    @Test
    public void theScreenShowsItselfWhenASearchCannotBeShownAgain() {
        SearchOverlay.restore(leftSearch());
        assertTrue(SearchOverlay.composeHidden());
        // Without a view model the search cannot be built.
        capture(null);
        assertFalse(SearchOverlay.isOpen());
        assertFalse(SearchOverlay.composeHidden());
    }

    @Test
    public void aSearchWaitsForTheNextActivityWhenItsOwnIsClosed() {
        SearchOverlay.restore(leftSearch());
        AppRepository repository = new AppRepository(new Api(context));
        SearchViewModel viewModel = new SearchViewModel(repository, new CurrentSongState());
        SearchOverlay.capture(viewModel, controller.get(), pages, state(""));
        controller.pause().stop().destroy();
        idle();
        assertFalse(SearchOverlay.isOpen());

        newActivity();
        capture();
        assertTrue(SearchOverlay.isOpen());
        assertEquals("abba", SearchOverlay.save().getString("fullQuery"));
    }

    @Test
    public void whatWasTypedIsShownAsWritten() {
        TestLanguage.use(
                context,
                "es",
                Map.of(
                        "Home", "Inicio",
                        "View all results for “{}”", "Ver todo para “{}”",
                        "No results found for “{}”", "Nada para “{}”"));
        assertEquals(
                "Ver todo para “Love · Home · Love”",
                Lang.view(SearchRow.allResults("Love · Home · Love").title));
        SearchRow nothing =
                SearchRows.results("Love · Home · Love", new SearchApi.Page(), SearchFilter.TOP, false, false)
                        .get(0);
        assertEquals("Nada para “Love · Home · Love”", Lang.view(nothing.title));
    }

    /** A song or an artist called like one of the app's words, such as "Hide" by Creed, keeps that name. */
    @Test
    public void namesInTheResultsAreNotTranslated() throws Exception {
        TestLanguage.use(context, "pt-BR", Map.of("Hide", "Ocultar", "Home", "Início", "Song", "Música"));
        SearchPage page = search("hide");
        SearchApi.Hit song = hits(SearchApi.TRACK, 1).get(0);
        song.title = "Hide";
        song.artists = "Home";
        SearchEntryRow row = new SearchEntryRow(controller.get(), page, new SearchStyle(controller.get()));
        row.show(SearchRow.of(song, true));
        List<String> texts = new ArrayList<>();
        addTexts(row.view, texts);
        assertTrue(texts.toString(), texts.containsAll(List.of("Hide", "Música • Home")));
    }

    private static void addTexts(View view, List<String> texts) {
        if (view instanceof TextView text) {
            texts.add(text.getText().toString());
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                addTexts(group.getChildAt(i), texts);
            }
        }
    }

    /** Vowel signs (Hindi, Thai) and voiced sounds (Japanese) are marks as accents are, but make other words. */
    @Test
    public void wordsThatDifferInAVowelSignAreDifferentSearches() {
        assertNotEquals(SearchApi.norm("दिल"), SearchApi.norm("दल"));
        assertNotEquals(SearchApi.norm("กิน"), SearchApi.norm("กัน"));
        assertNotEquals(SearchApi.norm("パパ"), SearchApi.norm("ハハ"));
        assertEquals("beyonce", SearchApi.norm("Beyoncé"));
        assertEquals(SearchApi.norm("Ёлка"), SearchApi.norm("елка"));
        assertEquals(SearchApi.norm("حُبّ"), SearchApi.norm("حب"));
    }

    @Test
    public void aFilterChosenLongAfterTheSearchAsksForTheResultsAgain() throws Exception {
        known("abba", 3, 3);
        SearchPage page = search("abba");
        assertFalse(showsProgress(page));

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10));
        page.choose(SearchFilter.ARTISTS);
        assertTrue("the outline of rows is shown for results on their way", showsProgress(page));

        page.submit("abba");
        known("abba", 3, 3);
        page.choose(SearchFilter.SONGS);
        idle();
        assertEquals(3, find(page.view(), ListView.class).getAdapter().getCount());
    }

    @Test
    public void albumsWithOneNameAreRememberedApart() throws Exception {
        SearchPage page = search("greatest hits");
        for (String artist : List.of("Queen", "ABBA")) {
            SearchApi.Hit album = new SearchApi.Hit();
            album.type = SearchApi.ALBUM;
            album.title = "Greatest Hits";
            album.artists = artist;
            album.id = "album" + artist;
            page.actions().open(SearchRow.of(album, true));
        }
        List<RecentItem> recents = new SearchHistory(context).all();
        assertEquals(List.of("albumABBA", "albumQueen"), recents.stream().map(RecentItem::getKey).toList());
        assertEquals("albumABBA", RecentItemsPrefKt.getCatalogId(recents.get(0)));
    }
}
