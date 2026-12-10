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

import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Setup steps for lock screen glow, shown over Settings without a window of its own.
 *
 * Turning the feature on first remembers the user's current background. Android lets an app read
 * the wallpaper only with "All files access"; when that is not granted, the user can grant it or
 * pick the picture instead. Then the system's live wallpaper screen opens with
 * [LockGlowWallpaperService] selected, where the user applies it.
 */
class LockGlowActivity : ComponentActivity() {
    private var step = ""
    private var waitingForAccess = false

    private val pickPicture = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            finishSetup()
        } else if (savePicked(uri)) {
            if (step == ACTION_PICK) finishSetup("Background saved") else turnOn()
        } else {
            toast("That picture could not be opened")
            finishSetup()
        }
    }

    private val chooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (step == ACTION_PREVIEW) {
            finishSetup()
        } else if (LockGlow.activeOnLockScreen(this)) {
            finishSetup("Lock screen glow is on")
        } else {
            finishSetup("Not set yet. Apply it to the lock screen (or home and lock screens) to finish.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        step = intent.getStringExtra(EXTRA_STEP) ?: ACTION_ENABLE
        if (savedInstanceState != null) {
            waitingForAccess = savedInstanceState.getBoolean(STATE_WAITING)
            return
        }
        when (step) {
            ACTION_PICK -> openPicker()
            ACTION_CAPTURE -> capture(thenTurnOn = false)
            ACTION_APPLY, ACTION_PREVIEW -> openChooser()
            else -> if (LockGlow.lockPicture(this) != null && !LockGlow.canReadWallpaper()) turnOn() else capture(thenTurnOn = true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_WAITING, waitingForAccess)
    }

    override fun onResume() {
        super.onResume()
        if (!waitingForAccess) return
        waitingForAccess = false
        if (LockGlow.canReadWallpaper()) capture(thenTurnOn = step != ACTION_CAPTURE) else askForPicture()
    }

    /** Reads the current wallpaper when Android allows it; otherwise offers the alternatives. */
    private fun capture(thenTurnOn: Boolean) {
        if (LockGlow.canReadWallpaper() && LockGlow.rememberCurrentWallpaper(this)) {
            if (thenTurnOn) turnOn() else finishSetup("Background saved")
            return
        }
        if (LockGlow.canReadWallpaper() && LockGlow.lockPicture(this) != null && thenTurnOn) {
            // Spotishit is already the wallpaper; the earlier pictures are kept.
            turnOn()
            return
        }
        askForPicture()
    }

    private fun askForPicture() {
        val canAsk = Build.VERSION.SDK_INT >= 30
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Remember your background")
            .setMessage(
                "Spotishit puts your own lock screen picture back whenever music stops. " +
                    (if (canAsk) "Android only lets apps read the current wallpaper with \"All files access\". You can allow it, or pick the picture yourself." else "Pick the picture you use on your lock screen."),
            )
            .setPositiveButton("Choose picture") { _, _ -> openPicker() }
            .setNegativeButton("Cancel") { _, _ -> finishSetup() }
            .setOnCancelListener { finishSetup() }
        if (canAsk) builder.setNeutralButton("Allow access") { _, _ -> openAccessSettings() }
        builder.show()
    }

    private fun openAccessSettings() {
        waitingForAccess = true
        val specific = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        try {
            startActivity(specific)
        } catch (_: ActivityNotFoundException) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                .onFailure {
                    waitingForAccess = false
                    askForPicture()
                }
        }
    }

    private fun openPicker() {
        runCatching {
            pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure {
            toast("No picture picker is available")
            finishSetup()
        }
    }

    private fun savePicked(uri: Uri): Boolean = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return@runCatching false
        var sample = 1
        while (longest / (sample * 2) >= 2400) sample *= 2
        val picture = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return@runCatching false
        LockGlow.rememberPicture(this, picture)
    }.getOrDefault(false)

    /** Turns the feature on and opens the wallpaper screen unless Spotishit is already shown. */
    private fun turnOn() {
        LockGlow.setEnabled(this, true)
        if (LockGlow.activeOnLockScreen(this)) {
            finishSetup("Lock screen glow is on")
        } else {
            openChooser()
        }
    }

    private fun openChooser() {
        try {
            chooser.launch(LockGlow.chooserIntent(this))
        } catch (_: ActivityNotFoundException) {
            runCatching { chooser.launch(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
                .onSuccess { toast("Choose \"Spotishit lock screen\"") }
                .onFailure { finishSetup("This phone has no live wallpaper screen") }
        }
    }

    private fun finishSetup(message: String? = null) {
        if (message != null) toast(message)
        LockGlow.changed()
        finish()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val EXTRA_STEP = "step"
        private const val STATE_WAITING = "waiting"
        const val ACTION_ENABLE = "enable"
        const val ACTION_PICK = "pick"
        const val ACTION_CAPTURE = "capture"
        const val ACTION_APPLY = "apply"
        const val ACTION_PREVIEW = "preview"

        /** Starts the setup step [step] from [context]. */
        @JvmStatic
        fun start(context: Context, step: String) {
            val intent = Intent(context, LockGlowActivity::class.java).putExtra(EXTRA_STEP, step)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
