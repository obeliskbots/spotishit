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

import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import androidx.annotation.RequiresApi;
import com.music.spotui.stream.LookUi;
import com.music.spotui.ui.nowplaying.NowPlayingPane;
import java.util.List;

/**
 * Keeps an opened search clear of the status bar, the keyboard, the navigation bar and the mini
 * player.
 */
final class SearchInsets {
    private final View content;
    private final View root;
    private final SearchHeader header;
    private final ViewTreeObserver.OnGlobalLayoutListener laidOut = this::fit;

    /** Whether the keyboard is sliding in or out, during which only its progress sizes the list. */
    private boolean keyboardMoves;

    /** Sizes [root], which fills the window's [content]. */
    SearchInsets(View content, View root, SearchHeader header) {
        this.content = content;
        this.root = root;
        this.header = header;
    }

    /** Follows the window from now on. */
    void follow() {
        content.getViewTreeObserver().addOnGlobalLayoutListener(laidOut);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    fit(insets);
                    return insets;
                });
        if (Build.VERSION.SDK_INT >= 30) {
            root.setWindowInsetsAnimationCallback(new KeyboardMotion());
        }
        fit();
    }

    void stopFollowing() {
        content.getViewTreeObserver().removeOnGlobalLayoutListener(laidOut);
        root.setOnApplyWindowInsetsListener(null);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setWindowInsetsAnimationCallback(null);
        }
    }

    /** Sizes the search for the insets the window has now. */
    void fit() {
        fit(content.getRootWindowInsets());
    }

    /**
     * Sizes the search for [insets]. While the keyboard moves, the window already reports the
     * insets it will end with; following both those and the progress laid the list out twice in
     * every frame at two heights, and its lower rows flickered.
     */
    private void fit(WindowInsets insets) {
        if (!keyboardMoves) {
            apply(insets);
        }
    }

    private void apply(WindowInsets insets) {
        int status = 0;
        int navigation = 0;
        int keyboard = 0;
        if (insets != null && Build.VERSION.SDK_INT >= 30) {
            status = insets.getInsets(WindowInsets.Type.statusBars()).top;
            navigation = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
        } else if (insets != null) {
            status = insets.getSystemWindowInsetTop();
            navigation = insets.getStableInsetBottom();
            boolean keyboardShown = insets.getSystemWindowInsetBottom() > navigation;
            keyboard = keyboardShown ? insets.getSystemWindowInsetBottom() : 0;
        }
        leaveRoomForPane();
        int bottom = LookUi.searchBottom(root, Math.max(navigation, keyboard), navigation);
        if (root.getPaddingBottom() != bottom) {
            root.setPadding(0, 0, 0, bottom);
        }
        header.setStatusBarHeight(status);
    }

    /** Keeps the search beside Now Playing while that is a pane of a wide window. */
    private void leaveRoomForPane() {
        if (!(root.getLayoutParams() instanceof ViewGroup.MarginLayoutParams place)) {
            return;
        }
        int pane = NowPlayingPane.besidePage(root.getContext());
        if (place.getMarginEnd() != pane) {
            place.setMarginEnd(pane);
            root.setLayoutParams(place);
        }
    }

    /** Follows the keyboard while it slides in or out. */
    @RequiresApi(30)
    private final class KeyboardMotion extends WindowInsetsAnimation.Callback {
        KeyboardMotion() {
            super(DISPATCH_MODE_CONTINUE_ON_SUBTREE);
        }

        @Override
        public void onPrepare(WindowInsetsAnimation animation) {
            if (isKeyboard(animation)) {
                keyboardMoves = true;
            }
        }

        @Override
        public WindowInsets onProgress(
                WindowInsets insets, List<WindowInsetsAnimation> running) {
            apply(insets);
            return insets;
        }

        @Override
        public void onEnd(WindowInsetsAnimation animation) {
            if (isKeyboard(animation)) {
                keyboardMoves = false;
                fit();
            }
        }

        private boolean isKeyboard(WindowInsetsAnimation animation) {
            return (animation.getTypeMask() & WindowInsets.Type.ime()) != 0;
        }
    }
}
