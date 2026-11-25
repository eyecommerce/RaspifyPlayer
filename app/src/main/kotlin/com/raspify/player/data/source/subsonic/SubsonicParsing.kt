package com.raspify.player.data.source.subsonic

import com.raspify.player.core.model.Album
import com.raspify.player.core.model.AlbumDetail
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.ArtistDetail
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.PlaylistDetail
import com.raspify.player.core.model.RadioStation
import com.raspify.player.core.model.ReplayGain
import com.raspify.player.core.model.SearchResult
import com.raspify.player.core.model.Song
import com.raspify.player.core.model.Starred
import com.raspify.player.data.source.SourceException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * Pure JSON -> model functions for Subsonic responses (`f=json`).
 *
 * They are deliberately tolerant, because servers differ: old ones serialize one-element arrays as a single
 * object, optional fields are often missing, numbers sometimes arrive as strings, and empty containers may be
 * omitted entirely. Only APIs that exist in both Android's built-in org.json and the reference library are
 * used (opt/optJSONObject/length), so behaviour is identical on device and in JVM unit tests.
 */

internal const val UNKNOWN_TITLE = "Titolo sconosciuto"
internal const val UNKNOWN_ALBUM = "Album sconosciuto"
internal const val UNKNOWN_ARTIST = "Artista sconosciuto"
internal const val UNTITLED_PLAYLIST = "Playlist senza nome"
internal const val UNTITLED_STATION = "Radio senza nome"

/** Plausible ReplayGain range in dB: anything outside is a broken tag, not a loudness correction. */
private const val MAX_REPLAY_GAIN_DB = 60.0

/** Largest plausible linear peak (float sources can exceed 1.0 a little; much more is garbage). */
private const val MAX_REPLAY_GAIN_PEAK = 10.0

// ---------------------------------------------------------------------------------------------------------
// Envelope
// ---------------------------------------------------------------------------------------------------------

/**
 * Parses [body] and returns its `subsonic-response` object, whatever its status.
 * Throws [SourceException] PARSE when the body is not JSON or not a Subsonic document (e.g. an HTML page
 * from a captive portal or a wrong URL).
 */
internal fun parseSubsonicResponse(body: String): JSONObject {
    val root = try {
        JSONObject(body)
    } catch (e: JSONException) {
        throw notSubsonicError(e)
    }
    return root.optJSONObject("subsonic-response") ?: throw notSubsonicError()
}

/** True when a `subsonic-response` object reports `status="ok"`. */
internal fun JSONObject.isOk(): Boolean = str("status").equals("ok", ignoreCase = true)

/** The `error.code` of a failed `subsonic-response`, or null. */
internal fun JSONObject.errorCode(): Int? = optJSONObject("error")?.int("code")

/** Maps a failed `subsonic-response` object to a [SourceException]. */
internal fun subsonicError(response: JSONObject, legacyAuth: Boolean): SourceException {
    val error = response.optJSONObject("error")
    return subsonicError(
        code = error?.int("code") ?: SubsonicErrorCode.GENERIC,
        serverMessage = error?.str("message"),
        legacyAuth = legacyAuth,
    )
}

/** Parses [body] and returns the `subsonic-response` object, throwing the mapped error unless it is ok. */
internal fun checkSubsonicResponse(body: String, legacyAuth: Boolean): JSONObject {
    val response = parseSubsonicResponse(body)
    if (!response.isOk()) throw subsonicError(response, legacyAuth)
    return response
}

/** Returns the failed `subsonic-response` in [body], or null when [body] is not a Subsonic error document. */
internal fun subsonicErrorDocumentOrNull(body: String?): JSONObject? {
    if (body.isNullOrBlank()) return null
    val response = try {
        parseSubsonicResponse(body)
    } catch (e: SourceException) {
        return null
    }
    return response.takeUnless { it.isOk() }
}

// ---------------------------------------------------------------------------------------------------------
// Responses -> models
// ---------------------------------------------------------------------------------------------------------

/** `getAlbumList2` (falls back to the legacy `albumList` container). */
internal fun parseAlbumList(response: JSONObject, sourceId: String): List<Album> {
    val list = response.optJSONObject("albumList2") ?: response.section("albumList")
    return list.objects("album").mapNotNull { it.toAlbum(sourceId) }
}

