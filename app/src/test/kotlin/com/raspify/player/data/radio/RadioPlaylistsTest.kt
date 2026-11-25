package com.raspify.player.data.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPlaylistsTest {

    // ---- Detection from the URL ------------------------------------------------------------------------------

    @Test
    fun kindFromUrl_readsThePathExtension() {
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.kindFromUrl("http://radio.example/listen.pls"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.kindFromUrl("https://radio.example/a/b/live.m3u"))
        assertEquals(RadioStreamKind.HLS, RadioPlaylists.kindFromUrl("https://radio.example/hls/live.m3u8"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromUrl("http://radio.example:8000/stream.mp3"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromUrl("http://radio.example/live.aac"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromUrl("http://radio.example/live.ogg"))
    }

    @Test
    fun kindFromUrl_ignoresCaseQueryAndFragment() {
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.kindFromUrl("HTTP://Radio.Example/LISTEN.PLS?sid=1"))
        assertEquals(RadioStreamKind.HLS, RadioPlaylists.kindFromUrl("https://cdn.example/Live.M3U8?token=abc#x"))
        // The extension must be the path's, not the query's.
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl("http://radio.example/tune?file=a.pls"))
    }

    @Test
    fun kindFromUrl_unknownForBarePaths() {
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl("http://radio.example:8000/stream"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl("http://radio.example:8000/;"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl("http://radio.example/"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl("not a url"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromUrl(""))
    }

    @Test
    fun hasHlsExtension_onlyForM3u8Paths() {
        assertTrue(RadioPlaylists.hasHlsExtension("https://cdn.example/live/index.m3u8"))
        assertFalse(RadioPlaylists.hasHlsExtension("https://cdn.example/live/index.m3u"))
        assertFalse(RadioPlaylists.hasHlsExtension("https://cdn.example/live?format=m3u8"))
    }

    // ---- Detection from the content type -----------------------------------------------------------------------

    @Test
    fun kindFromContentType_mapsPlaylistAndAudioTypes() {
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.kindFromContentType("audio/x-scpls"))
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.kindFromContentType("Audio/X-SCPLS; charset=UTF-8"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.kindFromContentType("audio/x-mpegurl"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.kindFromContentType("application/vnd.apple.mpegurl"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.kindFromContentType("application/x-mpegURL"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromContentType("audio/mpeg"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromContentType("audio/aacp"))
        assertEquals(RadioStreamKind.DIRECT, RadioPlaylists.kindFromContentType("application/ogg"))
    }

    @Test
    fun kindFromContentType_unknownForTextAndMissing() {
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromContentType(null))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromContentType(""))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromContentType("text/html; charset=utf-8"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.kindFromContentType("application/octet-stream"))
    }

    // ---- Text or audio -------------------------------------------------------------------------------------------

    @Test
    fun looksLikeText_acceptsPlaylistsRejectsAudio() {
        assertTrue(RadioPlaylists.looksLikeText("[playlist]\r\nFile1=http://a.example/s\r\n".toByteArray()))
        assertTrue(RadioPlaylists.looksLikeText("﻿#EXTM3U\n\thttp://a.example/s\n".toByteArray()))
        // MP3 frame header, ID3 tag with NULs, Ogg page.
        assertFalse(RadioPlaylists.looksLikeText(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)))
        assertFalse(RadioPlaylists.looksLikeText("ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0x23)))
        assertFalse(RadioPlaylists.looksLikeText("OggS".toByteArray() + byteArrayOf(0, 2)))
        assertFalse(RadioPlaylists.looksLikeText(ByteArray(0)))
    }

    @Test
    fun looksLikeText_onlyLooksAtTheGivenLength() {
        val bytes = "http://a.example/s".toByteArray() + byteArrayOf(0, 0, 0)
        assertTrue(RadioPlaylists.looksLikeText(bytes, length = 18))
        assertFalse(RadioPlaylists.looksLikeText(bytes))
    }

    // ---- Sniffing documents --------------------------------------------------------------------------------------

    @Test
    fun sniff_recognizesEachKind() {
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.sniff("[playlist]\nFile1=http://a.example/s\n"))
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.sniff("﻿[Playlist]\r\nfile1=http://a.example/s"))
        assertEquals(RadioStreamKind.PLS, RadioPlaylists.sniff("NumberOfEntries=1\nFile1=http://a.example/s"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.sniff("#EXTM3U\n#EXTINF:-1,Radio\nhttp://a.example/s"))
        assertEquals(RadioStreamKind.M3U, RadioPlaylists.sniff("http://a.example/s\r\n"))
        assertEquals(RadioStreamKind.HLS, RadioPlaylists.sniff("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\nseg1.aac"))
        assertEquals(RadioStreamKind.HLS, RadioPlaylists.sniff("#extm3u\n#ext-x-stream-inf:BANDWIDTH=128000\nlow/index.m3u8"))
    }

    @Test
    fun sniff_unknownForPagesAndGarbage() {
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.sniff(""))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.sniff("   \n\r\n"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.sniff("<!DOCTYPE html><html><a href=\"http://x.example\">x</a></html>"))
        assertEquals(RadioStreamKind.UNKNOWN, RadioPlaylists.sniff("Service Unavailable"))
    }

    @Test
    fun isHls_detectsTagsWhateverTheCase() {
        assertTrue(RadioPlaylists.isHls("#EXTM3U\r\n#EXT-X-MEDIA-SEQUENCE:12\r\nchunk.ts"))
        assertTrue(RadioPlaylists.isHls("﻿#EXTM3U\n  #ext-x-targetduration:10\n"))
        assertFalse(RadioPlaylists.isHls("#EXTM3U\n#EXTINF:-1,Radio\nhttp://a.example/s"))
    }

    // ---- .pls ----------------------------------------------------------------------------------------------------

    @Test
    fun parsePls_returnsEntriesInFileNumberOrder() {
        val text = """
            [playlist]
            NumberOfEntries=3
            File2=http://backup.example/stream
            Title2=Backup
            File1=http://main.example/stream
            Title1=Main
            Length1=-1
            File3=https://third.example/live
            Version=2
        """.trimIndent()
        assertEquals(
            listOf("http://main.example/stream", "http://backup.example/stream", "https://third.example/live"),
            RadioPlaylists.parsePls(text),
        )
    }

    @Test
    fun parsePls_toleratesBomCrlfCaseQuotesAndGarbage() {
        val text = "﻿[PLAYLIST]\r\n" +
            "garbage line without equals\r\n" +
            "file1 = \"http://quoted.example/s\"\r\n" +
            "FILE2=rtsp://not-http.example/s\r\n" +
            "File3=\r\n" +
            "Filex=http://bad-key.example/s\r\n" +
            "File4=http://second.example/s\r"
        assertEquals(listOf("http://quoted.example/s", "http://second.example/s"), RadioPlaylists.parsePls(text))
    }

    @Test
    fun parsePls_resolvesRelativeEntries() {
        val text = "[playlist]\nFile1=/live/stream.mp3\nFile2=other.aac"
        assertEquals(
            listOf("http://radio.example/live/stream.mp3", "http://radio.example/lists/other.aac"),
            RadioPlaylists.parsePls(text, baseUrl = "http://radio.example/lists/station.pls"),
        )
        // Without a base a relative entry cannot be played.
        assertEquals(emptyList<String>(), RadioPlaylists.parsePls(text))
    }

    @Test
    fun parsePls_emptyForNonPlaylists() {
        assertEquals(emptyList<String>(), RadioPlaylists.parsePls(""))
        assertEquals(emptyList<String>(), RadioPlaylists.parsePls("<html>File1=http://x.example</html>"))
    }

    // ---- .m3u ----------------------------------------------------------------------------------------------------

    @Test
    fun parseM3u_skipsCommentsAndBlankLines() {
        val text = "#EXTM3U\n\n#EXTINF:-1,Radio Uno\nhttp://one.example/stream\n# a comment\nhttps://two.example/s\n"
        assertEquals(listOf("http://one.example/stream", "https://two.example/s"), RadioPlaylists.parseM3u(text))
    }

    @Test
    fun parseM3u_toleratesBomCrAndMixedCase() {
        val text = "﻿HTTP://Upper.Example/Stream\r#extinf:-1,x\rhttps://next.example/s"
        assertEquals(listOf("HTTP://Upper.Example/Stream", "https://next.example/s"), RadioPlaylists.parseM3u(text))
    }

    @Test
    fun parseM3u_dropsGarbageAndOtherSchemes() {
        val text = "not a url at all\nmms://old.example/s\nfile:///sdcard/x.mp3\nhttp://ok.example/s\nhttp://ok.example/s"
        assertEquals(listOf("http://ok.example/s"), RadioPlaylists.parseM3u(text))
    }

    @Test
    fun parseM3u_resolvesRelativeLines() {
        val text = "#EXTM3U\nstream.mp3\n../up/live"
        assertEquals(
            listOf("https://radio.example/a/stream.mp3", "https://radio.example/up/live"),
            RadioPlaylists.parseM3u(text, baseUrl = "https://radio.example/a/list.m3u"),
        )
    }

    @Test
    fun entries_dispatchOnKind() {
        val pls = "[playlist]\nFile1=http://a.example/s"
        assertEquals(listOf("http://a.example/s"), RadioPlaylists.entries(pls, RadioStreamKind.PLS))
        assertEquals(emptyList<String>(), RadioPlaylists.entries(pls, RadioStreamKind.HLS))
        assertEquals(listOf("http://b.example/s"), RadioPlaylists.entries("http://b.example/s", RadioStreamKind.M3U))
    }

    // ---- URLs ----------------------------------------------------------------------------------------------------

    @Test
    fun isHttpUrl_requiresSchemeAndHost() {
        assertTrue(RadioPlaylists.isHttpUrl("http://radio.example"))
        assertTrue(RadioPlaylists.isHttpUrl(" HTTPS://radio.example:8443/live "))
        assertFalse(RadioPlaylists.isHttpUrl("radio.example/stream"))
        assertFalse(RadioPlaylists.isHttpUrl("http://"))
        assertFalse(RadioPlaylists.isHttpUrl("ftp://radio.example/s"))
        assertFalse(RadioPlaylists.isHttpUrl("http://radio example/s"))
        assertFalse(RadioPlaylists.isHttpUrl(""))
    }
}
