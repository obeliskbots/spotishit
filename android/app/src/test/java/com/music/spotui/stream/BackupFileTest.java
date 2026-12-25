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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** Saving the settings to a chosen file and restoring them, also when the file is slow. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class BackupFileTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    private final Uri slowFile = Uri.parse("content://files/settings");
    private final Context context = RuntimeEnvironment.getApplication();
    private final CountDownLatch arrived = new CountDownLatch(1);
    private final AtomicReference<Thread> reader = new AtomicReference<>();

    @Before
    public void setUp() {
        SoundFx.prefs(context).edit().clear().commit();
    }

    /** A page of the app's settings that opened the file picker, with the picker's answer. */
    private static ActivityController<Backup> answered(boolean save, Uri file) {
        Context context = RuntimeEnvironment.getApplication();
        Intent intent = new Intent(context, Backup.class).putExtra("save", save);
        ActivityController<Backup> controller =
                Robolectric.buildActivity(Backup.class, intent).setup();
        Intent picker = Shadows.shadowOf(controller.get()).getNextStartedActivityForResult().intent;
        Shadows.shadowOf(controller.get())
                .receiveResult(picker, Activity.RESULT_OK, new Intent().setData(file));
        return controller;
    }

    private static void waitUntil(BooleanSupplier done) throws InterruptedException {
        for (long end = System.nanoTime() + 5_000_000_000L; System.nanoTime() < end; ) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("not done in time");
    }

    /** Offers [content] at {@link #slowFile}, which arrives when {@link #arrived} is open. */
    private void offer(String content) {
        Shadows.shadowOf(context.getContentResolver())
                .registerInputStreamSupplier(slowFile, () -> read(content));
    }

    private InputStream read(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public int read(byte[] buffer) throws IOException {
                reader.set(Thread.currentThread());
                try {
                    if (!arrived.await(1, TimeUnit.SECONDS)) {
                        throw new IOException("no answer");
                    }
                } catch (InterruptedException error) {
                    throw new IOException(error);
                }
                return super.read(buffer);
            }
        };
    }

    private String savedBackup() throws Exception {
        SoundFx.prefs(context).edit().putString("probe", "kept").commit();
        String backup = Backup.export(context);
        SoundFx.prefs(context).edit().remove("probe").commit();
        return backup;
    }

    private String probe() {
        return SoundFx.prefs(context).getString("probe", "");
    }

    @Test
    public void theAppGoesOnWhileASlowFileIsRead() throws Exception {
        offer(savedBackup());
        Backup page = answered(false, slowFile).get();
        // Android lets the app read the file for as long as this page is open.
        assertFalse(page.isFinishing());
        assertEquals("", probe());

        arrived.countDown();
        waitUntil(page::isFinishing);
        assertEquals("kept", probe());
        assertTrue(reader.get() != Looper.getMainLooper().getThread());
    }

    @Test
    public void aPageThatIsMadeAnewMeanwhileIsClosedToo() throws Exception {
        offer(savedBackup());
        ActivityController<Backup> controller = answered(false, slowFile);
        Bundle state = new Bundle();
        controller.saveInstanceState(state).pause().stop().destroy();
        Backup next = Robolectric.buildActivity(Backup.class).setup(state).get();
        assertFalse(next.isFinishing());

        arrived.countDown();
        waitUntil(next::isFinishing);
        assertEquals("kept", probe());

        // The same state after the app was ended: nothing works on the file any more.
        assertTrue(Robolectric.buildActivity(Backup.class).create(state).get().isFinishing());
    }

    @Test
    public void aFileWithoutABackupChangesNothing() throws Exception {
        SoundFx.prefs(context).edit().putString("probe", "own").commit();
        offer("not a backup");
        arrived.countDown();
        Backup page = answered(false, slowFile).get();
        waitUntil(page::isFinishing);
        assertEquals("own", probe());
    }

    @Test
    public void theSettingsAreInTheFileWhenThePageCloses() throws Exception {
        SoundFx.prefs(context).edit().putString("probe", "saved").commit();
        File file = folder.newFile("settings.json");
        Backup page = answered(true, Uri.fromFile(file)).get();
        waitUntil(page::isFinishing);
        String saved = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        JSONObject backup = new JSONObject(saved);
        JSONObject sound = backup.getJSONObject("files").getJSONObject("spotishit_sound");
        assertEquals("saved", sound.getJSONObject("probe").getString("v"));
    }

    @Test
    public void nothingIsKeptOpenWithoutAChosenFile() {
        Intent intent = new Intent(context, Backup.class).putExtra("save", true);
        Backup page = Robolectric.buildActivity(Backup.class, intent).setup().get();
        Intent picker = Shadows.shadowOf(page).getNextStartedActivityForResult().intent;
        Shadows.shadowOf(page).receiveResult(picker, Activity.RESULT_CANCELED, null);
        assertTrue(page.isFinishing());
    }
}
