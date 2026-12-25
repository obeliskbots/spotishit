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

package com.music.spotui.stream;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java matching, normalization, duplicate grouping, and best-copy selection rules for saved
 * downloads. All methods avoid Android APIs so they can be verified directly on the JVM.
 */
public final class DownloadRecognitionRules {
    /** Maximum allowed duration difference when matching by title + primary artist + duration. */
    public static final long DURATION_TOLERANCE_MS = 3_000L;

    private static final Pattern SPOTIFY_URI = Pattern.compile("spotify:track:([A-Za-z0-9]{22})");
    private static final Pattern SPOTIFY_URL = Pattern.compile("open\\.spotify\\.com/(?:intl-[a-z-]+/)?track/([A-Za-z0-9]{22})");
    private static final Pattern ISRC_CLEAN = Pattern.compile("[A-Z0-9]{12}");

    private static final Pattern BRACKET_FEAT = Pattern.compile(
            "(?i)[(\\[](?:feat|ft|featuring|with)\\.?\\s+[^)\\]]*[)\\]]");
    private static final Pattern BRACKET_EDITION = Pattern.compile(
            "(?i)[(\\[](?:"
                    + "(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?(?:\\s+version)?"
                    + "|official\\s+(?:music\\s+)?(?:audio|video|lyric\\s+video|visualizer)"
                    + "|lyric\\s+video|lyrics|audio|visualizer"
                    + "|explicit|clean"
                    + "|(?:album|single|radio)\\s+(?:version|edit)"
                    + "|(?:super\\s+|expanded\\s+)?deluxe(?:\\s+edition)?"
                    + "|(?:\\d+(?:th|st|nd|rd)\\s+)?anniversary(?:\\s+edition)?"
                    + "|bonus\\s+track|mono|stereo|hd|hq"
                    + ")[)\\]]");
    private static final Pattern DASH_FEAT = Pattern.compile(
            "(?i)\\s+[-–—]\\s*(?:feat|ft|featuring|with)\\.?\\s+.*$");
    private static final Pattern INLINE_FEAT = Pattern.compile(
            "(?i)\\s+(?:feat\\.|ft\\.|featuring)\\s+.*$");
    private static final Pattern DASH_EDITION = Pattern.compile(
            "(?i)\\s+[-–—]\\s*(?:"
                    + "(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?(?:\\s+version)?"
                    + "|official\\s+(?:music\\s+)?(?:audio|video|lyric\\s+video|visualizer)"
                    + "|lyric\\s+video|lyrics|audio"
                    + "|explicit|clean"
                    + "|(?:album|single|radio)\\s+(?:version|edit)"
                    + "|(?:super\\s+|expanded\\s+)?deluxe(?:\\s+edition)?"
                    + "|(?:\\d+(?:th|st|nd|rd)\\s+)?anniversary(?:\\s+edition)?"
                    + "|hd|hq"
                    + ")\\s*$");
    private static final Pattern TOPIC_SUFFIX = Pattern.compile("(?i)\\s+-\\s+topic\\s*$");
    private static final Pattern ARTIST_SPLIT = Pattern.compile(
            "(?i)\\s*(?:,|;|\\s+&\\s+|\\s+and\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+with\\s+|\\s+x\\s+|\\s+×\\s+|\\s+/\\s+)\\s*");
    private static final Pattern BRACKET_ID_NAME = Pattern.compile("^(.+) \\[([A-Za-z0-9_-]+)]$");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");

    private DownloadRecognitionRules() { }

    /** How a query track matched a saved audio file. */
    public enum MatchKind {
        NONE,
        SPOTIFY_ID,
        ISRC,
        LEGACY_FILENAME,
        TITLE_ARTIST_DURATION,
        INDEX_URL
    }

    /** Track identity supplied by the player, library, or download caller. */
    public static final class TrackQuery {
        public final int songId;
        public final String url;
        public final String spotifyTrackId;
        public final String isrc;
        public final String title;
        public final String artist;
        public final long durationMs;

