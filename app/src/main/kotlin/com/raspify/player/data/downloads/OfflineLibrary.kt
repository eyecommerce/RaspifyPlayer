package com.raspify.player.data.downloads

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.Song
import com.raspify.player.core.model.Starred
import java.text.Normalizer
import java.util.Locale
import kotlin.random.Random

/**
 * The offline library of one server source: every browse answer [OfflineAwareSource] gives while the server cannot
 * be reached, derived from the source's completed downloads. Pure Kotlin (no Android, no I/O), immutable once
 * built; the derived lists are computed lazily and cached, so build it off the main thread when the downloads are
 * many and keep the instance while the downloads do not change.
 *
 * Songs without an album id are kept (search, random, starred) but form no album; songs without an artist id form
 * no artist.
 *
 * @param sourceId the server source the downloads belong to; every derived [Album] and [Artist] carries it, so their
 *   ids route back to that source.
 * @param songs the completed songs, most recently downloaded first (`DownloadsRepository.completedSongs`). A song id
 *   repeated in the list keeps its first (newest) occurrence.
 */
class OfflineLibrary(val sourceId: String, songs: List<Song>) {

    /** The downloaded songs, most recently downloaded first, each id once. */
    val songs: List<Song> = songs.distinctBy { it.id }

    /** True when the source has no completed download at all. */
    val isEmpty: Boolean get() = songs.isEmpty()

    private val songsById: Map<String, Song> by lazy { this.songs.associateBy { it.id } }

    /** Album id -> its downloaded songs in disc/track order; iteration order = most recently downloaded first. */
    private val songsByAlbum: Map<String, List<Song>> by lazy {
        this.songs
            .filter { !it.albumId.isNullOrBlank() }
            .groupBy { it.albumId!! }
            .mapValues { (_, albumSongs) -> albumSongs.sortedWith(TRACK_ORDER) }
    }

    /** The albums of the downloaded songs, most recently downloaded first (NEWEST). */
    val albums: List<Album> by lazy { songsByAlbum.map { (albumId, albumSongs) -> albumOf(albumId, albumSongs) } }

    private val albumsById: Map<String, Album> by lazy { albums.associateBy { it.id } }

    /** The artists of the downloaded songs, sorted by name (case and accent insensitive). */
    val artists: List<Artist> by lazy {
        this.songs
            .filter { !it.artistId.isNullOrBlank() }
            .groupBy { it.artistId!! }
            .map { (artistId, artistSongs) -> artistOf(artistId, artistSongs) }
            .sortedWith(compareBy<Artist> { normalize(it.name) }.thenBy { it.name })
    }

    private val artistsById: Map<String, Artist> by lazy { artists.associateBy { it.id } }

    /**
     * An album list like `MusicSource.getAlbumList`: NEWEST (most recently downloaded), RANDOM, ALPHABETICAL_BY_NAME
     * and ALPHABETICAL_BY_ARTIST, then [offset] / [size]. Every other type is an empty list (not an error), so Home
     * and Android Auto show the sections the downloads can fill.
     */
    fun albumList(type: AlbumListType, size: Int, offset: Int, random: Random = Random.Default): List<Album> {
        val ordered = when (type) {
            AlbumListType.NEWEST -> albums
            AlbumListType.RANDOM -> albums.shuffled(random)
            AlbumListType.ALPHABETICAL_BY_NAME -> albums.sortedWith(BY_NAME)
            AlbumListType.ALPHABETICAL_BY_ARTIST -> albums.sortedWith(BY_ARTIST)
            AlbumListType.RECENT, AlbumListType.FREQUENT, AlbumListType.STARRED -> emptyList()
        }
        return ordered.page(size, offset)
    }

    /** The downloaded songs of an album (disc/track order), or null when none of its songs is downloaded. */
    fun album(albumId: String): AlbumDetail? {
        val album = albumsById[albumId] ?: return null
        return AlbumDetail(album, songsByAlbum[albumId].orEmpty())
    }

    /**
     * An artist with the albums of their downloaded songs (newest year first; unknown years last, in download
     * order), or null when none of their songs is downloaded.
     */
    fun artist(artistId: String): ArtistDetail? {
        val artist = artistsById[artistId] ?: return null
        val artistAlbums = albums
            .filter { album -> songsByAlbum[album.id].orEmpty().any { it.artistId == artistId } }
            .sortedWith(compareBy<Album, Int?>(nullsLast(reverseOrder<Int>())) { it.year })
        return ArtistDetail(artist, artistAlbums)
    }

    /** A downloaded song, or null when it is not downloaded. */
    fun song(songId: String): Song? = songsById[songId]

    /** Up to [size] downloaded songs in random order, each at most once. */
    fun randomSongs(size: Int, random: Random = Random.Default): List<Song> {
        if (size <= 0) return emptyList()
        return songs.shuffled(random).take(size)
    }

