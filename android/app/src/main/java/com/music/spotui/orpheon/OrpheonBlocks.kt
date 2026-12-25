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
package com.music.spotui.orpheon

/**
 * The screen places where an Orpheon extension can add content, and the hook and manifest action
 * behind each.
 */
enum class OrpheonSurface(val key: String, val hook: String, val action: String) {
    HOME("home", "home", "home.sections"),
    SEARCH("search", "search", "search.provide"),
    TRACK_MENU("menu.track", "menu", "menu.items"),
    ALBUM_MENU("menu.album", "menu", "menu.items"),
    PLAYLIST_MENU("menu.playlist", "menu", "menu.items"),
    ARTIST_MENU("menu.artist", "menu", "menu.items"),
    PLAYER("player", "player", "player.buttons"),
    TRACK_INFO("trackinfo", "trackinfo", "trackinfo.provide");

    val isMenu: Boolean get() = hook == "menu"
}

/**
 * What an Orpheon extension adds to a screen, described by the extension as data and drawn by
 * Spotishit with its own fonts, colours and icons. A block either opens a `spotify:` item
 * ([Target.open]) or calls the extension back through its `tap` hook ([Target.action]).
 */
sealed interface OrpheonBlock {
    /** A titled group of blocks; Home shows each as a section. */
    data class Section(val title: String, val subtitle: String?, val blocks: List<OrpheonBlock>) : OrpheonBlock

    data class Card(val title: String, val subtitle: String?, val image: String?, val target: Target?) : OrpheonBlock

    /** A list of Spotify items of one kind. */
    data class Items(val kind: ItemKind, val title: String?, val items: List<Item>) : OrpheonBlock

    data class Button(val label: String, val icon: String, val action: String) : OrpheonBlock

    /** An entry of a ⋯ menu. */
    data class MenuEntry(val label: String, val icon: String, val action: String) : OrpheonBlock

    data class Text(val text: String, val style: TextStyle) : OrpheonBlock

    data class Image(val url: String, val ratio: Float, val target: Target?) : OrpheonBlock

    enum class ItemKind(val key: String, val uriType: String) {
        TRACKS("tracks", "track"),
        ALBUMS("albums", "album"),
        PLAYLISTS("playlists", "playlist"),
        ARTISTS("artists", "artist"),
    }

    enum class TextStyle { TITLE, BODY, CAPTION }

    data class Item(val uri: String, val title: String, val subtitle: String?, val image: String?)

    /** Where a tap goes: a Spotify page Spotishit opens, or the extension's `tap` hook. */
    data class Target(val open: String?, val action: String?)
}

/** An answer that breaks the block rules; the whole answer is dropped. */
class OrpheonBlockException(message: String) : IllegalArgumentException(message)

/**
 * Reads an extension's answer for a [OrpheonSurface] into [OrpheonBlock]s, applying the limits
 * of the Orpheon block format: at most 10 top-level blocks (4 menu entries, 3 player buttons),
 * 12 blocks in a section, 50 items in a list, labels of 40 characters, titles of 80 and texts of
 * 1000. A block of a type this version does not know is left out; a block that breaks a rule
 * fails the whole answer.
 */
object OrpheonBlocks {
    /** The icon names a block may use; any other name is drawn as [DEFAULT_ICON]. */
    val ICONS = setOf(
        "add", "album", "artist", "bolt", "bookmark", "chart", "check", "download", "edit", "extension", "favorite",
        "headphones", "info", "language", "link", "lyrics", "mic", "music", "open", "play", "playlist", "queue",
        "radio", "refresh", "repeat", "search", "settings", "share", "shuffle", "star", "timer", "translate", "tune",
        "volume",
    )
    const val DEFAULT_ICON = "extension"

    const val MAX_TOP = 10
    const val MAX_IN_SECTION = 12
    const val MAX_ITEMS = 50
    const val MAX_MENU = 4
    const val MAX_BUTTONS = 3
    private const val LABEL = 40
    private const val TITLE = 80
    private const val TEXT = 1_000