        public TrackQuery(
                int songId,
                String url,
                String spotifyTrackId,
                String isrc,
                String title,
                String artist,
                long durationMs) {
            this.songId = songId;
            this.url = url == null ? "" : url.trim();
            String resolvedId = extractSpotifyTrackId(spotifyTrackId);
            if (resolvedId.isEmpty()) resolvedId = extractSpotifyTrackId(this.url);
            this.spotifyTrackId = resolvedId;
            this.isrc = normalizeIsrc(isrc);
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.durationMs = Math.max(0L, durationMs);
        }
    }

    /** A saved audio file on disk or in MediaStore, ready for matching and duplicate grouping. */
    public static final class AudioCandidate {
        public final String path;
        public final String contentUri;
        public final String fileName;
        public final String folderName;
        public final String indexUrl;
        public final String spotifyTrackId;
        public final String isrc;
        public final String title;
        public final String artist;
        public final String album;
        public final long durationMs;
        public final long fileSizeBytes;
        public final int bitrateBps;
        public final int sampleRateHz;
        public final int bitDepth;
        public final boolean lossless;
        public final boolean hasArtwork;
        public final boolean hasLyrics;
        public final long timestampMs;
        public final boolean isPrivateCopy;

        public AudioCandidate(
                String path,
                String contentUri,
                String fileName,
                String folderName,
                String indexUrl,
                String spotifyTrackId,
                String isrc,
                String title,
                String artist,
                String album,
                long durationMs,
                long fileSizeBytes,
                int bitrateBps,
                int sampleRateHz,
                int bitDepth,
                boolean lossless,
                boolean hasArtwork,
                boolean hasLyrics,
                long timestampMs,
                boolean isPrivateCopy) {
            this.path = path == null ? "" : path;
            this.contentUri = contentUri == null ? "" : contentUri;
            this.fileName = fileName == null ? "" : fileName;
            this.folderName = folderName == null ? "" : folderName;
            this.indexUrl = indexUrl == null ? "" : indexUrl;
            this.spotifyTrackId = extractSpotifyTrackId(spotifyTrackId);
            this.isrc = normalizeIsrc(isrc);
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.album = album == null ? "" : album.trim();
            this.durationMs = Math.max(0L, durationMs);
            this.fileSizeBytes = Math.max(0L, fileSizeBytes);
            this.bitrateBps = Math.max(0, bitrateBps);
            this.sampleRateHz = Math.max(0, sampleRateHz);
            this.bitDepth = Math.max(0, bitDepth);
            this.lossless = lossless;
            this.hasArtwork = hasArtwork;
            this.hasLyrics = hasLyrics;
            this.timestampMs = Math.max(0L, timestampMs);
            this.isPrivateCopy = isPrivateCopy;
        }

        /** Number of populated metadata fields, used to prefer better-tagged copies. */
        public int tagCompleteness() {
            int score = 0;
            if (!title.isEmpty()) score++;
            if (!artist.isEmpty()) score++;
            if (!album.isEmpty()) score++;
            if (!spotifyTrackId.isEmpty()) score++;
            if (!isrc.isEmpty()) score++;
            if (hasArtwork) score++;
            if (hasLyrics) score++;
            return score;
        }

        /** Effective bitrate in bps, falling back to size/duration when header bitrate is absent. */
        public long effectiveBitrateBps() {
            if (bitrateBps > 0) return bitrateBps;
            if (durationMs > 0L && fileSizeBytes > 0L) {
                return (fileSizeBytes * 8000L) / durationMs;
            }
            return 0L;
        }
    }

    /** The winning file match for a track query. */
    public static final class MatchResult {
        public final AudioCandidate candidate;
        public final MatchKind kind;

        public MatchResult(AudioCandidate candidate, MatchKind kind) {
            this.candidate = candidate;
            this.kind = kind;
        }
    }

