package com.raspify.player.data.source.subsonic

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.AlbumListType
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.PlaylistDetail
import com.raspify.player.core.model.RadioStation
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.Song
import com.raspify.player.core.model.SourceCapabilities
import com.raspify.player.core.model.SourceKind
import com.raspify.player.core.model.StarTarget
import com.raspify.player.core.model.Starred
import com.raspify.player.data.prefs.ServerConfig
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceException
import okhttp3.OkHttpClient

/**
 * A Subsonic-compatible server (Navidrome, Gonic, Airsonic, ...) as a [MusicSource], over the REST API
 * with JSON responses.
 *
 * - Authentication: token auth (`t` = md5(password + salt), `s` = the stable [ServerConfig.salt]) or, with
 *   [ServerConfig.legacyAuth], the hex-encoded password (`p=enc:...`).
 * - Every call is main-safe (runs on the IO dispatcher), cancellable, and fails with a [SourceException]
 *   carrying a clear Italian message.
 * - Browse calls (albums, artists, playlists, non-random album lists) are cached in memory for a few
 *   minutes, because Android Auto and the phone UI typically ask for the same data in quick succession.
 *   Starring clears the cache so hearts are never stale, and so does [invalidateCache] (pull-to-refresh), so
 *   changes made on the server show up at once.
 *
 * @param quality the stream quality to use right now (Wi-Fi vs mobile), read each time a URL is built.
 */
class SubsonicSource(
    private val config: ServerConfig,
    http: OkHttpClient,
    private val quality: () -> StreamQuality,
) : MusicSource {
    override val id: String = config.id
    override val kind: SourceKind = SourceKind.SUBSONIC
    override val name: String = config.name

    override val capabilities: SourceCapabilities = SourceCapabilities(
        albumListTypes = AlbumListType.entries.toSet(),
        starring = true,
        scrobbling = true,
        playlists = true,
        radio = true,
    )

    private val client = SubsonicClient(config, http)
    private val cache = TtlCache()

    override suspend fun ping() {
        client.request("ping")
    }

    override suspend fun getAlbumList(type: AlbumListType, size: Int, offset: Int): List<Album> {
        val count = size.coerceIn(1, MAX_LIST_SIZE)
        val start = offset.coerceAtLeast(0)
        val load = suspend {
            val params = listOf(
                "type" to type.subsonicName(),
                "size" to count.toString(),
                "offset" to start.toString(),
            )
            parseAlbumList(client.request("getAlbumList2", params), id)
        }
        // Random lists must differ on every call, so they are never cached.
        if (type == AlbumListType.RANDOM) return load()
        return cache.getOrLoad("$KEY_ALBUM_LIST${type.name}:$count:$start", load)
    }

    override suspend fun getAlbum(albumId: String): AlbumDetail = cache.getOrLoad("album:$albumId") {
        parseAlbumDetail(client.request("getAlbum", listOf("id" to albumId)), id)
    }

    override suspend fun getArtists(): List<Artist> = cache.getOrLoad("artists") {
        parseArtists(client.request("getArtists"), id)
    }

    override suspend fun getArtist(artistId: String): ArtistDetail = cache.getOrLoad("artist:$artistId") {
        parseArtistDetail(client.request("getArtist", listOf("id" to artistId)), id)
    }

    override suspend fun getPlaylists(): List<Playlist> = cache.getOrLoad("playlists") {
        parsePlaylists(client.request("getPlaylists"), id)
    }

    override suspend fun getPlaylist(playlistId: String): PlaylistDetail = cache.getOrLoad("playlist:$playlistId") {
        parsePlaylistDetail(client.request("getPlaylist", listOf("id" to playlistId)), id)
    }

    override suspend fun getSong(songId: String): Song? = try {
        parseSong(client.request("getSong", listOf("id" to songId)), id)
    } catch (e: SourceException) {
        if (e.reason == SourceException.Reason.NOT_FOUND) null else throw e
    }

    override suspend fun getRandomSongs(size: Int): List<Song> {
        val params = listOf("size" to size.coerceIn(1, MAX_LIST_SIZE).toString())
        return parseRandomSongs(client.request("getRandomSongs", params), id)
    }

    override suspend fun getStarred(): Starred = parseStarred(client.request("getStarred2"), id)

    override suspend fun search(query: String, limit: Int): SearchResult {
        val text = query.trim()
        if (text.isEmpty()) return SearchResult()
        val count = limit.coerceIn(1, MAX_LIST_SIZE).toString()
        val params = listOf(
            "query" to text,
            "artistCount" to count,
            "albumCount" to count,
            "songCount" to count,
        )
        return parseSearchResult(client.request("search3", params), id)
    }

    override fun streamUrl(songId: String): String = client.urls.stream(songId, quality())

    /** The stream URL at [quality] whatever the network (downloads use the "Qualità download" setting). */
    override fun streamUrl(songId: String, quality: StreamQuality): String = client.urls.stream(songId, quality)

    /**
     * The server's internet radio stations (`getInternetRadioStations`), cached like the other browse lists and
     * dropped by [invalidateCache]. Servers without stations return an empty list; servers that do not implement the
     * call fail with a [SourceException] (callers treat that as "no stations").
     */
    override suspend fun getRadioStations(): List<RadioStation> = cache.getOrLoad(KEY_RADIO_STATIONS) {
        parseInternetRadioStations(client.request("getInternetRadioStations"), id)
    }

    override suspend fun fetchArtwork(coverArtId: String, sizePx: Int): ByteArray? =
        client.coverArt(coverArtId, sizePx)

    override suspend fun setStarred(target: StarTarget, id: String, starred: Boolean) {
        val param = when (target) {
            StarTarget.SONG -> "id"
            StarTarget.ALBUM -> "albumId"
            StarTarget.ARTIST -> "artistId"
        }
        try {
            client.request(if (starred) "star" else "unstar", listOf(param to id))
        } finally {
            // Cached albums/artists/lists carry starred flags; drop them even if the outcome is uncertain.
            cache.clear()
        }
    }

    override suspend fun scrobble(songId: String, submission: Boolean, timeMillis: Long) {
        val params = listOf(
            "id" to songId,
            "time" to timeMillis.toString(),
            "submission" to submission.toString(),
        )
        client.request("scrobble", params)
        if (submission) {
            // A finished play changes the "recent" and "most played" lists shown on Home.
            cache.invalidate {
                it.startsWith(KEY_ALBUM_LIST + AlbumListType.RECENT.name) ||
                    it.startsWith(KEY_ALBUM_LIST + AlbumListType.FREQUENT.name)
            }
        }
    }

    /** Drops every cached browse response; a load still in flight is not stored (see [TtlCache.clear]). */
    override fun invalidateCache() = cache.clear()

    private companion object {
        /** Upper bound the Subsonic API accepts for list sizes. */
        const val MAX_LIST_SIZE = 500

        const val KEY_ALBUM_LIST = "albumList:"
        const val KEY_RADIO_STATIONS = "radioStations"

        fun AlbumListType.subsonicName(): String = when (this) {
            AlbumListType.NEWEST -> "newest"
            AlbumListType.RECENT -> "recent"
            AlbumListType.FREQUENT -> "frequent"
            AlbumListType.RANDOM -> "random"
            AlbumListType.ALPHABETICAL_BY_NAME -> "alphabeticalByName"
            AlbumListType.ALPHABETICAL_BY_ARTIST -> "alphabeticalByArtist"
            AlbumListType.STARRED -> "starred"
        }
    }
}
