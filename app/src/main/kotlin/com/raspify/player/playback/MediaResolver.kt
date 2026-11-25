@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionError
import com.raspify.player.R
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.core.ContextType
import com.raspify.player.core.MediaIds
import com.raspify.player.core.MediaRef
import com.raspify.player.core.PlayContext
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Artist
import com.raspify.player.core.model.Playlist
import com.raspify.player.core.model.RadioStation
import com.raspify.player.core.model.Song
import com.raspify.player.data.radio.RadioRepository
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Normalizer

/**
 * What a `setMediaItems` request resolved to.
 *
 * @property queue the items to play, with the start position.
 * @property endlessSourceId non-null when the request asks for endless shuffle of that source: a single
 *   `SHUFFLE_ALL` action ("Mix casuale"), or a voice request with an empty query ("play music on Raspify").
 *   The service hands it to [EndlessShuffle.onQueueReplaced] once the queue is replaced.
 */
class ResolvedQueue(
    val queue: MediaItemsWithStartPosition,
    val endlessSourceId: String? = null,
)

/**
 * Turns the media items that controllers send (phone UI, Android Auto, Assistant, Bluetooth) into playable
 * queue items.
 *
 * Incoming items carry only a media id (and sometimes metadata or a voice search query), never a URI.
 * The resolver expands containers and actions, resolves stream URLs through the owning [MusicSource] and always
 * produces plain `song/<src>/<id>` ids (or `radio/<src>/<id>` stations), so a persisted queue never re-expands on
 * resumption.
 *
 * Internet radio: a station played alone queues its whole list from it ([RadioRepository.queueFor]), each stream
 * resolved by [RadioResolver]; voice requests try station names first.
 *
 * Every function is main-safe. Failures are thrown as [PlayRequestException] (with an Italian message) or as the
 * underlying [com.raspify.player.data.source.SourceException].
 */
