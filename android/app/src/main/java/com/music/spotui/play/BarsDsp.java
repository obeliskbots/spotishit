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

package com.music.spotui.play;

final class BarsDsp {
    static final int BANDS = 5;
    private static final int FILTERS = 7;
    private static final int KICK = 6;
    private static final int AA = 5;
    private static final double MEAN_TAU = 1.5;
    private static final double SPREAD_TAU = 2.0;
    private static final double RELEASE_TAU = 0.07;
    private static final double KICK_RELEASE_TAU = 0.03;
    private static final double BEAT_STAT_TAU = 1.5;
    private static final double BEAT_DECAY_TAU = 0.12;

    private final double[] b0 = new double[FILTERS];
    private final double[] b1 = new double[FILTERS];
    private final double[] b2 = new double[FILTERS];
    private final double[] a1 = new double[FILTERS];
    private final double[] a2 = new double[FILTERS];
    private final double[] z1 = new double[FILTERS];
    private final double[] z2 = new double[FILTERS];
    private final double[] acc = new double[BANDS];
    private final double[] power = new double[BANDS];
    private final double[] envelope = new double[BANDS];
    private final double[] mean = new double[BANDS];
    private final double[] spread = new double[BANDS];
    private final double[] previous = new double[BANDS];
    private final double[] kickHistory = new double[3];
    private final float[] level = new float[BANDS];

    private int decimation = 1;
    private int phase;
    private int hop = 1;
    private int decimated;
    private int fullCount;
    private double kickAcc;
    private double kickEnvelope;
    private double dt = 0.01;
    private double aMean;
    private double aSpread;
    private double release;
    private double kickRelease;
    private double aBeatStat;
    private double beatDecay;
    private boolean primed;
    private double reference;
    private double fluxMean;
    private double fluxDev = 1;
    private double sinceBeat = 1;
    private float beat;

    void configure(int rate) {
        int inputRate = Math.max(4000, rate);
        decimation = Math.max(1, (int) Math.round(inputRate / 11025.0));
        double fs = inputRate / (double) decimation;
        hop = Math.max(1, (int) Math.round(fs / 100.0));
        dt = hop / fs;
        aMean = 1 - Math.exp(-dt / MEAN_TAU);
        aSpread = 1 - Math.exp(-dt / SPREAD_TAU);
        release = Math.exp(-dt / RELEASE_TAU);
        kickRelease = Math.exp(-dt / KICK_RELEASE_TAU);
        aBeatStat = 1 - Math.exp(-dt / BEAT_STAT_TAU);
        beatDecay = Math.exp(-dt / BEAT_DECAY_TAU);
        lowPass(0, Math.min(120, fs * 0.2), 0.707, fs);
        bandPass(1, 250, 1.0, fs);
        bandPass(2, 800, 1.0, fs);
        bandPass(3, Math.min(2300, fs * 0.3), 1.0, fs);
        highPass(4, Math.min(4500, inputRate * 0.38), 0.707, inputRate);
        lowPass(AA, fs * 0.42, 0.707, inputRate);
        lowPass(KICK, Math.min(90, fs * 0.15), 0.707, fs);
        restart();
    }

    long hopNanos() {
        return (long) (dt * 1e9);
    }

    void restart() {
        for (int i = 0; i < FILTERS; i++) {
            z1[i] = 0;
            z2[i] = 0;
        }
        for (int b = 0; b < BANDS; b++) {
            acc[b] = 0;
        }
        kickAcc = 0;
        phase = 0;
        decimated = 0;
        fullCount = 0;
    }

    boolean push(float sample) {
        double x = sample;
        double t = filter(4, x);
        acc[4] += t * t;
        fullCount++;
        double y = decimation > 1 ? filter(AA, x) : x;
        if (++phase < decimation) {
            return false;
        }
        phase = 0;
        for (int b = 0; b < 4; b++) {
            double v = filter(b, y);
            acc[b] += v * v;
        }
        double k = filter(KICK, y);
        kickAcc += k * k;
        if (++decimated < hop) {
            return false;
        }
        frame();
        return true;
    }

    float level(int band) {
        return level[band];
    }

    float beat() {
        return beat;
    }

