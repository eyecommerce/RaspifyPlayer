package com.raspify.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndlessShufflePlannerTest {

    private val identity: (String) -> String = { it }

    /** List order: i -> i + 1 until [size]. */
    private fun listOrder(size: Int): (Int) -> Int = { i -> if (i + 1 < size) i + 1 else -1 }

    private fun keys(range: IntRange) = range.map { "s/$it" }

    // ---- recent LRU ---------------------------------------------------------------------------------------

    @Test
    fun recentKeepsTheLast300() {
        val recent = EndlessRecentIds()
        assertEquals(300, recent.capacity)
        repeat(350) { recent.touch("s/$it") }
        assertEquals(300, recent.size)
        assertFalse("s/0" in recent)
        assertFalse("s/49" in recent)
        assertTrue("s/50" in recent)
        assertTrue("s/349" in recent)
        assertEquals("s/50", recent.snapshot().first())
        assertEquals("s/349", recent.snapshot().last())
    }

    @Test
    fun replayMovesAKeyToTheEnd() {
        val recent = EndlessRecentIds(3)
        recent.touch("a")
        recent.touch("b")
        recent.touch("c")
        recent.touch("a")
        recent.touch("d") // evicts b, the least recently played
        assertEquals(listOf("c", "a", "d"), recent.snapshot())
        assertFalse("b" in recent)
    }

    @Test(expected = IllegalArgumentException::class)
    fun recentRejectsZeroCapacity() {
        EndlessRecentIds(0)
    }

    // ---- remaining in play order --------------------------------------------------------------------------

    @Test
    fun remainingCountsUpToTheLimit() {
        assertEquals(10, EndlessShufflePlanner.remainingInPlayOrder(0, next = listOrder(100)))
        assertEquals(9, EndlessShufflePlanner.remainingInPlayOrder(90, next = listOrder(100)))
        assertEquals(0, EndlessShufflePlanner.remainingInPlayOrder(99, next = listOrder(100)))
        assertEquals(0, EndlessShufflePlanner.remainingInPlayOrder(-1, next = listOrder(100)))
    }

    @Test
    fun remainingFollowsTheShuffleOrderNotTheList() {
        // Shuffle order 5 -> 0 -> 3 -> end, while the list has 6 items.
        val order = mapOf(5 to 0, 0 to 3)
        val next: (Int) -> Int = { order[it] ?: -1 }
        assertEquals(2, EndlessShufflePlanner.remainingInPlayOrder(5, next = next))
        assertEquals(listOf(0, 3), EndlessShufflePlanner.upcomingIndices(5, 100, next))
    }

    @Test
    fun aBrokenCyclicOrderIsCutByTheLimit() {
        val next: (Int) -> Int = { (it + 1) % 3 }
        assertEquals(10, EndlessShufflePlanner.remainingInPlayOrder(0, next = next))
        assertEquals(4, EndlessShufflePlanner.upcomingIndices(0, 4, next).size)
    }

    @Test
    fun refillBelowTen() {
        assertTrue(EndlessShufflePlanner.needsRefill(0))
        assertTrue(EndlessShufflePlanner.needsRefill(9))
        assertFalse(EndlessShufflePlanner.needsRefill(10))
    }

    // ---- trim ---------------------------------------------------------------------------------------------

    @Test
    fun trimKeepsFiftyBehindWhileShuffleIsOff() {
        assertEquals(0, EndlessShufflePlanner.trimEnd(0, shuffleEnabled = false))
        assertEquals(0, EndlessShufflePlanner.trimEnd(50, shuffleEnabled = false))
        assertEquals(1, EndlessShufflePlanner.trimEnd(51, shuffleEnabled = false))
        assertEquals(70, EndlessShufflePlanner.trimEnd(120, shuffleEnabled = false))
        assertEquals(0, EndlessShufflePlanner.trimEnd(120, shuffleEnabled = true))
        assertEquals(0, EndlessShufflePlanner.trimEnd(-1, shuffleEnabled = false))
    }

    // ---- selection ----------------------------------------------------------------------------------------

    @Test
    fun selectionDropsQueuedRecentAndDuplicates() {
        val recent = EndlessRecentIds().apply { touch("s/2") }
        val candidates = keys(1..20) + "s/5"
        val picked = EndlessShufflePlanner.selectToAppend(
            candidates, identity, queued = setOf("s/1"), upcoming = setOf("s/3"), recent = recent,
        )
        assertEquals(keys(4..20), picked)
    }

    @Test
    fun selectionStopsAtMax() {
        val picked = EndlessShufflePlanner.selectToAppend(
            keys(1..80), identity, queued = emptySet(), upcoming = emptySet(), recent = EndlessRecentIds(),
        )
        assertEquals(50, picked.size)
        assertEquals(keys(1..50), picked)
    }

    @Test
    fun smallLibraryRepeatsTheSongsHeardLongestAgo() {
        // A library of 12 songs, all heard; 2 still to come.
        val recent = EndlessRecentIds()
        keys(1..12).forEach(recent::touch) // s/1 heard longest ago
        val picked = EndlessShufflePlanner.selectToAppend(
            keys(1..12).reversed(), identity,
            queued = keys(1..12).toSet(), upcoming = setOf("s/11", "s/12"), recent = recent,
        )
        assertEquals(keys(1..10), picked)
    }

    @Test
    fun freshSongsComeFirstThenTheFallback() {
        val recent = EndlessRecentIds()
        listOf("s/1", "s/2", "s/3").forEach(recent::touch)
        val picked = EndlessShufflePlanner.selectToAppend(
            listOf("s/3", "new/1", "s/1", "s/2", "new/2"), identity,
            queued = emptySet(), upcoming = setOf("s/2"), recent = recent,
        )
        assertEquals(listOf("new/1", "new/2", "s/1", "s/3"), picked)
    }

    @Test
    fun nothingWhenEverythingIsStillToCome() {
        val picked = EndlessShufflePlanner.selectToAppend(
            keys(1..5), identity, queued = keys(1..5).toSet(), upcoming = keys(1..5).toSet(),
            recent = EndlessRecentIds(),
        )
        assertTrue(picked.isEmpty())
        assertTrue(
            EndlessShufflePlanner.selectToAppend(
                emptyList(), identity, emptySet(), emptySet(), EndlessRecentIds(),
            ).isEmpty(),
        )
    }

    // ---- full plan ----------------------------------------------------------------------------------------

    @Test
    fun planAppendsFreshSongsAndTrimsBehind() {
        // 120 queued, playing index 115: 4 left, 65 behind to trim.
        val queue: List<String?> = keys(0..119)
        val recent = EndlessRecentIds().apply { keys(60..115).forEach(::touch) }
        val upcoming = EndlessShufflePlanner.upcomingIndices(115, 120, listOrder(120))
        val candidates = listOf("s/10", "s/116", "s/200", "s/201", "s/90") + keys(300..360)
        val plan = EndlessShufflePlanner.plan(queue, 115, false, upcoming, recent, candidates, identity)
        assertEquals(65, plan.trimEnd)
        assertEquals(50, plan.append.size)
        assertEquals(listOf("s/200", "s/201", "s/300"), plan.append.take(3))
        assertFalse(plan.append.any { it == "s/10" || it == "s/116" || it == "s/90" })
    }

    @Test
    fun planWithShuffleOnNeverTrims() {
        val queue: List<String?> = keys(0..119)
        val plan = EndlessShufflePlanner.plan(
            queue, 115, true, emptyList(), EndlessRecentIds(), keys(500..509), identity,
        )
        assertEquals(0, plan.trimEnd)
        assertEquals(keys(500..509), plan.append)
    }

    @Test
    fun planIgnoresStationsAndBadIndices() {
        val queue: List<String?> = listOf(null, "s/1", null)
        val plan = EndlessShufflePlanner.plan(
            queue, 7, false, listOf(9, -3), EndlessRecentIds(), listOf("s/1", "s/2"), identity,
        )
        assertEquals(0, plan.trimEnd)
        // s/1 is queued (behind), so it comes only through the fallback, after the fresh one.
        assertEquals(listOf("s/2", "s/1"), plan.append)
    }

    // ---- backoff ------------------------------------------------------------------------------------------

    @Test
    fun backoffDoublesUpToTenMinutes() {
        assertEquals(0L, EndlessShufflePlanner.backoffMs(0))
        assertEquals(15_000L, EndlessShufflePlanner.backoffMs(1))
        assertEquals(30_000L, EndlessShufflePlanner.backoffMs(2))
        assertEquals(60_000L, EndlessShufflePlanner.backoffMs(3))
        assertEquals(600_000L, EndlessShufflePlanner.backoffMs(7))
        assertEquals(600_000L, EndlessShufflePlanner.backoffMs(1000))
    }
}
