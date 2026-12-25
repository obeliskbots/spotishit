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
package com.music.spotui.plugin.host.match

import java.text.Normalizer
import java.util.Locale

/**
 * Finds the words in a title that mark another recording of a song: another voice, a cover, a
 * remix, a live take, a changed speed and similar, in the languages that catalogues and uploaders
 * commonly use.
 *
 * Two titles belong to the same recording only when they carry the same marks. The extensions that
 * find songs by title and artist contain this same file under their own package, so a word added
 * here belongs in those copies as well.
 */
object VersionWords {

    /** Marks of a different cut of the same performance, as opposed to another performance or sound. */
    val CUTS = setOf("edit", "extended", "reprise", "version")

    /**
     * One kind of version. [spaced] lists words of scripts that separate words, where `*` stands
     * for any word ending. [joined] lists Chinese, Japanese, Korean and Thai words, which are
     * written without spaces.
     */
    private class Mark(val name: String, spaced: String, joined: String = "") {
        private val spacedPattern = spaced.split("|")
            .joinToString("|", prefix = "(?:^| )(?:", postfix = ")(?= |$)") { word ->
                if (word.endsWith("*")) fold(word) + ANY_ENDING else fold(word)
            }.toRegex()
        private val joinedPattern = joined.takeIf { it.isNotEmpty() }
            ?.split("|")?.joinToString("|") { word -> bounded(fold(word)) }?.toRegex()

        fun isIn(folded: String): Boolean =
            spacedPattern.containsMatchIn(folded) || joinedPattern?.containsMatchIn(folded) == true

        /**
         * A Katakana or Hangul word also occurs inside longer words (the Japanese word for "drive"
         * ends in the word for "live"), so it must start a run of its script. A Katakana word must
         * end one too, unless the word for "version" or "song" follows.
         */
        private fun bounded(word: String): String = when (word.first()) {
            in KATAKANA -> "(?<![$KATAKANA_RANGE])$word(?!(?!バージョン|ヴァージョン|ソング)[$KATAKANA_RANGE])"
            in HANGUL -> "(?<![$HANGUL_RANGE])$word"
            else -> word
        }
    }

    /**
     * The rest of a word in folded text, which holds only words and spaces. A class of all letters
     * would match the same, but each use of one takes about 20 KB in the compiled expression.
     */
    private const val ANY_ENDING = "[^ ]*"

    private const val KATAKANA_RANGE = "\u30A1-\u30FA\u30FC"
    private const val HANGUL_RANGE = "\uAC00-\uD7A3"
    private val KATAKANA = '\u30A1'..'\u30FC'
    private val HANGUL = '\uAC00'..'\uD7A3'

    private val ACCENTS = Regex("[\\u0300-\\u036F]+")
    private val APOSTROPHES = Regex("['’`´]")
    private val PUNCTUATION = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    private const val SUNG = "ver|version|voice|vocal|vocals|cover"

