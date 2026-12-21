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

package com.music.spotui.dj;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import org.robolectric.RuntimeEnvironment;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/**
 * Checks how the voice and runtime packs are installed, and that installs from before the runtime
 * had its own pack keep their runtime when the new voice replaces the old one.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class DjVoicePackTest {
    private Context context;
    private String[] savedAbis;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        savedAbis = Build.SUPPORTED_ABIS;
        ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", new String[] {"arm64-v8a"});
    }

    @After
    public void tearDown() {
        ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", savedAbis);
    }

    private void legacyPack() throws Exception {
        File lib = new File(DjVoicePack.dir(context), "lib");
        assertTrue(lib.mkdirs());
        Files.write(new File(lib, "libonnxruntime.so").toPath(), new byte[] {1});
        Files.write(new File(lib, "libonnxruntime4j_jni.so").toPath(), new byte[] {2});
        Files.write(new File(DjVoicePack.dir(context), "pico.onnx").toPath(), new byte[] {3});
        Files.write(new File(DjVoicePack.dir(context), "pack-version").toPath(), ("1-" + DjVoicePack.abi()).getBytes(StandardCharsets.UTF_8));
    }

    private File voiceArchive() throws Exception {
        File archive = new File(context.getCacheDir(), "voice.zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
            String[] names = {"duration_predictor.onnx", "text_encoder.onnx", "vector_estimator.onnx", "vocoder.onnx", "indexer.bin", "m1.f32"};
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(name.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return archive;
    }

    @Test
    public void legacyRuntimeIsStillUsed() throws Exception {
        // The TV build carries no ONNX Runtime classes and offers no on-device voice.
        assumeTrue("needs the ONNX Runtime classes of the phone build", DjVoicePack.runtimeClassesPresent());
        legacyPack();
        assertNotNull(DjVoicePack.abi());
        assertEquals(new File(DjVoicePack.dir(context), "lib"), DjVoicePack.runtimeLib(context));
        assertFalse("the old KittenTTS voice is not the current voice", DjVoicePack.installed(context));
        assertEquals("only the voice is downloaded", 109956524L, DjVoicePack.voiceDownloadSize(context));
    }

    @Test
    public void installingTheNewVoiceKeepsTheLegacyRuntime() throws Exception {
        assumeTrue("needs the ONNX Runtime classes of the phone build", DjVoicePack.runtimeClassesPresent());
        legacyPack();
        DjVoicePack.keepLegacyRuntime(context);
        DjVoicePack.install(context, voiceArchive(), DjVoicePack.dir(context), DjVoicePack.VERSION);
        assertTrue(DjVoicePack.installed(context));
        File lib = DjVoicePack.runtimeLib(context);
        assertEquals(new File(DjVoicePack.runtimeDir(context), "lib"), lib);
        assertEquals(1, Files.readAllBytes(new File(lib, "libonnxruntime.so").toPath())[0]);
        assertFalse("the old model is gone", new File(DjVoicePack.dir(context), "pico.onnx").exists());
        assertEquals(0L, DjVoicePack.voiceDownloadSize(context));
    }

    @Test
    public void removingTheVoiceKeepsTheRuntime() throws Exception {
        legacyPack();
        DjVoicePack.remove(context);
        assertFalse(DjVoicePack.dir(context).exists());
        assertEquals(new File(DjVoicePack.runtimeDir(context), "lib"), DjVoicePack.runtimeLib(context));
    }

    @Test
    public void withNothingInstalledBothPacksAreNeeded() {
        assertEquals(null, DjVoicePack.runtimeLib(context));
        assertEquals(109956524L + DjVoicePack.downloadSize(), DjVoicePack.voiceDownloadSize(context));
    }
}
