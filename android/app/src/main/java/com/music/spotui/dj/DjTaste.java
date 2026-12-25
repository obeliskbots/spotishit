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

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

final class DjTaste {
    static final long HOUR = 3600L * 1000L;
    static final long DAY = 24L * HOUR;
    static final double SHORT_HALF_DAYS = 10;
    static final double LONG_HALF_DAYS = 150;
    static final int PARTS = 6;
    static final String[] PART_NAMES = {"late night", "early morning", "morning", "afternoon", "evening", "night"};

    static final class Stat {
        final String key;
        String display = "";
        double shortScore;
        double longScore;
        double shortMass;
        double longMass;
        int plays;
        int completes;
        int skips;
        int quickSkips;
        int recentPlays;
        int recentCompletes;
        int weekPlays;
        long lastTs;
        long firstTs = Long.MAX_VALUE;
        long lastCompleteTs;
        boolean liked;
        int likedCount;
        final double[] parts = new double[PARTS];

        Stat(String key) {
            this.key = key;
        }

        double skipRate() {
            return (skips + 0.6 * quickSkips + 1.0) / (plays + 3.0);
        }

        double confidence() {
            return 1 - Math.exp(-(plays + likedCount * 2.0) / 4.0);
        }

        double shortAffinity() {
            return shortMass <= 0 ? 0 : shortScore / (shortMass + 1.5);
        }

        double longAffinity() {
            return longMass <= 0 ? 0 : longScore / (longMass + 2.0);
        }

        double partMatch(int part) {
            double total = 0;
            for (double p : parts) {
                total += p;
            }
            if (total < 1.5) {
                return 0;
            }
            double expected = total / PARTS;
            return Math.max(-1, Math.min(1, (parts[part] - expected) / (expected + 1)));
        }
    }

    final long now;
    final int part;
    final Map<String, Stat> tracks = new HashMap<String, Stat>();
    final Map<String, Stat> artists = new HashMap<String, Stat>();
    final Map<String, DjTrack> catalog;
    final Map<String, DjFeatures> features;
    final Set<String> liked;
    final DjGraph graph;
    final Map<String, Double> tagAffinity = new HashMap<String, Double>();
    DjFeatures centroidLong = DjFeatures.neutral();
    DjFeatures centroidShort = DjFeatures.neutral();
    DjFeatures centroidSkip = DjFeatures.neutral();
    final DjFeatures[] partCentroid = new DjFeatures[PARTS];
    Map<String, Double> discovery = new HashMap<String, Double>();
    double discoveryTop = 1e-9;
    int totalPlays;
    long totalMs;
    long firstPlay = Long.MAX_VALUE;
    double exploreRate;

    final Set<String> banned = new HashSet<String>();
    final Set<String> loved = new HashSet<String>();
    final List<DjThumb> thumbs;

    DjTaste(
            long now,
            TimeZone zone,
            List<DjPlay> plays,
            Set<String> liked,
            Map<String, DjTrack> catalog,
            Map<String, DjFeatures> features,
            DjGraph graph) {
        this(now, zone, plays, liked, catalog, features, graph, null);
    }

    DjTaste(
            long now,
            TimeZone zone,
            List<DjPlay> plays,
            Set<String> liked,
            Map<String, DjTrack> catalog,
            Map<String, DjFeatures> features,
            DjGraph graph,
            List<DjThumb> thumbs) {
        this.now = now;
        this.thumbs = thumbs == null ? new ArrayList<DjThumb>() : thumbs;
        this.part = partOf(now, zone);
        this.catalog = catalog;
        this.features = features;
        this.liked = liked == null ? new HashSet<String>() : liked;
        this.graph = graph == null ? new DjGraph() : graph.copy();
        build(plays == null ? new ArrayList<DjPlay>() : plays, zone);
    }

