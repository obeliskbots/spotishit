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
package com.music.spotui.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import com.music.spotui.net.SharedHttp
import com.music.spotui.stream.Lang
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The [version] that the release feed offers for this build: its [link] and, when the feed names it, its SHA-256 [sum]. */
data class AppRelease(val version: String, val link: String, val sum: String)

/**
 * Updates the app from inside: "Update" loads the offered version and hands it to Android's installer,
 * which asks the listener and accepts only a file with the signature of the installed app. All calls
 * are made on the main thread.
 */
object AppUpdate {
    private const val TAG = "SpotishitUpdate"

    enum class Phase { IDLE, LOADING, READY, INSTALLING }

    var phase = Phase.IDLE
        private set

    /** How much of the file was loaded, from 0 to 100. */
    var percent = 0
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loading: Job? = null
    private val publishLock = Any()
    private var generation = 0L
    private var downloadCall: okhttp3.Call? = null
    private fun stopLoading() {
        val call = synchronized(publishLock) {
            generation++
            downloadCall.also { downloadCall = null }
        }
        loading?.cancel()
        call?.cancel()
    }
    private var changed: Runnable? = null

    /** What to do when the installer refuses the file: the listener gets it with the browser then. */
    private var otherwise: Runnable? = null

    /** What was given to the installer together with an [InstallProfile], until it answers. */
    @Volatile
    private var withProfile: File? = null

    private var returnedBefore = false

    /** Sets what is told about every change; the card on Home shows it. */
    @JvmStatic
    fun listen(listener: Runnable) {
        changed = listener
    }

    /** Ends that, unless another card took the place of [listener] already. */
    @JvmStatic
    fun unlisten(listener: Runnable) {
        if (changed === listener) changed = null
    }

    /** The text of the button. */
    @JvmStatic
    fun label(): String = when (phase) {
        Phase.IDLE -> Lang.t("Update")
        Phase.LOADING -> Lang.format("Downloading… {}%", percent)
        Phase.READY -> Lang.t("Install")
        Phase.INSTALLING -> Lang.t("Installing…")
    }

    /**
     * The button was pressed: loads [release] and installs it, or installs what is loaded already.
     * [browser] opens the download in the browser instead when that does not work.
     */
    @JvmStatic
    fun press(context: Context, release: AppRelease, browser: Runnable) {
        val app = context.applicationContext
        otherwise = browser
        when (phase) {
            Phase.IDLE -> load(app, release)
            Phase.READY -> install(app, release)
            Phase.LOADING -> stopLoading().also { show(Phase.IDLE) }
            // The installer's question may have been covered; it is asked again.
            Phase.INSTALLING -> install(app, release)
        }
    }

    private fun load(app: Context, release: AppRelease) {
        stopLoading()
        val request = synchronized(publishLock) { generation }
        show(Phase.LOADING, 0)
        loading = scope.launch {
            val file = file(app, release)
            try {
                withContext(Dispatchers.IO) {
                    if (!fits(app, file, release)) fetch(app, file, release, request)
                    ensureActive()
                    if (!fits(app, file, release)) {
                        synchronized(publishLock) { if (generation == request) file.delete() }
                        throw IOException("not the file that was offered")
                    }
                }
            } catch (error: IOException) {
                // A connection can also end after the listener stopped the download; that is no news.
                ensureActive()
                Log.w(TAG, "not loaded: ${error.message}")
                show(Phase.IDLE)
                AppNotice.error(Lang.t("Download failed. Try again."))
                return@launch
            }
            show(Phase.READY, 100)
            // Android shows the installer's question only over an app that is in front.
            if (UpdateNotice.inFront()) install(app, release)
        }
    }

