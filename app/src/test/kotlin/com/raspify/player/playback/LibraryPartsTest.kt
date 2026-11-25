package com.raspify.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPartsTest {

    @Test
    fun `short lists are a single part`() {
        assertEquals(emptyList<IntRange>(), partRanges(0, 100))
        assertEquals(listOf(0 until 1), partRanges(1, 100))
        assertEquals(listOf(0 until 100), partRanges(100, 100))
        assertEquals(listOf(0 until 100, 100 until 101), partRanges(101, 100))
    }

    @Test
    fun `parts cover every item once, in order, and never hold more than a part`() {
        listOf(150, 1_234, 9_999, 10_000).forEach { size ->
            val ranges = partRanges(size, LibraryTree.PART_SIZE)
            assertEquals((0 until size).toList(), ranges.flatten())
            ranges.forEach { assertTrue(it.count() in 1..LibraryTree.PART_SIZE) }
            // The rows opening the parts must fit in one Android Auto list too.
            assertTrue(ranges.size <= LibraryTree.PART_SIZE)
        }
    }
}
