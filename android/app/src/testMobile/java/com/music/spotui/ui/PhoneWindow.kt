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

package com.music.spotui.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.music.spotui.R
import com.music.spotui.runLeftoverComposeWork
import java.io.File
import java.time.Duration
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * The window of a phone in dp, with the text size and the height of its system bars. One dp is one
 * pixel, or two of them with [fine] for a picture. [buttons] is the height of the navigation
 * buttons, zero with gestures.
 */
internal data class PhoneWindow(
    val width: Int,
    val height: Int,
    val text: Float = 1f,
    val status: Int = 24,
    val buttons: Int = 0,
    val rightToLeft: Boolean = false,
    val fine: Boolean = false,
) {
    override fun toString() = "${width}x$height text $text" + (if (buttons > 0) " buttons" else "") + if (rightToLeft) " rtl" else ""

    /** The part of the window that no system bar covers. */
    val free get() = Rect(0f, status.toFloat(), width.toFloat(), (height - buttons).toFloat())
}

/** A control of a page: its [name], the part that is [seen], its [whole] place, the area that takes [touch] and whether it is said to be [on]. */
internal data class PageControl(val name: String, val seen: Rect, val whole: Rect, val touch: Rect, val path: List<Int>, val on: Boolean? = null) {
    /** Whether a part of it is cut off by its parents or the window. */
    val cut get() = seen.width < whole.width - 0.5f || seen.height < whole.height - 0.5f
}

/**
 * What is wrong with [found], the controls of a page of which [wanted] must be there: missing or cut
 * off, under a system bar, less than [least] dp to touch, or covered by another one.
 */
internal fun PhoneWindow.faults(found: List<PageControl>, wanted: List<String>, least: Float = 40f): List<String> = buildList {
    val free = free
    wanted.filter { name -> found.none { it.name == name } }.forEach { add("$it is missing") }
    found.forEach { control ->
        val name = control.name.ifEmpty { "unnamed at ${control.whole.left.toInt()}" }
        if (control.cut) add("$name is cut off: ${control.seen} of ${control.whole}")
        if (control.seen.top < free.top - 0.5f || control.seen.bottom > free.bottom + 0.5f) add("$name is under a system bar: ${control.seen}")
        if (minOf(control.touch.width, control.touch.height) < least - 0.5f) add("$name takes touches of ${control.touch.size}")
    }
    found.forEachIndexed { i, a ->
        found.drop(i + 1).filter { b -> b.path.last() !in a.path && a.path.last() !in b.path }.forEach { b ->
            val shared = a.seen.intersect(b.seen)
            if (shared.width > 1f && shared.height > 1f) add("${a.name} and ${b.name} lie over each other: $shared")
        }
    }
}

/** Shows [content] in this window and gives the page to [use]. */
internal fun <T> PhoneWindow.open(content: @Composable (ComponentActivity) -> Unit, use: ShownPage.() -> T): T {
    runLeftoverComposeWork()
    RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-${if (width > height) "land" else "port"}-${if (fine) "xhdpi" else "mdpi"}")
    RuntimeEnvironment.setFontScale(text)
    val controller = Robolectric.buildActivity(IconActivity::class.java).setup()
    val activity = controller.get()
    val view = ComposeView(activity)
    view.setContent {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr,
            // As in the app's shell, which adds its own text size and so scales all texts alike.
            LocalDensity provides Density(if (fine) 2f else 1f, text),
        ) { content(activity) }
    }
    activity.setContentView(view)
    ViewCompat.dispatchApplyWindowInsets(
        view,
        WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, status, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, buttons.coerceAtLeast(16)))
            .setInsets(WindowInsetsCompat.Type.tappableElement(), Insets.of(0, status, 0, buttons))
            .build(),
    )
    val page = ShownPage(view)
    page.settle()
    return page.use().also { controller.pause().stop().destroy() }
}

/** The picture [id] of the app from its source file: the paths of a drawable, or the file of a mipmap. Other files give an empty one. */
private fun sourceIcon(id: Int): Bitmap {
    fun nameIn(type: Class<*>) = type.fields.firstOrNull { it.getInt(null) == id }?.name
    nameIn(R.mipmap::class.java)?.let { name ->
        File("src/main/res/mipmap-xxhdpi/$name.webp").takeIf(File::exists)?.let { return BitmapFactory.decodeFile(it.path) }
    }
    val icon = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
    val source = nameIn(R.drawable::class.java)?.let { File("src/main/res/drawable/$it.xml") }?.takeIf(File::exists)?.readText() ?: return icon
    val side = Regex("viewportWidth=\"([\\d.]+)").find(source)?.groupValues?.get(1)?.toFloat() ?: return icon
    val canvas = Canvas(icon).apply { scale(ICON_SIZE / side, ICON_SIZE / side) }
    for (path in Regex("pathData=\"([^\"]+)").findAll(source)) {
        canvas.drawPath(PathParser().parsePathString(path.groupValues[1]).toPath().asAndroidPath(), Paint().apply { color = Color.WHITE; isAntiAlias = true })
    }
    return icon
}

