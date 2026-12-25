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

package com.music.spotui.lockscreen

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Lock screen glow: settings, shared files and wallpaper bookkeeping.
 *
 * While the feature is on, [LockGlowWallpaperService] is the device wallpaper. It draws the lyrics
 * glow of the playing song on the lock screen and the user's own pictures otherwise. The pictures
 * are copies of the wallpapers the user had before ("remembered" here), kept in
 * `files/lockglow/`. Turning the feature off puts those pictures back as static wallpapers.
 *
 * The main process writes the playing song to the same folder (see [LockGlowPublisher]) and the
 * wallpaper process reads it; the two talk through package-private broadcasts.
 */
object LockGlow {
    private const val TAG = "LockGlow"
    private const val PREFS = "spotishit_lockglow"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LYRICS = "lyrics"

    /** In [CONFIG_FILE]: whether a battery saving mode is chosen, in which the glow holds still. */
    internal const val KEY_SAVING = "saving"

    /** Main process to wallpaper: the playback position or play state changed. */
    const val ACTION_STATE = "com.music.spotishit.lockglow.STATE"

    /** Main process to wallpaper: the song file, the pictures or the settings changed. */
    const val ACTION_CONFIG = "com.music.spotishit.lockglow.CONFIG"

    /** Wallpaper to main process: send the current state again. */
    const val ACTION_PULL = "com.music.spotishit.lockglow.PULL"

    const val EXTRA_PLAYING = "playing"
    const val EXTRA_POSITION = "position"
    const val EXTRA_AT = "at"
    const val EXTRA_SPEED = "speed"

    const val LOCK_PICTURE = "lock.jpg"
    const val HOME_PICTURE = "home.jpg"
    const val TRACK_FILE = "track.json"
    const val COVER_FILE = "cover.jpg"
    const val CONFIG_FILE = "config.json"

    /** Folder shared by both processes. */
    fun folder(context: Context): File = File(context.applicationContext.filesDir, "lockglow").also { it.mkdirs() }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** True while the user has the feature turned on. */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /** True when the current lyric line is drawn (otherwise the title and artist). */
    fun lyrics(context: Context): Boolean = prefs(context).getBoolean(KEY_LYRICS, true)

