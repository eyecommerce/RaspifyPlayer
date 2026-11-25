package com.raspify.player.data.downloads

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
import com.raspify.player.data.net.NetworkMonitor
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.MusicSource
import com.raspify.player.data.source.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A server source that keeps browsing working without a network: while the
 * network is down, or the [delegate] fails with `SourceException(NETWORK)`, browse calls are answered from the
 * source's completed downloads ([OfflineLibrary]) and [servingFromDownloads] is true. `SourceManager` wraps every
 * server source in one instance per configuration (shared by the phone UI, the player and Android Auto); the
 * on-device library is never wrapped.
 *
 * The rules (see [OfflineGate] for the state machine):
 * - only network failures fall back: AUTH, NOT_FOUND, SERVER and every other error are rethrown unchanged;
 * - a source with no completed download never falls back: its errors and retries come straight from the server;
 * - the downloads are read only after the download index has loaded (`DownloadsRepository.awaitLoaded`), so a cold
 *   start offline does not answer "no albums";
 * - what the downloads cannot answer (playlists, albums or artists with nothing downloaded) rethrows the network
 *   error, so the UI keeps saying "Server non raggiungibile";
 * - [streamUrl], [fetchArtwork], [setStarred], [scrobble], [getRadioStations] and [invalidateCache] always go to the
 *   server: a downloaded or cached song plays without network through the player's data sources.
 *
 * Every [MusicSource] member is overridden, the defaulted ones included ([getRadioStations], the [streamUrl]
 * overload, [invalidateCache]), so the interface defaults never hide the server's features.
 *
 * The constructor is trivial (it runs inside `SourceManager`'s map lock): [downloads] is called only when the
 * downloads are needed. The wrapper has no scope of its own; [offlineState] is the cold flow that also brings it
 * back online.
 *
 * @param delegate the server source.
 * @param downloads the app's downloads; called lazily (never in the constructor).
 * @param network connectivity.
 */
class OfflineAwareSource(
    private val delegate: MusicSource,
    private val downloads: () -> DownloadsRepository,
    private val network: NetworkMonitor,
) : MusicSource {

    private val gate = OfflineGate(isOnline = { network.isOnline.value }, ping = { delegate.ping() })

    /** The offline library of the last downloads snapshot (same map instance = same library). */
    private class CachedLibrary(val snapshot: Map<String, DownloadedSong>, val library: OfflineLibrary)

    @Volatile private var cachedLibrary: CachedLibrary? = null

    /**
     * True while browse calls are being answered from the downloads ("Offline: solo brani scaricati" banner). It
     * turns false with the next call (or probe) that reaches the server.
     */
    val servingFromDownloads: StateFlow<Boolean> = gate.serving

    /**
     * [servingFromDownloads] as a cold flow that, while collected, also brings the source back: whenever it is
     * serving from the downloads it pings the server after each connectivity change (Wi-Fi back, mobile data to
     * Wi-Fi) and periodically, and a reachable server ends the offline state. Collected by the banner and by
     * Android Auto's `DownloadsNodes`; collecting it twice is harmless (probes are merged). Main-safe.
     */
    val offlineState: Flow<Boolean> = channelFlow {
        launch {
            gate.superviseRecovery(
                combine(network.isOnline, network.isMetered) { online, metered -> online to metered },
            )
        }
        gate.serving.collect { send(it) }
    }.distinctUntilChanged()

    /** The wrapped server source. */
    val server: MusicSource get() = delegate

    override val id: String = delegate.id
    override val kind: SourceKind = delegate.kind
    override val name: String = delegate.name
    override val capabilities: SourceCapabilities get() = delegate.capabilities

    /** Delegated; a server that answers (even with an error other than a network one) ends the offline state. */
    override suspend fun ping() {
        try {
            delegate.ping()
        } catch (error: SourceException) {
            if (error.reason != SourceException.Reason.NETWORK) gate.markReachable()
            throw error
        }
        gate.markReachable()
    }

    override suspend fun getAlbumList(type: AlbumListType, size: Int, offset: Int): List<Album> =
        browse({ OfflineHit(it.albumList(type, size, offset)) }) { delegate.getAlbumList(type, size, offset) }

    override suspend fun getAlbum(albumId: String): AlbumDetail =
        browse({ lib -> lib.album(albumId)?.let { OfflineHit(it) } }) { delegate.getAlbum(albumId) }

    override suspend fun getArtists(): List<Artist> =
        browse({ OfflineHit(it.artists) }) { delegate.getArtists() }

    override suspend fun getArtist(artistId: String): ArtistDetail =
        browse({ lib -> lib.artist(artistId)?.let { OfflineHit(it) } }) { delegate.getArtist(artistId) }

    override suspend fun getPlaylists(): List<Playlist> =
        browse({ OfflineHit(emptyList<Playlist>()) }) { delegate.getPlaylists() }

    override suspend fun getPlaylist(playlistId: String): PlaylistDetail =
        browse<PlaylistDetail>({ null }) { delegate.getPlaylist(playlistId) }

    override suspend fun getSong(songId: String): Song? =
        browse({ lib -> lib.song(songId)?.let { OfflineHit(it) } }) { delegate.getSong(songId) }

    override suspend fun getRandomSongs(size: Int): List<Song> =
        browse({ OfflineHit(it.randomSongs(size)) }) { delegate.getRandomSongs(size) }

    override suspend fun getStarred(): Starred =
        browse({ OfflineHit(it.starred()) }) { delegate.getStarred() }

    override suspend fun search(query: String, limit: Int): SearchResult =
        browse({ OfflineHit(it.search(query, limit)) }) { delegate.search(query, limit) }

    override fun streamUrl(songId: String): String = delegate.streamUrl(songId)

    override fun streamUrl(songId: String, quality: StreamQuality): String = delegate.streamUrl(songId, quality)

    override suspend fun getRadioStations(): List<RadioStation> = delegate.getRadioStations()

    override suspend fun fetchArtwork(coverArtId: String, sizePx: Int): ByteArray? =
        delegate.fetchArtwork(coverArtId, sizePx)

    override suspend fun setStarred(target: StarTarget, id: String, starred: Boolean) =
        delegate.setStarred(target, id, starred)

    override suspend fun scrobble(songId: String, submission: Boolean, timeMillis: Long) =
        delegate.scrobble(songId, submission, timeMillis)

    /** Delegated; also lets the next call ask the server at once instead of waiting for the offline cool-down. */
    override fun invalidateCache() {
        delegate.invalidateCache()
        gate.resetCooldown()
    }

    /** One browse call through the gate; the offline answer is derived on [Dispatchers.Default]. */
    private suspend fun <T> browse(answer: (OfflineLibrary) -> OfflineHit<T>?, call: suspend () -> T): T =
        gate.run(
            library = { library() },
            answer = { lib -> withContext(Dispatchers.Default) { answer(lib) } },
            call = call,
        )

    /**
     * The source's offline library, or null when it has no completed download. Waits for the download index first
     * (at most `DownloadsRepository.DEFAULT_LOAD_WAIT_MS`). Never throws (cancellation aside): a broken downloads
     * repository counts as "no downloads".
     */
    private suspend fun library(): OfflineLibrary? {
        val library = try {
            val repository = downloads()
            repository.awaitLoaded()
            val snapshot = repository.downloads.value
            cachedLibrary?.takeIf { it.snapshot === snapshot }?.library
                ?: withContext(Dispatchers.Default) {
                    OfflineLibrary(id, repository.completedSongs(id))
                }.also { cachedLibrary = CachedLibrary(snapshot, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            null
        }
        return library?.takeUnless { it.isEmpty }
    }
}