/** A page on the screen, drawn by [view]. */
internal class ShownPage(private val view: View) {
    /** Everything on the page that takes a touch. */
    fun controls(): List<PageControl> = roots(view).flatMap { root -> tree(root.semanticsOwner.rootSemanticsNode, emptyList()) }

    /** The texts that end in an ellipsis. */
    fun shortened(): List<String> = texts { (0 until lineCount).any(::isLineEllipsized) }

    /** The texts of which a line ends inside a word. */
    fun broken(): List<String> = texts { (0 until lineCount - 1).any { layoutInput.text[getLineEnd(it) - 1].isLetter() } }

    private fun texts(which: TextLayoutResult.() -> Boolean): List<String> =
        roots(view).flatMap { all(it.semanticsOwner.unmergedRootSemanticsNode) }.mapNotNull { node ->
            val result = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
            result.firstOrNull()?.takeIf(which)?.layoutInput?.text?.text
        }

    /** Every text on the page, from the top. */
    fun texts(): List<String> =
        roots(view).flatMap { all(it.semanticsOwner.unmergedRootSemanticsNode) }
            .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.map { it.text }

    /** What the page's pictures and marks are called for listeners who cannot see them. */
    fun descriptions(): List<String> =
        roots(view).flatMap { all(it.semanticsOwner.unmergedRootSemanticsNode) }
            .flatMap { it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }

    /** Taps the control that shows [text] or is called so. */
    fun press(text: String) {
        startPress(text)
        settle()
    }

    /** The same without waiting for what follows, so the page can be looked at in between ([pass]). */
    fun startPress(text: String) {
        fun control() = roots(view).flatMap { all(it.semanticsOwner.rootSemanticsNode) }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                (node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text } ||
                    text in node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() })
        }
        until { control() != null }
        checkNotNull(checkNotNull(control()) { "nothing to press named $text" }.config[SemanticsActions.OnClick].action).invoke()
    }

    /** Types [text] into the page's field, in place of what is there. */
    fun type(text: String) {
        val field = roots(view).flatMap { all(it.semanticsOwner.rootSemanticsNode) }.first { it.config.contains(SemanticsActions.SetText) }
        checkNotNull(field.config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
        settle()
    }

    /** The page as it is drawn. */
    fun picture(): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    /** Scrolls the page down by [dp]: the innermost list that goes on below, as a finger does. */
    fun scroll(dp: Float) {
        val lists = roots(view).flatMap { all(it.semanticsOwner.rootSemanticsNode) }.filter { it.config.contains(SemanticsActions.ScrollBy) }
        lists.lastOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { range -> range.value() < range.maxValue() } == true }
            ?.config?.get(SemanticsActions.ScrollBy)?.action?.invoke(0f, dp)
        settle()
    }

    /** Whether the page shows all of [wanted], if need be after a wait ([until]). */
    fun shows(vararg wanted: String): Boolean = until { texts().containsAll(wanted.asList()) }

    /** Lets the page run until [there] is true, which it returns: what a page shows may be read on a thread of its own. Gives up after some seconds. */
    fun until(there: () -> Boolean): Boolean {
        repeat(200) {
            if (there()) return true
            Thread.sleep(20)
            pass(20)
        }
        return there()
    }

    /** Lets the page run for a moment and lays it out again. */
    fun settle() = repeat(3) { pass(100) }

    /** Lets [ms] go by and lays the page out again; without a display nothing else asks for that after a scroll. */
    fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        roots(view).forEach { it.measureAndLayoutForTest() }
    }
}

private fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)

private fun roots(view: View): List<RootForTest> =
    listOfNotNull(view as? RootForTest) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

private fun tree(node: SemanticsNode, above: List<Int>): List<PageControl> {
    val path = above + node.id
    val takesTouch = node.config.contains(SemanticsActions.OnClick) || node.config.contains(SemanticsActions.SetProgress)
    val control = if (!takesTouch) null else PageControl(
        name = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
            .ifBlank { node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString(" ") { it.text } },
        seen = node.boundsInRoot,
        whole = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat())),
        touch = node.touchBoundsInRoot,
        path = path,
        on = node.config.getOrNull(SemanticsProperties.ToggleableState)?.let { it == ToggleableState.On },
    )
    return listOfNotNull(control) + node.children.flatMap { tree(it, path) }
}

/** An activity whose pictures are read from the source files: unit tests run without the app's resources. */
internal class IconActivity : ComponentActivity() {
    private val icons by lazy {
        @Suppress("DEPRECATION")
        object : Resources(super.getResources().assets, super.getResources().displayMetrics, super.getResources().configuration) {
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                if (id ushr 24 == APP_PACKAGE) outValue.string = "picture.png" else super.getValue(id, outValue, resolveRefs)
            }

            override fun getText(id: Int): CharSequence = if (id ushr 24 == APP_PACKAGE) "" else super.getText(id)

            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                if (id ushr 24 == APP_PACKAGE) BitmapDrawable(this, sourceIcon(id)) else super.getDrawable(id, theme)
        }
    }

    override fun getResources(): Resources = icons

    private companion object {
        /** The first byte of the ids of the app's own resources. */
        const val APP_PACKAGE = 0x7f
    }
}

private const val ICON_SIZE = 96
