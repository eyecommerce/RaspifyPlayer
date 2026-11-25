@file:OptIn(UnstableApi::class)

package com.raspify.player.data.downloads

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Least-recently-used eviction for the stream cache whose size limit can change while the app runs ("Cache di
 * ascolto" in the settings). Media3's `LeastRecentlyUsedCacheEvictor` has a final size, so a new limit would need a
 * new `SimpleCache` on the same folder, which is impossible in the same process.
 *
 * Thread model: `SimpleCache` calls every [CacheEvictor] method while holding its own monitor, so the span set needs
 * no lock of its own as long as [setMaxBytes] also takes that monitor (it does: `synchronized(cache)`). Removing spans
 * through `Cache.removeSpan` is the same operation Media3's own evictor performs, so readers and writers of the cache
 * stay consistent (a span being written is never handed to the evictor before it is committed).
 *
 * Until the first limit arrives ([UNKNOWN_LIMIT]) nothing is evicted: the cache index is scanned as soon as the cache
 * is created, and evicting against a guessed limit would throw away songs the user's (larger) setting keeps.
 *
 * @param initialMaxBytes the starting limit, [UNKNOWN_LIMIT] when the setting has not been read yet.
 */
internal class StreamCacheEvictor(initialMaxBytes: Long = UNKNOWN_LIMIT) : CacheEvictor {

    @Volatile
    private var maxBytes: Long = sanitize(initialMaxBytes)

    /** The cache this evictor serves, once known (needed to trim when the limit shrinks). */
    @Volatile
    private var cache: Cache? = null

    // Guarded by the cache's monitor (see the class KDoc).
    private val spans = TreeSet<CacheSpan>(LRU_ORDER)
    private var currentBytes = 0L

    /** Tells the evictor which cache it serves, so a later [setMaxBytes] can trim it. */
    fun attach(cache: Cache) {
        this.cache = cache
    }

    /** The limit in force, in bytes ([UNKNOWN_LIMIT] before the first [setMaxBytes]). */
    val limitBytes: Long get() = maxBytes

    /**
     * Applies a new limit and, when the cache is attached, evicts the least recently used spans until the cache fits.
     * Blocks on the cache's monitor (which the initial scan holds): call it off the main thread.
     */
    fun setMaxBytes(bytes: Long) {
        maxBytes = sanitize(bytes)
        val target = cache ?: return
        synchronized(target) { evict(target, 0L) }
    }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (this.cache == null) this.cache = cache
        evict(cache, if (length == C.LENGTH_UNSET.toLong() || length < 0L) 0L else length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        if (this.cache == null) this.cache = cache
        if (spans.add(span)) currentBytes += span.length
        evict(cache, 0L)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (spans.remove(span)) currentBytes -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Removes the least recently used spans until [required] more bytes fit under the limit. */
    private fun evict(cache: Cache, required: Long) {
        while (spans.isNotEmpty() && mustEvict(currentBytes, required, maxBytes)) {
            val oldest = spans.first()
            cache.removeSpan(oldest)
            // removeSpan normally calls onSpanRemoved; if the cache no longer knew the span, drop it here so the loop
            // always makes progress.
            if (spans.remove(oldest)) currentBytes -= oldest.length
        }
    }

    companion object {
        /** No limit known yet: never evict. */
        const val UNKNOWN_LIMIT: Long = Long.MAX_VALUE

        private val LRU_ORDER: Comparator<CacheSpan> = Comparator { a, b ->
            val byTouch = a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
            if (byTouch != 0) byTouch else a.compareTo(b)
        }

        private fun sanitize(bytes: Long): Long = if (bytes <= 0L) UNKNOWN_LIMIT else bytes
    }
}

/** True when [usedBytes] plus [requiredBytes] exceed [maxBytes] (overflow-safe: [maxBytes] may be Long.MAX_VALUE). */
internal fun mustEvict(usedBytes: Long, requiredBytes: Long, maxBytes: Long): Boolean =
    requiredBytes > maxBytes - usedBytes
