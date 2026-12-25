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

package com.music.spotui.dj

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.Lang
import com.music.spotui.update.ShownError
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/** One track proposed for an AI playlist, with where it came from and why it was chosen. */
data class AiPick(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val cover: String,
    val durationMs: Int,
    val explicit: Boolean,
    /** True when the track comes from the listener's own library or listening history. */
    val familiar: Boolean,
    val reason: String,
) {
    internal val lead: String get() = DjTrack.leadOf(artist)
}

/** A generated playlist ready for review: its proposed name, description and tracks. */
data class AiPlaylistDraft(
    val request: String,
    val name: String,
    val description: String,
    val picks: List<AiPick>,
    /** True when a connected AI model planned the list; false for the library-only fallback. */
    val usedAi: Boolean,
    /** A short notice for the listener, for example when fewer tracks than requested were found. */
    val note: String,
)

/** What the builder knows about the listener, shown before generation so the source is clear. */
data class AiTasteSnapshot(
    val plays: Int,
    val likedSongs: Int,
    val recentArtists: List<String>,
    val aiReady: Boolean,
    /** Covers of the listener's most played and recently liked tracks, most relevant first. */
    val covers: List<String> = emptyList(),
)

/** How much of an AI playlist comes from the listener's own songs. */
enum class AiMix {
    /** Read from the request: favourites, discovery or a balance. */
    AUTO,
    /** Mostly the listener's own songs. */
    FAVOURITES,
    /** About half familiar and half new. */
    BALANCED,
    /** Mostly songs the listener has not played. */
    DISCOVER,
}

/**
 * Builds personal playlists from a written request. The listener's taste model from the DJ
 * (listening history with completions and skips, liked songs, time of day, related artists and
 * known audio features) and a sample of their library are given to the connected AI model, which
 * chooses familiar tracks, proposes new ones and sets the order. Proposed tracks are matched to the
 * catalog by title and artist, and any shortfall is filled from the catalog's recommendations for
 * the chosen tracks, ranked by the same taste model.
 */
object AiPlaylistBuilder {
    private const val TAG = "AiPlaylist"
    const val DEFAULT_COUNT = 25
    const val MAX_COUNT = 50
    private const val LIBRARY_LINES = 170

    private val ACCENTS = Regex("\\p{M}")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val BRACKETS = Regex("\\s*[(\\[].*?[)\\]]\\s*")
    private val COUNT = Regex("\\b(\\d{1,3})\\s*(?:songs|tracks|bangers|tunes)\\b", RegexOption.IGNORE_CASE)
    private val HOURS = Regex("\\b(\\d{1,2}(?:\\.\\d)?)\\s*(?:hours?|hrs?|h)\\b", RegexOption.IGNORE_CASE)
    private val AN_HOUR = Regex("\\ban? hour\\b", RegexOption.IGNORE_CASE)
    private val MINUTES = Regex("\\b(\\d{2,3})\\s*(?:minutes?|mins?)\\b", RegexOption.IGNORE_CASE)
    private val VERSION_WORDS = listOf(
        "live", "remix", "sped up", "slowed", "reverb", "acoustic", "karaoke", "instrumental",
        "cover", "nightcore", "8d", "demo", "edit", "mix", "version", "remaster",
    )

    /** Track count requested in [request]: an explicit number, or a duration at about 3.8 minutes a song. */
    @JvmStatic
    fun count(request: String): Int {
        COUNT.find(request)?.let { return it.groupValues[1].toInt().coerceIn(1, MAX_COUNT) }
        HOURS.find(request)?.let { return (it.groupValues[1].toDouble() * 16).toInt().coerceIn(5, MAX_COUNT) }
        if (AN_HOUR.containsMatchIn(request)) return 16
        MINUTES.find(request)?.let { return (it.groupValues[1].toInt() / 3.8).toInt().coerceIn(5, MAX_COUNT) }
        return DEFAULT_COUNT
    }

    /** Lowercase text without accents or punctuation, for comparing titles and artist names. */
    @JvmStatic
    fun matchKey(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKD).lowercase(Locale.ROOT)
            .replace(ACCENTS, "").replace(NON_WORD, " ").trim()

