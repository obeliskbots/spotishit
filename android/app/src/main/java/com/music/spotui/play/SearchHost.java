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
import android.content.ContextWrapper;
import androidx.compose.runtime.MutableState;
import androidx.navigation.NavController;
import com.music.spotui.ui.viewmodel.SearchViewModel;

/**
 * What the Search screen hands over whenever it is composed. All of it belongs to one activity.
 *
 * @param query the text of the search field that the screen itself shows
 */
record SearchHost(
        SearchViewModel viewModel,
        Context context,
        NavController navigation,
        MutableState<String> query) {

    /** The activity that [context] belongs to, or null. */
    Activity activity() {
        Context c = context;
        while (c instanceof ContextWrapper wrapper) {
            if (c instanceof Activity activity) {
                return activity;
            }
            c = wrapper.getBaseContext();
        }
        return null;
    }
}
