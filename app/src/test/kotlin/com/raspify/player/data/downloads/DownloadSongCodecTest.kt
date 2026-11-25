package com.raspify.player.data.downloads

import com.raspify.player.core.model.ReplayGain
import com.raspify.player.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSongCodecTest {

    private fun decode(json: String): Song? = DownloadSongCodec.decode(json.toByteArray(Charsets.UTF_8))

    @Test
    fun `a song survives the round trip`() {
        val song = Song(
            id = "tr-1",
            sourceId = "srv-1",
            title = "Canzone",
            artist = "Artista",
            artistId = "ar-1",
            album = "Album",
            albumId = "al-1",
            coverArtId = "co-1",
            durationMs = 215_000L,
            track = 3,
            disc = 1,
            year = 1999,
            genre = "Rock",
            starred = true,
            bitRateKbps = 320,
            suffix = "mp3",
            replayGain = ReplayGain(trackGainDb = -7.5f, albumGainDb = -6.1f, trackPeak = 0.98f, albumPeak = 1.02f),
        )
        assertEquals(song, DownloadSongCodec.decode(DownloadSongCodec.encode(song)))
    }

    @Test
    fun `a minimal song survives the round trip`() {
        val song = Song(id = "1", sourceId = "s", title = "T")
        assertEquals(song, DownloadSongCodec.decode(DownloadSongCodec.encode(song)))
    }

    @Test
    fun `garbage is skipped`() {
        assertNull(DownloadSongCodec.decode(null))
        assertNull(DownloadSongCodec.decode(ByteArray(0)))
        assertNull(DownloadSongCodec.decode(byteArrayOf(0x00, 0x7F, -0x01)))
        assertNull(decode("not json"))
        assertNull(decode("[1,2,3]"))
        assertNull(decode("{}"))
        assertNull(decode("""{"id":"1"}"""))
        assertNull(decode("""{"sourceId":"s"}"""))
        assertNull(decode("""{"id":"","sourceId":"s"}"""))
        assertNull(decode("""{"id":5,"sourceId":"s"}"""))
    }

    @Test
    fun `wrong field types fall back to defaults`() {
        val song = decode(
            """{"id":"1","sourceId":"s","title":7,"durationMs":"long","track":"x","year":1e30,
               "starred":"yes","replayGain":"loud","bitRateKbps":-3,"coverArtId":""}""",
        )!!
        assertEquals("1", song.title) // the id stands in for a missing title
        assertEquals(0L, song.durationMs)
        assertNull(song.track)
        assertNull(song.year)
        assertEquals(false, song.starred)
        assertNull(song.replayGain)
        assertNull(song.bitRateKbps)
        assertNull(song.coverArtId)
    }

    @Test
    fun `replay gain without any gain is dropped`() {
        val song = decode("""{"id":"1","sourceId":"s","title":"T","replayGain":{"trackPeak":0.9}}""")!!
        assertNull(song.replayGain)
        val partial = decode("""{"id":"1","sourceId":"s","title":"T","replayGain":{"albumGainDb":-3.5}}""")!!
        assertEquals(ReplayGain(albumGainDb = -3.5f), partial.replayGain)
    }
}
