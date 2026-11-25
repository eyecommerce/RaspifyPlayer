@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.core.PlayContext
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.RadioStation
import com.raspify.player.core.model.ReplayGain
import com.raspify.player.core.model.Song

/** Builds every [MediaItem] the app hands to Media3 (player queue, notification, Android Auto). */
object MediaItemFactory {
    const val EXTRA_STARRED = "raspify.starred"
    const val EXTRA_SOURCE_ID = "raspify.source_id"
    const val EXTRA_ALBUM_ID = "raspify.album_id"
    const val EXTRA_ARTIST_ID = "raspify.artist_id"

    /** ReplayGain of a song (floats, each present only when known); read them with [replayGainOf]. */
    const val EXTRA_RG_TRACK_GAIN = "raspify.rg.track_gain"
    const val EXTRA_RG_ALBUM_GAIN = "raspify.rg.album_gain"
    const val EXTRA_RG_TRACK_PEAK = "raspify.rg.track_peak"
    const val EXTRA_RG_ALBUM_PEAK = "raspify.rg.album_peak"

    /** True on internet radio items (see [radio]); test with [isRadio]. */
    const val EXTRA_RADIO = "raspify.radio"

    /** The station name of a radio item: stable while the item's title shows the live title. */
    const val EXTRA_RADIO_NAME = "raspify.radio_name"

