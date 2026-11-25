package com.raspify.player.data.downloads

import com.raspify.player.artwork.CoverRequest
import com.raspify.player.artwork.artworkCacheFileName
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PinnedArtworkTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `pinned names share a per-cover prefix and carry the size`() {
        val prefix = pinnedCoverPrefix("srv", "al-1")
        assertEquals(40, prefix.length)
        assertTrue(prefix.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals("${prefix}_300", pinnedArtworkFileName("srv", "al-1", 300))
        assertEquals("${prefix}_800", pinnedArtworkFileName("srv", "al-1", 800))
        assertNotEquals(prefix, pinnedCoverPrefix("srv", "al-2"))
        assertNotEquals(prefix, pinnedCoverPrefix("other", "al-1"))
        // Never the artwork cache's name, so the two directories cannot be confused.
        assertNotEquals(artworkCacheFileName(CoverRequest("srv", "al-1", 300)), pinnedArtworkFileName("srv", "al-1", 300))
    }

    @Test
    fun `pinned names parse back`() {
        val prefix = pinnedCoverPrefix("srv", "al-1")
        assertEquals(300, pinnedSizeOf("${prefix}_300", prefix))
        assertNull(pinnedSizeOf("${prefix}_300.7.tmp", prefix))
        assertNull(pinnedSizeOf("${prefix}_", prefix))
        assertNull(pinnedSizeOf("${prefix}_0", prefix))
        assertNull(pinnedSizeOf("${pinnedCoverPrefix("srv", "x")}_300", prefix))
        assertEquals(prefix, pinnedPrefixOf("${prefix}_800"))
        assertNull(pinnedPrefixOf("${prefix}_800.1.tmp"))
        assertNull(pinnedPrefixOf("garbage"))
    }

    @Test
    fun `the closest pinned size is served`() {
        assertEquals(300, choosePinnedSize(listOf(300, 800), 120))
        assertEquals(300, choosePinnedSize(listOf(300, 800), 300))
        assertEquals(800, choosePinnedSize(listOf(300, 800), 500))
        assertEquals(800, choosePinnedSize(listOf(300, 800), 2048))
        assertNull(choosePinnedSize(emptyList(), 300))
    }

    @Test
    fun `pin, find, unpin`() {
        val store = PinnedArtworkStore(folder.newFolder("artwork-pinned"))
        val bytes = byteArrayOf(1, 2, 3)
        assertFalse(store.isPinned("srv", "al-1", 300))
        assertTrue(store.pin("srv", "al-1", 300, bytes))
        assertTrue(store.pin("srv", "al-1", 800, bytes))
        assertTrue(store.pin("srv", "al-2", 300, bytes))
        assertFalse(store.pin("srv", "al-3", 300, ByteArray(0)))

        assertArrayEquals(bytes, store.exact(CoverRequest("srv", "al-1", 300))!!.readBytes())
        assertNull(store.exact(CoverRequest("srv", "al-1", 500)))
        assertTrue(store.anySize(CoverRequest("srv", "al-1", 500))!!.name.endsWith("_800"))
        assertTrue(store.anySize(CoverRequest("srv", "al-2", 800))!!.name.endsWith("_300"))

        store.unpin("srv", "al-1")
        assertNull(store.anySize(CoverRequest("srv", "al-1", 300)))
        assertTrue(store.isPinned("srv", "al-2", 300))
    }

    @Test
    fun `retain keeps only the covers in use`() {
        val dir = folder.newFolder("pins")
        val store = PinnedArtworkStore(dir)
        store.pin("srv", "keep", 300, byteArrayOf(1))
        store.pin("srv", "drop", 300, byteArrayOf(1))
        java.io.File(dir, "${pinnedArtworkFileName("srv", "keep", 300)}.9.tmp").writeBytes(byteArrayOf(1))

        store.retainOnly(setOf(pinnedCoverPrefix("srv", "keep")))

        assertTrue(store.isPinned("srv", "keep", 300))
        assertFalse(store.isPinned("srv", "drop", 300))
        assertEquals(1, dir.list()!!.size)

        store.clear()
        assertEquals(0, dir.list()!!.size)
    }
}
