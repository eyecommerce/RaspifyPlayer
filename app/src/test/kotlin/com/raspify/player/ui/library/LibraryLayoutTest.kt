package com.raspify.player.ui.library

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Song
import com.raspify.player.core.model.SourceKind
import com.raspify.player.data.downloads.DownloadState
import com.raspify.player.data.downloads.DownloadedSong
import com.raspify.player.data.prefs.AlbumGridSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LibraryLayoutTest {

    /** The grid's own width on a phone: screen width minus the 16dp side padding on both sides. */
    private fun phoneColumns(screenWidthDp: Int, size: AlbumGridSize): Int =
        adaptiveGridColumns(screenWidthDp - 32, coverGridMinCellWidthDp(size))

    @Test
    fun gridColumnsPerSizeOnPhones() {
        for (width in listOf(360, 393, 411, 430)) {
            assertEquals("small @$width", 3, phoneColumns(width, AlbumGridSize.SMALL))
            assertEquals("medium @$width", 2, phoneColumns(width, AlbumGridSize.MEDIUM))
            assertEquals("large @$width", 1, phoneColumns(width, AlbumGridSize.LARGE))
        }
    }

    @Test
    fun gridColumnsGrowOnWideScreens() {
        val tablet = 840
        val small = phoneColumns(tablet, AlbumGridSize.SMALL)
        val medium = phoneColumns(tablet, AlbumGridSize.MEDIUM)
        val large = phoneColumns(tablet, AlbumGridSize.LARGE)
        assertTrue(small > medium && medium > large && large >= 3)
    }

    @Test
    fun mediumIsTheV1Grid() {
        assertEquals(150, coverGridMinCellWidthDp(AlbumGridSize.MEDIUM))
    }

    @Test
    fun adaptiveColumnsNeverBelowOne() {
        assertEquals(1, adaptiveGridColumns(0, 150))
        assertEquals(1, adaptiveGridColumns(-40, 150))
        assertEquals(1, adaptiveGridColumns(100, 0))
        // Exactly two cells and one gap.
        assertEquals(2, adaptiveGridColumns(150 + 16 + 150, 150))
        assertEquals(1, adaptiveGridColumns(150 + 16 + 149, 150))
    }

    @Test
    fun albumRowShowsYearOrSongCount() {
        assertEquals(AlbumRowDetail.Year(1997), albumRowDetail(year = 1997, songCount = 12))
        assertEquals(AlbumRowDetail.Songs(12), albumRowDetail(year = null, songCount = 12))
        assertEquals(AlbumRowDetail.Songs(3), albumRowDetail(year = 0, songCount = 3))
        assertEquals(AlbumRowDetail.Songs(3), albumRowDetail(year = 123456, songCount = 3))
        assertEquals(AlbumRowDetail.None, albumRowDetail(year = null, songCount = 0))
    }

    @Test
    fun onlyServersCanFilterDownloads() {
        assertTrue(sourceCanDownload(SourceKind.SUBSONIC))
        assertFalse(sourceCanDownload(SourceKind.LOCAL))
    }

    private fun album(id: String, name: String, artist: String? = null, starred: Boolean = false) =
        Album(id = id, sourceId = "srv", name = name, artist = artist, starred = starred)

    private val downloaded = listOf(
        album("1", "Zucchero", "Zucchero", starred = true),
        album("2", "àmore", "Battiato"),
        album("3", "Bella", "Battiato", starred = true),
        album("1", "Zucchero (doppione)", "Zucchero"),
    )

    @Test
    fun downloadedAlbumsKeepDownloadOrderForUnknownOrders() {
        for (sort in listOf(AlbumListType.NEWEST, AlbumListType.RECENT, AlbumListType.FREQUENT, null)) {
            assertEquals(listOf("1", "2", "3"), sortDownloadedAlbums(downloaded, sort).map { it.id })
        }
    }

    @Test
    fun downloadedAlbumsAlphabeticalIgnoresCaseAndAccents() {
        assertEquals(
            listOf("2", "3", "1"),
            sortDownloadedAlbums(downloaded, AlbumListType.ALPHABETICAL_BY_NAME).map { it.id },
        )
        assertEquals(
            listOf("2", "3", "1"),
            sortDownloadedAlbums(downloaded, AlbumListType.ALPHABETICAL_BY_ARTIST).map { it.id },
        )
    }

    @Test
    fun downloadedAlbumsStarredAndRandom() {
        assertEquals(listOf("1", "3"), sortDownloadedAlbums(downloaded, AlbumListType.STARRED).map { it.id })
        val shuffled = sortDownloadedAlbums(downloaded, AlbumListType.RANDOM, Random(7)).map { it.id }
        assertEquals(setOf("1", "2", "3"), shuffled.toSet())
        assertEquals(3, shuffled.size)
    }

    private fun entry(id: String, src: String, state: DownloadState) = DownloadedSong(
        song = Song(id = id, sourceId = src, title = "Brano $id"),
        state = state,
        progress = if (state == DownloadState.COMPLETED) 1f else 0.5f,
        bytes = 1000L,
        updatedAt = 0L,
    )

    @Test
    fun completedSongIdsOfOneSource() {
        val map = listOf(
            entry("a", "srv", DownloadState.COMPLETED),
            entry("b", "srv", DownloadState.DOWNLOADING),
            entry("c", "srv", DownloadState.FAILED),
            entry("d", "other", DownloadState.COMPLETED),
            entry("e", "srv", DownloadState.COMPLETED),
        ).associateBy { "${it.song.sourceId}/${it.song.id}" }
        assertEquals(setOf("a", "e"), completedSongIds(map, "srv"))
        assertEquals(setOf("d"), completedSongIds(map, "other"))
        assertEquals(emptySet<String>(), completedSongIds(emptyMap(), "srv"))
    }

    @Test
    fun progressTicksDoNotChangeTheCompletedSet() {
        val before = mapOf("srv/a" to entry("a", "srv", DownloadState.COMPLETED), "srv/b" to entry("b", "srv", DownloadState.DOWNLOADING))
        val after = before + ("srv/b" to entry("b", "srv", DownloadState.DOWNLOADING).copy(progress = 0.9f))
        assertEquals(completedSongIds(before, "srv"), completedSongIds(after, "srv"))
    }
}
