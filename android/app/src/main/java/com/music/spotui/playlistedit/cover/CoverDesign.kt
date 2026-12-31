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

package com.music.spotui.playlistedit.cover

/*
 * The cover art model. A design is a background plus a stack of layers. Every position and size is
 * a fraction of the cover's side, so the same design draws identically on screen and in the
 * exported picture, whatever their pixel sizes. Nothing here touches Android, so the rules can be
 * tested on the JVM.
 */

/**
 * Where a layer sits: [x] and [y] are its centre as fractions of the cover's side, [scale]
 * multiplies its natural size and [rotation] turns it clockwise, in degrees.
 */
data class LayerTransform(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
)

/** How the lines of a text layer line up with each other. */
enum class CoverAlign { LEFT, CENTER, RIGHT }

/** A typeface offered for text. The renderer maps each to a font the app already ships or the system provides. */
enum class CoverFont(val label: String) {
    HEAVY("Heavy"),
    BOLD("Bold"),
    CLEAN("Clean"),
    CLASSIC("Classic"),
    NARROW("Narrow"),
    MONO("Mono"),
    LIGHT("Thin"),
    SCRIPT("Script"),
}

/** The outline a picture layer is cut to. */
enum class ImageShape(val label: String) {
    ORIGINAL("Original"),
    ROUNDED("Rounded"),
    CIRCLE("Circle"),
    ARCH("Arch"),
    HEART("Heart"),
    STAR("Star"),
    BLOB("Blob"),
}

/** The look of a caption badge. */
enum class LabelStyle(val label: String) {
    PILL("Pill"),
    OUTLINE("Outline"),
    STAMP("Stamp"),
    TAPE("Tape"),
    NEON("Neon"),
    RIBBON("Ribbon"),
}

/** A simple vector sticker. */
enum class StickerShape(val label: String) {
    HEART("Heart"),
    STAR("Star"),
    SPARKLE("Sparkle"),
    BOLT("Bolt"),
    MOON("Moon"),
    SUN("Sun"),
    FLOWER("Flower"),
    BURST("Burst"),
    NOTE("Notes"),
    BARS("Bars"),
    WAVE("Wave"),
    ARROW("Arrow"),
    CIRCLE("Circle"),
    RING("Ring"),
    BLOB("Blob"),
    DOTS("Dots"),
}

/** How the background colours are laid out. */
enum class BackgroundKind(val label: String) {
    SOLID("Solid"),
    LINEAR("Linear"),
    RADIAL("Radial"),
    GLOW("Glow"),
}

/**
 * The cover's background. [colors] are ARGB values: one for a solid fill, two or more for the
 * gradients. [angle] is the direction of a linear gradient in degrees, where 0 runs left to right
 * and 90 runs top to bottom. [grain] adds a fine film grain over the colours.
 */
data class CoverBackground(
    val kind: BackgroundKind,
    val colors: List<Int>,
    val angle: Float = 45f,
    val grain: Boolean = false,
)

/** One element placed on the cover. */
sealed interface CoverLayer {
    /** Identifies the layer within its design. */
    val id: Long

    /** Where the layer sits. */
    val transform: LayerTransform

    /** A copy of this layer moved to [transform]. */
    fun moved(transform: LayerTransform): CoverLayer

    /** A copy of this layer with another [id]. */
    fun renumbered(id: Long): CoverLayer
}

/**
 * Text. [size] is the font size and [width] the wrapping width, both as fractions of the cover's
 * side before [LayerTransform.scale]. [boxed] draws each line on a block of [color] with the text
 * in a readable contrasting colour.
 */
data class TextLayer(
    override val id: Long,
    override val transform: LayerTransform = LayerTransform(),
    val text: String,
    val font: CoverFont = CoverFont.HEAVY,
    val color: Int = CoverPresets.WHITE,
    val align: CoverAlign = CoverAlign.CENTER,
    val shadow: Boolean = true,
    val boxed: Boolean = false,
    val size: Float = 0.085f,
    val width: Float = 0.84f,
) : CoverLayer {
    override fun moved(transform: LayerTransform) = copy(transform = transform)
    override fun renumbered(id: Long) = copy(id = id)
}