    private val MARKS = listOf(
        Mark(
            "male",
            "male|" + phrases("boy|boys|guy|guys|man|men|mens", SUNG) + "|masculin*|мужск*|versi cowok|versi cowo|versi pria",
            "男声|男聲|男生|男版|男性|男子|男唱|남자|남성|남돌",
        ),
        Mark(
            "female",
            "female|" + phrases("girl|girls|lady|woman|women|womens", SUNG) + "|feminin*|femenin*|женск*|versi cewek|versi cewe|versi wanita",
            "女声|女聲|女生|女版|女性|女子|女唱|여자|여성|여돌",
        ),
        Mark(
            "cover",
            "cover|covers|covered|coverd|tribute|parody|remake|genderbend|genderswap|" +
                phrases("gender", "swap|swapped|bend|bent|bender") + "|" +
                phrases("ai", "cover|covers|ver|version|voice|vocal|vocals|sing|sings|sung|generated") + "|" +
                phrases("originally", "performed by|perfomed by|recorded by|sung by") + "|" +
                phrases("original", "by|song by|singer") + "|" +
                "in the style of|made famous by|кавер*|перепе*|трибьют*|пародия|كوفر|بصوت|کاور|कवर|קאבר",
            "คัฟเวอร์|翻唱|翻自|翻弹|翻彈|翻奏|原唱|原曲|カバー|カヴァー|歌ってみた|弾いてみた|叩いてみた|演奏してみた|커버|원곡|불러보았다",
        ),
        Mark(
            "karaoke",
            "karaoke|minus one|backing track|sing along|singalong|off vocal|ktv|караоке|минусовка|كاريوكي|كاريوكى|कराओके|קריוקי",
            "คาราโอเกะ|卡拉ok|カラオケ|노래방",
        ),
        Mark(
            "instrumental",
            "instrumental*|inst|no vocals|without vocals|enstrumantal|инструментал*|без вокала|عزف|بی کلام|इंस्ट्रुमेंटल",
            "บรรเลง|伴奏|纯音乐|純音樂|インスト|インストゥルメンタル|반주|인스트",
        ),
        Mark(
            "vocals only",
            "a cappella|a capella|acapella|acappella|vocals|without music|no music|акапелл*|" +
                phrases("بدون|من غير", "موسيقى|موسيقي|ايقاع|إيقاع"),
            "清唱|アカペラ|아카펠라",
        ),
        Mark(
            "live",
            "live|concert|unplugged|session|jalsa|jalsat|fancam|en vivo|en directo|ao vivo|dal vivo|in concerto|canlı|" +
                "лайв|концерт*|с концерта|выступлен*|لايف|مباشر|حفل|حفلة|حفله|حفلات|جلسة|جلسه|جلسات|کنسرت|اجرای زنده|" +
                "लाइव|अनप्लग्ड|לייב|הופעה|בהופעה",
            "แสดงสด|现场|現場|演唱会|演唱會|ライブ|ライヴ|コンサート|라이브|콘서트|직캠",
        ),
        Mark(
            "acoustic",
            "acoustic*|acustic*|akustik*|stripped|" + phrases("piano|guitar", "ver|version") + "|акустик*|акустическ*|אקוסטי*",
            "不插电|不插電|アコースティック|弾き語り|어쿠스틱",
        ),
        Mark(
            "remix",
            "remix*|re mix|rmx|" + phrases("club|dance|dub|vip", "mix") + "|mixed|ремикс*|рмикс|" +
                "ريمكس*|ريميكس*|ریمیکس|रीमिक्स|रिमिक्स|רמיקס",
            "รีมิกซ์|混音|リミックス|리믹스",
        ),
        Mark("mashup", "mashup|mash up|bootleg|rework|reworked|flip|мешап|мэшап|бутлег", "串烧|串燒|マッシュアップ|매시업|매쉬업"),
        Mark(
            "sped up",
            "sped up|spedup|speed up|speedup|speeded up|" + phrases("fast|faster", "ver|version") + "|ускоренн*|быстрая версия|مسرع|مسرعة|مسرعه",
            "加速|倍速|スピードアップ|스피드업|배속",
        ),
        Mark(
            "slowed",
            "slowed|sped down|slowed down|super slow|" + phrases("slow|slower", "ver|version") + "|замедленн*|медленная версия|بطيء|بطئ|بطيئة",
            "减速|減速|慢速|降调|降調|슬로우",
        ),
        Mark("reverb", "reverb|reverbed|реверб"),
        Mark("nightcore", "nightcore|daycore|найткор", "ナイトコア|나이트코어"),
        Mark("bass boosted", "bass boost|bass boosted|bassboost|bassboosted"),
        Mark("8d", "8d|9d|16d"),
        Mark("lofi", "lofi|lo fi|लोफी|लोफाई", "ローファイ|로파이"),
        Mark("arrangement", "orchestral|symphonic|music box|marimba|ringtone|lullaby|8 bit|8bit|chiptune|рингтон", "オルゴール|八音盒|오르골"),
        Mark("other style", phrases("rock|metal|punk|jazz|reggae|country|house|phonk|bossa nova", "ver|version")),
        Mark("altered", "pitched|pitch shifted|modified"),
        Mark("demo", "demo|unreleased|rough mix|early version|демо", "デモ|데모"),
        Mark("extended", "extended"),
        Mark("reprise", "reprise"),
        Mark("edit", "edit|clean"),
        Mark("version", "version|ver|نسخة|النسخة|वर्जन|वर्ज़न|גרסה|גרסת", "버전|バージョン|ヴァージョン"),
    )

    /** Languages that a title names to tell the versions of one film song or single apart. */
    private val LANGUAGES = setOf(
        "hindi", "tamil", "telugu", "malayalam", "kannada", "bengali", "bangla", "punjabi", "marathi", "gujarati",
        "bhojpuri", "odia", "assamese", "urdu", "arabic", "persian", "turkish", "english", "spanish", "french", "german",
        "italian", "portuguese", "russian", "korean", "japanese", "chinese", "mandarin", "cantonese", "thai", "indonesian",
    )

