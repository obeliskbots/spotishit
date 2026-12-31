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
import java.util.Locale;

final class DjMood {
    static final String[] PRESETS = {"For you", "Chill", "Focus", "Hype", "Feel good", "In my feels", "Late night", "Throwbacks", "Discover"};

    String name;
    final float[] target = new float[DjFeatures.DIMS];
    final float[] weight = new float[DjFeatures.DIMS];
    float familiarity;
    final List<String> want = new ArrayList<String>();
    final List<String> avoid = new ArrayList<String>();
    String prompt = "";
    final java.util.Set<Integer> focus = new java.util.TreeSet<Integer>();
    int eraFrom;
    int eraTo;

    DjMood(String name) {
        this.name = name;
        for (int i = 0; i < DjFeatures.DIMS; i++) {
            target[i] = 0.5f;
            weight[i] = 0f;
        }
        familiarity = 0.6f;
    }

    DjMood copy() {
        DjMood out = new DjMood(name);
        System.arraycopy(target, 0, out.target, 0, target.length);
        System.arraycopy(weight, 0, out.weight, 0, weight.length);
        out.familiarity = familiarity;
        out.want.addAll(want);
        out.avoid.addAll(avoid);
        out.prompt = prompt;
        out.focus.addAll(focus);
        out.eraFrom = eraFrom;
        out.eraTo = eraTo;
        return out;
    }

    void set(int dim, float value, float w) {
        float nw = clamp(w);
        float old = weight[dim];
        target[dim] = old <= 0.05f ? clamp(value) : clamp((target[dim] * old * old + value * nw * nw) / (old * old + nw * nw));
        weight[dim] = Math.max(old, nw);
    }

    void override(int dim, float value, float w) {
        target[dim] = clamp(value);
        weight[dim] = clamp(w);
    }

    static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    boolean neutral() {
        for (float w : weight) {
            if (w > 0.05f) {
                return false;
            }
        }
        return want.isEmpty() && avoid.isEmpty() && eraFrom == 0 && focus.isEmpty();
    }

    static DjMood preset(String name) {
        DjMood m = new DjMood(name);
        String key = name.toLowerCase(Locale.ROOT);
        if (key.equals("chill")) {
            m.set(DjFeatures.ENERGY, 0.28f, 0.9f);
            m.set(DjFeatures.ACOUSTIC, 0.6f, 0.35f);
            m.set(DjFeatures.TEMPO, 0.35f, 0.4f);
            m.want.add("chill");
            m.familiarity = 0.55f;
        } else if (key.equals("focus")) {
            m.set(DjFeatures.ENERGY, 0.4f, 0.7f);
            m.set(DjFeatures.VALENCE, 0.5f, 0.2f);
            m.want.add("instrumental");
            m.want.add("ambient");
            m.familiarity = 0.65f;
        } else if (key.equals("hype")) {
            m.set(DjFeatures.ENERGY, 0.88f, 1f);
            m.set(DjFeatures.DANCE, 0.75f, 0.6f);
            m.set(DjFeatures.TEMPO, 0.75f, 0.5f);
            m.familiarity = 0.6f;
        } else if (key.equals("feel good")) {
            m.set(DjFeatures.VALENCE, 0.85f, 1f);
            m.set(DjFeatures.ENERGY, 0.65f, 0.4f);
            m.set(DjFeatures.DANCE, 0.65f, 0.35f);
            m.familiarity = 0.65f;
        } else if (key.equals("in my feels")) {
            m.set(DjFeatures.VALENCE, 0.18f, 1f);
            m.set(DjFeatures.ENERGY, 0.35f, 0.55f);
            m.want.add("sad");
            m.familiarity = 0.7f;
        } else if (key.equals("late night")) {
            m.set(DjFeatures.ENERGY, 0.45f, 0.6f);
            m.set(DjFeatures.VALENCE, 0.35f, 0.5f);
            m.set(DjFeatures.ACOUSTIC, 0.3f, 0.2f);
            m.want.add("night");
            m.familiarity = 0.55f;
        } else if (key.equals("throwbacks")) {
            m.familiarity = 0.95f;
            m.focus.add(DjPlanner.THROWBACK);
            m.focus.add(DjPlanner.FORGOTTEN);
        } else if (key.equals("discover")) {
            m.familiarity = 0.12f;
        }
        return m;
    }

