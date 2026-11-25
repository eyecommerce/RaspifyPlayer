@file:OptIn(UnstableApi::class)

package com.raspify.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ShuffleOrder
import java.util.Random

/**
 * The player's shuffle order (the order songs play in while shuffle is on), installed once on the ExoPlayer: every
 * later order is cloned from it. Compared with ExoPlayer's default (a new random place for everything), it keeps the
 * queue the user sees and hears coherent:
 *
 *  - a new queue that starts at a given song ([cloneAndSet] with a start index: restored queue, playback resumption,
 *    Android Auto tapping a song) plays that song first and then every other one, in random order. A plain random
 *    order would put the start song anywhere and stop the queue after its random position;
 *  - songs inserted into the list play right after the song that precedes them in the list, in their own order:
 *    "Riproduci dopo" (inserted after the current song) really plays next. Songs inserted at the very start of the
 *    list go first;
 *  - moving a song keeps everyone's place in the play order, removing one keeps the others' order.
 *
 * A new queue without a start index ("Casuale": reset to the first shuffled song) is shuffled entirely. Turning shuffle
 * on mid-queue does not clone the order: [PlaybackService] then installs [startingWith] the current song.
 *
 * Instances are immutable: ExoPlayer shares them with its playback thread.
 */
internal class QueueShuffleOrder private constructor(
    /** Play position -> index in the list. */
    private val shuffled: IntArray,
    private val random: Random,
) : ShuffleOrder {

    /** Index in the list -> play position. */
    private val indexInShuffled = IntArray(shuffled.size).also { inverse ->
        shuffled.forEachIndexed { position, index -> inverse[index] = position }
    }

    /** An empty order: install it on the player while its playlist is empty. */
    constructor(random: Random = Random()) : this(IntArray(0), random)

    /** The play order, as list indices (for tests and logs). */
    fun playOrder(): IntArray = shuffled.copyOf()

    override fun getLength(): Int = shuffled.size

    override fun getNextIndex(index: Int): Int {
        val position = indexInShuffled[index] + 1
        return if (position < shuffled.size) shuffled[position] else C.INDEX_UNSET
    }

    override fun getPreviousIndex(index: Int): Int {
        val position = indexInShuffled[index] - 1
        return if (position >= 0) shuffled[position] else C.INDEX_UNSET
    }

    override fun getLastIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled[shuffled.size - 1]

    override fun getFirstIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled[0]

    override fun cloneAndSet(insertionCount: Int, startIndex: Int): ShuffleOrder {
        val child = Random(random.nextLong())
        val order = if (startIndex in 0 until insertionCount) {
            startFirst(insertionCount, startIndex, child)
        } else {
            permutation(insertionCount, child)
        }
        return QueueShuffleOrder(order, child)
    }

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        val child = Random(random.nextLong())
        if (shuffled.isEmpty()) return QueueShuffleOrder(permutation(insertionCount, child), child)
        val at = insertionIndex.coerceIn(0, shuffled.size)
        val result = IntArray(shuffled.size + insertionCount)
        var out = 0
        fun emitInserted() {
            for (k in 0 until insertionCount) result[out++] = at + k
        }
        // The inserted songs follow, in play order, the song that precedes them in the list.
        val anchor = if (at == 0) -1 else indexInShuffled[at - 1]
        if (anchor == -1) emitInserted()
        for (position in shuffled.indices) {
            val index = shuffled[position]
            result[out++] = if (index >= at) index + insertionCount else index
            if (position == anchor) emitInserted()
        }
        return QueueShuffleOrder(result, child)
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        val removed = indexToExclusive - indexFrom
        val result = IntArray(shuffled.size - removed)
        var out = 0
        for (index in shuffled) {
            when {
                index < indexFrom -> result[out++] = index
                index >= indexToExclusive -> result[out++] = index - removed
            }
        }
        return QueueShuffleOrder(result, Random(random.nextLong()))
    }

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int): ShuffleOrder {
        // The list after the move, as old indices (same rule as ExoPlayer's own list: remove the range, re-insert it).
        val list = (0 until shuffled.size).toMutableList()
        val moved = list.subList(indexFrom, indexToExclusive).toList()
        list.subList(indexFrom, indexToExclusive).clear()
        list.addAll(newIndexFrom.coerceIn(0, list.size), moved)
        val newIndexOf = IntArray(shuffled.size)
        list.forEachIndexed { newIndex, oldIndex -> newIndexOf[oldIndex] = newIndex }
        return QueueShuffleOrder(IntArray(shuffled.size) { newIndexOf[shuffled[it]] }, Random(random.nextLong()))
    }

    override fun cloneAndClear(): ShuffleOrder = QueueShuffleOrder(IntArray(0), Random(random.nextLong()))

    companion object {
        /** A random order of [count] songs that starts with [current] (shuffle turned on mid-queue). */
        fun startingWith(count: Int, current: Int, random: Random = Random()): QueueShuffleOrder {
            val order = if (current in 0 until count) startFirst(count, current, random) else permutation(count, random)
            return QueueShuffleOrder(order, random)
        }

        /** [start], then the other indices below [count] in random order. */
        private fun startFirst(count: Int, start: Int, random: Random): IntArray {
            val rest = permutation(count - 1, random)
            return IntArray(count) { position ->
                if (position == 0) start else rest[position - 1].let { if (it >= start) it + 1 else it }
            }
        }

        /** A uniformly random order of the indices below [count] (Fisher-Yates). */
        private fun permutation(count: Int, random: Random): IntArray {
            val order = IntArray(count) { it }
            for (i in count - 1 downTo 1) {
                val j = random.nextInt(i + 1)
                val swap = order[i]
                order[i] = order[j]
                order[j] = swap
            }
            return order
        }
    }
}
