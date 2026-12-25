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
package com.music.spotui.preview

import java.util.Calendar
import java.util.Random
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/** One song of the Previews feed, with the lane that proposed it. */
data class ReelItem(
    /** The Spotify track id. */
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val cover: String,
    val durationMs: Int,
    val explicit: Boolean,
    /** The key of the lane that proposed the song (see [LaneKind]). */
    val lane: String = "",
    /** Why the song is in the feed, shown on its card. */
    val reason: String = "",
    /** The song's position in its source, from 1 (first) towards 0. */
    val rank: Float = 0.5f,
) {
    /** The first credited artist in comparable form. */
    val lead: String = PreviewMatch.leadArtist(artist)

    /** Every credited artist in comparable form. */
    val artists: List<String> = ARTIST_SPLIT.split(artist).map { PreviewMatch.words(it) }.filter { it.isNotEmpty() }.distinct()

    /** Title and lead artist without version notes, so two versions of one song are told apart from two songs. */
    val titleKey: String = PreviewMatch.core(title) + "|" + lead

    /** The song id the player and the like store use for this track. */
    val songId: Int get() = "track:$id".hashCode() and 0x7fffffff

    /** The kind of lane that proposed the song. */
    val kind: LaneKind get() = LaneKind.of(lane)

    companion object {
        private val ARTIST_SPLIT = Regex("""\s*(?:,|&|;|/|\sfeat\.?\s|\sft\.?\s|\sx\s|\sX\s)\s*""")

        /** True when [id] has the form of a Spotify track id. */
        fun validId(id: String): Boolean = id.length == 22 && id.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }
    }
}

/** Where the songs of a lane come from. The prior is the Beta prior of the lane's bandit arm. */
enum class LaneKind(val code: String, val priorA: Double, val priorB: Double) {
    /** Recommendations for the song that was playing when the feed opened. */
    PLAYING("p", 2.0, 1.5),

    /** Recommendations for a song the listener liked in the feed. */
    FEED_LIKE("r", 3.0, 1.0),

    /** Recommendations for a song the listener plays a lot lately. */
    REPEAT("o", 2.2, 1.4),

    /** Recommendations for a long-time favourite. */
    FAVOURITE("f", 1.8, 1.6),

    /** Recommendations for a song from Liked Songs. */
    LIKED("l", 2.0, 1.5),

    /** Recommendations for a song the listener listened to closely in the feed. */
    LISTENED("c", 2.0, 1.4),

    /** Songs the listening model gathered that are new to the listener. */
    DISCOVER("d", 1.7, 1.6),

    /** Songs like the one that the feed was opened for. */
    ALIKE("a", 3.0, 1.0),

    /** Recommendations for one of those songs, for when they have been shown. */
    FURTHER("n", 1.5, 2.0),

    /** Songs from a genre's playlists. */
    GENRE("g", 1.0, 2.0);

    companion object {
        /** The kind of the lane [key] (its code before the colon). */
        fun of(key: String): LaneKind {
            val code = key.substringBefore(':', "")
            return entries.firstOrNull { it.code == code } ?: DISCOVER
        }
    }
}

/** A genre the feed can explore: its name on screen and the catalogue search that finds its playlists. */
data class ReelGenre(val name: String, val query: String) {
    /** The genre's key in arms and lane keys. */
    val key: String get() = query.lowercase()

