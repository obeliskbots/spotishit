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
 * Downloads, verifies and loads the optional on-device DJ voice and the ONNX Runtime it uses.
 *
 * <p>Builds that leave the voice out of the APK can fetch it once from the project site, in two
 * parts: a runtime pack per ABI with the ONNX Runtime native libraries, which karaoke's vocal
 * separation also uses, and the Supertonic 3 voice pack with the model files, the same for every
 * ABI. Each archive is pinned by size and SHA-256 in this class, so only the exact published
 * bytes are installed.
 *
 * <p>Installs from before the split kept the runtime inside the KittenTTS voice folder
 * ({@code dj-voice/lib}); those libraries are still used, and are moved to the runtime folder
 * when the new voice is installed over the old one.
 */
final class DjVoicePack {
    /** Raised when the published voice archive changes; older installs are replaced. */
    static final String VERSION = "supertonic3-2";
    private static final String BASE = "https://obeliskbots.us/spotishit/dj-voice/";
    private static final String ARM64 = "arm64-v8a";
    private static final String ARMV7 = "armeabi-v7a";
    private static final String VOICE_ARCHIVE = "dj-voice-supertonic3-2.zip";
    private static final long VOICE_SIZE = 109956524L;

    /**
     * The model files of a voice pack, as the speech engine opens them. They are listed here so
     * that checking a pack needs no ONNX Runtime classes, which the TV build does not carry.
     */
    static final String[] VOICE_MODELS = {"duration_predictor.onnx", "text_encoder.onnx", "vector_estimator.onnx", "vocoder.onnx"};
    private static final String VOICE_SHA256 = "82ee21e25c00db980b1f10ad50ca16a1cfb633823b9c5ecbc277789fdf5c3d79";
    private static final String RUNTIME_VERSION = "1.24.3";
    private static final long RUNTIME_ARM64_SIZE = 9443516L;
    private static final String RUNTIME_ARM64_SHA256 = "44a71f8b64541cbd830b692694d9b5960d8b3c059ac5d724ad0afe932ceff71b";
    private static final long RUNTIME_ARMV7_SIZE = 8645729L;
    private static final String RUNTIME_ARMV7_SHA256 = "31faca2b7f3e7773591834cb2de958a61f8081c626ffb66b04cc934d2e8bb527";
    /** The marker the KittenTTS pack wrote before the runtime had its own pack. */
    private static final String LEGACY_VERSION = "1";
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

    /** The folder of the runtime pack; its native libraries are in {@code lib/}. */
    static File runtimeDir(Context context) {
        return new File(context.getFilesDir(), "onnx-runtime");
    }

    /** Returns the ABI of the pack this device needs, or null when none is published for it. */
    static String abi() {
        String primary = android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "";
        if (!primary.startsWith("arm")) {
            return null;
        }
        return Process.is64Bit() ? ARM64 : ARMV7;
    }

    /** Download size in bytes of the runtime pack for this device, or 0 when none fits it. */
    static long downloadSize() {
        String abi = abi();
        return abi == null ? 0L : ARM64.equals(abi) ? RUNTIME_ARM64_SIZE : RUNTIME_ARMV7_SIZE;
    }

    /** Bytes the voice download takes on this device: the voice pack, and the runtime if missing. */
    static long voiceDownloadSize(Context context) {
        if (abi() == null) {
            return 0L;
        }
        return (installed(context) ? 0L : VOICE_SIZE) + (runtimeAvailable(context) ? 0L : downloadSize());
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

    /** True when a verified voice pack of the current version is installed. */
    static boolean installed(Context context) {
        File dir = dir(context);
        if (!VERSION.equals(marker(new File(dir, MARKER)))) {
            return false;
        }
        for (String model : VOICE_MODELS) {
            if (!new File(dir, model).isFile()) {
                return false;
            }
        }
        return new File(dir, "indexer.bin").isFile();
    }

    /** The folder with the installed runtime libraries, or null when none is installed. */
    static File runtimeLib(Context context) {
        String abi = abi();
        if (abi == null) {
            return null;
        }
        File current = new File(runtimeDir(context), "lib");
        if ((RUNTIME_VERSION + "-" + abi).equals(marker(new File(runtimeDir(context), MARKER))) && hasLibraries(current)) {
            return current;
        }
        File legacy = new File(dir(context), "lib");
        if ((LEGACY_VERSION + "-" + abi).equals(marker(new File(dir(context), MARKER))) && hasLibraries(legacy)) {
            return legacy;
        }
        return null;
    }

    private static boolean hasLibraries(File lib) {
        return new File(lib, RUNTIME).isFile() && new File(lib, JNI).isFile();
    }

    private static String marker(File file) {
        if (!file.isFile()) {
            return "";
        }
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException error) {
            return "";
        }
    }

