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

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-Java timing, spring physics, and timeline engine for the native synced lyrics renderer.
 * Mirrors the motion curves, clock interpolation, focus rules, and credit normalization used by
 * the web lyrics renderer.
 */
public final class SpicyNativeMotion {

    private static final double SLEEP_OFFSET_SQ_LIMIT = (1.0 / 3840.0) * (1.0 / 3840.0);
    private static final double SLEEP_VELOCITY_SQ_LIMIT = 1e-2 * 1e-2;
    private static final double EPS = 1e-5;
    private static final double TWO_PI = 2.0 * Math.PI;
    /** The strongest blur of a line far from the one being sung: a standard deviation, in dp. */
    static final float MAX_BLUR = 6.83125f;
    public static final long INSTRUMENTAL_BREAK_MS = 3_000L;
    public static final long PAUSE_DOTS_HIDE_BEFORE_VOCALS_MS = 500L;
    public static final long PAUSE_DOTS_SETTLE_BEFORE_VOCALS_MS = 550L;
    private static final Pattern RTL_PATTERN =
            Pattern.compile("[\u0590-\u08ff\ufb1d-\ufdff\ufe70-\ufeff]");

    private static final CubicSpline WORD_SCALE =
            new CubicSpline(new double[] {0, 0.7, 1}, new double[] {0.95, 1.0505, 1});
    private static final CubicSpline LETTER_SCALE =
            new CubicSpline(new double[] {0, 0.7, 1}, new double[] {0.95, 1.175, 1});
    private static final CubicSpline WORD_Y =
            new CubicSpline(new double[] {0, 0.9, 1}, new double[] {0.01, -1.0 / 60.0, 0});
    private static final CubicSpline LETTER_Y =
            new CubicSpline(new double[] {0, 0.9, 1}, new double[] {0.01, -1.0 / 56.0, 0});
    private static final CubicSpline WORD_GLOW =
            new CubicSpline(new double[] {0, 0.15, 0.6, 1}, new double[] {0, 1, 1, 0});
    private static final CubicSpline LINE_GLOW =
            new CubicSpline(new double[] {0, 0.5, 1}, new double[] {0, 1, 0});
    private static final CubicSpline DOT_SCALE =
            new CubicSpline(new double[] {0, 0.7, 1}, new double[] {0.75, 1.05, 1});
    private static final CubicSpline DOT_Y =
            new CubicSpline(new double[] {0, 0.9, 1}, new double[] {0, -0.12, 0});
    private static final CubicSpline DOT_GLOW =
            new CubicSpline(new double[] {0, 0.6, 1}, new double[] {0, 1, 1});
    private static final CubicSpline DOT_OPACITY =
            new CubicSpline(new double[] {0, 0.6, 1}, new double[] {0.35, 1, 1});

    /** A reusable sample of the original Spotishit instrumental dot animation. */
    public static final class PauseDot {
        public double scale;
        public double y;
        public double glow;
        public float opacity;

        public void update(double fraction) {
            scale = DOT_SCALE.at(fraction);
            y = DOT_Y.at(fraction);
            glow = DOT_GLOW.at(fraction);
            opacity = (float) clamp(DOT_OPACITY.at(fraction), 0.25, 1.0);
        }
    }

    /** A value that moves to a new one over a fixed time, as a CSS transition with the usual easing does. */
    static final class Transition {
        private final double durationMs;
        private double from = Double.NaN;
        private double target = Double.NaN;
        private double value = Double.NaN;
        private double startMs;

        Transition(double durationMs) {
            this.durationMs = durationMs;
        }

        /** Heads for {@code next} and returns the value at {@code nowMs}. The first value is taken at once. */
        double follow(double next, double nowMs) {
            if (next != target) {
                from = Double.isNaN(value) ? next : value;
                target = next;
                startMs = nowMs;
            }
            double part = clamp((nowMs - startMs) / durationMs, 0.0, 1.0);
            value = part >= 1.0 ? target : from + (target - from) * ease(part);
            return value;
        }

        /** The curve named "ease", cubic-bezier(0.25, 0.1, 0.25, 1). */
        static double ease(double part) {
            double low = 0.0;
            double high = 1.0;
            for (int i = 0; i < 12; i++) {
                double middle = (low + high) / 2.0;
                if (bezier(middle, 0.25, 0.25) < part) {
                    low = middle;
                } else {
                    high = middle;
                }
            }
            return bezier((low + high) / 2.0, 0.1, 1.0);
        }

        private static double bezier(double at, double first, double second) {
            double rest = 1.0 - at;
            return 3.0 * rest * rest * at * first + 3.0 * rest * at * at * second + at * at * at;
        }
    }

    /** Natural cubic spline interpolation matching the web renderer curves. */
    public static final class CubicSpline {
        private final double[] xs;
        private final double[] ys;
        private final double[] ks;

        public CubicSpline(double[] xs, double[] ys) {
            this.xs = xs.clone();
            this.ys = ys.clone();
            this.ks = solveNaturalKs(this.xs, this.ys);
        }

        private static double[] solveNaturalKs(double[] xs, double[] ys) {
            int n = xs.length - 1;
            double[][] a = new double[n + 1][n + 2];
            for (int i = 1; i < n; i++) {
                double dxPrev = xs[i] - xs[i - 1];
                double dxNext = xs[i + 1] - xs[i];
                a[i][i - 1] = 1.0 / dxPrev;
                a[i][i] = 2.0 * (1.0 / dxPrev + 1.0 / dxNext);
                a[i][i + 1] = 1.0 / dxNext;
                a[i][n + 1] = 3.0 * ((ys[i] - ys[i - 1]) / (dxPrev * dxPrev)
                        + (ys[i + 1] - ys[i]) / (dxNext * dxNext));
            }
            double dx0 = xs[1] - xs[0];
            a[0][0] = 2.0 / dx0;
            a[0][1] = 1.0 / dx0;
            a[0][n + 1] = 3.0 * (ys[1] - ys[0]) / (dx0 * dx0);
            double dxN = xs[n] - xs[n - 1];
            a[n][n - 1] = 1.0 / dxN;
            a[n][n] = 2.0 / dxN;
            a[n][n + 1] = 3.0 * (ys[n] - ys[n - 1]) / (dxN * dxN);
            return gaussianSolve(a);
        }

        private static double[] gaussianSolve(double[][] a) {
            int m = a.length;
            int h = 0;
            int k = 0;
            while (h < m && k <= m) {
                int maxRow = h;
                double maxVal = Double.NEGATIVE_INFINITY;
                for (int i = h; i < m; i++) {
                    double v = Math.abs(a[i][k]);
                    if (v > maxVal) {
                        maxVal = v;
                        maxRow = i;
                    }
                }
                if (a[maxRow][k] == 0.0) {
                    k++;
                } else {
                    double[] tmp = a[h];
                    a[h] = a[maxRow];
                    a[maxRow] = tmp;
                    for (int i = h + 1; i < m; i++) {
                        double f = a[i][k] / a[h][k];
                        a[i][k] = 0.0;
                        for (int j = k + 1; j <= m; j++) {
                            a[i][j] -= a[h][j] * f;
                        }
                    }
                    h++;
                    k++;
                }
            }
            double[] x = new double[m];
            for (int i = m - 1; i >= 0; i--) {
                double s = a[i][i] != 0.0 ? a[i][m] / a[i][i] : 0.0;
                x[i] = s;
                for (int j = i - 1; j >= 0; j--) {
                    a[j][m] -= a[j][i] * s;
                    a[j][i] = 0.0;
                }
            }
            return x;
        }