    /** The title without a trailing bracket or dash suffix such as "(feat. X)" or "- 2011 Remaster". */
    internal fun baseTitle(title: String): String =
        matchKey(title.replace(BRACKETS, " ").substringBefore(" - "))

    private fun versionWords(title: String): Set<String> {
        val key = " ${matchKey(title)} "
        return VERSION_WORDS.filter { key.contains(" $it ") }.toSet()
    }

    /**
     * The candidate that is the requested recording: same title and the requested artist among its
     * performers. A candidate whose title names a version (live, remix, sped up) the request does
     * not name is not accepted.
     */
    @JvmStatic
    fun match(title: String, artist: String, candidates: List<DjTrack>): DjTrack? {
        val key = matchKey(title)
        val base = baseTitle(title)
        val performer = matchKey(artist)
        val wanted = versionWords(title)
        fun byArtist(c: DjTrack) = performer == matchKey(c.artist) ||
            c.artists().any { matchKey(it) == performer } ||
            matchKey(c.artist).contains(performer) && performer.length >= 4
        candidates.firstOrNull { it.usable() && key == matchKey(it.title) && byArtist(it) }?.let { return it }
        return candidates.firstOrNull {
            it.usable() && base.isNotEmpty() && base == baseTitle(it.title) && byArtist(it) &&
                (versionWords(it.title) - wanted).isEmpty()
        }
    }

    // ── Taste snapshot ─────────────────────────────────────────────────

    private suspend fun taste(context: Context): DjTaste? = withContext(Dispatchers.IO) {
        DjEngine.get(context).tasteForPlaylist(8000)
    }

    private suspend fun liked(context: Context): List<DjTrack> = withContext(Dispatchers.IO) {
        withTimeoutOrNull(20_000) { DjSource.liked(context) }.orEmpty()
    }

    /** Listening totals and recent favourite artists for the generation screen. */
    suspend fun snapshot(context: Context): AiTasteSnapshot {
        val app = context.applicationContext
        val taste = taste(app)
        val likedCount = taste?.liked?.size?.takeIf { it > 0 } ?: liked(app).size
        val recent = taste?.topArtists(true, 4)?.takeIf { it.isNotEmpty() } ?: taste?.topArtists(false, 4).orEmpty()
        val covers = LinkedHashSet<String>()
        taste?.topTracks(true, 12)?.forEach { taste.catalog?.get(it.key)?.cover?.takeIf { c -> c.isNotBlank() }?.let(covers::add) }
        taste?.topTracks(false, 12)?.forEach { taste.catalog?.get(it.key)?.cover?.takeIf { c -> c.isNotBlank() }?.let(covers::add) }
        if (covers.size < 7) liked(app).take(30).forEach { if (it.cover.isNotBlank()) covers += it.cover }
        return AiTasteSnapshot(
            plays = taste?.totalPlays ?: 0,
            likedSongs = likedCount,
            recentArtists = recent.map { it.display.ifBlank { it.key } }.filter { it.isNotBlank() },
            aiReady = DjLlm(DjSettings(app)).usable(),
            covers = covers.take(9),
        )
    }

    // ── Generation ─────────────────────────────────────────────────────

    private class LibraryEntry(val track: DjTrack, val reason: String)

    /**
     * The listener's own tracks offered to the model: songs on repeat, long-time favourites, then
     * recently liked songs and an even sample across older liked songs, so requests for throwbacks
     * have material too.
     */
    private fun libraryEntries(taste: DjTaste?, liked: List<DjTrack>): List<LibraryEntry> {
        val out = LinkedHashMap<String, LibraryEntry>()
        fun add(track: DjTrack?, reason: String) {
            if (track == null || !track.usable() || out.containsKey(track.sid) || out.size >= LIBRARY_LINES) return
            if (taste?.banned(track.sid) == true) return
            out[track.sid] = LibraryEntry(track, reason)
        }
        taste?.topTracks(true, 30)?.forEach { add(taste.catalog?.get(it.key), "On repeat lately") }
        taste?.topTracks(false, 70)?.forEach { add(taste.catalog?.get(it.key), "One of your most played") }
        liked.take(50).forEach { add(it, "Recently liked") }
        val older = liked.drop(50)
        if (older.isNotEmpty()) {
            val room = (LIBRARY_LINES - out.size).coerceAtLeast(0)
            val step = (older.size.toDouble() / room.coerceAtLeast(1)).coerceAtLeast(1.0)
            var i = 0.0
            while (i < older.size && out.size < LIBRARY_LINES) {
                add(older[i.toInt()], "From your Liked Songs")
                i += step
            }
        }
        return out.values.toList()
    }

