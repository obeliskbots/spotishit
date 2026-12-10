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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

final class DjPlanner {
    static final int ROTATION = 0;
    static final int THROWBACK = 1;
    static final int FORGOTTEN = 2;
    static final int DEEP = 3;
    static final int DISCOVER = 4;
    static final int AI = 5;
    static final int MOOD = 6;
    static final int RECENT = 7;
    static final int LANES = 8;
    static final String[] LANE_NAMES = {"On repeat", "Throwbacks", "Liked & forgotten", "Deep cuts", "New for you", "DJ's picks", "Mood mix", "Recently played"};
    static final String[] LANE_KEYS = {"rotation", "throwback", "forgotten", "deep", "discover", "ai", "mood", "recent"};

    static final int SRC_LIKED = 1;
    static final int SRC_HISTORY = 2;
    static final int SRC_RADIO = 4;
    static final int SRC_ARTIST = 8;
    static final int SRC_AI = 16;
    static final int SRC_PLAYLIST = 32;

    static final class Candidate {
        final DjTrack track;
        int sources;
        double sourceRank;
        String seedLead = "";
        String aiReason = "";

        Candidate(DjTrack track) {
            this.track = track;
        }
    }

    static final class Pick {
        final DjTrack track;
        final int lane;
        final double score;
        final String reason;

        Pick(DjTrack track, int lane, double score, String reason) {
            this.track = track;
            this.lane = lane;
            this.score = score;
            this.reason = reason;
        }
    }

    static final class Segment {
        final int lane;
        final List<Pick> picks = new ArrayList<Pick>();
        String intro = "";

        Segment(int lane) {
            this.lane = lane;
        }
    }

    static final class Session {
        final Set<String> played = new HashSet<String>();
        final Set<String> titles = new HashSet<String>();
        final List<String> leads = new ArrayList<String>();
        final List<Integer> laneHistory = new ArrayList<Integer>();
        final Map<String, Double> artistPenalty = new HashMap<String, Double>();
        final int[] laneSkips = new int[LANES];
        final int[] laneWins = new int[LANES];
        final List<String> notes = new java.util.concurrent.CopyOnWriteArrayList<String>();
        DjFeatures lastFeatures;
        String lastAlbum = "";
        int consecutiveSkips;

        void served(DjTrack track, DjFeatures f) {
            played.add(track.sid);
            titles.add(titleKey(track));
            leads.add(track.lead());
            lastAlbum = albumKey(track);
            if (f != null && f.conf > 0.2f) {
                lastFeatures = f;
            }
        }

        void note(String text) {
            notes.remove(text);
            notes.add(text);
            while (notes.size() > 4) {
                notes.remove(0);
            }
        }
    }

    final DjTaste taste;
    final Map<String, DjFeatures> features;
    final DjBandit bandit;
    final Random random;

    DjPlanner(DjTaste taste, Map<String, DjFeatures> features, DjBandit bandit, Random random) {
        this.taste = taste;
        this.features = features == null ? new HashMap<String, DjFeatures>() : features;
        this.bandit = bandit == null ? new DjBandit(LANES * (DjTaste.PARTS + 1)) : bandit;
        this.random = random == null ? new Random() : random;
    }

