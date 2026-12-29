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

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.music.spotui.threads.Workers;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * An activity without a page of its own: it opens the system's file picker, works with the chosen
 * file away from the main thread, and closes. One of them is open at a time.
 */
abstract class FilePage extends Activity {
    /** Whether the chosen file is with {@link #WORKER}, in the saved state. */
    private static final String FILE_CHOSEN = "file_chosen";

    /** Reads and writes the chosen file, which can be on a server and take a while. */
    private static final Executor WORKER = Workers.single("chosen-file");

    /** The instance that is closed when the work with the file has ended. */
    private static WeakReference<FilePage> current = new WeakReference<>(null);

    /** Whether the work with a file goes on. */
    private static boolean working;

    private boolean fileChosen;

    static void start(Context context, Intent intent) {
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    /** Opens the picker with {@link #pick}. Called once, not for an instance that is made anew. */
    abstract void openPicker();

    /** Handles the [file] chosen for [request], and ends with {@link #work} or by closing. */
    abstract void chosen(int request, Uri file, Intent answer);

    /** The phone has no file picker. */
    abstract void noPicker();

    @Override
    protected final void onCreate(Bundle state) {
        super.onCreate(state);
        current = new WeakReference<>(this);
        if (state == null) {
            openPicker();
            return;
        }
        // The picker is still open and will answer this new instance, or its answer is being
        // worked on. That work does not outlive the app's process.
        fileChosen = state.getBoolean(FILE_CHOSEN);
        if (fileChosen && !working) {
            finish();
        }
    }

    @Override
    protected final void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(FILE_CHOSEN, fileChosen);
    }

    static Intent newFile(String name) {
        return new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, name);
    }

    static Intent existingFile() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
    }

    final void pick(Intent intent, int request) {
        try {
            // The folder picker knows no such category.
            boolean folder = Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction());
            startActivityForResult(folder ? intent : intent.addCategory(Intent.CATEGORY_OPENABLE), request);
        } catch (Throwable error) {
            noPicker();
            finish();
        }
    }

    @Override
    protected final void onActivityResult(int request, int result, Intent answer) {
        super.onActivityResult(request, result, answer);
        Uri file = result == RESULT_OK && answer != null ? answer.getData() : null;
        if (file == null) {
            finish();
        } else {
            chosen(request, file, answer);
        }
    }

    /**
     * Runs [task] on the worker and what it returns on the main thread, and then closes this page.
     * Android lets the app use the chosen file for as long as the page is open.
     */
    final void work(Supplier<Runnable> task) {
        fileChosen = true;
        working = true;
        Handler main = new Handler(Looper.getMainLooper());
        WORKER.execute(() -> {
            Runnable end = null;
            try { end = task.get(); }
            catch (Throwable error) { android.util.Log.w("Spotishit", "page task failed", error); }
            final Runnable finish = end;
            main.post(() -> {
                working = false;
                if (finish != null) finish.run();
                FilePage page = current.get();
                if (page != null) {
                    page.finish();
                }
            });
        });
    }
}