    /** A group of duplicate copies representing the same song, with one kept copy and extras to remove. */
    public static final class DuplicateGroup {
        public final String displayTitle;
        public final String displayArtist;
        public final AudioCandidate keep;
        public final List<AudioCandidate> remove;
        public final long reclaimBytes;

        public DuplicateGroup(
                String displayTitle,
                String displayArtist,
                AudioCandidate keep,
                List<AudioCandidate> remove,
                long reclaimBytes) {
            this.displayTitle = displayTitle;
            this.displayArtist = displayArtist;
            this.keep = keep;
            this.remove = Collections.unmodifiableList(new ArrayList<>(remove));
            this.reclaimBytes = reclaimBytes;
        }
    }

    /** Components parsed from a Spotishit or exported file name. */
    public static final class ParsedFilename {
        public final String baseName;
        public final String title;
        public final String artist;
        public final String spotifyTrackId;
        public final boolean numberedCopy;

        public ParsedFilename(String baseName, String title, String artist, String spotifyTrackId, boolean numberedCopy) {
            this.baseName = baseName;
            this.title = title;
            this.artist = artist;
            this.spotifyTrackId = spotifyTrackId;
            this.numberedCopy = numberedCopy;
        }
    }

    /** Extracts a 22-character Spotify track id from an id, URI, URL, or comment field. */
    public static String extractSpotifyTrackId(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (isSpotifyId(trimmed)) return trimmed;
        if (trimmed.length() < SPOTIFY_ID_LENGTH) return "";
        Matcher uri = SPOTIFY_URI.matcher(trimmed);
        if (uri.find()) return uri.group(1);
        Matcher url = SPOTIFY_URL.matcher(trimmed);
        if (url.find()) return url.group(1);
        return "";
    }

    private static final int SPOTIFY_ID_LENGTH = 22;

