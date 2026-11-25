package com.raspify.player.data.source.subsonic

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {

    @Test
    fun `hosts of the local network are recognized`() {
        listOf(
            "localhost", "raspberrypi", "NAS", "nas.local", "music.lan", "pi.home", "pi.home.arpa", "box.internal",
            "server.localdomain", "app.localhost", "nas.local.",
            "10.0.0.5", "127.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.10", "169.254.3.4",
            "100.64.0.1", "100.127.255.254",
            "::1", "fd12:3456::1", "fc00::1", "fe80::1", "[fe80::abcd]",
        ).forEach { host -> assertTrue(host, isLocalServerHost(host)) }
    }

    @Test
    fun `public hosts are not local`() {
        listOf(
            "music.example.com", "demo.navidrome.org", "local.example.com", "lan.example.org", "pi.ts.net",
            "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.1.1", "100.63.0.1", "100.128.0.1", "11.0.0.1",
            "2001:db8::1", "2a00:1450:4001::200e", "::", "",
        ).forEach { host -> assertFalse(host, isLocalServerHost(host)) }
    }

    @Test
    fun `malformed IPv4 lookalikes are treated as names`() {
        // Four labels but not an address: a dotted name with a public-looking suffix.
        assertFalse(isLocalServerHost("192.168.1.300"))
        assertFalse(isLocalServerHost("10.0.0.x"))
    }

    @Test
    fun `the default scheme depends on the host`() {
        assertEquals("http", defaultSchemeFor("192.168.1.10:4533"))
        assertEquals("http", defaultSchemeFor("raspberrypi.local/navidrome"))
        assertEquals("http", defaultSchemeFor("[fe80::1]:4533"))
        assertEquals("http", defaultSchemeFor("user:secret@nas:4533"))
        assertEquals("https", defaultSchemeFor("music.example.com"))
        assertEquals("https", defaultSchemeFor("  demo.navidrome.org/  "))
        assertEquals("https", defaultSchemeFor("93.184.216.34:4533"))
        assertEquals("https", defaultSchemeFor("not a host"))
    }

    private val probe = "http://music.example.com/navidrome/rest/ping.view".toHttpUrl()

    @Test
    fun `a same-host redirect to https gives the https base url`() {
        assertEquals(
            "https://music.example.com/navidrome",
            httpsBaseFromRedirect(probe, "https://music.example.com/navidrome/rest/ping.view"),
        )
        // Query kept by the proxy, another port, and a path prefix added by the proxy.
        assertEquals(
            "https://music.example.com:8443/navidrome",
            httpsBaseFromRedirect(probe, "https://music.example.com:8443/navidrome/rest/ping.view?f=json"),
        )
        assertEquals(
            "https://music.example.com",
            httpsBaseFromRedirect("http://music.example.com/rest/ping.view".toHttpUrl(), "https://music.example.com/rest/ping.view"),
        )
        assertEquals(
            "https://music.example.com/music",
            httpsBaseFromRedirect("http://music.example.com/rest/ping.view".toHttpUrl(), "https://music.example.com/music/rest/ping.view"),
        )
    }

    @Test
    fun `other redirects are not an https upgrade`() {
        assertNull(httpsBaseFromRedirect(probe, null))
        assertNull(httpsBaseFromRedirect(probe, " "))
        // Another host could be anyone's.
        assertNull(httpsBaseFromRedirect(probe, "https://evil.example.net/navidrome/rest/ping.view"))
        assertNull(httpsBaseFromRedirect(probe, "https://example.com/navidrome/rest/ping.view"))
        // Still plain http, or not the ping endpoint (e.g. a login page): the base path cannot be told apart.
        assertNull(httpsBaseFromRedirect(probe, "http://music.example.com:8080/navidrome/rest/ping.view"))
        assertNull(httpsBaseFromRedirect(probe, "https://music.example.com/"))
        assertNull(httpsBaseFromRedirect(probe, "https://music.example.com/login?next=/rest/ping.view"))
        // A relative redirect stays on plain http.
        assertNull(httpsBaseFromRedirect(probe, "/navidrome/rest/ping.view"))
    }
}
