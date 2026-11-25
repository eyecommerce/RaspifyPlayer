package com.raspify.player.data.downloads

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.NavigableSet

class MediaCacheEvictorTest {

    /** Just enough of a cache: holds spans, reports removals to the evictor like SimpleCache does. */
    private class FakeCache(private val evictor: StreamCacheEvictor) : Cache {
        val spans = LinkedHashSet<CacheSpan>()

        fun add(key: String, length: Long, touchedAt: Long): CacheSpan {
            val span = CacheSpan(key, 0L, length, touchedAt, File("$key.v3.exo"))
            synchronized(this) {
                spans += span
                evictor.onSpanAdded(this, span)
            }
            return span
        }

        override fun removeSpan(span: CacheSpan) {
            if (spans.remove(span)) evictor.onSpanRemoved(this, span)
        }

        override fun getCacheSpace(): Long = spans.sumOf { it.length }

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = unsupported()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = unsupported()
        override fun getKeys(): MutableSet<String> = spans.mapTo(HashSet()) { it.key }
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = unsupported()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = unsupported()
        override fun startFile(key: String, position: Long, length: Long): File = unsupported()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = unsupported()

        private fun unsupported(): Nothing = throw UnsupportedOperationException()
    }

    @Test
    fun `nothing is evicted before the limit is known`() {
        val evictor = StreamCacheEvictor()
        val cache = FakeCache(evictor).also(evictor::attach)
        repeat(10) { cache.add("k$it", 1_000L, touchedAt = it.toLong()) }
        assertEquals(10_000L, cache.cacheSpace)
    }

    @Test
    fun `a smaller limit evicts the least recently used songs at once`() {
        val evictor = StreamCacheEvictor()
        val cache = FakeCache(evictor).also(evictor::attach)
        repeat(10) { cache.add("k$it", 1_000L, touchedAt = it.toLong()) }

        evictor.setMaxBytes(4_000L)

        assertEquals(4_000L, cache.cacheSpace)
        assertEquals(setOf("k6", "k7", "k8", "k9"), cache.keys)
    }

    @Test
    fun `a larger limit keeps everything and new spans respect it`() {
        val evictor = StreamCacheEvictor(3_000L)
        val cache = FakeCache(evictor).also(evictor::attach)
        repeat(3) { cache.add("k$it", 1_000L, touchedAt = it.toLong()) }

        evictor.setMaxBytes(5_000L)
        assertEquals(3_000L, cache.cacheSpace)

        repeat(3) { cache.add("n$it", 1_000L, touchedAt = 10L + it) }
        assertEquals(5_000L, cache.cacheSpace)
        assertFalse("k0" in cache.keys)
        assertTrue("n2" in cache.keys)
    }

    @Test
    fun `a touched span counts as recently used`() {
        val evictor = StreamCacheEvictor(3_000L)
        val cache = FakeCache(evictor).also(evictor::attach)
        val first = cache.add("k0", 1_000L, touchedAt = 0L)
        cache.add("k1", 1_000L, touchedAt = 1L)
        cache.add("k2", 1_000L, touchedAt = 2L)
        val touched = CacheSpan("k0", 0L, 1_000L, 5L, File("k0.v3.exo"))
        synchronized(cache) {
            cache.spans.remove(first)
            cache.spans += touched
            evictor.onSpanTouched(cache, first, touched)
        }

        cache.add("k3", 1_000L, touchedAt = 6L)

        assertEquals(setOf("k0", "k2", "k3"), cache.keys)
    }

    @Test
    fun `a span the cache no longer knows does not stall eviction`() {
        val evictor = StreamCacheEvictor()
        val cache = FakeCache(evictor).also(evictor::attach)
        cache.add("k0", 1_000L, touchedAt = 0L)
        cache.spans.clear() // The cache forgot it without telling the evictor.
        cache.add("k1", 1_000L, touchedAt = 1L)

        evictor.setMaxBytes(1_000L)

        assertEquals(setOf("k1"), cache.keys)
    }

    @Test
    fun `the eviction test cannot overflow`() {
        assertFalse(mustEvict(Long.MAX_VALUE - 10, 5, Long.MAX_VALUE))
        assertTrue(mustEvict(900, 200, 1_000))
        assertFalse(mustEvict(800, 200, 1_000))
    }
}
