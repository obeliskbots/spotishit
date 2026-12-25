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

package com.metrolist.http

import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Dns

/**
 * Looks names up as the system does, and gives only the IPv4 addresses of a server where the system
 * itself puts IPv4 first.
 *
 * The system sorts the addresses by what the network can carry. OkHttp begins with IPv6 whatever that
 * order says and takes the next address after 250 ms, so behind a VPN that carries no IPv6 each new
 * connection waited that long. Where the system puts IPv6 first, OkHttp still has every address to
 * fall back on.
 */
object SystemOrder : Dns {
    override fun lookup(hostname: String): List<InetAddress> = usable(Dns.SYSTEM.lookup(hostname))

    internal fun usable(sorted: List<InetAddress>): List<InetAddress> =
        if (sorted.firstOrNull() is Inet4Address) sorted.filterIsInstance<Inet4Address>() else sorted
}