    private static boolean isSpotifyId(String text) {
        if (text.length() != SPOTIFY_ID_LENGTH) return false;
        for (int i = 0; i < SPOTIFY_ID_LENGTH; i++) if (!isAsciiLetterOrDigit(text.charAt(i))) return false;
        return true;
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /** Normalizes an ISRC to 12 uppercase alphanumeric characters, or empty when invalid. */
    public static String normalizeIsrc(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String cleaned = raw.trim().replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
        return ISRC_CLEAN.matcher(cleaned).matches() ? cleaned : "";
    }

    /** Normalizes a track title by stripping feat., edition/remaster tags, punctuation, and case. */
    public static String normalizeTitle(String title) {
        if (title == null) return "";
        String text = withoutDiacritics(title);
        if (!mayCarryTag(text)) return normalizePlain(text);
        String previous;
        do {
            previous = text;
            text = BRACKET_FEAT.matcher(text).replaceAll(" ");
            text = BRACKET_EDITION.matcher(text).replaceAll(" ");
            text = DASH_FEAT.matcher(text).replaceAll(" ");
            text = DASH_EDITION.matcher(text).replaceAll(" ");
            text = INLINE_FEAT.matcher(text).replaceAll(" ");
            text = text.trim();
        } while (!text.equals(previous));
        return normalizePlain(text);
    }

    /**
     * Whether [title] holds anything the patterns of {@link #normalizeTitle} could remove: a bracket, a
     * dash or a word for a featured artist. Most titles hold none, and lists of thousands of songs are
     * compared with the saved files.
     */
    private static boolean mayCarryTag(String title) {
        for (int i = 0; i < title.length(); i++) {
            switch (title.charAt(i)) {
                case '(': case '[': case '-': case '\u2013': case '\u2014':
                    return true;
                case 'f': case 'F':
                    if (title.regionMatches(true, i, "feat", 0, 4) || title.regionMatches(true, i, "ft.", 0, 3)) return true;
                    break;
                default:
            }
        }
        return false;
    }

    private static String withoutDiacritics(String text) {
        return isAscii(text) ? text : DIACRITICS.matcher(Normalizer.normalize(text, Normalizer.Form.NFKD)).replaceAll("");
    }

    private static boolean isAscii(String text) {
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) >= 0x80) return false;
        return true;
    }

    /** Extracts and normalizes the primary artist name from an artist string. */
    public static String normalizePrimaryArtist(String artist) {
        if (artist == null) return "";
        String text = TOPIC_SUFFIX.matcher(artist.trim()).replaceAll("");
        String[] parts = ARTIST_SPLIT.split(text);
        for (String part : parts) {
            String normalized = normalizePlain(part);
            if (!normalized.isEmpty()) return normalized;
        }
        return normalizePlain(text);
    }

    /** Lowercases, folds diacritics, strips apostrophes, and collapses punctuation into spaces. */
    public static String normalizePlain(String value) {
        if (value == null) return "";
        if (isAscii(value)) return normalizeAscii(value);
        String text = withoutDiacritics(value)
                .toLowerCase(Locale.ROOT)
                .replace("'", "")
                .replace("\u2019", "")
                .replace("&", " and ");
        return PUNCTUATION.matcher(text).replaceAll(" ").trim();
    }

    /** What {@link #normalizePlain} makes of plain ASCII text, in one pass over its characters. */
    private static String normalizeAscii(String text) {
        StringBuilder result = new StringBuilder(text.length() + 4);
        boolean gap = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'') continue;
            if (c != '&' && !isAsciiLetterOrDigit(c)) {
                gap = true;
                continue;
            }
            if ((gap || c == '&') && result.length() > 0) result.append(' ');
            gap = c == '&';
            if (c == '&') result.append("and");
            else result.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        return result.toString();
    }

    /** Whether two artist strings share the same primary artist (or exact full normalized name). */
    public static boolean samePrimaryArtist(String a, String b) {
        String pA = normalizePrimaryArtist(a);
        String pB = normalizePrimaryArtist(b);
        if (pA.isEmpty() || pB.isEmpty()) return false;
        if (pA.equals(pB)) return true;
        String fA = normalizePlain(TOPIC_SUFFIX.matcher(a == null ? "" : a).replaceAll(""));
        String fB = normalizePlain(TOPIC_SUFFIX.matcher(b == null ? "" : b).replaceAll(""));
        return !fA.isEmpty() && fA.equals(fB);
    }

    /** Whether both durations are known and differ by at most {@link #DURATION_TOLERANCE_MS}. */
    public static boolean durationWithinTolerance(long aMs, long bMs) {
        return aMs > 0L && bMs > 0L && Math.abs(aMs - bMs) <= DURATION_TOLERANCE_MS;
    }

    /**
     * Parses Spotishit (`Title - Artist [id].ext`), numbered (`... (1).ext`), and official-style
     * exported (`Artist - Title.ext`) file names as a fallback when embedded tags are missing.
     */
    public static ParsedFilename parseFilename(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return new ParsedFilename("", "", "", "", false);
        }
        String original = RepairRules.originalName(fileName);
        boolean numbered = original != null;
        String base = numbered ? original : fileName;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String spotifyId = "";
        boolean hasBracketId = false;
        Matcher idMatch = BRACKET_ID_NAME.matcher(stem);
        if (idMatch.matches()) {
            hasBracketId = true;
            stem = idMatch.group(1).trim();
            spotifyId = extractSpotifyTrackId(idMatch.group(2));
        }
        String title = "";
        String artist = "";
        int split = stem.lastIndexOf(" - ");
        if (hasBracketId) {
            if (split > 0) {
                title = stem.substring(0, split).trim();
                artist = stem.substring(split + 3).trim();
            } else {
                title = stem.trim();
            }
        } else {
            int firstSplit = stem.indexOf(" - ");
            if (firstSplit > 0) {
                artist = stem.substring(0, firstSplit).trim();
                title = stem.substring(firstSplit + 3).trim();
            } else {
                title = stem.trim();
            }
        }
        return new ParsedFilename(base, title, artist, spotifyId, numbered);
    }

    /**
     * Evaluates how [query] matches [candidate], in precedence order:
     * Spotify track id, ISRC, legacy filename, title/artist/duration, then index URL.
     */
    public static MatchKind matchKind(TrackQuery query, AudioCandidate candidate) {
        if (query == null || candidate == null) return MatchKind.NONE;
        if (!query.spotifyTrackId.isEmpty() && !candidate.spotifyTrackId.isEmpty()
                && query.spotifyTrackId.equals(candidate.spotifyTrackId)) {
            return MatchKind.SPOTIFY_ID;
        }
        if (!query.isrc.isEmpty() && !candidate.isrc.isEmpty()) {
            return query.isrc.equals(candidate.isrc) ? MatchKind.ISRC : MatchKind.NONE;
        }
        String qTitle = normalizeTitle(query.title);
        // Both title rules below need a query title, so the candidate's title is normalized only
        // then. Lookups by source url carry no title and compare against every saved file.
        String cTitle = qTitle.isEmpty() ? "" : normalizeTitle(candidate.title);
        boolean durationMatches = durationWithinTolerance(query.durationMs, candidate.durationMs);
        if (!qTitle.isEmpty() && candidate.spotifyTrackId.isEmpty() && query.songId > 0
                && (durationMatches || query.durationMs <= 0 || candidate.durationMs <= 0)) {
            String original = RepairRules.originalName(candidate.fileName);
            String name = original == null ? candidate.fileName : original;
            int extension = name.lastIndexOf('.');
            if (extension > 0 && name.substring(0, extension).endsWith(" [" + query.songId + "]")) {
                ParsedFilename parsed = parseFilename(name);
                if ((qTitle.equals(cTitle) && samePrimaryArtist(query.artist, candidate.artist))
                        || (qTitle.equals(normalizeTitle(parsed.title))
                            && samePrimaryArtist(query.artist, parsed.artist))) {
                    return MatchKind.LEGACY_FILENAME;
                }
            }
        }
        if (!qTitle.isEmpty() && qTitle.equals(cTitle) && samePrimaryArtist(query.artist, candidate.artist)) {
            if (durationMatches) return MatchKind.TITLE_ARTIST_DURATION;
        }
        if (!query.url.isEmpty() && query.url.equals(candidate.indexUrl)) {
            return MatchKind.INDEX_URL;
        }
        return MatchKind.NONE;
    }

    /** Finds the highest-priority and highest-quality matching file for [query] in [candidates]. */
    public static MatchResult findBestMatch(TrackQuery query, List<AudioCandidate> candidates) {
        if (query == null || candidates == null || candidates.isEmpty()) return null;
        AudioCandidate best = null;
        MatchKind bestKind = MatchKind.NONE;
        for (AudioCandidate candidate : candidates) {
            MatchKind kind = matchKind(query, candidate);
            if (kind == MatchKind.NONE) continue;
            if (best == null || kindPriority(kind) < kindPriority(bestKind)
                    || (kind == bestKind && compareQuality(candidate, best) < 0)) {
                best = candidate;
                bestKind = kind;
            }
        }
        return best == null ? null : new MatchResult(best, bestKind);
    }

    /** Indexes one scan of the local library for repeated track lookups. */
    public static final class CandidateIndex {
        final List<AudioCandidate> candidates;
        private final Map<String, List<AudioCandidate>> keys = new LinkedHashMap<>();

        public CandidateIndex(List<AudioCandidate> candidates) {
            this.candidates = candidates;
            for (AudioCandidate candidate : candidates) {
                add("spotify:", candidate.spotifyTrackId, candidate);
                add("isrc:", candidate.isrc, candidate);
                add("title:", normalizeTitle(candidate.title), candidate);
                add("url:", candidate.indexUrl, candidate);
                String original = RepairRules.originalName(candidate.fileName);
                String name = original == null ? candidate.fileName : original;
                int extension = name.lastIndexOf('.');
                if (extension > 0 && candidate.spotifyTrackId.isEmpty()) {
                    Matcher bracket = BRACKET_ID_NAME.matcher(name.substring(0, extension));
                    if (bracket.matches()) add("legacy:", bracket.group(2), candidate);
                }
            }
        }

        /** Whether there is no saved file at all, so that no track can match. */
        public boolean isEmpty() {
            return candidates.isEmpty();
        }

        private void add(String kind, String key, AudioCandidate candidate) {
            if (!key.isEmpty()) keys.computeIfAbsent(kind + key, ignored -> new ArrayList<>()).add(candidate);
        }

        private void include(Set<AudioCandidate> result, String kind, String key) {
            if (key.isEmpty()) return;
            List<AudioCandidate> entries = keys.get(kind + key);
            if (entries != null) result.addAll(entries);
        }

        public MatchResult find(TrackQuery query) {
            // An exact provider identity already has the highest priority.
            List<AudioCandidate> exact = query.spotifyTrackId.isEmpty() ? null : keys.get("spotify:" + query.spotifyTrackId);
            if (exact != null) return findBestMatch(query, exact);
            Set<AudioCandidate> shortlist = new java.util.LinkedHashSet<>();
            include(shortlist, "isrc:", query.isrc);
            if (query.songId > 0) include(shortlist, "legacy:", String.valueOf(query.songId));
            if (query.durationMs > 0) include(shortlist, "title:", normalizeTitle(query.title));
            include(shortlist, "url:", query.url);
            return findBestMatch(query, new ArrayList<>(shortlist));
        }
    }

    private static int kindPriority(MatchKind kind) {
        switch (kind) {
            case SPOTIFY_ID: return 0;
            case ISRC: return 1;
            case LEGACY_FILENAME: return 2;
            case TITLE_ARTIST_DURATION: return 3;
            case INDEX_URL: return 4;
            default: return 5;
        }
    }

    /**
     * Comparator ordering copies best-first:
     * lossless over lossy, then higher bitrate, then more complete tags, then oldest timestamp,
     * then non-numbered copy and managed music folder preference.
     */
    public static int compareQuality(AudioCandidate a, AudioCandidate b) {
        if (a.lossless != b.lossless) return a.lossless ? -1 : 1;
        int br = Long.compare(b.effectiveBitrateBps(), a.effectiveBitrateBps());
        if (br != 0) return br;
        int tags = Integer.compare(b.tagCompleteness(), a.tagCompleteness());
        if (tags != 0) return tags;
        if (a.timestampMs != b.timestampMs) {
            if (a.timestampMs > 0L && b.timestampMs > 0L) {
                int ts = Long.compare(a.timestampMs, b.timestampMs);
                if (ts != 0) return ts;
            } else if (a.timestampMs > 0L || b.timestampMs > 0L) {
                return a.timestampMs > 0L ? -1 : 1;
            }
        }
        if (a.isPrivateCopy != b.isPrivateCopy) return a.isPrivateCopy ? 1 : -1;
        boolean numA = RepairRules.originalName(a.fileName) != null;
        boolean numB = RepairRules.originalName(b.fileName) != null;
        if (numA != numB) return numA ? 1 : -1;
        return a.path.compareTo(b.path);
    }

    /** Whether [incoming] is a meaningful quality upgrade over [existing] (e.g., FLAC over MP3). */
    public static boolean isHigherQuality(AudioCandidate incoming, AudioCandidate existing) {
        if (incoming == null || existing == null) return false;
        if (incoming.lossless && !existing.lossless) return true;
        if (!incoming.lossless && existing.lossless) return false;
        return incoming.effectiveBitrateBps() > existing.effectiveBitrateBps() + 32_000L;
    }

    /** Groups duplicate audio files and chooses the single best copy to keep per group. */
    public static List<DuplicateGroup> groupDuplicates(List<AudioCandidate> candidates) {
        if (candidates == null || candidates.size() < 2) return Collections.emptyList();
        int n = candidates.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;

        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (sameSongForGrouping(candidates.get(i), candidates.get(j))) {
                    union(parent, i, j);
                }
            }
        }

        Map<Integer, List<AudioCandidate>> buckets = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            buckets.computeIfAbsent(root, ignored -> new ArrayList<>()).add(candidates.get(i));
        }

        List<DuplicateGroup> groups = new ArrayList<>();
        Comparator<AudioCandidate> order = DownloadRecognitionRules::compareQuality;
        for (List<AudioCandidate> bucket : buckets.values()) {
            if (bucket.size() < 2) continue;
            // Verify there are no conflicting explicit IDs inside a transitively merged bucket.
            if (hasConflictingIds(bucket)) continue;
            List<AudioCandidate> sorted = new ArrayList<>(bucket);
            sorted.sort(order);
            AudioCandidate keep = sorted.get(0);
            List<AudioCandidate> remove = sorted.subList(1, sorted.size());
            long reclaim = 0L;
            for (AudioCandidate extra : remove) reclaim += extra.fileSizeBytes;
            String title = bestField(sorted, true);
            String artist = bestField(sorted, false);
            groups.add(new DuplicateGroup(title, artist, keep, remove, reclaim));
        }

        groups.sort((a, b) -> {
            int bytes = Long.compare(b.reclaimBytes, a.reclaimBytes);
            return bytes != 0 ? bytes : a.displayTitle.compareToIgnoreCase(b.displayTitle);
        });
        return groups;
    }

    private static boolean sameSongForGrouping(AudioCandidate a, AudioCandidate b) {
        if (!a.isrc.isEmpty() && !b.isrc.isEmpty() && !a.isrc.equals(b.isrc)) {
            return false;
        }
        if (!a.spotifyTrackId.isEmpty() && !b.spotifyTrackId.isEmpty()) {
            if (a.spotifyTrackId.equals(b.spotifyTrackId)) return true;
            // Different Spotify track IDs only match if they share an identical ISRC (e.g. album vs single).
            return !a.isrc.isEmpty() && a.isrc.equals(b.isrc);
        }
        if (!a.isrc.isEmpty() && a.isrc.equals(b.isrc)) {
            return true;
        }
        String tA = normalizeTitle(a.title);
        String tB = normalizeTitle(b.title);
        if (!tA.isEmpty() && tA.equals(tB)
                && samePrimaryArtist(a.artist, b.artist)
                && durationWithinTolerance(a.durationMs, b.durationMs)) {
            return true;
        }
        ParsedFilename pA = parseFilename(a.fileName);
        ParsedFilename pB = parseFilename(b.fileName);
        return (pA.numberedCopy || pB.numberedCopy)
                && !pA.baseName.isEmpty()
                && pA.baseName.equalsIgnoreCase(pB.baseName)
                && a.folderName.equalsIgnoreCase(b.folderName);
    }

    private static boolean hasConflictingIds(List<AudioCandidate> bucket) {
        Set<String> isrcs = new HashSet<>();
        for (AudioCandidate item : bucket) {
            if (!item.isrc.isEmpty()) isrcs.add(item.isrc);
        }
        return isrcs.size() > 1;
    }

    private static String bestField(List<AudioCandidate> sorted, boolean title) {
        for (AudioCandidate item : sorted) {
            String value = title ? item.title : item.artist;
            if (!value.isEmpty()) return value;
        }
        return title ? sorted.get(0).fileName : "";
    }

    private static int find(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) parent[rb] = ra;
    }
}
