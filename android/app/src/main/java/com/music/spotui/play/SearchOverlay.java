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
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Framework component for search overlay. */
public final class SearchOverlay {
    private static final String TAG = "SearchOverlay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final int RECENTS = 0;
    private static final int TYPED = 1;
    private static final int FULL = 2;

    private static final int V_HEADER = 0;
    private static final int V_QUERY = 1;
    private static final int V_ROW = 2;
    private static final int V_CLEAR = 3;
    private static final int V_ALL = 4;
    private static final int V_MESSAGE = 5;
    private static final int V_SKELETON = 6;
    private static final int VIEW_TYPES = 7;

    private static final int CHIP_TOP = 0;
    private static final int CHIP_SONGS = 1;
    private static final int CHIP_ARTISTS = 2;
    private static final int CHIP_PLAYLISTS = 3;
    private static final int CHIP_ALBUMS = 4;
    private static final int CHIP_PODCASTS = 5;
    private static final String[] CHIP_NAMES = {"Top", "Songs", "Artists", "Playlists", "Albums", "Podcasts & Shows"};

    private static final int BACK = 0;
    private static final int LEAVE = 1;
    private static final long RESTORE_MS = 30L * 60L * 1000L;

    private static Object vm;
    private static Object context;
    private static Object nav;
    private static Object queryState;
    private static Object focusState;
    private static Object hiddenState;
    /** Activity whose destruction clears the references above; see {@link #released}. */
    private static java.lang.ref.WeakReference<Activity> watched = new java.lang.ref.WeakReference<>(null);

    private static Activity owner;
    private static FrameLayout content;
    private static FrameLayout root;
    private static View accessibilityBackground;
    private static int previousAccessibility;
    private static LinearLayout header;
    private static EditText input;
    private static ImageView clear;
    private static HorizontalScrollView chipScroll;
    private static LinearLayout chipRow;
    private static Bar bar;
    private static ListView listView;
    private static Adapter adapter;
    private static OnBackPressedCallback backCallback;
    private static ViewTreeObserver.OnGlobalLayoutListener layoutListener;
    private static Object destinationListener;
    private static Dialog sheet;

    private static int mode;
    private static String text = "";
    private static String fullQuery = "";
    private static int chip;
    private static String chipKey = "";
    private static String shownKey = "";
    private static long closedAt;
    private static int generation;
    private static String pending;
    private static int inFlight;
    private static String failedKey = "";
    private static boolean loadingFull;
    private static String fullError;
    private static final Runnable CONNECTION_CHANGED = () -> {
        if (root == null) return;
        if (!offline()) {
            failedKey = "";
            if (mode == TYPED) request(text);
            if (mode == FULL && SearchApi.cachedFull(SearchApi.norm(fullQuery)) == null) loadFull(fullQuery);
        }
        render();
        busy();
    };
    private static int playingId;
    private static boolean opening;
    private static boolean settling;
    private static Restore restore;

    private static float density = 2.75f;
    private static int cBg;
    private static int cHeader;
    private static int cField;
    private static int cText;
    private static int cSub;
    private static int cAccent;
    private static int cBrand;
    private static int cLine;
    private static Typeface fRegular;
    private static Typeface fBold;
    private static Typeface fTitle;

    private SearchOverlay() {
    }

    static final class Restore {
        String text = "";
        int mode;
        String fullQuery = "";
        int chip;
        int first;
        int top;
        long at;
    }

    static final class Row {
        int view;
        String title = "";
        String subtitle = "";
        String image = "";
        int shape;
        boolean explicit;
        boolean more;
        boolean like;
        boolean remove;
        boolean retry;
        int songId;
        SearchApi.Hit hit;
        Object recent;

        Row(int view) {
            this.view = view;
        }
    }

    public static void prepare() {
        hidden();
    }

    public static void capture(Object viewModel, Object ctx, Object navController, Object query) {
        vm = viewModel;
        context = ctx;
        nav = navController;
        queryState = query;
        watch(activity());
        if (root != null && !root.isAttachedToWindow() && !opening) {
            drop();
        }
        final Restore r = restore;
        if (root == null && r != null && !opening) {
            restore = null;
            if (SystemClock.elapsedRealtime() - r.at < RESTORE_MS) {
                opening = true;
                MAIN.post(new Runnable() {
                    public void run() {
                        opening = false;
                        if (root == null && vm != null) {
                            try {
                                open(r);
                            } catch (Throwable error) {
                                Log.w(TAG, "restore failed", error);
                                drop();
                            }
                        }
                    }
                });
            } else {
                MAIN.post(new Runnable() {
                    public void run() {
                        if (root == null) {
                            setHidden(false);
                        }
                    }
                });
            }
        }
    }

    public static void focusState(Object state) {
        focusState = state;
    }

    /**
     * Observes the destruction of the activity that supplied the captured references. Only the
     * most recent activity is observed; an activity that is already observed is not registered twice.
     */
    private static void watch(final Activity activity) {
        if (!(activity instanceof androidx.lifecycle.LifecycleOwner) || watched.get() == activity) {
            return;
        }
        watched = new java.lang.ref.WeakReference<>(activity);
        ((androidx.lifecycle.LifecycleOwner) activity).getLifecycle().addObserver(new androidx.lifecycle.DefaultLifecycleObserver() {
            @Override
            public void onDestroy(androidx.lifecycle.LifecycleOwner source) {
                source.getLifecycle().removeObserver(this);
                released(activity);
            }
        });
    }

    /**
     * Clears the references taken from a destroyed activity.
     *
     * The view model, context, navigation controller and the screen's state holders all belong to
     * that activity, so keeping them in these static fields kept the whole destroyed activity in
     * memory, for example after the main screen is released while the app is hidden. An overlay
     * that is still open is closed as when the user leaves Search, so its query, results page and
     * scroll position are restored when the activity is created again and Search is shown.
     */
    private static void released(Activity activity) {
        if (owner == activity && root != null) {
            try {
                close(LEAVE);
            } catch (Throwable error) {
                Log.w(TAG, "close on destroy failed", error);
                drop();
            }
        }
        if (activity() == activity) {
            vm = null;
            context = null;
            nav = null;
            queryState = null;
            focusState = null;
        }
        if (watched.get() == activity) {
            watched.clear();
        }
    }

    public static boolean composeHidden() {
        Object state = hidden();
        return state != null && Boolean.TRUE.equals(Refl.stateValue(state));
    }

    public static void focus(boolean focused) {
        if (!focused) {
            return;
        }
        requestOpen(true);
    }

    /**
     * Opens the full-screen search overlay immediately in response to an explicit
     * tap on the search bar, skipping the post-close debounce used for passive
     * focus restoration events.
     */
    public static void openNow() {
        requestOpen(false);
    }

    static final class FocusGuard {
        private FocusGuard() {
        }

        static boolean shouldDeferOpen(boolean respectCloseDebounce, long nowMs, long lastClosedAtMs) {
            return respectCloseDebounce && lastClosedAtMs > 0L && nowMs - lastClosedAtMs < 700L;
        }
    }

    private static void requestOpen(boolean respectCloseDebounce) {
        if (vm == null || opening) {
            return;
        }
        if (root != null && !root.isAttachedToWindow()) {
            drop();
        }
        if (root != null || FocusGuard.shouldDeferOpen(respectCloseDebounce, SystemClock.elapsedRealtime(), closedAt)) {
            return;
        }
        opening = true;
        MAIN.post(new Runnable() {
            public void run() {
                opening = false;
                if (root != null) {
                    return;
                }
                try {
                    open(null);
                } catch (Throwable error) {
                    Log.w(TAG, "open failed", error);
                    drop();
                }
            }
        });
    }

    public static void likesChanged() {
        MAIN.post(new Runnable() {
            public void run() {
                if (adapter != null) {
                    refreshPlaying();
                    adapter.notifyDataSetChanged();
                }
            }
        });
    }

    private static Object hidden() {
        if (hiddenState == null && Looper.myLooper() == Looper.getMainLooper()) {
            try {
                hiddenState = androidx.compose.runtime.SnapshotStateKt.mutableStateOf(
                        Boolean.FALSE, androidx.compose.runtime.SnapshotStateKt.structuralEqualityPolicy());
            } catch (Throwable error) {
                Log.w(TAG, "hidden state failed: " + error);
            }
        }
        return hiddenState;
    }

    private static void setHidden(boolean value) {
        Object state = hidden();
        if (state != null && !Boolean.valueOf(value).equals(Refl.stateValue(state))) {
            Refl.setState(state, Boolean.valueOf(value));
        }
    }

