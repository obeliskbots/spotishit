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
package com.music.spotui.orpheon

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Isolated WebView activity for Orpheon `myspoti.auth.open({ url, callback })` flows.
 *
 * Loads the extension's requested HTTPS URL in a WebView, watches for navigation to the
 * declared callback URL or custom scheme prefix (for example `spotiflac://session-grant` or
 * an OAuth redirect), and delivers `{ id, url }` back to the extension's `auth` event listener.
 */
class OrpheonAuthActivity : Activity() {

    private var extensionId: String = ""
    private var requestId: String = ""
    private var callbackPrefix: String = ""
    private var delivered = false
    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(12, 12, 14)

        extensionId = intent.getStringExtra(EXTRA_EXTENSION_ID).orEmpty()
        requestId = intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty()
        callbackPrefix = intent.getStringExtra(EXTRA_CALLBACK).orEmpty()
        val startUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val displayName = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Extension verification" }

        if (extensionId.isBlank() || requestId.isBlank() || startUrl.isBlank() || callbackPrefix.isBlank()) {
            deliverError("invalid-request")
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(12, 12, 14))
        }
        val density = resources.displayMetrics.density
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.rgb(235, 235, 240))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (14 * density).toInt(), (4 * density).toInt())
            setOnClickListener {
                deliverError("cancelled")
                finish()
            }
        }
        val title = TextView(this).apply {
            text = displayName
            textSize = 16f
            setTextColor(Color.rgb(242, 242, 245))
            setTypeface(typeface, Typeface.BOLD)
        }
        header.addView(close)
        header.addView(title)
        root.addView(header)

        val view = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    if (matchesCallback(target)) {
                        deliverUrl(target)
                        finish()
                        return true
                    }
                    return false
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val target = url.orEmpty()
                    if (matchesCallback(target)) {
                        deliverUrl(target)
                        finish()
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    val target = url.orEmpty()
                    if (matchesCallback(target)) {
                        view?.stopLoading()
                        deliverUrl(target)
                        finish()
                    }
                }
            }
        }
        webView = view
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        view.loadUrl(startUrl)
    }

    override fun onDestroy() {
        if (!delivered) {
            deliverError("cancelled")
        }
        runCatching {
            webView?.stopLoading()
            webView?.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun matchesCallback(address: String): Boolean {
        if (!address.startsWith(callbackPrefix, ignoreCase = false)) return false
        if (address.length == callbackPrefix.length) return true
        val next = address[callbackPrefix.length]
        val last = callbackPrefix.last()
        return next in "?#/&" || last in "?#/&="
    }

    private fun deliverUrl(url: String) {
        if (delivered) return
        delivered = true
        OrpheonRuntime.deliverAuth(extensionId, mapOf("id" to requestId, "url" to url))
    }

    private fun deliverError(error: String) {
        if (delivered) return
        delivered = true
        OrpheonRuntime.deliverAuth(extensionId, mapOf("id" to requestId, "error" to error))
    }

    companion object {
        private const val EXTRA_EXTENSION_ID = "extension_id"
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val EXTRA_URL = "url"
        private const val EXTRA_CALLBACK = "callback"
        private const val EXTRA_NAME = "name"

        /** Launches the isolated auth WebView for an Orpheon extension. */
        fun launch(
            context: Context,
            extensionId: String,
            extensionName: String,
            requestId: String,
            url: String,
            callback: String,
        ) {
            val intent = Intent(context, OrpheonAuthActivity::class.java).apply {
                putExtra(EXTRA_EXTENSION_ID, extensionId)
                putExtra(EXTRA_NAME, extensionName)
                putExtra(EXTRA_REQUEST_ID, requestId)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_CALLBACK, callback)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
