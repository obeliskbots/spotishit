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
package com.music.spotui.drive

import android.content.Context
import android.content.Intent
import android.util.Log
import com.music.spotui.threads.Workers
import java.io.IOException

/**
 * The connection with the listener's Google Drive: signing in, the token for requests and signing
 * out. [DriveBackup] keeps the app's own data there, [DriveSongs] the songs that were played.
 */
object Drive {
    private const val TAG = "SpotishitDrive"

    /** A token is asked for again after this time; the service ends it after an hour. */
    private const val TOKEN_MS = 50L * 60L * 1000L

    internal val worker = Workers.single("Spotishit-drive", Thread.MIN_PRIORITY)

    private var token: String? = null
    private var tokenAt = 0L
    private var requests: DriveApi? = null

    /** Whether this phone can be connected at all. */
    @JvmStatic
    fun available(context: Context): Boolean = GoogleGrant.available(context.applicationContext)

    @JvmStatic
    fun connected(context: Context): Boolean = DriveStore.now(context).connected

    /** The requests for the connected account. */
    internal fun api(context: Context): DriveApi = synchronized(this) {
        requests ?: DriveApi(token = { renew -> token(context.applicationContext, renew) }).also { requests = it }
    }

    /** What a step of signing in led to. */
    internal sealed interface Step {
        /** The sheet of Google Play services has to be shown. */
        class Sheet(val intent: android.app.PendingIntent) : Step

        /**
         * Drive is connected; [backups] of other phones, or of an earlier install, were found, and
         * [suggested] is the one that belongs on this phone, if any does.
         */
        class Connected(val backups: List<DriveBackup.Found>, val suggested: DriveBackup.Found?) : Step
        data object Refused : Step
        data object Failed : Step
    }

    /** Starts to sign in; a phone that is connected and has to sign in again keeps its account. Blocking. */
    internal fun connect(context: Context): Step = signIn(context, GoogleGrant.ask(context, DriveStore.now(context).email))

    /** Goes on after the sheet returned [data]. Blocking. */
    internal fun answered(context: Context, data: Intent?): Step = signIn(context, GoogleGrant.read(context, data))

    private fun signIn(context: Context, answer: GoogleGrant.Answer): Step = when (answer) {
        is GoogleGrant.Answer.Ask -> Step.Sheet(answer.sheet)
        is GoogleGrant.Answer.Refused -> Step.Refused
        is GoogleGrant.Answer.Unavailable -> {
            Log.w(TAG, "no access: ${answer.why}")
            Step.Failed
        }
        is GoogleGrant.Answer.Granted -> try {
            keep(answer.token)
            val api = api(context)
            val account = api.account()
            val backups = DriveBackup.others(context, api)
            DriveStore.update(context) {
                it.copy(
                    connected = true, name = account.name, email = account.email, photo = account.photo,
                    used = account.used, limit = account.limit, problem = null,
                )
            }
            Step.Connected(backups, backups.ifEmpty { null }?.let { DriveBackup.suggested(it, DriveListener.used(), DriveListener.markNow(context)) })
        } catch (error: Exception) {
            Log.w(TAG, "signing in failed: ${error.message}")
            Step.Failed
        }
    }

    /** Saves the backup of this phone and looks which songs Drive holds, right after it was connected. */
    internal fun begin(context: Context) {
        val app = context.applicationContext
        worker.execute {
            attempt(app, "backup") { api -> DriveBackup.save(app, api) }
            attempt(app, "songs") { api -> DriveSongs.refresh(app, api) }
            DriveJobs.choicesChanged(app)
        }
    }

    /**
     * Puts the parts [wanted] of the backup [found] on this phone and reads which songs Drive holds.
     * The app has to start again afterwards. A phone that was not used yet goes on with a complete
     * backup of the same model, which is its own from before the app was installed again. Returns
     * whether it worked. Blocking.
     */
    internal fun restore(context: Context, found: DriveBackup.Found, wanted: Set<BackupPart>): Boolean = attempt(context, "restoring") { api ->
        val goOn = wanted.containsAll(found.parts) && DriveBackup.sameModel(found) && !DriveListener.used()
        DriveBackup.restore(context, api, found, wanted, goOn)
        DriveSongs.refresh(context, api)
    }

    /** Ends the connection on this phone. What is in Drive stays there. */
    @JvmStatic
    fun disconnect(context: Context) {
        synchronized(this) { token = null }
        DriveDownloads.cancelAll()
        DriveStore.update(context) {
            DriveStore.State(keepsSongs = it.keepsSongs, mobileData = it.mobileData, chosenRoom = it.chosenRoom)
        }
        DriveStore.forgetSaved(context)
        DriveSongs.forget(context)
        DriveJobs.cancel(context)
    }

    /**
     * The token for a request, or null when the listener has to sign in again. Throws when Google Play
     * services could not be asked, for example without a connection. Blocking.
     */
    internal fun token(context: Context, renew: Boolean): String? = synchronized(this) {
        val known = token
        if (renew && known != null) GoogleGrant.forget(context, known)
        if (!renew && known != null && System.currentTimeMillis() - tokenAt < TOKEN_MS) return known
        val answer = GoogleGrant.ask(context, DriveStore.now(context).email)
        if (answer is GoogleGrant.Answer.Granted) return keep(answer.token)
        token = null
        if (answer is GoogleGrant.Answer.Unavailable) throw IOException("No token: ${answer.why}")
        if (DriveStore.now(context).connected) {
            DriveStore.update(context) { it.copy(problem = DriveStore.Problem.SIGNED_OUT) }
        }
        null
    }

    private fun keep(value: String): String = synchronized(this) {
        token = value
        tokenAt = System.currentTimeMillis()
        value
    }

    /** Runs [work] with the service and notes what stands in the way of saving. Returns whether it worked. */
    internal fun attempt(context: Context, what: String, work: (DriveApi) -> Unit): Boolean = try {
        work(api(context))
        DriveStore.update(context) { it.copy(problem = null) }
        true
    } catch (error: Exception) {
        Log.w(TAG, "$what: ${error.message}")
        val problem = when ((error as? DriveException)?.reason) {
            DriveException.Reason.SIGNED_OUT -> DriveStore.Problem.SIGNED_OUT
            DriveException.Reason.FULL -> DriveStore.Problem.FULL
            else -> null
        }
        if (problem != null) DriveStore.update(context) { it.copy(problem = problem) }
        false
    }
}
