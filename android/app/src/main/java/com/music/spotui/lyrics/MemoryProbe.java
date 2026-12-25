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
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Measures the memory and threads of the running app for a developer with a computer. A broadcast,
 * which only the shell may send, names the operation in "op", a word for the file in "tag" and a
 * value in "arg". The answer goes to the log; longer ones go into a file in the app's external folder.
 */
public final class MemoryProbe {
    public static final String ACTION = "com.music.spotishit.MEMORY_PROBE";

    /** Only the shell and the system hold this permission. */
    private static final String SENDER_PERMISSION = "android.permission.DUMP";

    /** Operations that touch views or the players, or that measure drawing on the main thread. */
    private static final Set<String> MAIN_THREAD_OPERATIONS =
            Set.of("eval", "main", "trim", "hwframe");

    private static final int LONGEST_ANSWER = 1500;
    private static final int STACK_DEPTH = 14;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Application application;

    private MemoryProbe() {}

    public static synchronized void install(Context context) {
        if (application != null || context == null) return;
        Context app = context.getApplicationContext();
        if (!(app instanceof Application)) return;
        application = (Application) app;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ignored, Intent intent) {
                String operation = intent.getStringExtra("op");
                String tag = intent.getStringExtra("tag");
                run(
                        operation == null ? "smaps" : operation,
                        tag == null ? String.valueOf(SystemClock.uptimeMillis()) : tag,
                        intent.getStringExtra("arg"));
            }
        };
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, SENDER_PERMISSION, null, Context.RECEIVER_EXPORTED);
        } else {
            //noinspection UnspecifiedRegisterReceiverFlag
            app.registerReceiver(receiver, filter, SENDER_PERMISSION, null);
        }
    }

    private static void run(String operation, String tag, String argument) {
        if (MAIN_THREAD_OPERATIONS.contains(operation)) {
            MAIN.post(() -> execute(operation, tag, argument));
            return;
        }
        Thread worker = new Thread(() -> execute(operation, tag, argument), "Spotishit-probe");
        worker.setDaemon(true);
        worker.start();
    }

    private static void execute(String operation, String tag, String argument) {
        long begun = SystemClock.elapsedRealtime();
        String result;
        try {
            result = answer(operation, tag, argument);
        } catch (Throwable error) {
            result = "failed " + error;
        }
        long elapsed = SystemClock.elapsedRealtime() - begun;
        Log.i("SpotishitProbe", operation + " " + tag + " " + result + " elapsedMs=" + elapsed);
    }

    private static String answer(String operation, String tag, String argument) throws Exception {
        switch (operation) {
            case "smaps":
                return MemoryMaps.read().writeTo(new File(folder(), "smaps-" + tag + ".tsv"));
            case "threads":
                return threads(new File(folder(), "threads-" + tag + ".txt"));
            case "hprof":
                return hprof(new File(folder(), "heap-" + tag + ".hprof"));
            case "eval":
            case "main":
                return eval(argument);
            case "trim":
                application.onTrimMemory(Integer.parseInt(argument));
                return "trimmed " + argument;
            case "dropclean":
                return "kib=" + NativeMemory.dropClean(Integer.parseInt(argument));
            case "dryclean":
                return "kib=" + NativeMemory.cleanSize(Integer.parseInt(argument));
            case "purge":
                return "purge=" + NativeMemory.purge() + " " + nativeHeap();
            case "hwframe":
                return hiddenFrames();
            case "gc":
                Runtime.getRuntime().gc();
                System.runFinalization();
                Runtime.getRuntime().gc();
                return "gc " + nativeHeap();
            default:
                return "unknown op";
        }
    }

    private static String nativeHeap() {
        return "nativeAllocatedKiB=" + Debug.getNativeHeapAllocatedSize() / 1024;
    }

    private static File folder() {
        File folder = application.getExternalFilesDir("memprobe");
        if (folder != null) folder.mkdirs();
        return folder;
    }

    private static String hiddenFrames() {
        if (Build.VERSION.SDK_INT < 29) return "needs Android 10";
        int[] frames = RendererTrim.drawFrames();
        return "frames=" + frames[0] + "," + frames[1];
    }

    /**
     * Follows a path from a class to a value: "class|field|method(argument)|#size". An argument is a
     * whole number, true, false or a text; "#size" and "#class" describe the value reached so far.
     */
    private static String eval(String expression) throws Exception {
        if (expression == null) return "null";
        String[] steps = expression.split("\\|");
        Class<?> start = Class.forName(steps[0].trim());
        Object value = null;
        for (int index = 1; index < steps.length; index++) {
            String step = steps[index].trim();
            if (value != null && step.equals("#size")) {
                value = sizeOf(value);
                continue;
            }
            if (value != null && step.equals("#class")) {
                value = value.getClass().getName();
                continue;
            }
            Class<?> owner = value == null ? start : value.getClass();
            if (step.endsWith(")")) {
                int open = step.indexOf('(');
                String name = step.substring(0, open);
                Object[] arguments = arguments(step.substring(open + 1, step.length() - 1));
                Class<?>[] types = typesOf(arguments);
                Method method = null;
                for (Class<?> type = owner; type != null && method == null; type = type.getSuperclass()) {
                    try {
                        method = type.getDeclaredMethod(name, types);
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                if (method == null) method = owner.getMethod(name, types);
                method.setAccessible(true);
                value = method.invoke(value, arguments);
            } else {
                Field field = null;
                for (Class<?> type = owner; type != null && field == null; type = type.getSuperclass()) {
                    try {
                        field = type.getDeclaredField(step);
                    } catch (NoSuchFieldException ignored) {
                    }
                }
                if (field == null) throw new NoSuchFieldException(step);
                field.setAccessible(true);
                value = field.get(value);
            }
        }
        String text = String.valueOf(value);
        return text.length() > LONGEST_ANSWER ? text.substring(0, LONGEST_ANSWER) + "..." : text;
    }

    private static int sizeOf(Object value) {
        if (value instanceof Collection) return ((Collection<?>) value).size();
        if (value instanceof Map) return ((Map<?, ?>) value).size();
        if (value instanceof Object[]) return ((Object[]) value).length;
        return -1;
    }

    private static Object[] arguments(String text) {
        if (text.isEmpty()) return new Object[0];
        if (text.matches("-?[0-9]+")) return new Object[] {Integer.parseInt(text)};
        if (text.equals("true") || text.equals("false")) return new Object[] {Boolean.parseBoolean(text)};
        return new Object[] {text};
    }

    private static Class<?>[] typesOf(Object[] arguments) {
        Class<?>[] types = new Class<?>[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            Class<?> type = arguments[i].getClass();
            types[i] = type == Integer.class ? int.class : type == Boolean.class ? boolean.class : type;
        }
        return types;
    }

    private static String hprof(File file) throws IOException {
        Debug.dumpHprofData(file.getAbsolutePath());
        return "file=" + file + " bytes=" + file.length();
    }

    /** Writes the processor time of every thread and the stacks of the Java threads. */
    private static String threads(File file) throws IOException {
        File[] tasks = new File("/proc/self/task").listFiles();
        StringBuilder table = new StringBuilder("tid\tname\tstate\tutimeTicks\tstimeTicks\n");
        long ticks = 0;
        if (tasks != null) {
            for (File task : tasks) ticks += addThread(task, table);
        }
        try (Writer writer = new FileWriter(file)) {
            writer.write(table.toString());
            writer.write("\nJAVA STACKS\n");
            writer.write(javaStacks());
        }
        return "threads=" + (tasks == null ? 0 : tasks.length) + " cpuTicks=" + ticks + " file=" + file;
    }

    /** Adds the thread's row and returns its processor time; a thread that has ended has neither. */
    private static long addThread(File task, StringBuilder table) {
        try (BufferedReader reader = new BufferedReader(new FileReader(new File(task, "stat")))) {
            String line = reader.readLine();
            if (line == null) return 0;
            // The name stands in brackets and may itself contain brackets and spaces.
            int nameEnd = line.lastIndexOf(')');
            String name = line.substring(line.indexOf('(') + 1, nameEnd);
            String[] values = line.substring(nameEnd + 2).split(" ");
            String state = values[0];
            long user = Long.parseLong(values[11]);
            long system = Long.parseLong(values[12]);
            String[] row = {task.getName(), name, state, String.valueOf(user), String.valueOf(system)};
            table.append(String.join("\t", row)).append('\n');
            return user + system;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String javaStacks() {
        StringBuilder stacks = new StringBuilder();
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            stacks.append("\n\"").append(thread.getName()).append("\" ").append(thread.getState())
                    .append(" daemon=").append(thread.isDaemon()).append('\n');
            StackTraceElement[] trace = entry.getValue();
            for (int i = 0; i < Math.min(trace.length, STACK_DEPTH); i++) {
                stacks.append("    at ").append(trace[i]).append('\n');
            }
        }
        return stacks.toString();
    }

    /** The memory areas of the process as the kernel lists them, added up by the file they belong to. */
    static final class MemoryMaps {
        /** The values that are added up, by their names in the kernel's list and in the written file. */
        private static final String[] FIELDS = {
            "Rss", "Pss", "Shared_Clean", "Shared_Dirty", "Private_Clean", "Private_Dirty",
            "Anonymous", "Swap", "SwapPss"
        };
        private static final String COLUMNS =
                "name\tvmas\trss\tpss\tsharedClean\tsharedDirty\tprivateClean\tprivateDirty\tanonymous\tswap\tswapPss\n";
        private static final int RSS = 0;
        private static final int PSS = 1;
        private static final int SHARED_CLEAN = 2;
        private static final int SHARED_DIRTY = 3;
        private static final int PRIVATE_CLEAN = 4;
        private static final int PRIVATE_DIRTY = 5;
        private static final int ANONYMOUS = 6;
        private static final int SWAP = 7;

        /** From this size on, in KiB, an area is also listed by itself. */
        private static final long LARGE_KIB = 256;

        private final Map<String, Sum> sums = new HashMap<>();
        private final Sum total = new Sum();
        private final List<String> large = new ArrayList<>();

        private static final class Sum {
            final long[] kib = new long[FIELDS.length];
            long areas;

            void add(long[] values) {
                for (int i = 0; i < kib.length; i++) kib[i] += values[i];
                areas++;
            }

            String row(String name) {
                StringBuilder row = new StringBuilder(name).append('\t').append(areas);
                for (long value : kib) row.append('\t').append(value);
                return row.append('\n').toString();
            }
        }

        static MemoryMaps read() throws IOException {
            try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/smaps"), 65536)) {
                return read(reader);
            }
        }

        static MemoryMaps read(BufferedReader reader) throws IOException {
            MemoryMaps maps = new MemoryMaps();
            String area = null;
            long[] values = new long[FIELDS.length];
            String line;
            while ((line = reader.readLine()) != null) {
                int colon = line.indexOf(':');
                boolean isValue = colon > 0 && colon < 20
                        && line.indexOf(' ') > colon
                        && Character.isUpperCase(line.charAt(0));
                if (!isValue) {
                    if (area != null) maps.add(area, values);
                    area = line;
                    values = new long[FIELDS.length];
                    continue;
                }
                int field = Arrays.asList(FIELDS).indexOf(line.substring(0, colon));
                if (field >= 0) values[field] = firstNumber(line);
            }
            if (area != null) maps.add(area, values);
            return maps;
        }

        /** Counts an area. Its line holds the addresses, the permissions and, sixth, the file if there is one. */
        private void add(String area, long[] values) {
            String[] parts = area.trim().split("\\s+", 6);
            String name = parts.length >= 6 ? parts[5] : "[anonymous]";
            String permissions = parts.length > 1 ? parts[1] : "";
            sums.computeIfAbsent(name, first -> new Sum()).add(values);
            total.add(values);
            if (values[RSS] < LARGE_KIB) return;
            large.add(parts[0] + "\t" + permissions + "\t" + name
                    + "\trss=" + values[RSS]
                    + "\tpc=" + values[PRIVATE_CLEAN]
                    + "\tpd=" + values[PRIVATE_DIRTY]
                    + "\tsc=" + values[SHARED_CLEAN]
                    + "\tsd=" + values[SHARED_DIRTY]
                    + "\tanon=" + values[ANONYMOUS]
                    + "\tswap=" + values[SWAP]);
        }

        private static long firstNumber(String line) {
            long value = 0;
            boolean seen = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c >= '0' && c <= '9') {
                    value = value * 10 + (c - '0');
                    seen = true;
                } else if (seen) {
                    break;
                }
            }
            return value;
        }

        /** Writes the sums, the largest first, and the large areas. Returns the totals in one line. */
        String writeTo(File file) throws IOException {
            List<Map.Entry<String, Sum>> entries = new ArrayList<>(sums.entrySet());
            entries.sort((a, b) -> Long.compare(b.getValue().kib[RSS], a.getValue().kib[RSS]));
            try (Writer writer = new FileWriter(file)) {
                writer.write(COLUMNS);
                writer.write(total.row("TOTAL"));
                for (Map.Entry<String, Sum> entry : entries) {
                    Sum sum = entry.getValue();
                    if (sum.kib[RSS] == 0 && sum.kib[SWAP] == 0) continue;
                    writer.write(sum.row(entry.getKey()));
                }
                writer.write("\nVMAS_OVER_256KIB\n");
                for (String row : large) writer.write(row + "\n");
            }
            return "rssKiB=" + total.kib[RSS] + " pssKiB=" + total.kib[PSS]
                    + " swapKiB=" + total.kib[SWAP] + " file=" + file;
        }
    }
}