/**
 * A picture. [asset] names the bitmap held by the editor, [aspect] is the picture's width divided
 * by its height and [width] its width before scaling, as a fraction of the cover's side.
 */
data class ImageLayer(
    override val id: Long,
    override val transform: LayerTransform = LayerTransform(),
    val asset: String,
    val aspect: Float,
    val shape: ImageShape = ImageShape.ORIGINAL,
    val outline: Boolean = false,
    val shadow: Boolean = false,
    val width: Float = 0.62f,
) : CoverLayer {
    override fun moved(transform: LayerTransform) = copy(transform = transform)
    override fun renumbered(id: Long) = copy(id = id)
}

/**
 * A sticker: an [emoji] when it is not blank, otherwise the vector [shape] filled with [color].
 * [size] is its side before scaling, as a fraction of the cover's side.
 */
data class StickerLayer(
    override val id: Long,
    override val transform: LayerTransform = LayerTransform(),
    val emoji: String = "",
    val shape: StickerShape = StickerShape.HEART,
    val color: Int = CoverPresets.WHITE,
    val size: Float = 0.22f,
) : CoverLayer {
    /** Whether this sticker is an emoji rather than a vector shape. */
    val isEmoji: Boolean get() = emoji.isNotBlank()

    override fun moved(transform: LayerTransform) = copy(transform = transform)
    override fun renumbered(id: Long) = copy(id = id)
}

/** A short caption drawn as a badge in [style]. [size] is its font size as a fraction of the side. */
data class LabelLayer(
    override val id: Long,
    override val transform: LayerTransform = LayerTransform(),
    val text: String,
    val style: LabelStyle = LabelStyle.PILL,
    val color: Int = CoverPresets.WHITE,
    val size: Float = 0.052f,
) : CoverLayer {
    override fun moved(transform: LayerTransform) = copy(transform = transform)
    override fun renumbered(id: Long) = copy(id = id)
}

/** A whole cover: its [background] and its [layers], drawn first to last. */
data class CoverDesign(
    val background: CoverBackground,
    val layers: List<CoverLayer> = emptyList(),
) {
    /** The layer with [id], or null. */
    fun layer(id: Long?): CoverLayer? = if (id == null) null else layers.firstOrNull { it.id == id }

    /** An id no layer of this design uses. */
    fun nextId(): Long = (layers.maxOfOrNull { it.id } ?: 0L) + 1L

    /** This design with [layer] added on top. */
    fun add(layer: CoverLayer): CoverDesign = copy(layers = layers + layer)

    /** This design with the layer of the same id replaced by [layer]. */
    fun replace(layer: CoverLayer): CoverDesign = copy(layers = layers.map { if (it.id == layer.id) layer else it })

    /** This design without the layer [id]. */
    fun remove(id: Long): CoverDesign = copy(layers = layers.filterNot { it.id == id })

    /**
     * This design on [bg]. Unboxed text layers still in the default white or ink switch to
     * whichever of the two reads better on the new colours, so a title stays legible.
     */
    fun withBackground(bg: CoverBackground): CoverDesign {
        val readable = CoverColor.readableOn(CoverColor.average(bg))
        return copy(
            background = bg,
            layers = layers.map { layer ->
                val plain = layer is TextLayer && !layer.boxed &&
                    (layer.color == CoverPresets.WHITE || layer.color == CoverPresets.INK)
                if (plain) (layer as TextLayer).copy(color = readable) else layer
            },
        )
    }

    /**
     * The first of [spots] with no layer centred within [clearance] of it, or the first spot when
     * every one is taken. New layers are placed there so they do not land on top of others.
     */
    fun freeSpot(spots: List<Pair<Float, Float>>, clearance: Float = 0.18f): Pair<Float, Float> =
        if (spots.isEmpty()) 0.5f to 0.5f
        else spots.firstOrNull { (x, y) ->
            layers.none { Math.hypot((it.transform.x - x).toDouble(), (it.transform.y - y).toDouble()) < clearance }
        } ?: spots.first()

    /** This design with the layer [id] moved to the top of the stack. */
    fun toFront(id: Long): CoverDesign {
        val layer = layer(id) ?: return this
        return copy(layers = layers.filterNot { it.id == id } + layer)
    }

    /** This design with the layer [id] moved to the bottom of the stack, just above the background. */
    fun toBack(id: Long): CoverDesign {
        val layer = layer(id) ?: return this
        return copy(layers = listOf(layer) + layers.filterNot { it.id == id })
    }

    /**
     * This design with a copy of the layer [id] placed on top, nudged down and to the right so it
     * is visible. Returns the design and the new layer's id, or null when [id] is not found.
     */
    fun duplicate(id: Long): Pair<CoverDesign, Long>? {
        val layer = layer(id) ?: return null
        val newId = nextId()
        val t = layer.transform
        val copy = layer.renumbered(newId).moved(
            CoverMath.clampPosition(t.copy(x = t.x + DUPLICATE_OFFSET, y = t.y + DUPLICATE_OFFSET)),
        )
        return add(copy) to newId
    }

    companion object {
        /** How far a duplicated layer is moved from the original, as a fraction of the side. */
        const val DUPLICATE_OFFSET = 0.04f
    }
}

