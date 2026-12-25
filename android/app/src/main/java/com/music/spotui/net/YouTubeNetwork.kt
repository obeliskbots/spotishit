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
package com.music.spotui.net

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.metrolist.http.SystemOrder
import com.metrolist.innertube.InnerTube
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns

/** Every address YouTube gave for a file was refused by the media server; [message] is what it stated, if anything. */
class RefusedByMediaServer(message: String?) : java.io.IOException(message ?: "The media server refused every address")

/**
 * The names of YouTube's servers, looked up so that its requests can leave over one kind of address.
 *
 * YouTube issues the address of a file to the network address that asked for it. On a network with
 * both IPv4 and IPv6 every connection picks one of them by itself, so the request for the address
 * and the one for the file can come from different ones, and the media server refuses the file.
 * When every client's address was refused, [reaching] asks once more with IPv4 for both. If that
 * helps, the network is remembered in [families]; if not, it is left as it was for half an hour.
 */
object YouTubeNetwork : Dns {
    private const val TAG = "SpotishitYouTube"
    private const val PREFS = "spotishit_youtube_network"
    private const val KEY_IPV4 = "ipv4"
    private val HOSTS = listOf("googlevideo.com", "youtube.com", "youtubei.googleapis.com", "youtube-nocookie.com")

    @Volatile
    private var app: Context? = null

    /** Which networks need IPv4 for YouTube. */
    internal val families = AddressFamilies(
        read = { app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY_IPV4, null) },
        write = { app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_IPV4, it)?.apply() },
    )

    /** Has YouTube's requests use these lookups. Nothing is read or asked until one is made. */
    fun install(context: Context) {
        app = context.applicationContext
        InnerTube.dns = this
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val all = SystemOrder.lookup(hostname)
        if (all.none { it is Inet6Address } || !isYouTube(hostname)) return all
        return if (network()?.let(families::usesIpv4) == true) ipv4Of(all) else all
    }

    /** Runs [ask], and once more over IPv4 when every address was refused on a network that has both kinds. */
    suspend fun <T> reaching(ask: suspend () -> Result<T>): Result<T> {
        val first = ask()
        if (first.isSuccess) return first
        val network = network() ?: return first
        val refused = first.exceptionOrNull() is RefusedByMediaServer
        if (!families.begin(network, refused)) return first
        dropConnections()
        val second = ask()
        val kept = families.end(network, second.isSuccess)
        Log.i(TAG, "every address was refused; asked again ${if (kept) "over IPv4, which this network needs" else "without a change"}")
        if (!kept) dropConnections()
        return if (second.isSuccess) second else first
    }

    internal fun isYouTube(host: String): Boolean = HOSTS.any { host.equals(it, ignoreCase = true) || host.endsWith(".$it", ignoreCase = true) }

    /** The IPv4 addresses of [all], or all of them when there are none. */
    internal fun ipv4Of(all: List<InetAddress>): List<InetAddress> = all.filterIsInstance<Inet4Address>().ifEmpty { all }

    /** Closes idle connections, which were opened with the other choice. Closing one writes to the network. */
    private suspend fun dropConnections() = withContext(Dispatchers.IO) {
        InnerTube.connections.evictAll()
        SharedHttp.base.connectionPool.evictAll()
    }

    /** A name for the network in use that says nothing about it, or null when it has no IPv6. */
    private fun network(): String? = runCatching {
        val manager = app?.getSystemService(ConnectivityManager::class.java) ?: return null
        val link = manager.getLinkProperties(manager.activeNetwork ?: return null) ?: return null
        if (link.linkAddresses.none { val at = it.address; at is Inet6Address && !at.isLinkLocalAddress }) return null
        val traits = link.dnsServers.map { it.hostAddress.orEmpty() } +
            link.routes.mapNotNull { (it.gateway as? Inet4Address)?.hostAddress } + link.domains.orEmpty()
        MessageDigest.getInstance("SHA-256").digest(traits.distinct().sorted().joinToString("|").encodeToByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }.getOrNull()
}

/**
 * Which networks use IPv4 only. At most [MAX_KEPT] are kept, the ones found last, as lines of text
 * that [read] returns and [write] stores. [now] is the time in milliseconds.
 */
internal class AddressFamilies(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val kept by lazy { LinkedHashSet(read().orEmpty().lines().filter { it.isNotBlank() }) }
    private val trials = HashSet<String>()
    private val triedAt = HashMap<String, Long>()

    @Synchronized
    fun usesIpv4(network: String): Boolean = network in trials || network in kept

    /**
     * Changes the family for one more try on [network] after a failure, which [refused] tells was a
     * refusal. A network that is already on IPv4 goes back to both, since its IPv4 may be what
     * fails now. False when there is nothing to try.
     */
    @Synchronized
    fun begin(network: String, refused: Boolean): Boolean {
        if (network in trials) return false
        if (kept.remove(network)) {
            write(kept.joinToString("\n"))
            triedAt[network] = now()
            return true
        }
        if (!refused || triedAt[network]?.let { now() - it < RETRY_AFTER_MS } == true) return false
        trials += network
        return true
    }

    /** Ends what [begin] started; true when [network] stays on IPv4 because it [helped]. */
    @Synchronized
    fun end(network: String, helped: Boolean): Boolean {
        if (!trials.remove(network)) return false
        triedAt[network] = now()
        if (!helped) return false
        kept += network
        while (kept.size > MAX_KEPT) kept.remove(kept.first())
        write(kept.joinToString("\n"))
        return true
    }

    private companion object {
        const val MAX_KEPT = 16
        const val RETRY_AFTER_MS = 30L * 60_000L
    }
}
