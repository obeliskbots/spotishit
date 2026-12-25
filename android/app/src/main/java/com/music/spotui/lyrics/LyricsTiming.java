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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Compares the timing of two lyric files for the same song and corrects one against the other.
 *
 * Providers can carry lyrics timed against a different master of a song: another release with
 * a longer intro, an album version where the track plays a single edit, or a sync made by hand
 * against a different upload. Every line is then early or late by the same amount, which reads
 * as lyrics that are completely off. [align] pairs the lines of two files by their words, in
 * order, and measures how far apart the pairs are; [verify] uses those measurements against
 * references that are tied to the playing recording (the catalog's own line timing first) and
 * moves the lyrics when the references agree that they are off.
 */
public final class LyricsTiming {
    private LyricsTiming() { }

    /** Smallest correction that is applied. Smaller differences are normal between syncs. */
    public static final long MIN_SHIFT_MS = 650;

    /** Largest spread of the per-line differences for an alignment to count. */
    public static final double MAX_SPREAD_MS = 380;

    /** Differences in speed below this share are treated as none. */
    public static final double MIN_SLOPE_CHANGE = 0.012;

    /** How two lyric files line up. [offsetMs] is added to the subject to reach the reference. */
    public static final class Fit {
        public final int matched, lines;
        public final long offsetMs;
        public final double slope, interceptMs, spreadMs;

        Fit(int matched, int lines, long offsetMs, double slope, double interceptMs, double spreadMs) {
            this.matched = matched;
            this.lines = lines;
            this.offsetMs = offsetMs;
            this.slope = slope;
            this.interceptMs = interceptMs;
            this.spreadMs = spreadMs;
        }

        /** True when enough lines matched closely enough for the result to be trusted. */
        public boolean usable() {
            return matched >= 4 && matched >= Math.ceil(lines * 0.25) && spreadMs <= MAX_SPREAD_MS;
        }

        /** True when the subject's timing already agrees with the reference. */
        public boolean agrees() {
            return Math.abs(offsetMs) < MIN_SHIFT_MS && Math.abs(slope - 1) < MIN_SLOPE_CHANGE;
        }

        /** True when the speeds differ, so a plain shift would not fix every line. */
        public boolean scaled() {
            return Math.abs(slope - 1) >= MIN_SLOPE_CHANGE;
        }

        @Override public String toString() {
            return String.format(Locale.ROOT, "matched=%d/%d offset=%d slope=%.4f spread=%.0f", matched, lines, offsetMs, slope, spreadMs);
        }
    }

    /** A lyric file whose timing belongs to the playing recording. */
    public static final class Reference {
        public final JSONObject data;
        public final String name;
        /**
         * True when the file is the recording's own timing, such as the catalog's line sync for
         * the track id. Such a reference can decide on its own; others only vote.
         */
        public final boolean exact;

        public Reference(JSONObject data, String name, boolean exact) {
            this.data = data;
            this.name = name == null ? "" : name;
            this.exact = exact;
        }
    }

    /** What [verify] decided. [apply] is false when the subject is kept as it is. */
    public static final class Verdict {
        public final boolean checked, apply;
        public final Fit fit;
        public final String reference;
        public final int agreeing;

        Verdict(boolean checked, boolean apply, Fit fit, String reference, int agreeing) {
            this.checked = checked;
            this.apply = apply;
            this.fit = fit;
            this.reference = reference;
            this.agreeing = agreeing;
        }

        static Verdict unchecked() { return new Verdict(false, false, null, "", 0); }
    }

    private static final class Line {
        final long start;
        final String text;
        final Set<String> words;

        Line(long start, String text) {
            this.start = start;
            this.text = text;
            this.words = new HashSet<>(Arrays.asList(text.split(" ")));
        }
    }

    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    static String normalize(String value) {
        if (value == null) return "";
        String text = ACCENTS.matcher(Normalizer.normalize(value, Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);
        text = text.replace("’", "").replace("'", "");
        return NON_WORD.matcher(text).replaceAll(" ").trim();
    }

    private static List<Line> lines(JSONObject data) {
        List<Line> out = new ArrayList<>();
        JSONArray lines = data == null ? null : data.optJSONArray("lines");
        if (lines == null || "Static".equals(data.optString("mode"))) return out;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            long start = line.optLong("start", -1);
            JSONArray words = line.optJSONArray("words");
            if (words != null && words.length() > 0) {
                JSONObject first = words.optJSONObject(0);
                if (first != null && first.optLong("start", -1) >= 0) start = Math.min(start < 0 ? Long.MAX_VALUE : start, first.optLong("start"));
            }
            String text = normalize(line.optString("text"));
            if (start < 0 || text.isEmpty()) continue;
            out.add(new Line(start, text));
        }
        return out;
    }

    static double similarity(Line a, Line b) {
        if (a.text.equals(b.text)) return 1;
        int shared = 0;
        for (String word : a.words) if (b.words.contains(word)) shared++;
        int union = a.words.size() + b.words.size() - shared;
        return union == 0 ? 0 : (double) shared / union;
    }

    /**
     * Pairs the lines of [subject] and [reference] by their words, keeping both in order, and
     * measures how far the reference's lines are from the subject's. Repeated lines such as a
     * chorus pair with the occurrence at the same place in the song, because the pairing keeps
     * the order and uses as many lines as possible. Returns null when the files share no lines.
     */
    public static Fit align(JSONObject subject, JSONObject reference) {
        List<Line> a = lines(subject), b = lines(reference);
        if (a.isEmpty() || b.isEmpty()) return null;
        int n = a.size(), m = b.size();
        int[][] score = new int[n + 1][m + 1];
        boolean[][] same = new boolean[n][m];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                same[i][j] = similarity(a.get(i), b.get(j)) >= 0.6;
                int best = Math.max(score[i + 1][j], score[i][j + 1]);
                if (same[i][j]) best = Math.max(best, score[i + 1][j + 1] + 1);
                score[i][j] = best;
            }
        }
        List<long[]> pairs = new ArrayList<>();
        int i = 0, j = 0;
        while (i < n && j < m) {
            if (same[i][j] && score[i][j] == score[i + 1][j + 1] + 1) {
                pairs.add(new long[]{a.get(i).start, b.get(j).start});
                i++;
                j++;
            } else if (score[i + 1][j] >= score[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        if (pairs.isEmpty()) return null;
        double[] deltas = new double[pairs.size()];
        for (int k = 0; k < deltas.length; k++) deltas[k] = pairs.get(k)[1] - pairs.get(k)[0];
        double median = median(deltas.clone());
        double[] deviation = new double[deltas.length];
        for (int k = 0; k < deltas.length; k++) deviation[k] = Math.abs(deltas[k] - median);
        double spread = median(deviation.clone());
        double limit = Math.max(3 * spread, 450);
        List<long[]> inliers = new ArrayList<>();
        for (int k = 0; k < deltas.length; k++) if (deviation[k] <= limit) inliers.add(pairs.get(k));
        double slope = 1, intercept = median;
        if (inliers.size() >= 6) {
            double sx = 0, sy = 0;
            for (long[] pair : inliers) { sx += pair[0]; sy += pair[1]; }
            double mx = sx / inliers.size(), my = sy / inliers.size(), sxx = 0, sxy = 0;
            for (long[] pair : inliers) { sxx += (pair[0] - mx) * (pair[0] - mx); sxy += (pair[0] - mx) * (pair[1] - my); }
            // Only a long enough stretch of the song tells a change of speed from noise.
            if (sxx > 0 && (inliers.get(inliers.size() - 1)[0] - inliers.get(0)[0]) > 30_000) {
                double fitted = sxy / sxx;
                if (Math.abs(fitted - 1) >= MIN_SLOPE_CHANGE && fitted > 0.6 && fitted < 1.6) {
                    double[] residual = new double[inliers.size()];
                    double fittedIntercept = my - fitted * mx;
                    for (int k = 0; k < residual.length; k++) {
                        long[] pair = inliers.get(k);
                        residual[k] = Math.abs(pair[1] - (fittedIntercept + fitted * pair[0]));
                    }
                    double fittedSpread = median(residual);
                    // The scaled fit must explain the lines clearly better than a shift does.
                    if (fittedSpread < spread * 0.6) {
                        slope = fitted;
                        intercept = fittedIntercept;
                        spread = fittedSpread;
                    }
                }
            }
        }
        double[] kept = new double[inliers.size()];
        for (int k = 0; k < kept.length; k++) kept[k] = inliers.get(k)[1] - inliers.get(k)[0];
        long offset = Math.round(slope == 1 ? median(kept) : intercept + (slope - 1) * a.get(0).start);
        if (slope == 1) intercept = offset;
        return new Fit(inliers.size(), Math.min(n, m), offset, slope, intercept, spread);
    }

    private static double median(double[] values) {
        if (values.length == 0) return 0;
        Arrays.sort(values);
        int mid = values.length / 2;
        return values.length % 2 == 1 ? values[mid] : (values[mid - 1] + values[mid]) / 2;
    }

    /**
     * Decides whether [subject] is off against [references] and by how much.
     *
     * The first exact reference (tied to the playing recording by its catalog id; pass the
     * catalog's own timing first) decides on its own when it matches clearly. A weaker exact
     * match is overruled when two other references agree with the subject. Without an exact
     * reference, at least two references must agree with each other on the same correction.
     */
    public static Verdict verify(JSONObject subject, List<Reference> references) {
        return verify(subject, references, false);
    }

    /**
     * As {@link #verify(JSONObject, List)}, for a subject that may have been found by the
     * recording's own identifier. When [subjectExact] is true the subject belongs to the
     * recording that plays, and a recording has one tempo, so a reference that would change the
     * subject's speed was timed against another version of the song (for example a catalog sync
     * of the original song attached to a sped up or remixed release). Such a correction is not
     * applied; a plain shift still is.
     */
    public static Verdict verify(JSONObject subject, List<Reference> references, boolean subjectExact) {
        List<Fit> fits = new ArrayList<>();
        List<Reference> used = new ArrayList<>();
        for (Reference reference : references) {
            if (reference == null || reference.data == null || reference.data == subject) continue;
            Fit fit = align(subject, reference.data);
            if (fit == null || !fit.usable()) continue;
            fits.add(fit);
            used.add(reference);
        }
        if (fits.isEmpty()) return Verdict.unchecked();
        int primary = -1;
        for (int k = 0; k < used.size(); k++) if (used.get(k).exact) { primary = k; break; }
        if (primary >= 0) {
            Fit fit = fits.get(primary);
            if (fit.agrees()) return new Verdict(true, false, fit, used.get(primary).name, 1);
            if (subjectExact && fit.scaled()) return new Verdict(true, false, fit, used.get(primary).name, 0);
            // A clear match against the recording's own timing decides on its own: sources that
            // copy one another can all share the same wrong master.
            boolean strong = fit.matched >= Math.ceil(fit.lines * 0.4) && fit.spreadMs <= 300;
            if (strong) return new Verdict(true, true, fit, used.get(primary).name, 1);
            int withSubject = 0, withPrimary = 1;
            for (int k = 0; k < fits.size(); k++) {
                if (k == primary) continue;
                if (fits.get(k).agrees()) withSubject++;
                else if (Math.abs(fits.get(k).offsetMs - fit.offsetMs) < 450) withPrimary++;
            }
            if (withSubject >= 2 && withSubject > withPrimary - 1) return new Verdict(true, false, fit, used.get(primary).name, withSubject);
            return new Verdict(true, true, fit, used.get(primary).name, withPrimary);
        }
        for (int k = 0; k < fits.size(); k++) {
            Fit fit = fits.get(k);
            if (fit.agrees() || subjectExact && fit.scaled()) continue;
            int agreeing = 1;
            for (int other = 0; other < fits.size(); other++) {
                Fit candidate = fits.get(other);
                if (other == k || candidate.agrees() || subjectExact && candidate.scaled()) continue;
                if (Math.abs(candidate.offsetMs - fit.offsetMs) < 450) agreeing++;
            }
            if (agreeing >= 2) return new Verdict(true, true, fit, used.get(k).name, agreeing);
        }
        return new Verdict(true, false, fits.get(0), used.get(0).name, 1);
    }

    /** A copy of [data] with every time moved by [deltaMs]. Times stay at zero or later. */
    public static JSONObject shifted(JSONObject data, long deltaMs) {
        return transformed(data, 1, deltaMs);
    }

    /** A copy of [data] with every time t replaced by slope * t + interceptMs. */
    public static JSONObject transformed(JSONObject data, double slope, double interceptMs) {
        if (data == null) return null;
        try {
            JSONObject copy = LyricsJson.copy(data);
            if (slope == 1 && Math.round(interceptMs) == 0) return copy;
            JSONArray lines = copy.optJSONArray("lines");
            if (lines == null || "Static".equals(copy.optString("mode"))) return copy;
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.optJSONObject(i);
                if (line == null) continue;
                move(line, slope, interceptMs);
                JSONArray background = line.optJSONArray("background");
                for (int b = 0; background != null && b < background.length(); b++) {
                    JSONObject backing = background.optJSONObject(b);
                    if (backing != null) move(backing, slope, interceptMs);
                }
            }
            return copy;
        } catch (Exception error) {
            return data;
        }
    }

    private static void move(JSONObject line, double slope, double intercept) throws Exception {
        moveKey(line, "start", slope, intercept);
        moveKey(line, "end", slope, intercept);
        JSONArray words = line.optJSONArray("words");
        for (int w = 0; words != null && w < words.length(); w++) {
            JSONObject word = words.optJSONObject(w);
            if (word == null) continue;
            moveKey(word, "start", slope, intercept);
            moveKey(word, "end", slope, intercept);
        }
    }

    private static void moveKey(JSONObject object, String key, double slope, double intercept) throws Exception {
        if (!object.has(key)) return;
        long value = object.optLong(key, -1);
        if (value < 0) return;
        object.put(key, Math.max(0, Math.round(value * slope + intercept)));
    }
}
