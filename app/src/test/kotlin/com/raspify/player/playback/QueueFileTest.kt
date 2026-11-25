package com.raspify.player.playback

import androidx.media3.common.Player
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.ReplayGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The queue file: the optional fields (ReplayGain, stations, endless shuffle) and compatibility with files written without them. */
class QueueFileTest {

    private val song = SavedItem(
        mediaId = MediaIds.song("srv-1", "s1"),
        sourceId = "srv-1",
        title = "Song",
        artist = "Band",
        album = "First",
        artworkUri = "content://com.raspify.player.artwork/cover/srv-1/al-1?size=800",
        durationMs = 200_000L,
        starred = true,
        albumId = "al-1",
        artistId = "ar-1",
        replayGain = ReplayGain(trackGainDb = -7.31f, albumGainDb = -6.5f, trackPeak = 0.977f, albumPeak = 1.0f),
    )

    private val station = SavedItem(
        mediaId = MediaIds.radio("custom", "radio-1"),
        sourceId = "custom",
        title = "Radio Uno",
        artist = null,
        album = null,
        artworkUri = null,
        durationMs = 0L,
        starred = false,
        albumId = null,
        artistId = null,
        streamUri = "http://icecast.example.com/uno.mp3",
    )

    /** An HLS station whose URL does not say so: its MIME type travels with the stream. */
    private val hlsStation = station.copy(
        mediaId = MediaIds.radio("srv-1", "7"),
        sourceId = "srv-1",
        title = "Radio Due",
        streamUri = "https://live.example.com/due/playlist?fmt=hls",
        streamMimeType = "application/x-mpegURL",
    )

    @Test
    fun `a queue with the optional fields round-trips`() {
        val queue = SavedQueue(
            items = listOf(song, station, hlsStation),
            currentIndex = 1,
            positionMs = 1234L,
            shuffle = false,
            repeatMode = Player.REPEAT_MODE_ALL,
            endlessSourceId = "srv-1",
        )
        val decoded = QueueStore.decodeQueue(QueueStore.encodeQueue(queue))
        assertEquals(queue, decoded)
        assertNull(decoded!!.items[1].streamMimeType)
        assertEquals("application/x-mpegURL", decoded.items[2].streamMimeType)
    }

    @Test
    fun `endless shuffle off and missing ReplayGain stay null`() {
        val queue = SavedQueue(
            items = listOf(song.copy(replayGain = null)),
            currentIndex = 0,
            positionMs = 0L,
            shuffle = true,
            repeatMode = Player.REPEAT_MODE_OFF,
        )
        val decoded = QueueStore.decodeQueue(QueueStore.encodeQueue(queue))!!
        assertNull(decoded.endlessSourceId)
        assertNull(decoded.items.single().replayGain)
        assertNull(decoded.items.single().streamUri)
    }

    @Test
    fun `a v1 file still loads`() {
        val v1 = """{"v":1,"index":0,"position":5000,"shuffle":false,"repeat":0,"items":[
            {"id":"song/srv-1/s1","src":"srv-1","title":"Song","dur":200000,"star":false}
        ]}"""
        val decoded = QueueStore.decodeQueue(v1)!!
        assertEquals(5000L, decoded.positionMs)
        assertNull(decoded.endlessSourceId)
        assertNull(decoded.items.single().replayGain)
    }
}