    private fun libraryLine(index: Int, entry: LibraryEntry, taste: DjTaste?, engine: DjEngine): String {
        val t = entry.track
        val sb = StringBuilder("L").append(index).append(". ").append(t.title).append(" — ").append(t.artist)
        val details = mutableListOf<String>()
        engine.featuresOf(t.sid)?.takeIf { it.conf > 0.2f }?.let { f ->
            if (f.year > 0) details += f.year.toString()
            if (f.tags.isNotEmpty()) details += f.tags.take(3).joinToString("/")
            details += "energy ${(f.v[DjFeatures.ENERGY] * 100).toInt()}"
        }
        taste?.track(t.sid)?.let { s ->
            if (s.plays > 0) details += "${s.plays} plays"
            if (s.skips > s.completes && s.plays >= 3) details += "often skipped"
        }
        if (taste?.liked?.contains(t.sid) == true) details += "liked"
        if (details.isNotEmpty()) sb.append(" [").append(details.joinToString("; ")).append(']')
        return sb.toString()
    }

    private const val PLAN_SYSTEM =
        "You are Spotishit's playlist curator. You build one playlist for one specific listener. You receive their " +
            "listening profile, a numbered list of songs from their own library (L-numbers, with play counts, likes and " +
            "known style details), a numbered list of catalog songs they have not played that are related to their taste " +
            "and the request (N-numbers), and their request.\n" +
            "How to build it:\n" +
            "1. Work out the intent: the activity (workout, running, studying, sleep, party, driving, cooking...), mood, " +
            "energy curve, era, genres, named artists, vocals or instrumental, and how familiar it should feel.\n" +
            "2. Ground it in this listener's taste. Prefer the artists, genres and eras they love. Use their library songs " +
            "where they genuinely fit the request. For new songs, choose tracks close to their taste that they are unlikely " +
            "to have heard, unless the request asks for something outside it.\n" +
            "3. Unless the request says otherwise, at most 40 percent may come from their library list and the rest must be " +
            "songs that are not in that list. Requests " +
            "for favourites, songs on repeat or songs they love mean mostly library songs; requests to discover or for new " +
            "music mean mostly new songs.\n" +
            "4. Leave out artists and songs marked as often skipped unless asked. At most 2 songs per artist unless the " +
            "request is about that artist. Never put two songs by the same artist next to each other.\n" +
            "5. For new songs, choose from the N list first: those songs are confirmed to exist. Write a title and artist " +
            "yourself only for widely known songs you are certain exist, with the exact official title and primary artist. " +
            "Never invent songs or guess titles for small artists. Do not pick live versions, remixes or sped-up edits unless " +
            "requested.\n" +
            "6. Order for the activity: workouts warm up, build to a peak and cool down at the end; focus and sleep stay " +
            "steady or wind down; parties keep climbing; drives flow by tempo.\n" +
            "Reply with JSON only: {\"name\":\"catchy playlist title, at most 4 words, no emoji, not a copy of the request\"," +
            "\"description\":\"one short sentence for the playlist page\",\"tracks\":[{\"lib\":L-number} or " +
            "{\"new\":N-number,\"why\":\"at most 6 words\"} or " +
            "{\"title\":\"...\",\"artist\":\"...\",\"why\":\"at most 6 words\"}] in listening order,\"seeds\":[L-numbers " +
            "of library songs closest to the target sound]}."

    private class Planned(
        val libIndex: Int,
        val title: String,
        val artist: String,
        val why: String,
        val candidate: AiPick? = null,
    )

