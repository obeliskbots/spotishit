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

package com.music.spotui.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.FontStyle
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.compose.material3.Typography
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle as ComposeFontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.music.spotui.stream.Looks
import com.music.spotui.stream.Restyle
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Collections
import org.tukaani.xz.XZInputStream

/**
 * One font the listener can choose. [asset] is the bundled variable font, [file] a font the listener
 * added, and neither is set for the fonts of the phone itself. [lightest] and [boldest] are the
 * weights the font can draw; equal values mean it has one weight and bold text is thickened by the
 * system. [fit] scales text set in it, so a wide font still fits rows laid out for Montserrat and
 * a small one is as easy to read.
 */
class AppFont internal constructor(
    val id: String,
    val name: String,
    internal val asset: String? = null,
    val file: File? = null,
    val lightest: Int = 400,
    val boldest: Int = 900,
    val fit: Float = 1f,
) {
    /** True for a font file the listener added. */
    val added: Boolean get() = file != null
}

/** The chosen fonts: [text] for everything, [titles] for headings (empty for the same font) and the text [size]. */
data class FontChoice(val text: String = AppFonts.DEFAULT, val titles: String = "", val size: Float = 1f) : java.io.Serializable

/**
 * [font] for Compose texts of [weight], drawn as heavy as [drawnWeight]. It is the same typeface that
 * Views use, and that typeface has its weight for all scripts: letters the font itself lacks, such as
 * Thai or Japanese ones, come from the phone's fonts just as bold as the letters around them.
 */
internal class FaceFont(
    val font: AppFont,
    override val weight: FontWeight,
    val drawnWeight: Int,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style: ComposeFontStyle get() = ComposeFontStyle.Normal

    private object Loader : TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface? =
            (font as? FaceFont)?.let { AppFonts.face(context, it.font, it.drawnWeight) }

        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
    }
}

/**
 * The fonts of the app. The listener picks one for all text and, if they like, another for
 * headings, from the bundled fonts, the phone's own fonts and font files they add. [AppSans],
 * [AppTitle] and [Typography] read the choice as Compose state, so every screen follows it at
 * once. The Views of Settings and Search take the same fonts through [face].
 */
object AppFonts {
    const val DEFAULT = "montserrat"

    /** Smallest and largest text size offered, relative to the phone's own text size. */
    const val SMALLEST = 0.85f
    const val LARGEST = 1.3f

    private const val PREFS = "spotishit_fonts"
    private const val KEY_TEXT = "text"
    private const val KEY_TITLES = "titles"
    private const val KEY_SIZE = "size"
    private const val ADDED = "file:"

    /** Largest font file accepted from the listener. */
    private const val MAX_FILE_BYTES = 24L * 1024 * 1024

    private val WEIGHTS = intArrayOf(400, 500, 600, 700, 800, 900)

    /** The bundled fonts and the phone's own, in the order the Customize editor lists them. */
    val BUILT_IN: List<AppFont> = listOf(
        AppFont(DEFAULT, "Montserrat", "fonts/montserrat.ttf.xz"),
        AppFont("figtree", "Figtree", "fonts/figtree.ttf.xz", fit = 1.03f),
        AppFont("outfit", "Outfit", "fonts/outfit.ttf.xz", fit = 1.03f),
        AppFont("nunito", "Nunito", "fonts/nunito.ttf.xz", fit = 1.05f),
        AppFont("quicksand", "Quicksand", "fonts/quicksand.ttf.xz", boldest = 700, fit = 1.02f),
        AppFont("comfortaa", "Comfortaa", "fonts/comfortaa.ttf.xz", boldest = 700, fit = 0.94f),
        AppFont("fredoka", "Fredoka", "fonts/fredoka.ttf.xz", boldest = 700, fit = 1.03f),
        AppFont("baloo", "Baloo", "fonts/baloo.ttf.xz", boldest = 800, fit = 1.03f),
        AppFont("lexend", "Lexend", "fonts/lexend.ttf.xz", fit = 0.95f),
        AppFont("grotesk", "Space Grotesk", "fonts/grotesk.ttf.xz", boldest = 700),
        AppFont("syne", "Syne", "fonts/syne.ttf.xz", boldest = 800, fit = 0.96f),
        AppFont("unbounded", "Unbounded", "fonts/unbounded.ttf.xz", fit = 0.8f),
        AppFont("oswald", "Oswald", "fonts/oswald.ttf.xz", boldest = 700, fit = 1.02f),
        AppFont("playfair", "Playfair", "fonts/playfair.ttf.xz", fit = 1.03f),
        AppFont("lora", "Lora", "fonts/lora.ttf.xz", boldest = 700),
        AppFont("cinzel", "Cinzel", "fonts/cinzel.ttf.xz", fit = 0.9f),
        AppFont("jetbrains", "JetBrains Mono", "fonts/jetbrains.ttf.xz", boldest = 800, fit = 0.89f),
        AppFont("pixel", "Pixelify", "fonts/pixel.ttf.xz", boldest = 700, fit = 1.03f),
        AppFont("orbitron", "Orbitron", "fonts/orbitron.ttf.xz", fit = 0.86f),
        AppFont("caveat", "Caveat", "fonts/caveat.ttf.xz", boldest = 700, fit = 1.22f),
        AppFont("system", "Phone font"),
        AppFont("serif", "Serif"),
        AppFont("mono", "Mono", fit = 0.92f),
        AppFont("condensed", "Condensed", fit = 1.05f),
    )

