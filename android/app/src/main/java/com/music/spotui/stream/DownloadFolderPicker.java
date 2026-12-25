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
import android.content.Intent;
import android.net.Uri;
import com.music.spotui.update.AppNotice;
import com.music.spotui.update.AppNoticeKind;

/** Lets the listener choose the folder for downloads with the system's folder picker. */
public final class DownloadFolderPicker extends FilePage {
    /** Run on the main thread once a folder was chosen. */
    private static Runnable whenChosen;

    static void open(Context context, Runnable then) {
        whenChosen = then;
        start(context, new Intent(context, DownloadFolderPicker.class));
    }

    @Override
    void openPicker() {
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1);
    }

    @Override
    void noPicker() {
        tell("No file picker available");
    }

    @Override
    void chosen(int request, Uri folder, Intent answer) {
        Context app = getApplicationContext();
        work(() -> {
            boolean usable = DownloadFolder.take(app, folder);
            return () -> {
                if (!usable) tell("Not available");
                Runnable then = whenChosen;
                whenChosen = null;
                if (then != null) then.run();
            };
        });
    }

    private void tell(String text) {
        AppNotice.show(getApplicationContext(), Lang.t(text), AppNoticeKind.WARNING);
    }
}
