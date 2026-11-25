package com.raspify.player.data.source.subsonic

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtlCacheTest {

    private var now = 0L
    private val cache = TtlCache(ttlMillis = 1_000L, maxEntries = 3, nowMillis = { now })

    private var loads = 0

    private suspend fun load(key: String): String = cache.getOrLoad(key) {
        loads++
        "value-$key-$loads"
    }

    @Test
    fun `values are reused until they expire`() = runBlocking {
        assertEquals("value-a-1", load("a"))
        now = 999L
        assertEquals("value-a-1", load("a"))
        now = 1_000L
        assertEquals("value-a-2", load("a"))
        assertEquals(2, loads)
    }

    @Test
    fun `clear drops everything`() = runBlocking {
        load("a")
        load("b")
        cache.clear()
        assertNull(cache.get("a"))
        assertNull(cache.get("b"))
    }

    @Test
    fun `invalidate drops only matching keys`() = runBlocking {
        load("albumList:RECENT:50:0")
        load("albumList:NEWEST:50:0")
        cache.invalidate { it.startsWith("albumList:RECENT") }
        assertNull(cache.get("albumList:RECENT:50:0"))
        assertEquals("value-albumList:NEWEST:50:0-2", cache.get("albumList:NEWEST:50:0"))
    }

    @Test
    fun `a load that straddles an invalidation is not stored`() = runBlocking {
        val value = cache.getOrLoad("a") {
            cache.clear() // e.g. the user starred something while this request was in flight
            "stale"
        }
        assertEquals("stale", value)
        assertNull(cache.get("a"))
    }

    @Test
    fun `the cache stays bounded`() = runBlocking {
        listOf("a", "b", "c", "d", "e").forEach { load(it) }
        val stored = listOf("a", "b", "c", "d", "e").count { cache.get(it) != null }
        assertTrue(stored <= 3)
    }
}
