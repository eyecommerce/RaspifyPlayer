@file:OptIn(UnstableApi::class)

package com.raspify.player.data.downloads

import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import com.raspify.player.R
import com.raspify.player.artwork.ARTWORK_CACHE_DIR_NAME
import com.raspify.player.artwork.ARTWORK_PINNED_DIR_NAME
import com.raspify.player.artwork.ArtworkUris
import com.raspify.player.artwork.CoverRequest
import com.raspify.player.artwork.artworkCacheFileName
import com.raspify.player.core.MediaIds
import com.raspify.player.core.model.Album
import com.raspify.player.core.model.Song
import com.raspify.player.data.net.NetworkMonitor
import com.raspify.player.data.prefs.SettingsRepository
import com.raspify.player.data.prefs.StreamQuality
import com.raspify.player.data.source.SourceManager
import com.raspify.player.playback.RaspifyDownloadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Where a song's download is. */
enum class DownloadState { QUEUED, DOWNLOADING, COMPLETED, FAILED }

/**
 * One song of the download index (which is also the offline library).
 *
 * @property song the metadata saved with the download (title, artist, album, ids, cover, duration, ReplayGain...).
 * @property state where the download is.
 * @property progress 0..1 while downloading (0 while the length is unknown, e.g. a transcode); 1 when completed.
 * @property bytes bytes downloaded so far (the file size once completed).
 * @property updatedAt last change, epoch milliseconds (NEWEST order of the offline album lists).
 */
data class DownloadedSong(
    val song: Song,
    val state: DownloadState,
    val progress: Float,
    val bytes: Long,
    val updatedAt: Long,
)

/** Space used on the device. */
data class StorageUsage(
    /** Completed and partial downloads. */
    val downloadsBytes: Long = 0L,
    /** The stream cache (recently played songs). */
    val streamCacheBytes: Long = 0L,
)

/**
 * The app's downloads, app-scoped in `AppContainer.downloads`: the Media3 download index is the
 * offline library.
 *
 * How it works:
 *  - the single `DownloadManager` lives in [MediaCache] and runs inside [RaspifyDownloadService]; this repository
 *    listens to it on the main thread, keeps [downloads] current (progress is polled about once a second while
 *    something downloads, because the manager does not report it) and feeds [MediaCache]'s completed keys, which the
 *    playback route reads;
 *  - the constructor does no I/O and does not call [sourcesProvider]; it starts loading the whole index at once (IO),
 *    and [isLoaded] turns true when that first load is in [downloads] (also when it failed: then the map starts empty
 *    and only live changes fill it). Changes reported while the load runs are replayed over it;
 *  - "Scarica solo con Wi-Fi" is applied live through `DownloadManager.setRequirements` (never through a service
 *    start); the manager starts with the Wi-Fi-only requirement, the safe default;
 *  - actions are fire-and-forget and callable from any thread. They update [downloads] at once (optimistically) and
 *    hand the work to the manager on the main thread, then start the download service (in the foreground) only when
 *    the network meets the requirements and Android allows it (a start refused in the background is ignored: queued
 *    downloads are resumed when the requirements are met or the app comes to the foreground, see
 *    [resumePendingDownloads]); a service is never left running while it waits for Wi-Fi;
 *  - covers of completed songs are pinned ([PinnedArtworkStore]) at `ArtworkUris.SIZE_THUMB` and `SIZE_LARGE`, and
 *    unpinned with the last download that uses them.
 *
 * The queries ([stateOf], [completedSongs], [completedAlbums], [isCompleted]) read an in-memory snapshot: no I/O, safe
 * on any thread (the player's loader threads and `OfflineAwareSource` call them). Keys are [keyOf]
 * (`MediaIds.cacheKey`), the same as the `DownloadRequest` id and custom cache key.
 *
 * @param context any context (the application context is kept).
 * @param cache the media caches (download manager, download cache, database provider).
 * @param settings Wi-Fi only, download quality.
 * @param network connectivity (covers are only fetched while online).
 * @param sourcesProvider the sources, to build download URLs (`MusicSource.streamUrl(songId, quality)`) and fetch covers.
 * @param scope app scope for background work and the state flows.
 */
