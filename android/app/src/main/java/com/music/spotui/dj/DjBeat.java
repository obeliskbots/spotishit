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

import java.util.Arrays;

final class DjBeat {
    static final int N = 1024;
    static final int H = 256;
    static final int HIST = 1024;
    static final int KICK = 1;
    static final int SNARE = 2;
    static final int HAT = 3;
    static final int BEAT = 4;
    static final int DOWNBEAT = 5;
    static final int DROP = 6;
    static final int EVENTS = 512;
    static final int FEATS = 512;
    static final int F_ENERGY = 0;
    static final int F_BASS = 1;
    static final int F_BRIGHT = 2;
    static final int F_BUILD = 3;
    static final int F_COUNT = 4;

    private static final int LOOK = 2;
    private static final int THRESH_WINDOW = 24;

    final int inRate;
    final int decim;
    final int rate;
    final float fps;

    private final DjFft fft = new DjFft(N);
    private final float[] window = new float[N];
    private final float[] ring = new float[N];
    private final float[] re = new float[N];
    private final float[] im = new float[N];
    private final float[] prev = new float[N / 2];
    private final float[] logMag = new float[N / 2];
    private int write;
    private long decimated;
    private float acc;
    private int accCount;
    private int sinceHop;
    private long frames;

    private final int kickLo;
    private final int kickHi;
    private final int bodyLo;
    private final int bodyHi;
    private final int crackLo;
    private final int crackHi;
    private final int hatLo;
    private final int hatHi;
    private final int topBin;

    final float[] odfAll = new float[HIST];
    final float[] odfKick = new float[HIST];
    final float[] odfSnare = new float[HIST];
    final float[] odfHat = new float[HIST];
    private final float[] odfBody = new float[HIST];
    private final float[] odfCrack = new float[HIST];
    private final float[] lowEnergy = new float[HIST];
    private float maxLow = 1e-6f;
    private final float[] comb = new float[HIST];
    private final float[] scratch = new float[THRESH_WINDOW];

    private float maxAll = 1e-3f;
    private float maxKick = 1e-3f;
    private float maxSnare = 1e-3f;
    private float maxHat = 1e-3f;
    private long lastKickFrame = -1000;
    private long lastSnareFrame = -1000;
    private long lastHatFrame = -1000;
    private float lastKickPower;
    private float lastSnarePower;

    final long[] evTime = new long[EVENTS];
    final int[] evType = new int[EVENTS];
    final float[] evPower = new float[EVENTS];
    long evCount;

    final long[] featTime = new long[FEATS];
    final float[][] feat = new float[FEATS][F_COUNT];
    long featCount;

    float bpm;
    float confidence;
    private float pendingBpm;
    private int pendingVotes;
    private double beatNext = -1;
    private float period;
    private int phaseMiss;
    long beats;
    private final float[] slotKick = new float[4];
    private long lastTempoFrame;
    private long lastPhaseFrame;

    private float eShort = -60f;
    private float eLong = -60f;
    private float eFloor = -50f;
    private float eCeil = -20f;
    private float bassShort = -60f;
    private float bassFloor = -55f;
    private float bassCeil = -25f;
    private float bright;
    private float build;
    private float buildPeak;
    private final float[] eHistory = new float[16];
    private int eHistoryCount;
    private final long[] kickFrames = new long[64];
    private int kickHead;
    private int onsetDensity;
    private final long[] onsetFrames = new long[96];
    private int onsetHead;
    private long lastDropFrame = -100000;
    private long lastLoudKickFrame = -100000;
    private long kickSilenceStart = -1;
    private boolean silent = true;