        public double at(double t) {
            if (t <= xs[0]) return ys[0];
            if (t >= xs[xs.length - 1]) return ys[ys.length - 1];
            int lo = 0;
            int hi = xs.length;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                if (xs[mid] < t && mid != lo) {
                    lo = mid;
                } else if (xs[mid] >= t && mid != hi) {
                    hi = mid;
                } else {
                    hi = lo;
                }
            }
            int i = Math.max(1, Math.min(xs.length - 1, lo + 1));
            double dx = xs[i] - xs[i - 1];
            double u = (t - xs[i - 1]) / dx;
            double a = ks[i - 1] * dx - (ys[i] - ys[i - 1]);
            double b = -ks[i] * dx + (ys[i] - ys[i - 1]);
            return (1.0 - u) * ys[i - 1] + u * ys[i] + u * (1.0 - u) * (a * (1.0 - u) + b * u);
        }
    }

    /** Damped harmonic spring solver for glyph, row, pan, and scroll animations. */
    public static final class Spring {
        private final double d;
        private final double f;
        private double g;
        private double p;
        private double v;

        public Spring(double startPosition, double frequency, double dampingRatio) {
            this.d = dampingRatio;
            this.f = frequency;
            this.g = startPosition;
            this.p = startPosition;
            this.v = 0.0;
        }

        public double step(double dt) {
            double omega = f * TWO_PI;
            double goal = g;
            double pos = p;
            double vel = v;

            if (d == 1.0) {
                double q = Math.exp(-omega * dt);
                double w = dt * q;
                double c0 = q + w * omega;
                double c2 = q - w * omega;
                double c3 = w * omega * omega;
                double o = pos - goal;
                pos = o * c0 + vel * w + goal;
                vel = vel * c2 - o * c3;
            } else if (d < 1.0) {
                double q = Math.exp(-d * omega * dt);
                double c = Math.sqrt(1.0 - d * d);
                double ang = dt * omega * c;
                double cs = Math.cos(ang);
                double sn = Math.sin(ang);
                double z;
                if (c > EPS) {
                    z = sn / c;
                } else {
                    double a = dt * omega;
                    z = a + ((a * a) * (c * c) * (c * c) / 20.0 - c * c) * (a * a * a) / 6.0;
                }
                double y;
                if (omega * c > EPS) {
                    y = sn / (omega * c);
                } else {
                    double b = omega * c;
                    y = dt + ((dt * dt) * (b * b) * (b * b) / 20.0 - b * b) * (dt * dt * dt) / 6.0;
                }
                double o = pos - goal;
                pos = (o * (cs + z * d) + vel * y) * q + goal;
                vel = (vel * (cs - z * d) - o * (z * omega)) * q;
            } else {
                double c = Math.sqrt(d * d - 1.0);
                double r1 = -omega * (d + c);
                double r2 = -omega * (d - c);
                double ec1 = Math.exp(r1 * dt);
                double ec2 = Math.exp(r2 * dt);
                double o = pos - goal;
                double co2 = (vel - o * r1) / (2.0 * omega * c);
                double co1 = ec1 * (o - co2);
                pos = co1 + co2 * ec2 + goal;
                vel = co1 * r1 + co2 * ec2 * r2;
            }

            this.p = pos;
            this.v = vel;
            return pos;
        }

        public boolean canSleep() {
            if (v * v > SLEEP_VELOCITY_SQ_LIMIT) return false;
            double offset = p - g;
            return offset * offset <= SLEEP_OFFSET_SQ_LIMIT;
        }

        public double goal() {
            return g;
        }

        public double position() {
            return p;
        }

        public void setGoal(double goal, boolean snap) {
            if (snap) {
                this.p = goal;
                this.g = goal;
                this.v = 0.0;
            } else {
                this.g = goal;
            }
        }
    }

    /** Interpolates playback position between host samples. */
    public static final class PlaybackClock {
        private double positionAtReceipt;
        private double receivedAtMs;
        private double durationMs;
        private double speed = 1.0;
        private boolean playing;
        private long lastSampledAt = -1L;

        public boolean sync(
                double positionMs,
                double durationMs,
                boolean playing,
                boolean hasClockPlaying,
                boolean clockPlaying,
                double speed,
                boolean hasSampledAt,
                long sampledAt,
                double nowMs,
                boolean hasHostUptime,
                long hostUptime) {
            if (!Double.isFinite(positionMs)) return false;
            if (hasSampledAt && sampledAt < lastSampledAt) return false;
            if (hasSampledAt) lastSampledAt = sampledAt;
            double clampedSpeed = Double.isFinite(speed) && speed > 0.0 ? Math.min(4.0, speed) : 1.0;
            double age = (hasHostUptime && hasSampledAt)
                    ? Math.max(0.0, Math.min(1000.0, (double) (hostUptime - sampledAt)))
                    : 0.0;
            boolean effectivePlaying = hasClockPlaying ? clockPlaying : playing;
            this.durationMs = Double.isFinite(durationMs) && durationMs > 0.0 ? durationMs : 0.0;
            this.speed = clampedSpeed;
            this.playing = effectivePlaying;
            this.receivedAtMs = nowMs;
            this.positionAtReceipt = Math.max(0.0, positionMs + (effectivePlaying ? age * clampedSpeed : 0.0));
            return true;
        }

        public double position(double nowMs) {
            double delta = playing ? Math.max(0.0, Math.min(1250.0, nowMs - receivedAtMs)) * speed : 0.0;
            double max = durationMs > 0.0 ? durationMs : Double.POSITIVE_INFINITY;
            return Math.max(0.0, Math.min(max, positionAtReceipt + delta));
        }

        public void reset() {
            lastSampledAt = -1L;
            positionAtReceipt = 0.0;
            receivedAtMs = 0.0;
            durationMs = 0.0;
            speed = 1.0;
            playing = false;
        }
    }

    /** Display and timing settings synchronized with SharedPreferences and TuneUi. */
    public static final class Config {
        public int offsetMs = 0;
        public int scrollLeadMs = 0;
        public boolean smoothScroll = true;
        public boolean horizontal = false;
        public boolean romanized = false;
        public boolean seekCompensation = true;
        public int sizePercent = 100;
        public int align = 0;
        public int spacing = 1;
        public int dim = 1;
        public boolean bold = true;
        public boolean blur = true;
        public boolean reducedMotion = false;

        public Config copy() {
            Config c = new Config();
            c.offsetMs = offsetMs;
            c.scrollLeadMs = scrollLeadMs;
            c.smoothScroll = smoothScroll;
            c.horizontal = horizontal;
            c.romanized = romanized;
            c.seekCompensation = seekCompensation;
            c.sizePercent = sizePercent;
            c.align = align;
            c.spacing = spacing;
            c.dim = dim;
            c.bold = bold;
            c.blur = blur;
            c.reducedMotion = reducedMotion;
            return c;
        }
    }

    /** Normalized syllable or word span inside a lyric line. */
    public static final class WordTiming {
        public final int from;
        public final int to;
        public final int romanFrom;
        public final int romanTo;
        public final long startMs;
        public final long endMs;

        public WordTiming(int from, int to, int romanFrom, int romanTo, long startMs, long endMs) {
            this.from = from;
            this.to = to;
            this.romanFrom = romanFrom;
            this.romanTo = romanTo;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    /** Normalized lyric line parsed from SpicyData JSON. */
    public static final class LineData {
        public final String text;
        public final String roman;
        public final long startMs;
        public final long endMs;
        public final boolean opposite;
        public final List<WordTiming> words;
        public final List<LineData> background;
        /** The line in the listener's translation language, or an empty string. */
        public String translation = "";

        public LineData(
                String text,
                String roman,
                long startMs,
                long endMs,
                boolean opposite,
                List<WordTiming> words,
                List<LineData> background) {
            this.text = text;
            this.roman = roman;
            this.startMs = startMs;
            this.endMs = endMs;
            this.opposite = opposite;
            this.words = words;
            this.background = background;
        }
    }

    /** Row classification matching SpicyMotion.ts. */
    public enum RowKind {
        LEAD,
        BACKGROUND,
        GAP
    }

    /** Normalized contributor attribution. */
    public static final class Contributor {
        public final String role;
        public final String label;
        public final String username;
        public final String id;
        public final String avatar;

        public Contributor(String role, String label, String username, String id, String avatar) {
            this.role = role;
            this.label = label;
            this.username = username;
            this.id = id;
            this.avatar = avatar;
        }
    }

    /** Normalized lyrics credits metadata. */
    public static final class CreditsData {
        public final String provider;
        public final List<String> writers;
        public final List<Contributor> contributors;
        public final boolean community;
        public final boolean savedOffline;

        public CreditsData(
                String provider,
                List<String> writers,
                List<Contributor> contributors,
                boolean community,
                boolean savedOffline) {
            this.provider = provider;
            this.writers = writers;
            this.contributors = contributors;
            this.community = community;
            this.savedOffline = savedOffline;
        }
    }

    /** Animated glyph (dot, word, or letter) inside a lyric row. */
    public static final class GlyphState {
        public final String text;
        public final long startMs;
        public final long endMs;
        public final boolean isDot;
        public final boolean isSpace;
        public final boolean isSeparator;
        public final Spring scale;
        public final Spring y;
        public final Spring glow;
        public final List<GlyphState> letters = new ArrayList<>();

        public float actualScale = 1f;
        public float actualY = 0f;
        public float actualGlow = 0f;
        public float actualFill = 0f;
        public float dotOpacity = 1f;
        public boolean active;
        public boolean moving;

        // Layout coordinates populated by the Android canvas layout pass.
        public float layoutX;
        public float layoutWidth;
        public float trackLeft;
        public int visualLine;

        public GlyphState(
                String text,
                long startMs,
                long endMs,
                boolean isDot,
                boolean isSpace,
                boolean isSeparator,
                double initScale,
                double initY,
                double initGlow) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
            this.isDot = isDot;
            this.isSpace = isSpace;
            this.isSeparator = isSeparator;
            this.scale = new Spring(initScale, 0.88, 0.64);
            this.y = new Spring(initY, 1.45, 0.4);
            this.glow = new Spring(initGlow, 1.18, 0.56);
        }
    }

    /** Visual line segment produced during word wrapping of a syllable row. */
    public static final class VisualSegment {
        public final List<GlyphState> tokens = new ArrayList<>();
        public float width;
        public float xOffset;
        public float baselineOffsetY;
    }

    /** Timeline row with its springs, animation outputs, and layout bounds. */
    public static final class RowState {
        public final LineData line;
        public final int group;
        public final RowKind kind;
        public final long groupEndMs;
        public final boolean rightToLeft;
        public final Spring scale = new Spring(1.0, 0.88, 0.64);
        public final Spring y = new Spring(0.0, 1.45, 0.4);
        public final Spring glow = new Spring(0.0, 1.0, 0.5);
        public final Spring pan = new Spring(0.0, 4.0, 1.0);
        final Transition blur = new Transition(420.0);
        final Transition fade = new Transition(360.0);
        public final List<GlyphState> tokens = new ArrayList<>();
        public final List<GlyphState> animatedWords = new ArrayList<>();
        public final List<VisualSegment> visualSegments = new ArrayList<>();

        public float actualScale = 1f;
        public float actualY = 0f;
        public float actualGlow = 0f;
        public float actualFill = 0f;
        public float opacity = 0.51f;
        /** How far the line is blurred: the standard deviation, in pixels. */
        public float blurPx = 0f;
        public boolean active;
        public boolean sung;
        public boolean unsung;
        public boolean gapHidden;
        public boolean resourceIdle;
        public float panPosition;
        public float panLimit;
        public float windowWidth;

        // Vertical geometry in pixels (relative to lyrics container top).
        public float top;
        public float height;
        public float bottomMargin;
        public Object staticLayout;
        /** The laid-out translation under the line, or null. */
        public Object translationLayout;
        /** Height of the lyric text itself, without the translation under it. */
        public float textHeight;

        public RowState(LineData line, int group, RowKind kind, long groupEndMs, boolean gapHidden) {
            this.line = line;
            this.group = group;
            this.kind = kind;
            this.groupEndMs = groupEndMs;
            this.rightToLeft = isRtl(line.text);
            this.gapHidden = gapHidden;
        }
    }

    /** Frame result produced by {@link MotionController#update}. */
    public static final class MotionResult {
        public int focusIndex = -1;
        public boolean completed;
        public boolean inGap;
        public boolean following = true;
        public boolean reading;
        public boolean layoutDirty;
        public boolean animating;
        public float scrollPosition;
    }

    public static boolean isRtl(String text) {
        return text != null && RTL_PATTERN.matcher(text).find();
    }

    public static List<String> splitGraphemes(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
        it.setText(text);
        int start = it.first();
        for (int end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            out.add(text.substring(start, end));
        }
        return out;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double progress(double position, double start, double end) {
        return clamp((position - start) / Math.max(1.0, end - start), 0.0, 1.0);
    }

    private static double step(Spring spring, double dt) {
        return spring.canSleep() ? spring.goal() : spring.step(dt);
    }

    private static float precise(double v) {
        return (float) (Math.round(v * 10000.0) / 10000.0);
    }

    /** Parses normalized lines from a SpicyData JSON payload. */
    public static List<LineData> parseLines(JSONObject data) {
        List<LineData> out = new ArrayList<>();
        if (data == null) return out;
        JSONArray lines = data.optJSONArray("lines");
        if (lines == null) return out;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject obj = lines.optJSONObject(i);
            if (obj != null) {
                out.add(parseLine(obj));
            }
        }
        return out;
    }

    private static LineData parseLine(JSONObject obj) {
        String text = obj.optString("text", "");
        String roman = obj.optString("roman", "");
        long start = obj.optLong("start", -1L);
        long end = obj.optLong("end", -1L);
        boolean opposite = obj.optBoolean("opposite", false);
        List<WordTiming> words = new ArrayList<>();
        JSONArray wordArr = obj.optJSONArray("words");
        if (wordArr != null) {
            for (int i = 0; i < wordArr.length(); i++) {
                JSONObject w = wordArr.optJSONObject(i);
                if (w == null) continue;
                int from = w.optInt("from", -1);
                int to = w.optInt("to", -1);
                int rFrom = w.has("romanFrom") && !w.isNull("romanFrom") ? w.optInt("romanFrom", -1) : -1;
                int rTo = w.has("romanTo") && !w.isNull("romanTo") ? w.optInt("romanTo", -1) : -1;
                long wStart = w.optLong("start", -1L);
                long wEnd = w.optLong("end", -1L);
                words.add(new WordTiming(from, to, rFrom, rTo, wStart, wEnd));
            }
        }
        List<LineData> bg = new ArrayList<>();
        JSONArray bgArr = obj.optJSONArray("background");
        if (bgArr != null) {
            for (int i = 0; i < bgArr.length(); i++) {
                JSONObject b = bgArr.optJSONObject(i);
                if (b != null) bg.add(parseLine(b));
            }
        }
        LineData parsed = new LineData(text, roman, start, end, opposite, words, bg);
        parsed.translation = obj.optString("translation", "").trim();
        return parsed;
    }

    private static String providerDisplayName(String value) {
        if (value == null) return "";
        String original = value.trim();
        String normalized = original.toLowerCase(Locale.ROOT).replaceAll("[\\s_-]+", "");
        if ("spt".equals(normalized) || "spotify".equals(normalized)) return "Spotify";
        if ("aml".equals(normalized) || "applemusic".equals(normalized)) return "Apple Music";
        if ("spl".equals(normalized) || "spicylyrics".equals(normalized)) return "Spicy Lyrics";
        if ("ldb".equals(normalized) || "localdb".equals(normalized) || "localdatabase".equals(normalized)) {
            return "Local library";
        }
        if ("lrclib".equals(normalized)) return "LRCLIB";
        return "Unknown source".equals(original) ? "" : original;
    }

    /** Normalizes credits and contributor attribution from a SpicyData JSON payload. */
    public static CreditsData parseCredits(JSONObject input) {
        if (input == null) {
            return new CreditsData("", Collections.emptyList(), Collections.emptyList(), false, false);
        }
        JSONObject original = input.optJSONObject("original");
        JSONObject originalBody = original != null ? original.optJSONObject("Body") : null;

        JSONArray writerInput = input.optJSONArray("credits");
        if (writerInput == null) writerInput = input.optJSONArray("SongWriters");
        if (writerInput == null && originalBody != null) writerInput = originalBody.optJSONArray("SongWriters");
        Set<String> writerSet = new LinkedHashSet<>();
        if (writerInput != null) {
            for (int i = 0; i < writerInput.length(); i++) {
                Object item = writerInput.opt(i);
                String name = "";
                if (item instanceof String) {
                    name = ((String) item).trim();
                } else if (item instanceof JSONObject) {
                    JSONObject obj = (JSONObject) item;
                    name = obj.optString("name", obj.optString("Name", "")).trim();
                }
                if (!name.isEmpty()) writerSet.add(name);
            }
        }

        JSONObject attribution = input.optJSONObject("attribution");
        if (attribution == null) attribution = input.optJSONObject("TTMLUploadMetadata");
        if (attribution == null) attribution = input.optJSONObject("UploadAttribution");
        if (attribution == null && originalBody != null) {
            attribution = originalBody.optJSONObject("TTMLUploadMetadata");
            if (attribution == null) attribution = originalBody.optJSONObject("UploadAttribution");
        }
        String makerName = "";
        String makerId = "";
        String makerAvatar = "";
        String uploaderName = "";
        String uploaderId = "";
        String uploaderAvatar = "";
        if (attribution != null) {
            JSONObject maker = attribution.optJSONObject("Maker");
            if (maker == null) maker = attribution.optJSONObject("maker");
            JSONObject uploader = attribution.optJSONObject("Uploader");
            if (uploader == null) uploader = attribution.optJSONObject("uploader");

            makerName = maker == null ? "" : textField(maker, "username", "Username", "name");
            makerId = maker == null ? "" : textField(maker, "id", "Id");
            makerAvatar = maker == null ? "" : textField(maker, "avatar", "Avatar");
            uploaderName = uploader == null ? "" : textField(uploader, "username", "Username", "name");
            uploaderId = uploader == null ? "" : textField(uploader, "id", "Id");
            uploaderAvatar = uploader == null ? "" : textField(uploader, "avatar", "Avatar");
        }

        return normalizeCredits(
                input.optString("source", ""),
                input.optString("provider", ""),
                originalBody == null ? "" : originalBody.optString("source", ""),
                new ArrayList<>(writerSet),
                makerName, makerId, makerAvatar,
                uploaderName, uploaderId, uploaderAvatar,
                input.optBoolean("unsaved", false),
                input.optLong("savedAt", 0L));
    }

    /** Normalizes pre-extracted credit fields into displayable {@link CreditsData}. */
    public static CreditsData normalizeCredits(
            String source,
            String providerField,
            String originalSource,
            List<String> writers,
            String makerName,
            String makerId,
            String makerAvatar,
            String uploaderName,
            String uploaderId,
            String uploaderAvatar,
            boolean unsaved,
            long savedAt) {
        Set<String> writerSet = new LinkedHashSet<>();
        if (writers != null) {
            for (String w : writers) {
                if (w != null && !w.trim().isEmpty()) writerSet.add(w.trim());
            }
        }
        String cleanMaker = makerName == null ? "" : makerName.trim();
        String cleanUploader = uploaderName == null ? "" : uploaderName.trim();
        List<Contributor> contributors = new ArrayList<>();
        if (!cleanMaker.isEmpty()) {
            contributors.add(new Contributor(
                    "Maker", "Made by", stripAt(cleanMaker),
                    makerId == null ? "" : makerId.trim(),
                    makerAvatar == null ? "" : makerAvatar.trim()));
        }
        if (!cleanUploader.isEmpty()) {
            contributors.add(new Contributor(
                    "Uploader", cleanMaker.isEmpty() ? "Made by" : "Uploaded by", stripAt(cleanUploader),
                    uploaderId == null ? "" : uploaderId.trim(),
                    uploaderAvatar == null ? "" : uploaderAvatar.trim()));
        }
        String provider = providerDisplayName(source);
        if (provider.isEmpty()) provider = providerDisplayName(providerField);
        if (provider.isEmpty()) provider = providerDisplayName(originalSource);
        boolean community = "Spicy Lyrics".equals(provider) || !contributors.isEmpty();
        boolean savedOffline = !unsaved && savedAt > 0L;
        return new CreditsData(
                provider, new ArrayList<>(writerSet), contributors, community, savedOffline);
    }

    private static String textField(JSONObject obj, String... keys) {
        for (String key : keys) {
            String value = obj.optString(key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String stripAt(String username) {
        return username.startsWith("@") ? username.substring(1) : username;
    }

    /** Builds timeline entries (leads, backgrounds, and 3-dot instrumental gaps). */
    public static List<RowState> buildTimeline(
            List<LineData> lines, String mode, long gapThresholdMs, boolean romanized, boolean reducedMotion) {
        boolean plain = "Static".equals(mode) || "Instrumental".equals(mode);
        List<LineData> clean = new ArrayList<>();
        for (LineData line : lines) {
            LineData displayed = displayLine(line, romanized);
            if (displayed.text != null && !displayed.text.trim().isEmpty()) {
                clean.add(displayed);
            }
        }
        if (!plain) {
            Collections.sort(clean, new Comparator<LineData>() {
                @Override
                public int compare(LineData a, LineData b) {
                    return Long.compare(a.startMs, b.startMs);
                }
            });
        }
        List<RowState> rows = new ArrayList<>();
        long coveredUntil = 0L;
        for (int group = 0; group < clean.size(); group++) {
            LineData line = clean.get(group);
            List<LineData> bgs = new ArrayList<>();
            long groupStart = line.startMs;
            long groupEnd = line.endMs;
            for (LineData bg : line.background) {
                if (bg.text != null && !bg.text.trim().isEmpty()) {
                    bgs.add(bg);
                    groupStart = Math.min(groupStart, bg.startMs);
                    groupEnd = Math.max(groupEnd, bg.endMs);
                }
            }
            if (!plain && groupStart >= 0 && groupStart - coveredUntil >= gapThresholdMs) {
                LineData gapLine = new LineData(
                        "\u2022\u2022\u2022", "", coveredUntil, groupStart, line.opposite,
                        Collections.<WordTiming>emptyList(), Collections.<LineData>emptyList());
                rows.add(createRow(gapLine, group, RowKind.GAP, groupStart, mode, reducedMotion));
            }
            rows.add(createRow(line, group, RowKind.LEAD, groupEnd, mode, reducedMotion));
            for (LineData bg : bgs) {
                LineData bgOwned = new LineData(
                        bg.text, bg.roman, bg.startMs, bg.endMs, line.opposite, bg.words, bg.background);
                rows.add(createRow(bgOwned, group, RowKind.BACKGROUND, groupEnd, mode, reducedMotion));
            }
            coveredUntil = Math.max(coveredUntil, groupEnd);
        }
        return rows;
    }

    private static LineData displayLine(LineData line, boolean romanized) {
        List<LineData> bgs = new ArrayList<>(line.background.size());
        for (LineData bg : line.background) {
            bgs.add(displayLine(bg, romanized));
        }
        if (!romanized || line.roman == null || line.roman.isEmpty() || line.roman.equals(line.text)) {
            LineData same = new LineData(
                    line.text, line.roman, line.startMs, line.endMs, line.opposite, line.words, bgs);
            same.translation = line.translation;
            return same;
        }
        boolean timed = !line.words.isEmpty();
        if (timed) {
            for (WordTiming w : line.words) {
                if (w.romanFrom < 0 || w.romanTo <= w.romanFrom || w.romanTo > line.roman.length()) {
                    timed = false;
                    break;
                }
            }
        }
        List<WordTiming> mappedWords = new ArrayList<>();
        if (timed) {
            for (WordTiming w : line.words) {
                mappedWords.add(new WordTiming(
                        w.romanFrom, w.romanTo, w.romanFrom, w.romanTo, w.startMs, w.endMs));
            }
        }
        LineData romanLine = new LineData(
                line.roman, line.roman, line.startMs, line.endMs, line.opposite, mappedWords, bgs);
        romanLine.translation = line.translation;
        return romanLine;
    }

    private static RowState createRow(
            LineData line, int group, RowKind kind, long groupEndMs, String mode, boolean reducedMotion) {
        boolean gap = kind == RowKind.GAP;
        RowState row = new RowState(line, group, kind, groupEndMs, gap);
        if (gap) {
            long paddedEnd = Math.max(line.startMs, line.endMs - PAUSE_DOTS_SETTLE_BEFORE_VOCALS_MS);
            double duration = (paddedEnd - line.startMs) / 3.0;
            for (int i = 0; i < 3; i++) {
                long dStart = line.startMs + Math.round(duration * i);
                long dEnd = line.startMs + Math.round(duration * (i + 1));
                GlyphState dot = new GlyphState("\u2022", dStart, dEnd, true, false, false, 0.75, 0.0, 0.0);
                row.tokens.add(dot);
                row.animatedWords.add(dot);
            }
            return row;
        }
        if (!"Syllable".equals(mode) || line.words.isEmpty()) {
            return row;
        }
        int cursor = 0;
        for (WordTiming timing : line.words) {
            if (timing.endMs <= timing.startMs
                    || timing.from < cursor
                    || timing.to <= timing.from
                    || timing.to > line.text.length()) {
                continue;
            }
            if (timing.from > cursor) {
                String sep = line.text.substring(cursor, timing.from);
                row.tokens.add(new GlyphState(sep, -1L, -1L, false, sep.trim().isEmpty(), true, 1.0, 0.0, 0.0));
            }
            String wordText = line.text.substring(timing.from, timing.to);
            boolean emphatic = !reducedMotion
                    && (timing.endMs - timing.startMs) >= 1000L
                    && !isRtl(wordText);
            GlyphState glyph = new GlyphState(
                    wordText,
                    timing.startMs,
                    emphatic ? timing.endMs - 250L : timing.endMs,
                    false,
                    false,
                    false,
                    0.95,
                    0.01,
                    0.0);
            if (emphatic) {
                List<String> letters = splitGraphemes(wordText);
                double letterDuration = Math.max(1.0, (double) (timing.endMs - timing.startMs - 250L))
                        / Math.max(1, letters.size());
                for (int i = 0; i < letters.size(); i++) {
                    String ch = letters.get(i);
                    long lStart = timing.startMs + Math.round(i * letterDuration);
                    long lEnd = timing.startMs + Math.round((i + 1) * letterDuration);
                    glyph.letters.add(new GlyphState(
                            ch, lStart, lEnd, false, ch.trim().isEmpty(), false, 0.95, 0.01, 0.0));
                }
            }
            row.tokens.add(glyph);
            row.animatedWords.add(glyph);
            cursor = timing.to;
        }
        if (!row.animatedWords.isEmpty() && cursor < line.text.length()) {
            String tail = line.text.substring(cursor);
            row.tokens.add(new GlyphState(tail, -1L, -1L, false, tail.trim().isEmpty(), true, 1.0, 0.0, 0.0));
        }
        if (row.animatedWords.isEmpty()) {
            row.tokens.clear();
        }
        return row;
    }

    /** Stateful controller executing frame-by-frame motion updates. */
    public static final class MotionController {
        private final Config config = new Config();
        private final List<RowState> rows = new ArrayList<>();
        private final Spring scrollSpring = new Spring(0.0, 2.4, 1.0);
        private final PauseDot pauseDot = new PauseDot();

        private String mode = "Static";
        private boolean inline;
        private boolean hasDuet;
        private long endMs;
        private Double lastPositionMs;
        private int lastFocus = -2;
        private boolean forceFollowing = true;
        /** Whether the lines have been laid out since the lyrics were set. */
        private boolean laidOut;
        private double manualUntilMs;
        private double scrollPosition;
        private double scrollTarget;
        private long manualTimeoutMs = 750L;

        public void setInline(boolean inline) {
            if (this.inline != inline) {
                this.inline = inline;
                reset(scrollPosition);
            }
        }

        public void configure(Config next) {
            this.config.offsetMs = Math.max(-2000, Math.min(2000, next.offsetMs));
            this.config.scrollLeadMs = Math.max(0, Math.min(800, next.scrollLeadMs));
            this.config.smoothScroll = next.smoothScroll;
            this.config.horizontal = next.horizontal;
            this.config.romanized = next.romanized;
            this.config.seekCompensation = next.seekCompensation;
            this.config.sizePercent = Math.max(50, Math.min(200, next.sizePercent));
            this.config.align = Math.max(0, Math.min(2, next.align));
            this.config.spacing = Math.max(0, Math.min(2, next.spacing));
            this.config.dim = Math.max(0, Math.min(2, next.dim));
            this.config.bold = next.bold;
            this.config.blur = next.blur;
            this.config.reducedMotion = next.reducedMotion;
            this.forceFollowing = true;
        }

        public Config config() {
            return config;
        }

        public List<RowState> rows() {
            return rows;
        }

        public String mode() {
            return mode;
        }

        public boolean hasDuet() {
            return hasDuet;
        }

        public long endMs() {
            return endMs;
        }

        public boolean reading() {
            return manualUntilMs > 0.0;
        }

        public void holdFollowing(double nowMs) {
            manualUntilMs = nowMs + manualTimeoutMs;
        }

        public void resumeFollowing() {
            manualUntilMs = 0.0;
            forceFollowing = true;
        }

        /**
         * Follows the sung line to its place after a layout. The first layout of new lyrics is
         * where they start, so the line is shown there at once instead of being scrolled to.
         */
        public void layoutChanged() {
            forceFollowing = true;
            if (!laidOut) {
                laidOut = true;
                moveAtOnce();
            }
        }

        /** Has the next update put everything in its place at once, without a movement. */
        public void moveAtOnce() {
            lastPositionMs = null;
        }

        public void reset(double currentScrollY) {
            laidOut = false;
            lastPositionMs = null;
            lastFocus = -2;
            scrollPosition = Math.max(0.0, currentScrollY);
            scrollTarget = scrollPosition;
            scrollSpring.setGoal(scrollPosition, true);
            resumeFollowing();
        }

        public void setScrollPosition(double currentScrollY) {
            scrollPosition = Math.max(0.0, currentScrollY);
            scrollTarget = scrollPosition;
            scrollSpring.setGoal(scrollPosition, true);
        }

        public long setLyrics(List<LineData> lines, String nextMode) {
            rows.clear();
            mode = nextMode == null || nextMode.isEmpty() ? "Static" : nextMode;
            endMs = 0L;
            hasDuet = false;
            List<RowState> built = buildTimeline(
                    lines, mode, INSTRUMENTAL_BREAK_MS, config.romanized, config.reducedMotion);
            rows.addAll(built);
            for (RowState row : rows) {
                if (row.line.opposite) hasDuet = true;
                if (row.kind != RowKind.GAP) {
                    endMs = Math.max(endMs, row.line.endMs);
                }
            }
            reset(0.0);
            return endMs;
        }

        public int chooseSyllableLead(double positionMs) {
            int activeLead = -1;
            int activeWordLead = -1;
            for (int i = 0; i < rows.size(); i++) {
                RowState row = rows.get(i);
                if (row.kind != RowKind.LEAD || positionMs < row.line.startMs || positionMs >= row.groupEndMs) {
                    continue;
                }
                if (activeLead < 0 || row.line.startMs >= rows.get(activeLead).line.startMs) {
                    activeLead = i;
                }
                boolean singing = false;
                for (GlyphState w : row.animatedWords) {
                    if (positionMs >= w.startMs && positionMs < w.endMs) {
                        singing = true;
                        break;
                    }
                }
                if (!singing) {
                    for (RowState backing : rows) {
                        if (backing.kind == RowKind.BACKGROUND && backing.group == row.group) {
                            for (GlyphState w : backing.animatedWords) {
                                if (positionMs >= w.startMs && positionMs < w.endMs) {
                                    singing = true;
                                    break;
                                }
                            }
                            if (singing) break;
                        }
                    }
                }
                if (singing && (activeWordLead < 0 || row.line.startMs >= rows.get(activeWordLead).line.startMs)) {
                    activeWordLead = i;
                }
            }
            return activeWordLead >= 0 ? activeWordLead : activeLead;
        }

        public int chooseFocus(double positionMs) {
            int latest = -1;
            List<Integer> activeGroups = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                RowState row = rows.get(i);
                if (row.kind != RowKind.BACKGROUND && row.line.startMs <= positionMs) {
                    latest = i;
                }
                if (positionMs >= row.line.startMs && positionMs < row.line.endMs) {
                    if (row.kind == RowKind.GAP) return i;
                    if (row.kind == RowKind.LEAD) {
                        activeGroups.add(i);
                    } else {
                        boolean laterLeadActive = false;
                        for (RowState other : rows) {
                            if (other.kind == RowKind.LEAD
                                    && other.group > row.group
                                    && positionMs >= other.line.startMs
                                    && positionMs < other.line.endMs) {
                                laterLeadActive = true;
                                break;
                            }
                        }
                        if (!laterLeadActive) {
                            int lead = -1;
                            for (int j = 0; j < rows.size(); j++) {
                                if (rows.get(j).kind == RowKind.LEAD && rows.get(j).group == row.group) {
                                    lead = j;
                                    break;
                                }
                            }
                            if (lead >= 0 && !activeGroups.contains(lead)) {
                                activeGroups.add(lead);
                            }
                        }
                    }
                }
            }
            Collections.sort(activeGroups);
            if (!activeGroups.isEmpty()) {
                int first = activeGroups.get(0);
                int last = activeGroups.get(activeGroups.size() - 1);
                RowState anchor = rows.get(first);
                RowState lookahead = null;
                for (RowState row : rows) {
                    if (row.kind == RowKind.LEAD && row.group == anchor.group + 2) {
                        lookahead = row;
                        break;
                    }
                }
                if (lookahead == null || anchor.groupEndMs <= lookahead.line.startMs) return first;
                return rows.get(last).group - anchor.group <= 1 ? first : last;
            }
            if (latest >= 0) return latest;
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).kind != RowKind.BACKGROUND) return i;
            }
            return -1;
        }

        public MotionResult update(
                double positionMs,
                double deltaSeconds,
                double nowMs,
                double scrollTop,
                double viewportHeight,
                double maxScroll,
                double completionTop,
                double density) {
            MotionResult result = new MotionResult();
            boolean plain = "Static".equals(mode) || "Instrumental".equals(mode);
            boolean exclusive = "Syllable".equals(mode);
            double dt = clamp(Double.isFinite(deltaSeconds) ? deltaSeconds : 0.0, 0.0, 0.1);
            boolean snap = lastPositionMs == null || Math.abs(positionMs - lastPositionMs) > 1500.0;
            lastPositionMs = positionMs;
            if (snap) {
                forceFollowing = true;
                if (manualUntilMs > 0.0 && nowMs >= manualUntilMs) {
                    resumeFollowing();
                }
            }

            int selectedLead = exclusive ? chooseSyllableLead(positionMs) : -1;
            int selectedGroup = selectedLead >= 0 ? rows.get(selectedLead).group : -1;
            int scrollLead = exclusive ? chooseSyllableLead(positionMs + config.scrollLeadMs) : -1;
            int focus = plain
                    ? -1
                    : scrollLead >= 0
                            ? scrollLead
                            : selectedLead >= 0
                                    ? selectedLead
                                    : chooseFocus(positionMs + config.scrollLeadMs);
            boolean completed = !plain && !rows.isEmpty() && positionMs >= endMs;
            boolean manual = manualUntilMs > 0.0;
            RowState focusRow = focus >= 0 && focus < rows.size() ? rows.get(focus) : null;
            boolean intersects = focusRow != null
                    && focusRow.top + focusRow.height > scrollTop + 5.0
                    && focusRow.top < scrollTop + viewportHeight - 5.0;
            if (manual && nowMs >= manualUntilMs && intersects) {
                resumeFollowing();
            }
            boolean reading = manualUntilMs > 0.0;
            double dimOpacity = config.dim == 0 ? 0.30 : config.dim == 2 ? 0.78 : 0.51;
            // After a jump everything is in its new place at once, which is shown with one frame.
            boolean anyMoving = snap;

            for (int i = 0; i < rows.size(); i++) {
                RowState row = rows.get(i);
                boolean timedActive = !plain && positionMs >= row.line.startMs && positionMs < row.line.endMs;
                boolean ownsVocals = !exclusive || row.kind == RowKind.GAP || row.group == selectedGroup;
                boolean active = timedActive && ownsVocals;
                boolean sung = !plain && positionMs >= row.line.endMs;
                int distance = focus >= 0 ? Math.abs(i - focus) : 0;
                double blurCss = (plain || reading || active || i == focus || config.reducedMotion || !config.blur)
                        ? 0.0
                        : Math.min(MAX_BLUR, distance * 1.25);
                double opacity = plain
                        ? 0.9
                        : active
                                ? (row.kind == RowKind.BACKGROUND ? 0.86 : 1.0)
                                : reading
                                        ? 0.82
                                        : row.kind == RowKind.BACKGROUND
                                                ? 0.36
                                                : sung
                                                        ? Math.min(dimOpacity, 0.497)
                                                        : dimOpacity;
                float blurPx = (float) (config.reducedMotion ? 0.0 : row.blur.follow(blurCss * density, nowMs));
                float shownOpacity = (float) (config.reducedMotion ? opacity : row.fade.follow(opacity, nowMs));
                if (row.active != active || row.blurPx != blurPx || row.opacity != shownOpacity) {
                    anyMoving = true;
                }
                row.active = active;
                row.sung = sung;
                row.unsung = !plain && !active && !sung;
                row.blurPx = blurPx;
                row.opacity = shownOpacity;

                if (row.kind == RowKind.GAP) {
                    boolean hidden = !active || positionMs >= row.line.endMs - PAUSE_DOTS_HIDE_BEFORE_VOCALS_MS;
                    if (row.gapHidden != hidden) {
                        row.gapHidden = hidden;
                        result.layoutDirty = true;
                    }
                }

                boolean nearViewport = row.top + Math.max(row.height, 100.0) >= scrollTop - viewportHeight
                        && row.top <= scrollTop + viewportHeight * 2.0;
                boolean nearFocus = focusRow != null
                        && row.top + Math.max(row.height, 100.0) >= focusRow.top - viewportHeight
                        && row.top <= focusRow.top + viewportHeight * 2.0;
                boolean resourceIdle = !nearViewport && !nearFocus && !active && i != focus;
                boolean rowSnap = snap || (row.resourceIdle && !resourceIdle);
                row.resourceIdle = resourceIdle;
                if (resourceIdle) continue;

                double fraction = progress(positionMs, row.line.startMs, row.line.endMs);
                double glow = active && row.animatedWords.isEmpty() ? clamp(LINE_GLOW.at(fraction), 0.0, 1.0) : 0.0;
                row.scale.setGoal(
                        config.reducedMotion ? 1.0 : (active && row.kind != RowKind.GAP ? 1.0 + glow * 0.018 : 1.0),
                        rowSnap);
                row.y.setGoal(
                        config.reducedMotion ? 0.0 : (active && row.animatedWords.isEmpty() ? -glow * 0.025 : 0.0),
                        rowSnap);
                row.glow.setGoal(config.reducedMotion ? 0.0 : glow, rowSnap);

                float prevFill = row.actualFill;
                row.actualY = precise(step(row.y, dt));
                row.actualScale = precise(step(row.scale, dt));
                row.actualGlow = precise(clamp(step(row.glow, dt), 0.0, 1.0));
                row.actualFill = precise(plain ? 1.0 : fraction);
                if (row.animatedWords.isEmpty()
                        && (!row.scale.canSleep()
                                || !row.y.canSleep()
                                || !row.glow.canSleep()
                                || (!rowSnap && prevFill != row.actualFill))) {
                    anyMoving = true;
                }

                for (GlyphState word : row.animatedWords) {
                    if (paintWord(word, positionMs, dt, rowSnap, ownsVocals || sung)) {
                        anyMoving = true;
                    }
                }
                lightSeparators(row);
                if (panRow(row, positionMs, dt, rowSnap, active, reading)) {
                    anyMoving = true;
                }
            }

            boolean hasCompletionTarget = completed && !inline && completionTop >= 0.0;
            double focusTop = hasCompletionTarget ? completionTop : (focusRow != null ? focusRow.top : -1.0);
            int targetKey = hasCompletionTarget ? rows.size() : focus;
            boolean jumped = false;
            if (!plain && !reading && focusTop >= 0.0 && (targetKey != lastFocus || forceFollowing)) {
                double anchor = inline ? 14.0 * density : viewportHeight * 0.4;
                double target = clamp(focusTop - anchor, 0.0, Math.max(0.0, maxScroll));
                scrollTarget = target;
                if (snap || config.reducedMotion || !config.smoothScroll) {
                    scrollSpring.setGoal(target, true);
                    scrollPosition = target;
                    jumped = true;
                } else {
                    scrollSpring.setGoal(scrollTop, true);
                    scrollPosition = scrollTop;
                    scrollSpring.setGoal(target, false);
                }
                lastFocus = targetKey;
                forceFollowing = false;
            }
            if (!reading && !plain && config.smoothScroll && !config.reducedMotion && !scrollSpring.canSleep()) {
                scrollPosition = clamp(step(scrollSpring, dt), 0.0, Math.max(0.0, maxScroll));
                anyMoving = true;
            } else if (!reading && !plain && (!config.smoothScroll || config.reducedMotion)) {
                scrollPosition = clamp(scrollTarget, 0.0, Math.max(0.0, maxScroll));
            } else if (!jumped) {
                scrollPosition = scrollTop;
            }

            result.focusIndex = focus;
            result.completed = completed;
            result.inGap = focusRow != null && focusRow.kind == RowKind.GAP;
            result.following = !reading;
            result.reading = reading;
            result.animating = anyMoving;
            result.scrollPosition = (float) scrollPosition;
            return result;
        }

        /**
         * Text between the timed words, such as a comma, is lit once the word before it is sung;
         * at the beginning of a line it is lit with the first word.
         */
        private void lightSeparators(RowState row) {
            GlyphState before = null;
            for (GlyphState token : row.tokens) {
                if (!token.isSeparator) {
                    before = token;
                } else if (before != null) {
                    token.actualFill = before.actualFill >= 0.999f ? 1f : 0f;
                } else {
                    token.actualFill = row.animatedWords.get(0).actualFill > 0f ? 1f : 0f;
                }
            }
        }

        private boolean paintWord(
                GlyphState word, double positionMs, double dt, boolean snap, boolean enabled) {
            if (!enabled) {
                boolean m = paintGlyph(word, positionMs, dt, true, 1.0, 0.0, 0.0,
                        positionMs >= word.endMs ? 1.0 : 0.0, false);
                for (GlyphState letter : word.letters) {
                    if (paintGlyph(letter, positionMs, dt, true, 1.0, 0.0, 0.0,
                            positionMs >= letter.endMs ? 1.0 : 0.0, false)) {
                        m = true;
                    }
                }
                return m;
            }
            double fraction = progress(positionMs, word.startMs, word.endMs);
            boolean active = positionMs >= word.startMs && positionMs < word.endMs;
            boolean sung = positionMs >= word.endMs;
            if (word.isDot) {
                pauseDot.update(fraction);
                boolean m = paintGlyph(
                        word, positionMs, dt, snap,
                        pauseDot.scale, pauseDot.y, pauseDot.glow, 1.0, true);
                word.dotOpacity = pauseDot.opacity;
                return m;
            }
            boolean moving = paintGlyph(
                    word, positionMs, dt, snap,
                    active ? WORD_SCALE.at(fraction) : sung ? 1.0 : 0.95,
                    active ? WORD_Y.at(fraction) : sung ? 0.0 : 0.01,
                    active ? WORD_GLOW.at(fraction) : 0.0,
                    fraction,
                    true);
            if (!word.letters.isEmpty()) {
                int activeIndex = -1;
                for (int i = 0; i < word.letters.size(); i++) {
                    GlyphState l = word.letters.get(i);
                    if (positionMs >= l.startMs && positionMs < l.endMs) {
                        activeIndex = i;
                        break;
                    }
                }
                double activeProgress = activeIndex < 0
                        ? 1.0
                        : progress(positionMs, word.letters.get(activeIndex).startMs, word.letters.get(activeIndex).endMs);
                for (int i = 0; i < word.letters.size(); i++) {
                    GlyphState letter = word.letters.get(i);
                    double lp = progress(positionMs, letter.startMs, letter.endMs);
                    boolean lSung = positionMs >= letter.endMs;
                    int distance = Math.abs(i - activeIndex);
                    double falloff = 1.0 / (1.0 + Math.pow(distance, 2.8));
                    double glowFalloff = 1.0 / (1.0 + distance * 0.9);
                    double scale = lSung ? 1.0 : 0.95;
                    double y = lSung ? 0.0 : 0.01;
                    double glow = (lSung && active) ? WORD_GLOW.at(0.2) : 0.0;
                    if (active && activeIndex >= 0 && positionMs >= letter.startMs) {
                        scale = 0.95 + (LETTER_SCALE.at(activeProgress) - 0.95) * falloff;
                        y = 0.01 + (LETTER_Y.at(activeProgress) - 0.01) * falloff;
                        glow = WORD_GLOW.at(activeProgress) * glowFalloff;
                    }
                    double fill = (1.0 - Math.cos(Math.PI * lp)) / 2.0;
                    if (paintGlyph(letter, positionMs, dt, snap, scale, y * 2.0, glow, fill, true)) {
                        moving = true;
                    }
                }
            }
            return moving;
        }

        private boolean paintGlyph(
                GlyphState glyph,
                double positionMs,
                double dt,
                boolean snap,
                double scale,
                double y,
                double glow,
                double fill,
                boolean enabled) {
            boolean reduced = config.reducedMotion;
            glyph.scale.setGoal(reduced ? 1.0 : scale, snap);
            glyph.y.setGoal(reduced ? 0.0 : y, snap);
            glyph.glow.setGoal(reduced ? 0.0 : glow, snap);
            float prevFill = glyph.actualFill;
            glyph.actualScale = precise(step(glyph.scale, dt));
            glyph.actualY = precise(step(glyph.y, dt));
            glyph.actualGlow = precise(clamp(step(glyph.glow, dt), 0.0, 1.2));
            glyph.actualFill = precise(clamp(fill, 0.0, 1.0));
            glyph.active = enabled && positionMs >= glyph.startMs && positionMs < glyph.endMs;
            glyph.moving = !glyph.scale.canSleep()
                    || !glyph.y.canSleep()
                    || !glyph.glow.canSleep()
                    || (!snap && prevFill != glyph.actualFill);
            return glyph.moving;
        }

        private boolean panRow(
                RowState row, double positionMs, double dt, boolean snap, boolean enabled, boolean reading) {
            if (!config.horizontal || row.kind == RowKind.GAP || row.panLimit <= 0f) {
                row.panPosition = 0f;
                return false;
            }
            double target = row.pan.goal();
            if (positionMs < row.line.startMs) {
                target = row.rightToLeft ? row.panLimit : 0.0;
            } else if (enabled && !reading && !row.animatedWords.isEmpty()) {
                GlyphState word = null;
                for (GlyphState c : row.animatedWords) {
                    if (positionMs >= c.startMs && positionMs < c.endMs) {
                        word = c;
                        break;
                    }
                }
                if (word == null) {
                    word = row.animatedWords.get(0);
                    for (GlyphState c : row.animatedWords) {
                        if (c.startMs <= positionMs) word = c;
                    }
                }
                GlyphState glyph = word;
                if (!word.letters.isEmpty()) {
                    glyph = word.letters.get(0);
                    for (GlyphState l : word.letters) {
                        if (l.startMs <= positionMs) glyph = l;
                    }
                }
                double width = glyph.layoutWidth;
                double left = glyph.trackLeft;
                double fraction = progress(positionMs, glyph.startMs, glyph.endMs);
                double center = left + (width > row.windowWidth * 0.72
                        ? (row.rightToLeft ? 1.0 - fraction : fraction) * width
                        : width / 2.0);
                target = clamp(center - row.windowWidth * 0.45, 0.0, row.panLimit);
            } else if (snap) {
                target = row.rightToLeft ? row.panLimit : 0.0;
            }
            row.pan.setGoal(clamp(target, 0.0, row.panLimit), snap || config.reducedMotion);
            row.panPosition = (float) clamp(step(row.pan, dt), 0.0, row.panLimit);
            return !row.pan.canSleep();
        }
    }
}
