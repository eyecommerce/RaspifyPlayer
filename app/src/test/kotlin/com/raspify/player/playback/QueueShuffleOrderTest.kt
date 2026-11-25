package com.raspify.player.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.source.ShuffleOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class QueueShuffleOrderTest {

    /** An order with exactly [playOrder] (list indices in play order), built through the public API. */
    private fun orderOf(vararg playOrder: Int): QueueShuffleOrder {
        // startingWith puts the first index first and shuffles the rest: retry seeds until the rest matches.
        repeat(10_000) { seed ->
            val candidate = QueueShuffleOrder.startingWith(playOrder.size, playOrder[0], Random(seed.toLong()))
            if (candidate.playOrder().contentEquals(playOrder)) return candidate
        }
        error("No seed produced ${playOrder.toList()}")
    }

    private fun ShuffleOrder.walk(): List<Int> {
        val order = mutableListOf<Int>()
        var index = firstIndex
        while (index != C.INDEX_UNSET) {
            order += index
            index = getNextIndex(index)
        }
        return order
    }

    private fun assertPermutation(order: ShuffleOrder) {
        assertEquals((0 until order.length).toList(), order.walk().sorted())
    }

    @Test
    fun `play next inserts right after the current song in play order`() {
        val order = orderOf(3, 0, 2, 1) // Playing 0, second in play order.
        assertArrayEquals(intArrayOf(4, 0, 1, 3, 2), (order.cloneAndInsert(1, 1) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `play next from the last song of the list still plays next`() {
        val order = orderOf(3, 0, 2, 1) // Playing 3, the last list item: the insertion is at the end of the list.
        assertArrayEquals(intArrayOf(3, 4, 0, 2, 1), (order.cloneAndInsert(4, 1) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `adding after the last song in play order plays it last`() {
        val order = orderOf(3, 0, 2, 1) // 1 is last in play order: PlayerConnection.addToQueue inserts at 1 + 1.
        assertArrayEquals(intArrayOf(4, 0, 3, 1, 2), (order.cloneAndInsert(2, 1) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `several songs inserted together keep their own order`() {
        val order = orderOf(2, 0, 1)
        assertArrayEquals(intArrayOf(4, 0, 1, 2, 3), (order.cloneAndInsert(1, 2) as QueueShuffleOrder).playOrder())
    }

    /** The play order after [current] (a list index) in [order]. */
    private fun ShuffleOrder.after(current: Int): List<Int> {
        val out = mutableListOf<Int>()
        var index = getNextIndex(current)
        while (index != C.INDEX_UNSET) {
            out += index
            index = getNextIndex(index)
        }
        return out
    }

    /** A 100-song endless queue shuffled at song 10, played until 9 songs remain, whose last list item has played. */
    private fun endlessQueueNearItsEnd(): Pair<QueueShuffleOrder, Int> {
        repeat(10_000) { seed ->
            val order = QueueShuffleOrder.startingWith(100, 10, Random(seed.toLong()))
            val play = order.playOrder()
            val current = play[90] // 9 songs left after it.
            if (order.after(current).size == 9 && 99 !in order.after(current) && current != 99) return order to current
        }
        error("No seed produced the scenario")
    }

    @Test
    fun `an endless top-up with shuffle on plays after the current song`() {
        val (order, current) = endlessQueueNearItsEnd()
        val at = EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = true, lastInPlayOrder = order.lastIndex)
        assertEquals(order.lastIndex + 1, at)
        val inserted = order.cloneAndInsert(at, 50)
        assertPermutation(inserted)
        val newCurrent = if (current >= at) current + 50 else current
        val upcoming = inserted.after(newCurrent)
        assertEquals(59, upcoming.size)
        // The 9 songs still to come first, then the 50 new ones in their own order.
        assertEquals((at until at + 50).toList(), upcoming.takeLast(50))
        assertEquals(at + 49, inserted.lastIndex)
    }

    @Test
    fun `an endless top-up at the end of the list with shuffle on lands behind the current song`() {
        // The regression: addMediaItems(items) anchors the batch after list item 99, which has already played.
        val (order, current) = endlessQueueNearItsEnd()
        val inserted = order.cloneAndInsert(100, 50)
        val upcoming = inserted.after(current)
        assertEquals(9, upcoming.size)
        assertTrue(upcoming.none { it >= 100 })
    }

    @Test
    fun `endless insertion index`() {
        assertEquals(100, EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = false, lastInPlayOrder = 42))
        assertEquals(43, EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = true, lastInPlayOrder = 42))
        assertEquals(100, EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = true, lastInPlayOrder = 99))
        assertEquals(100, EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = true, lastInPlayOrder = C.INDEX_UNSET))
        assertEquals(100, EndlessShufflePlanner.insertionIndex(100, shuffleEnabled = true, lastInPlayOrder = 100))
        assertEquals(0, EndlessShufflePlanner.insertionIndex(0, shuffleEnabled = true, lastInPlayOrder = 0))
    }

    @Test
    fun `songs inserted at the start of the list play first`() {
        val order = orderOf(2, 0, 1)
        assertArrayEquals(intArrayOf(0, 3, 1, 2), (order.cloneAndInsert(0, 1) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `removing songs keeps the order of the others`() {
        val order = orderOf(3, 0, 4, 2, 1)
        assertArrayEquals(intArrayOf(1, 0, 2), (order.cloneAndRemove(1, 3) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `moving songs keeps everyone's place in the play order`() {
        val order = orderOf(3, 0, 2, 1)
        // List [a, b, c, d] -> move b to the end -> [a, c, d, b]: b (old 1) becomes 3, c becomes 1, d becomes 2.
        assertArrayEquals(intArrayOf(2, 0, 1, 3), (order.cloneAndMove(1, 2, 3) as QueueShuffleOrder).playOrder())
    }

    @Test
    fun `a new queue with a start index plays that song first and every song once`() {
        repeat(200) { seed ->
            val order = QueueShuffleOrder(Random(seed.toLong())).cloneAndSet(12, 7)
            assertEquals(7, order.firstIndex)
            assertPermutation(order)
        }
    }

    @Test
    fun `a new queue without a start index is shuffled entirely`() {
        val firsts = (0 until 300).map { seed -> QueueShuffleOrder(Random(seed.toLong())).cloneAndSet(5, C.INDEX_UNSET) }
            .onEach(::assertPermutation)
            .map { it.firstIndex }
            .toSet()
        assertEquals((0 until 5).toSet(), firsts)
    }

    @Test
    fun `inserting into an empty order shuffles the new songs`() {
        val order = QueueShuffleOrder(Random(1)).cloneAndInsert(0, 6)
        assertEquals(6, order.length)
        assertPermutation(order)
    }

    @Test
    fun `starting with the current song covers the whole queue`() {
        val order = QueueShuffleOrder.startingWith(10, 4, Random(3))
        assertEquals(4, order.firstIndex)
        assertPermutation(order)
        assertEquals(C.INDEX_UNSET, order.getPreviousIndex(4))
        assertEquals(C.INDEX_UNSET, order.getNextIndex(order.lastIndex))
    }

    @Test
    fun `clearing empties the order`() {
        val order = orderOf(1, 0).cloneAndClear()
        assertEquals(0, order.length)
        assertEquals(C.INDEX_UNSET, order.firstIndex)
        assertEquals(C.INDEX_UNSET, order.lastIndex)
    }

    @Test
    fun `random edits always leave a permutation`() {
        val random = Random(42)
        var order: ShuffleOrder = QueueShuffleOrder(Random(7)).cloneAndSet(20, 3)
        repeat(2_000) {
            val length = order.length
            order = when (random.nextInt(4)) {
                0 -> order.cloneAndInsert(random.nextInt(length + 1), 1 + random.nextInt(3))
                1 -> if (length > 1) {
                    val from = random.nextInt(length)
                    order.cloneAndRemove(from, from + 1 + random.nextInt(minOf(3, length - from)))
                } else {
                    order
                }
                2 -> if (length > 1) {
                    val from = random.nextInt(length)
                    val to = from + 1 + random.nextInt(minOf(3, length - from))
                    order.cloneAndMove(from, to, random.nextInt(length - (to - from) + 1))
                } else {
                    order
                }
                else -> order.cloneAndSet(1 + random.nextInt(30), random.nextInt(30) - 5)
            }
            assertPermutation(order)
        }
    }
}
