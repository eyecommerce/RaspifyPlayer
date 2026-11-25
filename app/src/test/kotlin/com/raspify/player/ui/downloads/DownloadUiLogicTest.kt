package com.raspify.player.ui.downloads

import com.raspify.player.core.model.LOCAL_SOURCE_ID
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.downloads.DownloadsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadUiLogicTest {

    private fun song(id: String, src: String = "srv", title: String = "Brano $id") =
        Song(id = id, sourceId = src, title = title)

    private fun entry(
        song: Song,
        state: DownloadState,
        progress: Float = 0f,
        bytes: Long = 0L,
        updatedAt: Long = 0L,
    ) = DownloadedSong(song, state, progress, bytes, updatedAt)

    private fun mapOf(vararg entries: DownloadedSong): Map<String, DownloadedSong> =
        entries.associateBy { DownloadsRepository.keyOf(it.song.sourceId, it.song.id) }

    // ---- formatBytes ----

    @Test
    fun formatBytes_italianStyle() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("0 B", formatBytes(-5))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("1,5 KB", formatBytes(1536))
        assertEquals("12 KB", formatBytes(12 * 1024))
        assertEquals("350 MB", formatBytes(350L * 1024 * 1024))
        assertEquals("1,2 GB", formatBytes((1.2 * 1024 * 1024 * 1024).toLong()))
        assertEquals("1 GB", formatBytes(1024L * 1024 * 1024))
        assertEquals("9,5 MB", formatBytes((9.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatBytes_roundingMovesToNextUnit() {
        // 1023.96 KB would print as "1024 KB".
        assertEquals("1 MB", formatBytes(1024L * 1024 - 40))
        // 9.97 MB rounds to "10" without a decimal.
        assertEquals("10 MB", formatBytes((9.97 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatCacheSizeMb_settingsChoices() {
        assertEquals("500 MB", formatCacheSizeMb(500))
        assertEquals("1 GB", formatCacheSizeMb(1024))
        assertEquals("2 GB", formatCacheSizeMb(2048))
        assertEquals("5 GB", formatCacheSizeMb(5120))
        assertEquals("0 B", formatCacheSizeMb(-1))
    }

    // ---- song badge ----

    @Test
    fun songBadge_followsState() {
        val s = song("1")
        assertEquals(SongDownloadBadge.None, songDownloadBadge(null))
        assertEquals(SongDownloadBadge.None, songDownloadBadge(entry(s, DownloadState.FAILED)))
        assertEquals(SongDownloadBadge.Done, songDownloadBadge(entry(s, DownloadState.COMPLETED, 1f)))
        assertEquals(SongDownloadBadge.Active(null), songDownloadBadge(entry(s, DownloadState.QUEUED)))
        // Transcoded download: unknown length, progress 0 -> indeterminate.
        assertEquals(SongDownloadBadge.Active(null), songDownloadBadge(entry(s, DownloadState.DOWNLOADING, 0f)))
        assertEquals(SongDownloadBadge.Active(0.42f), songDownloadBadge(entry(s, DownloadState.DOWNLOADING, 0.4213f)))
        assertEquals(SongDownloadBadge.Active(1f), songDownloadBadge(entry(s, DownloadState.DOWNLOADING, 3f)))
    }

    @Test
    fun quantizedProgress_handlesGarbage() {
        assertNull(quantizedProgress(Float.NaN))
        assertNull(quantizedProgress(-1f))
        assertNull(quantizedProgress(0.001f))
        assertEquals(0.5f, quantizedProgress(0.499f)!!, 0f)
    }

    @Test
    fun isDownloadable_onlyServerSongs() {
        assertTrue(isDownloadable(song("1")))
        assertFalse(isDownloadable(song("1", src = LOCAL_SOURCE_ID)))
        assertFalse(isDownloadable(song("1", src = "")))
    }

    // ---- list summary ----

    @Test
    fun summary_noneWhenNothingDownloaded() {
        val songs = listOf(song("1"), song("2"))
        val summary = summarizeListDownloads(songs, emptyMap())
        assertEquals(ListDownloadStatus.NONE, summary.status)
        assertEquals(2, summary.total)
        assertNull(summary.progress)
    }

    @Test
    fun summary_localAndEmptyListsHaveNothingToDownload() {
        assertEquals(0, summarizeListDownloads(emptyList(), emptyMap()).total)
        val local = listOf(song("1", src = LOCAL_SOURCE_ID))
        val summary = summarizeListDownloads(local, emptyMap())
        assertEquals(0, summary.total)
        assertEquals(ListDownloadStatus.NONE, summary.status)
        assertFalse(hasDownloadableSongs(local))
    }

    @Test
    fun summary_someDownloading() {
        val a = song("a")
        val b = song("b")
        val c = song("c")
        val d = song("d")
        val map = mapOf(
            entry(a, DownloadState.COMPLETED, 1f),
            entry(b, DownloadState.DOWNLOADING, 0.5f),
            entry(c, DownloadState.QUEUED),
        )
        val summary = summarizeListDownloads(listOf(a, b, c, d), map)
        assertEquals(ListDownloadStatus.DOWNLOADING, summary.status)
        assertEquals(4, summary.total)
        assertEquals(1, summary.completed)
        assertEquals(2, summary.active)
        // (1 + 0.5) / 4
        assertEquals(0.38f, summary.progress!!, 0.001f)
    }

    @Test
    fun summary_partialAndComplete() {
        val a = song("a")
        val b = song("b")
        val partial = summarizeListDownloads(listOf(a, b), mapOf(entry(a, DownloadState.COMPLETED, 1f)))
        assertEquals(ListDownloadStatus.PARTIAL, partial.status)

        val failed = summarizeListDownloads(
            listOf(a, b),
            mapOf(entry(a, DownloadState.COMPLETED, 1f), entry(b, DownloadState.FAILED)),
        )
        assertEquals(ListDownloadStatus.PARTIAL, failed.status)
        assertEquals(1, failed.failed)

        val complete = summarizeListDownloads(
            listOf(a, b, song("x", src = LOCAL_SOURCE_ID)),
            mapOf(entry(a, DownloadState.COMPLETED, 1f), entry(b, DownloadState.COMPLETED, 1f)),
        )
        assertEquals(ListDownloadStatus.COMPLETE, complete.status)
        assertEquals(2, complete.total)
        assertEquals(1f, complete.progress!!, 0f)
    }

    @Test
    fun summary_duplicatesCountedOnce() {
        val a = song("a")
        val summary = summarizeListDownloads(listOf(a, a, a), mapOf(entry(a, DownloadState.COMPLETED, 1f)))
        assertEquals(1, summary.total)
        assertEquals(ListDownloadStatus.COMPLETE, summary.status)
    }

    @Test
    fun summary_sameIdOnDifferentSourcesAreDifferentSongs() {
        val a = song("1", src = "srv1")
        val b = song("1", src = "srv2")
        val summary = summarizeListDownloads(listOf(a, b), mapOf(entry(a, DownloadState.COMPLETED, 1f)))
        assertEquals(2, summary.total)
        assertEquals(ListDownloadStatus.PARTIAL, summary.status)
    }

    @Test
    fun songsInStates_selectsMissingAndRunning() {
        val a = song("a")
        val b = song("b")
        val c = song("c")
        val d = song("d")
        val local = song("l", src = LOCAL_SOURCE_ID)
        val map = mapOf(
            entry(a, DownloadState.COMPLETED, 1f),
            entry(b, DownloadState.FAILED),
            entry(c, DownloadState.DOWNLOADING, 0.2f),
        )
        val songs = listOf(a, b, c, d, d, local)
        assertEquals(listOf(b, d), songsInStates(songs, map, STATES_TO_DOWNLOAD))
        assertEquals(listOf(c), songsInStates(songs, map, STATES_IN_PROGRESS))
    }

    // ---- downloads screen ----

    @Test
    fun overview_sectionsAndOrder() {
        val old = entry(song("old"), DownloadState.COMPLETED, 1f, bytes = 100, updatedAt = 1)
        val new = entry(song("new"), DownloadState.COMPLETED, 1f, bytes = 200, updatedAt = 5)
        val queuedFirst = entry(song("q1"), DownloadState.QUEUED, updatedAt = 2)
        val queuedLater = entry(song("q2"), DownloadState.QUEUED, updatedAt = 3)
        val running = entry(song("run"), DownloadState.DOWNLOADING, 0.3f, updatedAt = 9)
        val failed = entry(song("f"), DownloadState.FAILED, updatedAt = 4)
        val overview = downloadsOverview(mapOf(old, queuedLater, failed, new, running, queuedFirst))

        assertEquals(listOf(running, queuedFirst, queuedLater), overview.active)
        assertEquals(listOf(failed), overview.failed)
        assertEquals(listOf(new, old), overview.completed)
        assertEquals(300L, overview.completedBytes)
        assertFalse(overview.isEmpty)
        assertEquals(2, completedCount(mapOf(old, new, failed)))
    }

    @Test
    fun overview_empty() {
        val overview = downloadsOverview(emptyMap())
        assertTrue(overview.isEmpty)
        assertEquals(0L, overview.completedBytes)
    }
}
