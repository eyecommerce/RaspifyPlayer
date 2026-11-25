@file:OptIn(UnstableApi::class)

package com.raspify.player.data.downloads

import android.content.Context
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.annotation.WorkerThread
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import com.raspify.player.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The app's media caches, app-scoped in `AppContainer.mediaCache`:
 *  - `downloadCache` (`filesDir/media/downloads`, never evicted), owned by the [downloadManager];
 *  - `streamCache` (`cacheDir/media/stream`, least recently used first, limited to
 *    [com.raspify.player.data.prefs.AppSettings.streamCacheMb], applied live: see [StreamCacheEvictor]);
 *  both on one `StandaloneDatabaseProvider`, plus the data sources the player reads through
 *  ([playbackDataSourceFactory]) and the single [downloadManager].
 *
 * Every Media3 object exists once per process (a second `SimpleCache` on the same folder throws), created lazily on
 * first use. Constructing them does no disk I/O and may happen on the main thread (the download service asks for the
 * manager there), but **`Cache` methods and download-index reads never run on the main thread**: they block on the
 * cache's initial scan or on SQLite.
 *
 * It also keeps the in-memory set of COMPLETED download keys, fed by `DownloadsRepository`, which the playback route
 * reads on loader threads ([isDownloadCompleted]).
 *
 * @param context any context (the application context is kept).
 * @param settings the stream cache size.
 * @param http the app's OkHttp client, for the download data sources.
 */
class MediaCache(
    context: Context,
    private val settings: SettingsRepository,
    private val http: OkHttpClient,
) {
    private val appContext: Context = context.applicationContext

    /** Background work of the caches themselves (applying a new stream cache size). Lives as long as the process. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val completedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var completedKeysLoaded = false

    /** The one database of the caches and of the download index (`exoplayer_internal.db`). */
    internal val databaseProvider: DatabaseProvider get() = MediaCacheStore.databaseProvider(appContext)

    /** Downloaded songs, keyed `"<sourceId>/<songId>"`. Never evicted. Its methods: off the main thread only. */
    internal val downloadCache: Cache get() = MediaCacheStore.downloadCache(appContext)

    /** Recently played songs, keyed `"<sourceId>/<songId>#<qualityTag>"`. Its methods: off the main thread only. */
    internal val streamCache: Cache get() = MediaCacheStore.streamCache(appContext)

    /** The download index, shared with [downloadManager]. Reads hit SQLite: off the main thread only. */
    internal val downloadIndex: DefaultDownloadIndex get() = MediaCacheStore.downloadIndex(appContext)

    /**
     * The app's only download manager. Create and use it on the main thread (its application looper): it starts with
     * `Requirements.NETWORK_UNMETERED`, the safe default; `DownloadsRepository` relaxes it to `NETWORK` when "Scarica
     * solo con Wi-Fi" is off. Downloads read the network through their own cache source (download cache + OkHttp on
     * the app client) with the request's quality-free key, and the URI fixed at request time, so a resumed download
     * never mixes encodings.
     */
    @get:MainThread
    internal val downloadManager: DownloadManager by lazy {
        val downloads = CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
        DownloadManager(appContext, downloadIndex, DefaultDownloaderFactory(downloads, Runnable::run)).apply {
            setRequirements(Requirements(Requirements.NETWORK_UNMETERED))
            maxParallelDownloads = MAX_PARALLEL_DOWNLOADS
        }
    }

    init {
        // The stream cache limit follows the setting at once; trimming takes the cache's lock, so it runs here on IO.
        scope.launch {
            settings.flow
                .map { it.streamCacheMb.toLong() * BYTES_PER_MB }
                .distinctUntilChanged()
                .collect { bytes ->
                    try {
                        MediaCacheStore.streamEvictor.setMaxBytes(bytes)
                    } catch (e: RuntimeException) {
                        // A broken cache must not end the collector: the next change tries again.
                    }
                }
        }
    }

    /**
     * The http(s) data source factory the player uses (PlaybackService wraps it in a `DefaultDataSource.Factory`,
     * which handles `content://` and `android.resource://` itself, so local files are never cached). Each data
     * source chooses its route on its first `open()` and keeps it:
     *  1. a key whose download is COMPLETED: the download cache only, no upstream, no writes;
     *  2. any other key: [requalify] first, then the stream cache under `"<key>#<qualityTag>"`, then [upstream]
     *     (or, when [preferCachedCopy] and that entry is incomplete, a complete entry at another quality, read only);
     *  3. no key (radio, HLS segments): [requalify] (a no-op for non-stream URLs) straight to [upstream].
     *
     * Called on the main thread; it opens no cache (they open on the first `open()`, on a loader thread).
     *
     * @param upstream the stream OkHttp data sources (8 s connect timeout).
     * @param requalify moves a server stream URL to the stream quality in force (`SourceManager.withCurrentQuality`);
     *   runs on the loader thread, no I/O. It runs before any stream-cache lookup.
     * @param preferCachedCopy true when a song whose wanted quality is not completely in the stream cache should be
     *   read from a complete stream-cache copy at another quality, if there is one (no network, or mobile data: a song
     *   cached at home on Wi-Fi still plays offline). Asked on the loader thread once per song; no I/O. Default: never.
     */
    fun playbackDataSourceFactory(
        upstream: DataSource.Factory,
        requalify: (String) -> String,
        preferCachedCopy: () -> Boolean = { false },
    ): DataSource.Factory =
        PlaybackDataSourceFactory(
            upstream = upstream,
            requalify = requalify,
            isDownloaded = ::isDownloadCompleted,
            downloadCache = { downloadCache },
            streamCache = { streamCache },
            preferCachedCopy = preferCachedCopy,
        )

    /**
     * True when [key]'s download is COMPLETED. Answers from memory once the index was loaded; before that it reads
     * the index (blocking, SQLite), so a cold start offline still plays downloaded songs. Loader threads only.
     */
    @WorkerThread
    internal fun isDownloadCompleted(key: String): Boolean = downloadIsCompleted(
        key = key,
        indexLoaded = completedKeysLoaded,
        completedKeys = completedKeys,
        readIndex = { downloadIndex.getDownload(it)?.state == Download.STATE_COMPLETED },
    )

    /** Replaces the completed keys with the result of a full index load. Any thread. */
    internal fun setCompletedKeys(keys: Collection<String>) {
        completedKeys.retainAll(keys.toSet())
        completedKeys.addAll(keys)
        completedKeysLoaded = true
    }

    /** Marks one key as completed or not (download finished, removed). Any thread. */
    internal fun setCompleted(key: String, completed: Boolean) {
        if (completed) completedKeys.add(key) else completedKeys.remove(key)
    }

    /** Forgets every completed key ("Rimuovi tutti i download"). Any thread. */
    internal fun clearCompleted() {
        completedKeys.clear()
    }

    /** Bytes used by the download cache. Blocking: off the main thread. */
    @WorkerThread
    internal fun downloadCacheBytes(): Long = downloadCache.cacheSpace

    /** Bytes used by the stream cache. Blocking: off the main thread. */
    @WorkerThread
    internal fun streamCacheBytes(): Long = streamCache.cacheSpace

    /**
     * Empties the stream cache ("Svuota cache"); downloads are untouched. A song playing right now keeps playing:
     * Media3 keeps the entry of a span that is being written. Blocking: off the main thread.
     */
    @WorkerThread
    internal fun clearStreamCache() {
        val cache = streamCache
        for (key in cache.keys) {
            try {
                cache.removeResource(key)
            } catch (e: RuntimeException) {
                // Keep going: the other entries can still be removed.
            }
        }
    }

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
        const val MAX_PARALLEL_DOWNLOADS = 2
    }
}