    private static boolean has(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    static DjMood fromPrompt(String raw, DjMood base) {
        DjMood m = base == null ? new DjMood("Your vibe") : base.copy();
        String text = " " + (raw == null ? "" : raw.toLowerCase(Locale.ROOT)) + " ";
        m.prompt = raw == null ? "" : raw.trim();
        m.name = m.prompt.length() == 0 ? m.name : shortName(m.prompt);
        if (has(text, "chill", "calm", "relax", "sleep", "lofi", "lo-fi", "mellow", "soft", "cozy", "sunday", "slow")) {
            m.set(DjFeatures.ENERGY, 0.25f, 0.9f);
            m.set(DjFeatures.TEMPO, 0.35f, 0.4f);
        }
        if (has(text, "study", "focus", " work ", " working", "concentrat", "coding", "reading")) {
            m.set(DjFeatures.ENERGY, 0.38f, 0.7f);
            m.want.add("instrumental");
        }
        if (has(text, "hype", "party", "workout", "gym", " run", "pump", "rage", "turn up", "energy", " lit ", "banger")) {
            m.set(DjFeatures.ENERGY, 0.9f, 1f);
            m.set(DjFeatures.TEMPO, 0.75f, 0.5f);
        }
        if (has(text, "dance", "club", "groove", "bounce", "twerk", "disco", "funk")) {
            m.set(DjFeatures.DANCE, 0.85f, 0.9f);
        }
        if (has(text, "sad", "cry", "heartbreak", "heartbroken", "melanchol", "lonely", "depress", "miss you", "breakup", "feels", "rain")) {
            m.set(DjFeatures.VALENCE, 0.18f, 1f);
        }
        if (has(text, "happy", "sunny", "feel good", "feel-good", "summer", "upbeat", "joy", "smile", "good vibes", "beach")) {
            m.set(DjFeatures.VALENCE, 0.85f, 1f);
        }
        if (has(text, "dark", "moody", "villain", "angry", "aggressive", "evil", "menacing")) {
            m.set(DjFeatures.VALENCE, 0.2f, 0.8f);
            m.set(DjFeatures.ENERGY, Math.max(m.target[DjFeatures.ENERGY], 0.6f), 0.5f);
        }
        if (has(text, "acoustic", "unplugged", "guitar", "piano", "stripped", "folk")) {
            m.set(DjFeatures.ACOUSTIC, 0.85f, 0.9f);
        }
        if (has(text, "night", "late", "drive", "midnight", "3am", "neon")) {
            m.set(DjFeatures.ENERGY, 0.5f, 0.4f);
            m.set(DjFeatures.VALENCE, 0.35f, 0.35f);
        }
        if (has(text, "throwback", "nostalg", "old ", "classic", "oldies", "childhood", "back in the day")) {
            m.familiarity = 0.95f;
            m.focus.add(DjPlanner.THROWBACK);
        }
        if (has(text, "recent", "lately", "been playing", "been listening", "last few days", "this week")) {
            m.familiarity = Math.max(m.familiarity, 0.9f);
            m.focus.add(DjPlanner.RECENT);
        }
        if (has(text, "on repeat", "repeat", "rotation", "obsess", "can't stop", "cant stop", "my favorites", "my favourites", "favorites", "favourites", "bangers i know")) {
            m.familiarity = Math.max(m.familiarity, 0.9f);
            m.focus.add(DjPlanner.ROTATION);
        }
        if (has(text, "liked", "saved", "my likes", "library")) {
            m.familiarity = Math.max(m.familiarity, 0.85f);
            m.focus.add(DjPlanner.FORGOTTEN);
            m.focus.add(DjPlanner.ROTATION);
        }
        if (has(text, "deep cut", "deeper", "b-side", "b side", "album tracks")) {
            m.focus.add(DjPlanner.DEEP);
        }
        if (has(text, " new ", " new,", "discover", "fresh", "surprise", "never heard", "explore", "unknown")) {
            m.familiarity = 0.12f;
            m.focus.add(DjPlanner.DISCOVER);
            m.focus.add(DjPlanner.AI);
        }
        for (String decade : new String[] {"60s", "70s", "80s", "90s", "2000s", "2010s", "2020s"}) {
            if (text.contains(decade)) {
                int start = decade.startsWith("20") ? Integer.parseInt(decade.substring(0, 4)) : 1900 + Integer.parseInt(decade.substring(0, 2));
                m.eraFrom = start;
                m.eraTo = start + 9;
            }
        }
        String[] genres = {"rap", "hip hop", "trap", "drill", "pop", "rock", "metal", "punk", "indie", "edm", "house", "techno", "dubstep",
            "drum and bass", "r&b", "rnb", "soul", "jazz", "blues", "country", "latin", "reggaeton", "afrobeats", "k-pop", "kpop", "j-pop",
            "anime", "classical", "lofi", "phonk", "emo", "grunge", "synthwave", "hyperpop", "gospel", "reggae", "alternative", "nightcore", "sped up"};
        for (String genre : genres) {
            if (text.contains(" " + genre + " ") || text.contains(" " + genre + ",") || text.contains(" " + genre + "s ")) {
                String tag = DjFeatures.normTag(genre.equals("rnb") ? "r&b" : genre.equals("kpop") ? "k-pop" : genre);
                if (!m.want.contains(tag)) {
                    m.want.add(tag);
                }
            }
        }
        int no = text.indexOf(" no ");
        if (no >= 0) {
            String after = text.substring(no + 4).trim();
            int end = after.indexOf(' ');
            String word = DjFeatures.normTag(end < 0 ? after : after.substring(0, end));
            if (word.length() > 1 && !m.avoid.contains(word)) {
                m.avoid.add(word);
            }
        }
        return m;
    }

    static String shortName(String prompt) {
        String value = prompt.trim();
        if (value.length() > 26) {
            value = value.substring(0, 25).trim() + "…";
        }
        return value.length() == 0 ? "Your vibe" : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    double fit(DjFeatures f) {
        if (f == null) {
            f = DjFeatures.neutral();
        }
        double wsum = 0;
        double dsum = 0;
        for (int i = 0; i < DjFeatures.DIMS; i++) {
            if (weight[i] <= 0) {
                continue;
            }
            double d = Math.abs(f.v[i] - target[i]);
            dsum += weight[i] * d * d;
            wsum += weight[i];
        }
        double sim = wsum <= 0 ? 0.5 : 1.0 - Math.sqrt(dsum / wsum) * 1.6;
        sim = Math.max(0, Math.min(1, sim));
        double tagScore = 0;
        if (!want.isEmpty() && !f.tags.isEmpty()) {
            for (String tag : want) {
                for (String own : f.tags) {
                    if (own.equals(tag) || own.contains(tag) || tag.contains(own)) {
                        tagScore += 1.0 / want.size();
                        break;
                    }
                }
            }
        }
        double avoidHit = 0;
        for (String tag : avoid) {
            for (String own : f.tags) {
                if (own.contains(tag)) {
                    avoidHit = 1;
                }
            }
        }
        double era = 0;
        if (eraFrom > 0 && f.year > 0) {
            era = f.year >= eraFrom && f.year <= eraTo ? 0.35 : f.year < eraFrom - 3 || f.year > eraTo + 3 ? -0.25 : 0;
        }
        double conf = f.conf;
        double base = conf * sim + (1 - conf) * 0.5;
        double out = base + (want.isEmpty() ? 0 : 0.35 * tagScore * Math.max(0.3, conf)) + era * conf - 0.6 * avoidHit;
        return Math.max(0, Math.min(1.2, out));
    }

    void nudge(DjFeatures f, double amount) {
        if (f == null || f.conf < 0.25f) {
            return;
        }
        double step = Math.max(-0.2, Math.min(0.2, amount)) * f.conf;
        for (int i = 0; i < DjFeatures.DIMS; i++) {
            if (weight[i] <= 0 && Math.abs(step) < 0.05) {
                continue;
            }
            float delta = (float) (step * (f.v[i] - target[i]));
            target[i] = clamp(target[i] + delta);
            if (step > 0) {
                weight[i] = Math.min(1f, weight[i] + 0.08f * (float) step / 0.2f);
            }
        }
    }

    String describe() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < DjFeatures.DIMS; i++) {
            if (weight[i] > 0.15f) {
                if (out.length() > 0) {
                    out.append(", ");
                }
                out.append(DjFeatures.NAMES[i]).append(' ').append(Math.round(target[i] * 100)).append('%');
            }
        }
        if (!want.isEmpty()) {
            out.append(out.length() > 0 ? ", " : "").append("tags ").append(String.join("/", want));
        }
        if (eraFrom > 0) {
            out.append(out.length() > 0 ? ", " : "").append(eraFrom).append("s");
        }
        if (!focus.isEmpty()) {
            List<String> sets = new ArrayList<String>();
            for (int lane : focus) {
                sets.add(DjPlanner.LANE_NAMES[lane]);
            }
            out.append(out.length() > 0 ? ", " : "").append("sets: ").append(String.join("/", sets));
        }
        out.append(out.length() > 0 ? ", " : "")
                .append(familiarity >= 0.75f ? "mostly familiar" : familiarity <= 0.3f ? "mostly new" : "mixed familiar and new");
        return out.toString();
    }

