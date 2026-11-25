package com.raspify.player.playback

import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.core.model.Song
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsNodesTest {

    private fun pathOf(mediaId: String): List<String> = (MediaIds.parse(mediaId) as MediaRef.Node).path

    @Test
    fun parsesTheNodesItProduces() {
        assertEquals(
            DownloadsNodePath.Albums("srv 1/x"),
            DownloadsNodePath.parse(pathOf(MediaIds.node(MediaIds.Nodes.DOWNLOADS, "srv 1/x"))),
        )
        assertEquals(
            DownloadsNodePath.Part("srv", 3),
            DownloadsNodePath.parse(pathOf(MediaIds.node(MediaIds.Nodes.DOWNLOADS, "srv", DownloadsNodePath.PART, "3"))),
        )
    }

    @Test
    fun rejectsForeignOrBrokenPaths() {
        assertNull(DownloadsNodePath.parse(emptyList()))
        assertNull(DownloadsNodePath.parse(listOf("downloads")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "")))
        assertNull(DownloadsNodePath.parse(listOf("radio", "srv")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "srv", "part")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "srv", "part", "x")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "srv", "part", "-1")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "srv", "other", "1")))
        assertNull(DownloadsNodePath.parse(listOf("downloads", "srv", "part", "1", "extra")))
    }

    @Test
    fun partsCoverTheListUpToPartSizeParts() {
        assertTrue(downloadsPartRanges(0, 100).isEmpty())
        assertEquals(listOf(0 until 100), downloadsPartRanges(100, 100))
        assertEquals(listOf(0 until 100, 100 until 101), downloadsPartRanges(101, 100))
        val capped = downloadsPartRanges(50_000, 100)
        assertEquals(100, capped.size)
        assertEquals(9_900 until 10_000, capped.last())
        assertTrue(downloadsPartRanges(10, 0).isEmpty())
    }

    @Test
    fun firstSnapshotAndSourceSwitchesReloadNothing() {
        val current = DownloadsNodeSnapshot("a", listOf("1"))
        assertTrue(downloadsNodeChanges(null, current).isEmpty())
        assertTrue(downloadsNodeChanges(DownloadsNodeSnapshot("b", emptyList()), current).isEmpty())
    }

    @Test
    fun appearingGroupReloadsHomeAndTheNode() {
        val ids = downloadsNodeChanges(DownloadsNodeSnapshot("a", emptyList()), DownloadsNodeSnapshot("a", listOf("1")))
        assertEquals(listOf(MediaIds.node(MediaIds.Tabs.HOME), MediaIds.node(MediaIds.Nodes.DOWNLOADS, "a")), ids)
        val gone = downloadsNodeChanges(DownloadsNodeSnapshot("a", listOf("1")), DownloadsNodeSnapshot("a", emptyList()))
        assertEquals(ids, gone)
    }

    @Test
    fun changedAlbumsReloadOnlyTheNode() {
        val node = listOf(MediaIds.node(MediaIds.Nodes.DOWNLOADS, "a"))
        assertEquals(
            node,
            downloadsNodeChanges(DownloadsNodeSnapshot("a", listOf("1")), DownloadsNodeSnapshot("a", listOf("2", "1"))),
        )
        // A new song of an album already shown moves it to the front.
        assertEquals(
            node,
            downloadsNodeChanges(DownloadsNodeSnapshot("a", listOf("1", "2")), DownloadsNodeSnapshot("a", listOf("2", "1"))),
        )
        assertTrue(
            downloadsNodeChanges(DownloadsNodeSnapshot("a", listOf("1")), DownloadsNodeSnapshot("a", listOf("1"))).isEmpty(),
        )
    }

    private fun entry(id: String, state: DownloadState, bytes: Long = 0L, progress: Float = 0f) =
        "s/$id" to DownloadedSong(Song(id = id, sourceId = "s", title = id), state, progress, bytes, updatedAt = 0L)

    @Test
    fun progressTicksLeaveTheCompletedKeysUnchanged() {
        val before = mapOf(entry("1", DownloadState.COMPLETED), entry("2", DownloadState.DOWNLOADING, 10L, 0.1f))
        val after = mapOf(entry("1", DownloadState.COMPLETED), entry("2", DownloadState.DOWNLOADING, 99L, 0.9f))
        // The maps differ (so the repository's StateFlow emits), the debounced value does not.
        assertTrue(before != after)
        assertEquals(setOf("s/1"), completedDownloadKeys(before))
        assertEquals(completedDownloadKeys(before), completedDownloadKeys(after))
    }

    @Test
    fun completionsAndRemovalsChangeTheCompletedKeys() {
        val one = mapOf(entry("1", DownloadState.COMPLETED), entry("2", DownloadState.DOWNLOADING))
        val two = mapOf(entry("1", DownloadState.COMPLETED), entry("2", DownloadState.COMPLETED))
        // One removed while another completes: same count, different keys.
        val swapped = mapOf(entry("2", DownloadState.COMPLETED), entry("3", DownloadState.QUEUED))
        assertEquals(setOf("s/1", "s/2"), completedDownloadKeys(two))
        assertTrue(completedDownloadKeys(one) != completedDownloadKeys(two))
        assertEquals(setOf("s/2"), completedDownloadKeys(swapped))
        assertTrue(completedDownloadKeys(mapOf(entry("1", DownloadState.FAILED))).isEmpty())
    }
}