    companion object {
        /** The genres the feed explores, the Browse categories and a few more. */
        val ALL = listOf(
            ReelGenre("Pop", "Pop"),
            ReelGenre("Hip-Hop", "Hip hop"),
            ReelGenre("Rock", "Rock"),
            ReelGenre("Latin", "Latin"),
            ReelGenre("Country", "Country"),
            ReelGenre("R&B", "R&B"),
            ReelGenre("K-Pop", "K-pop"),
            ReelGenre("Indie", "Indie"),
            ReelGenre("Dance", "Electronic dance"),
            ReelGenre("Metal", "Metal"),
            ReelGenre("Chill", "Chill"),
            ReelGenre("Jazz", "Jazz"),
            ReelGenre("Soul", "Soul"),
            ReelGenre("Afrobeats", "Afrobeats"),
            ReelGenre("Punk", "Punk"),
            ReelGenre("Folk", "Folk acoustic"),
            ReelGenre("Alternative", "Alternative"),
            ReelGenre("Lo-fi", "Lofi beats"),
            ReelGenre("House", "House music"),
            ReelGenre("Reggaeton", "Reggaeton"),
            ReelGenre("Funk", "Funk"),
            ReelGenre("Classical", "Classical"),
            ReelGenre("Blues", "Blues"),
            ReelGenre("Anime", "Anime"),
            ReelGenre("J-Pop", "J-pop"),
            ReelGenre("Bollywood", "Bollywood"),
            ReelGenre("Throwbacks", "Throwback hits"),
            ReelGenre("Top hits", "Top hits"),
        )

        /** The genre with [key], if it is known. */
        fun byKey(key: String): ReelGenre? = ALL.firstOrNull { it.key == key }
    }
}

/**
 * What the listening model knows about the listener, read by the ranker. The default answers
 * nothing, so the feed works before the model has loaded or when there is no history.
 */
interface ReelTaste {
    /** Affinity for the lead artist of [artist], from -1 (avoided) to 1 (loved). */
    fun artistAffinity(artist: String): Double = 0.0

    /** How close [artist] sits to the listener's favourite artists in the artist graph, from 0 to 1. */
    fun discovery(artist: String): Double = 0.0

    /** True when the listener has played or liked the lead artist of [artist]. */
    fun knownArtist(artist: String): Boolean = false

    /** True when the listener turned the track [id] down. */
    fun banned(id: String): Boolean = false

    /** Style tags the listening model holds for the track [id]. */
    fun tags(id: String): List<String> = emptyList()

    /** False when explicit songs are to be left out. */
    fun explicitOk(): Boolean = true

    /** The answer when nothing is known. */
    object None : ReelTaste
}

/** A source of songs for the feed and the songs it has proposed that were not shown yet. */
class ReelLane(val key: String, val label: String, val genre: String = "") {
    /** Songs waiting to be shown, in the source's order. */
    val pending = ArrayDeque<ReelItem>()

    /** Songs this lane put into the feed. */
    var served = 0

    /** True when the lane will not get more songs. */
    var exhausted = false

    val kind: LaneKind get() = LaneKind.of(key)
}

/**
 * The ranker of the Previews feed. It keeps the lanes of candidate songs, picks the next song
 * for the feed and learns from what the listener does with each song.
 *
 * Each pick combines three parts:
 *  - an engagement prediction from an online logistic regression ([FtrlModel]) over hashed
 *    features (lead and featured artists, genre, genre by time of day, lane kind, familiarity,
 *    position in the source, style tags), with the listening model's prior as offset: artist
 *    affinity and closeness in the artist graph, plus this session's artist and genre scores;
 *  - a Thompson sample of the lane's arm ([BetaArms]), which balances lanes that work now
 *    against lanes with little evidence;
 *  - a diversity penalty in the manner of Maximal Marginal Relevance (Carbonell and Goldstein,
 *    1998) against the last songs shown, with a hard cooldown for the same lead artist and no
 *    second version of a song already shown.
 *
 * Songs already shown in an earlier session (the seen set), saved to Liked Songs, turned down, or
 * explicit when explicit songs are off are never offered. When [ReelBoredom] reports that the
 * listener scrolls without finding anything, the feed explores another genre for a few songs.
 * Everything here runs on one thread and is deterministic for a given [random].
 */
