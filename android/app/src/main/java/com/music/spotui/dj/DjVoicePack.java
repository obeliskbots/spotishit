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

import android.content.Context;
import android.os.Process;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads, verifies and loads the optional KittenTTS 2 Pico voice pack.
 *
 * <p>Builds that leave the voice out of the APK can fetch it once from the
 * project site. The pack holds the speech model files and the ONNX Runtime
 * native libraries for the device's ABI. Each archive is pinned by size and
 * SHA-256 in this class, so only the exact published bytes are installed.
 */
final class DjVoicePack {
    /** Raised when the published archive changes; older installs are replaced. */
    static final String VERSION = "1";
    private static final String BASE = "https://obeliskbots.us/spotishit/dj-voice/";
    private static final String ARM64 = "arm64-v8a";
    private static final String ARMV7 = "armeabi-v7a";
    private static final long ARM64_SIZE = 18334381L;
    private static final String ARM64_SHA256 = "c8021a5eb5be3f4d2e5fb9edea7b1b717c53ffb8d3edc9bd8cdee9df18a3d341";
    private static final long ARMV7_SIZE = 17536594L;
    private static final String ARMV7_SHA256 = "28cf263423976729298e706f2c22d322208514d6f938608e471b5d7cc8b818d3";
    private static final String RUNTIME = "libonnxruntime.so";
    private static final String JNI = "libonnxruntime4j_jni.so";
    private static final String MARKER = "pack-version";
    private static final Pattern ENTRY = Pattern.compile("(lib/)?[A-Za-z0-9][A-Za-z0-9._-]*");
    /** ONNX Runtime C API version used by the pinned 1.24.3 Java classes. */
    private static final int ORT_API_VERSION = 23;
    private static boolean runtimeLoaded;

    /** Receives download progress on the worker thread. */
    interface Progress {
        void update(long done, long total);
    }

    private DjVoicePack() {
    }

    static File dir(Context context) {
        return new File(context.getFilesDir(), "dj-voice");
    }

    /** Returns the ABI of the pack this device needs, or null when none is published for it. */
    static String abi() {
        String primary = android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "";
        if (!primary.startsWith("arm")) {
            return null;
        }
        return Process.is64Bit() ? ARM64 : ARMV7;
    }

    /** Download size in bytes for this device, or 0 when no pack fits it. */
    static long downloadSize() {
        String abi = abi();
        return abi == null ? 0L : ARM64.equals(abi) ? ARM64_SIZE : ARMV7_SIZE;
    }

