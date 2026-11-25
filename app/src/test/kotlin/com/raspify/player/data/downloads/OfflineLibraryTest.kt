package com.raspify.player.data.downloads

import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class OfflineLibraryTest {

    private fun song(
        id: String,
        album: String? = null,
        albumId: String? = null,
        artist: String? = null,
        artistId: String? = null,
        track: Int? = null,
        disc: Int? = null,
        year: Int? = null,
        starred: Boolean = false,
        title: String = "Song $id",
        cover: String? = albumId?.let { "al-$it" },
    ) = Song(
        id = id,
        sourceId = "srv",
        title = title,
        artist = artist,
        artistId = artistId,
        album = album,
        albumId = albumId,
        coverArtId = cover,
        durationMs = 1_000L,
        track = track,
        disc = disc,
        year = year,
        starred = starred,
    )

    // Newest download first: b2 (album B), a2 (A), c1 (C), a1 (A), b1 (B), loose (no album).
    private val songs = listOf(
        song("b2", "Bravo", "B", "Zucchero", "z", track = 2, year = 1990, starred = true),
        song("a2", "Àlfa", "A", "Mina", "m", track = 2, year = 1975),
        song("c1", "charlie", "C", "Mina", "m", track = 1, year = 1980, title = "Città vuota"),
        song("a1", "Àlfa", "A", "Mina", "m", track = 1, year = 1975),
        song("b1", "Bravo", "B", "Zucchero", "z", track = 1, year = 1990),
        song("loose", title = "Senza album"),
    )

    private val library = OfflineLibrary("srv", songs)

    @Test
    fun newestAlbumsFollowTheMostRecentDownload() {
        assertEquals(listOf("B", "A", "C"), library.albumList(AlbumListType.NEWEST, 10, 0).map { it.id })
    }

    @Test
    fun albumListsPage() {
        assertEquals(listOf("A"), library.albumList(AlbumListType.NEWEST, 1, 1).map { it.id })
        assertEquals(emptyList<String>(), library.albumList(AlbumListType.NEWEST, 5, 3).map { it.id })
        assertEquals(emptyList<String>(), library.albumList(AlbumListType.NEWEST, 0, 0).map { it.id })
        assertEquals(listOf("B", "A"), library.albumList(AlbumListType.NEWEST, 2, -4).map { it.id })
        assertEquals(listOf("C"), library.albumList(AlbumListType.NEWEST, Int.MAX_VALUE, 2).map { it.id })
    }

    @Test
    fun alphabeticalListsIgnoreCaseAndAccents() {
        assertEquals(listOf("A", "B", "C"), library.albumList(AlbumListType.ALPHABETICAL_BY_NAME, 10, 0).map { it.id })
        // Mina (Àlfa, charlie) before Zucchero.
        assertEquals(listOf("A", "C", "B"), library.albumList(AlbumListType.ALPHABETICAL_BY_ARTIST, 10, 0).map { it.id })
    }

    @Test
    fun unsupportedListTypesAreEmpty() {
        assertTrue(library.albumList(AlbumListType.RECENT, 10, 0).isEmpty())
        assertTrue(library.albumList(AlbumListType.FREQUENT, 10, 0).isEmpty())
        assertTrue(library.albumList(AlbumListType.STARRED, 10, 0).isEmpty())
    }

    @Test
    fun randomAlbumsAreAPermutation() {
        val random = library.albumList(AlbumListType.RANDOM, 10, 0, Random(7)).map { it.id }
        assertEquals(setOf("A", "B", "C"), random.toSet())
        assertEquals(3, random.size)
    }

    @Test
    fun albumGroupsSongsInTrackOrder() {
        val detail = library.album("A")!!
        assertEquals(listOf("a1", "a2"), detail.songs.map { it.id })
        assertEquals("Àlfa", detail.album.name)
        assertEquals("Mina", detail.album.artist)
        assertEquals("m", detail.album.artistId)
        assertEquals("al-A", detail.album.coverArtId)
        assertEquals(2, detail.album.songCount)
        assertEquals(2_000L, detail.album.durationMs)
        assertEquals(1975, detail.album.year)
        assertEquals("srv", detail.album.sourceId)
        assertNull(library.album("missing"))
    }

    @Test
    fun discComesBeforeTrackAndUnknownTracksLast() {
        val lib = OfflineLibrary(
            "srv",
            listOf(
                song("x", albumId = "D", album = "Doppio", disc = 2, track = 1),
                song("y", albumId = "D", album = "Doppio", disc = 1, track = null),
                song("z", albumId = "D", album = "Doppio", disc = 1, track = 3),
            ),
        )
        assertEquals(listOf("z", "y", "x"), lib.album("D")!!.songs.map { it.id })
    }

    @Test
    fun albumArtistIsTheMostFrequentOne() {
        val lib = OfflineLibrary(
            "srv",
            listOf(
                song("1", albumId = "V", album = "Vari", artist = "Ospite", artistId = "o", track = 1),
                song("2", albumId = "V", album = "Vari", artist = "Titolare", artistId = "t", track = 2),
                song("3", albumId = "V", album = "Vari", artist = "Titolare", artistId = "t", track = 3),
            ),
        )
        val album = lib.album("V")!!.album
        assertEquals("Titolare", album.artist)
        assertEquals("t", album.artistId)
    }

    @Test
    fun artistsAreSortedAndCountAlbums() {
        val artists = library.artists
        assertEquals(listOf("Mina", "Zucchero"), artists.map { it.name })
        assertEquals(2, artists.first { it.id == "m" }.albumCount)
        assertEquals(1, artists.first { it.id == "z" }.albumCount)
    }

    @Test
    fun artistAlbumsNewestYearFirst() {
        val detail = library.artist("m")!!
        assertEquals("Mina", detail.artist.name)
        assertEquals(listOf("C", "A"), detail.albums.map { it.id })
        assertNull(library.artist("nobody"))
    }

    @Test
    fun searchIsCaseAndAccentInsensitive() {
        val result = library.search("CITTA", 10)
        assertEquals(listOf("c1"), result.songs.map { it.id })

        val alfa = library.search("alfa", 10)
        assertEquals(listOf("A"), alfa.albums.map { it.id })
        assertEquals(setOf("a1", "a2"), alfa.songs.map { it.id }.toSet())

        val mina = library.search("  mina ", 10)
        assertEquals(listOf("m"), mina.artists.map { it.id })
        assertEquals(setOf("A", "C"), mina.albums.map { it.id }.toSet())
    }

    @Test
    fun searchRanksPrefixMatchesFirstAndHonoursTheLimit() {
        val lib = OfflineLibrary(
            "srv",
            listOf(
                song("1", title = "Un amore"),
                song("2", title = "Amore mio"),
                song("3", title = "Altro", album = "Amore e basta", albumId = "Q"),
            ),
        )
        assertEquals(listOf("2", "1", "3"), lib.search("amore", 10).songs.map { it.id })
        assertEquals(listOf("2"), lib.search("amore", 1).songs.map { it.id })
        assertTrue(lib.search("", 10).isEmpty)
        assertTrue(lib.search("amore", 0).isEmpty)
        assertTrue(lib.search("zzz", 10).isEmpty)
    }

    @Test
    fun normalizeStripsAccentsCaseAndSpaces() {
        assertEquals("perche no", OfflineLibrary.normalize("  Perché   NO "))
        assertEquals("", OfflineLibrary.normalize(null))
    }

    @Test
    fun starredAreTheStarredDownloads() {
        val starred = library.starred()
        assertEquals(listOf("b2"), starred.songs.map { it.id })
        assertTrue(starred.albums.isEmpty())
        assertTrue(starred.artists.isEmpty())
    }

    @Test
    fun randomSongsNeverRepeat() {
        val random = library.randomSongs(100, Random(3))
        assertEquals(songs.size, random.size)
        assertEquals(songs.map { it.id }.toSet(), random.map { it.id }.toSet())
        assertEquals(2, library.randomSongs(2, Random(3)).size)
        assertTrue(library.randomSongs(0).isEmpty())
        assertTrue(library.randomSongs(-1).isEmpty())
    }

    @Test
    fun songLookupAndDuplicates() {
        assertEquals("loose", library.song("loose")?.id)
        assertNull(library.song("nope"))
        val dup = OfflineLibrary("srv", listOf(song("1", title = "nuovo"), song("1", title = "vecchio")))
        assertEquals(1, dup.songs.size)
        assertEquals("nuovo", dup.song("1")?.title)
    }

    @Test
    fun songsWithoutAlbumFormNoAlbum() {
        assertEquals(3, library.albums.size)
        assertTrue(OfflineLibrary("srv", emptyList()).isEmpty)
    }
}