    private static Activity activity() {
        Context c = context instanceof Context ? (Context) context : null;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private static int dp(float value) {
        return Math.round(value * density);
    }

    private static int theme(String name, int fallback) {
        try {
            Class<?> colors = Class.forName("com.music.spotui.ui.theme.ColorKt");
            Object value = colors.getMethod(name).invoke(null);
            Class<?> graphics = Class.forName("androidx.compose.ui.graphics.ColorKt");
            Method toArgb = graphics.getMethod("toArgb-8_81llA", long.class);
            return ((Integer) toArgb.invoke(null, value)).intValue();
        } catch (Throwable error) {
            return fallback;
        }
    }

    private static Typeface font(Context c, String name, Typeface fallback) {
        Resources res = c.getResources();
        int id = 0;
        if ("montserrat_regular".equals(name)) {
            id = com.music.spotui.R.font.montserrat_regular;
        } else if ("montserrat_bold".equals(name)) {
            id = com.music.spotui.R.font.montserrat_bold;
        } else if ("montserrat_extrabold".equals(name)) {
            id = com.music.spotui.R.font.montserrat_extrabold;
        }
        if (id == 0) {
            id = res.getIdentifier(name, "font", c.getPackageName());
        }
        if (id == 0) {
            // Fall back to the installed application id, which differs from the code namespace.
            id = res.getIdentifier(name, "font", com.music.spotui.BuildConfig.APPLICATION_ID);
        }
        try {
            if (id != 0) {
                Typeface face = res.getFont(id);
                if (face != null) {
                    return face;
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static void style(Activity a) {
        density = a.getResources().getDisplayMetrics().density;
        cBg = theme("getAppBackground", com.music.spotui.stream.ThemeStore.map(0xFF182225));
        cHeader = theme("getZiroSurface", com.music.spotui.stream.ThemeStore.map(0xFF202B2F));
        cField = theme("getZiroSurfaceSoft", com.music.spotui.stream.ThemeStore.map(0xFF344044));
        cText = theme("getZiroTextPrimary", com.music.spotui.stream.ThemeStore.map(0xFFC8ECFA));
        cSub = theme("getZiroTextSecondary", com.music.spotui.stream.ThemeStore.map(0xFF829AA5));
        cAccent = theme("getZiroAccent", com.music.spotui.stream.ThemeStore.map(0xFFBEEBFF));
        cBrand = theme("getZiroRed", com.music.spotui.stream.ThemeStore.map(0xFFFF5364));
        cLine = theme("getZiroOutline", com.music.spotui.stream.ThemeStore.map(0xFF405158));
        if (fRegular == null) {
            fRegular = font(a, "montserrat_regular", Typeface.DEFAULT);
            fBold = font(a, "montserrat_bold", Typeface.DEFAULT_BOLD);
            fTitle = font(a, "montserrat_extrabold", fBold);
        }
    }

    private static Drawable ripple(boolean bounded) {
        ColorStateList tint = ColorStateList.valueOf(0x24FFFFFF);
        return new RippleDrawable(tint, null, bounded ? new ColorDrawable(Color.WHITE) : null);
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private static TextView label(Context c, float sp, int color, Typeface face) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(face);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private static ImageView icon(Context c, int kind, int color, float sizeDp, int second) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new SearchIcons(kind, color, dp(sizeDp), second));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setBackground(ripple(false));
        return v;
    }

    private static void open(Restore r) {
        final Activity activity = activity();
        if (activity == null) {
            return;
        }
        FrameLayout host = (FrameLayout) activity.findViewById(android.R.id.content);
        if (host == null) {
            return;
        }
        style(activity);
        owner = activity;
        content = host;
        settling = true;
        generation++;
        inFlight = 0;
        pending = null;
        failedKey = "";
        loadingFull = false;
        fullError = null;
        chipKey = "";
        shownKey = "";
        restoreFirst = -1;

        root = new FrameLayout(activity);
        com.music.spotui.update.NetworkNotice.addConnectivityListener(CONNECTION_CHANGED);
        root.setBackgroundColor(cBg);
        root.setClickable(true);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(cHeader);
        header.setClickable(true);
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, 0, dp(16), 0);
        ImageView back = icon(activity, SearchIcons.BACK, cText, 24, 0);
        com.music.spotui.stream.Lang.describe(back, "Back");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                close(BACK);
            }
        });
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(56)));

        FrameLayout field = new FrameLayout(activity);
        field.setBackground(round(cField, dp(19)));
        input = new EditText(activity);
        input.setBackground(null);
        input.setSingleLine(true);
        com.music.spotui.stream.Lang.setHint(input, "What do you want to listen to?");
        input.setHintTextColor(cSub);
        input.setTextColor(cText);
        input.setTypeface(fRegular);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setPadding(dp(16), 0, dp(42), 0);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setHighlightColor((cBrand & 0x00FFFFFF) | 0x66000000);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(cBrand);
            cursor.setSize(dp(2), dp(20));
            input.setTextCursorDrawable(cursor);
        }
        field.addView(input, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        clear = icon(activity, SearchIcons.CLEAR, cSub, 22, cField);
        com.music.spotui.stream.Lang.describe(clear, "Clear search");
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (input != null) {
                    input.setText("");
                    input.requestFocus();
                    showKeyboard();
                }
            }
        });
        field.addView(clear, new FrameLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL));
        top.addView(field, new LinearLayout.LayoutParams(0, dp(38), 1f));
        header.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // The chips fade out at an edge where more of them wait, like the filter rows elsewhere.
        chipScroll.setHorizontalFadingEdgeEnabled(true);
        chipScroll.setFadingEdgeLength(dp(28));
        chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(dp(16), dp(2), dp(8), dp(12));
        chipScroll.addView(chipRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chipScroll.setVisibility(View.GONE);
        header.addView(chipScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar = new Bar(activity);
        header.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        column.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listView = new ListView(activity);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        listView.setCacheColorHint(Color.TRANSPARENT);
        listView.setVerticalScrollBarEnabled(false);
        listView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        listView.setClipToPadding(false);
        listView.setPadding(0, dp(4), 0, dp(24));
        adapter = new Adapter(activity);
        try {
            View extensionResults = com.music.spotui.ui.extensions.OrpheonSearchFooter.create(activity, nav);
            if (extensionResults != null) {
                listView.addFooterView(extensionResults, null, false);
            }
        } catch (Throwable ignored) {
        }
        listView.setAdapter(adapter);
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) {
                    hideKeyboard();
                    // A list the listener has started to move is not put back to the saved place.
                    restoreFirst = -1;
                }
            }

            public void onScroll(AbsListView view, int first, int visible, int total) {
            }
        });
        column.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View fade = new View(activity);
        GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {cBg & 0x00FFFFFF, cBg});
        fade.setBackground(shade);
        root.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18), Gravity.BOTTOM));

        View background = content.getChildAt(0);
        if (background != null) {
            accessibilityBackground = background;
            previousAccessibility = background.getImportantForAccessibility();
            background.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        View currentFocus = activity.getCurrentFocus();
        if (currentFocus != null) {
            currentFocus.clearFocus();
        }
        content.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        layoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            public void onGlobalLayout() {
                fit(null);
            }
        };
        content.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                fit(insets);
                return insets;
            }
        });
        if (Build.VERSION.SDK_INT >= 30) {
            root.setWindowInsetsAnimationCallback(new Motion());
        }
        fit(null);

        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(Editable s) {
                onText(s.toString());
            }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    submit(v.getText().toString());
                    return true;
                }
                return false;
            }
        });
        input.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has && !settling && mode == FULL && input != null && input.getText().length() > 0) {
                    String now = input.getText().toString().trim();
                    if (now.length() > 0) {
                        mode = TYPED;
                        text = now;
                        showChips(false);
                        render();
                        request(now);
                    }
                }
            }
        });
        backCallback = new OnBackPressedCallback(true) {
            public void handleOnBackPressed() {
                close(BACK);
            }
        };
        try {
            if (activity instanceof androidx.activity.ComponentActivity) {
                ((androidx.activity.ComponentActivity) activity).getOnBackPressedDispatcher().addCallback(backCallback);
            } else {
                Log.w(TAG, "back callback skipped: activity is not a ComponentActivity");
            }
        } catch (Throwable error) {
            Log.w(TAG, "back callback failed: " + error);
        }
        listen();
        setHidden(true);
        refreshPlaying();
        SearchApi.warm();

        if (r != null) {
            mode = r.mode;
            text = r.text;
            fullQuery = r.fullQuery;
            chip = r.chip;
            input.setText(mode == FULL ? r.fullQuery : r.text);
            input.setSelection(input.getText().length());
            clear.setVisibility(input.getText().length() > 0 ? View.VISIBLE : View.GONE);
            if (mode == FULL) {
                if (SearchApi.cachedFull(SearchApi.norm(fullQuery)) == null) {
                    loadFull(fullQuery);
                }
            } else if (mode == TYPED && !SearchApi.fresh(SearchApi.cachedSuggest(SearchApi.norm(text)))) {
                request(text);
            }
            render();
            // The saved position applies to the query's own rows. When its results have to be
            // loaded again (the cached page expired), the position waits for them instead of
            // being applied to the placeholder rows.
            restoreFirst = r.first;
            restoreTop = r.top;
            restoreKey = shownKey;
            applyRestore();
            listView.requestFocus();
        } else {
            mode = RECENTS;
            text = "";
            fullQuery = "";
            chip = CHIP_TOP;
            render();
            input.requestFocus();
            MAIN.postDelayed(new Runnable() {
                public void run() {
                    showKeyboard();
                }
            }, 60);
        }
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(140).start();
        MAIN.post(new Runnable() {
            public void run() {
                settling = false;
            }
        });
    }

    // Installed only on API 30 and later (see the SDK_INT check where the callback is set).
    @androidx.annotation.RequiresApi(30)
    private static final class Motion extends WindowInsetsAnimation.Callback {
        Motion() {
            super(DISPATCH_MODE_CONTINUE_ON_SUBTREE);
        }

        public WindowInsets onProgress(WindowInsets insets, List<WindowInsetsAnimation> running) {
            fit(insets);
            return insets;
        }
    }

    private static void fit(WindowInsets given) {
        if (root == null || content == null) {
            return;
        }
        WindowInsets wi = given != null ? given : content.getRootWindowInsets();
        int status = 0;
        int navBottom = 0;
        int ime = 0;
        if (wi != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                status = wi.getInsets(WindowInsets.Type.statusBars()).top;
                navBottom = wi.getInsets(WindowInsets.Type.navigationBars()).bottom;
                ime = wi.getInsets(WindowInsets.Type.ime()).bottom;
            } else {
                status = wi.getSystemWindowInsetTop();
                navBottom = wi.getStableInsetBottom();
                ime = Math.max(0, wi.getSystemWindowInsetBottom() - navBottom);
                if (ime > 0) {
                    ime += navBottom;
                }
            }
        }
        int bottom = com.music.spotui.stream.LookUi.searchBottom(root, Math.max(navBottom, ime), navBottom);
        if (root.getPaddingBottom() != bottom) {
            root.setPadding(0, 0, 0, bottom);
        }
        if (header.getPaddingTop() != status) {
            header.setPadding(0, status, 0, 0);
        }
    }

    private static void refreshPlaying() {
        try {
            playingId = vm instanceof com.music.spotui.ui.viewmodel.SearchViewModel
                    ? intOf(((com.music.spotui.ui.viewmodel.SearchViewModel) vm).getCurrentSongId().getValue())
                    : 0;
        } catch (Throwable error) {
            playingId = 0;
        }
    }

    private static void showKeyboard() {
        if (input == null) {
            return;
        }
        input.requestFocus();
        InputMethodManager imm = (InputMethodManager) input.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    private static void hideKeyboard() {
        if (input != null) {
            InputMethodManager imm = (InputMethodManager) input.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
            if (listView != null) {
                listView.requestFocus();
            }
        }
    }

    private static void listen() {
        if (!(nav instanceof androidx.navigation.NavController)) {
            return;
        }
        final int gen = generation;
        androidx.navigation.NavController.OnDestinationChangedListener listener =
                new androidx.navigation.NavController.OnDestinationChangedListener() {
                    @Override
                    public void onDestinationChanged(androidx.navigation.NavController controller,
                            androidx.navigation.NavDestination destination, android.os.Bundle arguments) {
                        String value = destination == null || destination.getRoute() == null ? "" : destination.getRoute();
                        // Any destination other than Search (an artist page, an album,
                        // Now Playing) takes the screen, so the overlay steps aside and
                        // remembers its query for the way back.
                        if (value.length() > 0 && !value.startsWith("search")) {
                            MAIN.post(new Runnable() {
                                public void run() {
                                    if (root != null && gen == generation) {
                                        close(LEAVE);
                                    }
                                }
                            });
                        }
                    }
                };
        try {
            ((androidx.navigation.NavController) nav).addOnDestinationChangedListener(listener);
            destinationListener = listener;
        } catch (Throwable error) {
            Log.w(TAG, "route listener failed: " + error);
            destinationListener = null;
        }
    }

    private static void unlisten() {
        if (destinationListener instanceof androidx.navigation.NavController.OnDestinationChangedListener
                && nav instanceof androidx.navigation.NavController) {
            try {
                ((androidx.navigation.NavController) nav).removeOnDestinationChangedListener(
                        (androidx.navigation.NavController.OnDestinationChangedListener) destinationListener);
            } catch (Throwable ignored) {
            }
        }
        destinationListener = null;
    }

    /**
     * Called when the mini-player moves or first appears. The overlay keeps its
     * bottom edge above the mini-player while the keyboard is hidden, so it
     * refits once the shell has laid the mini-player out.
     */
    public static void miniMoved() {
        if (root == null) {
            return;
        }
        MAIN.post(new Runnable() {
            public void run() {
                if (root != null) {
                    fit(null);
                }
            }
        });
    }

    private static void drop() {
        try {
            com.music.spotui.ui.extensions.OrpheonSearchFooter.release();
        } catch (Throwable ignored) {
        }
        try {
            if (backCallback != null) {
                backCallback.remove();
            }
        } catch (Throwable ignored) {
        }
        unlisten();
        try {
            if (content != null && layoutListener != null) {
                content.getViewTreeObserver().removeOnGlobalLayoutListener(layoutListener);
            }
            if (content != null && root != null) {
                content.removeView(root);
            }
        } catch (Throwable ignored) {
        }
        if (accessibilityBackground != null) {
            accessibilityBackground.setImportantForAccessibility(previousAccessibility);
            accessibilityBackground = null;
        }
        dismissSheet();
        backCallback = null;
        layoutListener = null;
        com.music.spotui.update.NetworkNotice.removeConnectivityListener(CONNECTION_CHANGED);
        root = null;
        header = null;
        input = null;
        clear = null;
        chipScroll = null;
        chipRow = null;
        if (bar != null) {
            bar.run(false);
        }
        bar = null;
        listView = null;
        adapter = null;
        content = null;
        owner = null;
        generation++;
        opening = false;
    }

    private static void close(int why) {
        if (root == null) {
            return;
        }
        if (why == LEAVE && (text.length() > 0 || mode == FULL)) {
            Restore r = new Restore();
            r.text = text;
            r.mode = mode;
            r.fullQuery = fullQuery;
            r.chip = chip;
            r.at = SystemClock.elapsedRealtime();
            if (listView != null) {
                r.first = listView.getFirstVisiblePosition();
                View child = listView.getChildAt(0);
                r.top = child == null ? 0 : child.getTop() - listView.getPaddingTop();
            }
            restore = r;
        } else {
            restore = null;
        }
        hideKeyboard();
        final boolean keepHidden = why == LEAVE && restore != null;
        drop();
        closedAt = SystemClock.elapsedRealtime();
        Refl.setState(queryState, "");
        Refl.setState(focusState, Boolean.FALSE);
        if (keepHidden) {
            return;
        }
        if (why == LEAVE) {
            MAIN.postDelayed(new Runnable() {
                public void run() {
                    if (root == null && restore == null) {
                        setHidden(false);
                    }
                }
            }, 700);
        } else {
            setHidden(false);
        }
    }

    private static void onText(String raw) {
        if (clear != null) {
            clear.setVisibility(raw.length() > 0 ? View.VISIBLE : View.GONE);
        }
        String q = raw.trim();
        if (mode == FULL && q.equals(fullQuery)) {
            text = q;
            return;
        }
        com.music.spotui.ui.extensions.OrpheonSearchFooter.setQuery("");
        if (q.equals(text) && mode != FULL) {
            return;
        }
        text = q;
        if (q.length() == 0) {
            mode = RECENTS;
            showChips(false);
            render();
            return;
        }
        mode = TYPED;
        showChips(false);
        render();
        if (!SearchApi.fresh(SearchApi.cachedSuggest(SearchApi.norm(q)))) {
            request(q);
        }
    }

    private static void request(String q) {
        if (offline()) return;
        pending = q;
        pump();
        busy();
    }

    private static void pump() {
        if (offline()) {
            pending = null;
            return;
        }
        while (inFlight < 2 && pending != null) {
            final String q = pending;
            pending = null;
            final String key = SearchApi.norm(q);
            if (SearchApi.fresh(SearchApi.cachedSuggest(key))) {
                continue;
            }
            inFlight++;
            final int gen = generation;
            SearchApi.POOL.execute(new Runnable() {
                public void run() {
                    Throwable failure = null;
                    try {
                        SearchApi.suggest(q);
                    } catch (Throwable error) {
                        failure = error;
                        Log.w(TAG, "suggest failed: " + error);
                    }
                    final Throwable err = failure;
                    MAIN.post(new Runnable() {
                        public void run() {
                            if (gen != generation || root == null) {
                                return;
                            }
                            inFlight = Math.max(0, inFlight - 1);
                            if (err != null) {
                                failedKey = key;
                            } else if (key.equals(failedKey)) {
                                failedKey = "";
                            }
                            if (mode == TYPED) {
                                String now = SearchApi.norm(text);
                                if (now.equals(key) || now.startsWith(key)) {
                                    render();
                                }
                            }
                            pump();
                            busy();
                        }
                    });
                }
            });
        }
    }

    private static void busy() {
        if (bar == null) {
            return;
        }
        if (offline()) {
            bar.run(false);
            return;
        }
        boolean on;
        if (mode == TYPED) {
            on = !SearchApi.fresh(SearchApi.cachedSuggest(SearchApi.norm(text))) && (inFlight > 0 || pending != null) && !SearchApi.norm(text).equals(failedKey);
        } else if (mode == FULL) {
            on = loadingFull;
        } else {
            on = false;
        }
        bar.run(on);
    }

    private static void submit(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.length() == 0 || input == null) {
            return;
        }
        mode = FULL;
        fullQuery = q;
        text = q;
        com.music.spotui.ui.extensions.OrpheonSearchFooter.setQuery(q);
        chip = CHIP_TOP;
        fullError = null;
        if (!input.getText().toString().trim().equals(q)) {
            input.setText(q);
        }
        input.setSelection(input.getText().length());
        hideKeyboard();
        if (SearchApi.cachedFull(SearchApi.norm(q)) == null) {
            loadFull(q);
        }
        render();
    }

    private static void loadFull(final String q) {
        if (offline()) return;
        loadingFull = true;
        fullError = null;
        busy();
        final int gen = generation;
        SearchApi.POOL.execute(new Runnable() {
            public void run() {
                Throwable failure = null;
                try {
                    SearchApi.full(q, 20);
                } catch (Throwable error) {
                    failure = error;
                    Log.w(TAG, "full search failed: " + error);
                }
                final Throwable err = failure;
                MAIN.post(new Runnable() {
                    public void run() {
                        if (gen != generation || root == null || !SearchApi.norm(q).equals(SearchApi.norm(fullQuery))) {
                            return;
                        }
                        loadingFull = false;
                        fullError = err == null ? null : "failed";
                        render();
                        busy();
                    }
                });
            }
        });
    }

    private static void showChips(boolean show) {
        if (chipScroll != null) {
            chipScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (!show) {
            chipKey = "";
        }
    }

    private static List<Integer> chipsFor(SearchApi.Page p) {
        Set<Integer> out = new LinkedHashSet<Integer>();
        out.add(Integer.valueOf(CHIP_TOP));
        for (String name : p.order) {
            int c = -1;
            if (name.equals("TRACKS")) {
                c = CHIP_SONGS;
            } else if (name.equals("ARTISTS")) {
                c = CHIP_ARTISTS;
            } else if (name.equals("PLAYLISTS")) {
                c = CHIP_PLAYLISTS;
            } else if (name.equals("ALBUMS")) {
                c = CHIP_ALBUMS;
            } else if (name.equals("PODCASTS") || name.equals("EPISODES") || name.equals("AUDIOBOOKS")) {
                c = CHIP_PODCASTS;
            }
            if (c > 0 && !listFor(p, c).isEmpty()) {
                out.add(Integer.valueOf(c));
            }
        }
        int[] fallback = {CHIP_SONGS, CHIP_ARTISTS, CHIP_PLAYLISTS, CHIP_ALBUMS, CHIP_PODCASTS};
        for (int c : fallback) {
            if (!listFor(p, c).isEmpty()) {
                out.add(Integer.valueOf(c));
            }
        }
        return new ArrayList<Integer>(out);
    }

    private static void buildChips(SearchApi.Page p) {
        if (chipRow == null) {
            return;
        }
        final List<Integer> chips = chipsFor(p);
        String key = p.query + "|" + chips + "|" + chip;
        if (key.equals(chipKey)) {
            return;
        }
        chipKey = key;
        chipRow.removeAllViews();
        Context c = chipRow.getContext();
        for (final Integer value : chips) {
            boolean on = value.intValue() == chip;
            TextView t = label(c, 14, on ? cBg : cText, on ? fBold : fRegular);
            com.music.spotui.stream.Lang.setText(t, CHIP_NAMES[value.intValue()]);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(14), 0, dp(14), 0);
            GradientDrawable bg = round(on ? cBrand : cField, dp(16));
            t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24FFFFFF), bg, null));
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (chip != value.intValue()) {
                        chip = value.intValue();
                        render();
                        if (listView != null) {
                            listView.setSelection(0);
                        }
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            lp.rightMargin = dp(8);
            chipRow.addView(t, lp);
        }
    }

    private static List<SearchApi.Hit> listFor(SearchApi.Page p, int c) {
        List<SearchApi.Hit> out = new ArrayList<SearchApi.Hit>();
        switch (c) {
            case CHIP_SONGS:
                out.addAll(p.tracks);
                break;
            case CHIP_ARTISTS:
                out.addAll(p.artists);
                break;
            case CHIP_PLAYLISTS:
                out.addAll(p.playlists);
                break;
            case CHIP_ALBUMS:
                out.addAll(p.albums);
                break;
            case CHIP_PODCASTS:
                out.addAll(p.shows);
                out.addAll(p.episodes);
                break;
            default: {
                Map<String, SearchApi.Hit> seen = new java.util.LinkedHashMap<String, SearchApi.Hit>();
                put(seen, p.top, 8);
                put(seen, p.tracks, 8);
                put(seen, p.artists, 3);
                put(seen, p.playlists, 4);
                put(seen, p.albums, 4);
                put(seen, p.shows, 3);
                put(seen, p.episodes, 2);
                out.addAll(seen.values());
                break;
            }
        }
        return out;
    }

    private static void put(Map<String, SearchApi.Hit> seen, List<SearchApi.Hit> from, int limit) {
        int n = 0;
        for (SearchApi.Hit h : from) {
            if (n >= limit) {
                break;
            }
            String k = h.type + ":" + h.uri;
            if (!seen.containsKey(k)) {
                seen.put(k, h);
                n++;
            }
        }
    }

    private static Row header(String title) {
        Row r = new Row(V_HEADER);
        r.title = title;
        return r;
    }

    private static Row message(String title, String subtitle, boolean retry) {
        Row r = new Row(V_MESSAGE);
        r.title = title;
        r.subtitle = subtitle;
        r.retry = retry;
        return r;
    }

    private static Row hitRow(SearchApi.Hit h, boolean typed) {
        Row r = new Row(V_ROW);
        r.hit = h;
        r.title = h.title;
        r.subtitle = h.subtitle(typed);
        r.image = h.image;
        r.shape = h.shape;
        r.explicit = h.explicit;
        if (h.type == SearchApi.TRACK) {
            r.more = true;
            r.like = true;
            r.songId = stableId("track:" + h.id);
        } else if (h.type == SearchApi.EPISODE) {
            r.more = true;
            r.songId = stableId("episode:" + h.id);
        }
        return r;
    }

    private static void render() {
        if (adapter == null) {
            return;
        }
        refreshPlaying();
        List<Row> rows = new ArrayList<Row>();
        String key;
        if (mode == RECENTS) {
            key = "R";
            renderRecents(rows);
        } else if (mode == TYPED) {
            key = "T:" + SearchApi.norm(text);
            renderTyped(rows);
        } else {
            key = "F:" + SearchApi.norm(fullQuery) + ":" + chip;
            renderFull(rows);
        }
        adapter.set(rows);
        if (!key.equals(shownKey)) {
            boolean jump = !(key.startsWith("T:") && shownKey.startsWith("T:"));
            shownKey = key;
            if (listView != null && (jump || listView.getFirstVisiblePosition() > 0)) {
                listView.setSelection(0);
            }
        }
        if (restoreFirst >= 0) {
            if (key.equals(restoreKey)) applyRestore();
            else restoreFirst = -1;
        }
        busy();
    }

    /** List position saved with a restored overlay, waiting for its query's rows; -1 when none waits. */
    private static int restoreFirst = -1;
    private static int restoreTop;
    private static String restoreKey = "";

    /** Applies the waiting list position once the restored query's own rows are shown. */
    private static void applyRestore() {
        if (restoreFirst < 0 || listView == null) return;
        boolean ready;
        if (mode == FULL) ready = SearchApi.cachedFull(SearchApi.norm(fullQuery)) != null;
        // The typed results are shown from the stored copy even when it is old (renderTyped), so
        // the position applies as soon as that copy is on screen, also without a connection.
        else if (mode == TYPED) ready = SearchApi.cachedSuggest(SearchApi.norm(text)) != null;
        else ready = true;
        if (!ready) return;
        final int first = restoreFirst;
        final int offset = restoreTop;
        restoreFirst = -1;
        listView.post(new Runnable() {
            public void run() {
                if (listView != null) {
                    listView.setSelectionFromTop(first, offset);
                }
            }
        });
    }

    private static void renderRecents(List<Row> rows) {
        showChips(false);
        List<Object> recents = recents();
        if (recents.isEmpty()) {
            rows.add(message("Play what you love", "Search for artists, songs, podcasts, and more.", false));
            return;
        }
        rows.add(header("Recents"));
        for (Object recent : recents) {
            String type = str(recent, "getType");
            Row r = new Row(V_ROW);
            r.recent = recent;
            r.title = str(recent, "getName");
            r.image = str(recent, "getImage");
            r.subtitle = recentSubtitle(recent, type);
            r.shape = type.equals("artist") ? SearchApi.ROUND : (type.equals("show") ? SearchApi.SOFT : SearchApi.SQUARE);
            boolean episode = str(recent, "getSongUrl").startsWith("episode:");
            r.explicit = type.equals("song") && Boolean.TRUE.equals(prop(recent, "getExplicit"));
            r.like = type.equals("song") && !episode;
            r.songId = intOf(prop(recent, "getSongId"));
            r.remove = true;
            rows.add(r);
        }
        rows.add(new Row(V_CLEAR));
    }

    private static void renderTyped(List<Row> rows) {
        showChips(false);
        String key = SearchApi.norm(text);
        SearchApi.Result exact = SearchApi.cachedSuggest(key);
        List<SearchApi.Hit> hits;
        if (exact != null) {
            hits = exact.hits;
        } else {
            SearchApi.Result prefix = SearchApi.bestPrefix(key);
            hits = prefix == null ? new ArrayList<SearchApi.Hit>() : filter(prefix.hits, key);
        }
        int queries = 0;
        for (SearchApi.Hit h : hits) {
            if (h.type == SearchApi.QUERY && queries < 5) {
                Row r = new Row(V_QUERY);
                r.hit = h;
                r.title = h.title;
                rows.add(r);
                queries++;
            }
        }
        int entities = 0;
        for (SearchApi.Hit h : hits) {
            if (h.type != SearchApi.QUERY && entities < 16) {
                rows.add(hitRow(h, true));
                entities++;
            }
        }
        if (offline()) {
            boolean empty = rows.isEmpty();
            rows.add(0, message(empty ? "No matching downloads" : "Searching your downloads",
                    "Connect to the internet to search the full catalog.", false));
            return;
        }
        if (rows.isEmpty()) {
            if (exact != null) {
                rows.add(message("No results found for “" + text + "”", "Check the spelling, or try different keywords.", false));
                return;
            }
            if (key.equals(failedKey)) {
                rows.add(message("Couldn't load results", "Check your connection, then try again.", true));
                return;
            }
            for (Object recent : recents()) {
                if (SearchApi.norm(str(recent, "getName") + " " + str(recent, "getSinger")).contains(key)) {
                    Row r = new Row(V_ROW);
                    String type = str(recent, "getType");
                    r.recent = recent;
                    r.title = str(recent, "getName");
                    r.image = str(recent, "getImage");
                    r.subtitle = recentSubtitle(recent, type);
                    r.shape = type.equals("artist") ? SearchApi.ROUND : (type.equals("show") ? SearchApi.SOFT : SearchApi.SQUARE);
                    rows.add(r);
                }
            }
            if (rows.isEmpty()) {
                for (int i = 0; i < 6; i++) {
                    rows.add(new Row(V_SKELETON));
                }
                return;
            }
        }
        Row all = new Row(V_ALL);
        all.title = "View all results for “" + text + "”";
        rows.add(all);
    }

    private static List<SearchApi.Hit> filter(List<SearchApi.Hit> hits, String key) {
        List<SearchApi.Hit> out = new ArrayList<SearchApi.Hit>();
        String[] words = key.split(" ");
        for (SearchApi.Hit h : hits) {
            if (h.type == SearchApi.QUERY) {
                if (SearchApi.norm(h.title).startsWith(key)) {
                    out.add(h);
                }
                continue;
            }
            String hay = SearchApi.norm(h.title + " " + h.artists + " " + h.detail);
            boolean all = true;
            for (String w : words) {
                if (w.length() > 0 && !hay.contains(w)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                out.add(h);
            }
        }
        return out;
    }

    private static void renderFull(List<Row> rows) {
        SearchApi.Page p = SearchApi.cachedFull(SearchApi.norm(fullQuery));
        if (offline()) {
            showChips(false);
            boolean hasDownloads = p != null && !p.tracks.isEmpty();
            rows.add(message(hasDownloads ? "Searching your downloads" : "No matching downloads",
                    "Connect to the internet to search the full catalog.", false));
            if (hasDownloads) {
                for (SearchApi.Hit hit : p.tracks) rows.add(hitRow(hit, false));
            }
            return;
        }
        if (p == null) {
            showChips(false);
            if (fullError != null) {
                rows.add(message("Couldn't load results", "Check your connection, then try again.", true));
            } else {
                for (int i = 0; i < 7; i++) {
                    rows.add(new Row(V_SKELETON));
                }
            }
            return;
        }
        List<Integer> chips = chipsFor(p);
        if (!chips.contains(Integer.valueOf(chip))) {
            chip = CHIP_TOP;
        }
        showChips(chips.size() > 1);
        buildChips(p);
        for (SearchApi.Hit h : listFor(p, chip)) {
            rows.add(hitRow(h, chip == CHIP_TOP));
        }
        if (rows.isEmpty()) {
            rows.add(message("No results found for “" + fullQuery + "”", "Check the spelling, or try different keywords.", false));
        }
    }

    private static boolean offline() {
        return owner != null && com.music.spotui.update.NetworkNotice.isOffline(owner);
    }

    private static String recentSubtitle(Object recent, String type) {
        String singer = str(recent, "getSinger");
        String tail = singer.trim().length() == 0 ? "" : " • " + singer;
        if (type.equals("artist")) {
            return "Artist";
        }
        if (type.equals("album")) {
            return "Album" + tail;
        }
        if (type.equals("show")) {
            return "Podcast" + tail;
        }
        if (type.equals("playlist")) {
            return "Playlist" + tail;
        }
        if (str(recent, "getSongUrl").startsWith("episode:")) {
            return "Episode" + tail;
        }
        return "Song" + tail;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> recents() {
        try {
            return new ArrayList<Object>((List<Object>) (List<?>) com.music.spotui.data.preferences.RecentItemsPrefKt.getRecentItems((Context) context));
        } catch (Throwable error) {
            return new ArrayList<Object>();
        }
    }

    private static void recentCall(String name, Object recent) {
        if (recent == null && !name.equals("clearRecentItems")) {
            return;
        }
        try {
            if ("clearRecentItems".equals(name)) {
                com.music.spotui.data.preferences.RecentItemsPrefKt.clearRecentItems((Context) context);
            } else if ("addRecentItem".equals(name)) {
                com.music.spotui.data.preferences.RecentItemsPrefKt.addRecentItem((Context) context, (com.music.spotui.data.preferences.RecentItem) recent);
            } else if ("removeRecentItem".equals(name)) {
                com.music.spotui.data.preferences.RecentItemsPrefKt.removeRecentItem((Context) context, (com.music.spotui.data.preferences.RecentItem) recent);
            }
        } catch (Throwable error) {
            Log.w(TAG, name + " failed: " + error);
        }
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static Object newRecent(String type, String key, String name, String singer, String image, int songId, String album, String url, String sid, boolean explicit, int duration) {
        try {
            return new com.music.spotui.data.preferences.RecentItem(nz(type), nz(key), nz(name), nz(singer), nz(image), songId, nz(album), nz(url), nz(sid), explicit, duration);
        } catch (Throwable error) {
            Log.w(TAG, "recent failed: " + error);
            return null;
        }
    }

    private static int intOf(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private static String str(Object target, String getter) {
        Object value = prop(target, getter);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Reads a property of a recent item or a song row through its typed accessor.
     * R8 inlines and removes Kotlin property getters that only reflection would
     * call, so a name-based lookup on these app classes returns nothing in a
     * release build; the typed path keeps the getters referenced.
     */
    static Object prop(Object target, String getter) {
        if (target == null) {
            return null;
        }
        if (target instanceof com.music.spotui.data.preferences.RecentItem) {
            com.music.spotui.data.preferences.RecentItem r = (com.music.spotui.data.preferences.RecentItem) target;
            switch (getter) {
                case "getType": return r.getType();
                case "getKey": return r.getKey();
                case "getName": return r.getName();
                case "getSinger": return r.getSinger();
                case "getImage": return r.getImage();
                case "getSongId": return Integer.valueOf(r.getSongId());
                case "getSongAlbum": return r.getSongAlbum();
                case "getSongUrl": return r.getSongUrl();
                case "getSpotifyTrackId": return r.getSpotifyTrackId();
                case "getExplicit": return Boolean.valueOf(r.getExplicit());
                case "getDurationMs": return Integer.valueOf(r.getDurationMs());
                default: break;
            }
        } else if (target instanceof com.music.spotui.data.entity.SongsModel) {
            com.music.spotui.data.entity.SongsModel m = (com.music.spotui.data.entity.SongsModel) target;
            switch (getter) {
                case "getId": return Integer.valueOf(m.getId());
                case "getTitle": return m.getTitle();
                case "getSinger": return m.getSinger();
                case "getAlbum": return m.getAlbum();
                case "getCoverUri": return m.getCoverUri();
                case "getUrl": return m.getUrl();
                case "getSpotifyTrackId": return m.getSpotifyTrackId();
                case "getExplicit": return Boolean.valueOf(m.getExplicit());
                case "getDurationMs": return Integer.valueOf(m.getDurationMs());
                default: break;
            }
        }
        return Refl.call(target, getter);
    }

    private static int stableId(String key) {
        return key.hashCode() & Integer.MAX_VALUE;
    }

    private static Object songModel(int id, String title, String album, String singer, String cover, String url, String sid, boolean explicit, int duration) {
        try {
            return new com.music.spotui.data.entity.SongsModel(id, nz(title), nz(album), nz(singer), nz(cover), nz(url), nz(sid), explicit, duration);
        } catch (Throwable error) {
            Log.w(TAG, "song model failed: " + error);
            return null;
        }
    }

    private static String playQuery(String id, String title, String singer) {
        try {
            return com.music.spotui.di.SongPlayer.INSTANCE.buildSpotifyPlayQuery(nz(id), nz(title), nz(singer));
        } catch (Throwable error) {
            return "spotify:track:" + id;
        }
    }

    private static Object songOf(SearchApi.Hit h) {
        String title = h.title.length() > 128 ? h.title.substring(0, 128) : h.title;
        if (h.type == SearchApi.EPISODE) {
            String show = h.album.length() == 0 ? "Podcast" : h.album;
            return songModel(stableId("episode:" + h.id), h.title, show, show, h.image, "episode:" + h.id, "", false, 0);
        }
        return songModel(stableId("track:" + h.id), title, h.album, h.artists, h.image, playQuery(h.id, h.title, h.artists), h.id, h.explicit, h.durationMs);
    }

    private static Object songOfRecent(Object recent) {
        String url = str(recent, "getSongUrl");
        String sid = str(recent, "getSpotifyTrackId");
        if (url.trim().length() == 0 || (sid.trim().length() > 0 && !url.startsWith("spotify:track:"))) {
            url = playQuery(sid, str(recent, "getName"), str(recent, "getSinger"));
        }
        return songModel(intOf(prop(recent, "getSongId")), str(recent, "getName"), str(recent, "getSongAlbum"), str(recent, "getSinger"), str(recent, "getImage"), url, sid, Boolean.TRUE.equals(prop(recent, "getExplicit")), intOf(prop(recent, "getDurationMs")));
    }

    private static Object songRecent(Object song) {
        if (song == null) {
            return null;
        }
        String sid = str(song, "getSpotifyTrackId");
        String key = sid.trim().length() == 0 ? str(song, "getUrl") : sid;
        return newRecent("song", key, str(song, "getTitle"), str(song, "getSinger"), str(song, "getCoverUri"), intOf(prop(song, "getId")), str(song, "getAlbum"), str(song, "getUrl"), sid, Boolean.TRUE.equals(prop(song, "getExplicit")), intOf(prop(song, "getDurationMs")));
    }

    private static void play(Object song) {
        if (song == null) {
            return;
        }
        if (vm instanceof com.music.spotui.ui.viewmodel.SearchViewModel) {
            ((com.music.spotui.ui.viewmodel.SearchViewModel) vm)
                    .startRadioFromSong((com.music.spotui.data.entity.SongsModel) song);
        }
        if (context instanceof Context) {
            com.music.spotui.di.SongPlayer.INSTANCE.playSong(str(song, "getUrl"), (Context) context);
        }
        if (vm instanceof com.music.spotui.ui.viewmodel.SearchViewModel) {
            ((com.music.spotui.ui.viewmodel.SearchViewModel) vm).updateSongState(str(song, "getCoverUri"), str(song, "getTitle"),
                    str(song, "getSinger"), true, intOf(prop(song, "getId")), 0, str(song, "getAlbum"));
        }
        playingId = intOf(prop(song, "getId"));
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private static String route(String name, String first, String second) {
        try {
            if ("artistRoute".equals(name)) return com.music.spotui.ui.navigation.RoutesKt.artistRoute(nz(first), nz(second));
            if ("albumRoute".equals(name)) return com.music.spotui.ui.navigation.RoutesKt.albumRoute(nz(first), nz(second));
            if ("playlistRoute".equals(name)) return com.music.spotui.ui.navigation.RoutesKt.playlistRoute(nz(first), nz(second));
            if ("showRoute".equals(name)) return com.music.spotui.ui.navigation.RoutesKt.showRoute(nz(first), nz(second));
            if ("categoryRoute".equals(name)) return com.music.spotui.ui.navigation.RoutesKt.categoryRoute(nz(first), nz(second));
            return null;
        } catch (Throwable error) {
            Log.w(TAG, "route failed: " + error);
            return null;
        }
    }

    private static String pathSafe(String name) {
        String n = nz(name);
        if (n.indexOf('/') >= 0 || n.indexOf('?') >= 0 || n.indexOf('#') >= 0 || n.indexOf('%') >= 0 || n.indexOf('&') >= 0) {
            return Uri.encode(n);
        }
        return n;
    }

    private static void go(String route) {
        if (route == null) {
            return;
        }
        final Object controller = nav;
        dismissSheet();
        hideKeyboard();
        try {
            Class<?> type = Class.forName("androidx.navigation.NavController");
            for (Method m : type.getDeclaredMethods()) {
                if (m.getName().equals("navigate$default") && m.getParameterTypes().length == 6) {
                    m.invoke(null, controller, route, null, null, Integer.valueOf(6), null);
                    break;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "navigate failed: " + error);
        }
        MAIN.post(new Runnable() {
            public void run() {
                if (root != null) {
                    close(LEAVE);
                }
            }
        });
    }

    private static void remember(Object recent) {
        if (recent != null) {
            recentCall("addRecentItem", recent);
        }
    }

    private static void openHit(SearchApi.Hit h) {
        switch (h.type) {
            case SearchApi.QUERY:
                submit(h.title);
                break;
            case SearchApi.TRACK:
            case SearchApi.EPISODE: {
                Object song = songOf(h);
                remember(songRecent(song));
                hideKeyboard();
                play(song);
                break;
            }
            case SearchApi.ARTIST:
                remember(newRecent("artist", h.id.length() == 0 ? h.title : h.id, h.title, "", h.image, 0, "", "", "", false, 0));
                go(route("artistRoute", h.title, h.id));
                break;
            case SearchApi.ALBUM:
                remember(newRecent("album", h.title, h.title, h.artists, h.image, 0, "", "", "", false, 0));
                go(route("albumRoute", pathSafe(h.title), h.artists));
                break;
            case SearchApi.PLAYLIST:
                remember(newRecent("playlist", h.id, h.title, h.detail, h.image, 0, "", "", "", false, 0));
                go(route("playlistRoute", h.id, h.title));
                break;
            case SearchApi.SHOW:
                remember(newRecent("show", h.id, h.title, h.detail, h.image, 0, "", "", "", false, 0));
                // Audiobooks open their own page, which looks for a free recording.
                if ("Audiobook".equals(h.kind)) {
                    go(com.music.spotui.ui.navigation.RoutesKt.audiobookRoute(nz(h.id), nz(h.title), nz(h.detail), nz(h.image)));
                } else {
                    go(route("showRoute", h.id, h.title));
                }
                break;
            case SearchApi.GENRE:
                go(route("categoryRoute", h.title, h.title));
                break;
            default:
                break;
        }
    }

    private static void openRecent(Object recent) {
        String type = str(recent, "getType");
        String name = str(recent, "getName");
        String key = str(recent, "getKey");
        remember(recent);
        if (type.equals("artist")) {
            go(route("artistRoute", name, key.equals(name) ? "" : key));
        } else if (type.equals("show")) {
            go(route("showRoute", key, name));
        } else if (type.equals("album")) {
            go(route("albumRoute", pathSafe(name), str(recent, "getSinger")));
        } else if (type.equals("playlist")) {
            go(route("playlistRoute", key, name));
        } else if (type.equals("song")) {
            hideKeyboard();
            play(songOfRecent(recent));
            if (mode == RECENTS) {
                render();
            }
        }
    }

    private static boolean liked(int songId) {
        Context c = (Context) context;
        return songId != 0 && c != null && c.getSharedPreferences("LikedSongs", 0).contains(String.valueOf(songId));
    }

    private static void toggleLike(Object song) {
        if (song == null) {
            return;
        }
        try {
            int songId = intOf(prop(song, "getId"));
            final boolean now = !liked(songId);
            String sid = str(song, "getSpotifyTrackId");
            // The row changes only after Spotify confirms the change. The notice is
            // shown then; a failure notice is shown by SpotifySync itself.
            com.music.spotui.data.api.SpotifySync.INSTANCE.setLiked((Context) context, songId, sid, now,
                new kotlin.jvm.functions.Function1<Boolean, kotlin.Unit>() {
                    public kotlin.Unit invoke(Boolean applied) {
                        if (applied) {
                            LikeBus.failed(com.music.spotui.data.preferences.LikeToggle.INSTANCE.message(now));
                        }
                        return kotlin.Unit.INSTANCE;
                    }
                });
        } catch (Throwable error) {
            Log.w(TAG, "like failed: " + error);
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private static Object songFor(Row row) {
        if (row.hit != null) {
            return songOf(row.hit);
        }
        if (row.recent != null) {
            return songOfRecent(row.recent);
        }
        return null;
    }

    private static void dismissSheet() {
        Dialog d = sheet;
        sheet = null;
        if (d != null) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void options(final Row row) {
        com.music.spotui.stream.PlaybackArtists.searchSelection(row);
        final Activity a = owner;
        final Object song = songFor(row);
        if (a == null || song == null) {
            return;
        }
        hideKeyboard();
        dismissSheet();
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cHeader);
        float r = dp(18);
        bg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);
        box.setPadding(0, 0, 0, dp(12));

        View handle = new View(a);
        handle.setBackground(round(cLine, dp(2)));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.topMargin = dp(10);
        hp.bottomMargin = dp(6);
        box.addView(handle, hp);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(10), dp(16), dp(14));
        ImageView cover = new ImageView(a);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(round(cField, dp(4)));
        Shape shape = new Shape();
        shape.shape = row.shape;
        cover.setOutlineProvider(shape);
        cover.setClipToOutline(true);
        head.addView(cover, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.leftMargin = dp(14);
        TextView title = label(a, 16, cText, fBold);
        com.music.spotui.stream.Lang.setText(title, row.title);
        TextView sub = label(a, 14, cSub, fRegular);
        com.music.spotui.stream.Lang.setText(sub, str(song, "getSinger"));
        words.addView(title);
        words.addView(sub);
        head.addView(words, wp);
        box.addView(head);
        loadImage(cover, row.image, dp(52));

        View line = new View(a);
        line.setBackgroundColor(cLine);
        box.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.6f))));

        final boolean episode = str(song, "getUrl").startsWith("episode:");
        final int songId = intOf(prop(song, "getId"));
        final String sid = str(song, "getSpotifyTrackId");
        if (!episode) {
            final boolean on = liked(songId);
            option(box, on ? SearchIcons.CHECK : SearchIcons.ADD, on ? "Remove from Liked Songs" : "Add to Liked Songs", on ? cAccent : cSub, new Runnable() {
                public void run() {
                    toggleLike(song);
                }
            });
        }
        option(box, SearchIcons.QUEUE, "Add to queue", cSub, new Runnable() {
            public void run() {
                LocalShuffle.append(song);
                LikeBus.failed("Added to queue");
            }
        });
        final String album = str(song, "getAlbum");
        if (!episode && album.trim().length() > 0) {
            option(box, SearchIcons.ALBUM, "Go to album", cSub, new Runnable() {
                public void run() {
                    go(route("albumRoute", pathSafe(album), str(song, "getSinger")));
                }
            });
        }
        if (!episode) {
            final String singer = str(song, "getSinger");
            final String artistId = row.hit == null ? "" : row.hit.artistId;
            option(box, SearchIcons.ARTIST, "Go to artist", cSub, new Runnable() {
                public void run() {
                    int comma = singer.indexOf(',');
                    go(route("artistRoute", comma < 0 ? singer.trim() : singer.substring(0, comma).trim(), artistId));
                }
            });
        }
        if (sid.length() > 0 || episode) {
            option(box, SearchIcons.SHARE, "Share", cSub, new Runnable() {
                public void run() {
                    String link = episode ? "https://open.spotify.com/episode/" + str(song, "getUrl").substring(8) : "https://open.spotify.com/track/" + sid;
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_TEXT, link);
                    try {
                        a.startActivity(Intent.createChooser(send, "Share"));
                    } catch (Throwable error) {
                        Log.w(TAG, "share failed: " + error);
                    }
                }
            });
        }
        d.setContentView(box);
        d.setCanceledOnTouchOutside(true);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.6f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.setNavigationBarColor(cHeader);
        }
        sheet = d;
        d.show();
    }

    private static void option(LinearLayout box, int kind, String text, int iconColor, final Runnable action) {
        Context c = box.getContext();
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(16), 0);
        row.setBackground(ripple(true));
        ImageView glyph = new ImageView(c);
        glyph.setImageDrawable(new SearchIcons(kind, iconColor, dp(26), cHeader));
        glyph.setScaleType(ImageView.ScaleType.CENTER);
        row.addView(glyph, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView t = label(c, 16, cText, fRegular);
        com.music.spotui.stream.Lang.setText(t, text);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(18);
        row.addView(t, tp);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dismissSheet();
                action.run();
            }
        });
        box.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
    }

    private static final class Shape extends ViewOutlineProvider {
        int shape;

        public void getOutline(View v, Outline outline) {
            float radius;
            if (shape == SearchApi.ROUND) {
                radius = v.getWidth() / 2f;
            } else if (shape == SearchApi.SOFT) {
                radius = dp(8);
            } else {
                radius = dp(4);
            }
            outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
        }
    }

    private static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean on;
        private long start;

        Bar(Context c) {
            super(c);
            paint.setColor(cBrand);
        }

        void run(boolean value) {
            if (on == value) {
                return;
            }
            on = value;
            start = SystemClock.uptimeMillis();
            invalidate();
        }

        protected void onDraw(Canvas canvas) {
            if (!on) {
                return;
            }
            float w = getWidth();
            float t = ((SystemClock.uptimeMillis() - start) % 1100L) / 1100f;
            float span = w * 0.32f;
            float x = -span + (w + span) * t;
            rect.set(Math.max(0, x), 0, Math.min(w, x + span), getHeight());
            canvas.drawRoundRect(rect, getHeight() / 2f, getHeight() / 2f, paint);
            postInvalidateOnAnimation();
        }
    }

    private static final class Holder {
        ImageView cover;
        Shape shape;
        TextView title;
        TextView badge;
        TextView sub;
        ImageView more;
        ImageView like;
        ImageView remove;
        LinearLayout column;
        TextView text;
        ImageView fill;
        TextView second;
        TextView button;
    }

    private static final class Adapter extends BaseAdapter {
        private final Context ctx;
        private List<Row> rows = new ArrayList<Row>();

        Adapter(Context ctx) {
            this.ctx = ctx;
        }

        void set(List<Row> next) {
            rows = next;
            notifyDataSetChanged();
        }

        public int getCount() {
            return rows.size();
        }

        public Object getItem(int position) {
            return rows.get(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public int getViewTypeCount() {
            return VIEW_TYPES;
        }

        public int getItemViewType(int position) {
            return rows.get(position).view;
        }

        public boolean isEnabled(int position) {
            return false;
        }

        public View getView(int position, View convert, ViewGroup parent) {
            Row row = rows.get(position);
            View view = convert;
            if (view == null) {
                view = create(row.view);
            }
            bind(view, row);
            if (row.hit != null && parent != null) {
                SearchApi.Hit hit = row.hit;
                com.music.spotui.stream.ProviderBridge.current().searchRow(parent.getContext(), hit.uri, hit.id,
                        hit.title, hit.artists, hit.album, hit.durationMs);
            }
            return view;
        }

        private View create(int type) {
            Holder h = new Holder();
            View v;
            if (type == V_HEADER) {
                TextView t = label(ctx, 20, cText, fTitle);
                t.setPadding(dp(16), dp(18), dp(16), dp(8));
                h.text = t;
                v = t;
            } else if (type == V_QUERY) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), 0, 0, 0);
                row.setMinimumHeight(dp(52));
                row.setBackground(ripple(true));
                ImageView glyph = new ImageView(ctx);
                glyph.setImageDrawable(new SearchIcons(SearchIcons.SEARCH, cText, dp(24), 0));
                glyph.setScaleType(ImageView.ScaleType.CENTER);
                row.addView(glyph, new LinearLayout.LayoutParams(dp(30), dp(30)));
                TextView t = label(ctx, 16, cText, fRegular);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tp.leftMargin = dp(14);
                row.addView(t, tp);
                ImageView fill = icon(ctx, SearchIcons.FILL, cSub, 22, 0);
                com.music.spotui.stream.Lang.describe(fill, "Use this search");
                row.addView(fill, new LinearLayout.LayoutParams(dp(52), dp(52)));
                h.text = t;
                h.fill = fill;
                v = row;
            } else if (type == V_ROW) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(8), 0, dp(8));
                row.setMinimumHeight(dp(64));
                row.setBackground(ripple(true));
                ImageView cover = new ImageView(ctx);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackground(round(cField, 0));
                Shape shape = new Shape();
                cover.setOutlineProvider(shape);
                cover.setClipToOutline(true);
                row.addView(cover, new LinearLayout.LayoutParams(dp(48), dp(48)));
                LinearLayout column = new LinearLayout(ctx);
                column.setOrientation(LinearLayout.VERTICAL);
                column.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cp.leftMargin = dp(12);
                row.addView(column, cp);
                TextView title = label(ctx, 16, cText, fRegular);
                column.addView(title);
                LinearLayout subRow = new LinearLayout(ctx);
                subRow.setOrientation(LinearLayout.HORIZONTAL);
                subRow.setGravity(Gravity.CENTER_VERTICAL);
                TextView badge = label(ctx, 9, cBg, fBold);
                com.music.spotui.stream.Lang.setText(badge, "E");
                badge.setGravity(Gravity.CENTER);
                badge.setIncludeFontPadding(false);
                badge.setBackground(round(cSub, dp(2)));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(15), dp(15));
                bp.rightMargin = dp(6);
                subRow.addView(badge, bp);
                TextView sub = label(ctx, 14, cSub, fRegular);
                subRow.addView(sub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sp.topMargin = dp(2);
                column.addView(subRow, sp);
                ImageView more = icon(ctx, SearchIcons.MORE, cSub, 24, 0);
                com.music.spotui.stream.Lang.describe(more, "More options");
                row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
                ImageView like = new ImageView(ctx);
                like.setScaleType(ImageView.ScaleType.CENTER);
                like.setBackground(ripple(false));
                row.addView(like, new LinearLayout.LayoutParams(dp(48), dp(48)));
                ImageView remove = icon(ctx, SearchIcons.CLOSE, cSub, 24, 0);
                com.music.spotui.stream.Lang.describe(remove, "Remove");
                row.addView(remove, new LinearLayout.LayoutParams(dp(48), dp(48)));
                h.cover = cover;
                h.shape = shape;
                h.title = title;
                h.badge = badge;
                h.sub = sub;
                h.more = more;
                h.like = like;
                h.remove = remove;
                h.column = column;
                v = row;
            } else if (type == V_CLEAR) {
                FrameLayout frame = new FrameLayout(ctx);
                TextView t = label(ctx, 14, cText, fBold);
                com.music.spotui.stream.Lang.setText(t, "Clear recent searches");
                t.setGravity(Gravity.CENTER);
                t.setPadding(dp(18), 0, dp(18), 0);
                GradientDrawable border = new GradientDrawable();
                border.setStroke(Math.max(1, dp(1)), cSub);
                border.setCornerRadius(dp(18));
                t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24FFFFFF), border, round(Color.WHITE, dp(18))));
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36), Gravity.CENTER);
                p.topMargin = dp(22);
                p.bottomMargin = dp(28);
                frame.addView(t, p);
                h.button = t;
                v = frame;
            } else if (type == V_ALL) {
                TextView t = label(ctx, 16, cBrand, fBold);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(16), 0, dp(16), 0);
                t.setMinHeight(dp(60));
                t.setBackground(ripple(true));
                h.text = t;
                v = t;
            } else if (type == V_MESSAGE) {
                LinearLayout column = new LinearLayout(ctx);
                column.setOrientation(LinearLayout.VERTICAL);
                column.setGravity(Gravity.CENTER_HORIZONTAL);
                column.setPadding(dp(32), dp(64), dp(32), dp(24));
                TextView title = label(ctx, 20, cText, fTitle);
                title.setSingleLine(false);
                title.setMaxLines(3);
                title.setGravity(Gravity.CENTER);
                TextView sub = label(ctx, 15, cSub, fRegular);
                sub.setSingleLine(false);
                sub.setMaxLines(4);
                sub.setGravity(Gravity.CENTER);
                sub.setPadding(0, dp(8), 0, 0);
                sub.setLineSpacing(dp(2), 1f);
                column.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                column.addView(sub, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView button = label(ctx, 14, cBg, fBold);
                com.music.spotui.stream.Lang.setText(button, "Try again");
                button.setGravity(Gravity.CENTER);
                button.setPadding(dp(22), 0, dp(22), 0);
                button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), round(cText, dp(20)), null));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
                bp.topMargin = dp(20);
                column.addView(button, bp);
                h.title = title;
                h.second = sub;
                h.button = button;
                v = column;
            } else {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(8), dp(16), dp(8));
                row.setMinimumHeight(dp(64));
                View box = new View(ctx);
                box.setBackground(round(cField, dp(4)));
                row.addView(box, new LinearLayout.LayoutParams(dp(48), dp(48)));
                LinearLayout column = new LinearLayout(ctx);
                column.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cp.leftMargin = dp(12);
                View a = new View(ctx);
                a.setBackground(round(cField, dp(6)));
                column.addView(a, new LinearLayout.LayoutParams(dp(170), dp(12)));
                View b = new View(ctx);
                b.setBackground(round(cField, dp(6)));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(110), dp(10));
                bp.topMargin = dp(10);
                column.addView(b, bp);
                row.addView(column, cp);
                row.setAlpha(0.55f);
                v = row;
            }
            v.setTag(h);
            return v;
        }

        private void bind(View view, final Row row) {
            Holder h = (Holder) view.getTag();
            switch (row.view) {
                case V_HEADER:
                    com.music.spotui.stream.Lang.setText(h.text, row.title);
                    break;
                case V_QUERY:
                    com.music.spotui.stream.Lang.setText(h.text, row.title);
                    view.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            submit(row.title);
                        }
                    });
                    h.fill.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            if (input != null) {
                                input.setText(row.title + " ");
                                input.setSelection(input.getText().length());
                                showKeyboard();
                            }
                        }
                    });
                    break;
                case V_ROW:
                    bindRow(view, h, row);
                    break;
                case V_CLEAR:
                    h.button.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            recentCall("clearRecentItems", null);
                            render();
                        }
                    });
                    break;
                case V_ALL:
                    com.music.spotui.stream.Lang.setText(h.text, row.title);
                    view.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            submit(text);
                        }
                    });
                    break;
                case V_MESSAGE:
                    com.music.spotui.stream.Lang.setText(h.title, row.title);
                    com.music.spotui.stream.Lang.setText(h.second, row.subtitle);
                    h.button.setVisibility(row.retry ? View.VISIBLE : View.GONE);
                    h.button.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            if (mode == FULL) {
                                loadFull(fullQuery);
                                render();
                            } else if (mode == TYPED) {
                                failedKey = "";
                                request(text);
                                render();
                            }
                        }
                    });
                    break;
                default:
                    break;
            }
        }

        private void bindRow(View view, Holder h, final Row row) {
            com.music.spotui.stream.Lang.setText(h.title, row.title);
            com.music.spotui.stream.Lang.setText(h.sub, row.subtitle);
            h.badge.setVisibility(row.explicit ? View.VISIBLE : View.GONE);
            boolean now = row.songId != 0 && row.songId == playingId;
            h.title.setTextColor(now ? cBrand : cText);
            h.more.setVisibility(row.more ? View.VISIBLE : View.GONE);
            h.like.setVisibility(row.like ? View.VISIBLE : View.GONE);
            h.remove.setVisibility(row.remove ? View.VISIBLE : View.GONE);
            boolean actions = row.more || row.like || row.remove;
            view.setPadding(dp(16), dp(8), actions ? 0 : dp(16), dp(8));
            if (row.like) {
                boolean on = liked(row.songId);
                h.like.setImageDrawable(new SearchIcons(on ? SearchIcons.CHECK : SearchIcons.ADD, on ? cAccent : cSub, dp(24), cBg));
                h.like.setAlpha(com.music.spotui.data.api.SpotifySync.INSTANCE.isLikePending(String.valueOf(row.songId)) ? 0.4f : 1f);
                com.music.spotui.stream.Lang.describe(h.like, on ? "Remove from Liked Songs" : "Add to Liked Songs");
                h.like.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        v.animate().cancel();
                        v.setScaleX(0.82f);
                        v.setScaleY(0.82f);
                        v.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
                        toggleLike(songFor(row));
                    }
                });
            }
            h.more.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    options(row);
                }
            });
            h.remove.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    recentCall("removeRecentItem", row.recent);
                    render();
                }
            });
            view.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (row.hit != null) {
                        openHit(row.hit);
                    } else if (row.recent != null) {
                        openRecent(row.recent);
                    }
                }
            });
            boolean menu = row.more || (row.recent != null && "song".equals(str(row.recent, "getType")));
            if (menu) {
                view.setOnLongClickListener(new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        options(row);
                        return true;
                    }
                });
            } else {
                view.setOnLongClickListener(null);
                view.setLongClickable(false);
            }
            h.shape.shape = row.shape;
            h.cover.invalidateOutline();
            h.cover.setBackground(round(cField, row.shape == SearchApi.ROUND ? dp(24) : dp(row.shape == SearchApi.SOFT ? 8 : 4)));
            if (row.image.length() == 0) {
                clearImage(h.cover);
                int glyph = row.shape == SearchApi.ROUND ? SearchIcons.ARTIST : (row.hit != null && row.hit.type == SearchApi.QUERY ? SearchIcons.SEARCH : SearchIcons.ALBUM);
                h.cover.setScaleType(ImageView.ScaleType.CENTER);
                h.cover.setImageDrawable(new SearchIcons(glyph, cSub, dp(24), 0));
            } else {
                h.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                loadImage(h.cover, row.image, dp(48));
            }
        }
    }

    private static final Map<String, Method> METHODS = new HashMap<String, Method>();

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        String key = type.getName() + "#" + name + "#" + params.length;
        Method m = METHODS.get(key);
        if (m == null) {
            m = type.getMethod(name, params);
            METHODS.put(key, m);
        }
        return m;
    }

    private static void clearImage(ImageView view) {
        try {
            com.bumptech.glide.Glide.with(view).clear(view);
        } catch (Throwable ignored) {
        }
        view.setImageDrawable(null);
    }

    private static void loadImage(ImageView view, String url, int px) {
        if (com.music.spotui.stream.PlaybackArtwork.image(view, url, px)) return;
        try {
            if (url == null || url.length() == 0) {
                clearImage(view);
                return;
            }
            ((com.bumptech.glide.RequestBuilder) com.bumptech.glide.Glide.with(view).load(url).override(px, px).centerCrop()).into(view);
        } catch (Throwable error) {
            view.setImageDrawable(null);
        }
    }
}
