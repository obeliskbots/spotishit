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
import java.util.List;
import java.util.Locale;

final class DjFeatures {
    static final int ENERGY = 0;
    static final int VALENCE = 1;
    static final int DANCE = 2;
    static final int ACOUSTIC = 3;
    static final int TEMPO = 4;
    static final int DIMS = 5;
    static final String[] NAMES = {"energy", "mood", "dance", "acoustic", "tempo"};

    final float[] v;
    final float conf;
    final List<String> tags;
    final int year;

    DjFeatures(float[] values, float conf, List<String> tags, int year) {
        this.v = new float[DIMS];
        for (int i = 0; i < DIMS; i++) {
            float value = values != null && i < values.length ? values[i] : 0.5f;
            this.v[i] = Float.isNaN(value) ? 0.5f : Math.max(0f, Math.min(1f, value));
        }
        this.conf = Math.max(0f, Math.min(1f, conf));
        List<String> normalized = new ArrayList<String>();
        if (tags != null) {
            for (String tag : tags) {
                String t = normTag(tag);
                if (t.length() > 0 && !normalized.contains(t) && normalized.size() < 8) {
                    normalized.add(t);
                }
            }
        }
        this.tags = Collections.unmodifiableList(normalized);
        this.year = year;
    }

    static DjFeatures neutral() {
        return new DjFeatures(null, 0f, null, 0);
    }

    static String normTag(String tag) {
        if (tag == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (char c : tag.trim().toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            } else if ((c == ' ' || c == '-' || c == '_' || c == '&') && out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
                out.append(' ');
            }
        }
        String value = out.toString().trim();
        return value.length() > 32 ? value.substring(0, 32) : value;
    }

    double distance(DjFeatures other) {
        double sum = 0;
        for (int i = 0; i < DIMS; i++) {
            double d = v[i] - other.v[i];
            sum += d * d;
        }
        return Math.sqrt(sum / DIMS);
    }

    double tagOverlap(DjFeatures other) {
        if (tags.isEmpty() || other.tags.isEmpty()) {
            return 0;
        }
        int shared = 0;
        for (String tag : tags) {
            if (other.tags.contains(tag)) {
                shared++;
            }
        }
        return (double) shared / Math.sqrt((double) tags.size() * other.tags.size());
    }

    static DjFeatures blend(List<DjFeatures> items, List<Double> weights) {
        double[] sum = new double[DIMS];
        double total = 0;
        double conf = 0;
        List<String> tags = new ArrayList<String>();
        java.util.Map<String, Double> tagWeight = new java.util.HashMap<String, Double>();
        for (int k = 0; k < items.size(); k++) {
            DjFeatures f = items.get(k);
            double w = weights == null ? 1.0 : weights.get(k);
            if (w <= 0 || f == null || f.conf <= 0) {
                continue;
            }
            double cw = w * f.conf;
            for (int i = 0; i < DIMS; i++) {
                sum[i] += f.v[i] * cw;
            }
            total += cw;
            conf += f.conf * w;
            for (String tag : f.tags) {
                Double prev = tagWeight.get(tag);
                tagWeight.put(tag, (prev == null ? 0 : prev) + cw);
            }
        }
        if (total <= 0) {
            return neutral();
        }
        float[] out = new float[DIMS];
        for (int i = 0; i < DIMS; i++) {
            out[i] = (float) (sum[i] / total);
        }
        List<java.util.Map.Entry<String, Double>> ranked = new ArrayList<java.util.Map.Entry<String, Double>>(tagWeight.entrySet());
        Collections.sort(ranked, (a, b) -> Double.compare(b.getValue(), a.getValue()));
        for (java.util.Map.Entry<String, Double> entry : ranked) {
            if (tags.size() >= 6) {
                break;
            }
            tags.add(entry.getKey());
        }
        double weightSum = 0;
        for (int k = 0; k < items.size(); k++) {
            weightSum += weights == null ? 1.0 : Math.max(0, weights.get(k));
        }
        float c = (float) Math.min(0.85, weightSum <= 0 ? 0 : conf / weightSum);
        return new DjFeatures(out, c, tags, 0);
    }

    String line(String sid) {
        StringBuilder out = new StringBuilder(sid);
        for (int i = 0; i < DIMS; i++) {
            out.append('\t').append(Math.round(v[i] * 1000) / 1000f);
        }
        out.append('\t').append(Math.round(conf * 1000) / 1000f).append('\t');
        for (int i = 0; i < tags.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(tags.get(i));
        }
        out.append('\t').append(year);
        return out.toString();
    }

    static String[] parseKey(String line) {
        int tab = line.indexOf('\t');
        return tab <= 0 ? null : new String[] {line.substring(0, tab), line.substring(tab + 1)};
    }

    static DjFeatures parse(String rest) {
        String[] p = rest.split("\t", -1);
        if (p.length < DIMS + 3) {
            return null;
        }
        try {
            float[] values = new float[DIMS];
            for (int i = 0; i < DIMS; i++) {
                values[i] = Float.parseFloat(p[i]);
            }
            float conf = Float.parseFloat(p[DIMS]);
            List<String> tags = new ArrayList<String>();
            for (String tag : p[DIMS + 1].split(",")) {
                if (tag.length() > 0) {
                    tags.add(tag);
                }
            }
            return new DjFeatures(values, conf, tags, Integer.parseInt(p[DIMS + 2]));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    String describe() {
        StringBuilder out = new StringBuilder();
        out.append(word(v[ENERGY], "calm", "steady", "high-energy"));
        out.append(", ").append(word(v[VALENCE], "dark", "bittersweet", "bright"));
        if (v[DANCE] > 0.66f) {
            out.append(", danceable");
        }
        if (v[ACOUSTIC] > 0.66f) {
            out.append(", acoustic");
        }
        return out.toString();
    }

    private static String word(float value, String low, String mid, String high) {
        return value < 0.36f ? low : value > 0.64f ? high : mid;
    }
}
