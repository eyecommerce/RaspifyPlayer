package com.raspify.player.data.downloads

import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import com.raspify.player.core.model.CUSTOM_RADIO_SOURCE_ID
import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadEngineTest {

    private val base = "http://pi.local:4533/rest/stream.view?id=s1&u=me&t=abc&s=salt&v=1.16.1&c=Raspify&f=json"

    // ---- Quality tag and stream cache key

    @Test
    fun `an untouched stream is raw`() {
        assertEquals("raw", streamQualityTag(base))
        assertEquals("raw", streamQualityTag("$base&format=raw"))
        assertEquals("raw", streamQualityTag("$base&format=raw&maxBitRate=320"))
        assertEquals("raw", streamQualityTag("$base&maxBitRate=0"))
    }

    @Test
    fun `a transcode is tagged by format and bitrate`() {
        assertEquals("mp3-320", streamQualityTag("$base&maxBitRate=320&format=mp3"))
        assertEquals("mp3-320", streamQualityTag("$base&format=MP3&maxBitRate=320"))
        assertEquals("mp3", streamQualityTag("$base&format=mp3"))
        assertEquals("auto-192", streamQualityTag("$base&maxBitRate=192"))
    }

    @Test
    fun `missing, empty or garbage values fall back`() {
        assertEquals("raw", streamQualityTag("$base&format=&maxBitRate="))
        assertEquals("mp3", streamQualityTag("$base&format=mp3&maxBitRate=abc"))
        assertEquals("mp3", streamQualityTag("$base&format=mp3&maxBitRate=-5"))
        assertEquals("raw", streamQualityTag("not a url"))
        assertEquals("raw", streamQualityTag(""))
        assertEquals("ogg_x", streamQualityTag("$base&format=ogg%2Fx"))
    }

    @Test
    fun `each encoding has its own stream cache entry`() {
        val raw = streamCacheKey("srv/s1", base)
        val mp3 = streamCacheKey("srv/s1", "$base&format=mp3&maxBitRate=320")
        assertEquals("srv/s1#raw", raw)
        assertEquals("srv/s1#mp3-320", mp3)
        assertTrue(raw != mp3)
    }

    // ---- Playback route

    @Test
    fun `a spec without a key goes to the network`() {
        assertEquals(PlaybackRoute.NETWORK, choosePlaybackRoute(null) { error("not asked") })
        assertEquals(PlaybackRoute.NETWORK, choosePlaybackRoute("") { error("not asked") })
    }

    @Test
    fun `a completed download is read from the download cache`() {
        assertEquals(PlaybackRoute.DOWNLOADED, choosePlaybackRoute("srv/s1") { it == "srv/s1" })
    }

    @Test
    fun `any other keyed song goes through the stream cache`() {
        assertEquals(PlaybackRoute.STREAM_CACHE, choosePlaybackRoute("srv/s2") { it == "srv/s1" })
    }

    @Test
    fun `once loaded the in-memory keys decide`() {
        val keys = setOf("srv/s1")
        assertTrue(downloadIsCompleted("srv/s1", true, keys) { error("not asked") })
        assertFalse(downloadIsCompleted("srv/s2", true, keys) { error("not asked") })
    }

    @Test
    fun `before the index is loaded the index itself is asked`() {
        // Cold start (Android Auto resuming offline): the in-memory set is still empty.
        assertTrue(downloadIsCompleted("srv/s1", false, emptySet()) { it == "srv/s1" })
        assertFalse(downloadIsCompleted("srv/s2", false, emptySet()) { it == "srv/s1" })
        assertFalse(downloadIsCompleted("srv/s3", false, emptySet()) { null })
        // A broken database (DatabaseIOException) means "not completed", never a crash.
        assertFalse(downloadIsCompleted("srv/s1", false, emptySet()) { throw java.io.IOException("db") })
        assertFalse(downloadIsCompleted("srv/s1", false, emptySet()) { throw IllegalStateException("db") })
    }

    // ---- States, progress, requirements

    @Test
    fun `media3 states map to the app's states`() {
        assertEquals(DownloadState.QUEUED, downloadStateOf(Download.STATE_QUEUED))
        assertEquals(DownloadState.QUEUED, downloadStateOf(Download.STATE_STOPPED))
        assertEquals(DownloadState.QUEUED, downloadStateOf(Download.STATE_RESTARTING))
        assertEquals(DownloadState.DOWNLOADING, downloadStateOf(Download.STATE_DOWNLOADING))
        assertEquals(DownloadState.COMPLETED, downloadStateOf(Download.STATE_COMPLETED))
        assertEquals(DownloadState.FAILED, downloadStateOf(Download.STATE_FAILED))
        assertNull(downloadStateOf(Download.STATE_REMOVING))
        assertNull(downloadStateOf(42))
    }

    @Test
    fun `progress is never negative and completed is full`() {
        assertEquals(0f, downloadProgressOf(DownloadState.DOWNLOADING, -1f), 0f) // C.PERCENTAGE_UNSET: a transcode
        assertEquals(0f, downloadProgressOf(DownloadState.DOWNLOADING, Float.NaN), 0f)
        assertEquals(0.5f, downloadProgressOf(DownloadState.DOWNLOADING, 50f), 0.0001f)
        assertEquals(1f, downloadProgressOf(DownloadState.DOWNLOADING, 130f), 0f)
        assertEquals(1f, downloadProgressOf(DownloadState.COMPLETED, -1f), 0f)
        assertEquals(0.25f, downloadProgressOf(DownloadState.QUEUED, 25f), 0.0001f)
    }

    @Test
    fun `wifi only requires an unmetered network`() {
        assertEquals(Requirements.NETWORK_UNMETERED, downloadRequirementsFor(wifiOnly = true))
        assertEquals(Requirements.NETWORK, downloadRequirementsFor(wifiOnly = false))
    }

    // ---- What can be downloaded, and how it is submitted

    @Test
    fun `only server songs are downloadable`() {
        assertTrue(isDownloadableSong(Song(id = "s1", sourceId = "srv", title = "A")))
        assertFalse(isDownloadableSong(Song(id = "s1", sourceId = LOCAL_SOURCE_ID, title = "A")))
        assertFalse(isDownloadableSong(Song(id = "s1", sourceId = CUSTOM_RADIO_SOURCE_ID, title = "A")))
        assertFalse(isDownloadableSong(Song(id = "", sourceId = "srv", title = "A")))
        assertTrue(isHttpUrl("HTTPS://x/rest/stream.view"))
        assertFalse(isHttpUrl("content://media/external/audio/media/1"))
    }

    @Test
    fun `submission depends on what the index holds`() {
        val mp3 = "$base&format=mp3&maxBitRate=320"
        assertEquals(DownloadSubmit.NEW, downloadSubmitFor(null, null, base))
        assertEquals(DownloadSubmit.SKIP, downloadSubmitFor(Download.STATE_QUEUED, base, base))
        assertEquals(DownloadSubmit.SKIP, downloadSubmitFor(Download.STATE_DOWNLOADING, base, mp3))
        assertEquals(DownloadSubmit.SKIP, downloadSubmitFor(Download.STATE_COMPLETED, base, mp3))
        // A failed raw download with the same URL resumes; anything else restarts from scratch (no stitching).
        assertEquals(DownloadSubmit.RESUME, downloadSubmitFor(Download.STATE_FAILED, base, base))
        assertEquals(DownloadSubmit.RESTART, downloadSubmitFor(Download.STATE_FAILED, base, mp3))
        assertEquals(DownloadSubmit.RESTART, downloadSubmitFor(Download.STATE_FAILED, mp3, mp3))
        assertEquals(DownloadSubmit.RESTART, downloadSubmitFor(Download.STATE_REMOVING, base, base))
    }

    // ---- Offline lists

    private fun entry(
        id: String,
        albumId: String?,
        at: Long,
        state: DownloadState = DownloadState.COMPLETED,
        source: String = "srv",
        track: Int? = null,
        artist: String? = "Artista",
        cover: String? = null,
    ) = DownloadedSong(
        song = Song(
            id = id, sourceId = source, title = "T$id", album = albumId?.let { "Album $it" }, albumId = albumId,
            artist = artist, artistId = artist?.let { "ar-$it" }, track = track, coverArtId = cover, durationMs = 1000,
        ),
        state = state,
        progress = 1f,
        bytes = 10,
        updatedAt = at,
    )

    @Test
    fun `completed songs are newest first and per source`() {
        val entries = listOf(
            entry("1", "a", at = 10),
            entry("2", "a", at = 30),
            entry("3", "b", at = 20, state = DownloadState.DOWNLOADING),
            entry("4", "b", at = 40, source = "other"),
        )
        assertEquals(listOf("2", "1"), completedSongsOf(entries, "srv").map { it.id })
        assertEquals(listOf("4"), completedSongsOf(entries, "other").map { it.id })
    }

    @Test
    fun `albums group the downloaded songs, newest download first`() {
        val entries = listOf(
            entry("1", "a", at = 10, track = 2, cover = "cov-a2"),
            entry("2", "a", at = 15, track = 1, cover = "cov-a1"),
            entry("3", "b", at = 20),
            entry("4", null, at = 50),
            entry("5", "c", at = 60, state = DownloadState.QUEUED),
        )
        val albums = downloadedAlbumsOf(entries, "srv", "Album sconosciuto")
        assertEquals(listOf("b", "a"), albums.map { it.id })
        val a = albums[1]
        assertEquals("Album a", a.name)
        assertEquals(2, a.songCount)
        assertEquals(2000L, a.durationMs)
        assertEquals("cov-a1", a.coverArtId) // first in track order
        assertEquals("Artista", a.artist)
        assertEquals("ar-Artista", a.artistId)
    }

    @Test
    fun `an album without a title gets the fallback name`() {
        val untitled = entry("1", "x", at = 1).let { it.copy(song = it.song.copy(album = " ")) }
        assertEquals("Album sconosciuto", downloadedAlbumsOf(listOf(untitled), "srv", "Album sconosciuto")[0].name)
    }

    // ---- Stream cache entry when the wanted quality is not cached

    private val keysOnDisk = listOf("srv/s1#raw", "srv/s1#mp3-320", "srv/s10#raw", "srv/s1#x#raw", "other/s1#raw")

    private fun choose(complete: Set<String>, prefer: Boolean = true, primary: String = "srv/s1#mp3-128") =
        chooseStreamCacheKey("srv/s1", primary, prefer, { it in complete }, { keysOnDisk })

    @Test
    fun `offline, a complete copy at another quality is read`() {
        assertEquals(StreamCacheChoice("srv/s1#raw", alternate = true), choose(setOf("srv/s1#raw")))
        // raw first, then by name; another song's entries never match.
        assertEquals(StreamCacheChoice("srv/s1#raw", alternate = true), choose(setOf("srv/s1#raw", "srv/s1#mp3-320")))
        assertEquals(StreamCacheChoice("srv/s1#mp3-320", alternate = true), choose(setOf("srv/s1#mp3-320", "srv/s10#raw")))
    }

    @Test
    fun `a partial copy at another quality is never read`() {
        assertEquals(StreamCacheChoice("srv/s1#mp3-128", alternate = false), choose(emptySet()))
        assertEquals(StreamCacheChoice("srv/s1#mp3-128", alternate = false), choose(setOf("srv/s10#raw", "srv/s1#x#raw", "other/s1#raw")))
    }

    @Test
    fun `the wanted quality wins when it is complete, or when cached copies are not preferred`() {
        assertEquals(
            StreamCacheChoice("srv/s1#mp3-128", alternate = false),
            choose(setOf("srv/s1#mp3-128", "srv/s1#raw")),
        )
        var asked = false
        val online = chooseStreamCacheKey("srv/s1", "srv/s1#mp3-128", false, { asked = true; true }, { keysOnDisk })
        assertEquals(StreamCacheChoice("srv/s1#mp3-128", alternate = false), online)
        assertFalse(asked)
    }

    @Test
    fun `a broken cache falls back to the wanted quality`() {
        val broken = chooseStreamCacheKey("srv/s1", "srv/s1#mp3-128", true, { false }, { throw IllegalStateException("released") })
        assertEquals(StreamCacheChoice("srv/s1#mp3-128", alternate = false), broken)
    }
}