    /**
     * Catalog songs related to the request and the listener's taste that they have not played,
     * offered to the model so its new picks are songs that exist. Seeds are library songs whose
     * title, artist or known style matches the request words, the songs they play most lately and,
     * when revising, the current draft; a catalog search for the request adds songs by artists the
     * listener has not played yet.
     */
    private suspend fun candidates(
        app: Context,
        request: String,
        library: List<LibraryEntry>,
        previous: AiPlaylistDraft?,
        taste: DjTaste?,
        settings: DjSettings,
        engine: DjEngine,
    ): List<AiPick> = coroutineScope {
        val words = matchKey(request).split(' ').filter { it.length >= 3 }.toSet()
        val hits = library.map { e ->
            val f = engine.featuresOf(e.track.sid)
            val text = matchKey(listOfNotNull(e.track.title, e.track.artist, f?.tags?.joinToString(" ")).joinToString(" "))
            e.track to words.count { text.contains(it) }
        }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        val seeds = (previous?.picks.orEmpty().take(3).map { it.toTrack() } + hits.take(5) + library.take(4).map { it.track })
            .distinctBy { it.sid }.take(7)
        val searched = async(Dispatchers.IO) {
            withTimeoutOrNull(15_000) { DjSource.search(app, request) }.orEmpty()
                .filter { it.usable() && taste?.familiar(it.sid) != true }
                .map { it.toPick(false, "Matches your request") }
        }
        val related = similar(seeds, emptyList(), taste, settings, 80, newOnly = true, perArtistLimit = 3)
        (searched.await().take(15) + related).distinctBy { it.id }.take(90)
    }

    /**
     * Generates a draft for [request]. When [previous] and [feedback] are given, the model revises
     * the previous draft according to the feedback. [progress] receives short status lines.
     * [length] overrides the track count read from the request, and [mix] sets how much comes from
     * the listener's own songs.
     */
    suspend fun build(
        context: Context,
        request: String,
        previous: AiPlaylistDraft? = null,
        feedback: String? = null,
        length: Int? = null,
        mix: AiMix = AiMix.AUTO,
        progress: (String) -> Unit = {},
    ): AiPlaylistDraft {
        val app = context.applicationContext
        if (!SpotifyTokenProvider.ensureToken(app)) throw ShownError(Lang.t("Sign in to Spotify"))
        val target = length?.coerceIn(5, MAX_COUNT) ?: count(request + " " + feedback.orEmpty())
        val engine = DjEngine.get(app)
        val settings = DjSettings(app)
        progress("Reading your listening")
        val taste = taste(app)
        val liked = liked(app)
        val library = libraryEntries(taste, liked)
        val llm = DjLlm(settings)
        return if (llm.usable()) {
            buildWithModel(app, llm, settings, engine, taste, library, request, previous, feedback, target, mix, progress)
        } else {
            buildWithoutModel(app, settings, taste, library, request, target, progress)
        }
    }