    static int partOf(long ts, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone == null ? TimeZone.getDefault() : zone);
        c.setTimeInMillis(ts);
        int h = c.get(Calendar.HOUR_OF_DAY);
        if (h < 4) {
            return 0;
        }
        if (h < 8) {
            return 1;
        }
        if (h < 12) {
            return 2;
        }
        if (h < 17) {
            return 3;
        }
        if (h < 21) {
            return 4;
        }
        return 5;
    }

    private static double half(long age, double halfDays) {
        return Math.pow(0.5, Math.max(0, age) / (halfDays * DAY));
    }

    private Stat stat(Map<String, Stat> map, String key) {
        Stat s = map.get(key);
        if (s == null) {
            s = new Stat(key);
            map.put(key, s);
        }
        return s;
    }

    private void build(List<DjPlay> raw, TimeZone zone) {
        List<DjPlay> plays = new ArrayList<DjPlay>(raw);
        Collections.sort(plays, (a, b) -> Long.compare(a.ts, b.ts));
        Map<String, Long> lastSeen = new HashMap<String, Long>();
        DjPlay previous = null;
        Set<String> knownArtists = new HashSet<String>();
        int newArtistPlays = 0;
        int recentWindow = 0;
        for (DjPlay p : plays) {
            if (!DjTrack.valid(p.sid) || p.ts > now + HOUR) {
                continue;
            }
            double w = p.weight();
            Long before = lastSeen.get(p.sid);
            if (before != null && p.ts - before < 6 * HOUR && p.completed()) {
                w += 0.45;
            }
            lastSeen.put(p.sid, p.ts);
            long age = now - p.ts;
            double ds = half(age, SHORT_HALF_DAYS);
            double dl = half(age, LONG_HALF_DAYS);
            int pp = partOf(p.ts, zone);
            Stat t = stat(tracks, p.sid);
            t.display = p.title;
            String lead = p.lead();
            Stat a = stat(artists, lead);
            if (a.display.length() == 0 && p.artist.length() > 0) {
                int comma = p.artist.indexOf(',');
                a.display = (comma < 0 ? p.artist : p.artist.substring(0, comma)).trim();
            }
            for (Stat s : new Stat[] {t, a}) {
                s.shortScore += w * ds;
                s.longScore += w * dl;
                s.shortMass += ds;
                s.longMass += dl;
                s.plays++;
                if (p.completed()) {
                    s.completes++;
                    s.lastCompleteTs = Math.max(s.lastCompleteTs, p.ts);
                }
                if (p.skip()) {
                    s.skips++;
                }
                if (p.quickSkip()) {
                    s.quickSkips++;
                }
                if (age < 14 * DAY) {
                    s.recentPlays++;
                    if (p.completed()) {
                        s.recentCompletes++;
                    }
                }
                if (age < 7 * DAY && !p.quickSkip()) {
                    s.weekPlays++;
                }
                s.lastTs = Math.max(s.lastTs, p.ts);
                s.firstTs = Math.min(s.firstTs, p.ts);
                if (w > 0) {
                    s.parts[pp] += w * dl;
                }
            }
            for (String other : p.track().artists()) {
                if (!other.equals(lead)) {
                    Stat feat = stat(artists, other);
                    feat.longScore += 0.35 * w * dl;
                    feat.longMass += 0.35 * dl;
                    feat.shortScore += 0.35 * w * ds;
                    feat.shortMass += 0.35 * ds;
                    graph.add(lead, other, 0.8);
                }
            }
            if (previous != null && p.ts - previous.ts < 25 * 60 * 1000L && previous.weight() > 0.5 && w > 0.5) {
                graph.add(previous.lead(), lead, 0.35);
            }
            previous = p;
            totalPlays++;
            totalMs += p.playedMs;
            firstPlay = Math.min(firstPlay, p.ts);
            if (age < 30 * DAY) {
                recentWindow++;
                if (!knownArtists.contains(lead)) {
                    newArtistPlays++;
                }
            }
            knownArtists.add(lead);
            if (catalog != null && !catalog.containsKey(p.sid)) {
                catalog.put(p.sid, p.track());
            }
        }
        exploreRate = recentWindow == 0 ? 0.25 : (double) newArtistPlays / recentWindow;
        for (String sid : liked) {
            Stat t = stat(tracks, sid);
            t.liked = true;
            t.likedCount = 1;
            DjTrack track = catalog == null ? null : catalog.get(sid);
            if (track != null) {
                if (t.display.length() == 0) {
                    t.display = track.title;
                }
                Stat a = stat(artists, track.lead());
                if (a.display.length() == 0) {
                    a.display = track.leadDisplay();
                }
                a.likedCount++;
                a.longScore += 0.6;
                a.longMass += 0.4;
                for (String other : track.artists()) {
                    if (!other.equals(track.lead())) {
                        graph.add(track.lead(), other, 0.6);
                    }
                }
            }
        }
        applyThumbs();
        buildFeatures();
        buildDiscovery();
    }

    private void applyThumbs() {
        Map<String, DjThumb> latest = new HashMap<String, DjThumb>();
        for (DjThumb th : thumbs) {
            DjThumb prev = latest.get(th.sid);
            if (prev == null || th.ts >= prev.ts) {
                latest.put(th.sid, th);
            }
        }
        for (DjThumb th : latest.values()) {
            long age = now - th.ts;
            double ds = half(age, SHORT_HALF_DAYS * 2);
            double dl = half(age, LONG_HALF_DAYS * 2);
            Stat t = stat(tracks, th.sid);
            DjTrack track = catalog == null ? null : catalog.get(th.sid);
            String lead = track != null ? track.lead() : DjTrack.leadOf(th.artist);
            Stat a = stat(artists, lead);
            if (a.display.length() == 0) {
                a.display = track != null ? track.leadDisplay() : th.artist.split(",")[0].trim();
            }
            double tw = th.up ? 2.2 : -2.8;
            double aw = th.up ? 1.0 : -1.4;
            t.shortScore += tw * ds;
            t.longScore += tw * dl;
            t.shortMass += ds;
            t.longMass += dl;
            a.shortScore += aw * ds;
            a.longScore += aw * dl;
            a.shortMass += 0.6 * ds;
            a.longMass += 0.6 * dl;
            if (th.up) {
                loved.add(th.sid);
                t.likedCount = Math.max(t.likedCount, 1);
                a.likedCount++;
            } else {
                banned.add(th.sid);
                a.quickSkips += 2;
                a.plays += 2;
            }
        }
    }

    boolean banned(String sid) {
        return banned.contains(sid);
    }

    private void buildFeatures() {
        if (features == null || features.isEmpty()) {
            for (int i = 0; i < PARTS; i++) {
                partCentroid[i] = DjFeatures.neutral();
            }
            return;
        }
        List<DjFeatures> longItems = new ArrayList<DjFeatures>();
        List<Double> longWeights = new ArrayList<Double>();
        List<DjFeatures> shortItems = new ArrayList<DjFeatures>();
        List<Double> shortWeights = new ArrayList<Double>();
        List<DjFeatures> skipItems = new ArrayList<DjFeatures>();
        List<Double> skipWeights = new ArrayList<Double>();
        List<List<DjFeatures>> partItems = new ArrayList<List<DjFeatures>>();
        List<List<Double>> partWeights = new ArrayList<List<Double>>();
        for (int i = 0; i < PARTS; i++) {
            partItems.add(new ArrayList<DjFeatures>());
            partWeights.add(new ArrayList<Double>());
        }
        for (Stat t : tracks.values()) {
            DjFeatures f = features.get(t.key);
            if (f == null || f.conf <= 0) {
                continue;
            }
            double lw = t.longAffinity() + (t.liked ? 0.6 : 0);
            double sw = t.shortAffinity();
            if (lw > 0) {
                longItems.add(f);
                longWeights.add(lw);
                for (String tag : f.tags) {
                    Double prev = tagAffinity.get(tag);
                    tagAffinity.put(tag, (prev == null ? 0 : prev) + lw * f.conf);
                }
            } else if (lw < -0.2) {
                for (String tag : f.tags) {
                    Double prev = tagAffinity.get(tag);
                    tagAffinity.put(tag, (prev == null ? 0 : prev) + 0.5 * lw * f.conf);
                }
            }
            if (sw > 0) {
                shortItems.add(f);
                shortWeights.add(sw);
            }
            if (t.skips > t.completes && t.plays > 0) {
                skipItems.add(f);
                skipWeights.add((double) (t.skips - t.completes));
            }
            for (int i = 0; i < PARTS; i++) {
                if (t.parts[i] > 0) {
                    partItems.get(i).add(f);
                    partWeights.get(i).add(t.parts[i]);
                }
            }
        }
        centroidLong = DjFeatures.blend(longItems, longWeights);
        centroidShort = shortItems.isEmpty() ? centroidLong : DjFeatures.blend(shortItems, shortWeights);
        centroidSkip = DjFeatures.blend(skipItems, skipWeights);
        for (int i = 0; i < PARTS; i++) {
            partCentroid[i] = partItems.get(i).size() < 3 ? centroidLong : DjFeatures.blend(partItems.get(i), partWeights.get(i));
        }
        double top = 1e-9;
        for (double v : tagAffinity.values()) {
            top = Math.max(top, Math.abs(v));
        }
        for (Map.Entry<String, Double> e : tagAffinity.entrySet()) {
            e.setValue(e.getValue() / top);
        }
    }

    private void buildDiscovery() {
        Map<String, Double> restart = new HashMap<String, Double>();
        for (Stat a : artists.values()) {
            double v = 0.6 * Math.max(0, a.longAffinity()) + 0.9 * Math.max(0, a.shortAffinity()) + 0.25 * a.likedCount;
            v *= (1.15 - Math.min(1, a.skipRate()));
            if (v > 0) {
                restart.put(a.key, v);
            }
        }
        discovery = graph.personalized(restart, 18, 0.2);
        discoveryTop = 1e-9;
        for (Map.Entry<String, Double> e : discovery.entrySet()) {
            if (!artists.containsKey(e.getKey())) {
                discoveryTop = Math.max(discoveryTop, e.getValue());
            }
        }
    }

    Stat track(String sid) {
        return tracks.get(sid);
    }

    Stat artist(String lead) {
        return artists.get(lead);
    }

    boolean familiar(String sid) {
        Stat t = tracks.get(sid);
        return t != null && (t.plays > 0 || t.liked);
    }

    boolean knownArtist(String lead) {
        Stat a = artists.get(lead);
        return a != null && (a.plays > 0 || a.likedCount > 0);
    }

    double trackAffinity(String sid) {
        Stat t = tracks.get(sid);
        if (t == null) {
            return 0;
        }
        double value = 0.45 * t.shortAffinity() + 0.55 * t.longAffinity() + (t.liked ? 0.55 : 0);
        value -= 0.5 * Math.max(0, t.skipRate() - 0.45);
        return Math.tanh(value * 1.3);
    }

    double artistAffinity(String lead) {
        Stat a = artists.get(lead);
        if (a == null) {
            return 0;
        }
        double value = 0.5 * a.shortAffinity() + 0.5 * a.longAffinity() + 0.08 * Math.min(10, a.likedCount);
        value *= 0.4 + 0.6 * a.confidence();
        value -= 0.6 * Math.max(0, a.skipRate() - 0.4) * a.confidence();
        return Math.tanh(value * 1.4);
    }

    double discoveryScore(String lead) {
        Double v = discovery.get(lead);
        if (v == null) {
            return 0;
        }
        return Math.min(1, Math.sqrt(v / discoveryTop));
    }

    double timeFit(String lead) {
        Stat a = artists.get(lead);
        return a == null ? 0 : a.partMatch(part);
    }

    double tagFit(DjFeatures f) {
        if (f == null || f.tags.isEmpty() || tagAffinity.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (String tag : f.tags) {
            Double v = tagAffinity.get(tag);
            if (v != null) {
                sum += v;
            }
        }
        return Math.max(-1, Math.min(1, sum / Math.sqrt(f.tags.size())));
    }

    double centroidFit(DjFeatures f) {
        if (f == null || f.conf < 0.2f || centroidLong.conf < 0.2f) {
            return 0;
        }
        DjFeatures here = partCentroid[part] == null ? centroidLong : partCentroid[part];
        double near = 1 - 2.2 * (0.5 * f.distance(here) + 0.3 * f.distance(centroidShort) + 0.2 * f.distance(centroidLong));
        double away = centroidSkip.conf > 0.2f ? 0.35 * (1 - 2.2 * f.distance(centroidSkip)) : 0;
        return Math.max(-1, Math.min(1, (near - Math.max(0, away)) * f.conf));
    }

    double fatigue(String sid, String lead) {
        double penalty = 0;
        Stat t = tracks.get(sid);
        if (t != null && t.lastTs > 0) {
            double hours = (now - t.lastTs) / (double) HOUR;
            penalty += Math.exp(-hours / 20.0);
            if (t.recentPlays > 6) {
                penalty += 0.08 * (t.recentPlays - 6);
            }
        }
        Stat a = artists.get(lead);
        if (a != null && a.lastTs > 0) {
            double hours = (now - a.lastTs) / (double) HOUR;
            penalty += 0.35 * Math.exp(-hours / 3.0);
        }
        return Math.min(1.6, penalty);
    }

    long daysSince(String sid) {
        Stat t = tracks.get(sid);
        return t == null || t.lastTs == 0 ? 100000 : (now - t.lastTs) / DAY;
    }

    List<Stat> topArtists(boolean shortTerm, int n) {
        List<Stat> list = new ArrayList<Stat>();
        for (Stat a : artists.values()) {
            if (a.key.length() > 0 && (shortTerm ? a.shortAffinity() > 0.05 && a.recentPlays >= 2 : a.longAffinity() > 0.05)) {
                list.add(a);
            }
        }
        Collections.sort(list, (x, y) -> Double.compare(score(y, shortTerm), score(x, shortTerm)));
        return list.subList(0, Math.min(n, list.size()));
    }

    private static double score(Stat s, boolean shortTerm) {
        return shortTerm ? s.shortScore : s.longScore + 0.4 * s.likedCount;
    }

    List<Stat> topTracks(boolean shortTerm, int n) {
        List<Stat> list = new ArrayList<Stat>();
        for (Stat t : tracks.values()) {
            if (shortTerm ? onRepeat(t) : (t.longScore > 0.2 || t.liked)) {
                list.add(t);
            }
        }
        if (shortTerm) {
            Collections.sort(
                    list,
                    (x, y) -> x.recentCompletes != y.recentCompletes
                            ? Integer.compare(y.recentCompletes, x.recentCompletes)
                            : Double.compare(y.shortScore, x.shortScore));
        } else {
            Collections.sort(list, (x, y) -> Double.compare(score(y, false), score(x, false)));
        }
        return list.subList(0, Math.min(n, list.size()));
    }

    static boolean onRepeat(Stat t) {
        return t != null && t.recentCompletes >= 2 && t.shortScore > 0.8;
    }

    boolean recent(String sid) {
        Stat t = tracks.get(sid);
        return t != null
                && t.lastTs > 0 && now - t.lastTs < 7 * DAY && t.weekPlays >= 1
                && t.lastCompleteTs > 0 && now - t.lastCompleteTs < 10 * DAY;
    }

    List<Stat> skipProne(int n) {
        List<Stat> list = new ArrayList<Stat>();
        for (Stat a : artists.values()) {
            if (a.plays >= 4 && a.skipRate() > 0.55) {
                list.add(a);
            }
        }
        Collections.sort(list, (x, y) -> Double.compare(y.skipRate(), x.skipRate()));
        return list.subList(0, Math.min(n, list.size()));
    }

    List<String> topTags(int n) {
        List<Map.Entry<String, Double>> list = new ArrayList<Map.Entry<String, Double>>(tagAffinity.entrySet());
        Collections.sort(list, (x, y) -> Double.compare(y.getValue(), x.getValue()));
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Double> e : list) {
            if (out.size() >= n || e.getValue() <= 0.05) {
                break;
            }
            out.add(e.getKey());
        }
        return out;
    }

    int activePart() {
        double[] totals = new double[PARTS];
        for (Stat a : artists.values()) {
            for (int i = 0; i < PARTS; i++) {
                totals[i] += a.parts[i];
            }
        }
        int best = 0;
        for (int i = 1; i < PARTS; i++) {
            if (totals[i] > totals[best]) {
                best = i;
            }
        }
        return best;
    }

    String summary(Collection<String> sessionNotes) {
        StringBuilder out = new StringBuilder();
        out.append("Listening data: ").append(totalPlays).append(" plays, ").append(totalMs / 3600000L).append(" hours");
        if (firstPlay != Long.MAX_VALUE) {
            out.append(" over ").append(Math.max(1, (now - firstPlay) / DAY)).append(" days");
        }
        out.append(", ").append(liked.size()).append(" liked songs.\n");
        out.append("Right now it is ").append(PART_NAMES[part])
                .append(". Most listening happens in the ").append(PART_NAMES[activePart()]).append(".\n");
        out.append("Current favorite artists: ").append(names(topArtists(true, 10))).append('\n');
        out.append("All-time favorite artists: ").append(names(topArtists(false, 12))).append('\n');
        List<Stat> obsessions = topTracks(true, 6);
        if (!obsessions.isEmpty()) {
            out.append("On repeat lately: ");
            for (int i = 0; i < obsessions.size(); i++) {
                Stat t = obsessions.get(i);
                DjTrack track = catalog == null ? null : catalog.get(t.key);
                if (i > 0) {
                    out.append("; ");
                }
                out.append(track == null ? t.display : track.label()).append(" (").append(t.recentCompletes).append(" full plays in 2 weeks)");
            }
            out.append('\n');
        }
        List<String> tags = topTags(10);
        if (!tags.isEmpty()) {
            out.append("Favorite styles: ").append(String.join(", ", tags)).append('\n');
        }
        if (centroidLong.conf > 0.2f) {
            out.append("Usual sound: ").append(centroidLong.describe());
            if (centroidShort.conf > 0.2f && centroidShort.distance(centroidLong) > 0.08) {
                out.append("; lately more ").append(centroidShort.describe());
            }
            out.append('\n');
        }
        List<Stat> skipped = skipProne(5);
        if (!skipped.isEmpty()) {
            out.append("Often skipped: ").append(names(skipped)).append('\n');
        }
        out.append("Explores new artists ").append(exploreRate > 0.35 ? "a lot" : exploreRate > 0.15 ? "sometimes" : "rarely").append(".\n");
        if (!loved.isEmpty() || !banned.isEmpty()) {
            out.append("Thumbs: ").append(loved.size()).append(" up, ").append(banned.size()).append(" down.\n");
        }
        if (sessionNotes != null && !sessionNotes.isEmpty()) {
            out.append("This session: ").append(String.join("; ", sessionNotes)).append('\n');
        }
        return out.toString();
    }

    static String names(List<Stat> stats) {
        StringBuilder out = new StringBuilder();
        for (Stat s : stats) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(s.display.length() > 0 ? s.display : s.key);
        }
        return out.length() == 0 ? "none yet" : out.toString();
    }
}