    private val ACTION_ID = Regex("^[A-Za-z0-9_.:-]{1,64}$")
    private val SPOTIFY_URI = Regex("^spotify:(track|album|playlist|artist|show|episode):[A-Za-z0-9]{1,40}$")
    private val ALL = setOf("section", "card", "tracks", "albums", "playlists", "artists", "button", "menu", "text", "image")

    /** The block types [surface] accepts. */
    fun allowed(surface: OrpheonSurface): Set<String> = when {
        // A button in a menu is read as a menu entry; some extensions written for earlier
        // versions of the format answer menus with buttons.
        surface.isMenu -> setOf("menu", "button")
        surface == OrpheonSurface.PLAYER -> setOf("button")
        else -> setOf("section", "card", "tracks", "albums", "playlists", "artists", "button", "text", "image")
    }

    /**
     * Parses [answer] (Kotlin maps, lists and primitives converted from the script's value): a
     * list of blocks, one block, or `{ blocks: [...] }`. Home's loose blocks are gathered into
     * one untitled section. Null and an empty list are no blocks.
     */
    fun parse(answer: Any?, surface: OrpheonSurface): List<OrpheonBlock> {
        val list: List<Any?> = when (answer) {
            null -> return emptyList()
            is List<*> -> answer
            is Map<*, *> -> (answer["blocks"] as? List<*>) ?: listOf(answer)
            else -> throw OrpheonBlockException("blocks: a list of blocks")
        }
        val max = when {
            surface.isMenu -> MAX_MENU
            surface == OrpheonSurface.PLAYER -> MAX_BUTTONS
            else -> MAX_TOP
        }
        if (list.size > max) throw OrpheonBlockException("blocks: $max at most here (${surface.key}), ${list.size} given")
        val read = list.mapNotNull { block(it, allowed(surface), top = true) }
        val out = if (surface.isMenu) {
            read.map { if (it is OrpheonBlock.Button) OrpheonBlock.MenuEntry(it.label, it.icon, it.action) else it }
        } else {
            read
        }
        if (surface != OrpheonSurface.HOME) return out
        val loose = out.filterNot { it is OrpheonBlock.Section }
        return out.filterIsInstance<OrpheonBlock.Section>() +
            if (loose.isEmpty()) emptyList() else listOf(OrpheonBlock.Section("", null, loose))
    }

    private fun block(value: Any?, allowed: Set<String>, top: Boolean): OrpheonBlock? {
        val o = value as? Map<*, *> ?: throw OrpheonBlockException("blocks: each block is an object { type, … }")
        // An object without a type that holds `blocks` is read as a section, as some Home answers
        // are written; any other block without a type fails the answer.
        val type = str(o, "type")
            ?: if (o["blocks"] is List<*> && "section" in allowed && top) "section"
            else throw OrpheonBlockException("blocks: a block without its \"type\"")
        if (type !in ALL) return null
        if (type !in allowed) {
            throw OrpheonBlockException("blocks: \"$type\" is not allowed here (${allowed.joinToString().ifEmpty { "nothing" }})")
        }
        return when (type) {
            "section" -> {
                if (!top) throw OrpheonBlockException("blocks: a section cannot hold another section")
                val inner = o["blocks"] as? List<*> ?: throw OrpheonBlockException("blocks: a section needs \"blocks\"")
                if (inner.size > MAX_IN_SECTION) throw OrpheonBlockException("blocks: $MAX_IN_SECTION blocks at most in a section")
                OrpheonBlock.Section(
                    text(o, "title", TITLE).orEmpty(),
                    text(o, "subtitle", TITLE),
                    inner.mapNotNull { block(it, allowed - "section", top = false) },
                )
            }
            "card" -> OrpheonBlock.Card(need(o, "title", TITLE, type), text(o, "subtitle", TITLE), image(o, "image"), target(o, type))
            "tracks", "albums", "playlists", "artists" -> {
                val kind = OrpheonBlock.ItemKind.entries.first { it.key == type }
                val raw = o["items"] as? List<*> ?: throw OrpheonBlockException("blocks: \"$type\" needs \"items\"")
                if (raw.size > MAX_ITEMS) throw OrpheonBlockException("blocks: $MAX_ITEMS items at most")
                OrpheonBlock.Items(kind, text(o, "title", TITLE), raw.map { item(it, kind) })
            }
            "button" -> OrpheonBlock.Button(
                need(o, "label", LABEL, type),
                icon(o),
                action(o, type) ?: throw OrpheonBlockException("blocks: a button needs its \"action\""),
            )
            "menu" -> OrpheonBlock.MenuEntry(
                need(o, "label", LABEL, type),
                icon(o),
                action(o, type) ?: throw OrpheonBlockException("blocks: a menu entry needs its \"action\""),
            )
            "text" -> OrpheonBlock.Text(
                need(o, "text", TEXT, type),
                when (str(o, "style")) {
                    "title" -> OrpheonBlock.TextStyle.TITLE
                    "caption" -> OrpheonBlock.TextStyle.CAPTION
                    else -> OrpheonBlock.TextStyle.BODY
                },
            )
            "image" -> OrpheonBlock.Image(
                image(o, "url") ?: throw OrpheonBlockException("blocks: an image needs its \"url\""),
                // Scripts compute the ratio from sizes that may be unknown, which gives NaN; that is no shape.
                ((o["ratio"] as? Number)?.toFloat()?.takeUnless { it.isNaN() } ?: 1.78f).coerceIn(0.5f, 3f),
                target(o, type),
            )
            else -> null
        }
    }

