package com.raspify.player.data.downloads

import com.raspify.player.core.model.ReplayGain
import com.raspify.player.core.model.Song
import org.json.JSONException
import org.json.JSONObject

/**
 * The song metadata stored as `DownloadRequest.data`: the download index is also the offline library,
 * so everything the offline browse needs travels with the download (title, artist, album, ids, cover, duration, track,
 * disc, year, genre, starred, ReplayGain, bitrate and suffix).
 *
 * The format is a small UTF-8 JSON object with a version field. [decode] tolerates anything: missing or wrongly typed
 * fields fall back to their defaults, and data without a song id or source id (garbage, a foreign download) is null,
 * so the caller skips the entry instead of crashing.
 */
internal object DownloadSongCodec {
    private const val VERSION = 1

    private const val F_VERSION = "v"
    private const val F_ID = "id"
    private const val F_SOURCE = "sourceId"
    private const val F_TITLE = "title"
    private const val F_ARTIST = "artist"
    private const val F_ARTIST_ID = "artistId"
    private const val F_ALBUM = "album"
    private const val F_ALBUM_ID = "albumId"
    private const val F_COVER = "coverArtId"
    private const val F_DURATION = "durationMs"
    private const val F_TRACK = "track"
    private const val F_DISC = "disc"
    private const val F_YEAR = "year"
    private const val F_GENRE = "genre"
    private const val F_STARRED = "starred"
    private const val F_BITRATE = "bitRateKbps"
    private const val F_SUFFIX = "suffix"
    private const val F_RG = "replayGain"
    private const val F_RG_TRACK_GAIN = "trackGainDb"
    private const val F_RG_ALBUM_GAIN = "albumGainDb"
    private const val F_RG_TRACK_PEAK = "trackPeak"
    private const val F_RG_ALBUM_PEAK = "albumPeak"

    /** [song] as request data. */
    fun encode(song: Song): ByteArray = toJson(song).toString().toByteArray(Charsets.UTF_8)

    /** The song stored in [data]; null when [data] is missing or is not a song written by [encode]. */
    fun decode(data: ByteArray?): Song? {
        if (data == null || data.isEmpty()) return null
        return try {
            fromJson(JSONObject(String(data, Charsets.UTF_8)))
        } catch (e: JSONException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun toJson(song: Song): JSONObject = JSONObject().apply {
        put(F_VERSION, VERSION)
        put(F_ID, song.id)
        put(F_SOURCE, song.sourceId)
        put(F_TITLE, song.title)
        putOpt(F_ARTIST, song.artist)
        putOpt(F_ARTIST_ID, song.artistId)
        putOpt(F_ALBUM, song.album)
        putOpt(F_ALBUM_ID, song.albumId)
        putOpt(F_COVER, song.coverArtId)
        put(F_DURATION, song.durationMs)
        song.track?.let { put(F_TRACK, it) }
        song.disc?.let { put(F_DISC, it) }
        song.year?.let { put(F_YEAR, it) }
        putOpt(F_GENRE, song.genre)
        put(F_STARRED, song.starred)
        song.bitRateKbps?.let { put(F_BITRATE, it) }
        putOpt(F_SUFFIX, song.suffix)
        song.replayGain?.let { rg ->
            val gain = JSONObject()
            putFinite(gain, F_RG_TRACK_GAIN, rg.trackGainDb)
            putFinite(gain, F_RG_ALBUM_GAIN, rg.albumGainDb)
            putFinite(gain, F_RG_TRACK_PEAK, rg.trackPeak)
            putFinite(gain, F_RG_ALBUM_PEAK, rg.albumPeak)
            if (gain.length() > 0) put(F_RG, gain)
        }
    }

    private fun fromJson(json: JSONObject): Song? {
        val id = json.string(F_ID)?.takeIf { it.isNotEmpty() } ?: return null
        val sourceId = json.string(F_SOURCE)?.takeIf { it.isNotEmpty() } ?: return null
        return Song(
            id = id,
            sourceId = sourceId,
            title = json.string(F_TITLE)?.takeIf { it.isNotBlank() } ?: id,
            artist = json.string(F_ARTIST),
            artistId = json.string(F_ARTIST_ID),
            album = json.string(F_ALBUM),
            albumId = json.string(F_ALBUM_ID),
            coverArtId = json.string(F_COVER)?.takeIf { it.isNotEmpty() },
            durationMs = json.long(F_DURATION)?.takeIf { it >= 0L } ?: 0L,
            track = json.int(F_TRACK),
            disc = json.int(F_DISC),
            year = json.int(F_YEAR),
            genre = json.string(F_GENRE),
            starred = json.opt(F_STARRED) as? Boolean ?: false,
            bitRateKbps = json.int(F_BITRATE)?.takeIf { it > 0 },
            suffix = json.string(F_SUFFIX),
            replayGain = (json.opt(F_RG) as? JSONObject)?.let(::replayGainOf),
        )
    }

    private fun replayGainOf(json: JSONObject): ReplayGain? {
        val gain = ReplayGain(
            trackGainDb = json.float(F_RG_TRACK_GAIN),
            albumGainDb = json.float(F_RG_ALBUM_GAIN),
            trackPeak = json.float(F_RG_TRACK_PEAK),
            albumPeak = json.float(F_RG_ALBUM_PEAK),
        )
        return gain.takeIf { it.trackGainDb != null || it.albumGainDb != null }
    }

    private fun putFinite(json: JSONObject, name: String, value: Float?) {
        if (value != null && value.isFinite()) json.put(name, value.toDouble())
    }

    private fun JSONObject.string(name: String): String? = opt(name) as? String

    private fun JSONObject.long(name: String): Long? = when (val value = opt(name)) {
        is Long, is Int, is Short, is Byte -> (value as Number).toLong()
        is Number -> value.toDouble().takeIf { it.isFinite() && it >= Long.MIN_VALUE && it <= Long.MAX_VALUE }?.toLong()
        else -> null
    }

    private fun JSONObject.int(name: String): Int? =
        long(name)?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()

    private fun JSONObject.float(name: String): Float? =
        (opt(name) as? Number)?.toFloat()?.takeIf { it.isFinite() }
}