    fun setLyrics(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LYRICS, value).apply()
        writeConfig(context)
        LockGlowPublisher.refresh(context)
        notifyWallpaper(context)
        changed()
    }

    internal fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
        writeConfig(context)
        LockGlowPublisher.refresh(context)
        notifyWallpaper(context)
        changed()
    }

    /**
     * Writes the settings to [CONFIG_FILE] for the wallpaper process, which cannot rely on its own
     * copy of the preferences: Android does not reload them across processes.
     */
    internal fun writeConfig(context: Context) {
        runCatching {
            val json = org.json.JSONObject()
                .put(KEY_ENABLED, enabled(context))
                .put(KEY_LYRICS, lyrics(context))
                .put(KEY_SAVING, com.music.spotui.power.PowerMode.saving(context))
                // The lyrics screen's own timing setting applies here too, so both stay in step.
                .put("appOffset", context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).getInt("spicy_lyrics_offset", 0))
            for (setting in Setting.values()) json.put(setting.key, value(context, setting))
            val target = File(folder(context), CONFIG_FILE)
            val temp = File(folder(context), "$CONFIG_FILE.tmp")
            temp.writeText(json.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    /** The battery mode changed: the wallpaper process reads it from [CONFIG_FILE]. */
    fun batteryModeChanged(context: Context) {
        if (!enabled(context)) return
        writeConfig(context)
        notifyWallpaper(context)
    }

    /**
     * Adjustable look of the lyrics on the lock screen, so it can be fitted around the clock,
     * notifications and shortcuts of each phone. Values are whole numbers between [min] and [max].
     */
    enum class Setting(val key: String, val min: Int, val max: Int, val default: Int) {
        /** Height of the line's centre, in percent of the screen height. */
        POSITION("position", 40, 88, 70),
        /** Largest text size in sp; long lines are made smaller to fit. */
        SIZE("size", 18, 44, 30),
        /** Most rows a line may wrap to before its text is made smaller. */
        ROWS("rows", 1, 4, 3),
        /** Space kept free on the left and right, in dp. */
        MARGIN("margin", 12, 80, 32),
        /** 0 left, 1 centre, 2 right. */
        ALIGN("align", 0, 2, 1),
        /** Timing correction in ms; positive shows the lyrics later. */
        OFFSET("offset", -1500, 1500, 0),
        /** Strength of the coloured glow behind the words, in percent. */
        GLOW("glow", 0, 100, 70),
        /** How much the backdrop is darkened behind the text, in percent. */
        DIM("dim", 0, 80, 30),
    }

    fun value(context: Context, setting: Setting): Int =
        prefs(context).getInt(setting.key, setting.default).coerceIn(setting.min, setting.max)

    /** Saves [setting] and tells the wallpaper, which applies it at once. */
    fun set(context: Context, setting: Setting, value: Int) {
        prefs(context).edit().putInt(setting.key, value.coerceIn(setting.min, setting.max)).apply()
        writeConfig(context)
        notifyWallpaper(context)
    }

    /** Puts every style setting back to its default. */
    fun resetStyle(context: Context) {
        val editor = prefs(context).edit()
        for (setting in Setting.values()) editor.remove(setting.key)
        editor.apply()
        writeConfig(context)
        notifyWallpaper(context)
    }

    /** The remembered lock screen picture, or null. */
    fun lockPicture(context: Context): File? = File(folder(context), LOCK_PICTURE).takeIf { it.isFile && it.length() > 0 }

    /** The remembered home screen picture, or null. */
    fun homePicture(context: Context): File? = File(folder(context), HOME_PICTURE).takeIf { it.isFile && it.length() > 0 }

    fun component(context: Context): ComponentName = ComponentName(context, LockGlowWallpaperService::class.java)

    /** True when the wallpaper service is the lock screen wallpaper (or the shared one). */
    fun activeOnLockScreen(context: Context): Boolean {
        val manager = WallpaperManager.getInstance(context)
        val ours = component(context)
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.component == ours ||
                    (manager.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0 && manager.wallpaperInfo?.component == ours)
            } else {
                manager.wallpaperInfo?.component == ours
            }
        }.getOrDefault(false)
    }

    /** True when the wallpaper service is also the home screen wallpaper. */
    fun activeOnHomeScreen(context: Context): Boolean = runCatching {
        WallpaperManager.getInstance(context).wallpaperInfo?.component == component(context)
    }.getOrDefault(false)

    /** True when Android lets this app read the current wallpaper. */
    fun canReadWallpaper(): Boolean = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    /**
     * Copies the current lock screen and home screen wallpapers into [folder]. Returns true when
     * at least the lock screen picture was saved. Nothing is read while this app's own wallpaper
     * is showing, since that is not the user's picture.
     */
    fun rememberCurrentWallpaper(context: Context): Boolean {
        if (!canReadWallpaper()) return false
        val manager = WallpaperManager.getInstance(context)
        val homeIsOurs = activeOnHomeScreen(context)
        val lockIsOurs = activeOnLockScreen(context)
        val home = if (homeIsOurs) null else readWallpaper(manager, WallpaperManager.FLAG_SYSTEM)
        // When the lock screen shares the home wallpaper, Android has no separate lock picture.
        val lock = if (lockIsOurs) null else readWallpaper(manager, WallpaperManager.FLAG_LOCK) ?: home
        var saved = false
        if (lock != null) saved = savePicture(context, LOCK_PICTURE, lock)
        if (home != null) savePicture(context, HOME_PICTURE, home)
        Log.i(TAG, "remembered wallpaper lock=${lock != null} home=${home != null}")
        if (saved) changedPictures(context)
        return saved
    }

    private fun readWallpaper(manager: WallpaperManager, which: Int): Bitmap? = runCatching {
        manager.getWallpaperFile(which)?.use { descriptor ->
            BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor)
        }
    }.onFailure { Log.w(TAG, "wallpaper $which not readable: ${it.javaClass.simpleName}") }.getOrNull()

    /** Saves a picture the user chose for both screens that have no picture yet (lock always). */
    fun rememberPicture(context: Context, picture: Bitmap): Boolean {
        val saved = savePicture(context, LOCK_PICTURE, picture)
        if (saved) changedPictures(context)
        return saved
    }

    private fun savePicture(context: Context, name: String, picture: Bitmap): Boolean = runCatching {
        val screen = context.resources.displayMetrics
        val longest = maxOf(screen.widthPixels, screen.heightPixels, 1).coerceAtLeast(1920)
        val scale = minOf(1f, longest.toFloat() / maxOf(picture.width, picture.height))
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                picture,
                (picture.width * scale).toInt().coerceAtLeast(1),
                (picture.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            picture
        }
        val target = File(folder(context), name)
        val temp = File(folder(context), "$name.tmp")
        FileOutputStream(temp).use { sized.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        true
    }.onFailure { Log.w(TAG, "picture $name not saved", it) }.getOrDefault(false)

    private fun changedPictures(context: Context) {
        notifyWallpaper(context)
        changed()
    }

    /**
     * Turns the feature off: when the wallpaper service is showing, the remembered pictures are
     * set as the static wallpapers again. Returns false when nothing could be restored because no
     * picture was remembered (the wallpaper is then left as it is).
     */
    fun disable(context: Context): Boolean {
        setEnabled(context, false)
        val onLock = activeOnLockScreen(context)
        val onHome = activeOnHomeScreen(context)
        if (!onLock && !onHome) return true
        val lock = lockPicture(context)
        val home = homePicture(context) ?: lock
        if (lock == null && home == null) return false
        val manager = WallpaperManager.getInstance(context)
        return runCatching {
            if (onHome && home != null) {
                // Setting both first replaces the live wallpaper everywhere, then the lock screen
                // gets its own picture when it had one.
                home.inputStream().use { manager.setStream(it, null, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK) }
                if (lock != null && lock != home) {
                    lock.inputStream().use { manager.setStream(it, null, true, WallpaperManager.FLAG_LOCK) }
                }
            } else if (lock != null) {
                lock.inputStream().use { manager.setStream(it, null, true, WallpaperManager.FLAG_LOCK) }
            }
            true
        }.onFailure { Log.w(TAG, "wallpaper not restored", it) }.getOrDefault(false)
    }

    /** Asks the wallpaper process to reload the song file, pictures and settings. */
    fun notifyWallpaper(context: Context) {
        runCatching { context.sendBroadcast(Intent(ACTION_CONFIG).setPackage(context.packageName)) }
    }

    /** Intent of the system screen that sets [LockGlowWallpaperService] as the wallpaper. */
    fun chooserIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component(context))

    /** Called on the main thread after the setup screen changed something; used by Settings. */
    @Volatile
    var onChanged: Runnable? = null

    private val main = Handler(Looper.getMainLooper())

    internal fun changed() {
        main.post { onChanged?.run() }
    }

    /** Short status line for Settings. */
    fun summary(context: Context): String = when {
        !enabled(context) -> "Off"
        activeOnLockScreen(context) -> "On · shows the song while music plays"
        else -> "On · not set as your wallpaper yet"
    }
}