class ReelEngine(
    private val random: Random,
    var taste: ReelTaste = ReelTaste.None,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
) {
    val model = FtrlModel()
    val laneArms = BetaArms(capacity = 96, discount = 0.98)
    val genreArms = BetaArms(capacity = 64, discount = 0.995)
    val artists = SessionAffinity(decay = 0.93)
    val genres = SessionAffinity(decay = 0.96)
    val pace = SkipPace()
    val boredom = ReelBoredom()
    var goals = ReelGoals()

    private val lanes = LinkedHashMap<String, ReelLane>()
    private val seen = LinkedHashMap<String, Long>()
    private val served = HashSet<String>()
    private val servedTitles = HashSet<String>()
    private val feed = ArrayList<ReelItem>()
    private val explored = ArrayDeque<String>()

    /** Tracks in Liked Songs or liked in the feed; never offered. */
    val liked = HashSet<String>()

    /** Tracks turned down in the feed; never offered again. */
    val rejected = HashSet<String>()

    /** Songs liked in the feed, newest last, kept as seeds for later sessions. */
    val likedSeeds = ArrayDeque<ReelItem>()

    /** True once the listener has seen how to move between songs. */
    var hintShown = false

    /** The exploration in progress, if any. */
    var exploring: Exploration? = null
        private set

    /** The last exploration whose songs were all chosen, kept until they are shown, see [takeBackFrom]. */
    private var finishedExploration: Exploration? = null

    /** A genre being explored: the lane it uses and how many more songs it gets. */
    class Exploration(val genre: ReelGenre, val lane: String, var left: Int, val reason: ExploreReason) {
        /** The first song of the exploration, for the moment it shows up on screen. */
        var first: String = ""
    }

    /** The feed so far, in order. */
    val items: List<ReelItem> get() = feed

    /** The lane with [key], if it exists. */
    fun lane(key: String): ReelLane? = lanes[key]

    /** Every lane, oldest first. */
    fun lanes(): Collection<ReelLane> = lanes.values

    /** Adds [lane] unless one with its key exists, and returns the lane that is kept. */
    fun addLane(lane: ReelLane): ReelLane {
        lanes[lane.key]?.let { return it }
        lanes[lane.key] = lane
        val kind = lane.kind
        laneArms.ensure(lane.key, kind.priorA, kind.priorB)
        if (lane.genre.isNotEmpty()) genreArms.ensure(lane.genre, 1.0, 1.5)
        return lane
    }

    /** Adds [songs] to the lane [key] in their order, leaving out songs the feed must not offer. */
    fun offer(key: String, songs: List<ReelItem>): Int {
        val lane = lanes[key] ?: return 0
        val inLane = lane.pending.mapTo(HashSet()) { it.id }
        val n = songs.size.coerceAtLeast(1)
        var added = 0
        songs.forEachIndexed { i, song ->
            if (!eligible(song) || !inLane.add(song.id)) return@forEachIndexed
            lane.pending.addLast(song.copy(lane = key, reason = lane.label, rank = (1f - i.toFloat() / n).coerceIn(0f, 1f)))
            added++
        }
        return added
    }

    /** True when [song] may still be offered. */
    fun eligible(song: ReelItem): Boolean =
        ReelItem.validId(song.id) && song.title.isNotBlank() &&
            song.id !in served && song.id !in seen && song.id !in liked && song.id !in rejected &&
            song.titleKey !in servedTitles && !taste.banned(song.id) && (taste.explicitOk() || !song.explicit)

    /** The number of songs waiting in all lanes that may still be offered. */
    fun pendingCount(): Int = lanes.values.sumOf { lane -> lane.pending.count { eligible(it) } }

    /** Marks [id] as seen, so later sessions do not offer it again. */
    fun markSeen(id: String) {
        seen.remove(id)
        seen[id] = clock()
        while (seen.size > MAX_SEEN) seen.remove(seen.keys.first())
    }

    /** True when [id] was shown in this or an earlier session. */
    fun wasSeen(id: String): Boolean = id in seen

    /** Restores the feed of an earlier session that is being resumed. */
    fun restoreFeed(songs: List<ReelItem>) {
        songs.forEach { song ->
            if (song.id in served) return@forEach
            feed += song
            served += song.id
            servedTitles += song.titleKey
        }
    }

    /** Empties the feed, for example before it shows another tag's songs. */
    fun clearFeed() {
        feed.clear()
        served.clear()
        servedTitles.clear()
    }

    /**
     * Takes back every song from [index] on, so it can be chosen again with what was learned
     * since; the songs return to the front of their lanes. Returns how many were taken back.
     */
    fun takeBackFrom(index: Int): Int {
        if (index >= feed.size) return 0
        val tail = feed.subList(index.coerceAtLeast(0), feed.size).toList()
        feed.subList(index.coerceAtLeast(0), feed.size).clear()
        for (song in tail.asReversed()) {
            served -= song.id
            servedTitles -= song.titleKey
            lanes[song.lane]?.pending?.addFirst(song)
        }
        // An exploration whose songs were taken back gets them again, even when all were chosen already.
        val e = exploring ?: finishedExploration?.takeIf { f -> tail.any { it.lane == f.lane } }
        if (e != null) {
            e.left += tail.count { it.lane == e.lane }
            if (tail.any { it.id == e.first }) e.first = ""
            if (e.left > 0) {
                exploring = e
                finishedExploration = null
            }
        }
        return tail.size
    }

    /** Puts [song] into the feed at [index] (for example the song the player moved on to). */
    fun insert(index: Int, song: ReelItem) {
        if (song.id in served) return
        feed.add(index.coerceIn(0, feed.size), song)
        served += song.id
        servedTitles += song.titleKey
    }

    /** Removes the song [id] from the feed (for example when it has no clip) and returns its old index. */
    fun remove(id: String): Int {
        val index = feed.indexOfFirst { it.id == id }
        if (index >= 0) feed.removeAt(index)
        return index
    }

    /**
     * Picks the next song, adds it to the feed and returns it, or returns null when no lane holds
     * a song that may be offered.
     */
    fun next(): ReelItem? {
        val explore = exploring
        var pool = candidates(explore?.lane)
        if (pool.isEmpty() && explore != null) {
            // The explored lane has no songs left, so the exploration ends with this song.
            explore.left = 0
            pool = candidates(null)
        }
        if (pool.isEmpty()) return null
        val recent = feed.takeLast(RECENT)
        val samples = HashMap<String, Double>()
        fun laneSample(key: String) = samples.getOrPut(key) { laneArms.sample(key, random) }
        val scored = pool.map { song -> song to score(song, laneSample(song.lane), recent) }
        val choice = choose(scored, recent, strict = true) ?: choose(scored, recent, strict = false)
            ?: scored.maxByOrNull { it.second }?.first ?: return null
        lanes[choice.lane]?.let { lane ->
            lane.pending.remove(choice)
            lane.served++
        }
        feed += choice
        served += choice.id
        servedTitles += choice.titleKey
        if (explore != null) {
            if (choice.lane == explore.lane) {
                if (explore.first.isEmpty()) explore.first = choice.id
                explore.left--
            }
            if (explore.left <= 0) {
                exploring = null
                finishedExploration = explore
            }
        }
        return choice
    }

    /** Up to [PER_LANE] songs from the front of each lane (or only from [onlyLane]) that may be offered. */
    private fun candidates(onlyLane: String?): List<ReelItem> {
        val out = ArrayList<ReelItem>()
        for (lane in lanes.values) {
            if (onlyLane != null && lane.key != onlyLane) continue
            // Songs that can no longer be offered are dropped from the front as they are met.
            val it = lane.pending.iterator()
            var taken = 0
            while (it.hasNext() && taken < PER_LANE) {
                val song = it.next()
                if (!eligible(song)) {
                    it.remove()
                    continue
                }
                out += song
                taken++
            }
        }
        return out
    }

    /**
     * The best scored song that passes the artist rules; [strict] also applies the longer
     * cooldowns and limits how many places in a row one lane fills ([LANE_RUN], or
     * [LANE_RUN_GOOD] for a lane the listener engages with), so one lane cannot take over the feed.
     */
    private fun choose(scored: List<Pair<ReelItem, Double>>, recent: List<ReelItem>, strict: Boolean): ReelItem? {
        val cooldown = if (strict) ARTIST_COOLDOWN else 2
        val recentLeads = recent.takeLast(cooldown).map { it.lead }.toHashSet()
        val lastArtists = recent.takeLast(if (strict) 2 else 1).flatMap { it.artists }.toHashSet()
        val window = feed.takeLast(ARTIST_WINDOW)
        val runLane = recent.lastOrNull()?.lane?.takeIf { lane ->
            val run = recent.asReversed().takeWhile { it.lane == lane }.size
            // A lane counts as engaging once views back it up, or at once when a like in the feed started it.
            val proven = laneArms.evidence(lane) >= 1.0 || LaneKind.of(lane) == LaneKind.FEED_LIKE
            run >= if (proven && laneArms.mean(lane) >= GOOD_LANE) LANE_RUN_GOOD else LANE_RUN
        }
        return scored.asSequence()
            .filter { (song, _) -> song.lead !in recentLeads && song.lead !in lastArtists }
            .filter { (song, _) ->
                if (!strict) return@filter true
                if (runLane != null && song.lane == runLane) return@filter false
                val count = window.count { it.lead == song.lead }
                count < if (artists[song.lead] > 0.5) 3 else 2
            }
            .maxByOrNull { it.second }?.first
    }

    /** The score of [song]: predicted engagement, the lane's sample and the diversity penalty. */
    internal fun score(song: ReelItem, laneSample: Double, recent: List<ReelItem>): Double {
        val p = model.predict(features(song), prior(song))
        return 0.6 * p + 0.4 * laneSample - 0.35 * similarity(song, recent)
    }

    /** The predicted engagement for [song], from 0 to 1. */
    fun predict(song: ReelItem): Double = model.predict(features(song), prior(song))

    /** The genre of [song]: the genre of its lane, or empty when it is not known. */
    fun genreOf(song: ReelItem): String = lanes[song.lane]?.genre?.takeIf { it.isNotEmpty() }
        ?: if (song.kind == LaneKind.GENRE) song.lane.substringAfter(':') else ""

    /** The hashed features of [song] for the regression. */
    internal fun features(song: ReelItem): FtrlModel.Features {
        val f = FtrlModel.Features(20).add("bias")
        f.add("a:" + song.lead)
        song.artists.forEach { if (it != song.lead) f.add("x:$it", 0.5) }
        val genre = genreOf(song)
        if (genre.isNotEmpty()) {
            f.add("g:$genre")
            f.add("gp:$genre:${partOfDay()}", 0.5)
        }
        val kind = song.kind.code
        val known = taste.knownArtist(song.artist)
        f.add("k:$kind")
        f.add("kf:$kind:${if (known) 1 else 0}")
        f.add("l:${song.lane}", 0.5)
        f.add("r:${(song.rank * 4).toInt().coerceIn(0, 3)}", 0.5)
        if (song.explicit) f.add("e", 0.5)
        taste.tags(song.id).take(3).forEach { f.add("t:$it", 0.6) }
        return f
    }

    /** The prior margin of [song] from the listening model and this session. */
    internal fun prior(song: ReelItem): Double {
        val known = taste.knownArtist(song.artist)
        var v = 1.0 * taste.artistAffinity(song.artist)
        v += 0.7 * taste.discovery(song.artist) * (if (known) 0.4 else 1.0)
        v += 0.5 * (song.rank - 0.5)
        v += 1.6 * artists[song.lead]
        song.artists.forEach { if (it != song.lead) v += 0.5 * artists[it] }
        val genre = genreOf(song)
        if (genre.isNotEmpty()) v += 0.8 * genres[genre]
        return v
    }

    /** How much [song] repeats the recent songs (0 for nothing in common, 1 for the same artist just before). */
    internal fun similarity(song: ReelItem, recent: List<ReelItem>): Double {
        var worst = 0.0
        val genre = genreOf(song)
        recent.forEachIndexed { index, other ->
            val distance = recent.size - index
            var sim = 0.0
            if (other.lead == song.lead) sim = 1.0
            else if (other.artists.any { it in song.artists }) sim = 0.6
            if (song.album.isNotEmpty() && other.album == song.album) sim = max(sim, 0.5)
            if (other.lane == song.lane) sim = max(sim, 0.3)
            if (genre.isNotEmpty() && genreOf(other) == genre) sim = max(sim, 0.12)
            worst = max(worst, sim * (1.0 - 0.08 * (distance - 1)))
        }
        return worst
    }

    /** The result of [record]. */
    class Outcome(val reward: Double, val fast: Boolean, val explore: ExploreReason?)

    /** Learns from [view] and returns its engagement and whether the feed should explore. */
    fun record(view: ReelView): Outcome {
        val song = view.item
        if (view.noClip) return Outcome(0.5, false, null)
        val reward = Engagement.reward(view, pace)
        val fast = Engagement.fast(view, pace)
        if (!view.liked && !view.fullPlay) pace.record(view.listenedMs)
        model.update(features(song), reward, prior(song))
        laneArms.reward(song.lane, reward)
        val genre = genreOf(song)
        if (genre.isNotEmpty()) {
            genreArms.reward(genre, reward)
            genres.add(genre, (reward - 0.4) * 1.2)
        }
        artists.add(song.lead, (reward - 0.4) * 1.5)
        song.artists.forEach { if (it != song.lead) artists.nudge(it, (reward - 0.4) * 0.6) }
        if (view.rejected) {
            rejected += song.id
            artists.nudge(song.lead, -1.0)
        }
        val explore = if (exploring == null) boredom.record(reward, fast) else {
            boredom.record(reward, fast)
            null
        }
        return Outcome(reward, fast, explore)
    }

    /** Applies a like at once, before the song leaves the screen. Returns true when it completed a goal. */
    fun like(song: ReelItem): Boolean {
        if (!liked.add(song.id)) return false
        artists.nudge(song.lead, 0.9)
        genreOf(song).takeIf { it.isNotEmpty() }?.let { genres.nudge(it, 0.4) }
        likedSeeds.removeAll { it.id == song.id }
        likedSeeds.addLast(song)
        while (likedSeeds.size > MAX_SEEDS) likedSeeds.removeFirst()
        // Moving on from a like is not boredom, and an exploration the listener liked is kept going.
        boredom.moved()
        exploring?.let { if (song.lane == it.lane) it.left = max(it.left, 3) }
        return goals.like(today())
    }

    /** Takes back a like made in the feed. */
    fun unlike(song: ReelItem) {
        if (!liked.remove(song.id)) return
        artists.nudge(song.lead, -0.6)
        likedSeeds.removeAll { it.id == song.id }
        goals.unlike()
    }

    /**
     * The genre to explore next: a Thompson draw over the genre arms, leaving out the genres
     * explored lately and the genres of the songs just shown. [hint] holds genres the listening
     * model associates with the listener, which get a small head start.
     */
    fun chooseGenre(hint: Collection<String> = emptyList()): ReelGenre {
        val avoid = HashSet<String>(explored)
        feed.takeLast(10).forEach { genreOf(it).takeIf { g -> g.isNotEmpty() }?.let(avoid::add) }
        val options = ReelGenre.ALL.filter { it.key !in avoid }.ifEmpty { ReelGenre.ALL }
        return options.maxBy { g ->
            genreArms.ensure(g.key, 1.0, 1.5)
            genreArms.sample(g.key, random) + 0.15 * genres[g.key] + if (hint.any { h -> g.key.contains(h) || h.contains(g.key) }) 0.1 else 0.0
        }
    }

    /** Starts exploring [genre] with the songs of the lane [laneKey] for the next [count] songs. */
    fun explore(genre: ReelGenre, laneKey: String, reason: ExploreReason, count: Int = EXPLORE_RUN) {
        explored.remove(genre.key)
        explored.addLast(genre.key)
        while (explored.size > 4) explored.removeFirst()
        boredom.moved()
        finishedExploration = null
        exploring = Exploration(genre, laneKey, count, reason)
    }

    private fun today(): Long = Math.floorDiv(clock() + zone.getOffset(clock()), DAY_MS)

    /** The part of the day (0 to 5, as the listening model counts them) for genre-by-time features. */
    private fun partOfDay(): Int {
        val c = Calendar.getInstance(zone)
        c.timeInMillis = clock()
        return when (c.get(Calendar.HOUR_OF_DAY)) {
            in 0..3 -> 0
            in 4..7 -> 1
            in 8..11 -> 2
            in 12..16 -> 3
            in 17..20 -> 4
            else -> 5
        }
    }

    /** What the engine learned, for the next session. The regression is written separately. */
    fun toJson(): JSONObject = JSONObject()
        .put("v", 1)
        .put("savedAt", clock())
        .put("lanes", laneArms.toJson())
        .put("genres", genreArms.toJson())
        .put("artistScores", artists.toJson())
        .put("genreScores", genres.toJson())
        .put("pace", Math.round(pace.typicalMs))
        .put("goals", goals.toJson())
        .put("explored", JSONArray(explored.toList()))
        .put("hint", hintShown)
        .put("seeds", JSONArray().also { out -> likedSeeds.forEach { out.put(itemJson(it)) } })

    /** Restores what [toJson] wrote. Older evidence counts less: arms and scores fade with the time that passed. */
    fun load(json: JSONObject) {
        val savedAt = json.optLong("savedAt", clock())
        val hours = max(0.0, (clock() - savedAt) / 3_600_000.0)
        laneArms.load(json.optJSONArray("lanes"))
        laneArms.age(0.5.pow(hours / (24.0 * 7)))
        genreArms.load(json.optJSONArray("genres"))
        genreArms.age(0.5.pow(hours / (24.0 * 60)))
        artists.load(json.optJSONObject("artistScores"), 0.5.pow(hours / 12.0))
        genres.load(json.optJSONObject("genreScores"), 0.5.pow(hours / 24.0))
        pace.typicalMs = json.optDouble("pace", pace.typicalMs).coerceIn(1_000.0, 30_000.0)
        goals = ReelGoals.from(json.optJSONObject("goals"), today())
        hintShown = json.optBoolean("hint", false)
        json.optJSONArray("explored")?.let { a -> for (i in 0 until a.length()) explored.addLast(a.optString(i)) }
        json.optJSONArray("seeds")?.let { a ->
            for (i in 0 until a.length()) itemFrom(a.optJSONObject(i))?.let { likedSeeds.addLast(it) }
        }
    }

    /** The seen set as lines of id and time. */
    fun seenLines(): List<String> = seen.map { (id, at) -> "$id\t$at" }

    /** Restores the seen set from [lines], leaving out entries older than [SEEN_DAYS] days. */
    fun loadSeen(lines: List<String>) {
        val oldest = clock() - SEEN_DAYS * DAY_MS
        lines.forEach { line ->
            val id = line.substringBefore('\t')
            val at = line.substringAfter('\t', "").toLongOrNull() ?: return@forEach
            if (at >= oldest && ReelItem.validId(id)) seen[id] = at
        }
        while (seen.size > MAX_SEEN) seen.remove(seen.keys.first())
    }

    companion object {
        /** Songs considered from the front of each lane per pick. */
        const val PER_LANE = 8

        /** Songs looked back on for diversity. */
        const val RECENT = 8

        /** Songs before the same lead artist may return. */
        const val ARTIST_COOLDOWN = 4

        /** The window in which an artist may appear at most twice (three times after a like). */
        const val ARTIST_WINDOW = 20

        /** Songs an exploration gets before the usual ranking takes over again. */
        const val EXPLORE_RUN = 3

        /** Places in a row one lane may fill before another lane must follow. */
        const val LANE_RUN = 2

        /** Places in a row for a lane whose arm mean is at least [GOOD_LANE]. */
        const val LANE_RUN_GOOD = 4

        /** The arm mean from which a lane counts as one the listener engages with. */
        const val GOOD_LANE = 0.6

        const val MAX_SEEN = 5_000
        const val SEEN_DAYS = 45L
        const val MAX_SEEDS = 12
        private const val DAY_MS = 86_400_000L

        /** A feed item as JSON, for the resume queue and the liked seeds. */
        fun itemJson(item: ReelItem): JSONObject = JSONObject()
            .put("id", item.id).put("t", item.title).put("a", item.artist).put("al", item.album)
            .put("c", item.cover).put("d", item.durationMs).put("e", item.explicit)
            .put("l", item.lane).put("why", item.reason).put("r", item.rank.toDouble())

        /** A feed item from [itemJson], or null when it is not usable. */
        fun itemFrom(json: JSONObject?): ReelItem? {
            if (json == null) return null
            val id = json.optString("id")
            if (!ReelItem.validId(id)) return null
            return ReelItem(
                id, json.optString("t"), json.optString("a"), json.optString("al"), json.optString("c"),
                json.optInt("d"), json.optBoolean("e"), json.optString("l"), json.optString("why"),
                json.optDouble("r", 0.5).toFloat(),
            ).takeIf { it.title.isNotBlank() }
        }
    }
}