class MediaResolver(
    private val context: Context,
    private val sources: SourceManager,
    private val radio: RadioRepository,
    private val radioResolver: RadioResolver,
) {
    /** Resolves a `setMediaItems` request. A single item may expand into a whole container. */
    suspend fun resolveSet(
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ResolvedQueue {
        if (items.isEmpty()) throw nothingToPlay()
        if (items.size == 1) resolveSingle(items[0])?.let { return it }
        return ResolvedQueue(resolveList(items, startIndex, startPositionMs))
    }

    /**
     * True when [resolveSet] expands [items] from a single request into a list that is already in its play order:
     * a song shown inside its container (Android Auto), a container or action, a radio station, or a voice request.
     */
    fun isExpandedRequest(items: List<MediaItem>): Boolean {
        val item = items.singleOrNull() ?: return false
        if (isVoiceRequest(item)) return true
        return when (val ref = MediaIds.parse(item.mediaId)) {
            is MediaRef.SongRef -> ref.context != null
            is MediaRef.Action,
            is MediaRef.AlbumRef,
            is MediaRef.ArtistRef,
            is MediaRef.PlaylistRef,
            is MediaRef.RadioRef,
            -> true
            else -> false
        }
    }

    /** Resolves an `addMediaItems` request (play next / add to queue). Containers are expanded in place. */
    suspend fun resolveAdd(items: List<MediaItem>): List<MediaItem> {
        if (items.isEmpty()) throw nothingToPlay()
        return resolveList(items, C.INDEX_UNSET, C.TIME_UNSET).mediaItems
    }

    /**
     * Rebuilds a persisted queue with fresh stream URLs. Items of sources that no longer exist are dropped; stations
     * come back with the stream they were playing (no lookup).
     */
    suspend fun resolveSaved(saved: SavedQueue): MediaItemsWithStartPosition {
        sources.awaitReady()
        val items = ArrayList<MediaItem>(saved.items.size)
        var start = 0
        var startKept = false
        saved.items.forEachIndexed { index, entry ->
            if (index == saved.currentIndex) start = items.size
            val item = savedToItem(entry) ?: return@forEachIndexed
            if (index == saved.currentIndex) startKept = true
            items += item
        }
        if (items.isEmpty()) throw PlayRequestException(context.getString(R.string.playback_error_no_queue))
        return MediaItemsWithStartPosition(
            items,
            start.coerceIn(0, items.lastIndex),
            if (startKept) saved.positionMs else C.TIME_UNSET,
        )
    }

    // ---------------------------------------------------------------------------------------------------------
    // Single-item requests (Android Auto taps, voice search, "play this album")

    /** Returns null when the item is a plain song: the generic list path handles it. */
    private suspend fun resolveSingle(item: MediaItem): ResolvedQueue? {
        if (isVoiceRequest(item)) {
            return voiceSearch(item.requestMetadata.searchQuery.orEmpty(), item.requestMetadata.extras)
        }
        return when (val ref = MediaIds.parse(item.mediaId)) {
            is MediaRef.SongRef -> ref.context?.let { ResolvedQueue(playInContext(ref, it, item)) }
            is MediaRef.Action -> ResolvedQueue(
                queue = fromStart(expand(ref)),
                endlessSourceId = ref.sourceId.takeIf { ref.name == MediaIds.Actions.SHUFFLE_ALL },
            )
            is MediaRef.AlbumRef,
            is MediaRef.ArtistRef,
            is MediaRef.PlaylistRef,
            -> ResolvedQueue(fromStart(expand(ref)))
            is MediaRef.RadioRef -> ResolvedQueue(radioQueue(ref))
            else -> null
        }
    }

    /**
     * Voice requests arrive with a search query. "Play music on Raspify" may arrive with an empty query or even
     * without one (then the media id is empty too): both mean "play something".
     */
    private fun isVoiceRequest(item: MediaItem): Boolean =
        item.requestMetadata.searchQuery != null ||
            (item.mediaId.isEmpty() && item.localConfiguration == null && item.requestMetadata.mediaUri == null)

    /** Queues the song's container (album, playlist, ...) and starts at that song. */
    private suspend fun playInContext(
        ref: MediaRef.SongRef,
        playContext: PlayContext,
        incoming: MediaItem,
    ): MediaItemsWithStartPosition {
        val source = sources.require(ref.sourceId)
        val songs = attempt { contextSongs(source, playContext) }.getOrElse { error ->
            // The container could not be loaded: still try to play the requested song alone.
            Log.w(TAG, "Could not expand $playContext, playing the single song", error)
            val single = songItem(ref, incoming) ?: throw error
            return fromStart(listOf(single))
        }
        val items = toQueueItems(source, songs)
        val index = songs.indexOfFirst { it.id == ref.songId }
        if (index >= 0) return MediaItemsWithStartPosition(items, index, C.TIME_UNSET)

        // The song is not (or no longer) part of the container, e.g. a fresh random list: put it first.
        val single = songItem(ref, incoming)
        return fromStart(listOfNotNull(single) + items)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Multi-item requests (phone UI queues, add to queue)

    private suspend fun resolveList(
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): MediaItemsWithStartPosition {
        val resolved = ArrayList<MediaItem>(items.size)
        var mappedStart = C.INDEX_UNSET
        var startDropped = false
        var firstError: Throwable? = null

        items.chunked(RESOLVE_PARALLELISM).forEachIndexed { chunkIndex, chunk ->
            val results = coroutineScope {
                chunk.map { item -> async { attempt { resolveEntry(item) } } }.awaitAll()
            }
            results.forEachIndexed { offset, result ->
                val index = chunkIndex * RESOLVE_PARALLELISM + offset
                val entries = result.getOrElse { error ->
                    Log.w(TAG, "Could not resolve ${items[index].mediaId}", error)
                    if (firstError == null) firstError = error
                    emptyList()
                }
                if (index == startIndex) {
                    mappedStart = resolved.size
                    startDropped = entries.isEmpty()
                }
                resolved += entries
            }
        }

        if (resolved.isEmpty()) throw firstError ?: nothingToPlay()
        val start = if (startIndex == C.INDEX_UNSET) C.INDEX_UNSET else mappedStart.coerceIn(0, resolved.lastIndex)
        val position = if (start == C.INDEX_UNSET || startDropped) C.TIME_UNSET else startPositionMs
        return MediaItemsWithStartPosition(resolved, start, position)
    }

    private suspend fun resolveEntry(item: MediaItem): List<MediaItem> {
        if (isVoiceRequest(item)) {
            return voiceSearch(item.requestMetadata.searchQuery.orEmpty(), item.requestMetadata.extras).queue.mediaItems
        }
        return when (val ref = MediaIds.parse(item.mediaId)) {
            is MediaRef.SongRef -> listOfNotNull(songItem(ref, item))
            is MediaRef.Action,
            is MediaRef.AlbumRef,
            is MediaRef.ArtistRef,
            is MediaRef.PlaylistRef,
            -> expand(ref)
            // A station inside a list (add to queue, a phone queue): just that station.
            is MediaRef.RadioRef -> {
                val station = radio.find(ref.sourceId, ref.stationId) ?: throw nothingToPlay()
                listOf(stationItem(station))
            }
            else -> emptyList()
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Internet radio

    /** Every station of [ref]'s list, starting at [ref], with resolved streams. */
    private suspend fun radioQueue(ref: MediaRef.RadioRef): MediaItemsWithStartPosition {
        val queue = radio.queueFor(ref.sourceId, ref.stationId) ?: throw nothingToPlay()
        return stationsFrom(queue.stations, queue.startIndex)
    }

    /**
     * [stations] as queue items, starting at [startIndex]. Every stream is resolved (a raw `.pls` cannot be played),
     * at most [RESOLVE_PARALLELISM] at a time but without waiting chunk by chunk, so one slow station holds up only
     * its own slot. Repeat starts are fast: [RadioResolver] answers from its cache, serving an expired resolution
     * while it refreshes it in the background, and remembers unreachable hosts for a few minutes.
     */
    private suspend fun stationsFrom(stations: List<RadioStation>, startIndex: Int): MediaItemsWithStartPosition {
        if (stations.isEmpty()) throw nothingToPlay()
        val slots = Semaphore(RESOLVE_PARALLELISM)
        val items = coroutineScope {
            stations.map { station -> async { slots.withPermit { stationItem(station) } } }.awaitAll()
        }
        return MediaItemsWithStartPosition(items, startIndex.coerceIn(0, items.lastIndex), C.TIME_UNSET)
    }

    /** A station as a queue item; a stream that cannot be resolved is played as the station gave it. */
    private suspend fun stationItem(station: RadioStation): MediaItem {
        val stream = attempt { radioResolver.resolve(station) }.getOrElse { error ->
            Log.w(TAG, "Could not resolve the stream of station ${station.id}", error)
            RadioStream(station.streamUrl)
        }
        return MediaItemFactory.radio(context, station, streamUrl = stream.url, mimeType = stream.mimeType)
    }

    /** The station named like [wanted] ([normalize]d); with [fuzzy], also one whose name appears in it as words. */
    private suspend fun matchStation(wanted: String, fuzzy: Boolean): MediaItemsWithStartPosition? {
        if (wanted.isEmpty()) return null
        val stations = attempt { radio.allStations() }.getOrDefault(emptyList())
        if (stations.isEmpty()) return null
        var index = stations.indexOfFirst { normalize(it.name) == wanted }
        if (index < 0 && fuzzy) {
            index = stations.indexOfFirst { station ->
                val name = normalize(station.name)
                name.length >= MIN_FUZZY_LENGTH && containsWords(wanted, name)
            }
        }
        if (index < 0) return null
        return stationsFrom(stations, index)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Expansion

    /** Playable items for a container or action ref, in play order. Never empty (throws instead). */
    private suspend fun expand(ref: MediaRef): List<MediaItem> {
        val (sourceId, songs) = when (ref) {
            is MediaRef.Action -> ref.sourceId to actionSongs(ref)
            is MediaRef.AlbumRef -> ref.sourceId to
                contextSongs(sources.require(ref.sourceId), PlayContext(ContextType.ALBUM, ref.albumId))
            is MediaRef.ArtistRef -> ref.sourceId to
                contextSongs(sources.require(ref.sourceId), PlayContext(ContextType.ARTIST, ref.artistId))
            is MediaRef.PlaylistRef -> ref.sourceId to
                contextSongs(sources.require(ref.sourceId), PlayContext(ContextType.PLAYLIST, ref.playlistId))
            else -> return emptyList()
        }
        if (songs.isEmpty()) throw nothingToPlay()
        return toQueueItems(sources.require(sourceId), songs)
    }

    private suspend fun actionSongs(action: MediaRef.Action): List<Song> {
        val source = sources.require(action.sourceId)
        return when (action.name) {
            MediaIds.Actions.SHUFFLE_ALL -> source.getRandomSongs(RANDOM_SIZE)
            MediaIds.Actions.PLAY_STARRED -> source.getStarred().songs.ifEmpty {
                throw PlayRequestException(context.getString(R.string.playback_error_no_starred))
            }
            MediaIds.Actions.PLAY_CONTEXT -> contextSongs(source, parseContext(action))
            MediaIds.Actions.SHUFFLE_CONTEXT -> contextSongs(source, parseContext(action)).shuffled()
            else -> throw PlayRequestException(
                context.getString(R.string.playback_error_nothing_to_play),
                SessionError.ERROR_NOT_SUPPORTED,
            )
        }
    }

    private fun parseContext(action: MediaRef.Action): PlayContext =
        action.arg?.let(MediaIds::parseContextArg) ?: throw nothingToPlay()

    /** The songs of a container, in its natural order. */
    private suspend fun contextSongs(source: MusicSource, playContext: PlayContext): List<Song> =
        when (playContext.type) {
            ContextType.ALBUM -> source.getAlbum(playContext.id).songs
            ContextType.PLAYLIST -> source.getPlaylist(playContext.id).songs
            ContextType.ARTIST -> artistSongs(source, playContext.id)
            ContextType.STARRED -> source.getStarred().songs
            ContextType.RANDOM -> source.getRandomSongs(RANDOM_SIZE)
            ContextType.SEARCH -> source.search(playContext.id, SEARCH_LIMIT).songs
        }

    /** Songs of all the artist's albums (album order as returned by the source), capped at [ARTIST_SONG_CAP]. */
    private suspend fun artistSongs(source: MusicSource, artistId: String): List<Song> {
        val albums = source.getArtist(artistId).albums
        val songs = ArrayList<Song>()
        var firstError: Throwable? = null
        for (chunk in albums.chunked(ARTIST_ALBUM_PARALLELISM)) {
            val results = coroutineScope {
                chunk.map { album -> async { attempt { source.getAlbum(album.id).songs } } }.awaitAll()
            }
            results.forEach { result ->
                result.onSuccess { songs += it }.onFailure { if (firstError == null) firstError = it }
            }
            if (songs.size >= ARTIST_SONG_CAP) break
        }
        if (songs.isEmpty()) firstError?.let { throw it }
        return songs.take(ARTIST_SONG_CAP)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Voice search ("play X on Raspify")

    /**
     * A voice request. An empty query ("play music on Raspify") shuffles the whole library endlessly; otherwise the
     * best match plays: structured hints first, then a station with that exact name, then albums, artists,
     * playlists and songs.
     */
    private suspend fun voiceSearch(rawQuery: String, extras: Bundle?): ResolvedQueue {
        val source = sources.activeSource()
        val query = rawQuery.trim()
        structuredVoiceMatch(source, query, extras)?.let { return ResolvedQueue(it) }
        if (query.isEmpty()) {
            val songs = source.getRandomSongs(RANDOM_SIZE)
            return ResolvedQueue(fromStart(toQueueItems(source, songs)), endlessSourceId = source.id)
        }
        return ResolvedQueue(queryVoiceMatch(source, query))
    }

    /** The match for the Assistant's structured hints (focus on an album, artist or playlist), or null. */
    private suspend fun structuredVoiceMatch(
        source: MusicSource,
        query: String,
        extras: Bundle?,
    ): MediaItemsWithStartPosition? {
        val focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)
        val albumHint = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM)?.trim().orEmpty()
        val artistHint = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST)?.trim().orEmpty()
        val playlistHint = extras?.getString(EXTRA_MEDIA_PLAYLIST)?.trim().orEmpty()

        // Structured hints from the Assistant are more precise than the raw query.
        // A failed search is no match: the station path (which needs no server) still runs in queryVoiceMatch.
        if (focus == MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE && albumHint.isNotEmpty()) {
            val result = attempt { source.search(albumHint, SEARCH_LIMIT) }
                .onFailure { Log.i(TAG, "Voice album search failed: ${it.message}") }
                .getOrNull()
            result?.let { bestAlbum(it.albums, albumHint, artistHint) }?.let { return playAlbum(source, it) }
        }
        if (focus == MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE && artistHint.isNotEmpty()) {
            val result = attempt { source.search(artistHint, SEARCH_LIMIT) }
                .onFailure { Log.i(TAG, "Voice artist search failed: ${it.message}") }
                .getOrNull()
            val wanted = normalize(artistHint)
            result?.artists?.firstOrNull { normalize(it.name) == wanted }?.let { return shuffleArtist(source, it) }
        }
        // Searches never return playlists: "play my Road Trip playlist" is matched on the playlist names.
        if (focus == PLAYLIST_FOCUS) {
            val name = playlistHint.ifEmpty { query }
            if (name.isNotEmpty()) {
                matchPlaylist(loadPlaylists(source), normalize(name), fuzzy = true)?.let { return playPlaylist(source, it) }
            }
        }
        return null
    }

    /** The best match for a non-empty [query]; throws when nothing matches. */
    private suspend fun queryVoiceMatch(source: MusicSource, query: String): MediaItemsWithStartPosition {
        val wanted = normalize(query)
        // "Metti Virgin Radio": a station with exactly that name wins, even when the server is unreachable.
        matchStation(wanted, fuzzy = false)?.let { return it }

        val result = attempt { source.search(query, SEARCH_LIMIT) }.getOrElse { error ->
            // The music source is down (or has no permission): a station can still match, fuzzily ("la radio X").
            matchStation(wanted, fuzzy = true)?.let { return it }
            throw error
        }
        result.albums.firstOrNull { normalize(it.name) == wanted }?.let { return playAlbum(source, it) }
        result.artists.firstOrNull { normalize(it.name) == wanted }?.let { return shuffleArtist(source, it) }
        var loadedPlaylists: List<Playlist>? = null
        suspend fun playlists(): List<Playlist> = loadedPlaylists ?: loadPlaylists(source).also { loadedPlaylists = it }
        matchPlaylist(playlists(), wanted, fuzzy = false)?.let { return playPlaylist(source, it) }

        val songs = result.songs
        val exactSong = songs.indexOfFirst { normalize(it.title) == wanted }
        if (exactSong >= 0) return MediaItemsWithStartPosition(toQueueItems(source, songs), exactSong, C.TIME_UNSET)

        // Queries like "abbey road beatles" or "beatles abbey road".
        result.albums.firstOrNull { album ->
            val name = normalize(album.name)
            name.length >= MIN_FUZZY_LENGTH && containsWords(wanted, name)
        }?.let { return playAlbum(source, it) }
        result.artists.firstOrNull { artist ->
            val name = normalize(artist.name)
            name.length >= MIN_FUZZY_LENGTH && containsWords(wanted, name)
        }?.let { return shuffleArtist(source, it) }
        // "my road trip playlist", "playlist road trip".
        matchPlaylist(playlists(), wanted, fuzzy = true)?.let { return playPlaylist(source, it) }
        // "la radio virgin radio".
        matchStation(wanted, fuzzy = true)?.let { return it }

        if (songs.isNotEmpty()) return fromStart(toQueueItems(source, songs))
        result.albums.firstOrNull()?.let { return playAlbum(source, it) }
        result.artists.firstOrNull()?.let { return shuffleArtist(source, it) }
        throw PlayRequestException(context.getString(R.string.playback_error_no_results, query))
    }

    private fun bestAlbum(albums: List<Album>, albumHint: String, artistHint: String): Album? {
        val wanted = normalize(albumHint)
        val artist = normalize(artistHint)
        val matching = albums.filter { normalize(it.name) == wanted }
        return matching.firstOrNull { artist.isNotEmpty() && normalize(it.artist.orEmpty()) == artist }
            ?: matching.firstOrNull()
    }

    private suspend fun playAlbum(source: MusicSource, album: Album): MediaItemsWithStartPosition =
        fromStart(toQueueItems(source, source.getAlbum(album.id).songs))

    private suspend fun shuffleArtist(source: MusicSource, artist: Artist): MediaItemsWithStartPosition =
        fromStart(toQueueItems(source, artistSongs(source, artist.id).shuffled()))

    /** The source's playlists for voice matching; none when it has none or cannot list them right now. */
    private suspend fun loadPlaylists(source: MusicSource): List<Playlist> =
        if (!source.capabilities.playlists) emptyList() else attempt { source.getPlaylists() }.getOrDefault(emptyList())

    /** The playlist named [wanted] ([normalize]d); with [fuzzy], also one whose name appears in it as whole words. */
    private fun matchPlaylist(playlists: List<Playlist>, wanted: String, fuzzy: Boolean): Playlist? {
        if (wanted.isEmpty()) return null
        playlists.firstOrNull { normalize(it.name) == wanted }?.let { return it }
        if (!fuzzy) return null
        return playlists.firstOrNull { playlist ->
            val name = normalize(playlist.name)
            name.length >= MIN_FUZZY_LENGTH && containsWords(wanted, name)
        }
    }

    private suspend fun playPlaylist(source: MusicSource, playlist: Playlist): MediaItemsWithStartPosition =
        fromStart(toQueueItems(source, source.getPlaylist(playlist.id).songs))

    // ---------------------------------------------------------------------------------------------------------
    // Item building

    /**
     * A playable queue item for one song. Reuses the controller's metadata when it sent some (phone UI),
     * otherwise (Android Auto sends only the id) fetches the song. Null when the song does not exist.
     */
    private suspend fun songItem(ref: MediaRef.SongRef, incoming: MediaItem?): MediaItem? {
        val source = sources.require(ref.sourceId)
        val url = source.streamUrl(ref.songId)
        if (incoming != null && !incoming.mediaMetadata.title.isNullOrEmpty()) {
            return MediaItemFactory.withStream(incoming, ref.sourceId, ref.songId, url)
        }
        val song = source.getSong(ref.songId) ?: return null
        return MediaItemFactory.song(song, streamUrl = url)
    }

    private fun toQueueItems(source: MusicSource, songs: List<Song>): List<MediaItem> =
        songs.map { song -> MediaItemFactory.song(song, streamUrl = source.streamUrl(song.id)) }

    private fun savedToItem(entry: SavedItem): MediaItem? {
        val ref = MediaIds.parse(entry.mediaId)
        if (ref is MediaRef.RadioRef) return savedStation(ref, entry)
        if (ref !is MediaRef.SongRef) return null
        val source = sources.get(ref.sourceId) ?: return null
        val url = attempt { source.streamUrl(ref.songId) }.getOrNull() ?: return null
        val coverArtId = entry.artworkUri?.let { ArtworkUris.parse(Uri.parse(it))?.coverArtId }
        val song = Song(
            id = ref.songId,
            sourceId = ref.sourceId,
            title = entry.title,
            artist = entry.artist,
            artistId = entry.artistId,
            album = entry.album,
            albumId = entry.albumId,
            coverArtId = coverArtId,
            durationMs = entry.durationMs,
            starred = entry.starred,
            replayGain = entry.replayGain,
        )
        return MediaItemFactory.song(song, streamUrl = url)
    }

    /** A saved station, back with the stream it was playing; dropped when that stream was not saved. */
    private fun savedStation(ref: MediaRef.RadioRef, entry: SavedItem): MediaItem? {
        val stream = entry.streamUri?.takeIf { it.isNotBlank() } ?: return null
        val station = RadioStation(
            id = ref.stationId,
            sourceId = ref.sourceId,
            name = entry.title.ifBlank { ref.stationId },
            streamUrl = stream,
        )
        return MediaItemFactory.radio(context, station, streamUrl = stream, mimeType = entry.streamMimeType)
    }

    private fun fromStart(items: List<MediaItem>): MediaItemsWithStartPosition {
        if (items.isEmpty()) throw nothingToPlay()
        return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
    }

    private fun nothingToPlay() = PlayRequestException(context.getString(R.string.playback_error_nothing_to_play))

    companion object {
        private const val TAG = "MediaResolver"

        /** Songs fetched for "shuffle all" and random contexts. */
        const val RANDOM_SIZE = 100

        /** Per-type result limit for searches; the browse tree uses the same value so SEARCH contexts line up. */
        const val SEARCH_LIMIT = 25

        private const val ARTIST_SONG_CAP = 500
        private const val ARTIST_ALBUM_PARALLELISM = 4
        private const val RESOLVE_PARALLELISM = 8
        private const val MIN_FUZZY_LENGTH = 4

        /**
         * Voice focus on a playlist, and the playlist name the Assistant heard: `MediaStore.Audio.Playlists
         * .ENTRY_CONTENT_TYPE` and `MediaStore.EXTRA_MEDIA_PLAYLIST`, both deprecated with MediaStore's playlists but
         * still what voice requests carry.
         */
        private const val PLAYLIST_FOCUS = "vnd.android.cursor.item/playlist"
        private const val EXTRA_MEDIA_PLAYLIST = "android.intent.extra.playlist"

        /** Lowercase, accents and punctuation removed, a leading "the " dropped, single spaces. */
        internal fun normalize(text: String): String {
            val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            val cleaned = decomposed
                .replace(DIACRITICS, "")
                .replace(NON_ALPHANUMERIC, " ")
                .trim()
                .replace(SPACES, " ")
            return cleaned.removePrefix("the ")
        }

        /** True when [needle] appears in [haystack] as whole words. Both must be [normalize]d. */
        private fun containsWords(haystack: String, needle: String): Boolean =
            needle.isNotEmpty() && " $haystack ".contains(" $needle ")

        private val DIACRITICS = Regex("\\p{Mn}+")
        private val NON_ALPHANUMERIC = Regex("[^\\p{L}\\p{N}]+")
        private val SPACES = Regex("\\s+")
    }
}
