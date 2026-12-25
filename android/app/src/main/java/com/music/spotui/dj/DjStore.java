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
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

final class DjStore {
    /** How long a stored list of recommendations is used at most. */
    static final long LISTS_USED_MS = 14L * 24 * 60 * 60 * 1000;

    /** The files with the recommendations for a song or an artist and the songs of a playlist. */
    private static final Pattern LIST = Pattern.compile("(radio|artist|playlist)_.+\\.tsv");

    final File dir;
    final File history;

    DjStore(Context context) {
        dir = new File(context.getFilesDir(), "dj");
        dir.mkdirs();
        new File(dir, "voice").mkdirs();
        history = new File(new File(context.getFilesDir(), "nbplay"), "history.tsv");
    }

    File file(String name) {
        return new File(dir, name);
    }

    /** Removes the stored lists that are too old to be used again. */
    void removeOldLists() {
        File[] files = dir.listFiles((folder, name) -> LIST.matcher(name).matches());
        if (files == null) {
            return;
        }
        long oldest = System.currentTimeMillis() - LISTS_USED_MS;
        for (File file : files) {
            if (file.lastModified() < oldest) {
                file.delete();
            }
        }
    }

    static List<String> read(File file) {
        List<String> out = new ArrayList<String>();
        if (!file.isFile()) {
            return out;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() > 0) {
                    out.add(line);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static boolean write(File file, Collection<String> lines) {
        File tmp = new File(file.getPath() + ".tmp");
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (String line : lines) {
                writer.write(line);
                writer.write('\n');
            }
        } catch (Throwable error) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(file) || (file.delete() && tmp.renameTo(file));
    }

    static void append(File file, String line) {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8)) {
            writer.write(line);
            writer.write('\n');
        } catch (Throwable ignored) {
        }
    }

    static String tail(File file, int bytes) {
        if (!file.isFile()) {
            return "";
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            long from = Math.max(0, length - bytes);
            byte[] data = new byte[(int) (length - from)];
            raf.seek(from);
            raf.readFully(data);
            return new String(data, StandardCharsets.UTF_8);
        } catch (Throwable error) {
            return "";
        }
    }

    List<DjPlay> plays() {
        List<DjPlay> out = new ArrayList<DjPlay>();
        for (String line : read(history)) {
            DjPlay p = DjPlay.parseHistory(line);
            if (p != null) {
                out.add(p);
            }
        }
        Set<String> seen = new HashSet<String>();
        for (DjPlay p : out) {
            seen.add(p.ts / 1000 + p.sid);
        }
        for (String line : read(file("djplays.tsv"))) {
            DjPlay p = DjPlay.parseDj(line);
            if (p != null && !seen.contains(p.ts / 1000 + p.sid)) {
                out.add(p);
            }
        }
        return out;
    }

    DjPlay lastHistory() {
        String text = tail(history, 2048);
        String[] lines = text.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            DjPlay p = DjPlay.parseHistory(lines[i]);
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    void recordDjPlay(DjPlay play) {
        File f = file("djplays.tsv");
        append(f, play.line());
        if (f.length() > 600000) {
            List<String> lines = read(f);
            write(f, lines.subList(Math.max(0, lines.size() - 2500), lines.size()));
        }
    }

    Map<String, DjTrack> catalog() {
        Map<String, DjTrack> out = new LinkedHashMap<String, DjTrack>();
        for (String line : read(file("catalog.tsv"))) {
            DjTrack t = DjTrack.parse(line);
            if (t != null) {
                out.put(t.sid, t);
            }
        }
        return out;
    }

    void saveCatalog(Map<String, DjTrack> catalog) {
        List<String> lines = new ArrayList<String>();
        for (DjTrack t : catalog.values()) {
            lines.add(t.line());
        }
        if (lines.size() > 12000) {
            lines = lines.subList(lines.size() - 12000, lines.size());
        }
        write(file("catalog.tsv"), lines);
    }

    Map<String, DjFeatures> features() {
        Map<String, DjFeatures> out = new LinkedHashMap<String, DjFeatures>();
        for (String line : read(file("features.tsv"))) {
            String[] kv = DjFeatures.parseKey(line);
            if (kv != null) {
                DjFeatures f = DjFeatures.parse(kv[1]);
                if (f != null) {
                    out.put(kv[0], f);
                }
            }
        }
        return out;
    }

    void saveFeatures(Map<String, DjFeatures> features) {
        List<String> lines = new ArrayList<String>();
        for (Map.Entry<String, DjFeatures> e : features.entrySet()) {
            lines.add(e.getValue().line(e.getKey()));
        }
        write(file("features.tsv"), lines);
    }

    Set<String> sidSet(String name) {
        return new HashSet<String>(read(file(name)));
    }

    void saveSidSet(String name, Collection<String> sids) {
        write(file(name), sids);
    }

    Properties props(String name) {
        Properties p = new Properties();
        File f = file(name);
        if (f.isFile()) {
            try (FileInputStream in = new FileInputStream(f)) {
                p.load(in);
            } catch (Throwable ignored) {
            }
        }
        return p;
    }

    void saveProps(String name, Properties p) {
        File tmp = file(name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            p.store(out, null);
        } catch (Throwable error) {
            return;
        }
        File target = file(name);
        if (!tmp.renameTo(target)) {
            target.delete();
            tmp.renameTo(target);
        }
    }
}
