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
package com.music.spotui.extensions

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Host-owned in-app browser sheet used by sandboxed extensions that declare a `signInUrl`.
 *
 * When navigation reaches `signInDoneUrlPrefix`, captured cookies for the extension's domain
 * are stored directly inside that extension's private [ExtensionStorage] folder and the
 * extension runtime is notified.
 */
class ExtensionSignInActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webView: WebView? = null
    private var extensionId: String = ""
    private var signInUrl: String = ""
    private var doneUrlPrefix: String = ""
    private var completed = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        extensionId = intent.getStringExtra(EXTRA_EXTENSION_ID).orEmpty()
        val displayName = intent.getStringExtra(EXTRA_EXTENSION_NAME).orEmpty().ifBlank { extensionId }
        signInUrl = intent.getStringExtra(EXTRA_SIGN_IN_URL).orEmpty()
        doneUrlPrefix = intent.getStringExtra(EXTRA_DONE_URL_PREFIX).orEmpty()

        if (extensionId.isBlank() || !signInUrl.startsWith("https://")) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 32, 24, 24)
            setBackgroundColor(Color.parseColor("#1C1C1E"))
        }
        val titleView = TextView(this).apply {
            text = "${Lang.t("Sign in")} · $displayName"
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val doneBtn = Button(this).apply {
            text = Lang.t("Done")
            setOnClickListener { captureCookiesAndFinish(webView?.url ?: signInUrl) }
        }
        val cancelBtn = Button(this).apply {
            text = Lang.t("Cancel")
            setOnClickListener { finish() }
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(doneBtn)
        bar.addView(cancelBtn)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val wv = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    if (doneUrlPrefix.isNotEmpty() && target.startsWith(doneUrlPrefix)) {
                        checkAndCompleteIfSignedIn(target)
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val loaded = url.orEmpty()
                    if (doneUrlPrefix.isNotEmpty() && loaded.startsWith(doneUrlPrefix)) {
                        checkAndCompleteIfSignedIn(loaded)
                    }
                }
            }
        }
        webView = wv
        root.addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        wv.loadUrl(signInUrl)
    }

    private fun checkAndCompleteIfSignedIn(url: String) {
        if (completed) return
        val cookies = CookieManager.getInstance().getCookie(url).orEmpty()
        val hasSession = cookies.contains("SAPISID=") ||
            cookies.contains("SID=") ||
            cookies.contains("session", ignoreCase = true) ||
            cookies.contains("token", ignoreCase = true)
        if (hasSession) {
            captureCookiesAndFinish(url)
        }
    }

    private fun captureCookiesAndFinish(url: String) {
        if (completed) return
        completed = true
        val cm = CookieManager.getInstance()
        val cookies = listOfNotNull(
            cm.getCookie(url)?.takeIf { it.isNotBlank() },
            cm.getCookie(signInUrl)?.takeIf { it.isNotBlank() },
        ).firstOrNull().orEmpty()

        val host = SpotishitPlugins.host
        if (host != null && cookies.isNotBlank()) {
            val broker = host.bundleRepository.storageBrokerFor(extensionId)
            broker.putString(ExtensionStorage.KEY_AUTH_COOKIES, cookies)
            broker.reloadFromDisk()
            host.bindingManager.clearStatus(extensionId)
            scope.launch {
                host.bindingManager.notifyHostAuthenticationChanged(
                    serviceId = extensionId,
                    expiresAtEpochMs = 0L,
                    signedOut = false,
                )
                onAuthUpdated?.invoke(extensionId)
            }
        }
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_EXTENSION_ID = "extension_id"
        const val EXTRA_EXTENSION_NAME = "extension_name"
        const val EXTRA_SIGN_IN_URL = "sign_in_url"
        const val EXTRA_DONE_URL_PREFIX = "done_url_prefix"

        @Volatile
        internal var onAuthUpdated: ((String) -> Unit)? = null

        fun createIntent(
            context: Context,
            extensionId: String,
            extensionName: String,
            signInUrl: String,
            doneUrlPrefix: String?,
        ): Intent = Intent(context, ExtensionSignInActivity::class.java).apply {
            putExtra(EXTRA_EXTENSION_ID, extensionId)
            putExtra(EXTRA_EXTENSION_NAME, extensionName)
            putExtra(EXTRA_SIGN_IN_URL, signInUrl)
            putExtra(EXTRA_DONE_URL_PREFIX, doneUrlPrefix.orEmpty())
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
