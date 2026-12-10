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

package com.music.spotui.stream

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.music.spotui.lockscreen.LockGlow
import com.music.spotui.lockscreen.LockGlowActivity

/** Settings > Appearance > Lock screen: turns lock screen glow on or off and manages its picture. */
object LockScreenPage {
    const val TITLE = "Lock screen"
    private const val MARKER = "lock-screen-page"

    @JvmStatic
    fun summary(context: Context): String = LockGlow.summary(context)

    /**
     * The lyrics style controls. Every change is saved and sent to the wallpaper at once, so the
     * lock screen (or the wallpaper preview) shows it immediately.
     */
    private fun styleSection(context: Context, host: SoundSettings.Host, content: LinearLayout) {
        SoundSettings.group(context, content, "Lyrics style")
        val intro = SoundSettings.label(
            context,
            "Fit the lyrics around your clock, notifications and shortcuts. Changes apply right away; Preview shows them over your wallpaper.",
            13,
            0,
            SoundSettings.muted(),
        )
        intro.setPadding(SoundSettings.dp(context, 20f), 0, SoundSettings.dp(context, 20f), SoundSettings.dp(context, 4f))
        content.addView(intro, LinearLayout.LayoutParams(-1, -2))

        slider(context, content, LockGlow.Setting.POSITION, SoundIcons.UP, "Height on screen", 1) { "$it% down" }
        slider(context, content, LockGlow.Setting.SIZE, SoundIcons.TEXT_SIZE, "Largest text size", 1) { "$it sp" }
        slider(context, content, LockGlow.Setting.ROWS, SoundIcons.LYRICS, "Rows before the text shrinks", 1) { if (it == 1) "1 row" else "$it rows" }
        slider(context, content, LockGlow.Setting.MARGIN, SoundIcons.CARDS, "Space at the sides", 2) { "$it dp" }

        val heading = SoundSettings.label(context, "Alignment", 16, 0, SoundSettings.text())
        heading.setPadding(SoundSettings.dp(context, 20f), SoundSettings.dp(context, 14f), SoundSettings.dp(context, 20f), SoundSettings.dp(context, 4f))
        content.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val names = arrayOf("Left", "Centre", "Right")
        lateinit var row: LinearLayout
        fun pick(index: Int) {
            LockGlow.set(context, LockGlow.Setting.ALIGN, index)
            SoundSettings.fillChips(context, row, names, index, { pick(it) }, null)
        }
        row = SoundSettings.chips(context, content, names, LockGlow.value(context, LockGlow.Setting.ALIGN), { pick(it) }, null)

        slider(context, content, LockGlow.Setting.OFFSET, SoundIcons.TIMER, "Lyrics timing", 50) { ms ->
            when {
                ms == 0 -> "On time"
                ms > 0 -> String.format(java.util.Locale.ROOT, "%.2f s later", ms / 1000f)
                else -> String.format(java.util.Locale.ROOT, "%.2f s earlier", -ms / 1000f)
            }
        }
        val timingNote = SoundSettings.label(context, "Added to the timing set on the lyrics screen.", 13, 0, SoundSettings.muted())
        timingNote.setPadding(SoundSettings.dp(context, 20f), 0, SoundSettings.dp(context, 20f), SoundSettings.dp(context, 4f))
        content.addView(timingNote, LinearLayout.LayoutParams(-1, -2))
        slider(context, content, LockGlow.Setting.GLOW, SoundIcons.GLOW, "Glow around sung words", 5) { "$it%" }
        slider(context, content, LockGlow.Setting.DIM, SoundIcons.MOON, "Darken behind the text", 5) { "$it%" }

        val buttons = PlaybackSettingsUi.card(context)
        PlaybackSettingsUi.place(
            context,
            buttons,
            PlaybackSettingsUi.button(context, "Preview", true) { LockGlowActivity.start(context, LockGlowActivity.ACTION_PREVIEW) },
            8,
        )
        PlaybackSettingsUi.place(
            context,
            buttons,
            PlaybackSettingsUi.button(context, "Reset style", false) {
                LockGlow.resetStyle(context)
                page(context, host)
            },
            0,
        )
        PlaybackSettingsUi.add(context, content, buttons)
    }

    /** A slider for [setting] in steps of [step], showing its value through [format]. */
    private fun slider(
        context: Context,
        content: LinearLayout,
        setting: LockGlow.Setting,
        icon: Int,
        heading: String,
        step: Int,
        format: (Int) -> String,
    ) {
        val steps = (setting.max - setting.min) / step
        val current = (LockGlow.value(context, setting) - setting.min) / step
        SoundSettings.slider(
            context,
            content,
            icon,
            heading,
            steps,
            current,
            { format(setting.min + it * step) },
            { value, user -> if (user) LockGlow.set(context, setting, setting.min + value * step) },
            null,
        )
    }

