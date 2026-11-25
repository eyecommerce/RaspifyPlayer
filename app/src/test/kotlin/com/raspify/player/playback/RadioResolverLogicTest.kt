package com.raspify.player.playback

import com.raspify.player.core.MediaIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class RadioResolverLogicTest {

    // ---- Reading a fetched answer --------------------------------------------------------------------------------

    @Test
    fun readTextOrNull_returnsPlaylistText() {
        val text = "[playlist]\nFile1=http://a.example/s\n"
        assertEquals(text, RadioResolver.readTextOrNull(ByteArrayInputStream(text.toByteArray())))
    }

    @Test
    fun readTextOrNull_nullForAudio() {
        val audio = ByteArray(4096) { i -> if (i % 7 == 0) 0 else 0xFB.toByte() }
        assertNull(RadioResolver.readTextOrNull(ByteArrayInputStream(audio)))
        // Short binary answers too.
        assertNull(RadioResolver.readTextOrNull(ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0))))
    }

    @Test
    fun readTextOrNull_cutsLongAnswers() {
        val line = "http://a.example/stream\n"
        val long = line.repeat(RadioResolver.MAX_BODY_BYTES / line.length + 100)
        val read = RadioResolver.readTextOrNull(ByteArrayInputStream(long.toByteArray()))
        assertEquals(RadioResolver.MAX_BODY_BYTES, read?.length)
    }

    @Test
    fun readTextOrNull_keepsWhatArrivedBeforeATimeout() {
        val first = "#EXTM3U\nhttp://a.example/s\n".toByteArray()
        val input = object : InputStream() {
            var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent) throw java.io.InterruptedIOException("timeout")
                sent = true
                first.copyInto(b, off)
                return first.size
            }
        }
        assertEquals("#EXTM3U\nhttp://a.example/s\n", RadioResolver.readTextOrNull(input))
    }

    @Test
    fun readTextOrNull_emptyBody() {
        assertEquals("", RadioResolver.readTextOrNull(ByteArrayInputStream(ByteArray(0))))
    }

    // ---- Resolution cache ----------------------------------------------------------------------------------------

    @Test
    fun cache_expiresEntries() {
        var now = 0L
        val cache = RadioResolutionCache(clock = { now })
        cache.put("u", RadioStream("http://a.example/s"), ttlMs = 100)
        assertEquals(RadioStream("http://a.example/s"), cache.get("u"))
        now = 99
        assertEquals(RadioStream("http://a.example/s"), cache.get("u"))
        now = 100
        assertNull(cache.get("u"))
        assertEquals(0, cache.size)
    }

    @Test
    fun cache_servesAnExpiredResolutionStaleUntilItsStaleWindowEnds() {
        var now = 0L
        val cache = RadioResolutionCache(clock = { now })
        val stream = RadioStream("http://a.example/s")
        cache.put("u", stream, ttlMs = 100, staleForMs = 1_000)
        assertNull(cache.getStale("u")) // Still fresh: get answers.
        now = 100
        assertNull(cache.get("u"))
        assertEquals(stream, cache.getStale("u"))
        assertEquals(1, cache.size)
        now = 1_099
        assertEquals(stream, cache.getStale("u"))
        now = 1_100
        assertNull(cache.getStale("u"))
        assertEquals(0, cache.size)
    }

    @Test
    fun cache_entriesWithoutStaleWindowAreNeverServedStale() {
        var now = 0L
        val cache = RadioResolutionCache(clock = { now })
        cache.put("u", RadioStream("http://a.example/s"), ttlMs = 100)
        now = 100
        assertNull(cache.getStale("u"))
        assertNull(cache.get("u"))
    }

    @Test
    fun cache_aRefreshReplacesTheStaleEntry() {
        var now = 0L
        val cache = RadioResolutionCache(clock = { now })
        cache.put("u", RadioStream("http://old.example/s"), ttlMs = 100, staleForMs = 1_000)
        now = 200
        cache.put("u", RadioStream("http://new.example/s"), ttlMs = 100, staleForMs = 1_000)
        assertEquals(RadioStream("http://new.example/s"), cache.get("u"))
        assertNull(cache.getStale("u"))
    }

    @Test
    fun cache_staysBounded() {
        var now = 0L
        val cache = RadioResolutionCache(maxEntries = 3, clock = { now })
        for (i in 1..5) {
            now = i.toLong()
            cache.put("u$i", RadioStream("http://a.example/$i"), ttlMs = 1_000)
        }
        assertEquals(3, cache.size)
        assertNull(cache.get("u1"))
        assertNull(cache.get("u2"))
        assertEquals(RadioStream("http://a.example/5"), cache.get("u5"))
    }

    // ---- Android Auto nodes --------------------------------------------------------------------------------------

    @Test
    fun pageRange_unpagedListsAreCapped() {
        assertEquals(0 until 100, radioPageRange(250, 0, Int.MAX_VALUE, 100))
        assertEquals(0 until 7, radioPageRange(7, 0, Int.MAX_VALUE, 100))
        assertNull(radioPageRange(250, 1, Int.MAX_VALUE, 100))
    }

    @Test
    fun pageRange_pagesAndEdges() {
        assertEquals(0 until 10, radioPageRange(25, 0, 10, 100))
        assertEquals(20 until 25, radioPageRange(25, 2, 10, 100))
        assertNull(radioPageRange(25, 3, 10, 100))
        assertNull(radioPageRange(0, 0, 10, 100))
        assertNull(radioPageRange(25, -1, 10, 100))
        assertNull(radioPageRange(25, 0, 0, 100))
        assertNull(radioPageRange(25, Int.MAX_VALUE, 1_000_000, 100))
    }

    @Test
    fun changeIds_listOnlyWhenTheCountStays() {
        assertEquals(listOf(MediaIds.node(MediaIds.Nodes.RADIO, "srv")), radioChangeIds("srv", 3, "srv", 3))
    }

    @Test
    fun changeIds_homeWhenTheRowChanges() {
        assertEquals(
            listOf(MediaIds.node(MediaIds.Nodes.RADIO, "srv"), MediaIds.node(MediaIds.Tabs.HOME)),
            radioChangeIds("srv", 0, "srv", 2),
        )
    }

    @Test
    fun changeIds_bothListsAfterASwitch() {
        assertEquals(
            listOf(
                MediaIds.node(MediaIds.Nodes.RADIO, "b"),
                MediaIds.node(MediaIds.Nodes.RADIO, "a"),
                MediaIds.node(MediaIds.Tabs.HOME),
            ),
            radioChangeIds("a", 2, "b", 2),
        )
    }
}