    private suspend fun fetch(app: Context, file: File, release: AppRelease, request: Long) = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        // It has a name of its own: a download that was stopped may still wait for its connection.
        val part = File.createTempFile("update", ".apk", file.parentFile)
        try {
            val call = SharedHttp.base.newCall(Request.Builder().url(release.link).build())
            synchronized(publishLock) {
                if (generation != request) throw kotlinx.coroutines.CancellationException("Update replaced")
                downloadCall = call
            }
            call.execute().use { answer ->
                if (!answer.isSuccessful) throw IOException("HTTP ${answer.code}")
                val length = answer.body.contentLength()
                answer.body.byteStream().use { source ->
                    part.outputStream().use { target ->
                        val piece = ByteArray(PIECE)
                        var came = 0L
                        while (true) {
                            ensureActive()
                            val read = source.read(piece)
                            if (read < 0) break
                            target.write(piece, 0, read)
                            came += read
                            val now = if (length > 0L) (came * 100 / length).toInt() else 0
                            if (now != percent) withContext(Dispatchers.Main) { show(Phase.LOADING, now) }
                        }
                    }
                }
            }
            ensureActive()
            if (!fits(app, part, release)) throw IOException("Inconsistent update")
            synchronized(publishLock) {
                ensureActive()
                if (generation != request) throw kotlinx.coroutines.CancellationException("Update replaced")
                java.nio.file.Files.move(part.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            Unit
        } finally {
            synchronized(publishLock) { if (generation == request) downloadCall = null }
            part.delete()
        }
    }

    /** Whether [file] is the whole [release] of this app. */
    private fun fits(app: Context, file: File, release: AppRelease): Boolean {
        if (!file.isFile || release.sum.isNotEmpty() && !release.sum.equals(sumOf(file), ignoreCase = true)) return false
        val about = app.packageManager.getPackageArchiveInfo(file.path, 0) ?: return false
        return about.packageName == app.packageName && about.versionName == release.version
    }

    internal fun sumOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val piece = ByteArray(PIECE)
            while (true) {
                val read = source.read(piece)
                if (read < 0) break
                digest.update(piece, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun install(app: Context, release: AppRelease) {
        show(Phase.INSTALLING, 100)
        scope.launch {
            val file = file(app, release)
            // Only a whole file has this name. There is none when a newer version was offered since.
            if (!withContext(Dispatchers.IO) { file.isFile }) return@launch load(app, release)
            handOver { hand(app, file) }
        }
    }

    /** Runs [work], which gives the file to the installer, and tells the listener when that is not possible. */
    private suspend fun handOver(work: () -> Unit) = try {
        withContext(Dispatchers.IO) { work() }
    } catch (error: IOException) {
        refused("not handed over: ${error.message}")
    } catch (error: SecurityException) {
        refused("not allowed: ${error.message}")
    }

    /** Gives [file] to Android's installer. The [InstallProfile] only makes the new version faster, so the file goes alone without it. */
    private fun hand(app: Context, file: File) {
        val profile = runCatching { InstallProfile.of(file) }.onFailure { Log.w(TAG, "no profile: ${it.message}") }.getOrNull()
        if (profile != null) {
            withProfile = file
            if (runCatching { give(app, file, profile) }.onFailure { Log.w(TAG, "again without the profile: ${it.message}") }.isSuccess) return
        }
        withProfile = null
        give(app, file, null)
    }

    /** Gives [file], with [profile] if there is one, to Android's installer, which reports to [InstallAnswer]. */
    private fun give(app: Context, file: File, profile: ByteArray?) {
        val installer = app.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0L, file.length()).use { target ->
                    file.inputStream().use { it.copyTo(target) }
                    session.fsync(target)
                }
                if (profile != null) {
                    session.openWrite("base.dm", 0L, profile.size.toLong()).use { target ->
                        target.write(profile)
                        session.fsync(target)
                    }
                }
                // The installer adds its answer to the intent.
                val changeable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val answer = PendingIntent.getBroadcast(
                    app, 0, Intent(app, InstallAnswer::class.java), PendingIntent.FLAG_UPDATE_CURRENT or changeable,
                )
                session.commit(answer.intentSender)
            }
        } catch (error: Exception) {
            // Android would keep the session, with a copy of the file, for days.
            runCatching { installer.abandonSession(id) }
            throw error
        }
    }

    /**
     * The listener is back at the app, so no question of the installer is in front. A session that is left
     * then was made before the app ended, and Android would keep its copy of the file for days. Android does
     * not tell either when its page about the permission to install apps was closed, and without that
     * permission nothing is being installed.
     */
    @JvmStatic
    fun returned(context: Context) {
        if (!returnedBefore) {
            returnedBefore = true
            if (phase == Phase.IDLE) {
                val installer = context.packageManager.packageInstaller
                val left = installer.mySessions
                if (left.isNotEmpty()) scope.launch(Dispatchers.IO) { left.forEach { runCatching { installer.abandonSession(it.sessionId) } } }
            }
        }
        if (phase == Phase.INSTALLING && !context.packageManager.canRequestPackageInstalls()) declined()
    }

    /** The listener said no: the file stays for another try. */
    internal fun declined() = show(Phase.READY, 100)

    /** The installer answered that the installation failed. When that was for the profile, the file goes to it once more, alone. */
    internal fun failed(context: Context, why: String?) {
        val file = withProfile
        withProfile = null
        if (file == null || why?.contains(BAD_PROFILE) != true) return refused(why)
        val app = context.applicationContext
        scope.launch { handOver { give(app, file, null) } }
    }

    /** The installer does not take the file. */
    internal fun refused(why: String?) {
        Log.w(TAG, "not installed: $why")
        show(Phase.IDLE)
        otherwise?.run()
        otherwise = null
    }

    /** Removes what an update left behind. */
    internal fun clean(context: Context) {
        folder(context).deleteRecursively()
    }

    private fun show(next: Phase, loaded: Int = 0) {
        phase = next
        percent = loaded
        changed?.run()
    }

    private fun folder(context: Context) = File(context.cacheDir, "update")

    private fun file(context: Context, release: AppRelease) = File(folder(context), "spotishit-${release.version}.apk")

    private const val PIECE = 64 * 1024

    /** How Android's installer names a profile that it does not take. */
    private const val BAD_PROFILE = "INSTALL_FAILED_BAD_DEX_METADATA"
}

/** Hears from Android's installer how the update of [AppUpdate] goes. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { AppUpdate.refused(it.message) }
            }
            // The app is replaced and ends.
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdate.declined()
            else -> AppUpdate.failed(context, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
