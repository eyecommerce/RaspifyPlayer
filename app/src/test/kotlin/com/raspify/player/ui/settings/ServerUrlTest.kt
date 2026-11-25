package com.raspify.player.ui.settings

import com.raspify.player.data.source.SourceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ServerUrlTest {

    @Test
    fun `addresses typed without a scheme get https unless the host is local`() {
        assertEquals("https://music.example.com", normalizeServerUrl("music.example.com"))
        assertEquals("https://demo.navidrome.org/navidrome", normalizeServerUrl(" demo.navidrome.org/navidrome/rest/ "))
        assertEquals("http://192.168.1.10:4533", normalizeServerUrl("192.168.1.10:4533/"))
        assertEquals("http://raspberrypi.local:4533", normalizeServerUrl("raspberrypi.local:4533"))
        assertEquals("http://nas:4533", normalizeServerUrl("nas:4533"))
        assertEquals("http://[fd00::12]:4533", normalizeServerUrl("[fd00::12]:4533"))
    }

    @Test
    fun `a typed scheme is kept`() {
        assertEquals("http://music.example.com", normalizeServerUrl("http://music.example.com/"))
        assertEquals("https://192.168.1.10", normalizeServerUrl("https://192.168.1.10"))
        assertNull(normalizeServerUrl("  "))
        assertNull(normalizeServerUrl("ftp://music.example.com"))
    }

    @Test
    fun `plain http is flagged only for public hosts`() {
        assertTrue(isPlainHttpToPublicHost("http://music.example.com"))
        assertTrue(isPlainHttpToPublicHost("http://93.184.216.34:4533"))
        assertFalse(isPlainHttpToPublicHost("https://music.example.com"))
        assertFalse(isPlainHttpToPublicHost("http://192.168.1.10:4533"))
        assertFalse(isPlainHttpToPublicHost("http://raspberrypi.local"))
        assertFalse(isPlainHttpToPublicHost("not an address"))
    }

    private fun failed(reason: SourceException.Reason, cause: Throwable? = null) =
        ConnectionTest.Failed(SourceException("Errore", reason, cause))

    @Test
    fun `plain http is suggested when the https chosen automatically fails to connect`() {
        val tls = failed(SourceException.Reason.NETWORK, SSLException("handshake"))
        val refused = failed(SourceException.Reason.NETWORK, ConnectException("refused"))

        assertTrue(suggestsPlainHttp("music.example.com", tls))
        assertTrue(suggestsPlainHttp(" music.example.com:4533 ", refused))
        // The user typed the scheme, the host is local (http was chosen), or the scheme makes no difference.
        assertFalse(suggestsPlainHttp("https://music.example.com", tls))
        assertFalse(suggestsPlainHttp("192.168.1.10:4533", refused))
        assertFalse(suggestsPlainHttp("music.example.com", failed(SourceException.Reason.NETWORK, UnknownHostException("x"))))
        assertFalse(suggestsPlainHttp("music.example.com", failed(SourceException.Reason.AUTH)))
        // A reverse proxy answered 502 over https: NETWORK, but https itself worked.
        assertFalse(suggestsPlainHttp("music.example.com", failed(SourceException.Reason.NETWORK)))
        assertFalse(suggestsPlainHttp("music.example.com", ConnectionTest.Success))
        assertFalse(suggestsPlainHttp("music.example.com", ConnectionTest.Idle))
    }
}