/** `getAlbum`: songs inherit album id/name/cover when the server omits them per song. */
internal fun parseAlbumDetail(response: JSONObject, sourceId: String): AlbumDetail {
    val obj = response.optJSONObject("album") ?: throw malformedError()
    val album = obj.toAlbum(sourceId) ?: throw malformedError()
    val songs = obj.objects("song").mapNotNull { it.toSong(sourceId) }.map { song ->
        song.copy(
            albumId = song.albumId ?: album.id,
            album = song.album ?: album.name,
            coverArtId = song.coverArtId ?: album.coverArtId,
        )
    }
    return AlbumDetail(
        album = album.copy(
            songCount = if (songs.isNotEmpty()) songs.size else album.songCount,
            durationMs = album.durationMs.takeIf { it > 0 } ?: songs.sumOf { it.durationMs },
        ),
        songs = songs,
    )
}

/** `getArtists`: flattens the alphabetical indexes and sorts by name, ignoring case. */
internal fun parseArtists(response: JSONObject, sourceId: String): List<Artist> {
    val root = response.section("artists")
    val entries = root.objects("index").flatMap { it.objects("artist") } + root.objects("artist")
    return entries
        .mapNotNull { it.toArtist(sourceId) }
        .distinctBy { it.id }
        .sortedWith(compareBy<Artist, String>(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** `getArtist`: albums sorted newest first (unknown years last), then by name. */
internal fun parseArtistDetail(response: JSONObject, sourceId: String): ArtistDetail {
    val obj = response.optJSONObject("artist") ?: throw malformedError()
    val artist = obj.toArtist(sourceId) ?: throw malformedError()
    val albums = obj.objects("album")
        .mapNotNull { it.toAlbum(sourceId) }
        .map { it.copy(artist = it.artist ?: artist.name, artistId = it.artistId ?: artist.id) }
        .sortedWith(ARTIST_ALBUM_ORDER)
    return ArtistDetail(
        artist = artist.copy(
            albumCount = if (albums.isNotEmpty()) albums.size else artist.albumCount,
            coverArtId = artist.coverArtId ?: albums.firstNotNullOfOrNull { it.coverArtId },
        ),
        albums = albums,
    )
}

/** `getPlaylists`. */
internal fun parsePlaylists(response: JSONObject, sourceId: String): List<Playlist> =
    response.section("playlists").objects("playlist").mapNotNull { it.toPlaylist(sourceId) }

/** `getPlaylist`: the songs are the `entry` elements. */
internal fun parsePlaylistDetail(response: JSONObject, sourceId: String): PlaylistDetail {
    val obj = response.optJSONObject("playlist") ?: throw malformedError()
    val playlist = obj.toPlaylist(sourceId) ?: throw malformedError()
    val songs = obj.objects("entry").mapNotNull { it.toSong(sourceId) }
    return PlaylistDetail(
        playlist = playlist.copy(
            songCount = if (songs.isNotEmpty()) songs.size else playlist.songCount,
            durationMs = playlist.durationMs.takeIf { it > 0 } ?: songs.sumOf { it.durationMs },
        ),
        songs = songs,
    )
}

/** `getSong`: null when the entry is not a playable song (a directory or a video). */
internal fun parseSong(response: JSONObject, sourceId: String): Song? {
    val obj = response.optJSONObject("song") ?: throw malformedError()
    return obj.toSong(sourceId)
}

/** `getRandomSongs`. */
internal fun parseRandomSongs(response: JSONObject, sourceId: String): List<Song> =
    response.section("randomSongs").objects("song").mapNotNull { it.toSong(sourceId) }

/** `getStarred2` (falls back to the legacy `starred` container). */
internal fun parseStarred(response: JSONObject, sourceId: String): Starred {
    val root = response.optJSONObject("starred2") ?: response.section("starred")
    return Starred(
        artists = root.objects("artist").mapNotNull { it.toArtist(sourceId) },
        albums = root.objects("album").mapNotNull { it.toAlbum(sourceId) },
        songs = root.objects("song").mapNotNull { it.toSong(sourceId) },
    )
}

/** `search3`. */
internal fun parseSearchResult(response: JSONObject, sourceId: String): SearchResult {
    val root = response.section("searchResult3")
    return SearchResult(
        artists = root.objects("artist").mapNotNull { it.toArtist(sourceId) },
        albums = root.objects("album").mapNotNull { it.toAlbum(sourceId) },
        songs = root.objects("song").mapNotNull { it.toSong(sourceId) },
    )
}

/**
 * `getInternetRadioStations` (Subsonic 1.9.0+): `internetRadioStations.internetRadioStation[]` with `id`, `name`,
 * `streamUrl` and the optional `homePageUrl`. Stations without an id or an http(s) stream URL are skipped; a missing
 * or empty list (the demo server has none) is an empty result.
 */
internal fun parseInternetRadioStations(response: JSONObject, sourceId: String): List<RadioStation> =
    response.section("internetRadioStations")
        .objects("internetRadioStation")
        .mapNotNull { it.toRadioStation(sourceId) }
        .distinctBy { it.id }

// ---------------------------------------------------------------------------------------------------------
// Elements -> models
// ---------------------------------------------------------------------------------------------------------

/** A Subsonic `Child` as a [Song]; null without an id, or for directories and videos. */
internal fun JSONObject.toSong(sourceId: String): Song? {
    val id = str("id") ?: return null
    if (bool("isDir") == true || bool("isVideo") == true) return null
    return Song(
        id = id,
        sourceId = sourceId,
        title = str("title") ?: str("name") ?: UNKNOWN_TITLE,
        artist = str("artist") ?: str("displayArtist"),
        artistId = str("artistId"),
        album = str("album"),
        albumId = str("albumId"),
        coverArtId = str("coverArt"),
        durationMs = secondsAsMillis("duration"),
        track = positiveInt("track"),
        disc = positiveInt("discNumber"),
        year = positiveInt("year"),
        genre = genre(),
        starred = isStarred(),
        bitRateKbps = positiveInt("bitRate"),
        suffix = str("suffix"),
        replayGain = replayGain(),
    )
}

/**
 * The OpenSubsonic `replayGain` object of a song (`trackGain`, `albumGain`, `trackPeak`, `albumPeak`). Null when it
 * is absent, not an object, or carries no usable gain. Each value is dropped on its own when it is not a finite number
 * in a plausible range (gains within ±60 dB, peaks above 0 and at most 10), so one broken tag never hides the others.
 */
internal fun JSONObject.replayGain(): ReplayGain? {
    val obj = optJSONObject("replayGain") ?: return null
    val gain = ReplayGain(
        trackGainDb = obj.gainDb("trackGain"),
        albumGainDb = obj.gainDb("albumGain"),
        trackPeak = obj.peak("trackPeak"),
        albumPeak = obj.peak("albumPeak"),
    )
    return gain.takeIf { it.trackGainDb != null || it.albumGainDb != null }
}

/** A Subsonic `InternetRadioStation`; null without an id or an http(s) stream URL. */
internal fun JSONObject.toRadioStation(sourceId: String): RadioStation? {
    val id = str("id") ?: return null
    val streamUrl = str("streamUrl")?.takeIf { it.isHttpUrl() } ?: return null
    return RadioStation(
        id = id,
        sourceId = sourceId,
        name = str("name") ?: UNTITLED_STATION,
        streamUrl = streamUrl,
        // The Subsonic schema says homePageUrl; some servers write homepageUrl.
        homePageUrl = (str("homePageUrl") ?: str("homepageUrl"))?.takeIf { it.isHttpUrl() },
    )
}

/** A Subsonic `AlbumID3` (or legacy album `Child`) as an [Album]; null without an id. */
internal fun JSONObject.toAlbum(sourceId: String): Album? {
    val id = str("id") ?: return null
    return Album(
        id = id,
        sourceId = sourceId,
        name = str("name") ?: str("title") ?: str("album") ?: UNKNOWN_ALBUM,
        artist = str("artist") ?: str("displayArtist"),
        artistId = str("artistId"),
        coverArtId = str("coverArt"),
        songCount = positiveInt("songCount") ?: 0,
        durationMs = secondsAsMillis("duration"),
        year = positiveInt("year"),
        genre = genre(),
        starred = isStarred(),
    )
}

/** A Subsonic `ArtistID3` as an [Artist]; null without an id. */
internal fun JSONObject.toArtist(sourceId: String): Artist? {
    val id = str("id") ?: return null
    return Artist(
        id = id,
        sourceId = sourceId,
        name = str("name") ?: UNKNOWN_ARTIST,
        albumCount = positiveInt("albumCount") ?: 0,
        coverArtId = str("coverArt"),
        starred = isStarred(),
    )
}

/** A Subsonic `Playlist` as a [Playlist]; null without an id. */
internal fun JSONObject.toPlaylist(sourceId: String): Playlist? {
    val id = str("id") ?: return null
    return Playlist(
        id = id,
        sourceId = sourceId,
        name = str("name") ?: UNTITLED_PLAYLIST,
        songCount = positiveInt("songCount") ?: 0,
        durationMs = secondsAsMillis("duration"),
        coverArtId = str("coverArt"),
        owner = str("owner"),
        comment = str("comment"),
    )
}

// ---------------------------------------------------------------------------------------------------------
// Tolerant JSON helpers
// ---------------------------------------------------------------------------------------------------------

/** Artist albums: newest first, unknown years last, then by name ignoring case. */
private val ARTIST_ALBUM_ORDER: Comparator<Album> =
    compareByDescending<Album> { it.year ?: Int.MIN_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

/**
 * The elements named [name] as a list of objects. Tolerates a missing key, a single object instead of an
 * array (old servers do that for one-element lists) and non-object junk inside arrays.
 */
internal fun JSONObject.objects(name: String): List<JSONObject> = when (val value = opt(name)) {
    is JSONArray -> (0 until value.length()).mapNotNull { value.opt(it) as? JSONObject }
    is JSONObject -> listOf(value)
    else -> emptyList()
}

/** A container object, or an empty one when the server omitted it (or sent `""` for an empty element). */
private fun JSONObject.section(name: String): JSONObject = optJSONObject(name) ?: JSONObject()

/** A non-blank string (numbers are converted, so numeric ids from old servers work); null otherwise. */
internal fun JSONObject.str(name: String): String? {
    val value = opt(name)
    if (value == null || value === JSONObject.NULL) return null
    return value.toString().trim().takeIf { it.isNotEmpty() }
}

/** An integer from a JSON number or a numeric string; null otherwise. */
internal fun JSONObject.int(name: String): Int? = long(name)?.toInt()

private fun JSONObject.long(name: String): Long? = when (val value = opt(name)) {
    is Number -> value.toLong()
    is String -> value.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
    else -> null
}

private fun JSONObject.positiveInt(name: String): Int? = int(name)?.takeIf { it > 0 }

/** A finite number from a JSON number or a numeric string; null otherwise. */
private fun JSONObject.double(name: String): Double? = when (val value = opt(name)) {
    is Number -> value.toDouble()
    is String -> value.trim().toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() }

private fun JSONObject.gainDb(name: String): Float? =
    double(name)?.takeIf { it in -MAX_REPLAY_GAIN_DB..MAX_REPLAY_GAIN_DB }?.toFloat()

private fun JSONObject.peak(name: String): Float? =
    double(name)?.takeIf { it > 0.0 && it <= MAX_REPLAY_GAIN_PEAK }?.toFloat()

private fun String.isHttpUrl(): Boolean =
    startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)

private fun JSONObject.bool(name: String): Boolean? = when (val value = opt(name)) {
    is Boolean -> value
    is String -> when (value.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }
    else -> null
}

/** Subsonic durations are whole seconds. */
private fun JSONObject.secondsAsMillis(name: String): Long = (long(name) ?: 0L).coerceAtLeast(0L) * 1000L

/** The `starred` element holds the date it was starred; its presence means starred. */
private fun JSONObject.isStarred(): Boolean = when (val value = opt("starred")) {
    null -> false
    is Boolean -> value
    else -> value !== JSONObject.NULL && value.toString().isNotBlank()
}

/** `genre`, falling back to the first OpenSubsonic `genres[].name`. */
private fun JSONObject.genre(): String? =
    str("genre") ?: objects("genres").firstNotNullOfOrNull { it.str("name") }