    private void frame() {
        double total = 0;
        for (int b = 0; b < 4; b++) {
            power[b] = acc[b] / decimated;
        }
        power[4] = acc[4] / Math.max(1, fullCount);
        double kickPower = kickAcc / decimated;
        for (int b = 0; b < BANDS; b++) {
            acc[b] = 0;
            total += power[b];
        }
        kickAcc = 0;
        decimated = 0;
        fullCount = 0;
        double loud = db(total);
        if (!primed) {
            primed = true;
            reference = loud;
            kickEnvelope = kickPower;
            for (int b = 0; b < BANDS; b++) {
                envelope[b] = power[b];
                double e = db(power[b]);
                mean[b] = e;
                previous[b] = e;
                spread[b] = 3;
            }
            double k = db(kickPower);
            for (int i = 0; i < kickHistory.length; i++) {
                kickHistory[i] = k;
            }
        }
        if (loud > reference) {
            reference += (loud - reference) * 0.5;
        } else {
            reference -= 1.5 * dt;
        }
        double gate = smooth((loud - (reference - 30)) / 24);
        boolean silent = loud < -72;
        double amp = 0.3 + 0.7 * gate;

        kickEnvelope = kickPower > kickEnvelope ? kickPower : kickEnvelope * kickRelease + kickPower * (1 - kickRelease);
        double kick = db(kickEnvelope);
        double flux = Math.max(0, kick - Math.max(kickHistory[1], kickHistory[2]));
        kickHistory[2] = kickHistory[1];
        kickHistory[1] = kickHistory[0];
        kickHistory[0] = kick;
        double threshold = Math.max(4.5, fluxMean + 2.2 * fluxDev);
        sinceBeat += dt;
        if (!silent && flux > threshold && sinceBeat > 0.25 && kick > loud - 7 && loud > reference - 18) {
            sinceBeat = 0;
            beat = (float) Math.min(1, 0.65 + (flux - threshold) / 15);
        } else {
            beat *= (float) beatDecay;
        }
        fluxDev += (Math.abs(flux - fluxMean) - fluxDev) * aBeatStat;
        fluxMean += (flux - fluxMean) * aBeatStat;

        for (int b = 0; b < BANDS; b++) {
            envelope[b] = power[b] > envelope[b] ? envelope[b] + (power[b] - envelope[b]) * 0.7 : envelope[b] * release + power[b] * (1 - release);
            double e = db(envelope[b]);
            double dev = e - mean[b];
            mean[b] += dev * aMean;
            spread[b] += (Math.abs(dev) - spread[b]) * aSpread;
            double width = Math.max(spread[b], 2.0);
            double rise = Math.max(0, e - previous[b]) / (1.5 * width);
            previous[b] = e;
            double presence = clamp((e - loud + 45) / 15);
            double target = clamp(0.36 + 0.24 * dev / width + 0.16 * Math.min(1, rise)) * presence * amp;
            if (b == 0) {
                target = Math.max(target, beat * 0.85 * amp);
            }
            if (silent) {
                target = 0;
            }
            level[b] += (float) ((target - level[b]) * 0.6);
        }
    }

    private double filter(int i, double x) {
        double y = b0[i] * x + z1[i];
        z1[i] = b1[i] * x - a1[i] * y + z2[i];
        z2[i] = b2[i] * x - a2[i] * y;
        return y;
    }

    private void lowPass(int i, double f, double q, double fs) {
        double w = 2 * Math.PI * f / fs;
        double c = Math.cos(w);
        double alpha = Math.sin(w) / (2 * q);
        set(i, (1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha);
    }

    private void highPass(int i, double f, double q, double fs) {
        double w = 2 * Math.PI * f / fs;
        double c = Math.cos(w);
        double alpha = Math.sin(w) / (2 * q);
        set(i, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha);
    }

    private void bandPass(int i, double f, double q, double fs) {
        double w = 2 * Math.PI * f / fs;
        double c = Math.cos(w);
        double alpha = Math.sin(w) / (2 * q);
        set(i, alpha, 0, -alpha, 1 + alpha, -2 * c, 1 - alpha);
    }

    private void set(int i, double n0, double n1, double n2, double d0, double d1, double d2) {
        b0[i] = n0 / d0;
        b1[i] = n1 / d0;
        b2[i] = n2 / d0;
        a1[i] = d1 / d0;
        a2[i] = d2 / d0;
    }

    private static double db(double value) {
        return 10 * Math.log10(value + 1e-12);
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    private static double smooth(double v) {
        double x = clamp(v);
        return x * x * (3 - 2 * x);
    }
}