    /**
     * A playable song. [streamUrl] is only set by the session when it resolves items for the player;
     * controllers (UI, Android Auto) send items without a URI and the service fills it in.
     *
     * With an http(s) [streamUrl] the item also gets its cache key ([MediaIds.cacheKey], quality-agnostic), which
     * ExoPlayer passes as `DataSpec.key` to the data sources (stream cache, downloads). `content://` local songs never
     * get one, so they are never cached.
     */
    fun song(
        song: Song,
        context: PlayContext? = null,
        streamUrl: String? = null,
        artworkSize: Int = ArtworkUris.SIZE_LARGE,
    ): MediaItem {
        val extras = Bundle().apply {
            putBoolean(EXTRA_STARRED, song.starred)
            putString(EXTRA_SOURCE_ID, song.sourceId)
            song.albumId?.let { putString(EXTRA_ALBUM_ID, it) }
            song.artistId?.let { putString(EXTRA_ARTIST_ID, it) }
            song.replayGain?.let { putReplayGain(this, it) }
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setDisplayTitle(song.title)
            .setArtist(song.artist)
            .setSubtitle(song.artist)
            .setAlbumTitle(song.album)
            .setArtworkUri(ArtworkUris.cover(song.sourceId, song.coverArtId, artworkSize))
            .setTrackNumber(song.track)
            .setDiscNumber(song.disc)
            .setReleaseYear(song.year)
            .setGenre(song.genre)
            .setDurationMs(song.durationMs.takeIf { it > 0 })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(MediaIds.song(song.sourceId, song.id, context))
            .setMediaMetadata(metadata)
            .apply {
                if (streamUrl != null) {
                    setUri(streamUrl)
                    if (isRemoteUrl(streamUrl)) setCustomCacheKey(MediaIds.cacheKey(song.sourceId, song.id))
                }
            }
            .build()
    }

    /**
     * [item] (a song sent by a controller, with its metadata) as a queue item: the plain `song/<src>/<id>` id, the
     * [streamUrl] and, for an http(s) stream, the cache key, exactly as [song] would set them.
     */
    fun withStream(item: MediaItem, sourceId: String, songId: String, streamUrl: String): MediaItem =
        item.buildUpon()
            .setMediaId(MediaIds.song(sourceId, songId))
            .setUri(streamUrl)
            .setCustomCacheKey(if (isRemoteUrl(streamUrl)) MediaIds.cacheKey(sourceId, songId) else null)
            .build()

    fun album(album: Album, artworkSize: Int = ArtworkUris.SIZE_THUMB): MediaItem = browsable(
        mediaId = MediaIds.album(album.sourceId, album.id),
        title = album.name,
        subtitle = album.artist,
        artworkUri = ArtworkUris.cover(album.sourceId, album.coverArtId, artworkSize),
        mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
        extras = Bundle().apply {
            putBoolean(EXTRA_STARRED, album.starred)
            putString(EXTRA_SOURCE_ID, album.sourceId)
            album.artistId?.let { putString(EXTRA_ARTIST_ID, it) }
        },
    )

    fun artist(artist: Artist, artworkSize: Int = ArtworkUris.SIZE_THUMB): MediaItem = browsable(
        mediaId = MediaIds.artist(artist.sourceId, artist.id),
        title = artist.name,
        subtitle = null,
        artworkUri = ArtworkUris.cover(artist.sourceId, artist.coverArtId, artworkSize),
        mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
        extras = Bundle().apply { putString(EXTRA_SOURCE_ID, artist.sourceId) },
    )

    fun playlist(playlist: Playlist, artworkSize: Int = ArtworkUris.SIZE_THUMB): MediaItem = browsable(
        mediaId = MediaIds.playlist(playlist.sourceId, playlist.id),
        title = playlist.name,
        subtitle = playlist.owner,
        artworkUri = ArtworkUris.cover(playlist.sourceId, playlist.coverArtId, artworkSize),
        mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        extras = Bundle().apply { putString(EXTRA_SOURCE_ID, playlist.sourceId) },
    )

    /**
     * A playable internet radio station (`radio/<src>/<id>`, [MediaMetadata.MEDIA_TYPE_RADIO_STATION]) with the
     * `ic_auto_radio` artwork, for Android Auto lists and the player queue. [streamUrl] and [mimeType] are set only by
     * the session (the resolved stream, see `RadioResolver` / `RadioStream`); [mimeType] is ignored without a
     * [streamUrl]. Radio items never get a cache key: they bypass every cache.
     *
     * The title starts as the station name; while it plays, the service replaces it with the live title (ICY
     * `StreamTitle`) through [withLiveTitle], keeping the station name in [EXTRA_RADIO_NAME]. No display title is
     * set on purpose: legacy controllers (Android Auto) would show it instead of the live title.
     */
    fun radio(context: Context, station: RadioStation, streamUrl: String? = null, mimeType: String? = null): MediaItem {
        val extras = Bundle().apply {
            putBoolean(EXTRA_RADIO, true)
            putString(EXTRA_SOURCE_ID, station.sourceId)
            putString(EXTRA_RADIO_NAME, station.name)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(station.name)
            .setStation(station.name)
            .setArtworkUri(ArtworkUris.resource(context, R.drawable.ic_auto_radio))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(MediaIds.radio(station.sourceId, station.id))
            .setMediaMetadata(metadata)
            .apply {
                if (streamUrl != null) {
                    setUri(streamUrl)
                    setMimeType(mimeType)
                }
            }
            .build()
    }

    /**
     * [item] (a radio item) showing [liveTitle] as its title and the station as artist and subtitle, or the station
     * name alone when [liveTitle] is null. The URI and cache key are kept, so playback is not interrupted.
     * Any other item is returned unchanged.
     */
    fun withLiveTitle(item: MediaItem, liveTitle: String?): MediaItem {
        val name = stationName(item) ?: return item
        val live = liveTitle?.trim()?.takeIf { it.isNotEmpty() && it != name }
        val metadata = item.mediaMetadata.buildUpon()
            .setTitle(live ?: name)
            .setArtist(if (live != null) name else null)
            .setSubtitle(if (live != null) name else null)
            .build()
        return item.buildUpon().setMediaMetadata(metadata).build()
    }

    /** True for an internet radio item (see [radio]). */
    fun isRadio(item: MediaItem?): Boolean = item?.mediaMetadata?.extras?.getBoolean(EXTRA_RADIO, false) == true

    /** The station name of a radio item, or null for anything else. */
    fun stationName(item: MediaItem?): String? {
        if (!isRadio(item)) return null
        return item?.mediaMetadata?.extras?.getString(EXTRA_RADIO_NAME)?.takeIf { it.isNotBlank() }
            ?: item?.mediaMetadata?.station?.toString()
    }

    /** The live title a radio item currently shows (see [withLiveTitle]), or null when none is known. */
    fun liveTitleOf(item: MediaItem?): String? {
        val name = stationName(item) ?: return null
        val title = item?.mediaMetadata?.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return title.takeIf { it != name }
    }

    /** The ReplayGain data in [extras] (see [song]), or null when it carries none. */
    fun replayGainOf(extras: Bundle?): ReplayGain? {
        if (extras == null) return null
        fun float(key: String): Float? = if (extras.containsKey(key)) extras.getFloat(key) else null
        val gain = ReplayGain(
            trackGainDb = float(EXTRA_RG_TRACK_GAIN),
            albumGainDb = float(EXTRA_RG_ALBUM_GAIN),
            trackPeak = float(EXTRA_RG_TRACK_PEAK),
            albumPeak = float(EXTRA_RG_ALBUM_PEAK),
        )
        return gain.takeIf { it.trackGainDb != null || it.albumGainDb != null }
    }

    /** Generic node: tabs, sections, or playable pseudo-items such as "shuffle all" ([playable] = true). */
    fun browsable(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUri: Uri? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        extras: Bundle? = null,
        playable: Boolean = false,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setSubtitle(subtitle)
            .setArtist(subtitle)
            .setArtworkUri(artworkUri)
            .setIsBrowsable(!playable)
            .setIsPlayable(playable)
            .setMediaType(mediaType)
            .apply { if (extras != null) setExtras(extras) }
            .build()
        return MediaItem.Builder().setMediaId(mediaId).setMediaMetadata(metadata).build()
    }

    fun songRef(item: MediaItem): MediaRef.SongRef? = MediaIds.parse(item.mediaId) as? MediaRef.SongRef

    /** The station of a radio queue item, or null for anything else. */
    fun radioRef(item: MediaItem): MediaRef.RadioRef? = MediaIds.parse(item.mediaId) as? MediaRef.RadioRef

    private fun putReplayGain(extras: Bundle, gain: ReplayGain) {
        gain.trackGainDb?.let { extras.putFloat(EXTRA_RG_TRACK_GAIN, it) }
        gain.albumGainDb?.let { extras.putFloat(EXTRA_RG_ALBUM_GAIN, it) }
        gain.trackPeak?.let { extras.putFloat(EXTRA_RG_TRACK_PEAK, it) }
        gain.albumPeak?.let { extras.putFloat(EXTRA_RG_ALBUM_PEAK, it) }
    }

    private fun isRemoteUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}

/** Custom session commands shared by [PlaybackService] and [PlayerConnection]. */
object PlaybackCommands {
    /** Toggle the star/favorite of the current item. Also shown as a heart button in the notification and Android Auto. */
    const val ACTION_TOGGLE_STAR = "com.raspify.player.TOGGLE_STAR"

    val TOGGLE_STAR = SessionCommand(ACTION_TOGGLE_STAR, Bundle.EMPTY)

    /** "Esci": pause, save the queue, stop the service and close the UI ([AppLifecyclePolicy]). Own app only. */
    const val ACTION_EXIT = "com.raspify.player.EXIT"

    val EXIT = SessionCommand(ACTION_EXIT, Bundle.EMPTY)

    /** Ends endless shuffle, keeping the queue ([EndlessShuffle.stop]). Own app only. */
    const val ACTION_STOP_ENDLESS_SHUFFLE = "com.raspify.player.STOP_ENDLESS_SHUFFLE"

    val STOP_ENDLESS_SHUFFLE = SessionCommand(ACTION_STOP_ENDLESS_SHUFFLE, Bundle.EMPTY)

    /** Session extras key (Boolean): endless shuffle is on. Published by the service, read by [PlayerConnection]. */
    const val EXTRA_ENDLESS_SHUFFLE = "raspify.endless_shuffle"
}