    /** The downloaded songs marked as starred (most recently downloaded first); starred albums and artists are unknown. */
    fun starred(): Starred = Starred(songs = songs.filter { it.starred })

    /**
     * Substring search, case and accent insensitive ("citta" finds "Città"): artists by name, albums by name or
     * artist, songs by title, artist or album. Names that start with the query come first. At most [limit] of each.
     */
    fun search(query: String, limit: Int): SearchResult {
        val needle = normalize(query)
        if (needle.isEmpty() || limit <= 0) return SearchResult()
        val foundArtists = artists
            .mapNotNull { artist -> rank(needle, artist.name)?.let { artist to it } }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
        val foundAlbums = albums
            .mapNotNull { album -> rank(needle, album.name, album.artist)?.let { album to it } }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
        val foundSongs = songs
            .mapNotNull { song -> rank(needle, song.title, song.artist, song.album)?.let { song to it } }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
        return SearchResult(artists = foundArtists, albums = foundAlbums, songs = foundSongs)
    }

    private fun albumOf(albumId: String, albumSongs: List<Song>): Album {
        val main = mainArtistSong(albumSongs)
        return Album(
            id = albumId,
            sourceId = sourceId,
            name = albumSongs.firstNotNullOfOrNull { it.album?.takeIf { s -> s.isNotBlank() } } ?: "",
            artist = main?.artist,
            artistId = main?.artistId,
            coverArtId = albumSongs.firstNotNullOfOrNull { it.coverArtId?.takeIf { s -> s.isNotBlank() } },
            songCount = albumSongs.size,
            durationMs = albumSongs.sumOf { it.durationMs.coerceAtLeast(0L) },
            year = albumSongs.firstNotNullOfOrNull { it.year },
            genre = albumSongs.firstNotNullOfOrNull { it.genre?.takeIf { s -> s.isNotBlank() } },
        )
    }

    private fun artistOf(artistId: String, artistSongs: List<Song>): Artist {
        val name = artistSongs
            .mapNotNull { it.artist?.takeIf { s -> s.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key ?: ""
        return Artist(
            id = artistId,
            sourceId = sourceId,
            name = name,
            albumCount = artistSongs.mapNotNull { it.albumId?.takeIf { s -> s.isNotBlank() } }.distinct().size,
            coverArtId = artistSongs.firstNotNullOfOrNull { it.coverArtId?.takeIf { s -> s.isNotBlank() } },
        )
    }

    companion object {
        /** Disc, then track (unknown last), then title. */
        internal val TRACK_ORDER: Comparator<Song> = compareBy<Song> { it.disc ?: 1 }
            .thenBy { it.track ?: Int.MAX_VALUE }
            .thenBy { normalize(it.title) }

        private val BY_NAME: Comparator<Album> = compareBy<Album> { normalize(it.name) }
            .thenBy { normalize(it.artist.orEmpty()) }

        private val BY_ARTIST: Comparator<Album> = compareBy<Album> { normalize(it.artist.orEmpty()) }
            .thenBy { normalize(it.name) }

        private val COMBINING_MARKS = Regex("\\p{Mn}+")
        private val SPACES = Regex("\\s+")

        /**
         * [text] for matching and sorting: accents removed ("Città" -> "citta"), lower case, spaces collapsed and
         * trimmed.
         */
        fun normalize(text: String?): String {
            if (text.isNullOrEmpty()) return ""
            val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
            return COMBINING_MARKS.replace(decomposed, "")
                .lowercase(Locale.ROOT)
                .replace(SPACES, " ")
                .trim()
        }

        /**
         * 0 when the first of [fields] starts with [needle], 1 when it contains it, 2 when another field does, null
         * when none does. [needle] is already normalized.
         */
        private fun rank(needle: String, vararg fields: String?): Int? {
            val first = normalize(fields.firstOrNull())
            if (first.startsWith(needle)) return 0
            if (first.contains(needle)) return 1
            for (i in 1 until fields.size) {
                if (normalize(fields[i]).contains(needle)) return 2
            }
            return null
        }

        /** The song whose artist is the album's: the most frequent artist, ties broken by track order. */
        private fun mainArtistSong(albumSongs: List<Song>): Song? {
            val withArtist = albumSongs.filter { !it.artist.isNullOrBlank() }
            if (withArtist.isEmpty()) return null
            val counts = withArtist.groupingBy { it.artist }.eachCount()
            val best = counts.values.max()
            val artist = withArtist.first { counts[it.artist] == best }.artist
            return withArtist.firstOrNull { it.artist == artist && !it.artistId.isNullOrBlank() }
                ?: withArtist.first { it.artist == artist }
        }

        private fun <T> List<T>.page(size: Int, offset: Int): List<T> {
            if (size <= 0) return emptyList()
            val from = offset.coerceAtLeast(0)
            if (from >= this.size) return emptyList()
            return subList(from, minOf(this.size.toLong(), from.toLong() + size).toInt()).toList()
        }
    }
}