/**
 * Undo and redo for the editor. The editor records the design as it was before each change; undo
 * returns to it and redo goes forward again. A new change clears the redo steps. At most [limit]
 * steps are kept.
 */
class CoverHistory<T>(private val limit: Int = 60) {
    private val past = ArrayDeque<T>()
    private val future = ArrayDeque<T>()

    /** Whether there is a step to undo. */
    val canUndo: Boolean get() = past.isNotEmpty()

    /** Whether there is a step to redo. */
    val canRedo: Boolean get() = future.isNotEmpty()

    /** How many steps can be undone. */
    val depth: Int get() = past.size

    /** Records [before], the state just before a change. */
    fun record(before: T) {
        past.addLast(before)
        while (past.size > limit) past.removeFirst()
        future.clear()
    }

    /** Steps back from [current]. Returns the earlier state, or null when there is none. */
    fun undo(current: T): T? {
        val previous = past.removeLastOrNull() ?: return null
        future.addLast(current)
        return previous
    }

    /** Steps forward from [current]. Returns the later state, or null when there is none. */
    fun redo(current: T): T? {
        val next = future.removeLastOrNull() ?: return null
        past.addLast(current)
        return next
    }
}

/** The ready-made choices offered by the editor's tools. */
object CoverPresets {
    const val WHITE: Int = -0x1
    const val INK: Int = 0xFF111111.toInt()

