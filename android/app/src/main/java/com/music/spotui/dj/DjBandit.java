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
import java.util.List;
import java.util.Random;

final class DjBandit {
    final double[] alpha;
    final double[] beta;

    DjBandit(int arms) {
        alpha = new double[arms];
        beta = new double[arms];
        for (int i = 0; i < arms; i++) {
            alpha[i] = 2;
            beta[i] = 2;
        }
    }

    private void age() {
        for (int i = 0; i < alpha.length; i++) {
            alpha[i] = 1 + (alpha[i] - 1) * 0.985;
            beta[i] = 1 + (beta[i] - 1) * 0.985;
        }
    }

    private void credit(int arm, double value) {
        double v = Math.max(0, Math.min(1, value));
        alpha[arm] += v;
        beta[arm] += 1 - v;
    }

    synchronized void reward(int arm, double value) {
        if (arm < 0 || arm >= alpha.length || !Double.isFinite(value)) return;
        age();
        credit(arm, value);
    }

    synchronized void reward(int lane, int part, int lanes, double value) {
        if (lane < 0 || lane >= lanes || lane >= alpha.length || !Double.isFinite(value)) return;
        age();
        credit(lane, value);
        long local = lanes * (1L + part) + lane;
        if (part >= 0 && local < alpha.length) credit((int) local, value);
    }

    synchronized double sample(int lane, int part, int lanes, Random random) {
        double global = sample(lane, random);
        int arm = lanes * (part + 1) + lane;
        if (part < 0 || arm >= alpha.length) {
            return global;
        }
        double local;
        double evidence;
        synchronized (this) {
            evidence = alpha[arm] + beta[arm] - 4;
        }
        local = sample(arm, random);
        double w = Math.max(0, Math.min(0.7, evidence / 20.0));
        return (1 - w) * global + w * local;
    }

    synchronized double sample(int arm, Random random) {
        double x = gamma(alpha[arm], random);
        double y = gamma(beta[arm], random);
        return x + y <= 0 ? 0.5 : x / (x + y);
    }

    static double gamma(double shape, Random random) {
        if (shape < 1) {
            double u = random.nextDouble();
            return gamma(shape + 1, random) * Math.pow(Math.max(u, 1e-12), 1.0 / shape);
        }
        double d = shape - 1.0 / 3.0;
        double c = 1.0 / Math.sqrt(9 * d);
        while (true) {
            double x = random.nextGaussian();
            double v = 1 + c * x;
            if (v <= 0) {
                continue;
            }
            v = v * v * v;
            double u = random.nextDouble();
            if (u < 1 - 0.0331 * x * x * x * x || Math.log(Math.max(u, 1e-300)) < 0.5 * x * x + d * (1 - v + Math.log(v))) {
                return d * v;
            }
        }
    }

    synchronized String line() {
        List<String> parts = new ArrayList<String>();
        for (int i = 0; i < alpha.length; i++) {
            parts.add(Math.round(alpha[i] * 1000) / 1000.0 + ":" + Math.round(beta[i] * 1000) / 1000.0);
        }
        return String.join(",", parts);
    }

    synchronized void load(String line, int groups) {
        if (line == null) {
            return;
        }
        String[] parts = line.split(",");
        if (parts.length != alpha.length && groups > 1 && parts.length % groups == 0 && alpha.length % groups == 0) {
            int oldLanes = parts.length / groups;
            int newLanes = alpha.length / groups;
            String[] mapped = new String[alpha.length];
            for (int g = 0; g < groups; g++) {
                for (int l = 0; l < newLanes; l++) {
                    mapped[g * newLanes + l] = l < oldLanes ? parts[g * oldLanes + l] : "2:2";
                }
            }
            parts = mapped;
        }
        for (int i = 0; i < Math.min(parts.length, alpha.length); i++) {
            String[] ab = parts[i].split(":", -1);
            if (ab.length == 2) {
                try {
                    double a = Double.parseDouble(ab[0]);
                    double b = Double.parseDouble(ab[1]);
                    if (!Double.isFinite(a) || !Double.isFinite(b) || a < 1 || b < 1 ||
                            a > 1_000_000 || b > 1_000_000) continue;
                    alpha[i] = a;
                    beta[i] = b;
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }
}
