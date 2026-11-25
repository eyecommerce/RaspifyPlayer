package com.raspify.player.data.source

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
import com.raspify.player.data.prefs.StreamQuality
import java.io.IOException

/**
 * A music library backend. Implementations: [com.raspify.player.data.source.local.LocalSource] (MediaStore)
 * and [com.raspify.player.data.source.subsonic.SubsonicSource] (Subsonic/Navidrome REST API).
 *
 * All suspend functions are main-safe (they switch to an IO dispatcher internally) and throw
 * [SourceException] on failure. They never return partial garbage on a malformed response.
 */
interface MusicSource {
    val id: String
    val kind: SourceKind
    /** Human readable name, e.g. "Navidrome casa" or "Questo dispositivo". */
    val name: String
    val capabilities: SourceCapabilities

    /** Verifies connectivity/credentials (or permission for local). Throws [SourceException] on failure. */
    suspend fun ping()

    suspend fun getAlbumList(type: AlbumListType, size: Int = 50, offset: Int = 0): List<Album>

    suspend fun getAlbum(albumId: String): AlbumDetail

    /** All artists, sorted by name (case-insensitive). */
    suspend fun getArtists(): List<Artist>

    /** Artist with their albums (newest first when years are known). */
    suspend fun getArtist(artistId: String): ArtistDetail

    suspend fun getPlaylists(): List<Playlist>

    suspend fun getPlaylist(playlistId: String): PlaylistDetail

    /** Returns null when the song does not exist. */
    suspend fun getSong(songId: String): Song?

    suspend fun getRandomSongs(size: Int = 50): List<Song>

    suspend fun getStarred(): Starred

    suspend fun search(query: String, limit: Int = 20): SearchResult

    /**
     * A URI ExoPlayer can play directly: an http(s) stream URL with credentials for servers,
     * a `content://media/...` URI for local files. Must not do I/O. Honours the current stream quality.
     */
    fun streamUrl(songId: String): String

    /**
     * Like [streamUrl], but at an explicit [quality] instead of the one in force (downloads use the "Qualità download"
     * setting). Must not do I/O. The default ignores [quality], which is right for sources without transcoding (the
     * on-device library returns its `content://` URI); servers override it.
     */
    fun streamUrl(songId: String, quality: StreamQuality): String = streamUrl(songId)

    /**
     * The internet radio stations this source offers ([SourceCapabilities.radio]), in the server's order. Empty by
     * default. Throws [SourceException] like any other call when the source cannot be reached.
     */
    suspend fun getRadioStations(): List<RadioStation> = emptyList()

    /** Raw image bytes (JPEG/PNG/WebP) for a cover art id at roughly [sizePx] square, or null if none. */
    suspend fun fetchArtwork(coverArtId: String, sizePx: Int): ByteArray?

    /** No-op when [SourceCapabilities.starring] is false. */
    suspend fun setStarred(target: StarTarget, id: String, starred: Boolean)

    /** No-op when [SourceCapabilities.scrobbling] is false. */
    suspend fun scrobble(songId: String, submission: Boolean, timeMillis: Long)

    /**
     * Drops cached browse data, so the next calls reach the backend. Called only when the user explicitly asks for
     * fresh data (pull-to-refresh, "Aggiorna", "Riprova"), never on ordinary navigation, which would defeat the cache.
     * Does no I/O and is safe on the main thread. The default does nothing, for sources without a cache.
     */
    fun invalidateCache() {}
}

class SourceException(
    message: String,
    val reason: Reason = Reason.UNKNOWN,
    cause: Throwable? = null,
) : IOException(message, cause) {
    enum class Reason { NETWORK, AUTH, NOT_FOUND, PERMISSION, SERVER, PARSE, UNKNOWN }
}