class DownloadsRepository(
    context: Context,
    private val cache: MediaCache,
    private val settings: SettingsRepository,
    private val network: NetworkMonitor,
    private val sourcesProvider: () -> SourceManager,
    private val scope: CoroutineScope,
) {
    private val appContext: Context = context.applicationContext

    private val downloadsState = MutableStateFlow<Map<String, DownloadedSong>>(emptyMap())
    private val usageState = MutableStateFlow(StorageUsage())

    /** False until the first index load has been published (see the class KDoc). */
    private val loadedState = MutableStateFlow(false)

    /**
     * True once the download index has been read into [downloads] for the first time (false only during that first
     * load after a process start). Queries answered before that see an empty snapshot.
     */
    val isLoaded: StateFlow<Boolean> = loadedState.asStateFlow()

    /**
     * Suspends until [isLoaded] or until [timeoutMs] passes; returns [isLoaded]'s value. Main-safe, never throws
     * (cancellation aside). `OfflineAwareSource` calls it before answering from the downloads.
     */
    suspend fun awaitLoaded(timeoutMs: Long = DEFAULT_LOAD_WAIT_MS): Boolean =
        withTimeoutOrNull(timeoutMs) { loadedState.first { it } } ?: loadedState.value

    /** Every download (queued, running, completed, failed) by [keyOf]. Empty until the index is loaded. */
    val downloads: StateFlow<Map<String, DownloadedSong>> = downloadsState.asStateFlow()

    /** Space used by downloads and by the stream cache, refreshed off the main thread while someone watches it. */
    val usage: StateFlow<StorageUsage> = usageState.asStateFlow()

    private val notMetState = MutableStateFlow(0)

    /**
     * The download manager's requirements that are not met right now (`Requirements` flags, 0 = downloads may run).
     * Media3 counts a network only when Android validated its internet access, so on a Wi-Fi without internet (a
     * LAN-only server, an ISP outage) the network flags stay set although streaming from the LAN works: the UI says
     * so instead of showing downloads that never start. 0 until the manager reported its state.
     */
    val notMetRequirements: StateFlow<Int> = notMetState.asStateFlow()

    /**
     * The download manager (the same instance [RaspifyDownloadService] runs). Main thread only: it is created on the
     * main looper.
     */
    @get:MainThread
    val downloadManager: DownloadManager get() = cache.downloadManager

    // ---- State: every field below is touched only on [serial], one change at a time, in order.

    /** One change at a time, in submission order (a single-threaded view of the default pool). */
    private val serial = Dispatchers.Default.limitedParallelism(1)

    private val entries = HashMap<String, DownloadedSong>()

    /** Optimistic QUEUED entries not yet confirmed by the manager, with what they replaced (to revert a failure). */
    private val optimistic = HashMap<String, DownloadedSong?>()

    private var loaded = false
    private val pendingBeforeLoad = ArrayList<Change>()

    // ---- Covers, usage, polling.

    /** Pins run one at a time on IO, in order (a sweep never races a pin). */
    private val pinDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val pins: PinnedArtworkStore by lazy { PinnedArtworkStore(File(appContext.filesDir, ARTWORK_PINNED_DIR_NAME)) }
    private val artworkCacheDir: File by lazy { File(appContext.cacheDir, ARTWORK_CACHE_DIR_NAME) }

    private val usageRequests = Channel<Unit>(Channel.CONFLATED)

    /** Main thread only. */
    private var pollJob: Job? = null

    @Volatile
    private var derived = Derived(emptyMap())

    private val unknownAlbum: String by lazy { appContext.getString(R.string.downloadservice_unknown_album) }

    private val managerListener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) {
            if (downloadManager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING }) startPolling()
        }

        override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
            post(Change.Upsert(listOf(download)))
            if (download.state == Download.STATE_DOWNLOADING) startPolling()
            if (download.isTerminalState) requestUsageRefresh()
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            post(Change.Removed(download))
            requestUsageRefresh()
        }

        /**
         * The network now meets the requirements (Wi-Fi arrived): start the service for the waiting downloads. Media3
         * only restarts a service it has already run in this process, and it never fires "waiting changed" while the
         * manager is still paused (before the first service start), so this is the path that covers both. A start
         * refused in the background is ignored; the next ON_START picks the downloads up.
         */
        override fun onRequirementsStateChanged(
            downloadManager: DownloadManager,
            requirements: Requirements,
            notMetRequirements: Int,
        ) {
            notMetState.value = notMetRequirements
            if (notMetRequirements == 0) resumePendingDownloads()
        }
    }

    /** Queues [songs] for download at the "Qualità download" setting (local songs and radio are ignored). */
    fun download(songs: List<Song>) {
        val current = downloadsState.value
        val wanted = songs
            .filter(::isDownloadableSong)
            .distinctBy { keyOf(it.sourceId, it.id) }
            .filter { song ->
                val state = current[keyOf(song.sourceId, song.id)]?.state
                state == null || state == DownloadState.FAILED
            }
        if (wanted.isEmpty()) return
        post(Change.Queued(wanted, System.currentTimeMillis()))
        scope.launch(Dispatchers.IO) { submitDownloads(wanted) }
    }

    /** Removes the downloads of [songs] (and their pinned covers when no other download uses them). */
    fun remove(songs: List<Song>) {
        val targets = songs.filter(::isDownloadableSong).distinctBy { keyOf(it.sourceId, it.id) }
        if (targets.isEmpty()) return
        // Playback must stop routing to the download cache right away, before the manager deletes the data.
        targets.forEach { cache.setCompleted(keyOf(it.sourceId, it.id), false) }
        post(Change.Remove(targets))
        onManager { manager -> targets.forEach { manager.removeDownload(keyOf(it.sourceId, it.id)) } }
    }

    /** "Rimuovi tutti i download" (also removes every pinned cover). */
    fun removeAll() {
        cache.clearCompleted()
        post(Change.Clear)
        onManager { manager -> manager.removeAllDownloads() }
    }

    /** "Svuota cache": empties the stream cache (downloads are kept). */
    fun clearStreamCache() {
        scope.launch(Dispatchers.IO) {
            try {
                cache.clearStreamCache()
            } catch (e: RuntimeException) {
                // The cache could not be opened: nothing to clear.
            }
            requestUsageRefresh()
        }
    }

    /** The download state of a song, or null when it is not in the index. */
    fun stateOf(sourceId: String, songId: String): DownloadState? = downloadsState.value[keyOf(sourceId, songId)]?.state

    /** True when the song is completely downloaded (playable offline). */
    fun isCompleted(sourceId: String, songId: String): Boolean = stateOf(sourceId, songId) == DownloadState.COMPLETED

    /** The completed songs of [sourceId], most recently downloaded first. */
    fun completedSongs(sourceId: String): List<Song> = derived().completedSongs(sourceId)

    /** The albums of [sourceId]'s completed songs (as many songs as are downloaded), most recently downloaded first. */
    fun completedAlbums(sourceId: String): List<Album> = derived().completedAlbums(sourceId, unknownAlbum)

    /**
     * Starts the download service when downloads are waiting and the network meets the requirements, so they run
     * again after the process was restarted (Android 12+ never lets the scheduler start it from the background).
     * Called when the app comes to the foreground, after the first index load and when the requirements become met;
     * a refused start is ignored (see [startDownloadService]).
     */
    @MainThread
    fun resumePendingDownloads() {
        val pending = downloadsState.value.values.any {
            it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING
        }
        if (pending) startDownloadService()
    }

    // ---------------------------------------------------------------------------------------------------------
    // Actions

    private suspend fun submitDownloads(songs: List<Song>) {
        val quality = try {
            settings.current().downloadQuality
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            StreamQuality()
        }
        val sources = sourcesProvider()
        val plans = ArrayList<Pair<DownloadRequest, DownloadSubmit>>(songs.size)
        val dropped = ArrayList<String>()
        for (song in songs) {
            val key = keyOf(song.sourceId, song.id)
            val url = try {
                sources.require(song.sourceId).streamUrl(song.id, quality)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (url == null || !isHttpUrl(url)) {
                dropped += key
                continue
            }
            val existing = try {
                cache.downloadIndex.getDownload(key)
            } catch (e: Exception) {
                null
            }
            val existingUrl = existing?.request?.uri?.toString()
            when (val mode = downloadSubmitFor(existing?.state, existingUrl, url)) {
                DownloadSubmit.SKIP -> dropped += key
                DownloadSubmit.RESUME -> plans += buildRequest(song, existingUrl ?: url) to mode
                DownloadSubmit.NEW, DownloadSubmit.RESTART -> plans += buildRequest(song, url) to mode
            }
        }
        if (dropped.isNotEmpty()) post(Change.Revert(dropped))
        if (plans.isEmpty()) return
        withContext(Dispatchers.Main) {
            val manager = try {
                cache.downloadManager
            } catch (e: RuntimeException) {
                post(Change.Revert(plans.map { it.first.id }))
                return@withContext
            }
            for ((request, mode) in plans) {
                try {
                    if (mode == DownloadSubmit.RESTART) manager.removeDownload(request.id)
                    manager.addDownload(request)
                } catch (e: RuntimeException) {
                    post(Change.Revert(listOf(request.id)))
                }
            }
            // The manager only runs downloads inside the service (it starts paused): start it while the user is here.
            startDownloadService()
        }
    }

    /** A request whose id and cache key are the song's key, whose URI is fixed now and whose data is the song. */
    private fun buildRequest(song: Song, url: String): DownloadRequest {
        val key = keyOf(song.sourceId, song.id)
        return DownloadRequest.Builder(key, Uri.parse(url))
            .setCustomCacheKey(key)
            .setData(DownloadSongCodec.encode(song))
            .build()
    }

    /**
     * Starts the download service, in the foreground, if the network meets the download requirements and Android
     * allows the start now (the app is in the foreground); never throws. Main thread (the manager's looper).
     *
     * The service is never started while the downloads wait for their requirements (e.g. "Scarica solo con Wi-Fi" on
     * mobile data). Such a service would never enter the foreground nor stop itself (no scheduler from Android 12 on),
     * and when Wi-Fi arrived later, with the app in the background, its first download would call `startForeground`
     * from the background: `ForegroundServiceStartNotAllowedException` on the main thread, a crash that also stops
     * the music. Waiting downloads are started by [resumePendingDownloads] instead, when the requirements are met
     * (the manager listener) or the app comes to the foreground.
     *
     * `DownloadService.startForeground` (not `start`) makes Media3 post its notification at once, while the start is
     * allowed; later updates only re-post it. It also brings into the foreground a service that is already running.
     */
    @MainThread
    private fun startDownloadService() {
        try {
            if (cache.downloadManager.notMetRequirements != 0) return
            DownloadService.startForeground(appContext, RaspifyDownloadService::class.java)
        } catch (e: RuntimeException) {
            // Start refused in the background (ForegroundServiceStartNotAllowedException and friends), or no manager:
            // downloads stay queued and resume when the requirements are met again or the app is next in front.
        }
    }

    /** Runs [block] on the main thread with the manager; a manager that cannot be created is ignored. */
    private fun onManager(block: (DownloadManager) -> Unit) {
        scope.launch(Dispatchers.Main.immediate) {
            try {
                block(cache.downloadManager)
            } catch (e: RuntimeException) {
                // Nothing to act on.
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // State

    private sealed interface Change {
        /** The manager reported these downloads (a change or a progress poll). */
        class Upsert(val downloads: List<Download>) : Change

        /** The manager removed a download. */
        class Removed(val download: Download) : Change

        /** The user asked to download [songs]: shown as QUEUED until the manager confirms. */
        class Queued(val songs: List<Song>, val at: Long) : Change

        /** Optimistic entries whose request could not be made: back to what they were. */
        class Revert(val keys: List<String>) : Change

        /** The user removed [songs]. */
        class Remove(val songs: List<Song>) : Change

        /** The user removed every download. */
        data object Clear : Change
    }

    /** What a change asks for once it is published: covers to pin, covers that may be unused now. */
    private class Effects {
        val pin = ArrayList<Song>()
        val unpin = ArrayList<Song>()
        var clearPins = false
    }

    private fun post(change: Change) {
        scope.launch(serial) { apply(change) }
    }

    private fun apply(change: Change) {
        if (!loaded) {
            pendingBeforeLoad += change
            return
        }
        val effects = Effects()
        mutate(change, effects)
        publish()
        runEffects(effects)
    }

    private fun mutate(change: Change, effects: Effects) {
        when (change) {
            is Change.Upsert -> change.downloads.forEach { upsert(it, effects) }
            is Change.Removed -> {
                val key = change.download.request.id
                val previous = entries.remove(key)
                optimistic.remove(key)
                cache.setCompleted(key, false)
                (previous?.song ?: DownloadSongCodec.decode(change.download.request.data))?.let { effects.unpin += it }
            }
            is Change.Queued -> change.songs.forEach { song ->
                val key = keyOf(song.sourceId, song.id)
                val previous = entries[key]
                if (previous == null || previous.state == DownloadState.FAILED) {
                    optimistic[key] = previous
                    entries[key] = DownloadedSong(song, DownloadState.QUEUED, 0f, previous?.bytes ?: 0L, change.at)
                }
            }
            is Change.Revert -> change.keys.forEach { key ->
                if (optimistic.containsKey(key)) {
                    val previous = optimistic.remove(key)
                    if (previous == null) entries.remove(key) else entries[key] = previous
                }
            }
            is Change.Remove -> change.songs.forEach { song ->
                val key = keyOf(song.sourceId, song.id)
                val previous = entries.remove(key)
                optimistic.remove(key)
                cache.setCompleted(key, false)
                effects.unpin += previous?.song ?: song
            }
            Change.Clear -> {
                entries.clear()
                optimistic.clear()
                cache.clearCompleted()
                effects.clearPins = true
            }
        }
    }

    private fun upsert(download: Download, effects: Effects) {
        val key = download.request.id
        optimistic.remove(key)
        val previous = entries[key]
        val state = downloadStateOf(download.state)
        if (state == null) {
            // REMOVING (or a state this app does not know): the entry leaves the map until the manager says more.
            entries.remove(key)
            cache.setCompleted(key, false)
            return
        }
        val song = previous?.song
            ?: DownloadSongCodec.decode(download.request.data)?.takeIf { keyOf(it.sourceId, it.id) == key }
            ?: return // Not one of ours, or unreadable data: skip it, never crash.
        entries[key] = DownloadedSong(
            song = song,
            state = state,
            progress = downloadProgressOf(state, download.percentDownloaded),
            bytes = download.bytesDownloaded.coerceAtLeast(0L),
            updatedAt = download.updateTimeMs,
        )
        cache.setCompleted(key, state == DownloadState.COMPLETED)
        if (state == DownloadState.COMPLETED && previous?.state != DownloadState.COMPLETED) effects.pin += song
    }

    private fun publish() {
        downloadsState.value = HashMap(entries)
    }

    private fun runEffects(effects: Effects) {
        if (effects.clearPins) launchPinWork { pins.clear() }
        effects.unpin.forEach { song -> launchPinWork { unpinIfUnused(song) } }
        effects.pin.forEach { song -> launchPinWork { ensurePinned(song) } }
    }

    /** Runs cover work on [pinDispatcher]; a failure (full storage, a security exception) only loses that pin. */
    private fun launchPinWork(block: suspend () -> Unit) {
        scope.launch(pinDispatcher) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best effort: the provider falls back to its cache, and the next start repairs missing pins.
            }
        }
    }

    /** The first full read of the index, then the changes reported meanwhile, then everything that depends on it. */
    private suspend fun loadIndex() {
        val stored: List<Download>? = withContext(Dispatchers.IO) { readIndex() }
        withContext(serial) {
            val ignored = Effects()
            stored?.forEach { upsert(it, ignored) }
            loaded = true
            val effects = Effects()
            pendingBeforeLoad.forEach { mutate(it, effects) }
            pendingBeforeLoad.clear()
            if (stored != null) {
                cache.setCompletedKeys(entries.filterValues { it.state == DownloadState.COMPLETED }.keys)
            }
            publish()
            runEffects(effects)
        }
        loadedState.value = true
        requestUsageRefresh()
        if (stored != null) launchPinWork { maintainPins() }
        withContext(Dispatchers.Main) {
            try {
                if (cache.downloadManager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING }) startPolling()
                if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    resumePendingDownloads()
                }
            } catch (e: RuntimeException) {
                // No manager or no process lifecycle: the next action starts things again.
            }
        }
    }

    /** Every download in the index; null when the index cannot be read (DatabaseIOException, corrupt data...). */
    private fun readIndex(): List<Download>? = try {
        cache.downloadIndex.getDownloads().use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.download) }
        }
    } catch (e: Exception) {
        null
    }

    /** Polls the manager about once a second while something downloads (it does not report progress). Main only. */
    @MainThread
    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(Dispatchers.Main) {
            while (true) {
                delay(PROGRESS_POLL_MS)
                val current = try {
                    cache.downloadManager.currentDownloads
                } catch (e: RuntimeException) {
                    break
                }
                if (current.isNotEmpty()) post(Change.Upsert(current.toList()))
                if (current.none { it.state == Download.STATE_DOWNLOADING }) break
            }
            requestUsageRefresh()
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Covers

    /** Pins [song]'s cover at both sizes if it is still downloaded: from the artwork cache, else from the source. */
    private suspend fun ensurePinned(song: Song) {
        val coverArtId = song.coverArtId?.takeIf { it.isNotEmpty() } ?: return
        for (size in PIN_SIZES) {
            if (pins.isPinned(song.sourceId, coverArtId, size)) continue
            if (downloadsState.value[keyOf(song.sourceId, song.id)]?.state != DownloadState.COMPLETED) return
            val bytes = cachedCover(song.sourceId, coverArtId, size)
                ?: fetchCover(song.sourceId, coverArtId, size)
                ?: continue
            pins.pin(song.sourceId, coverArtId, size, bytes)
        }
    }

    /** Unpins [song]'s cover unless another download (any state) of the same source still uses it. */
    private fun unpinIfUnused(song: Song) {
        val coverArtId = song.coverArtId?.takeIf { it.isNotEmpty() } ?: return
        val used = downloadsState.value.values.any {
            it.song.sourceId == song.sourceId && it.song.coverArtId == coverArtId
        }
        if (!used) pins.unpin(song.sourceId, coverArtId)
    }

    /** After the first load: drop pins nobody uses any more, then pin what completed downloads are missing. */
    private suspend fun maintainPins() {
        val snapshot = downloadsState.value.values
        val keep = snapshot.mapNotNullTo(HashSet<String>()) { entry ->
            entry.song.coverArtId?.takeIf { it.isNotEmpty() }?.let { pinnedCoverPrefix(entry.song.sourceId, it) }
        }
        pins.retainOnly(keep)
        snapshot.asSequence()
            .filter { it.state == DownloadState.COMPLETED && !it.song.coverArtId.isNullOrEmpty() }
            .map { it.song }
            .distinctBy { it.sourceId to it.coverArtId }
            .forEach { ensurePinned(it) }
    }

    private fun cachedCover(sourceId: String, coverArtId: String, size: Int): ByteArray? {
        val file = File(artworkCacheDir, artworkCacheFileName(CoverRequest(sourceId, coverArtId, size)))
        return try {
            if (file.isFile && file.length() > 0L) file.readBytes() else null
        } catch (e: Exception) {
            null // Trimmed meanwhile, or unreadable.
        }
    }

    private suspend fun fetchCover(sourceId: String, coverArtId: String, size: Int): ByteArray? {
        if (!network.isOnline.value) return null
        return try {
            withTimeoutOrNull(COVER_FETCH_TIMEOUT_MS) {
                sourcesProvider().require(sourceId).fetchArtwork(coverArtId, size)
            }?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // Offline, server gone, no artwork: the provider falls back to its cache and placeholders.
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Usage

    private fun requestUsageRefresh() {
        usageRequests.trySend(Unit)
    }

    /** Refreshes [usage] on request, and every few seconds while someone collects it. */
    private suspend fun runUsageLoop() {
        while (true) {
            if (usageState.subscriptionCount.value > 0) {
                withTimeoutOrNull(USAGE_REFRESH_MS) { usageRequests.receive() }
            } else {
                usageRequests.receive()
            }
            try {
                usageState.value = StorageUsage(
                    downloadsBytes = cache.downloadCacheBytes().coerceAtLeast(0L),
                    streamCacheBytes = cache.streamCacheBytes().coerceAtLeast(0L),
                )
            } catch (e: RuntimeException) {
                // A cache that cannot be opened: keep the last value.
            }
            delay(USAGE_DEBOUNCE_MS)
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Derived lists, computed once per snapshot.

    private fun derived(): Derived {
        val snapshot = downloadsState.value
        val current = derived
        if (current.snapshot === snapshot) return current
        return Derived(snapshot).also { derived = it }
    }

    private class Derived(val snapshot: Map<String, DownloadedSong>) {
        private val songs = HashMap<String, List<Song>>()
        private val albums = HashMap<String, List<Album>>()

        @Synchronized
        fun completedSongs(sourceId: String): List<Song> =
            songs.getOrPut(sourceId) { completedSongsOf(snapshot.values, sourceId) }

        @Synchronized
        fun completedAlbums(sourceId: String, unknownAlbum: String): List<Album> =
            albums.getOrPut(sourceId) { downloadedAlbumsOf(snapshot.values, sourceId, unknownAlbum) }
    }

    companion object {
        /** How long [awaitLoaded] waits by default. */
        const val DEFAULT_LOAD_WAIT_MS = 2_000L

        private const val PROGRESS_POLL_MS = 1_000L
        private const val USAGE_REFRESH_MS = 5_000L
        private const val USAGE_DEBOUNCE_MS = 500L
        private const val COVER_FETCH_TIMEOUT_MS = 20_000L
        private val PIN_SIZES = intArrayOf(ArtworkUris.SIZE_THUMB, ArtworkUris.SIZE_LARGE)

        /** The download id, cache key and [downloads] key of a song. */
        fun keyOf(sourceId: String, songId: String): String = MediaIds.cacheKey(sourceId, songId)
    }

    // Last, so every property above is initialized before this code runs (it may run synchronously on main).
    init {
        scope.launch(Dispatchers.Main.immediate) {
            try {
                cache.downloadManager.addListener(managerListener)
                notMetState.value = cache.downloadManager.notMetRequirements
            } catch (e: RuntimeException) {
                // No download manager (caches unusable): the index still loads, actions do nothing.
            }
            try {
                ProcessLifecycleOwner.get().lifecycle.addObserver(
                    LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_START) resumePendingDownloads()
                    },
                )
            } catch (e: RuntimeException) {
                // Process lifecycle unavailable: downloads resume on the next user action instead.
            }
            launch(Dispatchers.IO) { loadIndex() }
        }
        scope.launch {
            settings.flow
                .map { it.downloadWifiOnly }
                .distinctUntilChanged()
                .collect { wifiOnly ->
                    withContext(Dispatchers.Main) {
                        try {
                            cache.downloadManager.setRequirements(Requirements(downloadRequirementsFor(wifiOnly)))
                            notMetState.value = cache.downloadManager.notMetRequirements
                        } catch (e: RuntimeException) {
                            // No manager: nothing to apply.
                        }
                    }
                }
        }
        scope.launch {
            usageState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collect { watched -> if (watched) requestUsageRefresh() }
        }
        scope.launch(Dispatchers.IO) { runUsageLoop() }
    }
}