    private suspend fun buildWithModel(
        app: Context,
        llm: DjLlm,
        settings: DjSettings,
        engine: DjEngine,
        taste: DjTaste?,
        library: List<LibraryEntry>,
        request: String,
        previous: AiPlaylistDraft?,
        feedback: String?,
        target: Int,
        mix: AiMix,
        progress: (String) -> Unit,
    ): AiPlaylistDraft {
        progress("Gathering songs you might like")
        val pool = candidates(app, request + " " + feedback.orEmpty(), library, previous, taste, settings, engine)
        progress("Planning the playlist")
        val ask = (target * 1.45).toInt().coerceAtLeast(target + 4)
        val user = StringBuilder()
        user.append("Request: ").append(request.trim()).append('\n')
        user.append("Track count: ").append(target).append(". List about ").append(ask)
            .append(" tracks so a few that cannot be found can be dropped.\n")
        if (!settings.explicitOk()) user.append("Clean versions only, no explicit songs.\n")
        when (mix) {
            AiMix.FAVOURITES -> user.append("Mix: mostly songs from their library, with only a few new ones that fit.\n")
            AiMix.BALANCED -> user.append("Mix: about half from their library and half new songs.\n")
            AiMix.DISCOVER -> user.append("Mix: songs they have not heard; at most 3 from their library.\n")
            AiMix.AUTO -> Unit
        }
        user.append("\nListener profile:\n").append(taste?.summary(null) ?: "No listening history yet.\n")
        user.append("\nTheir library:\n")
        library.forEachIndexed { i, e -> user.append(libraryLine(i, e, taste, engine)).append('\n') }
        if (pool.isNotEmpty()) {
            user.append("\nSongs they have not played (N list):\n")
            pool.forEachIndexed { i, p ->
                user.append('N').append(i).append(". ").append(p.title).append(" — ").append(p.artist)
                engine.featuresOf(p.id)?.takeIf { it.conf > 0.2f && it.tags.isNotEmpty() }?.let {
                    user.append(" [").append(it.tags.take(3).joinToString("/")).append(']')
                }
                if (p.reason.isNotBlank()) user.append(" (").append(p.reason.lowercase(Locale.ROOT)).append(')')
                user.append('\n')
            }
        }
        if (previous != null && !feedback.isNullOrBlank()) {
            user.append("\nCurrent draft \"").append(previous.name).append("\":\n")
            previous.picks.forEach { user.append("- ").append(it.title).append(" — ").append(it.artist).append('\n') }
            user.append("Revise it with this feedback, keeping what still fits: ").append(feedback.trim()).append('\n')
        }
        val reply = withContext(Dispatchers.IO) {
            llm.chat(llm.model, PLAN_SYSTEM, user.toString(), true, (ask * 42 + 400).coerceAtMost(4096), 0.7, 75_000)
        }
        val plan = DjLlm.json(reply)
        val planned = parsePlan(plan.optJSONArray("tracks"), library.size, pool)
        if (planned.isEmpty()) throw ShownError(Lang.t("The AI reply had no songs. Try rewording the request."))

        progress("Finding the songs")
        val resolved = resolve(app, planned, library, taste, settings)
        Log.d(TAG, "plan: ${planned.count { it.libIndex >= 0 }} library + ${planned.count { it.libIndex < 0 }} new proposed, " +
            "${resolved.count { it.familiar }} familiar + ${resolved.count { !it.familiar }} new resolved")

        // Keep the familiar share the request implies; the model tends to lean on the library.
        val maxFamiliar = familiarLimit(request + " " + feedback.orEmpty(), target, mix)
        val kept = mutableListOf<AiPick>()
        val spare = mutableListOf<AiPick>()
        var familiarCount = 0
        for (pick in resolved) {
            if (pick.familiar && familiarCount >= maxFamiliar) {
                spare += pick
                continue
            }
            if (pick.familiar) familiarCount++
            kept += pick
        }
        var picks = kept.take(target)

        if (picks.size < target) {
            progress("Adding new songs like these")
            val seedIdx = plan.optJSONArray("seeds").ints().filter { it in library.indices }
            val seeds = (seedIdx.map { library[it].track } + picks.map { it.toTrack() }).distinctBy { it.sid }.take(5)
            val fresh = similar(seeds, picks + spare, taste, settings, target - picks.size, newOnly = true)
            picks = interleave(picks, fresh)
        }
        if (picks.size < target) picks = picks + spare.take(target - picks.size)
        progress("Sequencing")
        val ordered = spaceArtists(picks.take(target))
        val name = DjTrack.clean(plan.optString("name")).take(100).ifBlank { fallbackName(request) }
        val description = DjTrack.clean(plan.optString("description")).take(300)
        val note = when {
            ordered.isEmpty() -> throw ShownError(Lang.t("None of the suggested songs were found. Try naming a few artists."))
            ordered.size < target -> "Found ${ordered.size} of $target songs."
            else -> ""
        }
        return AiPlaylistDraft(request, name, description, ordered, usedAi = true, note = note)
    }

    private fun parsePlan(items: JSONArray?, librarySize: Int, pool: List<AiPick> = emptyList()): List<Planned> {
        val out = mutableListOf<Planned>()
        val seen = HashSet<String>()
        for (i in 0 until (items?.length() ?: 0)) {
            val o = items?.optJSONObject(i) ?: continue
            val lib = when (val raw = o.opt("lib")) {
                is Number -> raw.toInt()
                is String -> raw.trim().removePrefix("L").removePrefix("l").toIntOrNull() ?: -1
                else -> -1
            }
            if (lib in 0 until librarySize) {
                if (seen.add("L$lib")) out += Planned(lib, "", "", "")
                continue
            }
            val fresh = when (val raw = o.opt("new")) {
                is Number -> raw.toInt()
                is String -> raw.trim().removePrefix("N").removePrefix("n").toIntOrNull() ?: -1
                else -> -1
            }
            if (fresh in pool.indices) {
                val pick = pool[fresh]
                val why = DjTrack.clean(o.optString("why")).take(60)
                if (seen.add("N$fresh")) out += Planned(-1, pick.title, pick.artist, why, pick.copy(reason = why.ifBlank { pick.reason }))
                continue
            }
            val title = DjTrack.clean(o.optString("title")).take(120)
            val artist = DjTrack.clean(o.optString("artist")).take(100)
            if (title.isEmpty() || artist.isEmpty()) continue
            if (seen.add(matchKey(title) + "|" + matchKey(artist))) {
                out += Planned(-1, title, artist, DjTrack.clean(o.optString("why")).take(60))
            }
        }
        return out
    }

