package com.raspify.player.artwork

import com.raspify.player.data.source.SourceException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileNotFoundException

class ArtworkCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_000_000L
    private val cache by lazy { ArtworkCache(folder.newFolder("artwork"), clock = { now }) }
    private val key by lazy { cache.keyOf(CoverRequest("srv-1", "al-1", 300)) }

    private var fetches = 0

    /** Asks for the cover once with [fetch]; returns true when the cache actually called it. */
    private fun attempt(fetch: () -> ByteArray?): Boolean {
        val before = fetches
        try {
            cache.getOrFetch(key) {
                fetches++
                fetch()
            }
        } catch (e: FileNotFoundException) {
            // Expected for every failure: callers show their placeholder.
        }
        return fetches > before
    }

    private fun failingWith(error: Exception): () -> ByteArray? = { throw error }

    @Test
    fun `a fetched cover is served from disk afterwards`() {
        val bytes = byteArrayOf(1, 2, 3)
        val file = cache.getOrFetch(key) { bytes }

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(file, cache.getOrFetch(key) { error("must not fetch again") })
    }

    @Test
    fun `a cover the source does not have is not asked for again for two minutes`() {
        assertEquals(true, attempt { null })

        now += 119_000L
        assertEquals(false, attempt { null })

        now += 1_000L
        assertEquals(true, attempt { null })
    }

    @Test
    fun `an unknown source is a definite miss`() {
        val unknown = SourceException("Sorgente non disponibile", SourceException.Reason.NOT_FOUND)
        assertEquals(true, attempt(failingWith(unknown)))

        now += 60_000L
        assertEquals(false, attempt { byteArrayOf(1) })
    }

    @Test
    fun `a network failure is retried shortly after`() {
        val offline = SourceException("Server non raggiungibile", SourceException.Reason.NETWORK)
        assertEquals(true, attempt(failingWith(offline)))

        now += 14_000L
        assertEquals(false, attempt { byteArrayOf(1) })

        now += 1_000L
        assertEquals(true, attempt { byteArrayOf(1) })
        assertEquals(false, attempt { error("must be served from disk") })
    }

    @Test
    fun `a timeout is remembered only briefly`() {
        val timeout = assertThrows(TimeoutCancellationException::class.java) {
            runBlocking { withTimeout(1) { delay(10_000) } }
        }
        assertEquals(true, attempt(failingWith(timeout)))

        now += 15_000L
        assertEquals(true, attempt { byteArrayOf(1) })
    }

    @Test
    fun `a missing permission is not remembered`() {
        val denied = SourceException("Permesso negato", SourceException.Reason.PERMISSION)
        assertEquals(true, attempt(failingWith(denied)))

        // The user grants the permission right away: the next request must fetch again.
        assertEquals(true, attempt { byteArrayOf(1) })
    }
}
