@file:OptIn(UnstableApi::class)

package com.raspify.player.data.downloads

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.raspify.player.playback.StreamQualityDataSourceFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.Locale

/*
 * The player's http(s) data sources: which cache, if any, a song is read through.
 *
 * Hard rule: never stitch two encodings into one cache entry. A CacheDataSource fills the holes of a partly cached
 * entry from its upstream, so an entry must only ever be fed by one encoding:
 *  - a song whose download is COMPLETED is read only from the download cache, with no upstream at all;
 *  - any other song with a cache key goes through the quality resolver first, then a stream-cache entry whose key
 *    carries the resolved quality ("<key>#<qualityTag>"), then the network; offline or on mobile data a COMPLETE
 *    entry of the song at another quality may be read instead, read only (chooseStreamCacheKey);
 *  - a spec without a key (radio, HLS segments, anything else) goes straight to the network, never cached.
 */

/** How one data source reads its song. Chosen on the first `open()` and kept for the life of the data source. */
internal enum class PlaybackRoute {
    /** Completely downloaded: the download cache only (read-only, no network). */
    DOWNLOADED,

    /** A remote song: quality resolver, then the stream cache keyed by quality, then the network. */
    STREAM_CACHE,

    /** No cache key: the network only (the quality resolver is a no-op for non-stream URLs). */
    NETWORK,
}

/** The route of a spec with cache key [key]; [isDownloaded] answers whether that key's download is COMPLETED. */
internal fun choosePlaybackRoute(key: String?, isDownloaded: (String) -> Boolean): PlaybackRoute = when {
    key.isNullOrEmpty() -> PlaybackRoute.NETWORK
    isDownloaded(key) -> PlaybackRoute.DOWNLOADED
    else -> PlaybackRoute.STREAM_CACHE
}

/**
 * Whether [key] is completely downloaded. Once the download index has been loaded ([indexLoaded]) the in-memory
 * [completedKeys] are authoritative; before that (a cold start, e.g. Android Auto resuming offline) the index itself is
 * asked through [readIndex], whose null or exception means "not completed". Never throws.
 */
internal fun downloadIsCompleted(
    key: String,
    indexLoaded: Boolean,
    completedKeys: Set<String>,
    readIndex: (String) -> Boolean?,
): Boolean {
    if (key in completedKeys) return true
    if (indexLoaded) return false
    return try {
        readIndex(key) == true
    } catch (e: Exception) {
        false
    }
}

/** The quality tag of a raw (untouched) stream: no `format` and no `maxBitRate`, or `format=raw`. */
internal const val QUALITY_TAG_RAW = "raw"

/**
 * The quality a stream URL asks for, as a cache-key suffix: from its `format` and `maxBitRate` query parameters, e.g.
 * `raw` (neither, or `format=raw`), `mp3` (format only), `mp3-320`, `auto-192` (a bitrate limit with the server's
 * default format). Lowercase; characters other than letters and digits in the format become `_`. Anything that is not
 * a parseable http(s) URL is `raw`.
 */
internal fun streamQualityTag(url: String): String {
    val parsed = url.toHttpUrlOrNull() ?: return QUALITY_TAG_RAW
    val format = parsed.queryParameter("format")
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }
        ?.joinToString("")
        ?.takeIf { it.isNotEmpty() }
    val maxBitRate = parsed.queryParameter("maxBitRate")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    return when {
        format == QUALITY_TAG_RAW -> QUALITY_TAG_RAW
        format == null && maxBitRate == null -> QUALITY_TAG_RAW
        maxBitRate == null -> format!!
        else -> "${format ?: "auto"}-$maxBitRate"
    }
}

/** The stream-cache key of a song: its quality-agnostic [key] plus the quality of the URL actually requested. */
internal fun streamCacheKey(key: String, resolvedUrl: String): String = "$key#${streamQualityTag(resolvedUrl)}"

/** What may follow `"<key>#"` in a stream-cache key: a quality tag ([streamQualityTag]). */
private val QUALITY_TAG_PATTERN = Regex("[a-z0-9_-]+")

/** The stream-cache entry one data source reads: [key], and whether it is a complete copy at another quality. */
internal data class StreamCacheChoice(val key: String, val alternate: Boolean)

/**
 * Which stream-cache entry a song is read from. Normally [primary] (`"<base>#<tag of the resolved URL>"`). When
 * [preferCachedCopy] (no network, or mobile data) and [primary] is not completely cached, a **complete** entry of the
 * same song at another quality (`"<base>#<other tag>"`, `raw` first, then by name) is read instead: a song cached at
 * home on Wi-Fi (`#raw`) then plays offline or in the car, where the mobile quality would ask for `#mp3-128` and
 * miss. A partial entry at another quality is never chosen (its holes would have to be filled from a different
 * encoding). [isComplete] and [keys] read the cache; anything they throw means "[primary]". Never throws.
 */
