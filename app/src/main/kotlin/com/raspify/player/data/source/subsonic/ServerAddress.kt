package com.raspify.player.data.source.subsonic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.cancellation.CancellationException

/*
 * Which scheme a server address gets, and whether a plain-http server actually wants https.
 *
 * Subsonic sends the credentials in the query of every request (`u` with `t`/`s`, or `p` with legacy auth). A request
 * that crosses the Internet over plain http exposes them, even when the server only answers it with a redirect to
 * https: the request, credentials included, has already been sent in cleartext by then.
 */

private const val HTTP = "http"
private const val HTTPS = "https"

/** Name suffixes reserved or commonly used for home networks (RFC 6762, RFC 8375, ICANN `.internal`, routers). */
private val LOCAL_NAME_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".localhost")

/** Path of the ping endpoint below a server's base URL. */
private const val PING_PATH = "/rest/ping.view"

/**
 * True when [host] (as OkHttp parses it: lowercase, an IPv6 address without brackets) can only be a machine of the
 * local network or of a private overlay network:
 * - loopback, private (10/8, 172.16/12, 192.168/16), link-local (169.254/16) and carrier-grade NAT (100.64/10, used by
 *   Tailscale) IPv4 addresses;
 * - the IPv6 loopback, unique-local (fc00::/7) and link-local (fe80::/10) addresses;
 * - single-label names (`raspberrypi`, `nas`, `localhost`) and names under home-network suffixes (`.local`, `.lan`,
 *   `.home`, `.home.arpa`, `.internal`, `.localdomain`, `.localhost`).
 *
 * String checks only: a name is never resolved, so this is safe on the main thread and during composition.
 */
internal fun isLocalServerHost(host: String): Boolean {
    val name = host.trim().lowercase().removePrefix("[").removeSuffix("]").trimEnd('.')
    if (name.isEmpty()) return false
    if (':' in name) return isLocalIpv6(name)
    ipv4Octets(name)?.let { return isLocalIpv4(it) }
    if ('.' !in name) return true
    return LOCAL_NAME_SUFFIXES.any { name.endsWith(it) }
}

/**
 * The scheme for a server [address] typed without one (`host[:port][/path]`): `http` for a host of the local network
 * (see [isLocalServerHost]), where self-hosted servers usually speak plain http, and `https` for anything else. A
 * server reachable from the Internet normally sits behind a reverse proxy with https; starting with http would send the
 * credentials in cleartext before the proxy's redirect.
 */
internal fun defaultSchemeFor(address: String): String {
    val host = "$HTTP://${address.trim()}".toHttpUrlOrNull()?.host ?: return HTTPS
    return if (isLocalServerHost(host)) HTTP else HTTPS
}

/**
 * Asks the plain-http server at [baseUrl] for its ping endpoint without any credentials and without following
 * redirects, to find out whether it redirects to https on the same host (a reverse proxy's "always use HTTPS").
 * Returns the https base URL to use instead (see [httpsBaseFromRedirect]), or null when [baseUrl] is not plain http or
 * the server answers over http itself.
 *
 * Main-safe (the call runs on [Dispatchers.IO]) and cancellable. Throws a `SourceException` when the server cannot be
 * reached, with the same Italian message a ping would give: the ping would go to the same address, so a caller can
 * report the failure without waiting for a second attempt.
 */
internal suspend fun findHttpsRedirect(baseUrl: String, http: OkHttpClient): String? {
    val base = baseUrl.toHttpUrlOrNull() ?: return null
    if (base.isHttps) return null
    val probe = base.newBuilder().addPathSegment("rest").addPathSegment("ping.view").build()
    val client = http.newBuilder().followRedirects(false).build()
    val location = coroutineScope {
        val call = client.newCall(Request.Builder().url(probe).get().build())
        val outcome = async(Dispatchers.IO) {
            runCatching { call.execute().use { response -> if (response.isRedirect) response.header("Location") else null } }
        }
        val result = try {
            outcome.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
        result.getOrElse { throw it.toSourceException() }
    }
    return httpsBaseFromRedirect(probe, location)
}

/**
 * The https base URL that a redirect of the [probe] request (`<base>/rest/ping.view`) to [location] points to, or null
 * when the redirect is not trustworthy as an upgrade of the same server: it must go to https on the same host (a
 * different host could be anyone's, an active attacker's included) and to a ping endpoint, so that the base path can
 * be told apart. Pure, for tests.
 */
internal fun httpsBaseFromRedirect(probe: HttpUrl, location: String?): String? {
    if (location.isNullOrBlank()) return null
    val target = probe.resolve(location.trim()) ?: return null
    if (!target.isHttps || target.host != probe.host) return null
    val path = target.encodedPath
    if (!path.endsWith(PING_PATH)) return null
    return target.newBuilder()
        .username("")
        .password("")
        .encodedPath(path.removeSuffix(PING_PATH).ifEmpty { "/" })
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .trimEnd('/')
}

/** The four octets of a dotted-decimal IPv4 address, or null when [host] is not one. */
private fun ipv4Octets(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for (i in parts.indices) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        octets[i] = part.toInt().takeIf { it <= 255 } ?: return null
    }
    return octets
}

private fun isLocalIpv4(octets: IntArray): Boolean {
    val (a, b) = octets
    return a == 10 || a == 127 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 169 && b == 254) ||
        (a == 100 && b in 64..127)
}

private fun isLocalIpv6(host: String): Boolean {
    if (host == "::1") return true
    // The first group decides the prefixes below; "::..." (a leading zero group) is none of them.
    val first = host.substringBefore(':').takeIf { it.isNotEmpty() && it.length <= 4 }?.toIntOrNull(16) ?: return false
    return (first and 0xFE00) == 0xFC00 || (first and 0xFFC0) == 0xFE80
}
