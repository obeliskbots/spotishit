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

package com.music.spotui.lyrics;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Framework component for memory probe. */
public final class MemoryProbe {
    public static final String ACTION = "com.music.spotishit.MEMORY_PROBE";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Application application;
    private static boolean installed;
    private static boolean loaded;
    private static native long nativeDropClean(int mask, boolean dry);
    private static native int nativePurge(boolean all);

    public static synchronized void install(Context context) {
        if (installed || context == null) return;
        Context app = context.getApplicationContext();
        if (!(app instanceof Application)) return;
        application = (Application) app;
        installed = true;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            public void onReceive(Context ignored, Intent intent) {
                String op = intent.getStringExtra("op");
                String tag = intent.getStringExtra("tag");
                String arg = intent.getStringExtra("arg");
                run(op == null ? "smaps" : op, tag == null ? String.valueOf(SystemClock.uptimeMillis()) : tag, arg);
            }
        };
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, "android.permission.DUMP", null, Context.RECEIVER_EXPORTED);
        else app.registerReceiver(receiver, filter, "android.permission.DUMP", null);
    }

    private static File folder() {
        File dir = application.getExternalFilesDir("memprobe");
        if (dir != null) dir.mkdirs();
        return dir;
    }

    private static void run(final String op, final String tag, final String arg) {
        if (op.equals("eval") || op.equals("trim") || op.equals("main") || op.equals("hwframe")) {
            MAIN.post(new Runnable() { public void run() { execute(op, tag, arg); } });
            return;
        }
        Thread worker = new Thread(new Runnable() { public void run() { execute(op, tag, arg); } }, "Spotishit-probe");
        worker.setDaemon(true);
        worker.start();
    }

    private static void execute(String op, String tag, String arg) {
        long begun = SystemClock.elapsedRealtime();
        String result;
        try {
            if (op.equals("smaps")) result = smaps(tag);
            else if (op.equals("threads")) result = threads(tag);
            else if (op.equals("hprof")) result = hprof(tag);
            else if (op.equals("eval") || op.equals("main")) result = eval(arg);
            else if (op.equals("trim")) { application.onTrimMemory(Integer.parseInt(arg)); result = "trimmed " + arg; }
            else if (op.equals("dropclean") || op.equals("dryclean")) {
                if (!loaded) { System.loadLibrary("spotmemory"); loaded = true; }
                result = "kib=" + nativeDropClean(Integer.parseInt(arg), op.equals("dryclean"));
            }
            else if (op.equals("purge")) {
                if (!loaded) { System.loadLibrary("spotmemory"); loaded = true; }
                result = "purge=" + nativePurge(true) + " nativeAllocatedKiB=" + Debug.getNativeHeapAllocatedSize() / 1024;
            }
            else if (op.equals("hwframe")) result = hwframe();
            else if (op.equals("gc")) { Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc(); result = "gc nativeAllocatedKiB=" + Debug.getNativeHeapAllocatedSize() / 1024; }
            else result = "unknown op";
        } catch (Throwable error) {
            result = "failed " + error;
        }
        Log.i("SpotishitProbe", op + " " + tag + " " + result + " elapsedMs=" + (SystemClock.elapsedRealtime() - begun));
    }

    private static String hwframe() {
        android.media.ImageReader reader = android.media.ImageReader.newInstance(1, 1, android.graphics.PixelFormat.RGBA_8888, 2,
                android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE);
        android.graphics.HardwareRenderer renderer = new android.graphics.HardwareRenderer();
        android.graphics.RenderNode node = new android.graphics.RenderNode("SpotishitTrim");
        try {
            node.setPosition(0, 0, 1, 1);
            android.graphics.RecordingCanvas canvas = node.beginRecording();
            canvas.drawColor(0xff000000);
            node.endRecording();
            renderer.setContentRoot(node);
            renderer.setSurface(reader.getSurface());
            int first = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            int second = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            android.media.Image image = reader.acquireLatestImage();
            if (image != null) image.close();
            return "frames=" + first + "," + second;
        } finally {
            renderer.destroy();
            node.discardDisplayList();
            reader.close();
        }
    }

    private static String eval(String expression) throws Exception {
        if (expression == null) return "null";
        String[] parts = expression.split("\\|");
        Object value = null;
        Class<?> type = null;
        for (int index = 0; index < parts.length; index++) {
            String part = parts[index].trim();
            if (index == 0) { type = Class.forName(part); continue; }
            boolean call = part.endsWith(")");
            int paren = part.indexOf('(');
            String name = call ? part.substring(0, paren) : part;
            String argument = call ? part.substring(paren + 1, part.length() - 1) : "";
            Class<?> owner = value == null ? type : value.getClass();
            Object target = value;
            if (name.equals("#size") && value != null) { value = value instanceof Collection ? ((Collection<?>) value).size() : value instanceof Map ? ((Map<?, ?>) value).size() : value instanceof Object[] ? ((Object[]) value).length : -1; continue; }
            if (name.equals("#class") && value != null) { value = value.getClass().getName(); continue; }
            if (call) {
                Method method = null;
                Class<?>[] types = argument.isEmpty() ? new Class<?>[0] : argument.matches("-?[0-9]+") ? new Class<?>[]{int.class} : argument.equals("true") || argument.equals("false") ? new Class<?>[]{boolean.class} : new Class<?>[]{String.class};
                Object[] values = argument.isEmpty() ? new Object[0] : types[0] == int.class ? new Object[]{Integer.parseInt(argument)} : types[0] == boolean.class ? new Object[]{Boolean.parseBoolean(argument)} : new Object[]{argument};
                for (Class<?> c = owner; c != null && method == null; c = c.getSuperclass()) {
                    try { method = c.getDeclaredMethod(name, types); } catch (NoSuchMethodException ignored) {}
                }
                if (method == null) method = owner.getMethod(name, types);
                method.setAccessible(true);
                value = method.invoke(target, values);
            } else {
                Field field = null;
                for (Class<?> c = owner; c != null && field == null; c = c.getSuperclass()) {
                    try { field = c.getDeclaredField(name); } catch (NoSuchFieldException ignored) {}
                }
                if (field == null) throw new NoSuchFieldException(name);
                field.setAccessible(true);
                value = field.get(target);
            }
        }
        String text = String.valueOf(value);
        return text.length() > 1500 ? text.substring(0, 1500) + "..." : text;
    }

    private static long number(String line) {
        long value = 0;
        boolean seen = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c >= '0' && c <= '9') { value = value * 10 + (c - '0'); seen = true; }
            else if (seen) break;
        }
        return value;
    }

    private static String smaps(String tag) throws IOException {
        Map<String, long[]> byName = new HashMap<String, long[]>();
        List<String> big = new ArrayList<String>();
        long[] total = new long[10];
        String header = null;
        long[] current = null;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/smaps"), 65536)) {
            String line;
            while ((line = reader.readLine()) != null) {
                int colon = line.indexOf(':');
                boolean field = colon > 0 && colon < 20 && line.indexOf(' ') > colon && Character.isUpperCase(line.charAt(0));
                if (!field) {
                    if (current != null) finish(header, current, byName, big, total);
                    header = line;
                    current = new long[10];
                    continue;
                }
                if (current == null) continue;
                String key = line.substring(0, colon);
                int slot = key.equals("Rss") ? 0 : key.equals("Pss") ? 1 : key.equals("Shared_Clean") ? 2 : key.equals("Shared_Dirty") ? 3
                        : key.equals("Private_Clean") ? 4 : key.equals("Private_Dirty") ? 5 : key.equals("Anonymous") ? 6 : key.equals("Swap") ? 7 : key.equals("SwapPss") ? 8 : -1;
                if (slot >= 0) current[slot] = number(line);
            }
            if (current != null) finish(header, current, byName, big, total);
        }
        List<Map.Entry<String, long[]>> entries = new ArrayList<Map.Entry<String, long[]>>(byName.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        File out = new File(folder(), "smaps-" + tag + ".tsv");
        try (Writer writer = new FileWriter(out)) {
            writer.write("name\tvmas\trss\tpss\tsharedClean\tsharedDirty\tprivateClean\tprivateDirty\tanonymous\tswap\tswapPss\n");
            writer.write("TOTAL\t" + total[9]);
            for (int i = 0; i < 9; i++) writer.write("\t" + total[i]);
            writer.write("\n");
            for (Map.Entry<String, long[]> entry : entries) {
                long[] v = entry.getValue();
                if (v[0] == 0 && v[7] == 0) continue;
                writer.write(entry.getKey() + "\t" + v[9]);
                for (int i = 0; i < 9; i++) writer.write("\t" + v[i]);
                writer.write("\n");
            }
            writer.write("\nVMAS_OVER_256KIB\n");
            for (String row : big) writer.write(row + "\n");
        }
        return "rssKiB=" + total[0] + " pssKiB=" + total[1] + " swapKiB=" + total[7] + " file=" + out;
    }

    private static void finish(String header, long[] values, Map<String, long[]> byName, List<String> big, long[] total) {
        if (header == null) return;
        String[] fields = header.trim().split("\\s+", 6);
        String name = fields.length >= 6 ? fields[5] : "[anonymous]";
        String perms = fields.length > 1 ? fields[1] : "";
        long[] sum = byName.get(name);
        if (sum == null) { sum = new long[10]; byName.put(name, sum); }
        for (int i = 0; i < 9; i++) { sum[i] += values[i]; total[i] += values[i]; }
        sum[9]++;
        total[9]++;
        if (values[0] >= 256) big.add(fields[0] + "\t" + perms + "\t" + name + "\trss=" + values[0] + "\tpc=" + values[4] + "\tpd=" + values[5] + "\tsc=" + values[2] + "\tsd=" + values[3] + "\tanon=" + values[6] + "\tswap=" + values[7]);
    }

    private static String threads(String tag) throws IOException {
        File[] tasks = new File("/proc/self/task").listFiles();
        StringBuilder text = new StringBuilder("tid\tname\tstate\tutimeTicks\tstimeTicks\n");
        long sum = 0;
        if (tasks != null) for (File task : tasks) {
            try (BufferedReader reader = new BufferedReader(new FileReader(new File(task, "stat")))) {
                String line = reader.readLine();
                if (line == null) continue;
                int open = line.indexOf('('), close = line.lastIndexOf(')');
                String name = line.substring(open + 1, close);
                String[] rest = line.substring(close + 2).split(" ");
                long user = Long.parseLong(rest[11]), system = Long.parseLong(rest[12]);
                sum += user + system;
                text.append(task.getName()).append('\t').append(name).append('\t').append(rest[0]).append('\t').append(user).append('\t').append(system).append('\n');
            } catch (Throwable ignored) {}
        }
        StringBuilder stacks = new StringBuilder();
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            stacks.append("\n\"").append(thread.getName()).append("\" ").append(thread.getState()).append(" daemon=").append(thread.isDaemon()).append('\n');
            StackTraceElement[] trace = entry.getValue();
            for (int i = 0; i < Math.min(trace.length, 14); i++) stacks.append("    at ").append(trace[i]).append('\n');
        }
        File out = new File(folder(), "threads-" + tag + ".txt");
        try (Writer writer = new FileWriter(out)) { writer.write(text.toString()); writer.write("\nJAVA STACKS\n"); writer.write(stacks.toString()); }
        return "threads=" + (tasks == null ? 0 : tasks.length) + " cpuTicks=" + sum + " file=" + out;
    }

    private static String hprof(String tag) throws IOException {
        File out = new File(folder(), "heap-" + tag + ".hprof");
        Debug.dumpHprofData(out.getAbsolutePath());
        return "file=" + out + " bytes=" + out.length();
    }
}
