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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class DjGraph {
    private static final int MAX_EDGES = 48;
    private final Map<String, Map<String, Double>> edges = new HashMap<String, Map<String, Double>>();

    synchronized void add(String a, String b, double weight) {
        if (a == null || b == null || a.length() == 0 || b.length() == 0 || a.equals(b) || weight <= 0) {
            return;
        }
        put(a, b, weight);
        put(b, a, weight);
    }

    private void put(String from, String to, double weight) {
        Map<String, Double> row = edges.get(from);
        if (row == null) {
            row = new HashMap<String, Double>();
            edges.put(from, row);
        }
        Double prev = row.get(to);
        row.put(to, Math.min(25.0, (prev == null ? 0 : prev) + weight));
        if (row.size() > MAX_EDGES * 2) {
            prune(row);
        }
    }

    private static void prune(Map<String, Double> row) {
        List<Map.Entry<String, Double>> list = new ArrayList<Map.Entry<String, Double>>(row.entrySet());
        Collections.sort(list, (x, y) -> Double.compare(y.getValue(), x.getValue()));
        row.clear();
        for (int i = 0; i < Math.min(MAX_EDGES, list.size()); i++) {
            row.put(list.get(i).getKey(), list.get(i).getValue());
        }
    }

    synchronized DjGraph copy() {
        DjGraph out = new DjGraph();
        for (Map.Entry<String, Map<String, Double>> e : edges.entrySet()) {
            out.edges.put(e.getKey(), new HashMap<String, Double>(e.getValue()));
        }
        return out;
    }

    synchronized int size() {
        return edges.size();
    }

    synchronized double weight(String a, String b) {
        Map<String, Double> row = edges.get(a);
        Double value = row == null ? null : row.get(b);
        return value == null ? 0 : value;
    }

    synchronized double similarity(String a, String b) {
        if (a.equals(b)) {
            return 1;
        }
        Map<String, Double> ra = edges.get(a);
        Map<String, Double> rb = edges.get(b);
        if (ra == null || rb == null) {
            return 0;
        }
        double direct = ra.containsKey(b) ? Math.min(1, ra.get(b) / 4.0) : 0;
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (Map.Entry<String, Double> e : ra.entrySet()) {
            na += e.getValue() * e.getValue();
            Double other = rb.get(e.getKey());
            if (other != null) {
                dot += e.getValue() * other;
            }
        }
        for (double value : rb.values()) {
            nb += value * value;
        }
        double cos = na <= 0 || nb <= 0 ? 0 : dot / Math.sqrt(na * nb);
        return Math.max(direct, cos);
    }

    synchronized Map<String, Double> personalized(Map<String, Double> restart, int iterations, double alpha) {
        Map<String, Double> seed = new HashMap<String, Double>();
        double total = 0;
        for (Map.Entry<String, Double> e : restart.entrySet()) {
            if (e.getValue() > 0) {
                total += e.getValue();
            }
        }
        if (total <= 0) {
            return new HashMap<String, Double>();
        }
        for (Map.Entry<String, Double> e : restart.entrySet()) {
            if (e.getValue() > 0) {
                seed.put(e.getKey(), e.getValue() / total);
            }
        }
        Map<String, Double> sums = new HashMap<String, Double>();
        for (Map.Entry<String, Map<String, Double>> e : edges.entrySet()) {
            double s = 0;
            for (double w : e.getValue().values()) {
                s += w;
            }
            sums.put(e.getKey(), s);
        }
        Map<String, Double> rank = new HashMap<String, Double>(seed);
        for (int it = 0; it < iterations; it++) {
            Map<String, Double> next = new HashMap<String, Double>();
            for (Map.Entry<String, Double> e : seed.entrySet()) {
                next.put(e.getKey(), alpha * e.getValue());
            }
            double dangling = 0;
            for (Map.Entry<String, Double> e : rank.entrySet()) {
                Map<String, Double> row = edges.get(e.getKey());
                Double sum = sums.get(e.getKey());
                if (row == null || sum == null || sum <= 0) {
                    dangling += e.getValue();
                    continue;
                }
                double mass = (1 - alpha) * e.getValue();
                for (Map.Entry<String, Double> n : row.entrySet()) {
                    double add = mass * n.getValue() / sum;
                    Double prev = next.get(n.getKey());
                    next.put(n.getKey(), (prev == null ? 0 : prev) + add);
                }
            }
            if (dangling > 0) {
                for (Map.Entry<String, Double> e : seed.entrySet()) {
                    Double prev = next.get(e.getKey());
                    next.put(e.getKey(), (prev == null ? 0 : prev) + (1 - alpha) * dangling * e.getValue());
                }
            }
            rank = next;
        }
        return rank;
    }

    synchronized List<String> lines() {
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Map<String, Double>> e : edges.entrySet()) {
            for (Map.Entry<String, Double> n : e.getValue().entrySet()) {
                if (e.getKey().compareTo(n.getKey()) < 0) {
                    out.add(e.getKey().replace('\t', ' ') + "\t" + n.getKey().replace('\t', ' ') + "\t" + Math.round(n.getValue() * 1000) / 1000.0);
                }
            }
        }
        return out;
    }

    synchronized void load(List<String> lines) {
        for (String line : lines) {
            String[] p = line.split("\t", -1);
            if (p.length != 3) {
                continue;
            }
            try {
                double w = Double.parseDouble(p[2]);
                put(p[0], p[1], w);
                put(p[1], p[0], w);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    synchronized void decay(double factor) {
        for (Map<String, Double> row : edges.values()) {
            for (Map.Entry<String, Double> e : row.entrySet()) {
                e.setValue(e.getValue() * factor);
            }
        }
    }
}