    private fun item(value: Any?, kind: OrpheonBlock.ItemKind): OrpheonBlock.Item {
        val o = value as? Map<*, *> ?: throw OrpheonBlockException("blocks: each item is an object { uri, title }")
        val uri = str(o, "uri") ?: throw OrpheonBlockException("blocks: an item needs its \"uri\"")
        // Besides spotify: uris (as in Revera), the Orpheon API lets items name an item of a catalog
        // provider (deezer:album:302127); Spotishit matches those to Spotify when they are tapped.
        val catalogItem = OrpheonCatalogIds.isCatalogUri(uri, kind.uriType)
        if (!catalogItem && (!SPOTIFY_URI.matches(uri) || uri.split(':')[1] != kind.uriType)) {
            throw OrpheonBlockException("blocks: \"$uri\" is not a ${kind.uriType} uri")
        }
        return OrpheonBlock.Item(uri, need(o, "title", TITLE, "item"), text(o, "subtitle", TITLE), image(o, "image"))
    }

    private fun target(o: Map<*, *>, type: String): OrpheonBlock.Target? {
        val open = str(o, "open")?.also {
            if (!SPOTIFY_URI.matches(it) && !OrpheonCatalogIds.isCatalogUri(it)) {
                throw OrpheonBlockException("blocks: \"open\" is the uri of a song, album, playlist, artist, show or episode")
            }
        }
        val action = action(o, type)
        if (open != null && action != null) throw OrpheonBlockException("blocks: \"$type\" has \"open\" or \"action\", not both")
        return if (open == null && action == null) null else OrpheonBlock.Target(open, action)
    }

    private fun action(o: Map<*, *>, type: String): String? = str(o, "action")?.also {
        if (!ACTION_ID.matches(it)) throw OrpheonBlockException("blocks: $type action \"$it\": 1 to 64 letters, digits, _ . : -")
    }

    private fun icon(o: Map<*, *>): String = str(o, "icon")?.takeIf { it in ICONS } ?: DEFAULT_ICON

    private fun image(o: Map<*, *>, key: String): String? = str(o, key)?.also {
        if (!it.startsWith("https://")) throw OrpheonBlockException("blocks: $key must be https")
        val host = runCatching { java.net.URI(it).host }.getOrNull()
        if (host.isNullOrBlank() || isLocalHost(host)) throw OrpheonBlockException("blocks: $key must be on a public host")
    }

    private fun need(o: Map<*, *>, key: String, max: Int, type: String): String =
        text(o, key, max)?.takeIf { it.isNotBlank() } ?: throw OrpheonBlockException("blocks: \"$type\" needs \"$key\"")

    private fun text(o: Map<*, *>, key: String, max: Int): String? = str(o, key)?.trim()?.take(max)

    private fun str(o: Map<*, *>, key: String): String? = o[key] as? String
}
