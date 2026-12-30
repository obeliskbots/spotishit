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

package com.music.spotui.youtube

import android.content.Context
import android.util.Log
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint.WatchEndpointMusicSupportedConfigs.WatchEndpointMusicConfig.Companion.MUSIC_VIDEO_TYPE_ATV
import com.metrolist.innertube.models.WatchEndpoint.WatchEndpointMusicSupportedConfigs.WatchEndpointMusicConfig.Companion.MUSIC_VIDEO_TYPE_OMV
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.match.Spelling
import com.music.spotui.plugin.host.match.VersionWords
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.log10
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Finds the YouTube uploads that carry a catalog track, through the built-in YouTube Music
 * search.
 *
 * Two kinds of upload are looked for, each with its own search and only when a feature asks:
 *  - the song upload ([Kind.SONG], YouTube Music's audio-only "song" version), whose timeline is
 *    the recording's own, so a position on it is a position on the track. Best Part reads its
 *    replay curve.
 *  - the music video, which "Switch to video" plays: an official video or another one that the
 *    track's artists uploaded themselves.
 *
 * A candidate must be by the track's artists, share the title's words and be the same version of
 * the song (see [RecordingIdentity] and [VersionWords]). Names and titles may be spelled
 * differently or in another script (see [Spelling]). Song uploads must also be within
 * [SONG_LENGTH_SLACK_MS] of the track's length. A music video may run longer, because many add an
 * intro or an outro. A track without a song upload can still be heard or measured on a video of
 * its length, also one that somebody else uploaded when it names the lead artist. An equal title
 * and length do not replace the artist: other people's versions of a song often have both.
 *
 * Answers are kept on the phone: a match for 30 days, a miss for 3 days. A failed request is not
 * kept, so a lookup made offline is made again later.
 */
object YouTubeTrackMatch {
    private const val TAG = "SpotishitYouTube"

    /** A song upload must be this close to the track's length. */
    const val SONG_LENGTH_SLACK_MS = 3_000L

    /** A song upload whose title only sounds like the track's must be this close to its length. */
    private const val SPELLING_LENGTH_SLACK_MS = 2_000L

    /** A song upload under a translated title must be this close to the track's length. */
    private const val TRANSLATION_LENGTH_SLACK_MS = 1_500L

    /** What a title that is spelled differently adds to a score, of 1 for the same words. */
    private const val SPELLING_TITLE_SCORE = 0.8

    /** A video may be this much shorter than the track (an edit that drops an outro). */
    private const val VIDEO_SHORTER_MS = 30_000L

    /** A video may be this much longer than the track (an added intro, skit or outro). */
    private const val VIDEO_LONGER_MS = 180_000L

    /** An official video may be this much longer than the track when it is a short film around it. */
    private const val FILM_LONGER_MS = 600_000L

    /** An official video of a long track may be a short edit, but not shorter than this. */
    private const val SHORTEST_VIDEO_MS = 60_000L

    /** The lowest score a candidate needs to count as the track. */
    private const val MIN_SCORE = 0.62

    /** The least a video's title must match, which leaves out "Numb" for "Numb / Encore". */
    private const val MIN_VIDEO_TITLE = 0.7

    private const val SEARCH_TIMEOUT_MS = 8_000L
    private const val FILE_NAME = "youtube-matches.json"
    private const val MAX_KEPT = 600

    /** Counts changes of the matching rules. Answers kept under other rules are looked up again. */
    private const val RULES = 4
    private const val KEY_RULES = "rules"
    private const val FOUND_TTL_MS = 30L * 24 * 3600 * 1000
    private const val MISS_TTL_MS = 3L * 24 * 3600 * 1000

    /** The catalog track being looked for. */
    data class Target(val trackId: String, val title: String, val artist: String, val durationMs: Long)

    enum class Kind { SONG, OFFICIAL_VIDEO, OTHER_VIDEO }

    /** One YouTube upload: its video ID, title, artist names, length and kind. */
    data class Candidate(
        val videoId: String,
        val title: String,
        val artists: List<String>,
        val durationMs: Long,
        val kind: Kind,
        /** The channels of [artists] that YouTube Music names, the lead artist's first. */
        val artistIds: List<String> = emptyList(),
        val views: Long? = null,
    )

    private class Stored(val candidate: Candidate?, val at: Long)

    /** What a lookup is for, with the start of the key its answer is kept under. */
    private enum class Wanted(val key: String) { SONG("song:"), VIDEO("video:"), VIDEO_OF_SAME_LENGTH("copy:") }

    private val lock = Mutex()
    private var file: File? = null
    private val stored = ConcurrentHashMap<String, Stored>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Lookups under way by key, so callers that want the same upload share one. Guarded by itself. */
    private val running = HashMap<String, Deferred<Candidate?>>()

    /** What is known about [target]'s music video without asking: null when not looked up yet. */
    fun knownVideo(target: Target): Result<Candidate?>? = known(Wanted.VIDEO.key + target.trackId)

    /** What is known about [target]'s song upload without asking: null when not looked up yet. */
    fun knownSong(target: Target): Result<Candidate?>? = known(Wanted.SONG.key + target.trackId)

    /** What is known about [target]'s [recording] without asking: null when a lookup is still needed. */
    fun knownRecording(target: Target): Result<Candidate?>? {
        val song = knownSong(target) ?: return null
        return if (song.getOrNull() != null) song else known(Wanted.VIDEO_OF_SAME_LENGTH.key + target.trackId)
    }

    /** The song upload of [target], or null when YouTube Music has none that matches. */
    suspend fun song(context: Context, target: Target): Candidate? = find(context, target, Wanted.SONG)

    /** The music video of [target], or null when YouTube Music has none that matches. */
    suspend fun video(context: Context, target: Target): Candidate? = find(context, target, Wanted.VIDEO)

    /** A video of [target] that runs as long as the track, by the artist or a copy of the recording by anybody. */
    suspend fun videoOfSameLength(context: Context, target: Target): Candidate? =
        find(context, target, Wanted.VIDEO_OF_SAME_LENGTH)

    /**
     * An upload that sounds like [target] from start to end: its song upload or, for a track that
     * is on YouTube as a video only, a video of the track's length. Null when there is neither.
     */
    suspend fun recording(context: Context, target: Target): Candidate? =
        song(context, target) ?: videoOfSameLength(context, target)

    private fun known(key: String): Result<Candidate?>? {
        val kept = stored[key] ?: return null
        if (!isFresh(kept.candidate != null, kept.at, System.currentTimeMillis())) return null
        return Result.success(kept.candidate)
    }

    /** Whether an answer kept at [at] still counts at [now]. One from the future was kept under a wrong date. */
    internal fun isFresh(found: Boolean, at: Long, now: Long): Boolean =
        now - at in 0..(if (found) FOUND_TTL_MS else MISS_TTL_MS)

    private suspend fun find(context: Context, target: Target, wanted: Wanted): Candidate? {
        if (target.trackId.isBlank() || target.title.isBlank()) return null
        ensureLoaded(context)
        val key = wanted.key + target.trackId
        val lookup = synchronized(running) {
            known(key)?.let { return it.getOrNull() }
            running.getOrPut(key) {
                scope.async {
                    try {
                        if (wanted == Wanted.VIDEO) lookUpVideo(context, target, key) else lookUp(target, wanted, key)
                    } finally {
                        synchronized(running) { running.remove(key) }
                    }
                }
            }
        }
        return lookup.await()
    }

    /** Looks up the song upload of [target], or a video of its length. */
    private suspend fun lookUp(target: Target, wanted: Wanted, key: String): Candidate? {
        val video = wanted != Wanted.SONG
        val found = search(target, searchText(target), video) ?: return null
        val best = found.mapNotNull { candidate -> score(target, candidate, video)?.let { candidate to it } }
            .maxByOrNull { it.second }
            ?.first
        keep(target, wanted, key, best, found.size)
        return best
    }

    /**
     * Looks up the music video of [target]. The plain search often lists only other people's
     * uploads, and naming the official video in the search brings the artist's own, so both are
     * asked, together with the song upload.
     */
    private suspend fun lookUpVideo(context: Context, target: Target, key: String): Candidate? = coroutineScope {
        val query = searchText(target)
        val song = async { song(context, target) }
        val searches = listOf(query, "$query official music video").map { async { search(target, it, video = true) } }.awaitAll()
        val named = song.await() ?: search(target, query, video = false)?.let { translated(target, it) }
        val best = pickVideo(target, searches.filterNotNull().flatten(), named)
        // An answer that lacks a search or the song upload is used, but looked up again next time.
        if (searches.all { it != null } && knownSong(target) != null) {
            keep(target, Wanted.VIDEO, key, best, searches.sumOf { it?.size ?: 0 })
        }
        best
    }

    /** The uploads YouTube Music lists for [query], or null when the request failed. */
    private suspend fun search(target: Target, query: String, video: Boolean): List<Candidate>? {
        com.music.spotui.net.YouTubeSession.prepare()
        val filter = if (video) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG
        return withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            try {
                YouTube.search(query, filter).getOrThrow().items.filterIsInstance<SongItem>().map { it.toCandidate(video) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "YouTube search failed for ${target.trackId}: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    private suspend fun keep(target: Target, wanted: Wanted, key: String, best: Candidate?, of: Int) {
        Log.i(TAG, "${wanted.name} match for ${target.trackId}: ${best?.videoId ?: "none"} of $of")
        stored[key] = Stored(best, System.currentTimeMillis())
        if (stored.size > MAX_KEPT) {
            stored.entries.sortedBy { it.value.at }.take(stored.size - MAX_KEPT)
                .forEach { stored.remove(it.key, it.value) }
        }
        save()
    }

    /** The search text for [target]: its title without featured artists, and its lead artist. */
    internal fun searchText(target: Target): String {
        val title = withoutFeatures(target.title)
        return "$title ${leadArtist(target.artist)}".trim()
    }

    /** The first artist of a catalog artist line such as "A, B & C feat. D". */
    internal fun leadArtist(artist: String): String = artistNames(artist).firstOrNull() ?: artist.trim()

    /** The names in a catalog artist line. */
    private fun artistNames(artist: String): List<String> =
        artist.split(ARTIST_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }

    /** A search result as a candidate; a result without a type takes the kind that was searched for. */
    private fun SongItem.toCandidate(video: Boolean): Candidate = Candidate(
        videoId = id,
        title = title,
        artists = artists.map { it.name },
        artistIds = artists.mapNotNull { it.id },
        views = views,
        durationMs = (duration ?: 0) * 1000L,
        kind = when (musicVideoType) {
            MUSIC_VIDEO_TYPE_ATV -> Kind.SONG
            MUSIC_VIDEO_TYPE_OMV -> Kind.OFFICIAL_VIDEO
            null -> if (video) Kind.OTHER_VIDEO else Kind.SONG
            else -> Kind.OTHER_VIDEO
        },
    )

    /**
     * How well [candidate] matches [target] as the same recording, from 0 to about 1.2, or null
     * when it is not the track at all: its song upload or, with [video], a video of the track's
     * length by anybody. Pure, for unit tests.
     */
    internal fun score(target: Target, candidate: Candidate, video: Boolean): Double? {
        if (video == (candidate.kind == Kind.SONG)) return null
        // The length comes first, because it settles most candidates and costs the least.
        val lengthScore = when {
            target.durationMs <= 0 || candidate.durationMs <= 0 -> if (video) return null else 0.5
            !isWithin(SONG_LENGTH_SLACK_MS, target, candidate) -> return null
            else -> 1.0 - abs(candidate.durationMs - target.durationMs).toDouble() / if (video) VIDEO_LONGER_MS else SONG_LENGTH_SLACK_MS * 2
        }
        val credits = Credits(target, candidate)
        if (credits.lead.isEmpty() || (!credits.byArtist && !isCopy(candidate, credits.lead))) return null
        if (isAnotherVersion(target, candidate.title, candidate.artists)) return null
        val titleScore = titleScore(target.title, candidate, credits, isWithin(SPELLING_LENGTH_SLACK_MS, target, candidate)) ?: return null

        // Of two versions by the same composer, the one that credits the track's other artists too is the track.
        val artistScore = if (credits.byArtist) 0.5 + 0.5 * credits.share else 0.6
        val said = words(candidate.title)
        val kindBonus = when (candidate.kind) {
            Kind.OFFICIAL_VIDEO -> 0.2
            Kind.OTHER_VIDEO -> if ("official" in said) 0.05 else -0.1
            Kind.SONG -> 0.0
        }
        val lyricPenalty = if (video && LYRIC_WORDS.any { it in said }) 0.15 else 0.0
        // Between equal uploads, prefer the one that names the track's language, or none when the track names none.
        val languagePenalty = if (VersionWords.languages(target.title) != VersionWords.languages(candidate.title)) 0.01 else 0.0
        val total = titleScore * 0.6 + lengthScore * 0.25 + artistScore * 0.15 + kindBonus - lyricPenalty - languagePenalty
        return total.takeIf { it >= MIN_SCORE }
    }

    /** The music video of [target] among [found], or null when none of them is it. Pure, for unit tests. */
    internal fun pickVideo(target: Target, found: List<Candidate>, song: Candidate?): Candidate? =
        found.distinctBy { it.videoId }
            .mapNotNull { candidate -> videoScore(target, candidate, song)?.let { candidate to it } }
            .maxByOrNull { it.second }
            ?.first

    /**
     * How likely [candidate] is the music video of [target], or null when it is not one by the
     * track's artists. [song] is the track's song upload when it is known: it carries the
     * artists' channels, which tell an artist from a channel that only has the same name, and the
     * title YouTube Music uses, which may be a translation of the catalog's.
     */
    internal fun videoScore(target: Target, candidate: Candidate, song: Candidate?): Double? {
        if (candidate.kind == Kind.SONG) return null
        val title = candidate.title.replace(VIDEO_CUT, " ")
        val said = words(title)
        if (STILL_WORDS.any { it in said } && "video" !in said) return null
        if (OTHER_FOOTAGE.containsMatchIn(title) && !OTHER_FOOTAGE.containsMatchIn(target.title)) return null

        val credits = Credits(target, candidate)
        val channels = song?.artistIds.orEmpty()
        if (channels.isNotEmpty() && candidate.artistIds.isNotEmpty()) {
            if (candidate.artistIds.none { it in channels }) return null
            if (!credits.byArtist && channels.first() !in candidate.artistIds) return null
        } else if (!credits.byArtist) {
            return null
        }
        if (isAnotherVersion(target, title, if (credits.byArtist) candidate.artists else listOf(target.artist))) return null
        // The original must not stand in for a re-recording or for a version with a guest.
        val entry = RecordingIdentity.Recording(title, candidate.artists)
        if (RecordingIdentity.missing(RecordingIdentity.Recording(target.title, listOf(target.artist)), entry, oneName = true) != null) return null
        val named = listOfNotNull(target.title, song?.title)
            .mapNotNull { titleScore(it, candidate, credits, spelling = true) }.maxOrNull()
            ?.takeIf { it >= MIN_VIDEO_TITLE } ?: return null

        val official = candidate.kind == Kind.OFFICIAL_VIDEO
        val lengthPenalty = if (target.durationMs <= 0 || candidate.durationMs <= 0) 0.1 else {
            val longer = candidate.durationMs - target.durationMs
            val shorter = maxOf(VIDEO_SHORTER_MS, target.durationMs / 10)
            when {
                longer in -shorter..VIDEO_LONGER_MS -> 0.1 * abs(longer) / VIDEO_LONGER_MS
                // An official video may be a short edit of a long track, or a short film around it.
                official && longer <= FILM_LONGER_MS &&
                    candidate.durationMs >= maxOf(SHORTEST_VIDEO_MS, target.durationMs * 45 / 100) -> 0.25
                else -> return null
            }
        }
        // The video everybody knows has the most views by far, so they weigh the most.
        val views = candidate.views?.let { log10(it + 1.0) / 10 } ?: 0.5
        val calledVideo = if ("video" in said || "mv" in said || "official" in said) 0.1 else 0.0
        val lyricPenalty = if (LYRIC_WORDS.any { it in said }) 0.15 else 0.0
        return named * 0.3 + views + (if (official) 0.1 else 0.0) + calledVideo - lyricPenalty - lengthPenalty
    }

    /**
     * The song upload that lists [target] under a title in another script, as "Spring Day" for a
     * Korean title: the first result of the search [found], by the same artist and just as long.
     * It is only used to recognise a video by that title, never as the track itself.
     */
    internal fun translated(target: Target, found: List<Candidate>): Candidate? = found.firstOrNull()?.takeIf {
        it.kind == Kind.SONG && isWithin(TRANSLATION_LENGTH_SLACK_MS, target, it) && Credits(target, it).byArtist &&
            scripts(target.title).none { script -> script in scripts(it.title) }
    }

    private fun scripts(text: String): Set<Character.UnicodeScript> =
        text.filter { it.isLetter() }.mapTo(HashSet()) { Character.UnicodeScript.of(it.code) }

    /** Who a [candidate] credits, compared with the artists of a [target]. */
    private class Credits(target: Target, candidate: Candidate) {
        private val leadArtist = leadArtist(target.artist)
        private val names = artistNames(target.artist)
        private val strangers = candidate.artists.filter { name -> (names + target.artist).none { RecordingIdentity.isSameName(it, name) } }

        /** The words of the first artist's name. */
        val lead = words(leadArtist)

        /** A film song in another language often shares its composer, but not the singer credited first. */
        val byArtist = candidate.artists.any { RecordingIdentity.isSameName(leadArtist, it) } ||
            (candidate.artists.isNotEmpty() && strangers.isEmpty())

        /** How much of all credited names both have, up to 1. */
        val share = (candidate.artists.size - strangers.size).toDouble() / maxOf(names.size, candidate.artists.size, 1)
    }

    /**
     * Whether [title] of an upload by [performers] marks another version than [target], or an
     * upload that is something other than the track unless the track says so too.
     */
    private fun isAnotherVersion(target: Target, title: String, performers: List<String>): Boolean {
        val artists = artistNames(target.artist) + target.artist
        if (VersionWords.compare(target.title, title, artists).differ) return true
        val wanted = RecordingIdentity.Recording(target.title, artists)
        if (RecordingIdentity.mismatch(wanted, RecordingIdentity.Recording(title, performers)) != null) return true
        val said = words(title)
        return OTHER_UPLOADS.any { it in said && it !in words(target.title) }
    }

    /**
     * How well the title of [candidate] matches [title], from 0.6 to 1, or null when it is another
     * one. A title that only sounds alike counts for the artist's own uploads when [spelling] allows it.
     */
    private fun titleScore(title: String, candidate: Candidate, credits: Credits, spelling: Boolean): Double? {
        val given = stripArtistPrefix(cleanTitle(candidate.title), credits.lead)
        val wantedWords = words(baseTitle(title))
        val givenWords = words(baseTitle(given))
        if (wantedWords.isEmpty() || givenWords.isEmpty()) return null
        val shared = wantedWords.intersect(givenWords).size.toDouble()
        val same = shared / wantedWords.size * 0.7 + shared / givenWords.size * 0.3
        val alike = same < SPELLING_TITLE_SCORE && credits.byArtist && spelling &&
            Spelling.isSameTitle(withoutFeatures(title), withoutFeatures(given))
        return if (alike) SPELLING_TITLE_SCORE else same.takeIf { it >= 0.6 }
    }

    /**
     * Whether [candidate], uploaded by somebody other than the artist, can be a copy of the
     * recording. Its title or uploader must carry the words of the [lead] artist's name.
     */
    private fun isCopy(candidate: Candidate, lead: Set<String>): Boolean {
        if (candidate.kind == Kind.SONG) return false
        if (!words(candidate.artists.joinToString(" ") + " " + candidate.title).containsAll(lead)) return false
        // A channel that names itself after covers, karaoke or the like uploads its own versions.
        return (VersionWords.of(candidate.artists.joinToString(" ")) - VersionWords.CUTS).isEmpty()
    }

    /** Whether both lengths are known and differ by at most [slackMs]. */
    private fun isWithin(slackMs: Long, target: Target, candidate: Candidate): Boolean =
        target.durationMs > 0 && candidate.durationMs > 0 && abs(candidate.durationMs - target.durationMs) <= slackMs

    /** [title] without upload decorations such as "(Official Video)" or "[4K]". */
    internal fun cleanTitle(title: String): String {
        var out = title
        for (pattern in DECORATIONS) out = out.replace(pattern, " ")
        return out.replace(SPACES, " ").trim()
    }

    /** [title] without a leading "Artist - " part. */
    private fun stripArtistPrefix(title: String, lead: Set<String>): String {
        val dash = title.indexOf(" - ")
        if (dash <= 0) return title
        val left = words(title.substring(0, dash))
        return if (left.containsAll(lead) || lead.containsAll(left)) title.substring(dash + 3) else title
    }

    /** [title] without featured artists, bracketed parts and version suffixes after " - ". */
    private fun baseTitle(title: String): String =
        withoutFeatures(title)
            .replace(BRACKETS, " ")
            .substringBefore(" - ")
            .replace(SPACES, " ")
            .trim()

    /** The lower-case words of [text], accents removed. */
    internal fun words(text: String): Set<String> {
        val plain = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(ACCENTS, "")
        return plain.split(NON_WORD).filter { it.isNotBlank() }.toSet()
    }

    /** [title] without its featured artists: "(feat. X)", "[with X]" or a trailing "feat. X". */
    internal fun withoutFeatures(title: String): String =
        title.replace(BRACKETED_FEATURE, " ")
            .replace(TRAILING_FEATURE, " ")
            .replace(SPACES, " ")
            .trim()

    private val BRACKETS = Regex("\\([^)]*\\)|\\[[^]]*]")
    private val SPACES = Regex("\\s+")
    private val ACCENTS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val ARTIST_SEPARATOR = Regex(",|&| x | feat\\.? | ft\\.? | with ", RegexOption.IGNORE_CASE)
    private val BRACKETED_FEATURE = Regex("[(\\[]\\s*(feat|ft|featuring|with)\\.?\\s[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val TRAILING_FEATURE = Regex("\\s(feat|ft|featuring)\\.?\\s.*$", RegexOption.IGNORE_CASE)

    /** Upload types that are never the track itself unless its own title says so. */
    private val OTHER_UPLOADS = listOf(
        "reaction", "tutorial", "lesson", "loop", "hour", "hours", "teaser", "trailer", "snippet", "extended",
        "piano", "guitar", "drum", "drums", "sheet",
    )

    /** Words of a video that shows the lyrics. */
    private val LYRIC_WORDS = listOf("lyric", "lyrics", "letra", "가사", "歌詞", "歌词")

    /** Words of an upload that shows a still picture. */
    private val STILL_WORDS = listOf("audio")

    /** What an artist also uploads about a song: neither its video nor its recording. */
    private val OTHER_FOOTAGE = Regex(
        "\\b(making of|behind the scenes|commentary|interview|preview|vlog|shorts?|rehearsal|dance practice|out now)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** A cut of the video, which says nothing about the recording: "(Extended Video Version)". */
    private val VIDEO_CUT = Regex("[(\\[][^)\\]]*video\\s+(version|edit)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)

    private val DECORATIONS = listOf(
        Regex("[(\\[]\\s*official\\s*(music\\s*)?(video|audio|visuali[sz]er|lyric video|hd video)?\\s*[)\\]]", RegexOption.IGNORE_CASE),
        Regex("[(\\[]\\s*(music\\s*video|video\\s*oficial|lyric\\s*video|lyrics?|visuali[sz]er|audio|hd|hq|4k|mv|m/v)\\s*[)\\]]", RegexOption.IGNORE_CASE),
        Regex("\\|.*$"),
    )

    // ── Disk ────────────────────────────────────────────────────────────────

    private suspend fun ensureLoaded(context: Context) = lock.withLock {
        if (file != null) return@withLock
        val target = File(context.applicationContext.filesDir, FILE_NAME)
        file = target
        withContext(Dispatchers.IO) {
            if (!target.isFile) return@withContext
            runCatching {
                val root = JSONObject(target.readText())
                if (root.optInt(KEY_RULES) != RULES) return@runCatching
                for (key in root.keys()) {
                    val entry = root.optJSONObject(key) ?: continue
                    val id = entry.optString("id")
                    val candidate = if (id.isBlank()) null else Candidate(
                        videoId = id,
                        title = entry.optString("title"),
                        artists = entry.optString("artists").split('\n').filter { it.isNotBlank() },
                        artistIds = entry.optString("channels").split('\n').filter { it.isNotBlank() },
                        durationMs = entry.optLong("duration"),
                        kind = runCatching { Kind.valueOf(entry.optString("kind")) }.getOrDefault(Kind.OTHER_VIDEO),
                    )
                    stored[key] = Stored(candidate, entry.optLong("at"))
                }
            }.onFailure {
                Log.w(TAG, "Discarding unreadable YouTube match file", it)
                target.delete()
            }
        }
    }

    private suspend fun save() = lock.withLock {
        val target = file ?: return@withLock
        withContext(Dispatchers.IO) {
            runCatching {
                val root = JSONObject().put(KEY_RULES, RULES)
                stored.entries.sortedByDescending { it.value.at }.take(MAX_KEPT).forEach { (key, kept) ->
                    val c = kept.candidate
                    root.put(key, JSONObject().apply {
                        put("id", c?.videoId.orEmpty())
                        put("title", c?.title.orEmpty())
                        put("artists", c?.artists?.joinToString("\n").orEmpty())
                        put("channels", c?.artistIds?.joinToString("\n").orEmpty())
                        put("duration", c?.durationMs ?: 0L)
                        put("kind", c?.kind?.name.orEmpty())
                        put("at", kept.at)
                    })
                }
                val temp = File(target.parentFile, "$FILE_NAME.tmp")
                temp.writeText(root.toString())
                if (!temp.renameTo(target)) {
                    target.delete()
                    temp.renameTo(target)
                }
            }.onFailure { Log.w(TAG, "Could not write YouTube match file", it) }
        }
    }
}