/**
 * The process-wide Media3 cache objects: exactly one database provider, one download index and one `SimpleCache` per
 * folder, whatever creates them first (the service on the main thread, a loader thread, the repository on IO).
 * Never released: a `SimpleCache` must live as long as the process.
 */
private object MediaCacheStore {
    private const val DOWNLOADS_DIR = "media/downloads"
    private const val STREAM_DIR = "media/stream"

    /** The stream cache's evictor exists before the cache, so the size setting can be applied at any time. */
    val streamEvictor = StreamCacheEvictor()

    private var database: StandaloneDatabaseProvider? = null
    private var index: DefaultDownloadIndex? = null
    private var downloads: SimpleCache? = null
    private var stream: SimpleCache? = null

    @Synchronized
    fun databaseProvider(context: Context): StandaloneDatabaseProvider =
        database ?: StandaloneDatabaseProvider(context.applicationContext).also { database = it }

    @Synchronized
    fun downloadIndex(context: Context): DefaultDownloadIndex =
        index ?: DefaultDownloadIndex(databaseProvider(context)).also { index = it }

    @Synchronized
    fun downloadCache(context: Context): SimpleCache = downloads ?: SimpleCache(
        File(context.applicationContext.filesDir, DOWNLOADS_DIR),
        NoOpCacheEvictor(),
        databaseProvider(context),
    ).also { downloads = it }

    @Synchronized
    fun streamCache(context: Context): SimpleCache = stream ?: SimpleCache(
        File(context.applicationContext.cacheDir, STREAM_DIR),
        streamEvictor,
        databaseProvider(context),
    ).also {
        stream = it
        streamEvictor.attach(it)
    }
}
