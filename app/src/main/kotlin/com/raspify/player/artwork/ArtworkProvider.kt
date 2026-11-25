package com.raspify.player.artwork

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.raspify.player.AppContainer
import com.raspify.player.RaspifyApp
import com.raspify.player.data.downloads.PinnedArtworkStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Read-only provider serving every cover in the app as
 * `content://<applicationId>.artwork/cover/<sourceId>/<coverArtId>?size=<px>` (see [ArtworkUris]).
 *
 * Callers are Coil (phone UI), the Media3 bitmap loader (notification) and Android Auto, which runs in another
 * process and calls in on binder threads. Everything here is thread-safe.
 *
 * Covers of downloaded songs are pinned in `filesDir/artwork-pinned` ([PinnedArtworkStore], written by the downloads
 * repository): they are served first and never trimmed, so downloaded albums keep their covers offline. When the
 * exact size is not pinned and cannot be fetched, a pinned copy of the same cover at another size is served instead.
 *
 * Other covers are cached on disk by [ArtworkCache] (`cacheDir/artwork`, about 250 MB). On a miss the owning
 * [com.raspify.player.data.source.MusicSource] is resolved by id and asked for the bytes, with a 20 s timeout. When
 * there is no artwork or the source fails, [openFile] throws [FileNotFoundException], so every caller shows its
 * placeholder.
 *
 * The app container is resolved lazily on first use: a ContentProvider is created before `Application.onCreate`.
 */
class ArtworkProvider : ContentProvider() {

    private val cache: ArtworkCache by lazy {
        val attached = requireNotNull(context) { "ArtworkProvider is not attached" }
        ArtworkCache(File(attached.cacheDir, ARTWORK_CACHE_DIR_NAME))
    }

    private val pinned: PinnedArtworkStore by lazy {
        val attached = requireNotNull(context) { "ArtworkProvider is not attached" }
        PinnedArtworkStore(File(attached.filesDir, ARTWORK_PINNED_DIR_NAME))
    }

    /** Fetches run here, outside the caller's runBlocking, so the timeout holds even for non-cooperative sources. */
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Limits how many binder threads (cross-process callers) can block on a cache miss at the same time. */
    private val binderFetchSlots = Semaphore(MAX_BINDER_FETCHES)

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Artwork is read-only")
        val request = ArtworkUris.parse(uri) ?: throw FileNotFoundException("Not an artwork URI: $uri")
        pinned.exact(request)?.let { file ->
            try {
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: FileNotFoundException) {
                // Unpinned between the lookup and the open: serve it like any other cover.
            }
        }
        val key = cache.keyOf(request)
        val file = cache.cachedFile(key) ?: fetchOrPinned(key, request)
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: FileNotFoundException) {
            // Evicted by a concurrent trim between the lookup and the open: fetch it again once.
            ParcelFileDescriptor.open(fetchOrPinned(key, request), ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    /** The image's real type when known (pinned or cached), otherwise `image/jpeg`. Null for URIs not served here. */
    override fun getType(uri: Uri): String? {
        val request = ArtworkUris.parse(uri) ?: return null
        pinned.exact(request)?.let { file -> sniffImageFile(file)?.let { return it } }
        return cache.mimeTypeOf(cache.keyOf(request)) ?: DEFAULT_MIME_TYPE
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun shutdown() {
        fetchScope.cancel()
        super.shutdown()
    }

    /**
     * Cache miss: fetch through the cache; when that fails (offline, server gone), a pinned copy of the same cover at
     * another size is better than the placeholder.
     */
    private fun fetchOrPinned(key: String, request: CoverRequest): File = try {
        fetchThrottled(key, request)
    } catch (e: FileNotFoundException) {
        pinned.anySize(request) ?: throw e
    }

    /**
     * Cache miss path. Calls from other processes (Android Auto) arrive on our binder threads, which the media
     * session shares: at most [MAX_BINDER_FETCHES] of them may wait on a fetch at once, and a call that cannot get a
     * slot within [BINDER_SLOT_WAIT_MS] fails without being remembered as a miss, so a later request retries.
     * In-process callers are not limited here: the Media3 bitmap loader has its own executor, and Coil fetches on
     * its own bounded pool (see `RaspifyApp.newImageLoader`). Either way the thread that waits here is never one of
     * the [Dispatchers.IO] threads the download itself runs on, so a burst of misses cannot starve the downloads.
     */
    private fun fetchThrottled(key: String, request: CoverRequest): File {
        if (Binder.getCallingPid() == Process.myPid()) return cache.getOrFetch(key) { fetch(request) }
        val acquired = try {
            binderFetchSlots.tryAcquire(BINDER_SLOT_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquired) throw FileNotFoundException("Artwork busy, try again")
        return try {
            cache.getOrFetch(key) { fetch(request) }
        } finally {
            binderFetchSlots.release()
        }
    }

    /**
     * Blocking (binder or Coil/Media3 worker thread): asks the owning source for the cover bytes.
     * Returns null when there is no artwork; throws on failure or after [FETCH_TIMEOUT_MS].
     */
    private fun fetch(request: CoverRequest): ByteArray? {
        val app = context?.applicationContext as? RaspifyApp ?: return null
        return runBlocking {
            val download = fetchScope.async {
                awaitContainer(app).sources
                    .require(request.sourceId)
                    .fetchArtwork(request.coverArtId, request.sizePx)
            }
            try {
                withTimeout(FETCH_TIMEOUT_MS) { download.await() }
            } finally {
                download.cancel()
            }
        }
    }

    /**
     * The container is created in `Application.onCreate`, which can still be running when a binder call (e.g. from
     * Android Auto starting our process) reaches the provider. Wait for it briefly instead of failing.
     */
    private suspend fun awaitContainer(app: RaspifyApp): AppContainer {
        repeat(CONTAINER_MAX_POLLS) {
            containerOrNull(app)?.let { return it }
            delay(CONTAINER_POLL_MS)
        }
        throw FileNotFoundException("Application not initialised")
    }

    private fun containerOrNull(app: RaspifyApp): AppContainer? = try {
        app.container
    } catch (e: UninitializedPropertyAccessException) {
        null
    }

    private companion object {
        const val DEFAULT_MIME_TYPE = "image/jpeg"
        const val FETCH_TIMEOUT_MS = 20_000L
        const val CONTAINER_POLL_MS = 25L
        const val CONTAINER_MAX_POLLS = 200
        const val MAX_BINDER_FETCHES = 6
        const val BINDER_SLOT_WAIT_MS = 2_500L
    }
}