    @JvmStatic
    fun page(context: Context, host: SoundSettings.Host) {
        // The setup screen reports back here so the page shows the new state when it closes.
        LockGlow.onChanged = Runnable {
            // Rebuilt only while this page is still the one shown.
            if (host.content().findViewWithTag<View>(MARKER) != null) page(context, host)
        }
        host.open(TITLE, "Appearance") {
            val content = host.content()
            content.addView(View(context).apply { tag = MARKER }, LinearLayout.LayoutParams(0, 0))
            val enabled = LockGlow.enabled(context)
            val active = LockGlow.activeOnLockScreen(context)

            SoundSettings.group(context, content, "Now playing on your lock screen")
            val card = PlaybackSettingsUi.card(context)
            PlaybackSettingsUi.toggle(
                context,
                card,
                "Show the song on the lock screen",
                "The lyrics glow and the current line while music plays. Your own background comes back when the music stops.",
                enabled,
            ) { button, checked ->
                if (checked) {
                    LockGlowActivity.start(context, LockGlowActivity.ACTION_ENABLE)
                } else {
                    val restored = LockGlow.disable(context)
                    SoundSettings.toast(context, if (restored) "Your background is back" else "Turned off. Pick a new wallpaper in your phone's settings.")
                    page(context, host)
                }
                button.isEnabled = true
            }
            if (enabled) {
                PlaybackSettingsUi.toggle(
                    context,
                    card,
                    "Show lyrics",
                    "The current line of synced lyrics. Otherwise the title and artist.",
                    LockGlow.lyrics(context),
                ) { _, checked -> LockGlow.setLyrics(context, checked) }
                val status = PlaybackSettingsUi.status(context)
                status.text = if (active) "Spotishit is your lock screen wallpaper" else "Not set as your wallpaper yet"
                PlaybackSettingsUi.dot(context, status, active)
                card.addView(status)
                if (!active) {
                    PlaybackSettingsUi.place(
                        context,
                        card,
                        PlaybackSettingsUi.button(context, "Set as wallpaper", true) {
                            LockGlowActivity.start(context, LockGlowActivity.ACTION_APPLY)
                        },
                        4,
                    )
                }
            }
            PlaybackSettingsUi.add(context, content, card)
            if (enabled) styleSection(context, host, content)

            SoundSettings.group(context, content, "Your background")
            val pictureCard = PlaybackSettingsUi.card(context)
            val picture = LockGlow.lockPicture(context)
            if (picture != null) {
                val preview = ImageView(context)
                preview.scaleType = ImageView.ScaleType.CENTER_CROP
                preview.clipToOutline = true
                preview.background = GradientDrawable().apply { cornerRadius = SoundSettings.dp(context, 18f).toFloat() }
                runCatching {
                    val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                    preview.setImageBitmap(BitmapFactory.decodeFile(picture.absolutePath, options))
                }
                val params = LinearLayout.LayoutParams(SoundSettings.dp(context, 120f), SoundSettings.dp(context, 240f))
                params.topMargin = SoundSettings.dp(context, 8f)
                params.gravity = android.view.Gravity.CENTER_HORIZONTAL
                pictureCard.addView(preview, params)
            }
            val note = SoundSettings.label(
                context,
                if (picture != null) "Shown when the music stops and on your home screen." else "No picture remembered yet.",
                13,
                0,
                SoundSettings.muted(),
            )
            note.textAlignment = View.TEXT_ALIGNMENT_CENTER
            note.setPadding(0, SoundSettings.dp(context, 12f), 0, SoundSettings.dp(context, 4f))
            pictureCard.addView(note, LinearLayout.LayoutParams(-1, -2))
            PlaybackSettingsUi.place(
                context,
                pictureCard,
                PlaybackSettingsUi.button(context, "Choose a picture", false) {
                    LockGlowActivity.start(context, LockGlowActivity.ACTION_PICK)
                },
                8,
            )
            if (!active) {
                PlaybackSettingsUi.place(
                    context,
                    pictureCard,
                    PlaybackSettingsUi.button(context, "Use my current wallpaper", false) {
                        LockGlowActivity.start(context, LockGlowActivity.ACTION_CAPTURE)
                    },
                    0,
                )
            }
            PlaybackSettingsUi.add(context, content, pictureCard)
        }
    }
}
