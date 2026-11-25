package com.raspify.player.data.source.subsonic

import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.SourceException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SubsonicUrlsTest {

    private val config = ServerConfig(
        id = "srv-test",
        name = "Casa",
        url = "http://192.168.1.10:4533/",
        username = "admin",
        password = "sesame",
        salt = "c19b2d",
    )

    @Test
    fun `token matches the Subsonic documentation example`() {
        assertEquals("26719a1196d2a940705a59634eb18eab", subsonicToken("sesame", "c19b2d"))
    }

    @Test
    fun `base url normalization`() {
        assertEquals("http://192.168.1.10:4533", normalizeBaseUrl("  192.168.1.10:4533  "))
        assertEquals("http://host:4533", normalizeBaseUrl("http://host:4533/"))
        assertEquals("https://host", normalizeBaseUrl("https://host//"))
        assertEquals("http://host", normalizeBaseUrl("http://host/rest"))
        assertEquals("http://host", normalizeBaseUrl("http://host/REST/"))
        assertEquals("https://music.example.com/navidrome", normalizeBaseUrl("https://music.example.com/navidrome/rest/"))
        // No scheme typed: a public host gets https, so the credentials never cross the Internet in cleartext.
        assertEquals("https://music.example.com/navidrome", normalizeBaseUrl("music.example.com/navidrome"))
        assertEquals("https://music.example.com/restaurant", normalizeBaseUrl("music.example.com/restaurant"))
        // ...while a host of the local network keeps plain http.
        assertEquals("http://raspberrypi.local:4533", normalizeBaseUrl("raspberrypi.local:4533/rest"))
        assertEquals("http://nas:4533", normalizeBaseUrl("nas:4533"))
        assertEquals("http://[fd00::12]:4533", normalizeBaseUrl("[fd00::12]:4533"))
        // A host literally named "rest" is not a path segment and must survive.
        assertEquals("http://rest", normalizeBaseUrl("http://rest/"))
        assertEquals("", normalizeBaseUrl("   "))
    }

    @Test
    fun `endpoint carries token auth parameters`() {
        val url = SubsonicUrls(config).endpoint("ping")

        assertEquals("/rest/ping.view", url.encodedPath)
        assertEquals("admin", url.queryParameter("u"))
        assertEquals("1.16.1", url.queryParameter("v"))
        assertEquals("Raspify", url.queryParameter("c"))
        assertEquals("json", url.queryParameter("f"))
        assertEquals("26719a1196d2a940705a59634eb18eab", url.queryParameter("t"))
        assertEquals("c19b2d", url.queryParameter("s"))
        assertNull(url.queryParameter("p"))
    }

    @Test
    fun `endpoint keeps a base path and drops a pasted rest suffix`() {
        val url = SubsonicUrls(config.copy(url = "https://music.example.com/navidrome/rest/")).endpoint(
            "getAlbum",
            listOf("id" to "al-1"),
        )

        assertEquals("https", url.scheme)
        assertEquals("music.example.com", url.host)
        assertEquals("/navidrome/rest/getAlbum.view", url.encodedPath)
        assertEquals("al-1", url.queryParameter("id"))
    }

    @Test
    fun `legacy auth sends the hex encoded password instead of a token`() {
        val url = SubsonicUrls(config.copy(legacyAuth = true)).endpoint("ping")

        assertEquals("enc:736573616d65", url.queryParameter("p"))
        assertNull(url.queryParameter("t"))
        assertNull(url.queryParameter("s"))
    }

    @Test
    fun `stream url without quality limits streams the original file`() {
        val url = SubsonicUrls(config).stream("song 1", StreamQuality()).toHttpUrl()

        assertEquals("/rest/stream.view", url.encodedPath)
        assertEquals("song 1", url.queryParameter("id"))
        assertNull(url.queryParameter("maxBitRate"))
        assertNull(url.queryParameter("format"))
        assertEquals("26719a1196d2a940705a59634eb18eab", url.queryParameter("t"))
        assertEquals("c19b2d", url.queryParameter("s"))
    }

    @Test
    fun `stream url with quality requests transcoding`() {
        val url = SubsonicUrls(config).stream("s1", StreamQuality(maxBitRateKbps = 192, format = "opus")).toHttpUrl()

        assertEquals("s1", url.queryParameter("id"))
        assertEquals("192", url.queryParameter("maxBitRate"))
        assertEquals("opus", url.queryParameter("format"))
    }

    @Test
    fun `stream url with only a bitrate omits the format`() {
        val url = SubsonicUrls(config).stream("s1", StreamQuality(maxBitRateKbps = 128)).toHttpUrl()

        assertEquals("128", url.queryParameter("maxBitRate"))
        assertNull(url.queryParameter("format"))
    }

    @Test
    fun `stream urls are stable for the same song`() {
        val urls = SubsonicUrls(config)
        assertEquals(urls.stream("s1", StreamQuality()), urls.stream("s1", StreamQuality()))
    }

    /** Every query parameter with its values, ignoring their order. */
    private fun params(url: String): Map<String, List<String?>> =
        url.toHttpUrl().let { parsed -> parsed.queryParameterNames.associateWith { parsed.queryParameterValues(it) } }

    @Test
    fun `withStreamQuality moves a stream url to another quality like stream would build it`() {
        val urls = SubsonicUrls(config)
        val mp3 = StreamQuality(maxBitRateKbps = 128, format = "mp3")

        val moved = withStreamQuality(urls.stream("s1", StreamQuality()), mp3)

        assertEquals(params(urls.stream("s1", mp3)), params(moved))
        assertEquals("/rest/stream.view", moved.toHttpUrl().encodedPath)
    }

    @Test
    fun `withStreamQuality back to the original drops every quality parameter`() {
        val urls = SubsonicUrls(config)

        val moved = withStreamQuality(urls.stream("s1", StreamQuality(maxBitRateKbps = 128, format = "mp3")), StreamQuality())

        assertEquals(params(urls.stream("s1", StreamQuality())), params(moved))
        assertNull(moved.toHttpUrl().queryParameter("maxBitRate"))
        assertNull(moved.toHttpUrl().queryParameter("format"))
    }

    @Test
    fun `withStreamQuality keeps legacy credentials`() {
        val urls = SubsonicUrls(config.copy(legacyAuth = true))

        val moved = withStreamQuality(urls.stream("s1", StreamQuality()), StreamQuality(maxBitRateKbps = 192, format = "mp3"))

        assertEquals("enc:736573616d65", moved.toHttpUrl().queryParameter("p"))
        assertEquals("192", moved.toHttpUrl().queryParameter("maxBitRate"))
    }

    @Test
    fun `withStreamQuality returns the url itself when nothing changes`() {
        val urls = SubsonicUrls(config)
        val mp3 = StreamQuality(maxBitRateKbps = 192, format = "mp3")
        val transcoded = urls.stream("s1", mp3)
        val original = urls.stream("s1", StreamQuality())

        assertSame(transcoded, withStreamQuality(transcoded, mp3.copy(format = " mp3 ")))
        assertSame(original, withStreamQuality(original, StreamQuality()))
    }

    @Test
    fun `withStreamQuality leaves anything that is not a stream url alone`() {
        val mp3 = StreamQuality(maxBitRateKbps = 128, format = "mp3")
        val cover = SubsonicUrls(config).endpoint("getCoverArt", listOf("id" to "al-1")).toString()
        val local = "content://media/external/audio/media/42"

        assertSame(cover, withStreamQuality(cover, mp3))
        assertSame(local, withStreamQuality(local, mp3))
        assertSame("not a url", withStreamQuality("not a url", mp3))
    }

    @Test
    fun `invalid server address fails with a SourceException`() {
        val urls = SubsonicUrls(config.copy(url = "not a valid host"))
        assertThrows(SourceException::class.java) { urls.endpoint("ping") }
    }
}