    static String titleKey(DjTrack track) {
        String t = track.title.toLowerCase(Locale.ROOT);
        int cut = t.length();
        for (String mark : new String[] {" (", " - ", " [", " feat", " ft."}) {
            int at = t.indexOf(mark);
            if (at > 0) {
                cut = Math.min(cut, at);
            }
        }
        StringBuilder out = new StringBuilder();
        for (char c : t.substring(0, cut).toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
            }
        }
        return out + "|" + track.lead();
    }

    DjFeatures featuresOf(DjTrack track) {
        DjFeatures f = features.get(track.sid);
        if (f != null) {
            return f;
        }
        return artistFeatures(track.lead());
    }

    private final Map<String, DjFeatures> artistCache = new HashMap<String, DjFeatures>();

    DjFeatures artistFeatures(String lead) {
        DjFeatures cached = artistCache.get(lead);
        if (cached != null) {
            return cached;
        }
        List<DjFeatures> items = new ArrayList<DjFeatures>();
        if (taste.catalog != null) {
            for (DjTrack t : taste.catalog.values()) {
                if (t.lead().equals(lead)) {
                    DjFeatures f = features.get(t.sid);
                    if (f != null && f.conf > 0) {
                        items.add(f);
                    }
                }
            }
        }
        DjFeatures out;
        if (items.isEmpty()) {
            out = DjFeatures.neutral();
        } else {
            DjFeatures b = DjFeatures.blend(items, null);
            out = new DjFeatures(b.v, Math.min(0.55f, b.conf * 0.7f), b.tags, 0);
        }
        artistCache.put(lead, out);
        return out;
    }

    boolean eligible(Candidate c, int lane) {
        DjTrack t = c.track;
        DjTaste.Stat s = taste.track(t.sid);
        boolean familiar = taste.familiar(t.sid);
        boolean played = s != null && s.plays > 0;
        long days = taste.daysSince(t.sid);
        switch (lane) {
            case ROTATION:
                return played && DjTaste.onRepeat(s) && days <= 14 && taste.trackAffinity(t.sid) > 0.15;
            case RECENT:
                return played && taste.recent(t.sid) && taste.trackAffinity(t.sid) > -0.1;
            case THROWBACK:
                return played && s.longAffinity() > 0.2 && days >= 30;
            case FORGOTTEN:
                return s != null && s.liked && (s.plays <= 1 || days >= 45);
            case DEEP:
                return !familiar && taste.knownArtist(t.lead()) && taste.artistAffinity(t.lead()) > 0.1;
            case DISCOVER:
                return !familiar && !taste.knownArtist(t.lead()) && (c.sources & (SRC_RADIO | SRC_AI | SRC_PLAYLIST | SRC_ARTIST)) != 0;
            case AI:
                return (c.sources & SRC_AI) != 0;
            case MOOD:
                return true;
            default:
                return false;
        }
    }

    double score(Candidate c, int lane, DjMood mood, Session session) {
        DjTrack t = c.track;
        String lead = t.lead();
        DjFeatures f = featuresOf(t);
        boolean familiar = taste.familiar(t.sid);
        double aff = familiar ? taste.trackAffinity(t.sid) : 0.7 * taste.artistAffinity(lead);
        double artistAff = taste.artistAffinity(lead);
        double disc = taste.discoveryScore(lead);
        double fit = mood.fit(f) - 0.5;
        double moodW = mood.neutral() ? 0.35 : 1.7;
        double tf = taste.timeFit(lead);
        double tag = taste.tagFit(f);
        double cf = taste.centroidFit(f);
        double fat = taste.fatigue(t.sid, lead);
        long days = taste.daysSince(t.sid);
        DjTaste.Stat a = taste.artist(lead);
        double skipA = a == null ? 0 : Math.max(0, a.skipRate() - 0.35) * a.confidence();
        double value;
        switch (lane) {
            case ROTATION: {
                DjTaste.Stat s = taste.track(t.sid);
                value = 1.0 * aff + 0.12 * Math.min(6, s == null ? 0 : s.recentCompletes) + 0.25 * tf + 0.15 * cf - 1.1 * fat;
                break;
            }
            case RECENT: {
                double ageDays = (taste.now - (taste.track(t.sid) == null ? 0 : taste.track(t.sid).lastTs)) / (double) DjTaste.DAY;
                value = 0.9 * aff + 0.6 * Math.exp(-ageDays / 3.0) + 0.2 * tf + 0.15 * cf - 0.9 * fat;
                break;
            }
            case THROWBACK: {
                DjTaste.Stat s = taste.track(t.sid);
                value = 1.1 * (s == null ? 0 : Math.tanh(s.longAffinity() * 1.3)) + 0.3 * Math.min(1, days / 200.0) + 0.15 * tf - 0.4 * fat;
                break;
            }
            case FORGOTTEN:
                value = 0.55 + 0.45 * artistAff + 0.25 * Math.min(1, days / 150.0) + 0.2 * cf + 0.1 * tf - 0.4 * fat;
                break;
            case DEEP:
                value = 0.95 * artistAff + 0.3 * c.sourceRank + 0.2 * tag + 0.3 * cf + 0.15 * tf;
                break;
            case DISCOVER:
                value = 0.85 * disc + 0.35 * c.sourceRank + 0.3 * tag + 0.45 * cf + ((c.sources & SRC_AI) != 0 ? 0.15 : 0);
                break;
            case AI:
                value = 0.55 + 0.35 * cf + 0.3 * tag + 0.3 * disc + 0.2 * artistAff + 0.15 * c.sourceRank;
                break;
            default:
                value = 0.45 * aff + 0.2 * disc + 0.25 * cf + 0.2 * tag + 0.1 * tf - 0.6 * fat;
                moodW = mood.neutral() ? 0.8 : 2.6;
                break;
        }
        value += moodW * fit;
        value -= 1.1 * skipA;
        if (session != null) {
            Double penalty = session.artistPenalty.get(lead);
            if (penalty != null) {
                value -= penalty;
            }
            if (session.lastFeatures != null && f.conf > 0.3f) {
                value -= 0.6 * Math.max(0, session.lastFeatures.distance(f) - 0.18);
            }
        }
        if (mood.familiarity > 0.7f && !familiar) {
            value -= 0.5 * (mood.familiarity - 0.7f) / 0.3f;
        }
        if (mood.familiarity < 0.3f && familiar) {
            value -= 0.6 * (0.3f - mood.familiarity) / 0.3f;
        }
        value += 0.09 * gumbel();
        return value;
    }

    private double gumbel() {
        double u = Math.max(1e-9, Math.min(1 - 1e-9, random.nextDouble()));
        return -Math.log(-Math.log(u));
    }

    private static String albumKey(DjTrack track) {
        return track.album.isEmpty() ? "" : track.lead() + "|" + track.album.toLowerCase(java.util.Locale.ROOT);
    }

    // Inspired by Subwave's compatibility ranking. Use only the audio dimensions available to this player.
    static double transitionCost(DjFeatures previous, DjFeatures next) {
        if (previous == null || Math.min(previous.conf, next.conf) < 0.3f) {
            return 0;
        }
        double energyJump = Math.abs(previous.v[DjFeatures.ENERGY] - next.v[DjFeatures.ENERGY]);
        double tempoJump = Math.abs(previous.v[DjFeatures.TEMPO] - next.v[DjFeatures.TEMPO]);
        return Math.min(previous.conf, next.conf)
                * (1.6 * Math.max(0, energyJump - 0.14) + 0.9 * Math.max(0, tempoJump - 0.18));
    }

    double lanePrior(int lane, DjMood mood) {
        double base = basePrior(lane, mood);
        if (!mood.focus.isEmpty()) {
            return mood.focus.contains(lane) ? 3.0 * Math.max(0.4, base) : 0.06 * base;
        }
        return base;
    }

    static boolean favoritesOnly(DjMood mood) {
        return mood.familiarity >= 0.85f;
    }

    static boolean newOnly(DjMood mood) {
        return mood.familiarity <= 0.15f;
    }

    static boolean newLane(int lane) {
        return lane == DEEP || lane == DISCOVER || lane == AI;
    }

    private double basePrior(int lane, DjMood mood) {
        double f = mood.familiarity;
        if (newLane(lane) && favoritesOnly(mood) || !newLane(lane) && lane != MOOD && newOnly(mood)) {
            return 0;
        }
        switch (lane) {
            case RECENT:
                return 0.2 + 0.6 * f;
            case ROTATION:
                return 0.25 + 0.95 * f;
            case THROWBACK:
                return (0.15 + 0.85 * f) * (mood.name.toLowerCase(Locale.ROOT).startsWith("throwback") ? 2.2 : 1.0);
            case FORGOTTEN:
                return 0.25 + 0.6 * f;
            case DEEP:
                return 0.3 + 0.7 * (1 - Math.abs(f - 0.45));
            case DISCOVER:
                return (0.12 + 1.1 * (1 - f)) * (0.6 + Math.min(0.8, taste.exploreRate * 2));
            case AI:
                return 0.35 + 0.8 * (1 - f);
            default:
                return mood.neutral() ? 0.35 : 1.25;
        }
    }

    int chooseLane(Map<Integer, List<Candidate>> eligible, DjMood mood, Session session) {
        return chooseLane(eligible, mood, session, -1);
    }

    int chooseLane(Map<Integer, List<Candidate>> eligible, DjMood mood, Session session, int exclude) {
        int best = MOOD;
        double bestValue = -1;
        int last = session.laneHistory.isEmpty() ? -1 : session.laneHistory.get(session.laneHistory.size() - 1);
        for (int lane = 0; lane < LANES; lane++) {
            List<Candidate> list = eligible.get(lane);
            int count = list == null ? 0 : list.size();
            if (count < 2 || lane == exclude) {
                continue;
            }
            if (lanePrior(lane, mood) <= 0) {
                continue;
            }
            double value = lanePrior(lane, mood) * (0.35 + bandit.sample(lane, taste.part, LANES, random)) * Math.min(1, count / 8.0 + 0.25);
            if (lane == last && count < 40 && !mood.focus.contains(lane)) {
                value *= 0.35;
            }
            if (session.laneSkips[lane] >= 2 && session.laneSkips[lane] > session.laneWins[lane]) {
                value *= 0.25;
            }
            if (value > bestValue) {
                bestValue = value;
                best = lane;
            }
        }
        return best;
    }

    Segment plan(Collection<Candidate> pool, DjMood mood, Session session, int forcedLane) {
        return plan(pool, mood, session, forcedLane, -1);
    }

    Segment plan(Collection<Candidate> pool, DjMood mood, Session session, int forcedLane, int excludeLane) {
        Map<Integer, List<Candidate>> eligible = new HashMap<Integer, List<Candidate>>();
        for (int lane = 0; lane < LANES; lane++) {
            eligible.put(lane, new ArrayList<Candidate>());
        }
        for (Candidate c : pool) {
            if (!c.track.usable() || session.played.contains(c.track.sid) || session.titles.contains(titleKey(c.track)) || taste.banned(c.track.sid)) {
                continue;
            }
            if (taste.fatigue(c.track.sid, c.track.lead()) > 1.2) {
                continue;
            }
            for (int lane = 0; lane < LANES; lane++) {
                if (eligible(c, lane)) {
                    eligible.get(lane).add(c);
                }
            }
        }
        if (favoritesOnly(mood) || newOnly(mood)) {
            boolean wantFamiliar = favoritesOnly(mood);
            for (int l = 0; l < LANES; l++) {
                List<Candidate> list = eligible.get(l);
                java.util.Iterator<Candidate> it = list.iterator();
                while (it.hasNext()) {
                    if (taste.familiar(it.next().track.sid) != wantFamiliar) {
                        it.remove();
                    }
                }
            }
        }
        int lane = forcedLane >= 0 && eligible.get(forcedLane).size() >= 1 ? forcedLane : chooseLane(eligible, mood, session, excludeLane);
        List<Candidate> options = eligible.get(lane);
        if (options.isEmpty()) {
            lane = MOOD;
            options = eligible.get(MOOD);
        }
        Segment segment = new Segment(lane);
        if (options.isEmpty()) {
            return segment;
        }
        final int chosen = lane;
        List<Object[]> scored = new ArrayList<Object[]>();
        for (Candidate c : options) {
            scored.add(new Object[] {c, score(c, chosen, mood, session)});
        }
        Collections.sort(scored, (x, y) -> Double.compare((Double) y[1], (Double) x[1]));
        int size = lane == ROTATION || lane == DISCOVER || lane == AI ? 3 : 4;
        List<Object[]> shortlist = scored.subList(0, Math.min(scored.size(), Math.max(24, size * 6)));
        List<String> recentLeads = new ArrayList<String>(session.leads.subList(Math.max(0, session.leads.size() - 3), session.leads.size()));
        DjFeatures previous = session.lastFeatures;
        String previousAlbum = session.lastAlbum;
        Set<String> used = new HashSet<String>();
        while (segment.picks.size() < size) {
            Object[] best = null;
            double bestValue = -1e9;
            for (Object[] row : shortlist) {
                Candidate c = (Candidate) row[0];
                if (used.contains(c.track.sid) || used.contains(titleKey(c.track))) {
                    continue;
                }
                String lead = c.track.lead();
                double value = (Double) row[1];
                if (recentLeads.contains(lead)) {
                    value -= 1.4;
                }
                if (!previousAlbum.isEmpty() && previousAlbum.equals(albumKey(c.track))) {
                    value -= 0.65;
                }
                for (Pick p : segment.picks) {
                    double sim = taste.graph.similarity(lead, p.track.lead());
                    value -= 0.25 * sim;
                }
                DjFeatures f = featuresOf(c.track);
                value -= transitionCost(previous, f);
                if (value > bestValue) {
                    bestValue = value;
                    best = row;
                }
            }
            if (best == null) {
                break;
            }
            Candidate c = (Candidate) best[0];
            used.add(c.track.sid);
            used.add(titleKey(c.track));
            recentLeads.add(c.track.lead());
            if (recentLeads.size() > 3) {
                recentLeads.remove(0);
            }
            DjFeatures f = featuresOf(c.track);
            previous = f;
            previousAlbum = albumKey(c.track);
            segment.picks.add(new Pick(c.track, lane, (Double) best[1], reason(c, lane, mood)));
        }
        return segment;
    }

    void commit(Segment segment, Session session) {
        session.laneHistory.add(segment.lane);
        for (Pick p : segment.picks) {
            session.served(p.track, featuresOf(p.track));
        }
    }

    String reason(Candidate c, int lane, DjMood mood) {
        DjTrack t = c.track;
        DjTaste.Stat s = taste.track(t.sid);
        DjTaste.Stat a = taste.artist(t.lead());
        switch (lane) {
            case ROTATION:
                return s == null ? "On repeat" : "Played in full " + s.recentCompletes + "x in the last 2 weeks";
            case RECENT:
                return "You played this " + (taste.daysSince(t.sid) == 0 ? "today" : ago(taste.daysSince(t.sid)));
            case THROWBACK:
                return "Last played " + ago(taste.daysSince(t.sid)) + (s != null && s.completes > 2 ? ", " + s.completes + " full plays" : "");
            case FORGOTTEN:
                return "In your Liked Songs, " + (s != null && s.plays > 0 ? "not played in " + ago(taste.daysSince(t.sid)).replace(" ago", "") : "barely played");
            case DEEP:
                return "Unheard " + t.leadDisplay() + (a != null && a.plays > 0 ? " · you've played them " + a.plays + "x" : "");
            case DISCOVER: {
                String near = nearestKnown(t.lead());
                return near.length() > 0 ? "New to you · close to " + near : "New to you";
            }
            case AI:
                return c.aiReason.length() > 0 ? c.aiReason : "Picked by the DJ for your taste";
            default:
                return mood != null && mood.neutral() ? "Matches your usual sound" : "Fits " + (mood == null ? "the mood" : mood.name) + " · " + featuresOf(t).describe();
        }
    }

    static String laneName(int lane, DjMood mood) {
        if (lane == MOOD) {
            return mood == null || mood.neutral() ? "Your mix" : mood.name;
        }
        return lane >= 0 && lane < LANES ? LANE_NAMES[lane] : "DJ";
    }

    String nearestKnown(String lead) {
        String best = "";
        double bestValue = 0.05;
        for (DjTaste.Stat a : taste.topArtists(false, 40)) {
            double w = taste.graph.weight(lead, a.key) * (0.5 + Math.max(0, taste.artistAffinity(a.key)));
            if (w > bestValue) {
                bestValue = w;
                best = a.display.length() > 0 ? a.display : a.key;
            }
        }
        return best;
    }

    static String ago(long days) {
        if (days >= 100000) {
            return "a long time ago";
        }
        if (days >= 365) {
            long years = days / 365;
            return years + (years == 1 ? " year ago" : " years ago");
        }
        if (days >= 60) {
            return (days / 30) + " months ago";
        }
        if (days >= 14) {
            return (days / 7) + " weeks ago";
        }
        return days + (days == 1 ? " day ago" : " days ago");
    }

    static void learn(Session session, DjBandit bandit, int lane, DjPlay outcome, DjFeatures f, DjMood mood) {
        learn(session, bandit, lane, -1, outcome, f, mood);
    }

    static void learn(Session session, DjBandit bandit, int lane, int part, DjPlay outcome, DjFeatures f, DjMood mood) {
        if (lane < 0 || lane >= LANES || outcome == null) {
            return;
        }
        double w = outcome.weight();
        bandit.reward(lane, part, LANES, w >= 0.9 ? 1.0 : w > 0 ? 0.6 : w > -0.5 ? 0.25 : 0.0);
        String lead = outcome.lead();
        if (outcome.skip()) {
            session.consecutiveSkips++;
            session.laneSkips[lane]++;
            Double prev = session.artistPenalty.get(lead);
            session.artistPenalty.put(lead, (prev == null ? 0 : prev) + (outcome.quickSkip() ? 0.7 : 0.4));
            if (mood != null && f != null) {
                mood.nudge(f, -0.12);
            }
        } else if (outcome.completed()) {
            session.consecutiveSkips = 0;
            session.laneWins[lane]++;
            if (mood != null && f != null) {
                mood.nudge(f, 0.08);
            }
        } else {
            session.consecutiveSkips = 0;
        }
    }

    static void thumb(Session session, DjBandit bandit, int lane, int part, DjTrack track, boolean up, DjFeatures f, DjMood mood) {
        if (lane >= 0 && lane < LANES) {
            bandit.reward(lane, part, LANES, up ? 1.0 : 0.0);
            bandit.reward(lane, part, LANES, up ? 1.0 : 0.0);
        }
        String lead = track.lead();
        Double prev = session.artistPenalty.get(lead);
        session.artistPenalty.put(lead, (prev == null ? 0 : prev) + (up ? -0.6 : 1.2));
        if (up) {
            session.consecutiveSkips = 0;
            session.laneWins[Math.max(0, Math.min(LANES - 1, lane))] += 2;
        } else {
            session.laneSkips[Math.max(0, Math.min(LANES - 1, lane))] += 2;
        }
        if (mood != null && f != null) {
            mood.nudge(f, up ? 0.16 : -0.2);
        }
        session.note((up ? "loved " : "gave a thumbs down to ") + track.label());
    }

    static Map<String, Candidate> index(Collection<Candidate> list) {
        Map<String, Candidate> out = new LinkedHashMap<String, Candidate>();
        for (Candidate c : list) {
            out.put(c.track.sid, c);
        }
        return out;
    }
}