    String line() {
        StringBuilder out = new StringBuilder();
        out.append(name.replace('\t', ' ')).append('\t').append(familiarity);
        for (int i = 0; i < DjFeatures.DIMS; i++) {
            out.append('\t').append(target[i]).append('\t').append(weight[i]);
        }
        out.append('\t').append(String.join(",", want)).append('\t').append(String.join(",", avoid)).append('\t')
                .append(prompt.replace('\t', ' ')).append('\t').append(eraFrom).append('\t').append(eraTo);
        StringBuilder lanes = new StringBuilder();
        for (int lane : focus) {
            if (lanes.length() > 0) {
                lanes.append(',');
            }
            lanes.append(lane);
        }
        out.append('\t').append(lanes);
        return out.toString();
    }

    static DjMood parse(String line) {
        if (line == null || line.isEmpty()) return null;
        try {
            String[] p = line.split("\t", -1);
            // Name, familiarity, pairs for each dimension, two lists, prompt and two years.
            // Earlier versions did not include the optional focus field.
            if (p.length < 7 + 2 * DjFeatures.DIMS) return null;
            DjMood m = new DjMood(p[0]);
            m.familiarity = Float.parseFloat(p[1]);
            if (!Float.isFinite(m.familiarity)) return null;
            int at = 2;
            for (int i = 0; i < DjFeatures.DIMS; i++) {
                m.target[i] = Float.parseFloat(p[at++]);
                m.weight[i] = Float.parseFloat(p[at++]);
                if (!Float.isFinite(m.target[i]) || !Float.isFinite(m.weight[i])) return null;
            }
            for (String t : p[at++].split(",")) {
                if (t.length() > 0) {
                    m.want.add(t);
                }
            }
            for (String t : p[at++].split(",")) {
                if (t.length() > 0) {
                    m.avoid.add(t);
                }
            }
            m.prompt = p[at++];
            m.eraFrom = Integer.parseInt(p[at++]);
            m.eraTo = Integer.parseInt(p[at++]);
            if (at < p.length) {
                for (String lane : p[at].split(",")) {
                    if (lane.length() > 0) {
                        int value = Integer.parseInt(lane);
                        if (value >= 0 && value < DjPlanner.LANES) {
                            m.focus.add(value);
                        }
                    }
                }
            }
            return m;
        } catch (Throwable error) {
            return null;
        }
    }
}