    /** A bracketed part of a title. */
    val BRACKETED = Regex("[(\\[（【][^)\\]）】]*[)\\]）】]")

    /** The dash between a title and its suffix. */
    val DASH = Regex("\\s+[-–—]\\s+")

    private val CHANNEL_ENDING = Regex("(?<=.)(?:vevo|official|topic)$")

    /** "AI" alone in brackets. The two letters are a common word and name anywhere else. */
    private val AI_TAG = Regex("[(\\[【]\\s*A\\.?I\\.?\\s*[)\\]】]")

    /** The marks of two titles of a song. */
    data class Marks(val wanted: Set<String>, val found: Set<String>) {
        /** True when [found] marks a version that [wanted] does not, or the other way round. */
        val differ: Boolean
            get() = (found - wanted).isNotEmpty() || (wanted.isNotEmpty() && wanted.none { it in found })
    }

    /** The marks in [text]. */
    fun of(text: String): Set<String> = marksIn(text, " ${fold(text)} ")

    /**
     * The marks of the title [wanted] of a song by [artists] and of the title [found] for it,
     * apart from [CUTS]. The song's own words and its artists' names say nothing about the
     * version, so "Live Forever (Live)" is marked as live while "Live Forever" is not. The words
     * of [wanted] are only left out when [found] has them too.
     */
    fun compare(wanted: String, found: String, artists: List<String>): Marks {
        val main = fold(mainTitle(wanted)).takeIf { it.isNotEmpty() && " $it " in " ${fold(found)} " }
        val own = artists.map(::fold).filter { it.isNotEmpty() } + listOfNotNull(main)
        fun marks(text: String): Set<String> {
            val rest = own.sortedByDescending { it.length }
                .fold(" ${fold(text)} ") { left, words -> left.replaceFirst(" $words ", " ") }
            return marksIn(text, rest) - CUTS
        }
        return Marks(marks(wanted), marks(found))
    }

    private fun marksIn(text: String, folded: String): Set<String> {
        val marks = MARKS.filter { it.isIn(folded) }.mapTo(LinkedHashSet()) { it.name }
        if (AI_TAG.containsMatchIn(text)) marks += "cover"
        return marks
    }

    /**
     * True when [name] is the name of [artist], also with other words around it, as channels have
     * ("Queen Official", "QueenVEVO"). Words that mark a version, as in "Queen Tribute Band" or
     * "Made famous by Queen", make it somebody else's name.
     */
    fun isNameOf(artist: String, name: String): Boolean {
        val wanted = fold(artist)
        val given = fold(name)
        if (wanted.isEmpty() || given.isEmpty()) return false
        if (wanted.replace(" ", "") == given.replace(" ", "").replace(CHANNEL_ENDING, "")) return true
        return (" $wanted " in " $given " || " $given " in " $wanted ") && (of(name) - of(artist)).isEmpty()
    }

    /** The languages that the brackets and suffixes of [title] name, as in "Kesariya (From "Brahmastra - Telugu")". */
    fun languages(title: String): Set<String> =
        fold(title).split(" ").toSet().minus(fold(mainTitle(title)).split(" ").toSet()).intersect(LANGUAGES)

    /**
     * True when the titles [wanted] of a track (its own and its album's) and the titles [found]
     * both name a language and not the same one. Titles that name none may still be the same
     * recording, because not every source writes the language.
     */
    fun languagesDiffer(wanted: List<String>, found: List<String>): Boolean {
        val expected = wanted.flatMap(::languages)
        val given = found.flatMap(::languages)
        return expected.isNotEmpty() && given.isNotEmpty() && expected.none { it in given }
    }

    /** [title] without bracketed parts and dashed suffixes. */
    fun mainTitle(title: String): String =
        title.replace(BRACKETED, " ").split(DASH).first().trim().ifEmpty { title }

    /** [text] in lower case without accents and apostrophes, with other punctuation as single spaces. */
    fun fold(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(ACCENTS, "")
        return Normalizer.normalize(plain, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .replace(APOSTROPHES, "")
            .replace(PUNCTUATION, " ")
            .trim()
    }

    /** Every pair of a word in [first] and a word in [second], as alternatives. */
    private fun phrases(first: String, second: String): String =
        first.split("|").flatMap { a -> second.split("|").map { b -> "$a $b" } }.joinToString("|")
}