    private suspend fun resolve(
        app: Context,
        planned: List<Planned>,
        library: List<LibraryEntry>,
        taste: DjTaste?,
        settings: DjSettings,
    ): List<AiPick> = coroutineScope {
        val gate = Semaphore(4)
        val skipped = taste?.skipProne(8)?.map { it.key }?.toSet().orEmpty()
        val results = planned.map { p ->
            async(Dispatchers.IO) {
                if (p.libIndex >= 0) {
                    val e = library[p.libIndex]
                    e.track.toPick(familiar = true, reason = e.reason)
                } else if (p.candidate != null) {
                    p.candidate
                } else {
                    val found = gate.withPermit { find(app, p.title, p.artist) } ?: return@async null
                    val known = taste?.familiar(found.sid) == true
                    if (!known && found.lead() in skipped) return@async null
                    found.toPick(familiar = known, reason = p.why.ifBlank { if (known) "From your listening" else "New for you" })
                }
            }
        }.awaitAll()
        val ids = HashSet<String>()
        val perArtist = HashMap<String, Int>()
        results.filterNotNull().filter { pick ->
            (settings.explicitOk() || !pick.explicit) &&
                taste?.banned(pick.id) != true &&
                ids.add(pick.id) &&
                (perArtist.merge(pick.lead, 1, Int::plus) ?: 0) <= 3
        }
    }

    /**
     * Looks a proposed song up in the catalog. The title and artist together are searched first;
     * when that finds no matching recording, the title without its bracketed suffix and then the
     * title alone are searched, still requiring the proposed artist among the performers.
     */
    private suspend fun find(app: Context, title: String, artist: String): DjTrack? {
        val base = title.replace(BRACKETS, " ").substringBefore(" - ").trim()
        val leadArtist = artist.split(Regex(",|&| feat\\.? | ft\\.? | x ", RegexOption.IGNORE_CASE)).first().trim()
        val queries = linkedSetOf("$title $artist", "$base $leadArtist", base)
        for (query in queries) {
            if (query.isBlank()) continue
            val results = withTimeoutOrNull(15_000) { DjSource.search(app, query) }.orEmpty()
            match(title, artist, results)?.let { return it }
            if (leadArtist != artist) match(title, leadArtist, results)?.let { return it }
        }
        Log.d(TAG, "no catalog match for \"$title\" by $artist")
        return null
    }