internal fun chooseStreamCacheKey(
    base: String,
    primary: String,
    preferCachedCopy: Boolean,
    isComplete: (String) -> Boolean,
    keys: () -> Collection<String>,
): StreamCacheChoice {
    val fallback = StreamCacheChoice(primary, alternate = false)
    if (!preferCachedCopy) return fallback
    return try {
        if (isComplete(primary)) return fallback
        val prefix = "$base#"
        keys().asSequence()
            .filter { it != primary && it.startsWith(prefix) && QUALITY_TAG_PATTERN.matches(it.substring(prefix.length)) }
            .sortedWith(compareBy<String> { it.substring(prefix.length) != QUALITY_TAG_RAW }.thenBy { it })
            .firstOrNull(isComplete)
            ?.let { StreamCacheChoice(it, alternate = true) }
            ?: fallback
    } catch (e: Exception) {
        fallback
    }
}

/** True when [key]'s entry in [cache] has a known length and every byte of it is cached. Loader threads only. */
internal fun isCompletelyCached(cache: Cache, key: String): Boolean {
    val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
    return length > 0 && cache.isCached(key, 0, length)
}

/**
 * The player's http(s) data source factory: one [DeferredDataSource] per queue entry ExoPlayer loads.
 *
 * Constructing it touches no cache: the caches are opened by [downloadCache] / [streamCache] on the first `open()`,
 * which runs on a loader thread.
 *
 * @param upstream the stream OkHttp data sources.
 * @param requalify moves a server stream URL to the quality in force (no I/O).
 * @param isDownloaded whether a key's download is COMPLETED (may read the download index: loader threads only).
 * @param preferCachedCopy whether a complete stream-cache entry at another quality should be read when the wanted
 *   quality is not completely cached (true offline and on mobile data; see [chooseStreamCacheKey]). Any thread.
 */
internal class PlaybackDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val requalify: (String) -> String,
    private val isDownloaded: (String) -> Boolean,
    private val downloadCache: () -> Cache,
    private val streamCache: () -> Cache,
    private val preferCachedCopy: () -> Boolean = { false },
) : DataSource.Factory {

    /** The plain chain: the quality resolver straight to the network. */
    private val network = StreamQualityDataSourceFactory(upstream, requalify)

    /** Read-only download cache: no upstream (a PlaceholderDataSource that cannot open) and no cache writes. */
    private val downloaded: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(downloadCache())
            .setCacheWriteDataSinkFactory(null)
    }

    /**
     * Quality resolver first, then the stream cache, then the network. The entry is chosen on the data source's first
     * `open()` (the spec it sees is already resolved) and pinned for its life ([StreamCacheChoice]): normally
     * `"<key>#<qualityTag>"`, fed from the network; a complete entry at another quality is read only, with no upstream.
     */
    private val streamed: DataSource.Factory by lazy {
        val cache = streamCache()
        val cachedFactory = DataSource.Factory { DeferredDataSource { spec -> streamCacheSourceFor(cache, spec) } }
        StreamQualityDataSourceFactory(cachedFactory, requalify)
    }

    override fun createDataSource(): DataSource = DeferredDataSource { spec -> sourceFor(routeOf(spec.key)) }

    private fun routeOf(key: String?): PlaybackRoute = choosePlaybackRoute(key, isDownloaded)

    private fun sourceFor(route: PlaybackRoute): DataSource = when (route) {
        PlaybackRoute.NETWORK -> network.createDataSource()
        // A download cache that cannot be opened must not break playback: stream it (its own cache, no stitching).
        PlaybackRoute.DOWNLOADED -> createOr(::streamedOrNetwork) { downloaded.createDataSource() }
        PlaybackRoute.STREAM_CACHE -> streamedOrNetwork()
    }

    private fun streamedOrNetwork(): DataSource = createOr({ network.createDataSource() }) { streamed.createDataSource() }

    /** The stream-cache source of one song, built for its first (already resolved) [spec]. Loader thread. */
    private fun streamCacheSourceFor(cache: Cache, spec: DataSpec): DataSource {
        val url = spec.uri.toString()
        val base = spec.key?.takeIf { it.isNotEmpty() } ?: url
        val primary = streamCacheKey(base, url)
        val prefer = try {
            preferCachedCopy()
        } catch (e: RuntimeException) {
            false
        }
        val choice = chooseStreamCacheKey(
            base = base,
            primary = primary,
            preferCachedCopy = prefer,
            isComplete = { isCompletelyCached(cache, it) },
            keys = { cache.keys },
        )
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory { choice.key }
        return if (choice.alternate) {
            // Complete at another quality: read only. No upstream, so a hole (the entry evicted meanwhile) fails the
            // load instead of being filled from a different encoding.
            factory.setCacheWriteDataSinkFactory(null).createDataSource()
        } else {
            factory
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
        }
    }

    private inline fun createOr(fallback: () -> DataSource, create: () -> DataSource): DataSource = try {
        create()
    } catch (e: RuntimeException) {
        fallback()
    }
}

/**
 * A data source that builds its real source from the first spec it opens ([create]) and keeps it, so seeks and
 * retries of one song never switch caches, cache entries or encodings. Transfer listeners added before that are
 * handed to the created source.
 */
internal class DeferredDataSource(
    private val create: (DataSpec) -> DataSource,
) : DataSource {

    private val transferListeners = ArrayList<TransferListener>(2)
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val source = delegate ?: create(dataSpec).also { created ->
            transferListeners.forEach(created::addTransferListener)
            delegate = created
        }
        return source.open(dataSpec)
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        (delegate ?: throw IOException("Data source not opened")).read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders ?: emptyMap()

    @Throws(IOException::class)
    override fun close() {
        delegate?.close()
    }
}
