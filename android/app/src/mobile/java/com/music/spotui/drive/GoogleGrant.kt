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

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Access to the listener's Google Drive through the sign-in sheet of Google Play services. The app
 * asks for the files it creates itself and for its own hidden folder, nothing else. Google Play
 * services keep the access; the app only receives tokens that last about an hour.
 */
internal object GoogleGrant {
    private const val FILES = "https://www.googleapis.com/auth/drive.file"
    private const val HIDDEN = "https://www.googleapis.com/auth/drive.appdata"
    private const val WAIT_S = 20L

    sealed interface Answer {
        /** Access was given; [token] signs the requests. */
        class Granted(val token: String) : Answer

        /** The listener has to choose an account first, on the sheet that [sheet] opens. */
        class Ask(val sheet: PendingIntent) : Answer

        /** The listener closed the sheet or left out a permission it needs. */
        data object Refused : Answer

        /** The phone or the app is not set up for it; [why] is for the log. */
        class Unavailable(val why: String) : Answer
    }

    /** Whether this phone has the Google Play services the sheet comes from. */
    fun available(context: Context): Boolean =
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    /** Asks for access, for the account [email] when it is known. Blocking. */
    fun ask(context: Context, email: String): Answer = answer {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(FILES), Scope(HIDDEN)))
        if (email.isNotBlank()) request.setAccount(Account(email, "com.google"))
        val task = Identity.getAuthorizationClient(context).authorize(request.build())
        Tasks.await(task, WAIT_S, TimeUnit.SECONDS)
    }

    /** What the listener chose on the sheet, from the [data] it returned. */
    fun read(context: Context, data: Intent?): Answer = answer {
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
    }

    /** Has Google Play services forget [token], which the service did not accept. Blocking. */
    fun forget(context: Context, token: String) {
        runCatching {
            val request = ClearTokenRequest.builder().setToken(token).build()
            Tasks.await(Identity.getAuthorizationClient(context).clearToken(request), WAIT_S, TimeUnit.SECONDS)
        }
    }

    private fun answer(ask: () -> AuthorizationResult): Answer = try {
        val result = ask()
        val sheet = result.pendingIntent
        val token = result.accessToken
        when {
            result.hasResolution() && sheet != null -> Answer.Ask(sheet)
            token.isNullOrBlank() || FILES !in result.grantedScopes || HIDDEN !in result.grantedScopes -> Answer.Refused
            else -> Answer.Granted(token)
        }
    } catch (error: Exception) {
        val cause = error.cause ?: error
        val status = (cause as? ApiException)?.statusCode
        if (status == CommonStatusCodes.CANCELED) Answer.Refused
        else Answer.Unavailable("${cause.javaClass.simpleName} $status")
    }
}
