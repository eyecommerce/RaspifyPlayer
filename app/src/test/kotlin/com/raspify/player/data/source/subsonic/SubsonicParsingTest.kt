package com.raspify.player.data.source.subsonic

import com.raspify.player.data.source.SourceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicParsingTest {

    private val src = "srv-test"

    private fun ok(payload: String): String =
        """{"subsonic-response":{"status":"ok","version":"1.16.1"$payload}}"""

    private fun failed(code: Int, message: String): String =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}"""

    // --- Envelope and errors -------------------------------------------------------------------------------

    @Test
    fun `ok response is returned`() {
        val response = checkSubsonicResponse(ok(""), legacyAuth = false)
        assertTrue(response.isOk())
    }

    @Test
    fun `wrong credentials map to AUTH`() {
        val e = assertThrows(SourceException::class.java) {
            checkSubsonicResponse(failed(40, "Wrong username or password"), legacyAuth = false)
        }
        assertEquals(SourceException.Reason.AUTH, e.reason)
    }

    @Test
    fun `token auth unsupported suggests legacy authentication`() {
        val e = assertThrows(SourceException::class.java) {
            checkSubsonicResponse(failed(41, "Token authentication not supported"), legacyAuth = false)
        }
        assertEquals(SourceException.Reason.AUTH, e.reason)
        assertTrue(e.message!!.contains("Autenticazione legacy"))
    }

    @Test
    fun `not authorized maps to AUTH and not found to NOT_FOUND`() {
        val unauthorized = assertThrows(SourceException::class.java) {
            checkSubsonicResponse(failed(50, "User is not authorized"), legacyAuth = false)
        }
        assertEquals(SourceException.Reason.AUTH, unauthorized.reason)

        val notFound = assertThrows(SourceException::class.java) {
            checkSubsonicResponse(failed(70, "Song not found"), legacyAuth = false)
        }
        assertEquals(SourceException.Reason.NOT_FOUND, notFound.reason)
    }

    @Test
    fun `other error codes map to SERVER`() {
        val e = assertThrows(SourceException::class.java) {
            checkSubsonicResponse(failed(0, "Boom"), legacyAuth = false)
        }
        assertEquals(SourceException.Reason.SERVER, e.reason)
        assertTrue(e.message!!.contains("Boom"))
    }

    @Test
    fun `JSON that is not a Subsonic document maps to PARSE`() {
        val e = assertThrows(SourceException::class.java) {
            checkSubsonicResponse("""{"login":"required","redirect":"/portal"}""", legacyAuth = false)
        }
        assertEquals(SourceException.Reason.PARSE, e.reason)
    }

    @Test
    fun `an HTML page maps to PARSE`() {
        val e = assertThrows(SourceException::class.java) {
            checkSubsonicResponse("<html><body>Captive portal</body></html>", legacyAuth = false)
        }
        assertEquals(SourceException.Reason.PARSE, e.reason)
    }

    @Test
    fun `error documents are recognised and ok documents are not`() {
        assertNotNull(subsonicErrorDocumentOrNull(failed(70, "Cover not found")))
        assertNull(subsonicErrorDocumentOrNull(ok("")))
        assertNull(subsonicErrorDocumentOrNull("<html></html>"))
        assertNull(subsonicErrorDocumentOrNull(null))
    }

    @Test
    fun `http statuses map to AUTH, SERVER and, for an unreachable gateway, NETWORK`() {
        assertEquals(SourceException.Reason.AUTH, httpError(401).reason)
        assertEquals(SourceException.Reason.AUTH, httpError(403).reason)
        assertEquals(SourceException.Reason.SERVER, httpError(404).reason)
        assertEquals(SourceException.Reason.SERVER, httpError(500).reason)
        assertEquals(SourceException.Reason.SERVER, httpError(501).reason)
        assertEquals(SourceException.Reason.SERVER, httpError(505).reason)
        // A reverse proxy whose server is down: the server is unreachable, like a timeout.
        listOf(502, 503, 504, 521, 522, 523, 524, 530).forEach { status ->
            assertEquals("HTTP $status", SourceException.Reason.NETWORK, httpError(status).reason)
        }
        assertEquals(SourceException.Reason.SERVER, httpError(520).reason)
    }

    @Test
    fun `io failures map to NETWORK`() {
        assertEquals(SourceException.Reason.NETWORK, java.net.UnknownHostException("nas").toSourceException().reason)
        assertEquals(SourceException.Reason.NETWORK, java.io.IOException("reset").toSourceException().reason)
    }

    // --- Albums -------------------------------------------------------------------------------------------

    private val songJson = """
        {"id":"s1","parent":"al-1","isDir":false,"title":"Song One","album":"First","artist":"Band",
         "track":3,"year":2021,"genre":"Rock","coverArt":"al-1","size":1234,"suffix":"flac",
         "duration":245,"bitRate":1011,"discNumber":2,"albumId":"al-1","artistId":"ar-1",
         "starred":"2024-01-01T10:00:00Z","type":"music"}
    """.trimIndent()

    @Test
    fun `album with a single song object instead of an array`() {
        val body = ok(""","album":{"id":"al-1","name":"First","artist":"Band","artistId":"ar-1","coverArt":"al-1","songCount":1,"duration":245,"year":2021,"song":$songJson}""")

        val detail = parseAlbumDetail(checkSubsonicResponse(body, false), src)

        assertEquals("First", detail.album.name)
        assertEquals(1, detail.songs.size)
        assertEquals("s1", detail.songs.single().id)
    }

    @Test
    fun `album with a song array maps every field`() {
        val second = """{"id":"s2","title":"Song Two","duration":"61","track":"4"}"""
        val body = ok(""","album":{"id":"al-1","name":"First","artist":"Band","coverArt":"cov-al-1","year":2021,"genre":"Rock","song":[$songJson,$second]}""")

        val detail = parseAlbumDetail(checkSubsonicResponse(body, false), src)

        assertEquals(2, detail.songs.size)
        assertEquals(2, detail.album.songCount)
        assertEquals(306_000L, detail.album.durationMs) // summed from songs when the album omits it
        assertEquals(2021, detail.album.year)
        assertFalse(detail.album.starred)

        val first = detail.songs[0]
        assertEquals(src, first.sourceId)
        assertEquals("Song One", first.title)
        assertEquals("Band", first.artist)
        assertEquals("ar-1", first.artistId)
        assertEquals("First", first.album)
        assertEquals("al-1", first.albumId)
        assertEquals("al-1", first.coverArtId)
        assertEquals(245_000L, first.durationMs)
        assertEquals(3, first.track)
        assertEquals(2, first.disc)
        assertEquals(2021, first.year)
        assertEquals("Rock", first.genre)
        assertTrue(first.starred)
        assertEquals(1011, first.bitRateKbps)
        assertEquals("flac", first.suffix)

        // Missing per-song fields are inherited from the album; numeric strings are accepted.
        val second2 = detail.songs[1]
        assertEquals("al-1", second2.albumId)
        assertEquals("First", second2.album)
        assertEquals("cov-al-1", second2.coverArtId)
        assertEquals(61_000L, second2.durationMs)
        assertEquals(4, second2.track)
        assertNull(second2.disc)
        assertFalse(second2.starred)
    }

    @Test
    fun `album response without album element is a PARSE error`() {
        val e = assertThrows(SourceException::class.java) { parseAlbumDetail(checkSubsonicResponse(ok(""), false), src) }
        assertEquals(SourceException.Reason.PARSE, e.reason)
    }

    @Test
    fun `album lists tolerate single objects, empty and missing containers`() {
        val single = ok(""","albumList2":{"album":{"id":"al-9","name":"Solo","year":0}}""")
        val list = parseAlbumList(checkSubsonicResponse(single, false), src)
        assertEquals(listOf("al-9"), list.map { it.id })
        assertNull(list.single().year) // year 0 means unknown

        assertTrue(parseAlbumList(checkSubsonicResponse(ok(""","albumList2":{}"""), false), src).isEmpty())
        assertTrue(parseAlbumList(checkSubsonicResponse(ok(""","albumList2":"""""), false), src).isEmpty())
        assertTrue(parseAlbumList(checkSubsonicResponse(ok(""), false), src).isEmpty())
    }

    // --- Artists ------------------------------------------------------------------------------------------

    @Test
    fun `artists are flattened from indexes and sorted ignoring case`() {
        val body = ok(
            ""","artists":{"ignoredArticles":"The","index":[
                {"name":"Z","artist":{"id":"ar-3","name":"zeta","albumCount":1}},
                {"name":"A","artist":[{"id":"ar-1","name":"Beta","albumCount":2,"starred":"2024-01-01"},{"id":"ar-2","name":"alpha"}]}
            ]}""",
        )

        val artists = parseArtists(checkSubsonicResponse(body, false), src)

        assertEquals(listOf("alpha", "Beta", "zeta"), artists.map { it.name })
        assertEquals(2, artists[1].albumCount)
        assertTrue(artists[1].starred)
        assertFalse(artists[0].starred)
    }

    @Test
    fun `artist albums are sorted by year descending then name`() {
        val body = ok(
            ""","artist":{"id":"ar-1","name":"Band","album":[
                {"id":"a","name":"Old","year":1999,"coverArt":"c-old"},
                {"id":"b","name":"unknown year"},
                {"id":"c","name":"b-New","year":2020},
                {"id":"d","name":"A-New","year":2020}
            ]}""",
        )

        val detail = parseArtistDetail(checkSubsonicResponse(body, false), src)

        assertEquals(listOf("d", "c", "a", "b"), detail.albums.map { it.id })
        assertEquals(4, detail.artist.albumCount)
        assertEquals("Band", detail.albums.first().artist)
        assertEquals("ar-1", detail.albums.first().artistId)
        assertEquals("c-old", detail.artist.coverArtId) // falls back to an album cover
    }

    // --- Playlists, songs, starred, search ----------------------------------------------------------------

    @Test
    fun `playlist entries become songs and numeric ids become strings`() {
        val body = ok(
            ""","playlist":{"id":7,"name":"Auto","owner":"admin","songCount":2,"duration":300,
                "entry":[{"id":101,"title":"One","duration":100},{"id":"dir","isDir":true,"title":"Folder"}]}""",
        )

        val detail = parsePlaylistDetail(checkSubsonicResponse(body, false), src)

        assertEquals("7", detail.playlist.id)
        assertEquals("admin", detail.playlist.owner)
        assertEquals(300_000L, detail.playlist.durationMs)
        assertEquals(listOf("101"), detail.songs.map { it.id }) // directories are skipped
    }

    @Test
    fun `playlists list`() {
        val body = ok(""","playlists":{"playlist":[{"id":"p1","name":"Uno","songCount":3,"coverArt":"pl-p1"},{"id":"p2"}]}""")

        val playlists = parsePlaylists(checkSubsonicResponse(body, false), src)

        assertEquals(listOf("p1", "p2"), playlists.map { it.id })
        assertEquals("pl-p1", playlists[0].coverArtId)
        assertEquals(UNTITLED_PLAYLIST, playlists[1].name)
    }

    @Test
    fun `single song and random songs`() {
        val song = parseSong(checkSubsonicResponse(ok(""","song":$songJson"""), false), src)
        assertEquals("s1", song?.id)

        val random = parseRandomSongs(checkSubsonicResponse(ok(""","randomSongs":{"song":$songJson}"""), false), src)
        assertEquals(listOf("s1"), random.map { it.id })
    }

    @Test
    fun `starred and search results`() {
        val starred = parseStarred(
            checkSubsonicResponse(ok(""","starred2":{"song":[$songJson],"album":{"id":"al-1","name":"First","starred":"x"}}"""), false),
            src,
        )
        assertEquals(1, starred.songs.size)
        assertEquals(1, starred.albums.size)
        assertTrue(starred.artists.isEmpty())

        val search = parseSearchResult(
            checkSubsonicResponse(ok(""","searchResult3":{"artist":{"id":"ar-1","name":"Band"},"song":[$songJson]}"""), false),
            src,
        )
        assertEquals(listOf("ar-1"), search.artists.map { it.id })
        assertTrue(search.albums.isEmpty())
        assertEquals(listOf("s1"), search.songs.map { it.id })
    }
}
