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

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.plugin.host.debug.ExtensionDebug
import android.widget.Toast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.PlaybackQueue
import java.io.Closeable
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper
import kotlin.math.abs

/**
 * Runs one installed Orpheon extension.
 *
 * Orpheon extensions are a `manifest.json` and a JavaScript file that registers hooks through a
 * host object called `myspoti`. This class executes that script in Rhino 1.8.1, the engine the
 * Orpheon API documents, on a dedicated thread, and exposes the parts of the API that a playback
 * or download source needs: hooks, synchronous HTTP with the manifest's host allowlist, key-value
 * storage, settings, notifications and playback state.
 *
 * Every call into the script is serialised on one thread because a Rhino context belongs to the
 * thread that entered it. A hook that exceeds its budget is logged and abandoned; the caller then
 * moves to the next provider as it would for a provider that answered "nothing".
 *
 * A provider can run a further instance with [lookupOnly] set, with its own thread and script
 * context, so background lookups run next to a tapped song's lookup instead of in front of it.
 * All instances of one extension share its storage and its per-minute HTTP request limit;
 * lookup-only instances leave part of that limit unused so a tap can always reach the network.
 */
class OrpheonEngine(
    context: Context,
    val pkg: OrpheonPackage,
    private val settingsStore: OrpheonSettingsStore,
    val lookupOnly: Boolean = false,
) : Closeable {

    /** State every instance of one extension shares: its storage and its recent HTTP requests. */
    private class SharedState {
        val storageLock = Any()
        var storage: JSONObject? = null
        val httpTimes = ArrayDeque<Long>()
    }

    private class PriorityTask<T>(
        private val priority: Int,
        private val seq: Long,
        callable: () -> T,
    ) : FutureTask<T>(callable), Comparable<PriorityTask<*>> {
        override fun compareTo(other: PriorityTask<*>): Int {
            val byPriority = priority.compareTo(other.priority)
            return if (byPriority != 0) byPriority else seq.compareTo(other.seq)
        }
    }

    private val appContext = context.applicationContext
    private val lastCallFailure = ThreadLocal<Int>()
    private val taskSeq = AtomicLong(0L)
    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        PriorityBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "orpheon-${pkg.manifest.id}").apply { isDaemon = true }
    }
    private val hooks = ConcurrentHashMap<String, Function>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<Function>>()
    private val shared: SharedState = sharedStates.getOrPut(pkg.manifest.id) { SharedState() }.also { state ->
        // A new primary instance (after an install, update or settings refresh) reads the stored
        // values from disk again.
        if (!lookupOnly) synchronized(state.storageLock) { state.storage = null }
    }
    private val httpTimes get() = shared.httpTimes
    private val storageFile = File(appContext.filesDir, "orpheon-data/${pkg.manifest.id}/storage.json")
    private val httpClient = sharedHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private var rhinoContext: RhinoContext? = null
    private var rhinoScope: Scriptable? = null

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var closed = false
    private val runningPrefetch = AtomicBoolean(false)
    private val cancelPrefetch = AtomicBoolean(false)
    private val activePrefetchCall = AtomicReference<okhttp3.Call?>(null)
    private val activePrefetchKey = AtomicReference<String?>(null)
    private val activeCallCancelled = AtomicReference<AtomicBoolean?>(null)
    private val activeCallHttp = AtomicReference<okhttp3.Call?>(null)

    /**
     * Unchecked [Error] thrown inside host HTTP callbacks when a hook call times out or a
     * background prefetch is preempted. Because Mozilla Rhino JavaScript `try/catch` blocks do not
     * catch `java.lang.Error`, throwing this unwinds stalled extension code immediately instead of
     * letting a caught exception continue into additional fallback HTTP calls.
     */
    internal class HookAbortedError : Error("Orpheon hook cancelled")

    /** True when the script registered a hook named [name]. */
    fun hasHook(name: String): Boolean = hooks.containsKey(name)

    /** The reason the script could not be loaded, or null. */
    fun loadError(): String? = loadError

    /** True when the most recent background prefetch call was preempted by an interactive tap. */
    fun wasPrefetchCancelled(): Boolean = cancelPrefetch.get()

    /**
     * Stops the background lookup that is running now, if any, so more urgent background work can
     * use this instance. The stopped lookup reports [wasPrefetchCancelled].
     */
    fun preemptPrefetch() {
        if (!runningPrefetch.get()) return
        cancelPrefetch.set(true)
        activePrefetchCall.getAndSet(null)?.cancel()
    }

    /** True when a background prefetch for [key] is currently executing inside Rhino. */
    fun isPrefetchRunningKey(key: String): Boolean =
        runningPrefetch.get() && activePrefetchKey.get() == key

    private fun <T> submitPriority(priority: Int, task: () -> T): FutureTask<T> {
        val future = PriorityTask(priority, taskSeq.incrementAndGet(), task)
        executor.execute(future)
        return future
    }

    /**
     * Loads the script and waits at most [timeoutMs]. The first playback needs this because the
     * hook table only exists once the script has run; later calls return the cached result.
     */
    fun ensureLoadedBlocking(timeoutMs: Long = 3_000L): Boolean {
        if (closed) return false
        if (rhinoContext != null) return true
        if (loadError != null) return false
        val future = submitPriority(PRIORITY_INTERACTIVE) { ensureLoaded() != null }
        return runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    /**
     * Calls the hook [name] with [argument] and returns the answer converted to Kotlin values.
     * Returns null when the script has no such hook, has no answer, or fails.
     * Interactive calls use [PRIORITY_INTERACTIVE] so they jump ahead of queued background prefetch.
     */
    fun callHook(
        name: String,
        argument: Map<String, Any?>,
        timeoutMs: Long,
        priority: Int = PRIORITY_INTERACTIVE,
        trackKey: String? = null,
    ): Map<String, Any?>? {
        lastCallFailure.set(CALL_OK)
        if (closed) return null
        val isPrefetch = priority >= PRIORITY_PREFETCH
        if (!isPrefetch) {
            // Preempt any in-flight background prefetch HTTP request immediately so the single
            // Rhino thread starts the user's interactive playback lookup without stalling.
            cancelPrefetch.set(true)
            activePrefetchCall.getAndSet(null)?.cancel()
        }
        val callCancelled = AtomicBoolean(false)
        val future = submitPriority(priority) {
            if (callCancelled.get()) return@submitPriority null
            activeCallCancelled.set(callCancelled)
            if (isPrefetch) {
                cancelPrefetch.set(false)
                activePrefetchKey.set(trackKey)
                runningPrefetch.set(true)
            }
            try {
                val context = ensureLoaded() ?: return@submitPriority null
                val scope = rhinoScope ?: return@submitPriority null
                val function = hooks[name] ?: return@submitPriority null
                val jsArgument = toJs(argument, context, scope)
                jsToKotlin(function.call(context, scope, scope, arrayOf(jsArgument)))
            } catch (_: HookAbortedError) {
                null
            } finally {
                activeCallCancelled.compareAndSet(callCancelled, null)
                activeCallHttp.set(null)
                if (isPrefetch) {
                    runningPrefetch.set(false)
                    activePrefetchKey.set(null)
                    activePrefetchCall.set(null)
                }
            }
        }
        return try {
            @Suppress("UNCHECKED_CAST")
            future.get(timeoutMs, TimeUnit.MILLISECONDS) as? Map<String, Any?>
        } catch (_: TimeoutException) {
            callCancelled.set(true)
            if (activeCallCancelled.get() === callCancelled) {
                activeCallHttp.getAndSet(null)?.cancel()
            }
            future.cancel(true)
            lastCallFailure.set(CALL_TIMED_OUT)
            Log.w(TAG, "${pkg.manifest.id}: $name did not answer in ${timeoutMs}ms")
            debug(ExtensionDebug.Level.WARN, "$name did not answer in ${timeoutMs}ms")
            null
        } catch (error: Exception) {
            callCancelled.set(true)
            if (activeCallCancelled.get() === callCancelled) {
                activeCallHttp.getAndSet(null)?.cancel()
            }
            lastCallFailure.set(CALL_FAILED)
            if (!isPrefetch || !cancelPrefetch.get()) {
                Log.w(TAG, "${pkg.manifest.id}: $name failed: ${error.cause?.message ?: error.message}")
                debug(ExtensionDebug.Level.ERROR, "$name failed: ${error.cause?.message ?: error.message}")
            }
            null
        }
    }

    /**
     * How the most recent [callHook] made on the calling thread ended: [CALL_OK] when the script
     * answered (including an empty answer), [CALL_TIMED_OUT] when it did not answer in time, or
     * [CALL_FAILED] when the call threw. Providers use it to tell a missing song apart from a
     * script or network failure.
     */
    fun lastCallFailure(): Int = lastCallFailure.get() ?: CALL_OK

    /** Delivers an event to the script's listeners without waiting for the answer. */
    fun emit(event: String, argument: Map<String, Any?>) {
        if (closed) return
        val registered = listeners[event] ?: return
        if (registered.isEmpty()) return
        runCatching {
            submitPriority(PRIORITY_EVENT) {
                val context = ensureLoaded() ?: return@submitPriority
                val scope = rhinoScope ?: return@submitPriority
                val jsArgument = toJs(argument, context, scope)
                for (listener in registered) {
                    runCatching { listener.call(context, scope, scope, arrayOf(jsArgument)) }
                        .onFailure { Log.w(TAG, "${pkg.manifest.id}: $event listener failed: ${it.message}") }
                }
            }
        }
    }

    /** Tells the script that a button setting was pressed. */
    fun fireSetting(key: String) {
        emit("setting", mapOf("key" to key, "pressed" to true))
    }

    /** Tells the script that a toggle, choice, text or number setting changed. */
    fun fireSettingChanged(key: String) {
        emit("setting", mapOf("key" to key))
    }

    /** Reads the current song for `myspoti.player.current()`. */
    fun currentTrack(): Map<String, Any?>? {
        val song = currentSong() ?: return null
        val descriptor = com.music.spotui.stream.PluginRoutes.descriptor(
            song,
            com.music.spotui.stream.PluginRoutes.playbackTier(appContext),
            pinned = false,
        )
        return OrpheonTracks.map(descriptor, OrpheonTracks.quality(descriptor.preferredQuality))
    }

    private fun currentSong(): SongsModel? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return PlaybackQueue.snapshot(null).current as? SongsModel
        }
        var result: SongsModel? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            result = runCatching { PlaybackQueue.snapshot(null).current as? SongsModel }.getOrNull()
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return result
    }

    /** Loads the script on the engine thread. Returns the Rhino context, or null on failure. */
    private fun ensureLoaded(): RhinoContext? {
        rhinoContext?.let { return it }
        if (loadError != null) return null
        val context = RhinoContext.enter()
        return try {
            context.setOptimizationLevel(-1)
            context.languageVersion = RhinoContext.VERSION_ES6
            val scope = context.initStandardObjects()
            val host = Host(context, scope)
            ScriptableObject.putProperty(scope, "myspoti", RhinoContext.javaToJS(host, scope))
            ScriptableObject.putProperty(scope, "console", consoleObject(context, scope))
            val source = File(pkg.directory, pkg.manifest.main).readText()
            context.evaluateString(scope, source, pkg.manifest.main, 1, null)
            rhinoContext = context
            rhinoScope = scope
            Log.i(TAG, "loaded ${pkg.manifest.id} ${pkg.manifest.version} with hooks ${hooks.keys}")
            debug(ExtensionDebug.Level.INFO, "Loaded script ${pkg.manifest.version} with hooks ${hooks.keys}")
            if (listeners["online"]?.isNotEmpty() == true && isDeviceOnline()) {
                emit("online", emptyMap())
            }
            context
        } catch (error: Throwable) {
            loadError = error.message ?: error.javaClass.simpleName
            Log.e(TAG, "${pkg.manifest.id}: could not load ${pkg.manifest.main}: $loadError", error)
            debug(ExtensionDebug.Level.ERROR, "Could not load ${pkg.manifest.main}: $loadError")
            runCatching { RhinoContext.exit() }
            null
        }
    }

    override fun close() {
        closed = true
        runCatching {
            submitPriority(PRIORITY_INTERACTIVE) { runCatching { RhinoContext.exit() } }
        }
        executor.shutdownNow()
    }

    /** Adds a line from the script to the extension debug journal under its provider ID. */
    private fun debug(level: ExtensionDebug.Level, message: String) {
        ExtensionDebug.record("orpheon.${pkg.manifest.id}", ExtensionDebug.Kind.NOTE, level, message)
    }

    private fun consoleObject(context: RhinoContext, scope: Scriptable): Scriptable {
        val console = context.newObject(scope)
        for (name in listOf("log", "warn", "error")) {
            ScriptableObject.putProperty(console, name, object : BaseFunction(scope, scope) {
                override fun call(
                    cx: RhinoContext,
                    scope: Scriptable,
                    thisObj: Scriptable,
                    args: Array<out Any?>,
                ): Any? {
                    val message = args.joinToString(" ") { jsToKotlin(it)?.toString().orEmpty() }
                    Log.i(TAG, "${pkg.manifest.id}: $message")
                    debug(
                        when (name) {
                            "error" -> ExtensionDebug.Level.ERROR
                            "warn" -> ExtensionDebug.Level.WARN
                            else -> ExtensionDebug.Level.DEBUG
                        },
                        "console.$name: $message",
                    )
                    return Undefined.instance
                }
            })
        }
        return console
    }

    /** The `myspoti` object the script sees. */
    inner class Host(
        private val context: RhinoContext,
        private val scope: Scriptable,
    ) {
        val apiVersion: Int get() = 1

        val locale: String get() = Locale.getDefault().toLanguageTag()

        val features: Scriptable
            get() = context.newArray(
                scope,
                arrayOf<Any?>("http.all", "status", "audio.expires", "audio.quality", "util.sleep"),
            )

        val extension: Scriptable
            get() = context.newObject(scope).also { objectValue ->
                ScriptableObject.putProperty(objectValue, "id", pkg.manifest.id)
                ScriptableObject.putProperty(objectValue, "name", pkg.manifest.name)
                ScriptableObject.putProperty(objectValue, "version", pkg.manifest.version)
            }

        fun provide(name: String, function: Any?) {
            if (function !is Function) {
                throw RhinoContext.reportRuntimeError("provide(\"$name\") needs a function")
            }
            val action = pkg.manifest.actionForHook(name)
            if (action != null && !pkg.manifest.hasAction(action)) {
                throw RhinoContext.reportRuntimeError(
                    "provide(\"$name\") needs the $action action in the manifest",
                )
            }
            hooks[name] = function
        }

        fun on(event: String, function: Any?) {
            if (function !is Function) {
                throw RhinoContext.reportRuntimeError("on(\"$event\") needs a function")
            }
            val action = when (event) {
                "track", "playback" -> "playback.events"
                "setting" -> "settings.page"
                "online" -> "network"
                "auth" -> "webview.auth"
                else -> null
            }
            if (action != null && !pkg.manifest.hasAction(action)) {
                throw RhinoContext.reportRuntimeError("on(\"$event\") needs the $action action in the manifest")
            }
            listeners.getOrPut(event) { CopyOnWriteArrayList() }.add(function)
        }

        fun notify(message: Any?) {
            val text = jsToKotlin(message)?.toString().orEmpty().take(200)
            if (text.isBlank()) return
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
            }
        }

        fun log(message: Any?) {
            val text = jsToKotlin(message)?.toString().orEmpty().take(2000)
            Log.i(TAG, "${pkg.manifest.id}: $text")
            debug(ExtensionDebug.Level.DEBUG, "log: $text")
        }

        fun query(values: Any?): String {
            val map = (jsToKotlin(values) as? Map<*, *>) ?: return ""
            return map.entries.mapNotNull { entry ->
                val value = entry.value ?: return@mapNotNull null
                val key = URLEncoder.encode(entry.key.toString(), "UTF-8").replace("+", "%20")
                val encoded = URLEncoder.encode(value.toString(), "UTF-8").replace("+", "%20")
                "$key=$encoded"
            }.joinToString("&")
        }

        fun getHttp(): Http = Http()

        fun getStorage(): Storage = Storage()

        fun getSettings(): Settings = Settings()

        fun getPlayer(): Player = Player()

        fun getUtil(): Util = Util()

        fun getWork(): Work = Work()

        fun getUi(): Ui = Ui()

        /** Spotify account access is not exposed to Orpheon extensions in Spotishit. */
        fun getSpotify(): UnsupportedSpotify = UnsupportedSpotify()

        /** The extension's own web page is not hosted; calls are harmless no-ops. */
        fun getPage(): NoOpPage = NoOpPage()

        /** Opens an isolated WebView sign-in/verification sheet when `webview.auth` is declared. */
        fun getAuth(): Auth = Auth()
    }

    /** `myspoti.http`, synchronous like the Orpheon API. */
    inner class Http {
        @JvmOverloads
        fun get(url: String, options: Any? = null): Scriptable =
            requestInternal("GET", url, null, options)

        @JvmOverloads
        fun post(url: String, body: Any? = null, options: Any? = null): Scriptable =
            requestInternal("POST", url, body, options)

        fun request(options: Any?): Scriptable {
            val map = optionMap(options)
            val url = map["url"] as? String
                ?: throw RhinoContext.reportRuntimeError("http.request needs a url")
            val method = (map["method"] as? String)?.uppercase() ?: "GET"
            return requestInternal(method, url, map["body"], map)
        }

        fun all(requests: Any?): Scriptable {
            val list = (jsToKotlin(requests) as? List<*>) ?: emptyList<Any?>()
            if (list.size > 4) {
                throw RhinoContext.reportRuntimeError("http.all: at most 4 requests at once")
            }
            val context = rhinoContext ?: RhinoContext.getCurrentContext()
            val scope = rhinoScope ?: return context.newArray(context.initStandardObjects(), arrayOf<Any?>())
            val specs = list.map { entry ->
                val map = (entry as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
                    ?: emptyMap()
                val url = map["url"] as? String ?: error("http.all needs a url")
                val method = (map["method"] as? String)?.uppercase() ?: "GET"
                Triple(method, url, map)
            }
            val answers = specs.map { (method, url, options) ->
                parallelHttpPool.submit(java.util.concurrent.Callable {
                    runCatching {
                        performRequest(method, url, options["body"], options)
                    }.getOrElse { error ->
                        RawResponse(0, emptyMap(), "", error = error.message ?: error.javaClass.simpleName)
                    }
                })
            }.map { future -> future.get(25, TimeUnit.SECONDS) }
            return context.newArray(
                scope,
                answers.map { raw ->
                    if (raw.error != null) {
                        context.newObject(scope).also { errObj ->
                            ScriptableObject.putProperty(errObj, "error", raw.error)
                        }
                    } else {
                        responseObject(raw.status, raw.headers, raw.body)
                    }
                }.toTypedArray(),
            )
        }
    }

    /** One HTTP answer before it is turned into a JavaScript object. */
    private data class RawResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
        val error: String? = null,
    )

    private fun requestInternal(method: String, url: String, body: Any?, options: Any?): Scriptable {
        val answer = performRequest(method, url, body, options)
        return responseObject(answer.status, answer.headers, answer.body)
    }

    private fun performRequest(method: String, url: String, body: Any?, options: Any?): RawResponse {
        val map = optionMap(options)
        val headers = optionMap(map["headers"]).entries.associate { it.key.lowercase() to it.value.toString() }
        val timeoutMs = ((map["timeout"] as? Number)?.toLong() ?: 15_000L).coerceIn(1_000L, 20_000L)
        checkRequest(url, method)
        takeRateLimitSlot()
        val requestBody = when {
            body == null -> if (method in setOf("POST", "PUT", "PATCH")) {
                ByteArray(0).toRequestBody(null)
            } else {
                null
            }
            body is String -> body.toRequestBody(
                (headers["content-type"] ?: "text/plain; charset=utf-8").toMediaType(),
            )
            else -> {
                val json = when (val converted = jsToKotlin(body)) {
                    is Map<*, *> -> JSONObject(converted as Map<*, *>).toString()
                    is List<*> -> JSONArray(converted as List<*>).toString()
                    else -> converted?.toString().orEmpty()
                }
                json.toRequestBody(
                    (headers["content-type"] ?: "application/json; charset=utf-8").toMediaType(),
                )
            }
        }
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Myspoti-Extension/1 (${pkg.manifest.id})")
        for ((name, value) in headers) {
            if (name in FORBIDDEN_HEADERS || name == "content-type") continue
            runCatching { builder.header(name, value) }
        }
        builder.method(method, requestBody)
        val client = httpClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val isPrefetchCall = runningPrefetch.get()
        val callCancelFlag = activeCallCancelled.get()
        if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
            throw HookAbortedError()
        }
        val call = client.newCall(builder.build())
        activeCallHttp.set(call)
        if (isPrefetchCall) {
            activePrefetchCall.set(call)
        }
        if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
            call.cancel()
            throw HookAbortedError()
        }
        return try {
            call.execute().use { response ->
                val stream = response.body?.byteStream()
                val output = java.io.ByteArrayOutputStream()
                if (stream != null) {
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
                            throw HookAbortedError()
                        }
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_RESPONSE_BYTES) error("http: the answer is larger than 5 MB")
                        output.write(buffer, 0, read)
                    }
                }
                val responseHeaders = response.headers.names().associateWith { response.header(it).orEmpty() }
                Log.d(TAG, "${pkg.manifest.id}: http $method $url -> ${response.code} (${output.size()}B)")
                RawResponse(response.code, responseHeaders, output.toString(Charsets.UTF_8.name()))
            }
        } catch (aborted: HookAbortedError) {
            throw aborted
        } catch (error: Throwable) {
            if (callCancelFlag?.get() == true || (isPrefetchCall && cancelPrefetch.get())) {
                throw HookAbortedError()
            }
            Log.w(TAG, "${pkg.manifest.id}: http $method $url failed: ${error.message ?: error.javaClass.simpleName}")
            throw RhinoContext.reportRuntimeError("http: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            activeCallHttp.compareAndSet(call, null)
            if (isPrefetchCall) {
                activePrefetchCall.compareAndSet(call, null)
            }
        }
    }

    private fun optionMap(value: Any?): Map<String, Any?> =
        (jsToKotlin(value) as? Map<*, *>)?.entries
            ?.associate { it.key.toString() to it.value }
            ?: emptyMap()

    private fun responseObject(status: Int, headers: Map<String, String>, body: String): Scriptable {
        val context = rhinoContext ?: RhinoContext.getCurrentContext()
        val scope = rhinoScope ?: context.initStandardObjects()
        val response = context.newObject(scope)
        ScriptableObject.putProperty(response, "status", status)
        ScriptableObject.putProperty(response, "ok", status in 200..299)
        ScriptableObject.putProperty(response, "body", body)
        ScriptableObject.putProperty(response, "headers", toJs(headers, context, scope))
        ScriptableObject.putProperty(response, "json", object : BaseFunction(scope, scope) {
            override fun call(
                cx: RhinoContext,
                scope: Scriptable,
                thisObj: Scriptable,
                args: Array<out Any?>,
            ): Any? = runCatching {
                val parsed = org.json.JSONTokener(body).nextValue()
                jsonToJs(parsed, cx, scope)
            }.getOrElse { Undefined.instance }
        })
        return response
    }

    private fun checkRequest(url: String, method: String) {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: run {
                Log.w(TAG, "${pkg.manifest.id}: http checkRequest invalid uri: $url")
                throw RhinoContext.reportRuntimeError("http: not a valid address")
            }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad scheme: $url")
            throw RhinoContext.reportRuntimeError("http: only https addresses are allowed")
        }
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank() || uri.userInfo != null) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad host: $url")
            throw RhinoContext.reportRuntimeError("http: not a valid address")
        }
        if (isLocalHost(host)) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest local host: $host")
            throw RhinoContext.reportRuntimeError("http: local addresses are not allowed")
        }
        if (!pkg.manifest.hostAllowed(host, exactOnly = scheme == "http")) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest host not allowed: $host (allowed=${pkg.manifest.networkHosts})")
            throw RhinoContext.reportRuntimeError("http: $host is not in this extension's network hosts")
        }
        if (method !in ALLOWED_METHODS) {
            Log.w(TAG, "${pkg.manifest.id}: http checkRequest bad method: $method")
            throw RhinoContext.reportRuntimeError("http: $method is not allowed")
        }
    }

    private fun takeRateLimitSlot() {
        val cancelFlag = activeCallCancelled.get()
        while (true) {
            val waitMs = synchronized(httpTimes) {
                val now = System.currentTimeMillis()
                while (httpTimes.isNotEmpty() && now - httpTimes.first() > 60_000L) httpTimes.removeFirst()
                if (!lookupOnly) {
                    if (httpTimes.size >= HTTP_PER_MINUTE) {
                        throw RhinoContext.reportRuntimeError("http: more than $HTTP_PER_MINUTE requests in a minute")
                    }
                    httpTimes.addLast(now)
                    return
                }
                if (httpTimes.size < LOOKUP_HTTP_PER_MINUTE) {
                    httpTimes.addLast(now)
                    return
                }
                (60_000L - (now - httpTimes.first())).coerceIn(50L, 500L)
            }
            // A background lookup waits for a free request slot instead of failing, so a busy
            // minute is not mistaken for a song the extension does not carry. The wait ends when
            // the hook call times out.
            if (cancelFlag?.get() == true || closed) throw HookAbortedError()
            Thread.sleep(waitMs)
        }
    }

    /** True when background lookups have request slots left in the current minute. */
    fun lookupBudgetAvailable(): Boolean = synchronized(httpTimes) {
        val now = System.currentTimeMillis()
        while (httpTimes.isNotEmpty() && now - httpTimes.first() > 60_000L) httpTimes.removeFirst()
        httpTimes.size < LOOKUP_HTTP_PER_MINUTE - LOOKUP_START_RESERVE
    }

    /** `myspoti.storage`, a JSON key-value store capped at 512 KB. */
    inner class Storage {
        fun get(key: String): Any? {
            synchronized(shared.storageLock) {
                val values = loadStorage()
                if (!values.has(key)) return Undefined.instance
                return jsonToJs(values.opt(key), rhinoContext, rhinoScope)
            }
        }

        fun set(key: String, value: Any?) {
            val converted = jsToKotlin(value)
            synchronized(shared.storageLock) {
                val values = loadStorage()
                values.put(key, if (converted == null) JSONObject.NULL else JSONObject.wrap(converted))
                if (values.toString().toByteArray(Charsets.UTF_8).size > MAX_STORAGE_BYTES) {
                    values.remove(key)
                    throw RhinoContext.reportRuntimeError("storage full (512 KB)")
                }
                saveStorage(values)
            }
        }

        fun remove(key: String) {
            synchronized(shared.storageLock) {
                val values = loadStorage()
                values.remove(key)
                saveStorage(values)
            }
        }
    }

    /** Must be called while holding [SharedState.storageLock]. */
    private fun loadStorage(): JSONObject {
        shared.storage?.let { return it }
        val values = runCatching {
            if (storageFile.isFile) JSONObject(storageFile.readText()) else JSONObject()
        }.getOrElse { JSONObject() }
        shared.storage = values
        return values
    }

    private fun saveStorage(values: JSONObject) {
        storageFile.parentFile?.mkdirs()
        storageFile.writeText(values.toString())
    }

    /** `myspoti.settings`, read-only; the user edits values on the extension's page. */
    inner class Settings {
        fun get(key: String): Any? {
            val setting = pkg.manifest.settings.firstOrNull { it.key == key } ?: return Undefined.instance
            return settingsStore.valueFor(pkg.manifest.id, setting)
        }
    }

    /** `myspoti.player`. */
    inner class Player {
        fun current(): Any? = currentTrack()?.let { toJs(it, rhinoContext, rhinoScope) }
    }

    /** `myspoti.util`. */
    inner class Util {
        fun sleep(milliseconds: Int) {
            Thread.sleep(milliseconds.coerceIn(0, 2_000).toLong())
        }

        fun base64Encode(text: Any?): String =
            java.util.Base64.getEncoder()
                .encodeToString(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))

        fun base64Decode(text: Any?): String = runCatching {
            String(java.util.Base64.getDecoder().decode(text?.toString().orEmpty().trim()), Charsets.UTF_8)
        }.getOrElse {
            throw RhinoContext.reportRuntimeError("base64Decode: not base64")
        }

        fun md5(text: Any?): String = digestHex("MD5", text)

        fun sha1(text: Any?): String = digestHex("SHA-1", text)

        fun sha256(text: Any?): String = digestHex("SHA-256", text)

        fun hmacSha256(key: Any?, text: Any?): String {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(key?.toString().orEmpty().toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private fun digestHex(algorithm: String, text: Any?): String {
            val digest = MessageDigest.getInstance(algorithm)
            return digest.digest(text?.toString().orEmpty().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    /** `myspoti.work`. */
    inner class Work {
        fun whenOnline() {
            if (!pkg.manifest.hasAction("network")) {
                throw RhinoContext.reportRuntimeError("work.whenOnline needs the network action in the manifest")
            }
            if (isDeviceOnline()) {
                emit("online", emptyMap())
            }
        }
    }

    private fun isDeviceOnline(): Boolean {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** `myspoti.auth`: launches an isolated WebView for `webview.auth` sign-in/verification flows. */
    inner class Auth {
        fun open(options: Any?): String {
            if (!pkg.manifest.hasAction("webview.auth")) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open denied (no webview.auth action)")
                throw RhinoContext.reportRuntimeError("auth.open needs the webview.auth action in the manifest")
            }
            val map = optionMap(options)
            val url = (map["url"] as? String)?.trim().orEmpty()
            val callback = (map["callback"] as? String)?.trim().orEmpty()
            val startUri = runCatching { URI(url) }.getOrNull()
                ?: run {
                    Log.w(TAG, "${pkg.manifest.id}: auth.open invalid url: $url")
                    throw RhinoContext.reportRuntimeError("auth.open: invalid url")
                }
            if (startUri.scheme?.lowercase() != "https" || startUri.host.isNullOrBlank()) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open non-https url: $url")
                throw RhinoContext.reportRuntimeError("auth.open: url must be https")
            }
            val endUri = runCatching { URI(callback) }.getOrNull()
                ?: run {
                    Log.w(TAG, "${pkg.manifest.id}: auth.open invalid callback: $callback")
                    throw RhinoContext.reportRuntimeError("auth.open: invalid callback")
                }
            val scheme = endUri.scheme?.lowercase().orEmpty()
            if (scheme.isBlank() || scheme in setOf("http", "javascript", "data", "file", "content", "intent", "about")) {
                Log.w(TAG, "${pkg.manifest.id}: auth.open bad callback scheme: $callback")
                throw RhinoContext.reportRuntimeError("auth.open: callback scheme not allowed")
            }
            val requestId = java.util.UUID.randomUUID().toString()
            Log.i(TAG, "${pkg.manifest.id}: auth.open launching WebView id=$requestId url=$url")
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    OrpheonAuthActivity.launch(
                        context = appContext,
                        extensionId = pkg.manifest.id,
                        extensionName = pkg.manifest.name,
                        requestId = requestId,
                        url = url,
                        callback = callback,
                    )
                }.onFailure { error ->
                    Log.w(TAG, "${pkg.manifest.id}: auth.open launch failed: ${error.message}")
                    emit("auth", mapOf("id" to requestId, "error" to (error.message ?: "could not open auth page")))
                }
            }
            return requestId
        }
    }

    /** Safe no-op for `myspoti.page` so extensions calling `page.post` do not fail. */
    inner class NoOpPage {
        fun open() {}
        fun open(options: Any?) {}
        fun post() {}
        fun post(data: Any?) {}
        fun close() {}
    }

    /** `myspoti.ui`; the host redraws on its own, so a refresh request has nothing to do. */
    inner class Ui {
        fun refresh(surface: Any?) {
            // No host-owned block surfaces are shown for Orpheon extensions.
        }
    }

    /** A `myspoti` surface Spotishit does not provide to Orpheon extensions. */
    inner class UnsupportedFeature(private val action: String) {
        fun open(): Nothing = unsupported()

        fun open(options: Any?): Nothing = unsupported()

        fun post(): Nothing = unsupported()

        fun post(data: Any?): Nothing = unsupported()

        fun close(): Nothing = unsupported()

        private fun unsupported(): Nothing = throw RhinoContext.reportRuntimeError(
            "$action is not available to Orpheon extensions in Spotishit",
        )
    }

    /** `myspoti.spotify`: the account API is not exposed to Orpheon extensions. */
    inner class UnsupportedSpotify {
        private fun unsupported(): Nothing = throw RhinoContext.reportRuntimeError(
            "Spotify access is not available to Orpheon extensions in Spotishit",
        )

        fun getSearch(): Nothing = unsupported()
        fun getLibrary(): Nothing = unsupported()
        fun getPlayer(): Nothing = unsupported()
        fun getPlaylists(): Nothing = unsupported()
        fun getDevices(): Nothing = unsupported()
        fun getRaw(): Nothing = unsupported()
        fun getUsers(): Nothing = unsupported()
        fun getPodcasts(): Nothing = unsupported()
        fun getExtras(): Nothing = unsupported()
        fun media(): Nothing = unsupported()
        fun media(uri: Any?): Nothing = unsupported()
    }

    companion object {
        const val PRIORITY_INTERACTIVE = 0
        const val PRIORITY_EVENT = 1
        const val PRIORITY_PREFETCH = 2
        const val CALL_OK = 0
        const val CALL_TIMED_OUT = 1
        const val CALL_FAILED = 2
        private const val TAG = "Orpheon"
        private const val MAX_RESPONSE_BYTES = 5 * 1024 * 1024
        private const val MAX_STORAGE_BYTES = 512 * 1024
        /** HTTP requests one extension may send per minute across all of its instances. */
        private const val HTTP_PER_MINUTE = 120
        /** Share of [HTTP_PER_MINUTE] background lookups may use; the rest stays free for taps. */
        private const val LOOKUP_HTTP_PER_MINUTE = 96
        /** Free request slots a background lookup needs before it starts. */
        private const val LOOKUP_START_RESERVE = 8
        private val sharedStates = java.util.concurrent.ConcurrentHashMap<String, SharedState>()
        private val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "transfer-encoding")
        private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")

        /** Shared base OkHttp client so Orpheon HTTP calls, probes and downloads reuse one pool. */
        internal val sharedHttpClient: OkHttpClient by lazy { OkHttpClient() }

        /** Bounded daemon pool reused across `http.all` batches so threads are not created per call. */
        private val parallelHttpPool: ThreadPoolExecutor by lazy {
            ThreadPoolExecutor(
                4,
                4,
                15L,
                TimeUnit.SECONDS,
                java.util.concurrent.LinkedBlockingQueue(),
            ) { runnable ->
                Thread(runnable, "orpheon-http-batch").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }
        }
    }
}