    private val ASKS_FAMILIAR = Regex(
        "\\b(my favou?rites?|favou?rites?|on repeat|library|liked|throwbacks?|songs i|i love|i know|classics)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val ASKS_NEW = Regex(
        "\\b(new|discover|discovery|haven'?t heard|never heard|fresh|unknown|underground|hidden gems?)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** The most familiar tracks allowed: all for requests about the listener's own songs, few for discovery. */
    internal fun familiarLimit(request: String, target: Int, mix: AiMix = AiMix.AUTO): Int {
        when (mix) {
            AiMix.FAVOURITES -> return target
            AiMix.BALANCED -> return Math.ceil(target * 0.5).toInt()
            AiMix.DISCOVER -> return (target * 0.12).toInt().coerceAtLeast(1)
            AiMix.AUTO -> Unit
        }
        val familiar = ASKS_FAMILIAR.containsMatchIn(request)
        val fresh = ASKS_NEW.containsMatchIn(request)
        return when {
            familiar && !fresh -> target
            fresh && !familiar -> (target * 0.15).toInt()
            else -> Math.ceil(target * 0.45).toInt()
        }
    }

    /** Spreads [extra] evenly through [base] so added songs follow the planned energy curve. */
    internal fun interleave(base: List<AiPick>, extra: List<AiPick>): List<AiPick> {
        if (extra.isEmpty()) return base
        if (base.isEmpty()) return extra
        val out = ArrayList<AiPick>(base.size + extra.size)
        val step = (base.size + extra.size).toDouble() / extra.size
        var nextExtra = step / 2
        var b = 0
        var e = 0
        while (b < base.size || e < extra.size) {
            if (e < extra.size && (out.size >= nextExtra || b >= base.size)) {
                out += extra[e++]
                nextExtra += step
            } else {
                out += base[b++]
            }
        }
        return out
    }

    /** Tracks the catalog recommends next to [seeds], ranked by the listener's taste model. */
    private suspend fun similar(
        seeds: List<DjTrack>,
        have: List<AiPick>,
        taste: DjTaste?,
        settings: DjSettings,
        needed: Int,
        newOnly: Boolean = false,
        perArtistLimit: Int = 2,
    ): List<AiPick> = coroutineScope {
        if (needed <= 0 || seeds.isEmpty()) return@coroutineScope emptyList()
        val lists = seeds.map { seed ->
            async(Dispatchers.IO) {
                seed to (withTimeoutOrNull(12_000) { Spotify.recommendedTracks(seed.sid).getOrNull() }.orEmpty())
            }
        }.awaitAll()
        val taken = have.map { it.id }.toHashSet()
        // Another version of a song already chosen (sped up, slowed, remix) is not added again.
        val takenTitles = have.map { baseTitle(it.title) }.toHashSet()
        val perArtist = HashMap<String, Int>()
        have.forEach { perArtist.merge(it.lead, 1, Int::plus) }
        data class Scored(val pick: AiPick, val score: Double)
        val scored = mutableListOf<Scored>()
        lists.forEachIndexed { seedRank, (seed, tracks) ->
            tracks.forEachIndexed { i, t ->
                val track = t.toDjTrack() ?: return@forEachIndexed
                if (track.sid in taken || taste?.banned(track.sid) == true) return@forEachIndexed
                if (!settings.explicitOk() && track.explicit) return@forEachIndexed
                val lead = track.lead()
                val score = 1.0 / (1 + i) * 0.6 + 0.15 / (1 + seedRank) +
                    (taste?.artistAffinity(lead) ?: 0.0) * 0.5 + (taste?.discoveryScore(lead) ?: 0.0) * 0.4 -
                    (taste?.fatigue(track.sid, lead) ?: 0.0) * 0.2
                val known = taste?.familiar(track.sid) == true
                if (newOnly && known) return@forEachIndexed
                scored +=Scored(track.toPick(known, Lang.format("Similar to {}", seed.title)), score)
            }
        }
        val out = mutableListOf<AiPick>()
        for (s in scored.sortedByDescending { it.score }) {
            if (out.size >= needed) break
            if (!taken.add(s.pick.id)) continue
            if ((perArtist[s.pick.lead] ?: 0) >= perArtistLimit) continue
            if (!takenTitles.add(baseTitle(s.pick.title)) && versionWords(s.pick.title).isNotEmpty()) continue
            perArtist.merge(s.pick.lead, 1, Int::plus)
            out += s.pick
        }
        out
    }

    /** Library-only playlist when no AI model is connected: tracks whose known styles match the request words. */
    private suspend fun buildWithoutModel(
        app: Context,
        settings: DjSettings,
        taste: DjTaste?,
        library: List<LibraryEntry>,
        request: String,
        target: Int,
        progress: (String) -> Unit,
    ): AiPlaylistDraft {
        progress("Matching your library")
        val engine = DjEngine.get(app)
        val words = matchKey(request).split(' ').filter { it.length >= 3 }.toSet()
        val fromLibrary = library.map { e ->
            val f = engine.featuresOf(e.track.sid)
            val text = matchKey(listOfNotNull(e.track.title, e.track.artist, f?.tags?.joinToString(" ")).joinToString(" "))
            val hits = words.count { text.contains(it) }
            e to hits + (taste?.trackAffinity(e.track.sid) ?: 0.0) * 0.3
        }.filter { it.second >= 1.0 }.sortedByDescending { it.second }.take((target * 0.5).toInt().coerceAtLeast(3))
            .map { (e, _) -> e.track.toPick(true, e.reason) }
        progress("Searching the catalog")
        val searched = withContext(Dispatchers.IO) { DjSource.search(app, request) }
            .filter { it.usable() && (settings.explicitOk() || !it.explicit) }
            .map { it.toPick(taste?.familiar(it.sid) == true, "Matches your request") }
        val picks = (fromLibrary + searched).distinctBy { it.id }.toMutableList()
        if (picks.size < target) {
            progress("Filling gaps from similar songs")
            picks += similar(picks.take(4).map { it.toTrack() }, picks, taste, settings, target - picks.size)
        }
        val ordered = spaceArtists(picks.take(target))
        if (ordered.isEmpty()) throw ShownError(Lang.t("Nothing matched that request. Connect an AI model in DJ settings for smarter playlists."))
        return AiPlaylistDraft(
            request, fallbackName(request), "", ordered, usedAi = false,
            note = Lang.t("No AI model is connected, so this list comes from your library and catalog search."),
        )
    }

    // ── Saving ─────────────────────────────────────────────────────────

    /** Creates a playlist named [name] with [trackIds] in the listener's library and returns its id. */
    suspend fun save(context: Context, name: String, description: String, trackIds: List<String>): Result<String> =
        runCatching {
            val app = context.applicationContext
            if (!SpotifyTokenProvider.ensureToken(app)) throw ShownError(Lang.t("Sign in to Spotify"))
            val playlist = Spotify.createPlaylist(name).getOrThrow()
            if (playlist.id.isBlank()) error("The playlist could not be created.")
            for (chunk in trackIds.chunked(100)) {
                Spotify.addTracksToPlaylist(playlist.id, chunk.map { "spotify:track:$it" }).onFailure { failure ->
                    // Each further try creates a playlist again; the incomplete one is not kept beside it.
                    Spotify.removePlaylist(playlist.id)
                    throw failure
                }
            }
            if (description.isNotBlank()) {
                Spotify.editPlaylistAttributes(playlist.id, newDescription = description)
                    .onFailure { Log.w(TAG, "description not saved: ${it.message}") }
            }
            playlist.id
        }

    // ── Helpers ────────────────────────────────────────────────────────

    /** Reorders [picks] so no two songs by the same lead artist play back to back where avoidable. */
    internal fun spaceArtists(picks: List<AiPick>): List<AiPick> {
        val rest = picks.toMutableList()
        val out = mutableListOf<AiPick>()
        while (rest.isNotEmpty()) {
            val previous = out.lastOrNull()?.lead
            val index = rest.indexOfFirst { it.lead != previous }.takeIf { it >= 0 } ?: 0
            out += rest.removeAt(index)
        }
        return out
    }

    private fun fallbackName(request: String): String {
        val words = request.trim().replace(Regex("\\s+"), " ").split(' ').take(4)
        return words.joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.getDefault()) } }.take(60)
            .ifBlank { "My AI playlist" }
    }

    private fun JSONArray?.ints(): List<Int> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i ->
            when (val v = opt(i)) {
                is Number -> v.toInt()
                is String -> v.trim().removePrefix("L").toIntOrNull()
                else -> null
            }
        }
    }

    /** Playable rows for [picks], in the form the player and its queue use. */
    fun songsOf(picks: List<AiPick>): List<com.music.spotui.data.entity.SongsModel> = picks.map { pick ->
        com.music.spotui.data.entity.SongsModel(
            id = "track:${pick.id}".hashCode() and 0x7fffffff,
            title = pick.title.take(128),
            album = pick.album,
            singer = pick.artist,
            coverUri = pick.cover,
            url = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(pick.id, pick.title, pick.artist),
            spotifyTrackId = pick.id,
            explicit = pick.explicit,
            durationMs = pick.durationMs,
        )
    }

    private fun DjTrack.toPick(familiar: Boolean, reason: String) =
        AiPick(sid, title, artist, album, cover, durMs, explicit, familiar, reason)

    private fun AiPick.toTrack() = DjTrack(id, title, artist, album, cover, durationMs, explicit)

    private fun SpotifyTrack.toDjTrack(): DjTrack? {
        if (id.isBlank() || name.isBlank()) return null
        val cover = album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty()
        return DjTrack(id, name, artists.joinToString(", ") { it.name }, album?.name.orEmpty(), cover, durationMs, explicit)
            .takeIf { it.usable() }
    }
}