    /** Fonts by the number the interface style stored them under before they had their own setting. */
    private val EARLIER = listOf(DEFAULT, DEFAULT, "system", "serif", "mono", "condensed")

    private var state by mutableStateOf(FontChoice())
    private var addedFonts by mutableStateOf<List<AppFont>>(emptyList())
    private var loaded = false

    /** The fonts in use. */
    val choice: FontChoice get() = state

    /** Fonts the listener added, oldest first. */
    val added: List<AppFont> get() = addedFonts

    /** Reads the stored choice once per process. */
    @JvmStatic
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        read(context)
    }

    /**
     * Reads the choice again after a backup was restored. A backup of a version whose fonts were
     * part of the interface style does not hold them ([held] is false); the font of the restored
     * style applies then.
     */
    @JvmStatic
    fun restored(context: Context, held: Boolean) {
        if (!held) prefs(context).edit().remove(KEY_TEXT).remove(KEY_TITLES).commit()
        loaded = true
        val before = state
        read(context)
        if (state != before) Restyle.changed()
    }

    private fun read(context: Context) {
        val app = context.applicationContext ?: context
        addedFonts = readAdded(app)
        val p = prefs(app)
        val text = p.getString(KEY_TEXT, null) ?: earlier(app)
        state = clean(FontChoice(text, p.getString(KEY_TITLES, "").orEmpty(), p.getFloat(KEY_SIZE, 1f)))
    }

    /** The font picked in the interface style by earlier versions, which now applies to the whole app. */
    private fun earlier(context: Context): String =
        runCatching { EARLIER[Looks.active(context).i(Looks.FONT)] }.getOrDefault(DEFAULT)

    /** Stores [next] and applies it at once. */
    fun save(context: Context, next: FontChoice) {
        load(context)
        val value = clean(next)
        prefs(context).edit()
            .putString(KEY_TEXT, value.text)
            .putString(KEY_TITLES, value.titles)
            .putFloat(KEY_SIZE, value.size)
            .apply()
        if (value == state) return
        state = value
        Restyle.changed()
    }

    /** The font with [id], or Montserrat when there is none, for example after its file was removed. */
    fun font(id: String): AppFont =
        BUILT_IN.firstOrNull { it.id == id } ?: addedFonts.firstOrNull { it.id == id } ?: BUILT_IN[0]

    private fun clean(c: FontChoice): FontChoice {
        val text = font(c.text).id
        val titles = if (c.titles.isEmpty()) "" else font(c.titles).id.takeIf { it != text }.orEmpty()
        val size = if (c.size.isFinite()) c.size.coerceIn(SMALLEST, LARGEST) else 1f
        return FontChoice(text, titles, Math.round(size * 100f) / 100f)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- Compose -----------------------------------------------------------------------------

    private val families = HashMap<String, FontFamily>()

    /** The family of all text, for [AppSans]. */
    internal val sans: FontFamily get() = family(font(state.text))

    /** The family of headings, for [AppTitle]. */
    internal val title: FontFamily
        get() = font(state.titles.ifEmpty { state.text }).let { if (it.id == DEFAULT) MontserratTitle else family(it) }

    /**
     * The family of the mini player's two lines: the phone's sans-serif with the default font, as
     * these lines have always been drawn, and the chosen font otherwise.
     */
    val compact: FontFamily get() = if (state.text == DEFAULT) FontFamily.SansSerif else sans

    /** How much text is scaled: the listener's size times what the chosen font needs to fit. */
    val scale: Float get() = state.size * font(state.text).fit

    /** The Compose family that draws [font] in every weight it has. */
    fun family(font: AppFont): FontFamily = synchronized(families) {
        families.getOrPut(font.id) {
            when {
                font.id == DEFAULT -> MontserratSans
                font.asset != null || font.file != null -> FontFamily(weightsOf(font).map { FaceFont(font, FontWeight(it), it) })
                font.id == "serif" -> FontFamily.Serif
                font.id == "mono" -> FontFamily.Monospace
                font.id == "condensed" -> DeviceFontFamilyName("sans-serif-condensed").let {
                    FontFamily(Font(it, FontWeight.Normal), Font(it, FontWeight.Bold))
                }
                else -> FontFamily.Default
            }
        }
    }

    private fun weightsOf(font: AppFont): List<Int> =
        if (font.lightest == font.boldest) listOf(font.lightest.coerceIn(100, 900)) else WEIGHTS.filter { it in font.lightest..font.boldest }

    private var typographyFor: Pair<FontFamily, FontFamily>? = null
    private var typography: Typography? = null

    /** Material text styles in the chosen fonts. */
    internal fun typography(): Typography {
        val key = sans to title
        typography?.let { if (typographyFor == key) return it }
        return typographyOf(TextStyle(fontFamily = key.first), TextStyle(fontFamily = key.second, fontWeight = FontWeight.Bold)).also {
            typography = it
            typographyFor = key
        }
    }

    // ---- Views -------------------------------------------------------------------------------

    private val faces = Collections.synchronizedMap(HashMap<String, Typeface>())

    /** The chosen font for a View, in [weight] from 100 to 900; [heading] takes the font of headings. */
    @JvmStatic
    @JvmOverloads
    fun face(context: Context, weight: Int, heading: Boolean = false): Typeface {
        load(context)
        return face(context, font(if (heading && state.titles.isNotEmpty()) state.titles else state.text), weight)
    }

    /** Montserrat in [weight] from 100 to 900, for pictures that keep their look whatever font the listener picks. */
    @JvmStatic
    fun montserrat(context: Context, weight: Int): Typeface = face(context, font(DEFAULT), weight)

    /** [font] in [weight] from 100 to 900, one copy for Views and Compose texts together. */
    internal fun face(context: Context, font: AppFont, weight: Int): Typeface =
        faces.getOrPut("${font.id}/$weight") { build(context, font, weight) }

    private fun build(context: Context, font: AppFont, weight: Int): Typeface = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@runCatching buildOlder(context, font, weight)
        val shown = weight.coerceIn(font.lightest, font.boldest)
        val source = when {
            font.asset != null -> bundled(context, font.asset)
            font.file != null -> android.graphics.fonts.Font.Builder(font.file)
            else -> null
        }
        if (source == null) {
            val base = when (font.id) {
                "serif" -> Typeface.SERIF
                "mono" -> Typeface.MONOSPACE
                "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
                else -> Typeface.DEFAULT
            }
            return@runCatching Typeface.create(base, weight, false)
        }
        source.setWeight(shown)
        if (font.lightest != font.boldest) source.setFontVariationSettings("'wght' $shown")
        val family = android.graphics.fonts.FontFamily.Builder(source.build()).build()
        Typeface.CustomFallbackBuilder(family)
            .setSystemFallback("sans-serif")
            .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
            .build()
    }.getOrElse { Typeface.create(Typeface.DEFAULT, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) }

    /** [build] for Android 8 and 9. */
    private fun buildOlder(context: Context, font: AppFont, weight: Int): Typeface {
        val file = font.file ?: font.asset?.let { unpacked(context, it) }
        if (file == null) {
            val style = if (weight >= 600) Typeface.BOLD else Typeface.NORMAL
            return when (font.id) {
                "serif" -> Typeface.create(Typeface.SERIF, style)
                "mono" -> Typeface.create(Typeface.MONOSPACE, style)
                "condensed" -> Typeface.create("sans-serif-condensed", style)
                // The system's own font has a family for each of its weights.
                else -> when {
                    weight >= 850 -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                    weight >= 600 -> Typeface.create("sans-serif", Typeface.BOLD)
                    weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    weight < 400 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                    else -> Typeface.create("sans-serif", Typeface.NORMAL)
                }
            }
        }
        val source = Typeface.Builder(file).setWeight(weight).setItalic(false).setFallback("sans-serif")
        if (font.lightest != font.boldest) source.setFontVariationSettings("'wght' ${weight.coerceIn(font.lightest, font.boldest)}")
        return source.build() ?: throw IOException("Font ${font.id} cannot be read")
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun bundled(context: Context, asset: String): android.graphics.fonts.Font.Builder = try {
        android.graphics.fonts.Font.Builder(unpacked(context, asset))
    } catch (_: IOException) {
        // Without room for the file, the font is drawn from memory.
        val data = read(context, asset)
        android.graphics.fonts.Font.Builder(ByteBuffer.allocateDirect(data.size).apply { put(data); flip() })
    }

    /**
     * The file of a bundled font, which the APK holds compressed. It is written when the font is
     * needed for the first time after an update. All weights share the file, and the system reads
     * the parts in use from it, so the font takes no memory of the app.
     */
    @Synchronized
    private fun unpacked(context: Context, asset: String): File {
        // The system empties this folder when the app is updated.
        val file = File(context.codeCacheDir, asset.substringAfterLast('/').removeSuffix(PACKED))
        if (!file.exists()) {
            val partial = File(file.path + ".partial")
            partial.outputStream().use { output ->
                output.write(read(context, asset))
                output.fd.sync()
            }
            if (!partial.renameTo(file)) throw IOException("No copy of $asset")
        }
        return file
    }

    private fun read(context: Context, asset: String): ByteArray =
        context.assets.open(asset).use { XZInputStream(it).readBytes() }

    /** The fonts are packaged as XZ by the packed-assets plugin in build-logic. */
    private const val PACKED = ".xz"

    /** Unpacks all bundled fonts, so a list of them scrolls without waiting. Runs on a background thread. */
    fun unpackAll(context: Context) = BUILT_IN.mapNotNull { it.asset }.forEach { asset -> runCatching { unpacked(context, asset) } }

    // ---- Fonts the listener adds -------------------------------------------------------------

    private fun folder(context: Context) = File(context.filesDir, "fonts")

    private fun readAdded(context: Context): List<AppFont> =
        folder(context).listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in EXTENSIONS }
            .sortedBy { it.lastModified() }
            .mapNotNull { fromFile(it) }

    private val EXTENSIONS = setOf("ttf", "otf")

    private fun fromFile(file: File): AppFont? {
        val info = FontFile.read(file) ?: return null
        return AppFont(
            id = ADDED + file.name,
            name = info.name.ifBlank { file.nameWithoutExtension },
            file = file,
            lightest = info.lightest.coerceAtLeast(400).coerceAtMost(info.boldest),
            boldest = info.boldest,
        )
    }

    /**
     * Copies the font at [uri] into the app and returns it, or null when the file is not a TrueType
     * or OpenType font the phone can draw. Runs on a background thread.
     */
    fun add(context: Context, uri: Uri): AppFont? {
        val app = context.applicationContext
        val dir = folder(app).apply { mkdirs() }
        val temporary = File(dir, "adding.tmp")
        try {
            val stream = app.contentResolver.openInputStream(uri) ?: return null
            stream.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE_BYTES) return null
                        output.write(buffer, 0, n)
                    }
                }
            }
            val info = FontFile.read(temporary) ?: return null
            if (!drawable(temporary)) return null
            val display = info.name.ifBlank { displayName(app, uri).substringBeforeLast('.') }
            val target = File(dir, fileBase(display) + if (info.postscript) ".otf" else ".ttf")
            // Keep the old file until the new one is in place, so a failed rename loses nothing.
            val replaced = File(dir, target.name + ".old")
            if (replaced.exists()) replaced.delete()
            if (target.exists() && !target.renameTo(replaced)) return null
            if (!temporary.renameTo(target)) {
                if (replaced.exists()) replaced.renameTo(target)
                return null
            }
            replaced.delete()
            val font = fromFile(target) ?: return null
            synchronized(families) { families.remove(font.id) }
            synchronized(faces) { faces.keys.removeAll { it.startsWith(font.id + "/") } }
            addedFonts = readAdded(app)
            Restyle.changed()
            return font
        } catch (_: Exception) {
            return null
        } finally {
            temporary.delete()
        }
    }

    /** The phone's own font reader has the last word on whether [file] can be drawn. */
    internal fun drawable(file: File): Boolean = try {
        // The reader for single fonts came with Android 10.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) android.graphics.fonts.Font.Builder(file).build() != null
        else Typeface.Builder(file).build() != null
    } catch (_: Exception) {
        false
    }

    /** The name of the file that keeps the font called [display], without its ending. Fonts with different names have different files. */
    internal fun fileBase(display: String): String =
        display.replace(Regex("[^\\p{L}\\p{M}\\p{N} _-]"), "").trim().ifBlank { "Font" }.take(40)

    /** Deletes a font the listener added. Text set in it goes back to Montserrat. */
    fun remove(context: Context, font: AppFont) {
        val file = font.file ?: return
        file.delete()
        addedFonts = readAdded(context.applicationContext)
        save(context, state)
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull().orEmpty()
}