    DjBeat(int inRate) {
        this.inRate = inRate;
        this.decim = inRate >= 32000 ? 2 : 1;
        this.rate = inRate / decim;
        this.fps = (float) rate / H;
        for (int i = 0; i < N; i++) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1)));
        }
        float binHz = (float) rate / N;
        kickLo = Math.max(1, Math.round(40 / binHz));
        kickHi = Math.max(kickLo + 1, Math.round(150 / binHz));
        bodyLo = Math.round(150 / binHz);
        bodyHi = Math.round(350 / binHz);
        crackLo = Math.round(1500 / binHz);
        crackHi = Math.round(5000 / binHz);
        hatLo = Math.round(6000 / binHz);
        hatHi = Math.min(N / 2 - 1, Math.round(10500 / binHz));
        topBin = N / 2;
    }

    synchronized void reset() {
        Arrays.fill(ring, 0);
        Arrays.fill(prev, 0);
        write = 0;
        decimated = 0;
        acc = 0;
        accCount = 0;
        sinceHop = 0;
        frames = 0;
        Arrays.fill(odfAll, 0);
        Arrays.fill(odfKick, 0);
        Arrays.fill(odfSnare, 0);
        Arrays.fill(odfHat, 0);
        Arrays.fill(odfBody, 0);
        Arrays.fill(odfCrack, 0);
        Arrays.fill(lowEnergy, 0);
        lastLoudKickFrame = -100000;
        beatNext = -1;
        lastKickFrame = -1000;
        lastSnareFrame = -1000;
        lastHatFrame = -1000;
        eHistoryCount = 0;
        lastDropFrame = -100000;
        kickSilenceStart = -1;
        build = 0;
        buildPeak = 0;
        silent = true;
    }

    long frameNanos(double frame) {
        double dec = N + frame * H - H / 2.0;
        return (long) (dec * decim * 1e9 / inRate);
    }

    void push(float[] mono, int count) {
        for (int i = 0; i < count; i++) {
            acc += mono[i];
            accCount++;
            if (accCount < decim) {
                continue;
            }
            float s = acc / decim;
            acc = 0;
            accCount = 0;
            ring[write] = s;
            write = (write + 1) % N;
            decimated++;
            sinceHop++;
            if (decimated >= N && sinceHop >= H) {
                sinceHop = 0;
                analyze();
            }
        }
    }

    private static int idx(long frame) {
        return (int) (((frame % HIST) + HIST) % HIST);
    }

    private float flux(int lo, int hi) {
        float sum = 0;
        for (int b = lo; b <= hi; b++) {
            float d = logMag[b] - prev[b];
            if (d > 0) {
                sum += d;
            }
        }
        return sum / Math.max(1, hi - lo + 1);
    }

    private void analyze() {
        for (int i = 0; i < N; i++) {
            re[i] = ring[(write + i) % N] * window[i];
            im[i] = 0;
        }
        fft.transform(re, im);
        float scale = 4f / N;
        double energy = 0;
        double bassEnergy = 0;
        double centroidNum = 0;
        double centroidDen = 0;
        for (int b = 1; b < topBin; b++) {
            float mag = (float) Math.sqrt(re[b] * re[b] + im[b] * im[b]) * scale;
            logMag[b] = (float) Math.log1p(100 * mag);
            double p = mag * mag;
            energy += p;
            if (b <= kickHi) {
                bassEnergy += p;
            }
            centroidNum += b * mag;
            centroidDen += mag;
        }
        long f = frames;
        int at = idx(f);
        odfAll[at] = flux(1, topBin - 1);
        odfKick[at] = flux(kickLo, kickHi);
        float low = 0;
        for (int b = kickLo; b <= kickHi; b++) {
            float m = (float) Math.sqrt(re[b] * re[b] + im[b] * im[b]) * scale;
            low += m * m;
        }
        lowEnergy[at] = low;
        maxLow = Math.max(maxLow * 0.9997f, low);
        odfBody[at] = flux(bodyLo, bodyHi);
        odfCrack[at] = flux(crackLo, crackHi);
        odfSnare[at] = 0.4f * odfBody[at] + 0.6f * odfCrack[at];
        odfHat[at] = flux(hatLo, hatHi);
        System.arraycopy(logMag, 0, prev, 0, prev.length);
        float db = (float) (10 * Math.log10(energy + 1e-10));
        float bassDb = (float) (10 * Math.log10(bassEnergy + 1e-10));
        float centroidHz = centroidDen <= 0 ? 0 : (float) (centroidNum / centroidDen * rate / N);
        silent = db < -58f;
        maxAll = Math.max(maxAll * 0.9995f, odfAll[at]);
        maxKick = Math.max(maxKick * 0.9995f, odfKick[at]);
        maxSnare = Math.max(maxSnare * 0.9995f, odfSnare[at]);
        maxHat = Math.max(maxHat * 0.9995f, odfHat[at]);
        float kick = maxKick <= 0 ? 0 : odfKick[at] / maxKick;
        float snare = maxSnare <= 0 ? 0 : odfSnare[at] / maxSnare;
        float all = maxAll <= 0 ? 0 : odfAll[at] / maxAll;
        comb[at] = 1.0f * kick + 0.7f * snare + 0.5f * all;
        frames++;

        float dt = 1f / fps;
        eShort += (db - eShort) * (1 - (float) Math.exp(-dt / 0.35f));
        eLong += (db - eLong) * (1 - (float) Math.exp(-dt / 6f));
        bassShort += (bassDb - bassShort) * (1 - (float) Math.exp(-dt / 0.15f));
        eCeil = eShort > eCeil ? eCeil + (eShort - eCeil) * 0.2f : eCeil + (Math.max(eShort, eLong + 3) - eCeil) * dt / 8f;
        eFloor = eShort < eFloor ? eFloor + (eShort - eFloor) * 0.1f : eFloor + (Math.min(eShort, eLong - 8) - eFloor) * dt / 10f;
        bassCeil = bassShort > bassCeil ? bassCeil + (bassShort - bassCeil) * 0.3f : bassCeil + (Math.max(bassShort, bassCeil - 20) - bassCeil) * dt / 6f;
        bassFloor = bassShort < bassFloor ? bassFloor + (bassShort - bassFloor) * 0.2f : bassFloor + (bassShort - bassFloor) * dt / 12f;
        bright += (Math.min(1f, centroidHz / 3500f) - bright) * (1 - (float) Math.exp(-dt / 0.25f));
        if (f % Math.max(1, Math.round(fps / 2)) == 0) {
            System.arraycopy(eHistory, 1, eHistory, 0, eHistory.length - 1);
            eHistory[eHistory.length - 1] = eShort;
            eHistoryCount = Math.min(eHistory.length, eHistoryCount + 1);
        }

        if (frames > LOOK + THRESH_WINDOW && !silent) {
            detect(f - LOOK);
        }
        sections(f);
        if (frames - lastTempoFrame >= Math.round(fps / 2) && frames > fps * 3) {
            lastTempoFrame = frames;
            tempo();
        }
        if (bpm > 0 && frames - lastPhaseFrame >= Math.round(fps / 4)) {
            lastPhaseFrame = frames;
            phase();
        }
        emitBeats(f);
        storeFeatures(f);
    }

    private float threshold(float[] series, long c) {
        for (int i = 0; i < THRESH_WINDOW; i++) {
            scratch[i] = series[idx(c - 1 - i)];
        }
        Arrays.sort(scratch);
        float median = scratch[THRESH_WINDOW / 2];
        for (int i = 0; i < THRESH_WINDOW; i++) {
            scratch[i] = Math.abs(scratch[i] - median);
        }
        Arrays.sort(scratch);
        float mad = scratch[THRESH_WINDOW / 2];
        return median + 2.2f * mad + 1e-4f;
    }

    private boolean peak(float[] series, long c, float max, float floorRatio) {
        return peak(series, c, max, floorRatio, 0f);
    }

    private boolean peak(float[] series, long c, float max, float floorRatio, float absolute) {
        float v = series[idx(c)];
        if (v < absolute) {
            return false;
        }
        for (int k = 1; k <= LOOK; k++) {
            if (series[idx(c - k)] > v || series[idx(c + k)] > v) {
                return false;
            }
        }
        return v > threshold(series, c) && v > max * floorRatio;
    }

    private void detect(long c) {
        float kickV = odfKick[idx(c)];
        float snareV = odfSnare[idx(c)];
        float hatV = odfHat[idx(c)];
        float energyPeak = Math.max(lowEnergy[idx(c)], Math.max(lowEnergy[idx(c + 1)], lowEnergy[idx(c + 2)]));
        float power = Math.min(1f, (float) Math.sqrt(energyPeak / maxLow));
        boolean kick = power > 0.3f && c - lastKickFrame >= Math.round(fps * 0.11f) && peak(odfKick, c, maxKick, 0.22f, 0.22f);
        if (kick) {
            if (power > 0.55f) {
                boolean tension = c - lastLoudKickFrame > fps * 2f;
                if (tension && eShort >= eLong - 4f && c - lastDropFrame > fps * 8f) {
                    lastDropFrame = c;
                    buildPeak = 0;
                    event(DROP, frameNanos(c), clamp(0.55f + 0.45f * power));
                }
                lastLoudKickFrame = c;
            }
            lastKickFrame = c;
            lastKickPower = power;
            kickFrames[kickHead] = c;
            kickHead = (kickHead + 1) % kickFrames.length;
            event(KICK, frameNanos(c), power);
            onset(c);
        }
        float kickRel = kickV / maxKick;
        float body = odfBody[idx(c)];
        float crack = odfCrack[idx(c)];
        boolean airy = hatV > crack * 1.15f && body < hatV * 0.6f;
        boolean snareShape = !airy && (body > 0.06f || crack > hatV * 0.9f);
        float snareRel = snareV / maxSnare;
        boolean snare = snareShape && c - lastSnareFrame >= Math.round(fps * 0.11f) && peak(odfSnare, c, maxSnare, 0.25f, 0.08f)
                && (!kick || snareRel > kickRel * 0.9f);
        if (snare) {
            lastSnareFrame = c;
            lastSnarePower = Math.min(1f, snareRel);
            event(SNARE, frameNanos(c), Math.min(1f, snareRel));
            onset(c);
        }
        float hatRel = hatV / maxHat;
        boolean hat = !kick && !snare && airy && c - lastHatFrame >= Math.round(fps * 0.06f) && peak(odfHat, c, maxHat, 0.15f, 0.03f);
        if (hat) {
            lastHatFrame = c;
            event(HAT, frameNanos(c), Math.min(1f, hatRel));
            onset(c);
        }
    }

    private void onset(long c) {
        onsetFrames[onsetHead] = c;
        onsetHead = (onsetHead + 1) % onsetFrames.length;
    }

    private int countSince(long[] ring, long since) {
        int n = 0;
        for (long v : ring) {
            if (v > 0 && v >= since) {
                n++;
            }
        }
        return n;
    }

    private void sections(long f) {
        long twoSec = f - Math.round(fps * 2);
        int kicksRecent = countSince(kickFrames, twoSec);
        onsetDensity = countSince(onsetFrames, twoSec);
        if (kicksRecent == 0 && !silent) {
            if (kickSilenceStart < 0) {
                kickSilenceStart = f;
            }
        } else if (kicksRecent > 2) {
            kickSilenceStart = -1;
        }
        float slope = 0;
        if (eHistoryCount >= 8) {
            int n = 8;
            float sx = 0;
            float sy = 0;
            float sxx = 0;
            float sxy = 0;
            for (int i = 0; i < n; i++) {
                float x = i * 0.5f;
                float y = eHistory[eHistory.length - n + i];
                sx += x;
                sy += y;
                sxx += x * x;
                sxy += x * y;
            }
            slope = (n * sxy - sx * sy) / Math.max(1e-6f, n * sxx - sx * sx);
        }
        float rising = clamp(slope / 2.5f);
        float busy = clamp(onsetDensity / 14f);
        float target = kicksRecent <= 2 ? rising * (0.5f + 0.5f * busy) : rising * 0.4f * busy;
        build += (target - build) * 0.06f;
        buildPeak = Math.max(buildPeak * 0.9995f, build);
    }

    private void tempo() {
        int w = (int) Math.min(frames - 1, Math.min(HIST - 8, Math.round(fps * 7)));
        if (w < fps * 3) {
            return;
        }
        long end = frames - 1 - LOOK;
        float mean = 0;
        for (int i = 0; i < w; i++) {
            mean += comb[idx(end - i)];
        }
        mean /= w;
        int lmin = Math.max(2, Math.round(fps * 60 / 200f));
        int lmax = Math.min(w / 2, Math.round(fps * 60 / 60f));
        float[] r = new float[lmax * 2 + 2];
        for (int l = lmin; l <= Math.min(lmax * 2, w - 1); l++) {
            float sum = 0;
            for (int i = 0; i + l < w; i++) {
                sum += (comb[idx(end - i)] - mean) * (comb[idx(end - i - l)] - mean);
            }
            r[l] = sum / (w - l);
        }
        float best = -1e9f;
        int bestLag = -1;
        float positive = 0;
        int positiveN = 0;
        float[] score = new float[lmax + 2];
        for (int l = lmin; l <= lmax; l++) {
            float s = r[l] + (2 * l < r.length ? 0.5f * r[2 * l] : 0);
            float b = fps * 60f / l;
            float prior = (float) Math.exp(-0.5 * Math.pow(Math.log(b / 125f) / Math.log(2) / 0.75, 2));
            score[l] = s * (0.35f + 0.65f * prior);
            if (score[l] > 0) {
                positive += score[l];
                positiveN++;
            }
            if (score[l] > best) {
                best = score[l];
                bestLag = l;
            }
        }
        if (bestLag < 0 || best <= 0) {
            confidence *= 0.8f;
            return;
        }
        double lag = bestLag;
        if (bestLag > lmin && bestLag < lmax) {
            float a = score[bestLag - 1];
            float b = score[bestLag];
            float c = score[bestLag + 1];
            float denom = a - 2 * b + c;
            if (Math.abs(denom) > 1e-9) {
                lag = bestLag + 0.5 * (a - c) / denom;
            }
        }
        float candidate = (float) (fps * 60.0 / lag);
        float conf = clamp((best / (positive / Math.max(1, positiveN) + 1e-9f) - 1f) / 3f);
        if (bpm <= 0) {
            bpm = candidate;
            confidence = conf;
            period = fps * 60f / bpm;
            return;
        }
        float ratio = candidate / bpm;
        if (Math.abs(ratio - 1) < 0.04f) {
            bpm = 0.85f * bpm + 0.15f * candidate;
            confidence = 0.7f * confidence + 0.3f * conf;
            pendingVotes = 0;
        } else {
            boolean octave = Math.abs(ratio - 2) < 0.08f || Math.abs(ratio - 0.5f) < 0.04f;
            if (pendingBpm > 0 && Math.abs(candidate / pendingBpm - 1) < 0.04f) {
                pendingVotes++;
            } else {
                pendingBpm = candidate;
                pendingVotes = 1;
            }
            int needed = octave ? 6 : 3;
            if (pendingVotes >= needed || conf > confidence + 0.35f) {
                bpm = candidate;
                confidence = conf;
                pendingVotes = 0;
                beatNext = -1;
            } else {
                confidence *= 0.97f;
            }
        }
        period = fps * 60f / bpm;
    }

    private float combAt(double frame) {
        long a = (long) Math.floor(frame);
        float t = (float) (frame - a);
        return comb[idx(a)] * (1 - t) + comb[idx(a + 1)] * t;
    }

    private void phase() {
        if (period <= 2) {
            return;
        }
        long now = frames - 1 - LOOK;
        int k = (int) Math.min(16, Math.floor(Math.min(frames - LOOK - 2, HIST - 8) / period) - 1);
        if (k < 3) {
            return;
        }
        double bestOffset = 0;
        float best = -1;
        for (double o = 0; o < period; o += 0.25) {
            float s = 0;
            float weight = 1;
            for (int j = 0; j < k; j++) {
                s += weight * combAt(now - o - j * period);
                weight *= 0.88f;
            }
            if (s > best) {
                best = s;
                bestOffset = o;
            }
        }
        double last = now - bestOffset;
        double next = last + period * Math.ceil((frames - 1 - last) / period + 1e-9);
        if (beatNext < 0) {
            beatNext = next;
            phaseMiss = 0;
            return;
        }
        double diff = next - beatNext;
        diff -= period * Math.round(diff / period);
        if (Math.abs(diff) > period * 0.3) {
            phaseMiss++;
            if (phaseMiss >= 3) {
                beatNext = next;
                phaseMiss = 0;
            }
        } else {
            phaseMiss = 0;
            beatNext += 0.3 * diff;
        }
    }

    private void emitBeats(long f) {
        if (beatNext < 0 || period <= 2) {
            return;
        }
        while (beatNext <= f - LOOK - 2) {
            int slot = (int) (beats % 4);
            float kickNear = Math.abs(lastKickFrame - beatNext) <= 3 ? lastKickPower : 0;
            float snareNear = Math.abs(lastSnareFrame - beatNext) <= 3 ? lastSnarePower : 0;
            if (slot == 0) {
                for (int i = 0; i < 4; i++) {
                    slotKick[i] *= 0.9f;
                }
            }
            slotKick[slot] += Math.max(0f, kickNear - 0.8f * snareNear);
            int down = 0;
            for (int i = 1; i < 4; i++) {
                if (slotKick[i] > slotKick[down]) {
                    down = i;
                }
            }
            float second = 0;
            for (int i = 0; i < 4; i++) {
                if (i != down) {
                    second = Math.max(second, slotKick[i]);
                }
            }
            boolean downbeat = slot == down && slotKick[down] > 1.5f && slotKick[down] > second * 1.06f;
            if (!silent) {
                event(downbeat ? DOWNBEAT : BEAT, frameNanos(beatNext), confidence);
            }
            beats++;
            beatNext += period;
        }
    }

    private void storeFeatures(long f) {
        long slot = featCount % FEATS;
        featTime[(int) slot] = frameNanos(f);
        float[] out = feat[(int) slot];
        float span = Math.max(6f, eCeil - eFloor);
        out[F_ENERGY] = silent ? 0 : clamp((eShort - eFloor) / span);
        float bspan = Math.max(6f, bassCeil - bassFloor);
        out[F_BASS] = silent ? 0 : clamp((bassShort - bassFloor) / bspan);
        out[F_BRIGHT] = silent ? 0 : bright;
        out[F_BUILD] = silent ? 0 : clamp(build * 1.6f);
        synchronized (this) {
            featCount++;
        }
    }

    private void event(int type, long time, float power) {
        synchronized (this) {
            int slot = (int) (evCount % EVENTS);
            evTime[slot] = time;
            evType[slot] = type;
            evPower[slot] = power;
            evCount++;
        }
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    synchronized void features(long at, float[] out) {
        if (featCount == 0) {
            Arrays.fill(out, 0);
            return;
        }
        long first = Math.max(0, featCount - FEATS);
        long lo = first;
        long hi = featCount - 1;
        if (at <= featTime[(int) (lo % FEATS)]) {
            System.arraycopy(feat[(int) (lo % FEATS)], 0, out, 0, F_COUNT);
            return;
        }
        if (at >= featTime[(int) (hi % FEATS)]) {
            System.arraycopy(feat[(int) (hi % FEATS)], 0, out, 0, F_COUNT);
            return;
        }
        while (hi - lo > 1) {
            long mid = (lo + hi) >>> 1;
            if (featTime[(int) (mid % FEATS)] <= at) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        int a = (int) (lo % FEATS);
        int b = (int) (hi % FEATS);
        long span = featTime[b] - featTime[a];
        float t = span <= 0 ? 1 : (float) (at - featTime[a]) / span;
        for (int i = 0; i < F_COUNT; i++) {
            out[i] = feat[a][i] + (feat[b][i] - feat[a][i]) * t;
        }
    }

    interface Sink {
        void on(int type, long time, float power);
    }

    synchronized int events(long from, long to, Sink sink) {
        int n = 0;
        long first = Math.max(0, evCount - EVENTS);
        for (long i = first; i < evCount; i++) {
            int slot = (int) (i % EVENTS);
            long t = evTime[slot];
            if (t > from && t <= to) {
                sink.on(evType[slot], t, evPower[slot]);
                n++;
            }
        }
        return n;
    }

    synchronized long lastBeatBefore(long at) {
        long best = -1;
        long first = Math.max(0, evCount - EVENTS);
        for (long i = first; i < evCount; i++) {
            int slot = (int) (i % EVENTS);
            if ((evType[slot] == BEAT || evType[slot] == DOWNBEAT) && evTime[slot] <= at && evTime[slot] > best) {
                best = evTime[slot];
            }
        }
        return best;
    }

    long periodNanos() {
        return bpm <= 0 ? 0 : (long) (60e9 / bpm);
    }

    boolean silentNow() {
        return silent;
    }
}