/** Converts a Kotlin value into a JavaScript value for the extension's scope. */
internal fun toJs(value: Any?, context: RhinoContext?, scope: Scriptable?): Any? {
    if (context == null || scope == null) return value
    return when (value) {
        null -> null
        is Map<*, *> -> context.newObject(scope).also { objectValue ->
            value.forEach { (key, item) ->
                ScriptableObject.putProperty(objectValue, key.toString(), toJs(item, context, scope))
            }
        }
        is List<*> -> context.newArray(scope, value.map { toJs(it, context, scope) }.toTypedArray())
        is Boolean, is String, is Number -> value
        else -> RhinoContext.javaToJS(value, scope)
    }
}

/** Converts a JavaScript value into Kotlin maps, lists and primitives. */
internal fun jsToKotlin(value: Any?): Any? = when (value) {
    null, Undefined.instance, Scriptable.NOT_FOUND -> null
    is Wrapper -> jsToKotlin(value.unwrap())
    is CharSequence -> value.toString()
    is NativeArray -> (0 until value.length).map { jsToKotlin(value.get(it)) }
    is Scriptable -> {
        val ids = runCatching { value.ids }.getOrNull().orEmpty()
        val map = LinkedHashMap<String, Any?>()
        for (id in ids) {
            val key = id.toString()
            map[key] = jsToKotlin(ScriptableObject.getProperty(value, key))
        }
        map
    }
    is Double -> if (value.isFinite() && value % 1.0 == 0.0 && abs(value) < 9.0e15) value.toLong() else value
    is Float -> value.toDouble()
    else -> value
}

/** Converts parsed JSON into JavaScript values. */
internal fun jsonToJs(value: Any?, context: RhinoContext?, scope: Scriptable?): Any? {
    if (context == null || scope == null) return value
    return when (value) {
        is JSONObject -> context.newObject(scope).also { objectValue ->
            value.keys().forEach { key ->
                ScriptableObject.putProperty(objectValue, key, jsonToJs(value.opt(key), context, scope))
            }
        }
        is JSONArray -> context.newArray(
            scope,
            (0 until value.length()).map { jsonToJs(value.opt(it), context, scope) }.toTypedArray(),
        )
        JSONObject.NULL -> null
        else -> value
    }
}

/** True for names that must never be resolved by an extension's HTTP call. */
internal fun isLocalHost(host: String): Boolean {
    val name = host.lowercase()
    if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local")) return true
    if (name.contains(':')) return true
    val parts = name.split('.')
    if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
        val first = parts[0].toInt()
        val second = parts[1].toInt()
        return first == 0 || first == 10 || first == 127 ||
            (first == 169 && second == 254) ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168)
    }
    return false
}