    /** True when the ONNX Runtime Java classes are part of this build. */
    static boolean runtimeClassesPresent() {
        try {
            Class.forName("ai.onnxruntime.OrtEnvironment", false, DjVoicePack.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when the APK itself carries the ONNX Runtime native libraries. */
    static boolean bundledRuntime(Context context) {
        String libs = context.getApplicationInfo().nativeLibraryDir;
        return libs != null && new File(libs, JNI).isFile();
    }

    /** True when a verified pack for the current version is installed. */
    static boolean installed(Context context) {
        File dir = dir(context);
        File marker = new File(dir, MARKER);
        String abi = abi();
        if (abi == null || !marker.isFile()) {
            return false;
        }
        try {
            String value = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8).trim();
            return value.equals(VERSION + "-" + abi)
                    && new File(dir, "pico.onnx").isFile()
                    && new File(new File(dir, "lib"), RUNTIME).isFile()
                    && new File(new File(dir, "lib"), JNI).isFile();
        } catch (IOException error) {
            return false;
        }
    }

    /** True when speech can be rendered: the Java classes exist and native code is available. */
    static boolean runtimeAvailable(Context context) {
        return runtimeClassesPresent() && (bundledRuntime(context) || installed(context));
    }

    /**
     * Loads the native libraries from the installed pack and initialises the
     * ONNX Runtime Java binding. The binding's own loader looks only in the
     * APK's library directory, so the same steps it performs are done here
     * with the pack's absolute paths. Bundled builds return immediately.
     */
    static synchronized void loadRuntime(Context context) throws Exception {
        if (runtimeLoaded || bundledRuntime(context)) {
            runtimeLoaded = true;
            return;
        }
        if (!installed(context)) {
            throw new IllegalStateException("The DJ voice pack is not installed");
        }
        File lib = new File(dir(context), "lib");
        System.load(new File(lib, RUNTIME).getAbsolutePath());
        System.load(new File(lib, JNI).getAbsolutePath());
        Class<?> ort = Class.forName("ai.onnxruntime.OnnxRuntime");
        Field loaded = field(ort, "loaded");
        if (!loaded.getBoolean(null)) {
            long api = (Long) method(ort, "initialiseAPIBase", int.class).invoke(null, ORT_API_VERSION);
            if (api == 0L) {
                throw new IllegalStateException("The voice pack does not match this build's ONNX Runtime");
            }
            long training = (Long) method(ort, "initialiseTrainingAPIBase", long.class, int.class)
                    .invoke(null, api, ORT_API_VERSION);
            long compile = (Long) method(ort, "initialiseCompileAPIBase", long.class).invoke(null, api);
            field(ort, "ortApiHandle").setLong(null, api);
            field(ort, "ortTrainingApiHandle").setLong(null, training);
            field(ort, "ortCompileApiHandle").setLong(null, compile);
            field(ort, "trainingEnabled").setBoolean(null, training != 0L);
            field(ort, "providers").set(null, method(ort, "initialiseProviders", long.class).invoke(null, api));
            field(ort, "version").set(null, method(ort, "initialiseVersion").invoke(null));
            loaded.setBoolean(null, true);
        }
        runtimeLoaded = true;
        Log.d(DjSource.TAG, "DJ voice pack runtime loaded from " + lib);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(Class<?> owner, String name, Class<?>... types) throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    /**
     * Downloads the pack for this device, checks its size and SHA-256 against
     * the pinned values, and installs it into {@link #dir}. Runs on the
     * calling thread; call it off the main thread.
     */
    static synchronized void download(Context context, Progress progress) throws Exception {
        String abi = abi();
        if (abi == null) {
            throw new IOException("No DJ voice pack is published for this processor");
        }
        boolean arm64 = ARM64.equals(abi);
        long size = arm64 ? ARM64_SIZE : ARMV7_SIZE;
        String expected = arm64 ? ARM64_SHA256 : ARMV7_SHA256;
        String name = "kittentts-pico-" + VERSION + "-" + abi + ".zip";
        File archive = new File(context.getCacheDir(), name + ".part");
        try {
            fetch(BASE + name, archive, size, expected, progress);
            install(context, archive, abi);
        } finally {
            archive.delete();
        }
    }

    private static void fetch(String address, File target, long size, String expected, Progress progress)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", "Spotishit");
        try {
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("The voice pack server answered HTTP " + code);
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long done = 0L;
            long reported = 0L;
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[65536];
                for (int read; (read = in.read(buffer)) != -1; ) {
                    done += read;
                    if (done > size) {
                        throw new IOException("The voice pack is larger than expected");
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    if (progress != null && done - reported >= 262144L) {
                        reported = done;
                        progress.update(done, size);
                    }
                }
            }
            if (done != size || !hex(digest.digest()).equals(expected)) {
                throw new IOException("The downloaded voice pack failed verification");
            }
            if (progress != null) {
                progress.update(size, size);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void install(Context context, File archive, String abi) throws IOException {
        File dir = dir(context);
        File staging = new File(context.getFilesDir(), "dj-voice.staging");
        deleteTree(staging);
        if (!new File(staging, "lib").mkdirs()) {
            throw new IOException("Could not prepare the voice pack folder");
        }
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            byte[] buffer = new byte[65536];
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!ENTRY.matcher(name).matches()) {
                    throw new IOException("Unexpected file in the voice pack: " + name);
                }
                File out = new File(staging, name);
                try (OutputStream stream = new FileOutputStream(out)) {
                    for (int read; (read = zip.read(buffer)) != -1; ) {
                        stream.write(buffer, 0, read);
                    }
                }
                if (name.endsWith(".so")) {
                    out.setWritable(false, false);
                }
            }
        }
        Files.write(new File(staging, MARKER).toPath(), (VERSION + "-" + abi).getBytes(StandardCharsets.UTF_8));
        deleteTree(dir);
        if (!staging.renameTo(dir)) {
            throw new IOException("Could not install the voice pack");
        }
    }

    /** Removes the installed pack. Takes effect for speech after the app restarts. */
    static synchronized void remove(Context context) {
        deleteTree(dir(context));
    }

    static long installedBytes(Context context) {
        return treeSize(dir(context));
    }

    private static long treeSize(File file) {
        if (file.isFile()) {
            return file.length();
        }
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                total += treeSize(child);
            }
        }
        return total;
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return out.toString();
    }
}
