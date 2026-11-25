package com.raspify.player.data.source.subsonic

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A small thread-safe in-memory cache whose entries expire after [ttlMillis].
 *
 * Android Auto and the phone UI browse the same albums/artists/playlists, often seconds apart, so caching
 * browse responses briefly avoids hitting a (possibly Raspberry Pi hosted) server twice for the same data.
 *
 * Invalidation is race-safe: a value whose load started before [clear]/[invalidate] is returned to its
 * caller but not stored, so a request that was in flight while the user starred something cannot put stale
 * data back into the cache.
 */
internal class TtlCache(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Entry(val value: Any, val expiresAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Bumped on every invalidation; loads that straddle a bump are not stored. */
    private val generation = AtomicLong()

    /** Returns the fresh cached value for [key], or runs [load], caches and returns its result. */
    suspend fun <T : Any> getOrLoad(key: String, load: suspend () -> T): T {
        @Suppress("UNCHECKED_CAST")
        val cached = get(key) as T?
        if (cached != null) return cached
        val startGeneration = generation.get()
        val value = load()
        if (generation.get() == startGeneration) put(key, value)
        return value
    }

    /** The fresh value cached for [key], or null if absent or expired. */
    fun get(key: String): Any? {
        val entry = entries[key] ?: return null
        if (nowMillis() >= entry.expiresAt) {
            entries.remove(key, entry)
            return null
        }
        return entry.value
    }

    /** Drops every entry. */
    fun clear() {
        generation.incrementAndGet()
        entries.clear()
    }

    /** Drops the entries whose key matches [predicate]. */
    fun invalidate(predicate: (String) -> Boolean) {
        generation.incrementAndGet()
        entries.keys.removeIf { predicate(it) }
    }

    private fun put(key: String, value: Any) {
        if (entries.size >= maxEntries) evict()
        entries[key] = Entry(value, nowMillis() + ttlMillis)
    }

    /** Removes expired entries; if the cache is still full, starts over rather than tracking usage order. */
    private fun evict() {
        val now = nowMillis()
        entries.values.removeIf { it.expiresAt <= now }
        if (entries.size >= maxEntries) entries.clear()
    }

    companion object {
        const val DEFAULT_TTL_MILLIS = 5 * 60 * 1000L
        const val DEFAULT_MAX_ENTRIES = 256
    }
}