    /** True when speech can be rendered: the Java classes exist and native code is available. */
    static boolean runtimeAvailable(Context context) {
        return runtimeClassesPresent() && (bundledRuntime(context) || runtimeLib(context) != null);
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
        File lib = runtimeLib(context);
        if (lib == null) {
            throw new IllegalStateException("The ONNX Runtime pack is not installed");
        }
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
        Log.d(DjSource.TAG, "ONNX Runtime loaded from " + lib);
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
     * Downloads the voice pack, and the runtime pack when it is missing, checks each against
     * its pinned size and SHA-256, and installs them. Runs on the calling thread; call it off the
     * main thread. [progress] counts both downloads together.
     */
    static synchronized void download(Context context, Progress progress) throws Exception {
        if (abi() == null) {
            throw new IOException("No DJ voice pack is published for this processor");
        }
        long runtime = runtimeAvailable(context) ? 0L : downloadSize();
        long total = runtime + (installed(context) ? 0L : VOICE_SIZE);
        if (runtime > 0L) {
            downloadRuntime(context, progress == null ? null : (done, size) -> progress.update(done, total));
        }
        if (!installed(context)) {
            File archive = new File(context.getCacheDir(), VOICE_ARCHIVE + ".part");
            try {
                fetch(BASE + VOICE_ARCHIVE, archive, VOICE_SIZE, VOICE_SHA256,
                        progress == null ? null : (done, size) -> progress.update(runtime + done, total));
                keepLegacyRuntime(context);
                install(context, archive, dir(context), VERSION);
            } finally {
                archive.delete();
            }
        }
    }

    /** Downloads and installs the runtime pack for this device. Worker thread only. */
    static synchronized void downloadRuntime(Context context, Progress progress) throws Exception {
        String abi = abi();
        if (abi == null) {
            throw new IOException("No ONNX Runtime pack is published for this processor");
        }
        boolean arm64 = ARM64.equals(abi);
        String name = "onnxruntime-" + RUNTIME_VERSION + "-" + abi + ".zip";
        File archive = new File(context.getCacheDir(), name + ".part");
        try {
            fetch(BASE + name, archive, arm64 ? RUNTIME_ARM64_SIZE : RUNTIME_ARMV7_SIZE,
                    arm64 ? RUNTIME_ARM64_SHA256 : RUNTIME_ARMV7_SHA256, progress);
            install(context, archive, runtimeDir(context), RUNTIME_VERSION + "-" + abi);
        } finally {
            archive.delete();
        }
    }

    /**
     * Moves the runtime libraries of an install from before the split out of the voice folder,
     * which installing the new voice replaces, into the runtime folder.
     */
    static void keepLegacyRuntime(Context context) throws IOException {
        String abi = abi();
        File legacy = new File(dir(context), "lib");
        if (abi == null || !(LEGACY_VERSION + "-" + abi).equals(marker(new File(dir(context), MARKER))) || !hasLibraries(legacy)) {
            return;
        }
        File target = runtimeDir(context);
        if ((RUNTIME_VERSION + "-" + abi).equals(marker(new File(target, MARKER)))) {
            return;
        }
        deleteTree(target);
        if (!target.mkdirs() || !legacy.renameTo(new File(target, "lib"))) {
            throw new IOException("Could not keep the installed ONNX Runtime");
        }
        Files.write(new File(target, MARKER).toPath(), (RUNTIME_VERSION + "-" + abi).getBytes(StandardCharsets.UTF_8));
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

    static void install(Context context, File archive, File dir, String version) throws IOException {
        File staging = new File(context.getFilesDir(), dir.getName() + ".staging");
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
        Files.write(new File(staging, MARKER).toPath(), version.getBytes(StandardCharsets.UTF_8));
        deleteTree(dir);
        if (!staging.renameTo(dir)) {
            throw new IOException("Could not install the voice pack");
        }
    }

    /**
     * Removes the installed voice pack. The runtime pack stays, since karaoke's vocal separation
     * may use it; it is small next to the voice.
     */
    static synchronized void remove(Context context) {
        try {
            keepLegacyRuntime(context);
        } catch (IOException error) {
            Log.w(DjSource.TAG, "Could not keep the installed ONNX Runtime", error);
        }
        deleteTree(dir(context));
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
