package com.raspify.player.core.model

/** Id of the built-in on-device library source. Server sources use generated ids. */
const val LOCAL_SOURCE_ID = "local"

/**
 * Source id of the user's own internet radio stations ("Le mie radio", stored in the settings). It is not a
 * [com.raspify.player.data.source.MusicSource]: never pass it to `SourceManager.require`.
 */
const val CUSTOM_RADIO_SOURCE_ID = "custom"

enum class SourceKind { LOCAL, SUBSONIC }

/**
 * ReplayGain loudness data of a song, as servers report it (OpenSubsonic `replayGain`). Every field is optional:
 * a server may know the track gain but not the album gain, or no peak. Gains are in dB (negative = turn down);
 * peaks are linear sample peaks (1.0 = full scale), used to avoid clipping.
 */
data class ReplayGain(
    val trackGainDb: Float? = null,
    val albumGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null,
)

data class Song(
    val id: String,
    val sourceId: String,
    val title: String,
    val artist: String? = null,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    /** Opaque id understood by [com.raspify.player.data.source.MusicSource.fetchArtwork]. */
    val coverArtId: String? = null,
    val durationMs: Long = 0L,
    val track: Int? = null,
    val disc: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val starred: Boolean = false,
    val bitRateKbps: Int? = null,
    /** File extension / container, e.g. "flac", "mp3". */
    val suffix: String? = null,
    /** Loudness data for ReplayGain; null when the source does not know it (always null for local files). */
    val replayGain: ReplayGain? = null,
)

/**
 * An internet radio station: one offered by a server ([com.raspify.player.data.source.MusicSource.getRadioStations],
 * [sourceId] = that server) or one of the user's own ([sourceId] = [CUSTOM_RADIO_SOURCE_ID]).
 *
 * @property id unique within [sourceId].
 * @property streamUrl what the user or server gave: a direct stream, or a `.pls` / `.m3u` / `.m3u8` playlist that the
 *   player resolves when the station is played (see `playback/RadioResolver`).
 * @property homePageUrl the station's web site, when known.
 */
data class RadioStation(
    val id: String,
    val sourceId: String,
    val name: String,
    val streamUrl: String,
    val homePageUrl: String? = null,
)

data class Album(
    val id: String,
    val sourceId: String,
    val name: String,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArtId: String? = null,
    val songCount: Int = 0,
    val durationMs: Long = 0L,
    val year: Int? = null,
    val genre: String? = null,
    val starred: Boolean = false,
)

data class Artist(
    val id: String,
    val sourceId: String,
    val name: String,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val starred: Boolean = false,
)

data class Playlist(
    val id: String,
    val sourceId: String,
    val name: String,
    val songCount: Int = 0,
    val durationMs: Long = 0L,
    val coverArtId: String? = null,
    val owner: String? = null,
    val comment: String? = null,
)

data class AlbumDetail(val album: Album, val songs: List<Song>)

data class ArtistDetail(val artist: Artist, val albums: List<Album>)

data class PlaylistDetail(val playlist: Playlist, val songs: List<Song>)

data class SearchResult(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val songs: List<Song> = emptyList(),
) {
    val isEmpty: Boolean get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
}

data class Starred(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val songs: List<Song> = emptyList(),
)

/** Album list orderings. Mirrors Subsonic `getAlbumList2` types; local source supports a subset. */
enum class AlbumListType {
    NEWEST,
    RECENT,
    FREQUENT,
    RANDOM,
    ALPHABETICAL_BY_NAME,
    ALPHABETICAL_BY_ARTIST,
    STARRED,
}

enum class StarTarget { SONG, ALBUM, ARTIST }

data class SourceCapabilities(
    val albumListTypes: Set<AlbumListType>,
    val starring: Boolean,
    val scrobbling: Boolean,
    val playlists: Boolean,
    /** The source offers internet radio stations ([com.raspify.player.data.source.MusicSource.getRadioStations]). */
    val radio: Boolean = false,
)