    /** Gradient backgrounds in Spotishit's own palette. */
    val GRADIENTS: List<CoverBackground> = listOf(
        CoverBackground(BackgroundKind.LINEAR, argb(0xFFFF5364, 0xFF5E1236), angle = 45f),
        CoverBackground(BackgroundKind.GLOW, argb(0xFF061A2B, 0xFF00D1B2, 0xFF7B2FF7)),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFFFF9A5A, 0xFFB43BD9, 0xFF2B1055), angle = 90f),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFFBEEBFF, 0xFF3E7C99), angle = 45f),
        CoverBackground(BackgroundKind.RADIAL, argb(0xFFFFC371, 0xFFFF5F6D, 0xFF3A0F2E)),
        CoverBackground(BackgroundKind.GLOW, argb(0xFF1A0B2E, 0xFFE0218A, 0xFF4B3BFF)),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFF1D976C, 0xFF0B2E25), angle = 90f),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFFFFD3A5, 0xFFFD6585), angle = 135f),
        CoverBackground(BackgroundKind.GLOW, argb(0xFFFFC2DD, 0xFF9EE7FF, 0xFFFFF0A0)),
        CoverBackground(BackgroundKind.RADIAL, argb(0xFF3A8DDE, 0xFF0A1931)),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFFF6E94A, 0xFF16C76C), angle = 45f),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFF2E2E2E, 0xFF0B0B0B), angle = 90f),
        CoverBackground(BackgroundKind.GLOW, argb(0xFF140F0A, 0xFFFF7A18, 0xFFAF002D)),
        CoverBackground(BackgroundKind.LINEAR, argb(0xFF8E9EFF, 0xFFFF8BD1), angle = 0f),
    )

    /** Plain background colours. */
    val SOLIDS: List<Int> = argb(
        0xFF121212, 0xFFF4EFE6, 0xFFFF5364, 0xFFFF8A3D, 0xFFFFD23F, 0xFF3DDC97,
        0xFF1FB5C9, 0xFF3D5AFE, 0xFF8B5CF6, 0xFFFF7EB6, 0xFF6B4F3A, 0xFF2D3A3F,
    )

    /** Colours offered for text, labels and shapes. */
    val SWATCHES: List<Int> = argb(
        0xFFFFFFFF, 0xFF111111, 0xFFF4EFE6, 0xFFFF5364, 0xFFFF8A3D, 0xFFFFD23F, 0xFFB8F35A,
        0xFF3DDC97, 0xFF4FD8F0, 0xFF5B7CFF, 0xFFA78BFA, 0xFFFF7EB6, 0xFFBEEBFF,
    )

    /** Emoji offered as stickers. */
    val EMOJI: List<String> = listOf(
        "🎧", "🎵", "🎶", "🎤", "🎸", "🎹", "🥁", "🎷", "💿", "📻",
        "🔥", "✨", "⚡", "🌙", "☀️", "🌊", "🌴", "🌸", "🍂", "❄️",
        "🌈", "⭐", "💫", "❤️", "🖤", "💜", "💙", "💚", "💛", "🧡",
        "💔", "😎", "🥳", "😴", "🤘", "🙌", "💪", "🏃", "🚗", "✈️",
        "🏖️", "☕", "🍕", "🎉", "🕺", "💃", "👑", "🦋", "🌹", "💎",
    )

    /** Ready-made captions for labels, in English; the editor translates them for display. */
    val CAPTIONS: List<String> = listOf(
        "Workout", "Chill", "Road trip", "Late night", "Focus", "Party", "Throwbacks", "Feel good",
        "Summer", "Rainy day", "Study", "Sleep", "Morning", "Sad hours", "On repeat", "New finds",
        "Main character", "Vol. 1",
    )

    /** Where new text layers go, in order of preference. */
    val TEXT_SPOTS: List<Pair<Float, Float>> = listOf(0.5f to 0.5f, 0.5f to 0.8f, 0.5f to 0.2f)

    /** Where new stickers go, in order of preference: the corners first, away from a centred title. */
    val STICKER_SPOTS: List<Pair<Float, Float>> =
        listOf(0.78f to 0.22f, 0.22f to 0.78f, 0.8f to 0.8f, 0.2f to 0.2f, 0.5f to 0.5f)

    /** Where new labels go, in order of preference: above the title, then below it. */
    val LABEL_SPOTS: List<Pair<Float, Float>> = listOf(0.5f to 0.16f, 0.5f to 0.85f, 0.5f to 0.5f)

    /** The size of a fresh title, used until the editor measures the real text. */
    const val TITLE_SIZE = 0.15f

    /**
     * The design the editor starts with: a gradient picked from [title], so different playlists
     * start differently, and [title] as large centred text.
     */
    fun starter(title: String): CoverDesign {
        val pick = Math.floorMod(title.trim().lowercase().hashCode(), GRADIENTS.size)
        val text = title.trim()
        val layers = if (text.isEmpty()) {
            emptyList()
        } else {
            listOf(TextLayer(id = 1L, text = text, font = CoverFont.HEAVY, size = TITLE_SIZE, width = 0.84f))
        }
        return CoverDesign(GRADIENTS[pick], layers)
    }

    private fun argb(vararg values: Long): List<Int> = values.map { it.toInt() }
}
